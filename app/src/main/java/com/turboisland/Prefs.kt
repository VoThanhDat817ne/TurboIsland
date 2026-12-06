package com.turboisland

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class TrackItem(val uri: String, val name: String)

object IslandBus {
    var onStateChanged: ((Boolean) -> Unit)? = null
}

object Prefs {
    private const val FILE = "turbo_island_prefs"
    const val THEME_IOS = 0
    const val THEME_CYBER = 1

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun getGameSlot(ctx: Context, slot: Int): String? = sp(ctx).getString("game_$slot", null)

    fun setGameSlot(ctx: Context, slot: Int, pkg: String?) {
        sp(ctx).edit().apply {
            if (pkg.isNullOrBlank()) remove("game_$slot") else putString("game_$slot", pkg)
        }.apply()
    }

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
        list.forEach {
            arr.put(JSONObject().put("uri", it.uri).put("name", it.name))
        }
        sp(ctx).edit().putString("tracks", arr.toString()).apply()
    }

    fun getTheme(ctx: Context): Int = sp(ctx).getInt("theme", THEME_IOS)

    fun setTheme(ctx: Context, theme: Int) {
        sp(ctx).edit().putInt("theme", theme).apply()
    }
}
