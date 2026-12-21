package com.jjsou.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * 轻量匿名统计：首次安装生成持久 DID，事件攒批后上报到本站 app.stat 接口。
 * 不接第三方 SDK，不用额外权限；统计口径由后台 admin.stats 计算。
 */
object Stats {
    private const val PREF = "jjsou_stats"
    private const val KEY_DID = "did"

    private val lock = Any()
    private val queue = ArrayList<JSONObject>()
    @Volatile private var ctx: Context? = null
    @Volatile private var didValue = ""
    @Volatile private var model = ""
    @Volatile private var osValue = ""
    @Volatile private var appVer = ""

    fun init(context: Context) {
        val c = context.applicationContext
        ctx = c
        val p = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        var d = p.getString(KEY_DID, "") ?: ""
        if (d.length < 8) {
            d = UUID.randomUUID().toString().replace("-", "")
            p.edit().putString(KEY_DID, d).apply()
        }
        didValue = d
        model = android.os.Build.MODEL ?: ""
        osValue = "Android " + (android.os.Build.VERSION.RELEASE ?: "")
        appVer = try { c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
    }

    fun did(): String = didValue

    /** ev: launch / page / search / transfer / leave / hb / cs / clarity（clarity 携带会话回放地址） */
    fun add(ev: String, page: String = "", kw: String = "", disk: String = "", extra: String = "") {
        if (didValue.isEmpty()) return
        val o = JSONObject()
        try {
            o.put("ev", ev)
            if (page.isNotEmpty()) o.put("page", page)
            if (kw.isNotEmpty()) o.put("kw", kw)
            if (disk.isNotEmpty()) o.put("disk", disk)
            if (extra.isNotEmpty()) o.put("extra", extra)
            o.put("t", System.currentTimeMillis() / 1000)
        } catch (_: Exception) { return }
        synchronized(lock) {
            queue.add(o)
            if (queue.size >= 20 || ev == "launch" || ev == "leave" || ev == "search" || ev == "transfer") flushLocked()
        }
    }

    /** Activity 可见/不可见：延迟 500ms 判定退后台，避免 Activity 切换被算成退出+重新启动 */
    private var foreground = 0
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val bgCheck = object : Runnable {
        override fun run() {
            if (foreground == 0) {
                handler.removeCallbacks(heartbeat)
                add("leave")
                flush()
            }
        }
    }
    private val heartbeat = object : Runnable {
        override fun run() {
            if (foreground > 0) { add("hb"); handler.postDelayed(this, 60000) }
        }
    }

    fun onAppResume(page: String) {
        handler.removeCallbacks(bgCheck)
        foreground++
        if (foreground == 1) {
            handler.removeCallbacks(heartbeat)
            add("launch", page)
            handler.post(heartbeat)
        }
        add("page", page)
        flush()
    }

    fun onAppPause() {
        if (foreground > 0) foreground--
        if (foreground == 0) handler.postDelayed(bgCheck, 500)
        flush()
    }

    fun flush() { synchronized(lock) { flushLocked() } }

    private fun flushLocked() {
        if (ctx == null) return
        if (queue.isEmpty()) return
        val batch = ArrayList(queue)
        queue.clear()
        Thread {
            var conn: HttpURLConnection? = null
            try {
                val body = JSONObject()
                body.put("did", didValue)
                body.put("model", model)
                body.put("os", osValue)
                body.put("ver", appVer)
                val arr = JSONArray()
                for (o in batch) arr.put(o)
                body.put("events", arr)
                conn = URL(Api.BASE_URL + "/api/index.php?action=app.stat").openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("User-Agent", "JJSou-Android/1.0")
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.doOutput = true
                OutputStreamWriter(conn.outputStream, "UTF-8").use { w -> w.write(body.toString()); w.flush() }
                @Suppress("UNUSED_VARIABLE") val responseCode = conn.responseCode
            } catch (_: Exception) {
                synchronized(lock) {
                    queue.addAll(0, batch)
                    while (queue.size > 200) queue.removeAt(queue.size - 1)
                }
            } finally {
                conn?.disconnect()
            }
        }.start()
    }
}
