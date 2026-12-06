package com.turboisland

import android.animation.ValueAnimator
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
import android.net.TrafficStats
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.TextUtils
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.*
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.DecelerateInterpolator
import android.widget.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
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
    private lateinit var powerManager: PowerManager
    private lateinit var autoClicker: AutoClickController

    private lateinit var rootView: FrameLayout
    private lateinit var pillView: LinearLayout
    private lateinit var notifBannerView: LinearLayout
    private lateinit var panelScroll: ScrollView
    private lateinit var panelView: LinearLayout
    private lateinit var islandParams: WindowManager.LayoutParams

    // Pill elements
    private lateinit var pillIndicator: View
    private lateinit var equalizerView: EqualizerView
    private lateinit var pillText: TextView

    // Island Notification Banner elements
    private lateinit var notifTitleText: TextView
    private lateinit var notifBodyText: TextView

    // Panel elements
    private lateinit var panelStatsText: TextView
    private lateinit var perfSection: LinearLayout
    private lateinit var fpsBadge: TextView
    private lateinit var pingBadge: TextView
    private lateinit var netBadge: TextView
    private lateinit var gameRow: LinearLayout
    private lateinit var musicBox: LinearLayout
    private lateinit var trackTitleText: TextView
    private lateinit var playPauseBtn: TextView
    private lateinit var volRow: LinearLayout
    private lateinit var volumeSeek: SeekBar
    private lateinit var brightRow: LinearLayout
    private lateinit var brightSeek: SeekBar
    private lateinit var toolsContainer: LinearLayout
    private lateinit var countdownRow: LinearLayout

    // Dynamic chips
    private var modSkinChip: TextView? = null
    private var autoClickChip: TextView? = null
    private var antiAfkChip: TextView? = null
    private var blackoutChip: TextView? = null
    private var crosshairChip: TextView? = null
    private var dndChip: TextView? = null
    private var timerChip: TextView? = null

    // States
    private var isExpanded = false
    private var savedPillX = 0
    private var crosshairView: View? = null
    private var blackoutView: FrameLayout? = null
    private var blackoutClockText: TextView? = null
    private var blackoutInfoText: TextView? = null
    private var blackoutHolder: LinearLayout? = null
    private var lastBlackoutTap = 0L

    private var antiAfkEnabled = false
    private var antiAfkWakeLock: PowerManager.WakeLock? = null
    private var antiAfkCountdown = 45

    private var timerRunning = false
    private var timerSeconds = 0
    private var countdownRemaining = 0

    // Telemetry
    private var lastBat = 0
    private var lastTemp = 0f
    private var isCharging = false
    @Volatile private var currentPingMs = -1
    private var currentFps = 60
    private var currentNetText = "0 KB/s"
    private var lastRxTxBytes = -1L
    private var lastNetCheckMs = 0L
    private var fpsFrameCount = 0
    private var fpsWindowStartNs = 0L
    private var tickCount = 0

    // Music
    private var tracks = mutableListOf<TrackItem>()
    private var trackIndex = 0
    private var mediaPlayer: MediaPlayer? = null
    private var isLocalMusicPlaying = false

    private val handler = Handler(Looper.getMainLooper())
    private var pingExecutor: ScheduledExecutorService? = null

    private val fadeRunnable = Runnable {
        if (!isExpanded && Prefs.isAutoFade(this)) {
            val targetAlpha = Prefs.getFadeOpacity(this) / 100f
            pillView.animate().alpha(targetAlpha).setDuration(300).start()
        }
    }

    private val hideNotifRunnable = Runnable {
        if (::notifBannerView.isInitialized && notifBannerView.visibility == View.VISIBLE) {
            TransitionManager.beginDelayedTransition(rootView, AutoTransition().apply { duration = 180 })
            notifBannerView.visibility = View.GONE
            if (!isExpanded) pillView.visibility = View.VISIBLE
            scheduleAutoFade()
        }
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isRunning) return
            if (fpsWindowStartNs == 0L) fpsWindowStartNs = frameTimeNanos
            fpsFrameCount++
            val elapsedNs = frameTimeNanos - fpsWindowStartNs
            if (elapsedNs >= 1_000_000_000L) {
                currentFps = ((fpsFrameCount * 1_000_000_000L) / elapsedNs).toInt().coerceIn(1, 240)
                fpsFrameCount = 0
                fpsWindowStartNs = frameTimeNanos
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!isRunning) return
            if (timerRunning) timerSeconds++
            if (countdownRemaining > 0) {
                countdownRemaining--
                if (countdownRemaining == 0) {
                    vibrateAlert()
                    Toast.makeText(this@IslandService, "Hết giờ đếm ngược!", Toast.LENGTH_SHORT).show()
                }
            }
            if (antiAfkEnabled) {
                antiAfkCountdown--
                if (antiAfkCountdown <= 0) {
                    antiAfkCountdown = Prefs.getAntiAfkIntervalSec(this@IslandService)
                    performAntiAfkPulse()
                }
            }

            updateNetworkSpeed()
            if (tickCount % 2 == 0) {
                updateSystemStats()
            } else {
                updateLiveLabels()
            }
            if (blackoutView != null) {
                updateBlackoutInfo()
            }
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
        powerManager = getSystemService(POWER_SERVICE) as PowerManager
        autoClicker = AutoClickController(this, wm)

        startForegroundSelf()
        buildOverlay()
        reloadData()
        updateSystemStats()

        IslandBus.onNotificationPosted = { ev -> handler.post { showIslandNotification(ev) } }
        IslandBus.onAutoClickStateChanged = { handler.post { updateToolButtons() } }

        Choreographer.getInstance().postFrameCallback(frameCallback)
        startPingLoop()
        handler.post(ticker)
        scheduleAutoFade()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_REFRESH && ::rootView.isInitialized) {
            reloadData()
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::rootView.isInitialized) {
            updatePanelMaxHeight()
            clampPosition()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        IslandBus.onNotificationPosted = null
        IslandBus.onAutoClickStateChanged = null
        handler.removeCallbacksAndMessages(null)
        runCatching { Choreographer.getInstance().removeFrameCallback(frameCallback) }
        pingExecutor?.shutdownNow()
        pingExecutor = null

        disableAntiAfk()
        autoClicker.hide()
        removeBlackout()
        releasePlayer()
        removeCrosshair()
        if (::rootView.isInitialized) {
            runCatching { wm.removeView(rootView) }
        }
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
            .setContentTitle("TurboIsland v3 đang chạy")
            .setContentText("Chạm để mở cài đặt, Mod Skin hoặc tắt thanh nổi")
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

    private fun startPingLoop() {
        pingExecutor = Executors.newSingleThreadScheduledExecutor().apply {
            scheduleAtFixedRate({
                if (!isRunning) return@scheduleAtFixedRate
                currentPingMs = measureTcpPing()
            }, 0, 2, TimeUnit.SECONDS)
        }
    }

    private fun measureTcpPing(): Int {
        return try {
            val t0 = SystemClock.elapsedRealtime()
            Socket().use { sock ->
                sock.connect(InetSocketAddress("1.1.1.1", 443), 1200)
            }
            (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
        } catch (_: Exception) {
            -1
        }
    }

    private fun buildOverlay() {
        rootView = FrameLayout(this)

        // 1. Collapsed Dynamic Pill
        pillView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11), dp(7), dp(13), dp(7))
        }
        pillIndicator = View(this).apply {
            background = circleBg("#00E5A0")
        }
        equalizerView = EqualizerView(this).apply {
            visibility = View.GONE
        }
        pillText = TextView(this).apply {
            text = "Turbo"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(7), 0, 0, 0)
        }
        pillView.addView(pillIndicator, LinearLayout.LayoutParams(dp(7), dp(7)))
        pillView.addView(equalizerView, LinearLayout.LayoutParams(dp(14), dp(11)).apply { marginStart = dp(6) })
        pillView.addView(pillText)
        attachDragAndTap(pillView, allowTapToggle = true)

        // 2. Island Notification Banner
        notifBannerView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(9), dp(14), dp(9))
            visibility = View.GONE
            setOnClickListener {
                handler.removeCallbacks(hideNotifRunnable)
                hideNotifRunnable.run()
            }
        }
        notifTitleText = TextView(this).apply {
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#00E5A0"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        notifBodyText = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }
        notifBannerView.addView(notifTitleText)
        notifBannerView.addView(notifBodyText)

        // 3. Expanded Modular Game Turbo Panel
        panelScroll = ScrollView(this).apply {
            visibility = View.GONE
            isVerticalScrollBarEnabled = false
        }
        panelView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        panelScroll.addView(panelView, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Panel Header (draggable)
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

        // Module: FPS / Ping / Network Speed
        perfSection = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        fpsBadge = metricCard("60 FPS")
        pingBadge = metricCard("-- ms")
        netBadge = metricCard("0 KB/s")
        perfSection.addView(fpsBadge, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        perfSection.addView(pingBadge, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        perfSection.addView(netBadge, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        panelView.addView(perfSection, lpTop(9))

        // Module: 3 Quick Games
        gameRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        panelView.addView(gameRow, lpTop(9))

        // Module: Music Bar
        musicBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundBg("#161C26", 14, "#242E40", 1)
            setPadding(dp(10), dp(7), dp(8), dp(7))
        }
        trackTitleText = TextView(this).apply {
            text = "Điều khiển nhạc ngoài"
            textSize = 11.5f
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
        panelView.addView(musicBox, lpTop(9))

        // Module: Volume Slider
        volRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        volRow.addView(TextView(this).apply {
            text = "🔊"
            textSize = 12f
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
        panelView.addView(volRow, lpTop(7))

        // Module: Brightness Slider
        brightRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        brightRow.addView(TextView(this).apply {
            text = "☀"
            textSize = 13f
            setTextColor(Color.parseColor("#FBBF24"))
            setPadding(dp(2), 0, dp(8), 0)
        })
        brightSeek = SeekBar(this).apply {
            max = 245
            progress = readSystemBrightness() - 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) applyBrightness(p + 10)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    if (!Settings.System.canWrite(this@IslandService)) {
                        Toast.makeText(this@IslandService, "Cấp quyền Chỉnh sửa cài đặt để kéo độ sáng", Toast.LENGTH_SHORT).show()
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        brightRow.addView(brightSeek, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        panelView.addView(brightRow, lpTop(5))

        // Module: Quick Tools Grid
        toolsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panelView.addView(toolsContainer, lpTop(8))

        // Module: Countdown Quick Presets
        countdownRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        countdownRow.addView(TextView(this).apply {
            text = "Đếm ngược:"
            textSize = 10.5f
            setTextColor(Color.parseColor("#7D889B"))
            setPadding(0, 0, dp(6), 0)
        })
        listOf("60s" to 60, "90s" to 90, "3p" to 180, "Hủy" to 0).forEachIndexed { idx, (label, sec) ->
            val btn = TextView(this).apply {
                text = label
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(if (sec == 0) "#FF4D6A" else "#CBD5E1"))
                background = roundBg("#161C26", 8, "#242E40", 1)
                setPadding(dp(8), dp(5), dp(8), dp(5))
                setOnClickListener {
                    countdownRemaining = sec
                    updateLiveLabels()
                    if (sec > 0) Toast.makeText(this@IslandService, "Đặt đếm ngược $label", Toast.LENGTH_SHORT).show()
                }
            }
            countdownRow.addView(btn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (idx < 3) marginEnd = dp(5)
            })
        }
        panelView.addView(countdownRow, lpTop(7))

        rootView.addView(pillView, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        rootView.addView(notifBannerView, FrameLayout.LayoutParams(dp(268), WRAP_CONTENT))
        rootView.addView(panelScroll, FrameLayout.LayoutParams(dp(312), WRAP_CONTENT))
        updatePanelMaxHeight()

        val screenW = resources.displayMetrics.widthPixels
        savedPillX = (screenW - dp(164)) / 2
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

    private fun updatePanelMaxHeight() {
        val maxH = (resources.displayMetrics.heightPixels * 0.78f).toInt().coerceAtLeast(dp(220))
        val lp = panelScroll.layoutParams as? FrameLayout.LayoutParams ?: return
        lp.height = WRAP_CONTENT
        panelScroll.layoutParams = lp
        panelScroll.post {
            if (panelScroll.height > maxH) {
                lp.height = maxH
                panelScroll.layoutParams = lp
            }
        }
    }

    private fun reloadData() {
        applyThemeStyle()
        applyModularVisibility()
        renderQuickGames()
        rebuildToolsGrid()

        val newTracks = Prefs.getTracks(this)
        if (newTracks != tracks) {
            tracks = newTracks
            if (trackIndex >= tracks.size) trackIndex = 0
            if (tracks.isEmpty()) releasePlayer()
        }
        if (crosshairView != null) {
            removeCrosshair()
            if (Prefs.isFeatureEnabled(this, Prefs.FEAT_CROSSHAIR)) showCrosshair()
        }
        if (!Prefs.isFeatureEnabled(this, Prefs.FEAT_AUTOCLICK) && autoClicker.isVisible) {
            autoClicker.hide()
        }
        if (!Prefs.isFeatureEnabled(this, Prefs.FEAT_ANTIAFK) && antiAfkEnabled) {
            disableAntiAfk()
        }
        updateMusicUi()
        updateToolButtons()
        updateLiveLabels()
        scheduleAutoFade()
    }

    private fun applyModularVisibility() {
        perfSection.visibility = vis(Prefs.isFeatureEnabled(this, Prefs.FEAT_STATS))
        gameRow.visibility = vis(Prefs.isFeatureEnabled(this, Prefs.FEAT_GAMES))
        musicBox.visibility = vis(Prefs.isFeatureEnabled(this, Prefs.FEAT_MUSIC))
        volRow.visibility = vis(Prefs.isFeatureEnabled(this, Prefs.FEAT_VOLUME))
        brightRow.visibility = vis(Prefs.isFeatureEnabled(this, Prefs.FEAT_BRIGHTNESS))
        countdownRow.visibility = vis(Prefs.isFeatureEnabled(this, Prefs.FEAT_TIMER))
    }

    private fun rebuildToolsGrid() {
        toolsContainer.removeAllViews()
        modSkinChip = null
        autoClickChip = null
        antiAfkChip = null
        blackoutChip = null
        crosshairChip = null
        dndChip = null
        timerChip = null

        val items = mutableListOf<TextView>()
        if (Prefs.isFeatureEnabled(this, Prefs.FEAT_MOD_SKIN)) {
            modSkinChip = toolChip("Mod Skin") { openMainApp(tabIndex = 1) }.also { items.add(it) }
        }
        if (Prefs.isFeatureEnabled(this, Prefs.FEAT_AUTOCLICK)) {
            autoClickChip = toolChip("Auto Click") {
                if (autoClicker.isVisible) autoClicker.hide() else autoClicker.show()
                if (isExpanded) toggleExpand()
            }.also { items.add(it) }
        }
        if (Prefs.isFeatureEnabled(this, Prefs.FEAT_ANTIAFK)) {
            antiAfkChip = toolChip("Chống văng") { toggleAntiAfk() }.also { items.add(it) }
        }
        if (Prefs.isFeatureEnabled(this, Prefs.FEAT_BLACKOUT)) {
            blackoutChip = toolChip("Màn đen") { showBlackout() }.also { items.add(it) }
        }
        if (Prefs.isFeatureEnabled(this, Prefs.FEAT_CROSSHAIR)) {
            crosshairChip = toolChip("Tâm Pro") { toggleCrosshair() }.also { items.add(it) }
        }
        if (Prefs.isFeatureEnabled(this, Prefs.FEAT_DND)) {
            dndChip = toolChip("DND") { toggleDnd() }.also { items.add(it) }
        }
        if (Prefs.isFeatureEnabled(this, Prefs.FEAT_TIMER)) {
            timerChip = toolChip("Giờ chơi") { toggleTimer() }.also { items.add(it) }
        }
        items.add(toolChip("Cài đặt") { openMainApp(tabIndex = 0) })

        items.chunked(3).forEachIndexed { rIdx, rowItems ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEachIndexed { cIdx, btn ->
                row.addView(btn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (cIdx < rowItems.lastIndex) marginEnd = dp(6)
                })
            }
            toolsContainer.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                if (rIdx > 0) topMargin = dp(6)
            })
        }
    }

    private fun applyThemeStyle() {
        val cyber = Prefs.getTheme(this) == Prefs.THEME_CYBER
        val danger = lastTemp >= 42f || (lastBat in 1..15)
        val borderColor = when {
            danger -> "#FF4D6A"
            isCharging -> "#38BDF8"
            cyber -> "#00E5A0"
            else -> "#232833"
        }
        val pillBg = if (cyber) "#0B1117" else "#050608"
        val panelBg = if (cyber) "#0B1117" else "#090B0F"

        pillView.background = roundBg(pillBg, 24, borderColor, 1)
        notifBannerView.background = roundBg(panelBg, 20, borderColor, 1)
        panelScroll.background = roundBg(panelBg, if (cyber) 20 else 26, borderColor, 1)
        pillIndicator.background = circleBg(
            when {
                danger -> "#FF4D6A"
                isCharging -> "#38BDF8"
                antiAfkEnabled -> "#A855F7"
                else -> "#00E5A0"
            }
        )
    }

    private fun showIslandNotification(ev: IslandNotifEvent) {
        if (isExpanded) return
        handler.removeCallbacks(fadeRunnable)
        handler.removeCallbacks(hideNotifRunnable)
        pillView.alpha = 1f
        notifTitleText.text = "${ev.appLabel} • ${ev.title}"
        notifBodyText.text = ev.text.ifEmpty { "Tin nhắn mới" }

        TransitionManager.beginDelayedTransition(rootView, AutoTransition().apply { duration = 200 })
        pillView.visibility = View.GONE
        notifBannerView.visibility = View.VISIBLE
        clampPosition()
        handler.postDelayed(hideNotifRunnable, 3500)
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
            card.addView(icon, LinearLayout.LayoutParams(dp(28), dp(28)))
            card.addView(label, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            gameRow.addView(card, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (slot < 2) marginEnd = dp(7)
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
            openMainApp(tabIndex = 0)
        }
    }

    private fun openMainApp(tabIndex: Int) {
        if (isExpanded) toggleExpand()
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MainActivity.EXTRA_OPEN_TAB, tabIndex)
        startActivity(intent)
        IslandBus.onOpenTabRequested?.invoke(tabIndex)
    }

    private fun toggleExpand() {
        val screenW = resources.displayMetrics.widthPixels
        handler.removeCallbacks(fadeRunnable)
        handler.removeCallbacks(hideNotifRunnable)
        pillView.alpha = 1f
        notifBannerView.visibility = View.GONE

        TransitionManager.beginDelayedTransition(rootView, AutoTransition().apply { duration = 180 })
        isExpanded = !isExpanded

        if (isExpanded) {
            savedPillX = islandParams.x
            volumeSeek.progress = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            brightSeek.progress = (readSystemBrightness() - 10).coerceIn(0, 245)
            updateToolButtons()
            pillView.visibility = View.GONE
            panelScroll.visibility = View.VISIBLE
            updatePanelMaxHeight()
            val maxX = (screenW - dp(318)).coerceAtLeast(dp(6))
            islandParams.x = islandParams.x.coerceIn(dp(6), maxX)
        } else {
            panelScroll.visibility = View.GONE
            pillView.visibility = View.VISIBLE
            islandParams.x = savedPillX.coerceIn(0, (screenW - dp(148)).coerceAtLeast(0))
            scheduleAutoFade()
        }
        runCatching { wm.updateViewLayout(rootView, islandParams) }
    }

    private fun scheduleAutoFade() {
        handler.removeCallbacks(fadeRunnable)
        pillView.animate().cancel()
        pillView.alpha = 1f
        if (!isExpanded && Prefs.isAutoFade(this)) {
            handler.postDelayed(fadeRunnable, 5000)
        }
    }

    private fun snapToNearestEdge() {
        if (!Prefs.isEdgeSnap(this) || isExpanded) return
        val screenW = resources.displayMetrics.widthPixels
        val pillW = rootView.width.coerceAtLeast(dp(130))
        val maxX = (screenW - pillW).coerceAtLeast(0)
        val center = islandParams.x + pillW / 2
        val targetX = when {
            islandParams.y < dp(56) && abs(center - screenW / 2) < screenW * 0.22f -> (screenW - pillW) / 2
            center < screenW / 2 -> dp(6)
            else -> (maxX - dp(6)).coerceAtLeast(0)
        }
        ValueAnimator.ofInt(islandParams.x, targetX).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                if (!isRunning) return@addUpdateListener
                islandParams.x = anim.animatedValue as Int
                runCatching { wm.updateViewLayout(rootView, islandParams) }
            }
            start()
        }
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
                    handler.removeCallbacks(fadeRunnable)
                    pillView.alpha = 1f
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
                        val w = if (isExpanded) dp(312) else rootView.width.coerceAtLeast(dp(120))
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
                    if (!dragging && allowTapToggle) {
                        toggleExpand()
                    } else if (dragging) {
                        snapToNearestEdge()
                        scheduleAutoFade()
                    } else {
                        scheduleAutoFade()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun clampPosition() {
        val w = when {
            isExpanded -> dp(312)
            notifBannerView.visibility == View.VISIBLE -> dp(268)
            else -> dp(148)
        }
        val maxX = (resources.displayMetrics.widthPixels - w).coerceAtLeast(0)
        val maxY = (resources.displayMetrics.heightPixels - dp(80)).coerceAtLeast(0)
        islandParams.x = islandParams.x.coerceIn(0, maxX)
        islandParams.y = islandParams.y.coerceIn(0, maxY)
        runCatching { wm.updateViewLayout(rootView, islandParams) }
    }

    // --- System Stats, Ping, FPS, Network ---
    private fun updateNetworkSpeed() {
        val rx = TrafficStats.getTotalRxBytes()
        val tx = TrafficStats.getTotalTxBytes()
        val now = SystemClock.elapsedRealtime()
        if (rx != TrafficStats.UNSUPPORTED.toLong() && tx != TrafficStats.UNSUPPORTED.toLong()) {
            val total = rx + tx
            if (lastRxTxBytes >= 0L && now > lastNetCheckMs) {
                val deltaBytes = (total - lastRxTxBytes).coerceAtLeast(0L)
                val sec = (now - lastNetCheckMs) / 1000.0
                val bps = deltaBytes / sec
                currentNetText = if (bps >= 1024.0 * 1024.0) {
                    String.format(Locale.US, "%.1f MB/s", bps / (1024.0 * 1024.0))
                } else {
                    String.format(Locale.US, "%d KB/s", (bps / 1024.0).toInt())
                }
            }
            lastRxTxBytes = total
            lastNetCheckMs = now
        }
    }

    private fun updateSystemStats() {
        val batIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        lastBat = if (level >= 0 && scale > 0) (level * 100) / scale else 0
        lastTemp = (batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f

        val mem = ActivityManager.MemoryInfo()
        actManager.getMemoryInfo(mem)
        val freeGb = mem.availMem / (1024.0 * 1024.0 * 1024.0)

        val chargeIcon = if (isCharging) "⚡" else ""
        panelStatsText.text = String.format(Locale.US, "%sPin %d%% • %.1f°C • RAM %.1fG", chargeIcon, lastBat, lastTemp, freeGb)
        applyThemeStyle()
        updateLiveLabels()
    }

    private fun updateLiveLabels() {
        fpsBadge.text = "$currentFps FPS"
        fpsBadge.setTextColor(
            Color.parseColor(
                when {
                    currentFps >= 50 -> "#00E5A0"
                    currentFps >= 30 -> "#FBBF24"
                    else -> "#FF4D6A"
                }
            )
        )
        pingBadge.text = if (currentPingMs > 0) "${currentPingMs}ms" else "--ms"
        pingBadge.setTextColor(
            Color.parseColor(
                when {
                    currentPingMs <= 0 -> "#94A3B8"
                    currentPingMs < 60 -> "#00E5A0"
                    currentPingMs < 130 -> "#FBBF24"
                    else -> "#FF4D6A"
                }
            )
        )
        netBadge.text = currentNetText

        val anyMusicPlaying = isLocalMusicPlaying || IslandNotificationListener.isExternalMediaPlaying(this)
        equalizerView.visibility = if (anyMusicPlaying && Prefs.isFeatureEnabled(this, Prefs.FEAT_MUSIC)) View.VISIBLE else View.GONE
        if (tracks.isEmpty()) {
            val extTitle = IslandNotificationListener.getActiveMediaTitle(this)
            trackTitleText.text = extTitle ?: "Điều khiển nhạc ngoài"
        }

        val activeMods = Prefs.getInstalledMods(this).size
        val parts = mutableListOf<String>()
        val sig = Prefs.getSignature(this)
        if (sig.isNotEmpty() && !timerRunning && countdownRemaining <= 0) parts.add(sig)
        if (countdownRemaining > 0) {
            parts.add("⏳" + String.format(Locale.US, "%02d:%02d", countdownRemaining / 60, countdownRemaining % 60))
        } else if (timerRunning) {
            parts.add(String.format(Locale.US, "%02d:%02d", timerSeconds / 60, timerSeconds % 60))
        }
        if (Prefs.isFeatureEnabled(this, Prefs.FEAT_STATS)) {
            parts.add("${currentFps}fps")
            if (currentPingMs > 0) parts.add("${currentPingMs}ms")
        } else {
            parts.add("${if (isCharging) "⚡" else ""}$lastBat%")
        }
        if (activeMods > 0 && Prefs.isFeatureEnabled(this, Prefs.FEAT_MOD_SKIN)) {
            parts.add("Mod:$activeMods")
        }
        if (antiAfkEnabled) parts.add("AFK")
        pillText.text = parts.joinToString(" • ")
    }

    // --- Brightness ---
    private fun readSystemBrightness(): Int {
        return runCatching {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrDefault(128).coerceIn(10, 255)
    }

    private fun applyBrightness(value: Int) {
        if (!Settings.System.canWrite(this)) return
        runCatching {
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, value.coerceIn(10, 255))
        }
    }

    // --- Anti-AFK ---
    private fun toggleAntiAfk() {
        if (antiAfkEnabled) {
            disableAntiAfk()
            Toast.makeText(this, "Đã tắt Treo game chống văng", Toast.LENGTH_SHORT).show()
        } else {
            enableAntiAfk()
        }
        updateToolButtons()
        applyThemeStyle()
        updateLiveLabels()
    }

    private fun enableAntiAfk() {
        antiAfkEnabled = true
        antiAfkCountdown = Prefs.getAntiAfkIntervalSec(this)
        islandParams.flags = islandParams.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        runCatching { wm.updateViewLayout(rootView, islandParams) }
        runCatching {
            if (antiAfkWakeLock == null) {
                antiAfkWakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TurboIsland::AntiAfk")
            }
            if (antiAfkWakeLock?.isHeld == false) antiAfkWakeLock?.acquire(6 * 60 * 60 * 1000L)
        }
        val msg = if (TurboAccessibilityService.isConnected) {
            "Bật chống văng: giữ màn hình + tự chạm mỗi ${antiAfkCountdown}s"
        } else {
            "Bật chống văng (giữ màn hình). Bật Trợ năng để tự chạm chống kick AFK"
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun disableAntiAfk() {
        antiAfkEnabled = false
        if (::rootView.isInitialized && ::islandParams.isInitialized) {
            islandParams.flags = islandParams.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
            runCatching { wm.updateViewLayout(rootView, islandParams) }
        }
        runCatching {
            if (antiAfkWakeLock?.isHeld == true) antiAfkWakeLock?.release()
        }
        antiAfkWakeLock = null
    }

    private fun performAntiAfkPulse() {
        if (!TurboAccessibilityService.isConnected) return
        if (blackoutView != null) {
            val bv = blackoutView ?: return
            val lp = bv.layoutParams as? WindowManager.LayoutParams ?: return
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching { wm.updateViewLayout(bv, lp) }
            handler.postDelayed({
                dispatchSafeAfkTap()
                handler.postDelayed({
                    if (blackoutView != null) {
                        lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                        runCatching { wm.updateViewLayout(bv, lp) }
                    }
                }, 90)
            }, 40)
        } else {
            dispatchSafeAfkTap()
        }
    }

    private fun dispatchSafeAfkTap() {
        val target = autoClicker.getPrimaryTargetCenter()
        val x = target?.first ?: (resources.displayMetrics.widthPixels * 0.5f)
        val y = target?.second ?: (resources.displayMetrics.heightPixels * 0.88f)
        TurboAccessibilityService.performTap(x, y, 25L)
    }

    // --- AFK Blackout Overlay ---
    private fun showBlackout() {
        if (blackoutView != null) return
        if (isExpanded) toggleExpand()

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val holder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        val clock = TextView(this).apply {
            textSize = 36f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#334155"))
            gravity = Gravity.CENTER
        }
        val info = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#475569"))
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(20))
        }
        val unlockPill = TextView(this).apply {
            text = "Chạm 2 lần để mở màn hình"
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            background = roundBg("#0F131A", 20, "#1E293B", 1)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        holder.addView(clock)
        holder.addView(info)
        holder.addView(unlockPill)
        root.addView(holder, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))

        root.setOnClickListener {
            val now = SystemClock.elapsedRealtime()
            if (now - lastBlackoutTap < 450L) {
                removeBlackout()
            } else {
                lastBlackoutTap = now
            }
        }

        val lp = WindowManager.LayoutParams(
            MATCH_PARENT,
            MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        wm.addView(root, lp)
        blackoutView = root
        blackoutClockText = clock
        blackoutInfoText = info
        blackoutHolder = holder
        updateBlackoutInfo()
        updateToolButtons()
    }

    private fun updateBlackoutInfo() {
        val cal = java.util.Calendar.getInstance()
        blackoutClockText?.text = String.format(
            Locale.US, "%02d:%02d",
            cal.get(java.util.Calendar.HOUR_OF_DAY),
            cal.get(java.util.Calendar.MINUTE)
        )
        val afkState = if (antiAfkEnabled) " • Chống văng BẬT" else ""
        blackoutInfoText?.text = "Pin $lastBat% • ${lastTemp.toInt()}°C$afkState"
        if (tickCount % 30 == 0) {
            val shift = ((tickCount / 30) % 3 - 1) * dp(18)
            blackoutHolder?.translationY = shift.toFloat()
        }
    }

    private fun removeBlackout() {
        blackoutView?.let { runCatching { wm.removeView(it) } }
        blackoutView = null
        blackoutClockText = null
        blackoutInfoText = null
        blackoutHolder = null
        if (::rootView.isInitialized) updateToolButtons()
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
            isLocalMusicPlaying = false
            updateMusicUi()
        } else {
            mp.start()
            isLocalMusicPlaying = true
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
                    isLocalMusicPlaying = true
                    updateMusicUi()
                }
                setOnCompletionListener { nextTrack() }
                setOnErrorListener { _, _, _ ->
                    isLocalMusicPlaying = false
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
        isLocalMusicPlaying = false
    }

    private fun dispatchExternalMedia(keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private fun updateMusicUi() {
        if (tracks.isEmpty()) {
            trackTitleText.text = IslandNotificationListener.getActiveMediaTitle(this) ?: "Điều khiển nhạc ngoài"
            playPauseBtn.text = "⏯"
        } else {
            trackTitleText.text = tracks.getOrNull(trackIndex)?.name ?: "Track"
            playPauseBtn.text = if (isLocalMusicPlaying) "⏸" else "▶"
        }
        updateLiveLabels()
    }

    // --- DND, Crosshair Pro, Timer ---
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
        if (crosshairView != null) removeCrosshair() else showCrosshair()
        updateToolButtons()
    }

    private fun showCrosshair() {
        val style = Prefs.getCrosshairStyle(this)
        val color = Prefs.CROSSHAIR_COLORS[Prefs.getCrosshairColorIdx(this)]
        val sizePx = dp(Prefs.getCrosshairSizeDp(this))
        val ox = Prefs.getCrosshairOffsetX(this)
        val oy = Prefs.getCrosshairOffsetY(this)

        val view = CrosshairView(this, style, color)
        val lp = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            x = ox
            y = oy
        }
        wm.addView(view, lp)
        crosshairView = view
    }

    private fun removeCrosshair() {
        crosshairView?.let { runCatching { wm.removeView(it) } }
        crosshairView = null
    }

    private fun toggleTimer() {
        timerRunning = !timerRunning
        if (timerRunning) timerSeconds = 0
        updateToolButtons()
        updateLiveLabels()
    }

    private fun vibrateAlert() {
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as Vibrator
            }
            vib.vibrate(VibrationEffect.createOneShot(250, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun updateToolButtons() {
        val dndOn = notifManager.isNotificationPolicyAccessGranted &&
            notifManager.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        val activeMods = Prefs.getInstalledMods(this).size
        modSkinChip?.let {
            it.text = if (activeMods > 0) "Mod ($activeMods)" else "Mod Skin"
            styleToolChip(it, activeMods > 0)
        }
        autoClickChip?.let { styleToolChip(it, autoClicker.isVisible) }
        antiAfkChip?.let { styleToolChip(it, antiAfkEnabled) }
        blackoutChip?.let { styleToolChip(it, blackoutView != null) }
        crosshairChip?.let { styleToolChip(it, crosshairView != null) }
        dndChip?.let { styleToolChip(it, dndOn) }
        timerChip?.let { styleToolChip(it, timerRunning || countdownRemaining > 0) }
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

    private fun metricCard(initial: String) = TextView(this).apply {
        text = initial
        textSize = 11f
        setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundBg("#161C26", 10, "#242E40", 1)
        setPadding(dp(4), dp(6), dp(4), dp(6))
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
        textSize = 10.5f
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

    private fun circleBg(fill: String) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor(fill))
    }

    private fun lpTop(topDp: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        topMargin = dp(topDp)
    }

    private fun vis(show: Boolean) = if (show) View.VISIBLE else View.GONE
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private class EqualizerView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00E5A0")
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 3f
        }
        private var phase = 0f

        override fun onDraw(canvas: Canvas) {
            if (visibility != VISIBLE) return
            phase += 0.32f
            val h = height.toFloat()
            val w = width.toFloat()
            val xs = floatArrayOf(w * 0.2f, w * 0.5f, w * 0.8f)
            val offsets = floatArrayOf(0f, 1.8f, 3.6f)
            for (i in 0..2) {
                val ratio = 0.25f + 0.7f * ((kotlin.math.sin((phase + offsets[i]).toDouble()).toFloat() + 1f) / 2f)
                val top = h * (1f - ratio)
                canvas.drawLine(xs[i], top, xs[i], h, paint)
            }
            postInvalidateDelayed(90)
        }
    }

    private class CrosshairView(
        ctx: Context,
        private val style: Int,
        color: Int
    ) : View(ctx) {
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.argb(180, 0, 0, 0)
            strokeWidth = 5f
            strokeCap = Paint.Cap.ROUND
            this.style = Paint.Style.STROKE
        }
        private val inner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            strokeWidth = 2.4f
            strokeCap = Paint.Cap.ROUND
            this.style = Paint.Style.STROKE
        }
        private val dotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            this.style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val gap = width * 0.16f
            val len = width * 0.44f

            when (style) {
                Prefs.CROSSHAIR_DOT -> {
                    canvas.drawCircle(cx, cy, width * 0.14f + 1.5f, outline)
                    canvas.drawCircle(cx, cy, width * 0.14f, dotFill)
                }
                Prefs.CROSSHAIR_CIRCLE -> {
                    canvas.drawCircle(cx, cy, width * 0.34f, outline)
                    canvas.drawCircle(cx, cy, width * 0.34f, inner)
                    canvas.drawCircle(cx, cy, 2.2f, dotFill)
                }
                Prefs.CROSSHAIR_CROSS -> {
                    listOf(outline, inner).forEach { p ->
                        canvas.drawLine(cx - len, cy, cx - gap, cy, p)
                        canvas.drawLine(cx + gap, cy, cx + len, cy, p)
                        canvas.drawLine(cx, cy - len, cx, cy - gap, p)
                        canvas.drawLine(cx, cy + gap, cx, cy + len, p)
                    }
                }
                else -> {
                    listOf(outline, inner).forEach { p ->
                        canvas.drawLine(cx - len, cy, cx - gap, cy, p)
                        canvas.drawLine(cx + gap, cy, cx + len, cy, p)
                        canvas.drawLine(cx, cy - len, cx, cy - gap, p)
                        canvas.drawLine(cx, cy + gap, cx, cy + len, p)
                    }
                    canvas.drawCircle(cx, cy, 2.4f, dotFill)
                }
            }
        }
    }
}
