package com.turboisland

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.TextUtils
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.*
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.Locale
import kotlin.math.abs

class IslandService : Service() {

    companion object {
        const val ACTION_REFRESH = "com.turboisland.ACTION_REFRESH"
        private const val CHANNEL_ID = "turbo_island_channel"
        private const val NOTIF_ID = 1001
        @Volatile var isRunning = false
    }

    private lateinit var wm: WindowManager
    private lateinit var audioManager: AudioManager
    private lateinit var notifManager: NotificationManager
    private lateinit var actManager: ActivityManager

    private lateinit var rootView: FrameLayout
    private lateinit var pillView: LinearLayout
    private lateinit var panelView: LinearLayout
    private lateinit var islandParams: WindowManager.LayoutParams

    // Dynamic UI elements
    private lateinit var pillIndicator: View
    private lateinit var pillText: TextView
    private lateinit var panelStatsText: TextView
    private lateinit var gameRow: LinearLayout
    private lateinit var trackTitleText: TextView
    private lateinit var playPauseBtn: TextView
    private lateinit var volumeSeek: SeekBar
    private lateinit var dndBtn: TextView
    private lateinit var crosshairBtn: TextView
    private lateinit var timerBtn: TextView

    // States
    private var isExpanded = false
    private var savedPillX = 0
    private var crosshairView: View? = null
    private var timerRunning = false
    private var timerSeconds = 0
    private var tickCount = 0

    // Music
    private var tracks = mutableListOf<TrackItem>()
    private var trackIndex = 0
    private var mediaPlayer: MediaPlayer? = null
    private var isMusicPlaying = false

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            if (timerRunning) timerSeconds++
            if (tickCount % 2 == 0) updateSystemStats() else updatePillSummary()
            tickCount++
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        isRunning = true
        IslandBus.onStateChanged?.invoke(true)

        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        notifManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        actManager = getSystemService(ACTIVITY_SERVICE) as ActivityManager

