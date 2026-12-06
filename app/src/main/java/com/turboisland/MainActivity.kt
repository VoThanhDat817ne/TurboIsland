package com.turboisland

import android.Manifest
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.DocumentsContract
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
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_OPEN_TAB = "extra_open_tab"
        private const val REQ_SHIZUKU = 2026
    }

    private lateinit var toggleBtn: TextView
    private lateinit var statusDot: View
    private lateinit var statusLabel: TextView

    // Top Navigation Tabs
    private lateinit var tabToolBtn: TextView
    private lateinit var tabModBtn: TextView
    private lateinit var toolTabView: LinearLayout
    private lateinit var modTabView: LinearLayout
    private var currentTab = 0

    // Tool tab views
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

    // Mod Skin tab views
    private lateinit var modAccessStatusText: TextView
    private lateinit var modRootBtn: TextView
    private lateinit var modShizukuBtn: TextView
    private lateinit var modSafBtn: TextView
    private lateinit var modProgressBanner: TextView
    private lateinit var subAutoBtn: TextView
    private lateinit var subInstalledBtn: TextView
    private lateinit var subZipBtn: TextView
    private lateinit var subAutoView: LinearLayout
    private lateinit var subInstalledView: LinearLayout
    private lateinit var subZipView: LinearLayout
    private var currentModSubTab = 0

    // Auto-Mod local catalog views
    private lateinit var autoCatalogSummary: TextView
    private lateinit var autoHeroSearch: EditText
    private lateinit var autoHeroContainer: LinearLayout
    private lateinit var autoScopeDefaultChip: TextView
    private lateinit var autoScopeAllChip: TextView
    private var autoModAllSkins = false
    private var localCatalog: LocalCatalogResult? = null

    private lateinit var installedModsContainer: LinearLayout
    private lateinit var onlineCatalogContainer: LinearLayout
    private lateinit var catalogUrlInput: EditText
    private lateinit var catalogSearchInput: EditText
    private var cachedOnlineSkins: List<OnlineSkinItem> = emptyList()
    private var isModBusy = false

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                ModSkinManager.ensureShizukuBound(this)
                updateModAccessStatus()
            }
        }
    }

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQ_SHIZUKU) {
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                ModSkinManager.ensureShizukuBound(this)
                Toast.makeText(this, "Đã kết nối Shizuku thành công!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Bạn chưa cấp quyền Shizuku", Toast.LENGTH_SHORT).show()
            }
            updateModAccessStatus()
        }
    }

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

    private val safTreePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
        Prefs.setSafTreeUri(this, uri.toString())
        updateModAccessStatus()
        Toast.makeText(this, "Đã lưu quyền thư mục SAF", Toast.LENGTH_SHORT).show()
    }

    private val modZipPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        promptInstallLocalZip(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())

        runCatching {
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
            Shizuku.addRequestPermissionResultListener(shizukuPermListener)
        }
        IslandBus.onStateChanged = { runOnUiThread { updateToggleUi() } }
        IslandBus.onOpenTabRequested = { tab -> runOnUiThread { switchTab(tab) } }
        IslandBus.onShizukuChanged = { runOnUiThread { if (!isFinishing && !isDestroyed) updateModAccessStatus() } }

        val initTab = intent?.getIntExtra(EXTRA_OPEN_TAB, 0) ?: 0
        switchTab(initTab)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val tab = intent.getIntExtra(EXTRA_OPEN_TAB, currentTab)
        switchTab(tab)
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
        updateModAccessStatus()
        renderInstalledMods()
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching {
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
            Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        }
        IslandBus.onStateChanged = null
        IslandBus.onOpenTabRequested = null
        IslandBus.onShizukuChanged = null
    }

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0A0C10"))
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(32))
        }
        scroll.addView(root, MATCH_PARENT, WRAP_CONTENT)

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = "TurboIsland v4.1"
            textSize = 23f
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
        })
        titleCol.addView(TextView(this).apply {
            text = "Game Turbo • Auto-Mod Skin LQ • Dynamic Island"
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
        root.addView(toggleBtn, lp(MATCH_PARENT, WRAP_CONTENT, top = 14))

        // Main Section Switcher (Tool Game vs Mod Skin LQ)
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = cardBg("#121620", 14, "#232B3A", 1)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        tabToolBtn = TextView(this).apply {
            text = "⚡ Tool Game"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { switchTab(0) }
        }
        tabModBtn = TextView(this).apply {
            text = "🎨 Mod Skin LQ"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { switchTab(1) }
        }
        tabRow.addView(tabToolBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        tabRow.addView(tabModBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(tabRow, lp(MATCH_PARENT, WRAP_CONTENT, top = 14))

        toolTabView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        modTabView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        buildToolTabContent(toolTabView)
        buildModTabContent(modTabView)

        root.addView(toolTabView, lp(MATCH_PARENT, WRAP_CONTENT, top = 4))
        root.addView(modTabView, lp(MATCH_PARENT, WRAP_CONTENT, top = 4))

        return scroll
    }

    private fun switchTab(index: Int) {
        currentTab = if (index == 1) 1 else 0
        toolTabView.visibility = if (currentTab == 0) View.VISIBLE else View.GONE
        modTabView.visibility = if (currentTab == 1) View.VISIBLE else View.GONE

        tabToolBtn.background = if (currentTab == 0) cardBg("#00E5A0", 10, "#00E5A0", 0) else null
        tabToolBtn.setTextColor(if (currentTab == 0) Color.parseColor("#06130E") else Color.parseColor("#94A3B8"))

        tabModBtn.background = if (currentTab == 1) cardBg("#00E5A0", 10, "#00E5A0", 0) else null
        tabModBtn.setTextColor(if (currentTab == 1) Color.parseColor("#06130E") else Color.parseColor("#94A3B8"))

        if (currentTab == 1) {
            updateModAccessStatus()
            renderInstalledMods()
        }
    }

    // ==================== TAB 1: TOOL GAME ====================
    private fun buildToolTabContent(parent: LinearLayout) {
        // 1. Modular Feature Selector
        parent.addView(sectionTitle("CHỌN CHỨC NĂNG HIỆN TRONG MENU"))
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
        parent.addView(featCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // 2. Permissions
        parent.addView(sectionTitle("QUYỀN HOẠT ĐỘNG"))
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
        parent.addView(permCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // 3. 3 Quick Games + Auto-Launch
        parent.addView(sectionTitle("3 GAME MỞ NHANH & TỰ BẬT"))
        slotsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        parent.addView(slotsRow, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        val autoLaunchCard = cardContainer()
        autoLaunchCard.addView(switchRow(
            "Tự động bật khi vào game",
            "Mở 1 trong 3 game trên là đảo tự hiện (cần bật Trợ năng)",
            Prefs.isAutoLaunch(this)
        ) { checked -> Prefs.setAutoLaunch(this, checked) })
        parent.addView(autoLaunchCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // 4. Auto Click & Anti-AFK Settings
        parent.addView(sectionTitle("CẤU HÌNH AUTO CLICK & CHỐNG VĂNG"))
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
        parent.addView(acCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // 5. Crosshair Pro Settings
        parent.addView(sectionTitle("TÂM NGẮM PRO"))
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
        parent.addView(chCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        // 6. Theme, Signature, Auto-Fade, Edge Snap
        parent.addView(sectionTitle("GIAO DIỆN & HÀNH VI ĐẢO NỔI"))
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
        parent.addView(themeRow, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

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
        parent.addView(islandCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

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
        parent.addView(musicHeader, lp(MATCH_PARENT, WRAP_CONTENT, top = 20))

        trackContainer = cardContainer()
        parent.addView(trackContainer, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))
    }

    // ==================== TAB 2: MOD SKIN LIÊN QUÂN (v4.0 AUTO-MOD) ====================
    private fun buildModTabContent(parent: LinearLayout) {
        modProgressBanner = TextView(this).apply {
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#00E5A0"))
            background = cardBg("#0F2922", 14, "#00E5A0", 1)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            visibility = View.GONE
        }
        parent.addView(modProgressBanner, lp(MATCH_PARENT, WRAP_CONTENT, top = 12))

        // Compact Connection Bar (Shizuku + SAF)
        val accessCard = cardContainer()
        modAccessStatusText = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(2), dp(8), dp(2), dp(6))
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        accessCard.addView(modAccessStatusText)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(8))
        }
        modRootBtn = chipBtn("Root (su)") {
            Thread {
                val ok = ModSkinManager.isRootAvailable(forceRecheck = true)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    Toast.makeText(
                        this,
                        if (ok) "Đã nhận quyền Root (su) — vượt khóa 700/760!" else "Chưa có quyền Root (Hãy bật Root trong Virtual Master)",
                        Toast.LENGTH_LONG
                    ).show()
                    updateModAccessStatus()
                }
            }.start()
        }
        modShizukuBtn = chipBtn("Shizuku") {
            if (!ModSkinManager.isShizukuRunning(this)) {
                Toast.makeText(this, "Chưa nhận tín hiệu Shizuku — hãy mở app Shizuku kiểm tra", Toast.LENGTH_LONG).show()
            } else {
                val ok = ModSkinManager.requestShizukuPermission(this, REQ_SHIZUKU)
                if (ok) Toast.makeText(this, "Shizuku đã sẵn sàng!", Toast.LENGTH_SHORT).show()
                updateModAccessStatus()
            }
        }
        modSafBtn = chipBtn("SAF") { openSafForAov() }
        btnRow.addView(modRootBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        btnRow.addView(modShizukuBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(2); marginEnd = dp(2) })
        btnRow.addView(modSafBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 0.8f).apply { marginStart = dp(4) })
        accessCard.addView(btnRow)
        parent.addView(accessCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 12))

        // 3 Clean Sub-tabs: Auto-Mod | Đang cài | ZIP & Kho
        val subRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = cardBg("#10141D", 12, "#222A38", 1)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        subAutoBtn = subTabChip("Auto-Mod") { switchModSubTab(0) }
        subInstalledBtn = subTabChip("Đang cài") { switchModSubTab(1) }
        subZipBtn = subTabChip("ZIP & Kho") { switchModSubTab(2) }
        subRow.addView(subAutoBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(3) })
        subRow.addView(subInstalledBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(3) })
        subRow.addView(subZipBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        parent.addView(subRow, lp(MATCH_PARENT, WRAP_CONTENT, top = 12))

        subAutoView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        subInstalledView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        subZipView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }

        buildAutoModSubTab(subAutoView)
        buildInstalledSubTab(subInstalledView)
        buildZipAndOnlineSubTab(subZipView)

        parent.addView(subAutoView, lp(MATCH_PARENT, WRAP_CONTENT, top = 4))
        parent.addView(subInstalledView, lp(MATCH_PARENT, WRAP_CONTENT, top = 4))
        parent.addView(subZipView, lp(MATCH_PARENT, WRAP_CONTENT, top = 4))

        switchModSubTab(0)
    }

    private fun switchModSubTab(index: Int) {
        currentModSubTab = index
        subAutoView.visibility = if (index == 0) View.VISIBLE else View.GONE
        subInstalledView.visibility = if (index == 1) View.VISIBLE else View.GONE
        subZipView.visibility = if (index == 2) View.VISIBLE else View.GONE

        listOf(subAutoBtn, subInstalledBtn, subZipBtn).forEachIndexed { idx, btn ->
            val active = idx == index
            btn.background = if (active) cardBg("#162B24", 9, "#00E5A0", 1) else null
            btn.setTextColor(Color.parseColor(if (active) "#00E5A0" else "#8A96A8"))
        }
        if (index == 1) renderInstalledMods()
    }

    private fun buildAutoModSubTab(parent: LinearLayout) {
        parent.addView(sectionTitle("AUTO-MOD TRỰC TIẾP TỪ TÀI NGUYÊN GAME"))
        val card = cardContainer()

        autoCatalogSummary = TextView(this).apply {
            text = "Quét thẳng danh sách tướng & toàn bộ skin từ file heroSkin.bytes trong máy — không cần tải file ZIP lẻ."
            textSize = 11.5f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(2), dp(8), dp(2), dp(8))
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        card.addView(autoCatalogSummary)

        val scanBtn = TextView(this).apply {
            text = "⚡ QUÉT TOÀN BỘ TƯỚNG & SKIN TRONG MÁY"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#06130E"))
            background = cardBg("#00E5A0", 12, "#00E5A0", 0)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { startScanLocalCatalog() }
        }
        card.addView(scanBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })

        val scopeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(8))
        }
        autoScopeDefaultChip = chipBtn("Đè Skin Mặc định") {
            autoModAllSkins = false
            updateAutoScopeChips()
        }
        autoScopeAllChip = chipBtn("Đè Tất cả ô Skin") {
            autoModAllSkins = true
            updateAutoScopeChips()
        }
        scopeRow.addView(autoScopeDefaultChip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        scopeRow.addView(autoScopeAllChip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        card.addView(scopeRow)
        updateAutoScopeChips()

        autoHeroSearch = EditText(this).apply {
            hint = "Tìm tên tướng (VD: Tulen, Nakroth, Lauriel, Violet...)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B768A"))
            textSize = 13f
            setSingleLine(true)
            visibility = View.GONE
            doAfterTextChanged { renderLocalHeroes() }
        }
        card.addView(autoHeroSearch)

        autoHeroContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(autoHeroContainer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        parent.addView(card, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        parent.addView(TextView(this).apply {
            text = "Mẹo: Đóng hẳn Liên Quân trước khi Mod. Trong game nhớ chọn đúng ô Mặc định (hoặc ô bất kỳ nếu bật Đè Tất cả) rồi vào Đấu tập test trước trên acc phụ."
            textSize = 11.5f
            setTextColor(Color.parseColor("#6B768A"))
            setPadding(dp(4), dp(10), dp(4), 0)
            setLineSpacing(dp(2).toFloat(), 1f)
        })
    }

    private fun updateAutoScopeChips() {
        styleSelectChip(autoScopeDefaultChip, !autoModAllSkins, "#00E5A0")
        styleSelectChip(autoScopeAllChip, autoModAllSkins, "#00E5A0")
    }

    private fun startScanLocalCatalog() {
        if (isModBusy) return
        isModBusy = true
        modProgressBanner.visibility = View.VISIBLE
        modProgressBanner.setTextColor(Color.parseColor("#00E5A0"))
        modProgressBanner.text = "Đang quét thư mục Liên Quân..."

        Thread {
            val res = AutoModEngine.scanLocalCatalog(this) { msg ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) modProgressBanner.text = msg
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                isModBusy = false
                res.onSuccess { cat ->
                    localCatalog = cat
                    modProgressBanner.visibility = View.GONE
                    val langNote = if (cat.hasLangMap) "Tiếng Việt đầy đủ" else "Tên ID dự phòng"
                    autoCatalogSummary.text = "Bản ${cat.gameVersion} • ${cat.heroes.size} tướng • ${cat.totalSkins} trang phục ($langNote)"
                    autoCatalogSummary.setTextColor(Color.parseColor("#00E5A0"))
                    autoHeroSearch.visibility = View.VISIBLE
                    renderLocalHeroes()
                }.onFailure { err ->
                    modProgressBanner.setTextColor(Color.parseColor("#FF4D6A"))
                    modProgressBanner.text = "Lỗi quét: ${err.message}"
                }
            }
        }.start()
    }

    private fun renderLocalHeroes() {
        autoHeroContainer.removeAllViews()
        val cat = localCatalog ?: return
        val q = autoHeroSearch.text?.toString()?.trim()?.lowercase().orEmpty()
        val filtered = cat.heroes.filter { h ->
            q.isEmpty() ||
                h.heroName.lowercase().contains(q) ||
                h.heroId.toString() == q ||
                h.skins.any { it.skinName.lowercase().contains(q) }
        }

        if (filtered.isEmpty()) {
            autoHeroContainer.addView(TextView(this).apply {
                text = "Không thấy tướng hoặc skin nào khớp '$q'."
                textSize = 12f
                setTextColor(Color.parseColor("#6B768A"))
                setPadding(dp(2), dp(8), dp(2), dp(8))
            })
            return
        }

        val activeHeroIds = Prefs.getInstalledMods(this).map { it.autoHeroId }.toSet()
        val displayList = if (q.isEmpty()) filtered.take(60) else filtered

        displayList.forEachIndexed { idx, hero ->
            if (idx > 0) autoHeroContainer.addView(divider())
            val isModded = hero.heroId in activeHeroIds
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(10), dp(2), dp(10))
                setOnClickListener { openHeroSkinPicker(hero) }
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this).apply {
                text = if (isModded) "${hero.heroName}  • Đang Mod" else hero.heroName
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (isModded) Color.parseColor("#00E5A0") else Color.WHITE)
            })
            col.addView(TextView(this).apply {
                text = "ID ${hero.heroId} • ${hero.skins.count { it.skinIdx > 0 }} trang phục có sẵn"
                textSize = 11f
                setTextColor(Color.parseColor("#7D889B"))
            })
            val pickBtn = TextView(this).apply {
                text = "Chọn Skin ▸"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#00E5A0"))
                background = cardBg("#102922", 10, "#1A4D3E", 1)
                setPadding(dp(10), dp(7), dp(10), dp(7))
            }
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
            row.addView(pickBtn)
            autoHeroContainer.addView(row)
        }

        if (q.isEmpty() && filtered.size > 60) {
            autoHeroContainer.addView(TextView(this).apply {
                text = "Đang hiện 60/${filtered.size} tướng. Gõ tên tướng vào ô tìm kiếm phía trên để lọc nhanh."
                textSize = 11f
                setTextColor(Color.parseColor("#6B768A"))
                setPadding(dp(2), dp(10), dp(2), dp(8))
            })
        }
    }

    private fun openHeroSkinPicker(hero: LocalHeroEntry) {
        val skins = hero.skins.filter { it.skinIdx > 0 }
        if (skins.isEmpty()) {
            Toast.makeText(this, "Tướng này chưa có trang phục phụ", Toast.LENGTH_SHORT).show()
            return
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(8))
        }
        val search = EditText(this).apply {
            hint = "Tìm skin của ${hero.heroName}..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#7D889B"))
            setSingleLine(true)
        }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(listBox) }
        box.addView(search)
        box.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, dp(360)).apply { topMargin = dp(8) })

        val dialog = AlertDialog.Builder(this)
            .setTitle("${hero.heroName} (${skins.size} skin)")
            .setView(box)
            .setNegativeButton("Đóng", null)
            .create()

        fun populate(filter: String) {
            listBox.removeAllViews()
            val q = filter.trim().lowercase()
            skins.filter { q.isEmpty() || it.skinName.lowercase().contains(q) || it.skinIdx.toString() == q }
                .forEachIndexed { idx, skin ->
                    if (idx > 0) listBox.addView(divider())
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(4), dp(11), dp(4), dp(11))
                        setOnClickListener {
                            dialog.dismiss()
                            val srcIdx = if (autoModAllSkins) -1 else 0
                            runModTask("Đang Auto-Mod ${hero.heroName} → ${skin.skinName}...") { update ->
                                AutoModEngine.applyAutoMod(this@MainActivity, hero, skin, srcIdx, update)
                            }
                        }
                    }
                    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    col.addView(TextView(this).apply {
                        text = skin.skinName
                        textSize = 13.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.WHITE)
                    })
                    col.addView(TextView(this).apply {
                        text = "Bậc #${skin.skinIdx} • ID ${skin.skinFullId}"
                        textSize = 11f
                        setTextColor(Color.parseColor("#7D889B"))
                    })
                    val modNow = TextView(this).apply {
                        text = "Mod"
                        textSize = 12f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor("#06130E"))
                        background = cardBg("#00E5A0", 9, "#00E5A0", 0)
                        setPadding(dp(12), dp(6), dp(12), dp(6))
                    }
                    row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
                    row.addView(modNow)
                    listBox.addView(row)
                }
        }
        populate("")
        search.doAfterTextChanged { populate(it?.toString().orEmpty()) }
        dialog.show()
    }

    private fun buildInstalledSubTab(parent: LinearLayout) {
        val instHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        instHeader.addView(
            sectionTitle("MOD ĐANG CÀI & BACKUP GỐC").apply { setPadding(0, 0, 0, 0) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        )
        val restoreAllBtn = TextView(this).apply {
            text = "↺ Gỡ hết về zin"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FF4D6A"))
            background = cardBg("#2B141C", 12, "#FF4D6A", 1)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { confirmUninstallAll() }
        }
        instHeader.addView(restoreAllBtn)
        parent.addView(instHeader, lp(MATCH_PARENT, WRAP_CONTENT, top = 16))

        installedModsContainer = cardContainer()
        parent.addView(installedModsContainer, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))
    }

    private fun buildZipAndOnlineSubTab(parent: LinearLayout) {
        parent.addView(sectionTitle("CÀI MOD TỪ FILE .ZIP (TỰ KHỚP PHIÊN BẢN)"))
        val localCard = cardContainer()
        localCard.addView(TextView(this).apply {
            text = "Tự động đổi thư mục phiên bản cũ trong file ZIP (VD: 1.57.1) khớp sang bản Liên Quân đang chạy trên máy và bỏ qua version.txt cũ."
            textSize = 11.5f
            setTextColor(Color.parseColor("#8A96A8"))
            setPadding(dp(2), dp(8), dp(2), dp(8))
            setLineSpacing(dp(2).toFloat(), 1f)
        })
        val pickZipBtn = TextView(this).apply {
            text = "+ CHỌN FILE .ZIP MOD SKIN"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#06130E"))
            background = cardBg("#00E5A0", 12, "#00E5A0", 0)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                if (isModBusy) return@setOnClickListener
                modZipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
            }
        }
        localCard.addView(pickZipBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
        parent.addView(localCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))

        parent.addView(sectionTitle("KHO SKIN ONLINE (TỪ LINK JSON)"))
        val onlineCard = cardContainer()
        catalogUrlInput = EditText(this).apply {
            hint = "Dán link raw JSON (VD: https://.../skins.json)"
            setText(Prefs.getModCatalogUrl(this@MainActivity))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B768A"))
            textSize = 12.5f
            setSingleLine(true)
        }
        onlineCard.addView(catalogUrlInput)

        val onlineActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(8))
        }
        val fetchBtn = chipBtn("⬇ Tải danh sách") {
            val url = catalogUrlInput.text.toString().trim()
            if (url.isEmpty()) {
                Toast.makeText(this, "Hãy dán link JSON danh sách skin trước", Toast.LENGTH_SHORT).show()
                return@chipBtn
            }
            Prefs.setModCatalogUrl(this, url)
            loadOnlineCatalog(url)
        }.apply { styleSelectChip(this, true, "#00E5A0") }
        val sampleBtn = chipBtn("📋 Copy mẫu JSON") { copySampleJson() }
            .apply { styleSelectChip(this, false, "#00E5A0") }
        onlineActions.addView(fetchBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.3f).apply { marginEnd = dp(6) })
        onlineActions.addView(sampleBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        onlineCard.addView(onlineActions)

        catalogSearchInput = EditText(this).apply {
            hint = "Tìm tên tướng hoặc tên skin..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B768A"))
            textSize = 12.5f
            setSingleLine(true)
            visibility = View.GONE
            doAfterTextChanged { renderOnlineCatalog() }
        }
        onlineCard.addView(catalogSearchInput)

        onlineCatalogContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        onlineCard.addView(onlineCatalogContainer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        parent.addView(onlineCard, lp(MATCH_PARENT, WRAP_CONTENT, top = 8))
    }

    private fun subTabChip(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(6), dp(9), dp(6), dp(9))
        setOnClickListener { onClick() }
    }

    private fun updateModAccessStatus() {
        val aovInstalled = ModSkinManager.isAovInstalled(this)
        val mode = ModSkinManager.detectAccessMode(this)
        val shizukuRunning = ModSkinManager.isShizukuRunning(this)
        val modCount = Prefs.getInstalledMods(this).size
        subInstalledBtn.text = if (modCount > 0) "Đang cài ($modCount)" else "Đang cài"

        val gameLine = if (aovInstalled) "• Liên Quân: Đã cài đặt" else "• Liên Quân: Chưa thấy trên máy"
        val modeLine = when (mode) {
            ModSkinManager.AccessMode.ROOT -> "• Root (su): Đã sẵn sàng (Vượt khóa 700/760)"
            ModSkinManager.AccessMode.SHIZUKU -> "• Shizuku: Đã kết nối sẵn sàng"
            ModSkinManager.AccessMode.SAF -> "• SAF: Đã cấp quyền Android/data"
            ModSkinManager.AccessMode.NONE -> if (shizukuRunning) {
                "• Shizuku đang chạy — bấm 'Shizuku' hoặc bật Root"
            } else {
                "• Chưa kết nối (Bấm 'Root (su)' trong Virtual Master)"
            }
        }
        modAccessStatusText.text = "$gameLine\n$modeLine"
        styleSelectChip(modRootBtn, mode == ModSkinManager.AccessMode.ROOT, "#00E5A0")
        styleSelectChip(modShizukuBtn, mode == ModSkinManager.AccessMode.SHIZUKU, "#00E5A0")
        styleSelectChip(modSafBtn, ModSkinManager.hasValidSaf(this), "#38BDF8")
    }

    private fun openSafForAov() {
        val hintUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:Android/data/com.garena.game.kgvn"
            )
        } else {
            null
        }
        runCatching { safTreePicker.launch(hintUri) }
            .onFailure {
                Toast.makeText(
                    this,
                    "Android 14/15 chặn chọn Android/data trực tiếp — hãy dùng Shizuku ở nút bên cạnh",
                    Toast.LENGTH_LONG
                ).show()
            }
    }

    private fun promptInstallLocalZip(uri: Uri) {
        val rawName = queryFileName(uri)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(4))
        }
        val heroInput = EditText(this).apply {
            hint = "Tên tướng (VD: Nakroth, Lauriel...)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B768A"))
            setSingleLine(true)
        }
        val nameInput = EditText(this).apply {
            hint = "Tên trang phục"
            setText(rawName)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B768A"))
            setSingleLine(true)
        }
        box.addView(heroInput)
        box.addView(nameInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })

        AlertDialog.Builder(this)
            .setTitle("Cài gói Mod Skin")
            .setView(box)
            .setPositiveButton("Backup & Cài") { _, _ ->
                runModTask("Đang chuẩn bị cài mod...") { updateStatus ->
                    ModSkinManager.installFromLocalUri(
                        ctx = this,
                        uri = uri,
                        hero = heroInput.text.toString().trim(),
                        name = nameInput.text.toString().trim(),
                        onProgress = updateStatus
                    )
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun loadOnlineCatalog(url: String) {
        onlineCatalogContainer.removeAllViews()
        onlineCatalogContainer.addView(TextView(this).apply {
            text = "Đang tải danh sách skin từ server..."
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(2), dp(8), dp(2), dp(8))
        })
        Thread {
            val res = ModSkinManager.fetchOnlineCatalog(url)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                res.onSuccess { list ->
                    cachedOnlineSkins = list
                    catalogSearchInput.visibility = if (list.isNotEmpty()) View.VISIBLE else View.GONE
                    renderOnlineCatalog()
                }.onFailure { err ->
                    onlineCatalogContainer.removeAllViews()
                    onlineCatalogContainer.addView(TextView(this).apply {
                        text = "Lỗi tải danh sách: ${err.message}"
                        textSize = 12f
                        setTextColor(Color.parseColor("#FF4D6A"))
                        setPadding(dp(2), dp(8), dp(2), dp(8))
                    })
                }
            }
        }.start()
    }

    private fun renderOnlineCatalog() {
        onlineCatalogContainer.removeAllViews()
        if (cachedOnlineSkins.isEmpty()) {
            onlineCatalogContainer.addView(TextView(this).apply {
                text = "Chưa có dữ liệu kho online. Dán link JSON của bạn rồi bấm 'Tải danh sách'."
                textSize = 12f
                setTextColor(Color.parseColor("#6B768A"))
                setPadding(dp(2), dp(6), dp(2), dp(8))
            })
            return
        }
        val q = catalogSearchInput.text?.toString()?.trim()?.lowercase().orEmpty()
        val filtered = cachedOnlineSkins.filter {
            q.isEmpty() || it.hero.lowercase().contains(q) || it.name.lowercase().contains(q)
        }
        if (filtered.isEmpty()) {
            onlineCatalogContainer.addView(TextView(this).apply {
                text = "Không tìm thấy skin khớp từ khóa '$q'."
                textSize = 12f
                setTextColor(Color.parseColor("#6B768A"))
                setPadding(dp(2), dp(8), dp(2), dp(8))
            })
            return
        }
        filtered.forEachIndexed { idx, item ->
            if (idx > 0) onlineCatalogContainer.addView(divider())
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(10), dp(2), dp(10))
            }
            val infoCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            infoCol.addView(TextView(this).apply {
                text = "${item.hero} — ${item.name}"
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
            })
            infoCol.addView(TextView(this).apply {
                text = "Bản ${item.version} • ${item.size}"
                textSize = 11f
                setTextColor(Color.parseColor("#7D889B"))
            })
            val installBtn = TextView(this).apply {
                text = "Tải & Cài"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#00E5A0"))
                background = cardBg("#102922", 10, "#00E5A0", 1)
                setPadding(dp(11), dp(7), dp(11), dp(7))
                setOnClickListener {
                    if (isModBusy) return@setOnClickListener
                    runModTask("Đang tải ${item.name}...") { updateStatus ->
                        ModSkinManager.downloadAndInstallSkin(this@MainActivity, item, updateStatus)
                    }
                }
            }
            row.addView(infoCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
            row.addView(installBtn)
            onlineCatalogContainer.addView(row)
        }
    }

    private fun renderInstalledMods() {
        installedModsContainer.removeAllViews()
        val list = Prefs.getInstalledMods(this)
        if (list.isEmpty()) {
            installedModsContainer.addView(TextView(this).apply {
                text = "Trạng thái: Game đang ở bản gốc (Zin) — chưa cài mod nào."
                textSize = 12f
                setTextColor(Color.parseColor("#6B768A"))
                setPadding(dp(2), dp(8), dp(2), dp(8))
            })
            return
        }
        val fmt = SimpleDateFormat("HH:mm dd/MM", Locale.getDefault())
        list.forEachIndexed { idx, mod ->
            if (idx > 0) installedModsContainer.addView(divider())
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(10), dp(2), dp(10))
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this).apply {
                text = "${mod.hero} • ${mod.name}"
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#00E5A0"))
            })
            val timeStr = if (mod.installedAt > 0) fmt.format(Date(mod.installedAt)) else ""
            col.addView(TextView(this).apply {
                text = "${mod.files.size} file (${mod.source}) • $timeStr"
                textSize = 11f
                setTextColor(Color.parseColor("#8A96A8"))
            })
            val removeBtn = TextView(this).apply {
                text = "Gỡ về zin"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#FF4D6A"))
                background = cardBg("#2B141C", 10, "#FF4D6A", 1)
                setPadding(dp(10), dp(7), dp(10), dp(7))
                setOnClickListener {
                    if (isModBusy) return@setOnClickListener
                    runModTask("Đang gỡ ${mod.name}...") { updateStatus ->
                        ModSkinManager.uninstallMod(this@MainActivity, mod, updateStatus)
                    }
                }
            }
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
            row.addView(removeBtn)
            installedModsContainer.addView(row)
        }
    }

    private fun confirmUninstallAll() {
        val list = Prefs.getInstalledMods(this)
        if (list.isEmpty()) {
            Toast.makeText(this, "Không có mod nào đang cài", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Gỡ toàn bộ Mod về gốc?")
            .setMessage("Tool sẽ khôi phục lại toàn bộ ${list.size} gói mod từ bản sao lưu gốc.")
            .setPositiveButton("Gỡ tất cả") { _, _ ->
                runModTask("Đang khôi phục toàn bộ file gốc...") { updateStatus ->
                    ModSkinManager.uninstallAllMods(this, updateStatus)
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun <T> runModTask(initialMsg: String, block: (updateStatus: (String) -> Unit) -> Result<T>) {
        if (isModBusy) return
        isModBusy = true
        modProgressBanner.visibility = View.VISIBLE
        modProgressBanner.setTextColor(Color.parseColor("#00E5A0"))
        modProgressBanner.text = initialMsg

        Thread {
            val res = block { msg ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) modProgressBanner.text = msg
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                isModBusy = false
                res.onSuccess {
                    modProgressBanner.visibility = View.GONE
                    updateModAccessStatus()
                    renderInstalledMods()
                    renderLocalHeroes()
                    notifyIslandRefresh()
                    Toast.makeText(this, "Hoàn tất thành công!", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    modProgressBanner.setTextColor(Color.parseColor("#FF4D6A"))
                    modProgressBanner.text = "Lỗi: ${err.message}"
                }
            }
        }.start()
    }

    private fun copySampleJson() {
        val arr = JSONArray()
        arr.put(
            JSONObject()
                .put("id", "nakroth_thu_ve_than")
                .put("hero", "Nakroth")
                .put("name", "Thứ Nguyên Vệ Thần")
                .put("version", "1.56")
                .put("size", "18.5 MB")
                .put("zipUrl", "https://example.com/mods/nakroth_tvt.zip")
        )
        arr.put(
            JSONObject()
                .put("id", "lauriel_tinh_van")
                .put("hero", "Lauriel")
                .put("name", "Tinh Vân Sứ")
                .put("version", "1.56")
                .put("size", "14.2 MB")
                .put("zipUrl", "https://example.com/mods/lauriel_tinhvan.zip")
        )
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("TurboIsland Skins JSON", arr.toString(2)))
        Toast.makeText(this, "Đã copy mẫu JSON vào bộ nhớ tạm!", Toast.LENGTH_SHORT).show()
    }

    // ==================== SHARED HELPERS ====================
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
        return uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "File"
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
