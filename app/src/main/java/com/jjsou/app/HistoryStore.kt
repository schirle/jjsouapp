package com.jjsou.app

import android.content.Context
import org.json.JSONArray

/** 搜索历史：本地 SharedPreferences 保存，最多 20 条 */
object HistoryStore {
    private const val PREF = "jjsou_prefs"
    private const val KEY_HISTORY = "search_history"

    fun load(ctx: Context): List<String> {
        return try {
            val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            val raw = sp.getString(KEY_HISTORY, "[]") ?: "[]"
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun add(ctx: Context, keyword: String) {
        val kw = keyword.trim()
        if (kw.isEmpty()) return
        val list = load(ctx).toMutableList()
        list.remove(kw)
        list.add(0, kw)
        while (list.size > 20) list.removeAt(list.size - 1)
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KEY_HISTORY, "[]").apply()
    }

    fun save(ctx: Context, list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KEY_HISTORY, arr.toString()).apply()
    }
}
