package com.turboisland

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class TrackItem(val uri: String, val name: String)
data class IslandNotifEvent(val appLabel: String, val title: String, val text: String)

data class OnlineSkinItem(
    val id: String,
    val hero: String,
    val name: String,
    val version: String,
    val size: String,
    val zipUrl: String
)

data class ModFileEntry(
    val relPath: String,
    val existedBefore: Boolean
)

data class InstalledModRecord(
    val id: String,
    val hero: String,
    val name: String,
    val source: String,
    val installedAt: Long,
    val files: List<ModFileEntry>,
    val autoHeroId: Int = 0,
    val autoTargetSkinIdx: Int = 0,
    val autoSourceSkinIdx: Int = 0
)

object IslandBus {
    var onStateChanged: ((Boolean) -> Unit)? = null
    var onNotificationPosted: ((IslandNotifEvent) -> Unit)? = null
    var onAutoClickStateChanged: ((Boolean) -> Unit)? = null
    var onOpenTabRequested: ((Int) -> Unit)? = null
    var onShizukuChanged: (() -> Unit)? = null
}

data class FeatureSpec(val key: String, val title: String, val desc: String, val defaultOn: Boolean = true)

object Prefs {
    private const val FILE = "turbo_island_v3_prefs"

    const val THEME_IOS = 0
    const val THEME_CYBER = 1

    const val CROSSHAIR_CROSS = 0
    const val CROSSHAIR_DOT = 1
    const val CROSSHAIR_CIRCLE = 2
    const val CROSSHAIR_PRO = 3

    const val AC_MODE_SINGLE = 0
    const val AC_MODE_MULTI = 1

    // Modular feature keys
    const val FEAT_STATS = "feat_stats"
    const val FEAT_GAMES = "feat_games"
    const val FEAT_MUSIC = "feat_music"
    const val FEAT_MOD_SKIN = "feat_mod_skin"
    const val FEAT_AUTOCLICK = "feat_autoclick"
    const val FEAT_ANTIAFK = "feat_antiafk"
    const val FEAT_BLACKOUT = "feat_blackout"
    const val FEAT_CROSSHAIR = "feat_crosshair"
    const val FEAT_VOLUME = "feat_volume"
    const val FEAT_BRIGHTNESS = "feat_brightness"
    const val FEAT_DND = "feat_dnd"
    const val FEAT_TIMER = "feat_timer"
    const val FEAT_ISLAND_NOTIF = "feat_island_notif"

    val ALL_FEATURES = listOf(
        FeatureSpec(FEAT_STATS, "Đo FPS, Ping & Tốc độ mạng", "Hiện FPS khung hình, độ trễ ms và KB/s trực tiếp"),
        FeatureSpec(FEAT_GAMES, "3 Game mở nhanh", "Nút bấm mở nhanh 3 game đã chọn"),
        FeatureSpec(FEAT_MOD_SKIN, "Mod Skin Liên Quân", "Nút mở nhanh kho Mod Skin & trạng thái mod trên đảo"),
        FeatureSpec(FEAT_MUSIC, "Trình phát & Sóng nhạc", "Nghe nhạc máy hoặc điều khiển & xem tên bài nhạc ngoài"),
        FeatureSpec(FEAT_AUTOCLICK, "Auto Click tùy chỉnh", "Kéo thả vòng tròn 1 điểm hoặc nhiều điểm theo thứ tự"),
        FeatureSpec(FEAT_ANTIAFK, "Treo game chống văng", "Giữ máy thức + tự chạm nhẹ chống kick AFK"),
        FeatureSpec(FEAT_BLACKOUT, "Màn hình đen treo máy", "Tắt sáng phủ đen, khóa cảm ứng, game vẫn chạy ngầm"),
        FeatureSpec(FEAT_CROSSHAIR, "Tâm ngắm Pro", "Chỉnh kiểu tâm, màu sắc, kích thước và lệch X/Y"),
        FeatureSpec(FEAT_VOLUME, "Thanh chỉnh âm lượng", "Kéo tăng giảm âm lượng ngay trong menu nổi"),
        FeatureSpec(FEAT_BRIGHTNESS, "Thanh chỉnh độ sáng", "Kéo tăng giảm độ sáng màn hình nhanh"),
        FeatureSpec(FEAT_DND, "Không làm phiền (DND)", "Chặn thông báo hệ thống khi đang combat"),
        FeatureSpec(FEAT_TIMER, "Đồng hồ & Đếm ngược", "Đếm giờ chơi và đếm ngược nhanh 60s / 90s / 3 phút"),
        FeatureSpec(FEAT_ISLAND_NOTIF, "Thông báo nổi trên đảo", "Hiện tin nhắn Zalo/Messenger gọn trên đảo rồi tự ẩn")
    )