        startForegroundSelf()
        buildOverlay()
        reloadData()
        updateSystemStats()
        handler.post(ticker)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_REFRESH && ::rootView.isInitialized) {
            reloadData()
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::rootView.isInitialized) clampPosition()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        removeCrosshair()
        if (::rootView.isInitialized) {
            runCatching { wm.removeView(rootView) }
        }
        isRunning = false
        IslandBus.onStateChanged?.invoke(false)
    }

    private fun startForegroundSelf() {
        val ch = NotificationChannel(CHANNEL_ID, "TurboIsland Overlay", NotificationManager.IMPORTANCE_LOW)
        notifManager.createNotificationChannel(ch)

        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_app_logo)
            .setContentTitle("TurboIsland đang hoạt động")
            .setContentText("Chạm để mở cài đặt hoặc tắt thanh nổi")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .build()

        val fgsType = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            else -> 0
        }
        ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
    }

    private fun buildOverlay() {
        rootView = FrameLayout(this)

        // 1. Collapsed Pill
        pillView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(7), dp(14), dp(7))
        }
        pillIndicator = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#00E5A0"))
            }
        }
        pillText = TextView(this).apply {
            text = "Turbo"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(7), 0, 0, 0)
        }
        pillView.addView(pillIndicator, LinearLayout.LayoutParams(dp(7), dp(7)))
        pillView.addView(pillText)
        attachDragAndTap(pillView, allowTapToggle = true)

        // 2. Expanded Game Turbo Panel
        panelView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            visibility = View.GONE
        }

        // Panel Header (draggable handle)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        panelStatsText = TextView(this).apply {
            text = "Pin --% • --°C • RAM --"
            textSize = 11f
            setTextColor(Color.parseColor("#94A3B8"))
        }
        val collapseBtn = actionIconBtn("–", "#CBD5E1") { toggleExpand() }
        val closeBtn = actionIconBtn("✕", "#FF4D6A") { stopSelf() }
        header.addView(panelStatsText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(collapseBtn)
        header.addView(closeBtn)
        attachDragAndTap(header, allowTapToggle = false)
        panelView.addView(header)

        // 3 Quick Game Slots
        gameRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        panelView.addView(gameRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        // Music Bar
        val musicBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundBg("#161C26", 14, "#242E40", 1)
            setPadding(dp(10), dp(7), dp(8), dp(7))
        }
        trackTitleText = TextView(this).apply {
            text = "Nhạc hệ thống"
            textSize = 12f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val prevBtn = mediaBtn("⏮") { prevTrack() }
        playPauseBtn = mediaBtn("▶") { togglePlayPause() }
        val nextBtn = mediaBtn("⏭") { nextTrack() }
        musicBox.addView(trackTitleText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        musicBox.addView(prevBtn)
        musicBox.addView(playPauseBtn)
        musicBox.addView(nextBtn)
        panelView.addView(musicBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        // Volume Slider
        val volRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        volRow.addView(TextView(this).apply {
            text = "🔊"
            textSize = 13f
            setPadding(0, 0, dp(6), 0)
        })
        volumeSeek = SeekBar(this).apply {
            max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            progress = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, p, 0)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        volRow.addView(volumeSeek, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        panelView.addView(volRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })

        // 4 Quick Feature Toggles
        val toolsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dndBtn = toolChip("DND") { toggleDnd() }
        crosshairBtn = toolChip("Tâm ảo") { toggleCrosshair() }
        timerBtn = toolChip("Giờ chơi") { toggleTimer() }
        val appBtn = toolChip("Cài đặt") { openMainApp() }

        listOf(dndBtn, crosshairBtn, timerBtn, appBtn).forEachIndexed { i, btn ->
            toolsRow.addView(btn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (i < 3) marginEnd = dp(6)
            })
        }
        panelView.addView(toolsRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })

        rootView.addView(pillView, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        rootView.addView(panelView, FrameLayout.LayoutParams(dp(304), WRAP_CONTENT))

        val screenW = resources.displayMetrics.widthPixels
        savedPillX = (screenW - dp(148)) / 2
        islandParams = WindowManager.LayoutParams(
            WRAP_CONTENT,
            WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedPillX
            y = dp(8)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        wm.addView(rootView, islandParams)
    }

    private fun reloadData() {
        applyThemeStyle()
        renderQuickGames()
        val newTracks = Prefs.getTracks(this)
        if (newTracks != tracks) {
            tracks = newTracks
            if (trackIndex >= tracks.size) trackIndex = 0
            if (tracks.isEmpty()) releasePlayer()
        }
        updateMusicUi()
        updateToolButtons()
    }

    private fun applyThemeStyle() {
        val cyber = Prefs.getTheme(this) == Prefs.THEME_CYBER
        if (cyber) {
            pillView.background = roundBg("#0B1117", 24, "#00E5A0", 1)
            panelView.background = roundBg("#0B1117", 22, "#00E5A0", 1)
        } else {
            pillView.background = roundBg("#050608", 24, "#232833", 1)
            panelView.background = roundBg("#090B0F", 26, "#232833", 1)
        }
    }

    private fun renderQuickGames() {
        gameRow.removeAllViews()
        for (slot in 0..2) {
            val pkg = Prefs.getGameSlot(this, slot)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = roundBg("#161C26", 14, "#242E40", 1)
                setPadding(dp(6), dp(8), dp(6), dp(7))
                setOnClickListener { launchGameSlot(pkg) }
            }
            val icon = ImageView(this)
            val label = TextView(this).apply {
                textSize = 10f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
            }
            val appInfo = pkg?.let { runCatching { packageManager.getApplicationInfo(it, 0) }.getOrNull() }
            if (appInfo != null) {
                icon.setImageDrawable(packageManager.getApplicationIcon(appInfo))
                label.text = packageManager.getApplicationLabel(appInfo)
                label.setTextColor(Color.WHITE)
            } else {
                icon.setImageResource(android.R.drawable.ic_input_add)
                icon.setColorFilter(Color.parseColor("#6B768A"))
                label.text = "Chọn ${slot + 1}"
                label.setTextColor(Color.parseColor("#6B768A"))
            }
            card.addView(icon, LinearLayout.LayoutParams(dp(30), dp(30)))
            card.addView(label, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            gameRow.addView(card, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (slot < 2) marginEnd = dp(8)
            })
        }
    }

    private fun launchGameSlot(pkg: String?) {
        val launch = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launch)
            if (isExpanded) toggleExpand()
        } else {
            openMainApp()
        }
    }

    private fun openMainApp() {
        if (isExpanded) toggleExpand()
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun toggleExpand() {
        val screenW = resources.displayMetrics.widthPixels
        TransitionManager.beginDelayedTransition(rootView, AutoTransition().apply { duration = 180 })
        isExpanded = !isExpanded

        if (isExpanded) {
            savedPillX = islandParams.x
            volumeSeek.progress = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            updateToolButtons()
            pillView.visibility = View.GONE
            panelView.visibility = View.VISIBLE
            val maxX = (screenW - dp(312)).coerceAtLeast(dp(6))
            islandParams.x = islandParams.x.coerceIn(dp(6), maxX)
        } else {
            panelView.visibility = View.GONE
            pillView.visibility = View.VISIBLE
            islandParams.x = savedPillX.coerceIn(0, (screenW - dp(140)).coerceAtLeast(0))
        }
        runCatching { wm.updateViewLayout(rootView, islandParams) }
    }

    private fun attachDragAndTap(target: View, allowTapToggle: Boolean) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        val slop = dp(10)

        target.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = islandParams.x
                    startY = islandParams.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downRawX).toInt()
                    val dy = (ev.rawY - downRawY).toInt()
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        val w = if (isExpanded) dp(304) else rootView.width.coerceAtLeast(dp(120))
                        val h = rootView.height.coerceAtLeast(dp(36))
                        val maxX = (resources.displayMetrics.widthPixels - w).coerceAtLeast(0)
                        val maxY = (resources.displayMetrics.heightPixels - h).coerceAtLeast(0)
                        islandParams.x = (startX + dx).coerceIn(0, maxX)
                        islandParams.y = (startY + dy).coerceIn(0, maxY)
                        runCatching { wm.updateViewLayout(rootView, islandParams) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging && allowTapToggle) toggleExpand()
                    true
                }
                else -> false
            }
        }
    }

    private fun clampPosition() {
        val w = if (isExpanded) dp(304) else dp(148)
        val maxX = (resources.displayMetrics.widthPixels - w).coerceAtLeast(0)
        val maxY = (resources.displayMetrics.heightPixels - dp(80)).coerceAtLeast(0)
        islandParams.x = islandParams.x.coerceIn(0, maxX)
        islandParams.y = islandParams.y.coerceIn(0, maxY)
        runCatching { wm.updateViewLayout(rootView, islandParams) }
    }

    // --- System Stats ---
    private var lastBat = 0
    private var lastTemp = 0f

    private fun updateSystemStats() {
        val batIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        lastBat = if (level >= 0 && scale > 0) (level * 100) / scale else 0
        lastTemp = (batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f

        val mem = ActivityManager.MemoryInfo()
        actManager.getMemoryInfo(mem)
        val freeGb = mem.availMem / (1024.0 * 1024.0 * 1024.0)

        panelStatsText.text = String.format(Locale.US, "Pin %d%% • %.1f°C • RAM %.1fG", lastBat, lastTemp, freeGb)
        updatePillSummary()
    }

    private fun updatePillSummary() {
        val parts = mutableListOf<String>()
        if (isMusicPlaying) parts.add("♪")
        if (timerRunning) parts.add(String.format(Locale.US, "%02d:%02d", timerSeconds / 60, timerSeconds % 60))
        parts.add("$lastBat% • ${lastTemp.toInt()}°C")
        pillText.text = parts.joinToString("  ")
    }

    // --- Music Engine ---
    private fun togglePlayPause() {
        if (tracks.isEmpty()) {
            dispatchExternalMedia(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            Toast.makeText(this, "Đã gửi lệnh Play/Pause nhạc hệ thống", Toast.LENGTH_SHORT).show()
            return
        }
        val mp = mediaPlayer
        if (mp == null) {
            playTrack(trackIndex)
        } else if (mp.isPlaying) {
            mp.pause()
            isMusicPlaying = false
            updateMusicUi()
        } else {
            mp.start()
            isMusicPlaying = true
            updateMusicUi()
        }
    }

    private fun nextTrack() {
        if (tracks.isEmpty()) {
            dispatchExternalMedia(KeyEvent.KEYCODE_MEDIA_NEXT)
            return
        }
        trackIndex = (trackIndex + 1) % tracks.size
        playTrack(trackIndex)
    }

    private fun prevTrack() {
        if (tracks.isEmpty()) {
            dispatchExternalMedia(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            return
        }
        trackIndex = if (trackIndex - 1 < 0) tracks.size - 1 else trackIndex - 1
        playTrack(trackIndex)
    }

    private fun playTrack(index: Int) {
        releasePlayer()
        val item = tracks.getOrNull(index) ?: return
        runCatching {
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                setDataSource(this@IslandService, Uri.parse(item.uri))
                setOnPreparedListener {
                    it.start()
                    isMusicPlaying = true
                    updateMusicUi()
                }
                setOnCompletionListener { nextTrack() }
                setOnErrorListener { _, _, _ ->
                    isMusicPlaying = false
                    updateMusicUi()
                    true
                }
                prepareAsync()
            }
            trackTitleText.text = item.name
        }.onFailure {
            Toast.makeText(this, "Không đọc được file: ${item.name}", Toast.LENGTH_SHORT).show()
            releasePlayer()
            updateMusicUi()
        }
    }

    private fun releasePlayer() {
        runCatching { mediaPlayer?.stop() }
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
        isMusicPlaying = false
    }

    private fun dispatchExternalMedia(keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private fun updateMusicUi() {
        if (tracks.isEmpty()) {
            trackTitleText.text = "Điều khiển nhạc ngoài"
            playPauseBtn.text = "⏯"
        } else {
            trackTitleText.text = tracks.getOrNull(trackIndex)?.name ?: "Track"
            playPauseBtn.text = if (isMusicPlaying) "⏸" else "▶"
        }
        updatePillSummary()
    }

    // --- Quick Toggles ---
    private fun toggleDnd() {
        if (!notifManager.isNotificationPolicyAccessGranted) {
            if (isExpanded) toggleExpand()
            Toast.makeText(this, "Hãy bật quyền Không làm phiền cho TurboIsland", Toast.LENGTH_SHORT).show()
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val isOn = notifManager.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        notifManager.setInterruptionFilter(
            if (isOn) NotificationManager.INTERRUPTION_FILTER_ALL else NotificationManager.INTERRUPTION_FILTER_PRIORITY
        )
        updateToolButtons()
    }

    private fun toggleCrosshair() {
        if (crosshairView != null) {
            removeCrosshair()
        } else {
            val view = CrosshairView(this)
            val lp = WindowManager.LayoutParams(
                dp(32),
                dp(32),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.CENTER }
            wm.addView(view, lp)
            crosshairView = view
        }
        updateToolButtons()
    }

    private fun removeCrosshair() {
        crosshairView?.let { runCatching { wm.removeView(it) } }
        crosshairView = null
    }

    private fun toggleTimer() {
        timerRunning = !timerRunning
        if (timerRunning) timerSeconds = 0
        updateToolButtons()
        updatePillSummary()
    }

    private fun updateToolButtons() {
        val dndOn = notifManager.isNotificationPolicyAccessGranted &&
            notifManager.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        styleToolChip(dndBtn, dndOn)
        styleToolChip(crosshairBtn, crosshairView != null)
        styleToolChip(timerBtn, timerRunning)
    }

    private fun styleToolChip(view: TextView, active: Boolean) {
        view.background = roundBg(
            if (active) "#0F2B22" else "#161C26",
            10,
            if (active) "#00E5A0" else "#242E40",
            1
        )
        view.setTextColor(if (active) Color.parseColor("#00E5A0") else Color.parseColor("#CBD5E1"))
    }

    private fun actionIconBtn(symbol: String, color: String, onClick: () -> Unit) = TextView(this).apply {
        text = symbol
        textSize = 14f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.parseColor(color))
        setPadding(dp(10), dp(2), dp(6), dp(2))
        setOnClickListener { onClick() }
    }

    private fun mediaBtn(symbol: String, onClick: () -> Unit) = TextView(this).apply {
        text = symbol
        textSize = 15f
        setTextColor(Color.WHITE)
        setPadding(dp(8), dp(2), dp(8), dp(2))
        setOnClickListener { onClick() }
    }

    private fun toolChip(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 11f
        setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#CBD5E1"))
        background = roundBg("#161C26", 10, "#242E40", 1)
        setPadding(dp(4), dp(8), dp(4), dp(8))
        setOnClickListener { onClick() }
    }

    private fun roundBg(fill: String, radiusDp: Int, stroke: String, strokeDp: Int) = GradientDrawable().apply {
        setColor(Color.parseColor(fill))
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeDp > 0) setStroke(dp(strokeDp), Color.parseColor(stroke))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private class CrosshairView(ctx: Context) : View(ctx) {
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 0, 0, 0)
            strokeWidth = 5f
            strokeCap = Paint.Cap.ROUND
        }
        private val inner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00E5A0")
            strokeWidth = 2.5f
            strokeCap = Paint.Cap.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val gap = width * 0.14f
            val len = width * 0.42f
            listOf(outline, inner).forEach { p ->
                canvas.drawLine(cx - len, cy, cx - gap, cy, p)
                canvas.drawLine(cx + gap, cy, cx + len, cy, p)
                canvas.drawLine(cx, cy - len, cx, cy - gap, p)
                canvas.drawLine(cx, cy + gap, cx, cy + len, p)
                canvas.drawCircle(cx, cy, if (p == outline) 3.2f else 1.8f, p)
            }
        }
    }
}
