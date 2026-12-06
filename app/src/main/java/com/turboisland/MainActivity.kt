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
import android.os.PowerManager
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
    private lateinit var permAccessBadge: TextView
    private lateinit var permNotifListenBadge: TextView
    private lateinit var permWriteBadge: TextView
    private lateinit var permDndBadge: TextView
    private lateinit var permBatteryBadge: TextView

    private lateinit var slotsRow: LinearLayout
    private lateinit var trackContainer: LinearLayout
    private lateinit var iosChip: TextView
    private lateinit var cyberChip: TextView
    private lateinit var acSingleChip: TextView
    private lateinit var acMultiChip: TextView
    private lateinit var chStyleRow: LinearLayout
    private lateinit var chColorRow: LinearLayout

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
        updateAutoClickModeChips()
        renderCrosshairSelectors()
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
            setPadding(dp(16), dp(20), dp(16), dp(30))
        }
        scroll.addView(root, MATCH_PARENT, WRAP_CONTENT)

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = "TurboIsland v2"
            textSize = 23f
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
        })
        titleCol.addView(TextView(this).apply {
            text = "Game Turbo • Auto Click • Dynamic Island"
            textSize = 11.5f
            setTextColor(Color.parseColor("#7D889B"))
        })
        header.addView(titleCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        val statusPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg("#141923", 20, "#232B3A", 1)
            setPadding(dp(11), dp(6), dp(11), dp(6))
        }
        statusDot = View(this).apply { background = circleBg("#5B6577") }
        statusLabel = TextView(this).apply {
            text = "Đang tắt"
            textSize = 11.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(dp(6), 0, 0, 0)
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
            setPadding(dp(16), dp(15), dp(16), dp(15))
            setOnClickListener { handleMasterToggle() }
        }
        root.addView(toggleBtn, lp(MATCH_PARENT, WRAP_CONTENT, top = 16))

        // 1. Modular Feature Selector
        root.addView(sectionTitle("CHỌN CHỨC NĂNG HIỆN TRONG MENU"))
        val featCard = cardContainer()
        Prefs.ALL_FEATURES.forEachIndexed { idx, spec ->
            if (idx > 0) featCard.addView(divider())
            featCard.addView(switchRow(
                spec.title,
                spec.desc,
                Prefs.isFeatureEnabled(this, spec.key)
            ) { checked ->
                Prefs.setFeatureEnabled(this, spec.key, checked)
                notifyIslandRefresh()
            })
        }
        root.addView(featCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // 2. Permissions
        root.addView(sectionTitle("QUYỀN HOẠT ĐỘNG"))
        val permCard = cardContainer()
        permOverlayBadge = addPermRow(permCard, "Hiển thị trên ứng dụng khác", "Bắt buộc để mở thanh đảo nổi") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        permCard.addView(divider())
        permAccessBadge = addPermRow(permCard, "Trợ năng (Accessibility)", "Cho Auto Click, Chống văng & Tự bật theo game") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        permCard.addView(divider())
        permNotifListenBadge = addPermRow(permCard, "Truy cập thông báo", "Cho tin nhắn nổi trên đảo & tên bài nhạc ngoài") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        permCard.addView(divider())
        permNotifBadge = addPermRow(permCard, "Thông báo dịch vụ nền", "Giữ tool chạy ổn định trên Android 13+") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permCard.addView(divider())
        permWriteBadge = addPermRow(permCard, "Chỉnh sửa cài đặt hệ thống", "Cho thanh chỉnh độ sáng trong menu") {
            startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
        }
        permCard.addView(divider())
        permDndBadge = addPermRow(permCard, "Không làm phiền (DND)", "Chặn thông báo hệ thống khi chơi game") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        permCard.addView(divider())
        permBatteryBadge = addPermRow(permCard, "Bỏ tối ưu hóa pin", "Giúp treo game lâu không bị hệ thống tắt") {
            runCatching {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }.onFailure {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
        root.addView(permCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // 3. 3 Quick Games + Auto-Launch
        root.addView(sectionTitle("3 GAME MỞ NHANH & TỰ BẬT"))
        slotsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(slotsRow, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        val autoLaunchCard = cardContainer()
        autoLaunchCard.addView(switchRow(
            "Tự động bật khi vào game",
            "Mở 1 trong 3 game trên là đảo tự hiện (cần bật Trợ năng)",
            Prefs.isAutoLaunch(this)
        ) { checked -> Prefs.setAutoLaunch(this, checked) })
        root.addView(autoLaunchCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // 4. Auto Click & Anti-AFK Settings
        root.addView(sectionTitle("CẤU HÌNH AUTO CLICK & CHỐNG VĂNG"))
        val acCard = cardContainer()
        val acModeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(6))
        }
        acSingleChip = chipBtn("Click 1 điểm") {
            Prefs.setAutoClickMode(this, Prefs.AC_MODE_SINGLE)
            updateAutoClickModeChips()
        }
        acMultiChip = chipBtn("Click nhiều điểm") {
            Prefs.setAutoClickMode(this, Prefs.AC_MODE_MULTI)
            updateAutoClickModeChips()
        }
        acModeRow.addView(acSingleChip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        acModeRow.addView(acMultiChip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        acCard.addView(acModeRow)
        acCard.addView(divider())
        acCard.addView(sliderRow(
            "Tốc độ Auto Click",
            min = 40,
            max = 2000,
            current = Prefs.getAutoClickIntervalMs(this).toInt(),
            unit = "ms"
        ) { v -> Prefs.setAutoClickIntervalMs(this, v.toLong()) })
        acCard.addView(divider())
        acCard.addView(sliderRow(
            "Chu kỳ chạm chống văng AFK",
            min = 10,
            max = 180,
            current = Prefs.getAntiAfkIntervalSec(this),
            unit = "giây"
        ) { v -> Prefs.setAntiAfkIntervalSec(this, v) })
        root.addView(acCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // 5. Crosshair Pro Settings
        root.addView(sectionTitle("TÂM NGẮM PRO"))
        val chCard = cardContainer()
        chStyleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(8))
        }
        chCard.addView(chStyleRow)
        chColorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(8))
        }
        chCard.addView(chColorRow)
        chCard.addView(divider())
        chCard.addView(sliderRow(
            "Kích thước tâm",
            min = 14,
            max = 64,
            current = Prefs.getCrosshairSizeDp(this),
            unit = "dp"
        ) { v ->
            Prefs.setCrosshairSizeDp(this, v)
            notifyIslandRefresh()
        })
        chCard.addView(sliderRow(
            "Dịch ngang (X)",
            min = -40,
            max = 40,
            current = Prefs.getCrosshairOffsetX(this),
            unit = "px"
        ) { v ->
            Prefs.setCrosshairOffsetX(this, v)
            notifyIslandRefresh()
        })
        chCard.addView(sliderRow(
            "Dịch dọc (Y)",
            min = -40,
            max = 40,
            current = Prefs.getCrosshairOffsetY(this),
            unit = "px"
        ) { v ->
            Prefs.setCrosshairOffsetY(this, v)
            notifyIslandRefresh()
        })
        root.addView(chCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // 6. Theme, Signature, Auto-Fade, Edge Snap
        root.addView(sectionTitle("GIAO DIỆN & HÀNH VI ĐẢO NỔI"))
        val themeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        iosChip = chipBtn("iOS Dynamic") {
            Prefs.setTheme(this, Prefs.THEME_IOS)
            updateThemeChips()
            notifyIslandRefresh()
        }
        cyberChip = chipBtn("Cyber Turbo") {
            Prefs.setTheme(this, Prefs.THEME_CYBER)
            updateThemeChips()
            notifyIslandRefresh()
        }
        themeRow.addView(iosChip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        themeRow.addView(cyberChip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        root.addView(themeRow, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        val islandCard = cardContainer()
        val sigRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val sigEdit = EditText(this).apply {
            hint = "Chữ ký trên đảo (VD: DEV ĐẠT)"
            setText(Prefs.getSignature(this@MainActivity))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B768A"))
            textSize = 13f
            setSingleLine(true)
        }
        val sigSave = TextView(this).apply {
            text = "Lưu"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#00E5A0"))
            background = cardBg("#102922", 10, "#00E5A0", 1)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener {
                Prefs.setSignature(this@MainActivity, sigEdit.text.toString())
                notifyIslandRefresh()
                Toast.makeText(this@MainActivity, "Đã cập nhật chữ ký", Toast.LENGTH_SHORT).show()
            }
        }
        sigRow.addView(sigEdit, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        sigRow.addView(sigSave)
        islandCard.addView(sigRow)
        islandCard.addView(divider())
        islandCard.addView(switchRow(
            "Tự làm mờ sau 5 giây (Auto-Fade)",
            "Giảm độ mờ khi không chạm để đỡ che game",
            Prefs.isAutoFade(this)
        ) { checked ->
            Prefs.setAutoFade(this, checked)
            notifyIslandRefresh()
        })
        islandCard.addView(sliderRow(
            "Độ rõ khi mờ",
            min = 20,
            max = 100,
            current = Prefs.getFadeOpacity(this),
            unit = "%"
        ) { v ->
            Prefs.setFadeOpacity(this, v)
            notifyIslandRefresh()
        })
        islandCard.addView(divider())
        islandCard.addView(switchRow(
            "Tự hít cạnh màn hình (Edge Snap)",
            "Thả tay sẽ tự hít gọn vào mép trái/phải hoặc tai thỏ",
            Prefs.isEdgeSnap(this)
        ) { checked -> Prefs.setEdgeSnap(this, checked) })
        root.addView(islandCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // 7. Music Playlist
        val musicHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        musicHeader.addView(
            sectionTitle("DANH SÁCH NHẠC MÁY").apply { setPadding(0, 0, 0, 0) },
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
        root.addView(musicHeader, lp(MATCH_PARENT, WRAP_CONTENT, top = 20))

        trackContainer = cardContainer()
        root.addView(trackContainer, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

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
        setBadge(permAccessBadge, TurboAccessibilityService.isConnected)
        setBadge(permNotifListenBadge, IslandNotificationListener.isConnected)
        val notifOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        setBadge(permNotifBadge, notifOk)
        setBadge(permWriteBadge, Settings.System.canWrite(this))
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        setBadge(permDndBadge, nm.isNotificationPolicyAccessGranted)
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        setBadge(permBatteryBadge, pm.isIgnoringBatteryOptimizations(packageName))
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
        styleSelectChip(iosChip, !isCyber, "#FFFFFF")
        styleSelectChip(cyberChip, isCyber, "#00E5A0")
    }

    private fun updateAutoClickModeChips() {
        val multi = Prefs.getAutoClickMode(this) == Prefs.AC_MODE_MULTI
        styleSelectChip(acSingleChip, !multi, "#00E5A0")
        styleSelectChip(acMultiChip, multi, "#00E5A0")
    }

    private fun renderCrosshairSelectors() {
        chStyleRow.removeAllViews()
        val curStyle = Prefs.getCrosshairStyle(this)
        val labels = listOf("Chữ thập", "Chấm", "Vòng", "Pro")
        labels.forEachIndexed { idx, label ->
            val chip = chipBtn(label) {
                Prefs.setCrosshairStyle(this, idx)
                renderCrosshairSelectors()
                notifyIslandRefresh()
            }
            styleSelectChip(chip, idx == curStyle, "#00E5A0")
            chStyleRow.addView(chip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (idx < labels.lastIndex) marginEnd = dp(6)
            })
        }

        chColorRow.removeAllViews()
        chColorRow.addView(TextView(this).apply {
            text = "Màu tâm:"
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, dp(10), 0)
        })
        val curColor = Prefs.getCrosshairColorIdx(this)
        Prefs.CROSSHAIR_COLORS.forEachIndexed { idx, colorInt ->
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(colorInt)
                    if (idx == curColor) setStroke(dp(3), Color.WHITE)
                }
                setOnClickListener {
                    Prefs.setCrosshairColorIdx(this@MainActivity, idx)
                    renderCrosshairSelectors()
                    notifyIslandRefresh()
                }
            }
            chColorRow.addView(dot, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(10) })
        }
    }

    private fun styleSelectChip(v: TextView, active: Boolean, accentHex: String) {
        v.background = cardBg(if (active) "#162624" else "#121620", 12, if (active) accentHex else "#232B3A", 1)
        v.setTextColor(if (active) Color.parseColor(accentHex) else Color.parseColor("#7D889B"))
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
            card.addView(iconView, LinearLayout.LayoutParams(dp(38), dp(38)))
            card.addView(labelView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            slotsRow.addView(card, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (slot < 2) marginEnd = dp(10)
            })
        }
    }

    private fun openAppPicker(slot: Int) {
        val loading = AlertDialog.Builder(this).setTitle("Đang tải danh sách app...").setCancelable(true).show()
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
                text = "Chưa thêm nhạc máy. Tool sẽ tự động điều khiển Spotify / YouTube Music bên ngoài."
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

    private fun switchRow(title: String, sub: String, checked: Boolean, onToggle: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(9), dp(2), dp(9))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = title
            textSize = 13.5f
            setTextColor(Color.WHITE)
        })
        col.addView(TextView(this).apply {
            text = sub
            textSize = 11f
            setTextColor(Color.parseColor("#6B768A"))
        })
        val sw = Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
        }
        row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        row.addView(sw)
        return row
    }

    private fun sliderRow(label: String, min: Int, max: Int, current: Int, unit: String, onChanged: (Int) -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val valTv = TextView(this).apply {
            text = "$current $unit"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#00E5A0"))
        }
        top.addView(TextView(this).apply {
            text = label
            textSize = 12.5f
            setTextColor(Color.parseColor("#CBD5E1"))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        top.addView(valTv)
        val seek = SeekBar(this).apply {
            this.max = max - min
            progress = (current - min).coerceIn(0, max - min)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = p + min
                    valTv.text = "$v $unit"
                    if (fromUser) onChanged(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        box.addView(top)
        box.addView(seek)
        return box
    }

    private fun addPermRow(parent: LinearLayout, title: String, sub: String, onClick: () -> Unit): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(9), dp(2), dp(9))
            setOnClickListener { onClick() }
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = title
            textSize = 13.5f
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

    private fun chipBtn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 12.5f
        setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(11), dp(10), dp(11))
        setOnClickListener { onClick() }
    }

    private fun sectionTitle(text: String) = TextView(this).apply {
        this.text = text
        textSize = 11f
        letterSpacing = 0.08f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.parseColor("#6B768A"))
        setPadding(dp(4), dp(20), 0, 0)
    }

    private fun cardContainer() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = cardBg("#141821", 16, "#222A38", 1)
        setPadding(dp(14), dp(5), dp(14), dp(5))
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