    val CROSSHAIR_COLORS = intArrayOf(
        0xFF00E5A0.toInt(),
        0xFFFF4D6A.toInt(),
        0xFFFACC15.toInt(),
        0xFF38BDF8.toInt(),
        0xFFFFFFFF.toInt()
    )

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // Feature toggles
    fun isFeatureEnabled(ctx: Context, key: String): Boolean {
        val def = ALL_FEATURES.firstOrNull { it.key == key }?.defaultOn ?: true
        return sp(ctx).getBoolean(key, def)
    }

    fun setFeatureEnabled(ctx: Context, key: String, enabled: Boolean) {
        sp(ctx).edit().putBoolean(key, enabled).apply()
    }

    // 3 Game slots
    fun getGameSlot(ctx: Context, slot: Int): String? = sp(ctx).getString("game_$slot", null)

    fun setGameSlot(ctx: Context, slot: Int, pkg: String?) {
        sp(ctx).edit().apply {
            if (pkg.isNullOrBlank()) remove("game_$slot") else putString("game_$slot", pkg)
        }.apply()
    }

    fun getConfiguredGamePackages(ctx: Context): Set<String> =
        (0..2).mapNotNull { getGameSlot(ctx, it) }.toSet()

    // Tracks
    fun getTracks(ctx: Context): MutableList<TrackItem> {
        val raw = sp(ctx).getString("tracks", "[]") ?: "[]"
        val list = mutableListOf<TrackItem>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(TrackItem(obj.getString("uri"), obj.getString("name")))
            }
        }
        return list
    }

    fun saveTracks(ctx: Context, list: List<TrackItem>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("uri", it.uri).put("name", it.name)) }
        sp(ctx).edit().putString("tracks", arr.toString()).apply()
    }

    // Theme & Island behavior
    fun getTheme(ctx: Context): Int = sp(ctx).getInt("theme", THEME_IOS)
    fun setTheme(ctx: Context, theme: Int) = sp(ctx).edit().putInt("theme", theme).apply()

    fun getSignature(ctx: Context): String = sp(ctx).getString("signature", "") ?: ""
    fun setSignature(ctx: Context, text: String) = sp(ctx).edit().putString("signature", text.trim().take(18)).apply()

    fun isAutoFade(ctx: Context): Boolean = sp(ctx).getBoolean("auto_fade", true)
    fun setAutoFade(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("auto_fade", v).apply()

    fun getFadeOpacity(ctx: Context): Int = sp(ctx).getInt("fade_opacity", 45).coerceIn(20, 100)
    fun setFadeOpacity(ctx: Context, v: Int) = sp(ctx).edit().putInt("fade_opacity", v.coerceIn(20, 100)).apply()

    fun isEdgeSnap(ctx: Context): Boolean = sp(ctx).getBoolean("edge_snap", true)
    fun setEdgeSnap(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("edge_snap", v).apply()

    fun isAutoLaunch(ctx: Context): Boolean = sp(ctx).getBoolean("auto_launch", false)
    fun setAutoLaunch(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("auto_launch", v).apply()

    // Auto Click config
    fun getAutoClickMode(ctx: Context): Int = sp(ctx).getInt("ac_mode", AC_MODE_SINGLE)
    fun setAutoClickMode(ctx: Context, mode: Int) = sp(ctx).edit().putInt("ac_mode", mode).apply()

    fun getAutoClickIntervalMs(ctx: Context): Long = sp(ctx).getLong("ac_interval_ms", 150L).coerceIn(40L, 5000L)
    fun setAutoClickIntervalMs(ctx: Context, ms: Long) = sp(ctx).edit().putLong("ac_interval_ms", ms.coerceIn(40L, 5000L)).apply()

    // Anti-AFK config
    fun getAntiAfkIntervalSec(ctx: Context): Int = sp(ctx).getInt("antiafk_sec", 45).coerceIn(10, 300)
    fun setAntiAfkIntervalSec(ctx: Context, sec: Int) = sp(ctx).edit().putInt("antiafk_sec", sec.coerceIn(10, 300)).apply()

    // Crosshair Pro config
    fun getCrosshairStyle(ctx: Context): Int = sp(ctx).getInt("ch_style", CROSSHAIR_PRO)
    fun setCrosshairStyle(ctx: Context, v: Int) = sp(ctx).edit().putInt("ch_style", v).apply()

    fun getCrosshairColorIdx(ctx: Context): Int = sp(ctx).getInt("ch_color", 0).coerceIn(0, CROSSHAIR_COLORS.lastIndex)
    fun setCrosshairColorIdx(ctx: Context, v: Int) = sp(ctx).edit().putInt("ch_color", v.coerceIn(0, CROSSHAIR_COLORS.lastIndex)).apply()

    fun getCrosshairSizeDp(ctx: Context): Int = sp(ctx).getInt("ch_size", 32).coerceIn(14, 68)
    fun setCrosshairSizeDp(ctx: Context, v: Int) = sp(ctx).edit().putInt("ch_size", v.coerceIn(14, 68)).apply()

    fun getCrosshairOffsetX(ctx: Context): Int = sp(ctx).getInt("ch_ox", 0).coerceIn(-40, 40)
    fun setCrosshairOffsetX(ctx: Context, v: Int) = sp(ctx).edit().putInt("ch_ox", v.coerceIn(-40, 40)).apply()

    fun getCrosshairOffsetY(ctx: Context): Int = sp(ctx).getInt("ch_oy", 0).coerceIn(-40, 40)
    fun setCrosshairOffsetY(ctx: Context, v: Int) = sp(ctx).edit().putInt("ch_oy", v.coerceIn(-40, 40)).apply()

    // Mod Skin Manager storage
    fun getModCatalogUrl(ctx: Context): String = sp(ctx).getString("mod_catalog_url", "") ?: ""
    fun setModCatalogUrl(ctx: Context, url: String) = sp(ctx).edit().putString("mod_catalog_url", url.trim()).apply()

    fun getSafTreeUri(ctx: Context): String? = sp(ctx).getString("saf_tree_uri", null)
    fun setSafTreeUri(ctx: Context, uri: String?) {
        sp(ctx).edit().apply {
            if (uri.isNullOrBlank()) remove("saf_tree_uri") else putString("saf_tree_uri", uri)
        }.apply()
    }

    fun getInstalledMods(ctx: Context): MutableList<InstalledModRecord> {
        val raw = sp(ctx).getString("installed_mods", "[]") ?: "[]"
        val list = mutableListOf<InstalledModRecord>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val fArr = obj.optJSONArray("files") ?: JSONArray()
                val files = mutableListOf<ModFileEntry>()
                for (j in 0 until fArr.length()) {
                    val fo = fArr.getJSONObject(j)
                    files.add(ModFileEntry(fo.getString("relPath"), fo.optBoolean("existedBefore", false)))
                }
                list.add(
                    InstalledModRecord(
                        id = obj.getString("id"),
                        hero = obj.optString("hero", "Liên Quân"),
                        name = obj.getString("name"),
                        source = obj.optString("source", "ZIP"),
                        installedAt = obj.optLong("installedAt", 0L),
                        files = files,
                        autoHeroId = obj.optInt("autoHeroId", 0),
                        autoTargetSkinIdx = obj.optInt("autoTargetSkinIdx", 0),
                        autoSourceSkinIdx = obj.optInt("autoSourceSkinIdx", 0)
                    )
                )
            }
        }
        return list
    }

    fun saveInstalledMods(ctx: Context, list: List<InstalledModRecord>) {
        val arr = JSONArray()
        list.forEach { mod ->
            val fArr = JSONArray()
            mod.files.forEach { f ->
                fArr.put(JSONObject().put("relPath", f.relPath).put("existedBefore", f.existedBefore))
            }
            arr.put(
                JSONObject()
                    .put("id", mod.id)
                    .put("hero", mod.hero)
                    .put("name", mod.name)
                    .put("source", mod.source)
                    .put("installedAt", mod.installedAt)
                    .put("files", fArr)
                    .put("autoHeroId", mod.autoHeroId)
                    .put("autoTargetSkinIdx", mod.autoTargetSkinIdx)
                    .put("autoSourceSkinIdx", mod.autoSourceSkinIdx)
            )
        }
        sp(ctx).edit().putString("installed_mods", arr.toString()).apply()
    }
}
