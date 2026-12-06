package com.turboisland

import android.Manifest
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged

class MainActivity : AppCompatActivity() {

    private lateinit var toggleBtn: TextView
    private lateinit var statusDot: View
    private lateinit var statusLabel: TextView
    private lateinit var permOverlayBadge: TextView
    private lateinit var permNotifBadge: TextView
    private lateinit var permDndBadge: TextView
    private lateinit var slotsRow: LinearLayout
    private lateinit var trackContainer: LinearLayout
    private lateinit var iosChip: TextView
    private lateinit var cyberChip: TextView

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { updatePermissionBadges() }

    private val audioPicker = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        val list = Prefs.getTracks(this)
        uris.forEach { uri ->
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val uStr = uri.toString()
            if (list.none { it.uri == uStr }) {
                list.add(TrackItem(uStr, queryFileName(uri)))
            }
        }
        Prefs.saveTracks(this, list)
        renderTracks()
        notifyIslandRefresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())

        IslandBus.onStateChanged = { runOnUiThread { updateToggleUi() } }
    }

    override fun onResume() {
        super.onResume()
        updatePermissionBadges()
        updateToggleUi()
        renderGameSlots()
        renderTracks()
        updateThemeChips()
    }

    override fun onDestroy() {
        super.onDestroy()
        IslandBus.onStateChanged = null
    }

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0A0C10"))
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(28))
        }
        scroll.addView(root, MATCH_PARENT, WRAP_CONTENT)

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = "TurboIsland"
            textSize = 24f
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
        })
        titleCol.addView(TextView(this).apply {
            text = "Game Turbo • Dynamic Island"
            textSize = 12f
            setTextColor(Color.parseColor("#7D889B"))
        })
        header.addView(titleCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        val statusPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg("#141923", 20, "#232B3A", 1)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        statusDot = View(this).apply {
            background = circleBg("#5B6577")
        }
        statusLabel = TextView(this).apply {
            text = "Đang tắt"
            textSize = 12f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(dp(7), 0, 0, 0)
        }
        statusPill.addView(statusDot, LinearLayout.LayoutParams(dp(8), dp(8)))
        statusPill.addView(statusLabel)
        header.addView(statusPill)
        root.addView(header)

        // Master Power Button
        toggleBtn = TextView(this).apply {
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setOnClickListener { handleMasterToggle() }
        }
        root.addView(toggleBtn, lp(MATCH_PARENT, WRAP_CONTENT, top = 18))

        // Section 1: Permissions
        root.addView(sectionTitle("QUYỀN HOẠT ĐỘNG"))
        val permCard = cardContainer()
        permOverlayBadge = addPermRow(permCard, "Hiển thị trên ứng dụng khác", "Bắt buộc để mở thanh đảo nổi") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        permCard.addView(divider())
        permNotifBadge = addPermRow(permCard, "Thông báo dịch vụ nền", "Giữ tool không bị hệ thống tắt") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permCard.addView(divider())
        permDndBadge = addPermRow(permCard, "Không làm phiền (DND)", "Tùy chọn: chặn thông báo khi chơi") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        root.addView(permCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // Section 2: 3 Quick Games
        root.addView(sectionTitle("3 GAME MỞ NHANH"))
        slotsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(slotsRow, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // Section 3: Theme Style
        root.addView(sectionTitle("PHONG CÁCH ĐẢO NỔI"))
        val themeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        iosChip = TextView(this).apply {
            text = "iOS Dynamic"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                Prefs.setTheme(this@MainActivity, Prefs.THEME_IOS)
                updateThemeChips()
                notifyIslandRefresh()
            }
        }
        cyberChip = TextView(this).apply {
            text = "Cyber Turbo"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                Prefs.setTheme(this@MainActivity, Prefs.THEME_CYBER)
                updateThemeChips()
                notifyIslandRefresh()
            }
        }
        themeRow.addView(iosChip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        themeRow.addView(cyberChip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        root.addView(themeRow, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // Section 4: Music Playlist
        val musicHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        musicHeader.addView(
            sectionTitle("DANH SÁCH NHẠC").apply { setPadding(0, 0, 0, 0) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        )
        val addMusicBtn = TextView(this).apply {
            text = "+ Thêm nhạc"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#00E5A0"))
            background = cardBg("#102922", 14, "#00E5A0", 1)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { audioPicker.launch(arrayOf("audio/*")) }
        }
        musicHeader.addView(addMusicBtn)
        root.addView(musicHeader, lp(MATCH_PARENT, WRAP_CONTENT, top = 22))

        trackContainer = cardContainer()
        root.addView(trackContainer, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        root.addView(TextView(this).apply {
            text = "Mẹo: Chạm vào đảo nổi để bung menu, giữ và kéo để di chuyển. Nếu chưa thêm file nhạc, nút nhạc sẽ điều khiển Spotify / YouTube Music bên ngoài."
            textSize = 12f
            setTextColor(Color.parseColor("#6B768A"))
            setLineSpacing(dp(3).toFloat(), 1f)
        }, lp(MATCH_PARENT, WRAP_CONTENT, top = 14))

        return scroll
    }

    private fun handleMasterToggle() {
        if (IslandService.isRunning) {
            stopService(Intent(this, IslandService::class.java))
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Hãy cấp quyền Hiển thị trên ứng dụng khác trước", Toast.LENGTH_SHORT).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        ContextCompat.startForegroundService(this, Intent(this, IslandService::class.java))
    }

    private fun updateToggleUi() {
        val active = IslandService.isRunning
        statusDot.background = circleBg(if (active) "#00E5A0" else "#5B6577")
        statusLabel.text = if (active) "Đang bật" else "Đang tắt"
        toggleBtn.text = if (active) "TẮT TOOL GAME ISLAND" else "BẬT TOOL GAME ISLAND"
        toggleBtn.setTextColor(if (active) Color.WHITE else Color.parseColor("#06130E"))
        toggleBtn.background = if (active) {
            cardBg("#2B141C", 16, "#FF4D6A", 1)
        } else {
            cardBg("#00E5A0", 16, "#00E5A0", 0)
        }
    }

    private fun updatePermissionBadges() {
        setBadge(permOverlayBadge, Settings.canDrawOverlays(this))
        val notifOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        setBadge(permNotifBadge, notifOk)
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        setBadge(permDndBadge, nm.isNotificationPolicyAccessGranted)
    }

    private fun setBadge(view: TextView, granted: Boolean) {
        view.text = if (granted) "Đã cấp" else "Cấp quyền"
        view.setTextColor(Color.parseColor(if (granted) "#00E5A0" else "#FBBF24"))
        view.background = cardBg(
            if (granted) "#102922" else "#292010",
            12,
            if (granted) "#1A4D3E" else "#523D14",
            1
        )
    }

    private fun updateThemeChips() {
        val isCyber = Prefs.getTheme(this) == Prefs.THEME_CYBER
        iosChip.background = cardBg(if (!isCyber) "#1B2332" else "#121620", 14, if (!isCyber) "#FFFFFF" else "#232B3A", 1)
        iosChip.setTextColor(if (!isCyber) Color.WHITE else Color.parseColor("#7D889B"))
        cyberChip.background = cardBg(if (isCyber) "#0F2620" else "#121620", 14, if (isCyber) "#00E5A0" else "#232B3A", 1)
        cyberChip.setTextColor(if (isCyber) Color.parseColor("#00E5A0") else Color.parseColor("#7D889B"))
    }

    private fun renderGameSlots() {
        slotsRow.removeAllViews()
        for (slot in 0..2) {
            val pkg = Prefs.getGameSlot(this, slot)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = cardBg("#141821", 16, "#222A38", 1)
                setPadding(dp(8), dp(14), dp(8), dp(12))
                setOnClickListener { openAppPicker(slot) }
            }
            val iconView = ImageView(this)
            val labelView = TextView(this).apply {
                textSize = 11f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, 0)
            }

            val appInfo = pkg?.let { runCatching { packageManager.getApplicationInfo(it, 0) }.getOrNull() }
            if (appInfo != null) {
                iconView.setImageDrawable(packageManager.getApplicationIcon(appInfo))
                labelView.text = packageManager.getApplicationLabel(appInfo)
                labelView.setTextColor(Color.WHITE)
            } else {
                iconView.setImageResource(android.R.drawable.ic_input_add)
                iconView.setColorFilter(Color.parseColor("#6B768A"))
                labelView.text = "Game ${slot + 1}"
                labelView.setTextColor(Color.parseColor("#6B768A"))
            }

            card.addView(iconView, LinearLayout.LayoutParams(dp(40), dp(40)))
            card.addView(labelView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            slotsRow.addView(card, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (slot < 2) marginEnd = dp(10)
            })
        }
    }

    private fun openAppPicker(slot: Int) {
        val loading = AlertDialog.Builder(this)
            .setTitle("Đang tải danh sách app...")
            .setCancelable(true)
            .show()

        Thread {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = packageManager.queryIntentActivities(intent, 0)
                .map {
                    Triple(
                        it.loadLabel(packageManager).toString(),
                        it.activityInfo.packageName,
                        it.loadIcon(packageManager)
                    )
                }
                .distinctBy { it.second }
                .sortedBy { it.first.lowercase() }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loading.dismiss()
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(12), dp(16), dp(8))
                }
                val search = EditText(this).apply {
                    hint = "Tìm tên game hoặc app..."
                    setTextColor(Color.WHITE)
                    setHintTextColor(Color.parseColor("#7D889B"))
                    setSingleLine(true)
                }
                val listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                val scroll = ScrollView(this).apply { addView(listContainer) }
                box.addView(search)
                box.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, dp(360)).apply { topMargin = dp(8) })

                val dialog = AlertDialog.Builder(this)
                    .setTitle("Chọn Game ô ${slot + 1}")
                    .setView(box)
                    .setNeutralButton("Xóa ô này") { _, _ ->
                        Prefs.setGameSlot(this, slot, null)
                        renderGameSlots()
                        notifyIslandRefresh()
                    }
                    .setNegativeButton("Đóng", null)
                    .create()

                fun populate(filter: String) {
                    listContainer.removeAllViews()
                    val q = filter.trim().lowercase()
                    apps.filter { q.isEmpty() || it.first.lowercase().contains(q) }.forEach { (name, pkg, icon) ->
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(6), dp(10), dp(6), dp(10))
                            setOnClickListener {
                                Prefs.setGameSlot(this@MainActivity, slot, pkg)
                                renderGameSlots()
                                notifyIslandRefresh()
                                dialog.dismiss()
                            }
                        }
                        row.addView(ImageView(this).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(dp(34), dp(34)))
                        row.addView(TextView(this).apply {
                            text = name
                            textSize = 14f
                            setTextColor(Color.WHITE)
                            setPadding(dp(12), 0, 0, 0)
                        })
                        listContainer.addView(row)
                    }
                }

                populate("")
                search.doAfterTextChanged { populate(it?.toString().orEmpty()) }
                dialog.show()
            }
        }.start()
    }

    private fun renderTracks() {
        trackContainer.removeAllViews()
        val tracks = Prefs.getTracks(this)
        if (tracks.isEmpty()) {
            trackContainer.addView(TextView(this).apply {
                text = "Chưa có bài nhạc nào. Bấm '+ Thêm nhạc' để chọn file .mp3/.m4a trong máy."
                textSize = 12f
                setTextColor(Color.parseColor("#6B768A"))
                setPadding(dp(4), dp(6), dp(4), dp(6))
            })
            return
        }
        tracks.forEachIndexed { idx, track ->
            if (idx > 0) trackContainer.addView(divider())
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(8), dp(2), dp(8))
            }
            row.addView(TextView(this).apply {
                text = "♪  ${track.name}"
                textSize = 13f
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(TextView(this).apply {
                text = "✕"
                textSize = 14f
                setTextColor(Color.parseColor("#FF4D6A"))
                setPadding(dp(12), dp(4), dp(6), dp(4))
                setOnClickListener {
                    tracks.removeAt(idx)
                    Prefs.saveTracks(this@MainActivity, tracks)
                    renderTracks()
                    notifyIslandRefresh()
                }
            })
            trackContainer.addView(row)
        }
    }

    private fun queryFileName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx).substringBeforeLast('.')
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "Track"
    }

    private fun notifyIslandRefresh() {
        if (IslandService.isRunning) {
            startService(Intent(this, IslandService::class.java).setAction(IslandService.ACTION_REFRESH))
        }
    }

    private fun addPermRow(parent: LinearLayout, title: String, sub: String, onClick: () -> Unit): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(10), dp(2), dp(10))
            setOnClickListener { onClick() }
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = title
            textSize = 14f
            setTextColor(Color.WHITE)
        })
        col.addView(TextView(this).apply {
            text = sub
            textSize = 11f
            setTextColor(Color.parseColor("#6B768A"))
        })
        val badge = TextView(this).apply {
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(badge)
        parent.addView(row)
        return badge
    }

    private fun sectionTitle(text: String) = TextView(this).apply {
        this.text = text
        textSize = 11f
        letterSpacing = 0.08f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.parseColor("#6B768A"))
        setPadding(dp(4), dp(22), 0, 0)
    }

    private fun cardContainer() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = cardBg("#141821", 16, "#222A38", 1)
        setPadding(dp(14), dp(6), dp(14), dp(6))
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(Color.parseColor("#1E2533"))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1))
    }

    private fun cardBg(fill: String, radiusDp: Int, stroke: String, strokeDp: Int) = GradientDrawable().apply {
        setColor(Color.parseColor(fill))
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeDp > 0) setStroke(dp(strokeDp), Color.parseColor(stroke))
    }

    private fun circleBg(fill: String) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor(fill))
    }

    private fun lp(w: Int, h: Int, top: Int = 0) = LinearLayout.LayoutParams(w, h).apply {
        topMargin = dp(top)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
