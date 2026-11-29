package com.jjsou.app

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.yandex.mobile.ads.common.AdError
import com.yandex.mobile.ads.common.AdRequestConfiguration
import com.yandex.mobile.ads.common.AdRequestError
import com.yandex.mobile.ads.rewarded.Reward
import com.yandex.mobile.ads.rewarded.RewardedAd
import com.yandex.mobile.ads.rewarded.RewardedAdEventListener
import com.yandex.mobile.ads.rewarded.RewardedAdLoadListener
import com.yandex.mobile.ads.rewarded.RewardedAdLoader
import com.yandex.metrica.YandexMetrica
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

// Yandex Ads 激励视频广告单元 ID（后台创建：奖励广告）
private const val REWARD_UNIT_ID = "R-M-20535370-1"

class WebAppActivity : AppCompatActivity() {

    private lateinit var wv: WebView
    private var schemeUri: String? = null
    private var rewardedAd: RewardedAd? = null
    private var rewardedAdLoader: RewardedAdLoader? = null
    private var sensorManager: SensorManager? = null
    private var gravitySensor: Sensor? = null
    private var gravityListener: SensorEventListener? = null
    private var gravityBaseDeg: Int? = null
    private var lastGravityDeg = 0

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        schemeUri = intent.data?.toString()
        schemeUri?.let { dispatchScheme(it) }
    }

    /** 把 jjsou:// 链接交给前端路由（页面已加载完） */
    private fun dispatchScheme(uri: String) {
        // 稍等前端初始化搜索完成，避免与默认 doSearch('电影') 的异步回调乱序
        wv.postDelayed({
            val js = "javascript:(function(){if(window.appScheme)window.appScheme(" + JSONObject.quote(uri) + ")})()"
            wv.evaluateJavascript(js, null)
        }, 400)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        schemeUri = intent?.data?.toString()
        wv = WebView(this)
        setContentView(wv)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = false
            useWideViewPort = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                schemeUri?.let { dispatchScheme(it) }
                schemeUri = null
            }
        }
        wv.addJavascriptInterface(Bridge(this), "Bridge")
        wv.loadUrl("file:///android_asset/app.html")
        // 预加载激励视频，首次点击时更流畅
        preloadRewardedAd()
    }

    /** 时间屏幕：监听重力方向，按 90 度档位通知前端旋转时钟 */
    private fun startGravityWatch() {
        if (gravityListener != null) return
        gravityBaseDeg = null
        lastGravityDeg = 0
        val sm = getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            ?: return
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            override fun onSensorChanged(event: SensorEvent) {
                val x = event.values.getOrNull(0) ?: return
                val y = event.values.getOrNull(1) ?: return
                val raw = Math.atan2(x.toDouble(), y.toDouble()) * 180.0 / Math.PI
                var deg = (Math.round(raw / 90.0) * 90).toInt()
                if (deg > 180) deg -= 360
                if (deg < -180) deg += 360
                if (gravityBaseDeg == null) gravityBaseDeg = deg
                var delta = deg - (gravityBaseDeg ?: deg)
                if (delta > 180) delta -= 360
                if (delta < -180) delta += 360
                if (delta == lastGravityDeg) return
                lastGravityDeg = delta
                wv.post {
                    wv.evaluateJavascript(
                        "javascript:(function(){if(window.gravityChanged)window.gravityChanged($delta)})()",
                        null
                    )
                }
            }
        }
        sensorManager = sm
        gravitySensor = sensor
        gravityListener = listener
        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    private fun stopGravityWatch() {
        gravityListener?.let { sensorManager?.unregisterListener(it) }
        gravityListener = null
        gravitySensor = null
        sensorManager = null
        gravityBaseDeg = null
        lastGravityDeg = 0
    }

    override fun onBackPressed() {
        wv.evaluateJavascript("javascript:(function(){if(window.appBack){window.appBack();return true}return false})()") { r ->
            if (r != "true") super.onBackPressed()
        }
    }

    /** 预加载激励视频（主线程调用，SDK 7.18 写法） */
    private fun preloadRewardedAd() {
        if (rewardedAd != null) return
        if (rewardedAdLoader == null) {
            rewardedAdLoader = RewardedAdLoader(this).apply {
                setAdLoadListener(object : RewardedAdLoadListener {
                    override fun onAdLoaded(ad: RewardedAd) { rewardedAd = ad }
                    override fun onAdFailedToLoad(e: AdRequestError) { rewardedAd = null }
                })
            }
        }
        val cfg = AdRequestConfiguration.Builder(REWARD_UNIT_ID).build()
        rewardedAdLoader?.loadAd(cfg)
    }

    private fun destroyRewardedAd() {
        rewardedAd?.setAdEventListener(null)
        rewardedAd = null
    }

    override fun onDestroy() {
        rewardedAdLoader?.setAdLoadListener(null)
        rewardedAdLoader = null
        destroyRewardedAd()
        stopGravityWatch()
        super.onDestroy()
    }

    inner class Bridge(private val ctx: Context) {
        @JavascriptInterface
        fun config(cb: String) {
            lifecycleScope.launch {
                val c = Api.appConfig()
                val j = JSONObject().apply {
                    put("slogan", c.subtitle)
                    put("feedbackKey", c.feedbackKey)
                    put("downloadUrl", c.downloadUrl)
                    put("searchPlaceholder", c.searchPlaceholder)
                    put("resultPlaceholder", c.searchPlaceholder)
                    put("serverVersionCode", c.versionCode)
                    put("serverVersionName", c.versionName)
                    put("updateDesc", c.updateDesc)
                    put("appVersionCode", com.jjsou.app.BuildConfig.VERSION_CODE)
                    put("appVersionName", com.jjsou.app.BuildConfig.VERSION_NAME)
                    val arr = org.json.JSONArray()
                    c.hotWords.forEach { arr.put(JSONObject().put("title", it.title).put("kw", it.kw)) }
                    put("hotWords", arr)
                    val foods = org.json.JSONArray()
                    c.eatFoods.forEach { foods.put(it) }
                    put("eatFoods", foods)
                    val platforms = org.json.JSONArray()
                    c.platforms.forEach { platforms.put(it) }
                    put("platforms", platforms)
                    put("defaultPlatform", c.defaultPlatform)
                }
                call(cb, j.toString())
            }
        }

        @JavascriptInterface
        fun search(kw: String, disk: String, cb: String) {
            YandexMetrica.reportEvent("search", mapOf("kw" to kw, "disk" to disk))
            lifecycleScope.launch {
                // 始终取全平台数据，由前端按当前平台过滤；避免某平台无结果时整页空白
                val realDisk = if (disk.isBlank() || disk == "全部") "全部" else disk
                val r = Api.search(kw, realDisk)
                val arr = org.json.JSONArray()
                r.results.forEach { it ->
                    arr.put(JSONObject().apply {
                        put("title", it.title); put("url", it.url); put("disk", it.disk)
                        put("code", it.code); put("date", it.date); put("size", it.size)
                    })
                }
                val obj = JSONObject().put("results", arr)
                if (!r.error.isNullOrEmpty()) obj.put("error", r.error)
                call(cb, obj.toString())
            }
        }

        @JavascriptInterface
        fun transfer(url: String, code: String, disk: String, cb: String) {
            lifecycleScope.launch {
                val r = Api.transfer(url, code, disk)
                val u = if (r.ok && r.url.isNotEmpty()) r.url else url
                val c = if (r.ok && r.code.isNotEmpty() && r.code != "无") r.code else code
                call3(cb, "true", u, c)
            }
        }

        @JavascriptInterface
        fun historyLoad(cb: String) {
            val arr = org.json.JSONArray()
            HistoryStore.load(ctx).forEach { arr.put(it) }
            call(cb, arr.toString())
        }

        @JavascriptInterface
        fun historyAdd(kw: String) { HistoryStore.add(ctx, kw) }

        @JavascriptInterface
        fun historyDel(i: Int) {
            val l = HistoryStore.load(ctx).toMutableList()
            if (i in l.indices) { l.removeAt(i); HistoryStore.save(ctx, l) }
        }

        @JavascriptInterface
        fun historyClear() { HistoryStore.clear(ctx) }

        @JavascriptInterface
        fun novelTags(cb: String) {
            lifecycleScope.launch {
                val j = Api.postRaw("novel.tags", JSONObject().put("scene", 0)) ?: "{}"
                call(cb, j)
            }
        }

        @JavascriptInterface
        fun novelSearch(kw: String, filters: String, cb: String) {
            lifecycleScope.launch {
                val arr = try { org.json.JSONArray(filters) } catch (e: Exception) { org.json.JSONArray() }
                val j = Api.postRaw("novel.search", JSONObject().apply {
                    put("scene", 0); put("page", 1); put("limit", 30); put("keyword", kw)
                    put("tag_filters", arr)
                }) ?: "{}"
                call(cb, j)
            }
        }

        @JavascriptInterface
        fun novelSample(bookId: String, cb: String) {
            lifecycleScope.launch {
                val j = Api.postRaw("novel.sampleread", JSONObject().put("book_id", bookId)) ?: "{}"
                call(cb, j)
            }
        }

        @JavascriptInterface
        fun novelDetail(bookId: String, cb: String) {
            lifecycleScope.launch {
                val j = Api.postRaw("novel.detail", JSONObject().put("book_id", bookId)) ?: "{}"
                call(cb, j)
            }
        }

        @JavascriptInterface
        fun novelPcode(bookId: String, title: String, author: String, cb: String) {
            lifecycleScope.launch {
                val j = Api.postRaw("novel.share.gen", JSONObject().apply {
                    put("book_id", bookId); put("title", title); put("author", author)
                }) ?: "{}"
                val o = try { JSONObject(j) } catch (e: Exception) { JSONObject() }
                call(cb, JSONObject().apply {
                    put("pcode", o.optString("pcode", ""))
                    put("share_url", o.optString("share_url", ""))
                }.toString())
            }
        }

        @JavascriptInterface
        fun shortSearch(kw: String, cb: String) {
            lifecycleScope.launch {
                val j = Api.postRaw("short.search", JSONObject().put("title", kw)) ?: "{}"
                call(cb, j)
            }
        }

        @JavascriptInterface
        fun feedback(key: String, name: String, email: String, message: String, cb: String) {
            lifecycleScope.launch {
                val text = Api.feedback(key, name, email, message)
                val ok = try { JSONObject(text ?: "{}").optBoolean("success", false) } catch (e: Exception) { false }
                call(cb, if (ok) "true" else "false")
            }
        }

        /** 免费 AI 问答（pollinations.ai）：内部多角度重试，返回第一个像称呼的结果 */
        @JavascriptInterface
        fun aiAsk(prompt: String, cb: String) {
            lifecycleScope.launch(Dispatchers.IO) {
                var answer = ""
                // 同一问法本身有随机性，再叠不同 model，最多 3 次取第一个有效答案
                val models = arrayOf("", "openai-fast", "")
                val junk = Regex(
                    "^(算不出|不知道|无法|抱歉|作为AI|作为一个|作为人工智能|这个问题|这个关系|我不能|我不会|Invalid|Error|Unsupported|model)",
                    RegexOption.IGNORE_CASE
                )
                for (attempt in models.indices) {
                    try {
                        // 用 Uri.Builder 编码，避免中文在 path 上被二次编码或截断
                        val b = android.net.Uri.Builder()
                            .scheme("https").authority("text.pollinations.ai")
                            .appendEncodedPath(java.net.URLEncoder.encode(prompt, "UTF-8"))
                        if (models[attempt].isNotEmpty()) b.appendQueryParameter("model", models[attempt])
                        val conn = java.net.URL(b.build().toString()).openConnection() as java.net.HttpURLConnection
                        conn.requestMethod = "GET"
                        conn.connectTimeout = 10000
                        conn.readTimeout = 10000
                        conn.setRequestProperty("User-Agent", "JJSou-Android/1.0")
                        val r = java.io.BufferedReader(java.io.InputStreamReader(conn.inputStream, "UTF-8")).readText().trim()
                        conn.disconnect()
                        val clean = r.replace(Regex("^[\\\"'“”]+|[\\\"'“”]+$"), "")
                            .replace(Regex("<[^>]+>"), "")
                            .replace(Regex("^(称呼是|答案是|应该称呼|你该称呼|你应该称呼|叫)[：:\\s]*"), "")
                            .replace(Regex("[。！!]$"), "")
                            .take(40)
                        if (clean.isNotEmpty() && !junk.containsMatchIn(clean)) {
                            answer = clean
                            break
                        }
                    } catch (e: Exception) { }
                    if (attempt < models.lastIndex) kotlinx.coroutines.delay(250)
                }
                withContext(Dispatchers.Main) { call(cb, answer) }
            }
        }

        /** 真手电筒：开/关 */
        @JavascriptInterface
        fun torch(on: Boolean) {
            try {
                val cm = ctx.getSystemService(android.hardware.camera2.CameraManager::class.java)
                val id = cm?.cameraIdList?.firstOrNull() ?: return
                cm.setTorchMode(id, on)
            } catch (e: Exception) {}
        }

        /** 调节屏幕亮度（0-100），用于手电筒强弱 */
        @JavascriptInterface
        fun setBrightness(level: Int) {
            (ctx as? android.app.Activity)?.let { act ->
                try {
                    val lp = act.window.attributes
                    lp.screenBrightness = (level.coerceIn(1, 100) / 100f)
                    act.window.attributes = lp
                } catch (e: Exception) {}
            }
        }

        /** 短链生成：依次尝试多个公开 API，任一成功即返回；全失败返回空串 */
        @JavascriptInterface
        fun shortUrl(longUrl: String, cb: String) {
            lifecycleScope.launch(Dispatchers.IO) {
                var short = ""
                val enc = java.net.URLEncoder.encode(longUrl, "UTF-8")
                val apis = arrayOf(
                    "https://is.gd/api.php?format=simple&url=$enc",
                    "https://v.gd/create.php?format=simple&url=$enc",
                    "https://tinyurl.com/api-create.php?url=$enc"
                )
                for (api in apis) {
                    try {
                        val conn = java.net.URL(api).openConnection() as java.net.HttpURLConnection
                        conn.requestMethod = "GET"
                        conn.connectTimeout = 8000
                        conn.readTimeout = 8000
                        conn.setRequestProperty("User-Agent", "JJSou-Android/1.0")
                        val r = java.io.BufferedReader(java.io.InputStreamReader(conn.inputStream, "UTF-8")).readText().trim()
                        conn.disconnect()
                        if (r.startsWith("http")) { short = r; break }
                    } catch (e: Exception) { }
                }
                withContext(Dispatchers.Main) { call(cb, short) }
            }
        }

        @JavascriptInterface
        fun openUrl(url: String) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(intent)
            } catch (e: Exception) {
                android.widget.Toast.makeText(ctx, "无法打开浏览器", android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun setOrientation(landscape: Boolean) {
            (ctx as? android.app.Activity)?.let { act ->
                act.requestedOrientation = if (landscape) {
                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
            }
        }

        /** 时间屏幕：开始/停止重力方向监听 */
        @JavascriptInterface
        fun startGravity() {
            (ctx as? android.app.Activity)?.runOnUiThread { startGravityWatch() }
        }

        @JavascriptInterface
        fun stopGravity() {
            (ctx as? android.app.Activity)?.runOnUiThread { stopGravityWatch() }
        }

        @JavascriptInterface
        fun immersive(on: Boolean) {
            (ctx as? android.app.Activity)?.let { act ->
                act.runOnUiThread {
                    val c = WindowInsetsControllerCompat(act.window, act.window.decorView)
                    if (on) {
                        act.window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                        WindowCompat.setDecorFitsSystemWindows(act.window, false)
                        act.window.decorView.systemUiVisibility = (
                            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
                        c.hide(WindowInsetsCompat.Type.systemBars())
                        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    } else {
                        act.window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                        WindowCompat.setDecorFitsSystemWindows(act.window, true)
                        act.window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
                        act.window.statusBarColor = android.graphics.Color.WHITE
                        c.isAppearanceLightStatusBars = true
                        c.show(WindowInsetsCompat.Type.systemBars())
                    }
                }
            }
        }

        @JavascriptInterface
        fun imageSearch(kw: String, page: Int, cb: String) {
            lifecycleScope.launch {
                val j = Api.postRaw("image.search", JSONObject().apply {
                    put("q", kw); put("page", page); put("count", 24)
                }) ?: "{}"
                call(cb, j)
            }
        }

        @JavascriptInterface
        fun douban(cb: String) {
            lifecycleScope.launch {
                val j = Api.getRaw("https://www.jjsou.com/assets/json/douban.json") ?: "{}"
                call(cb, j)
            }
        }

        /** 破解软件页：读后端 RSS 采集接口 */
        @JavascriptInterface
        fun cracksoft(cb: String) {
            lifecycleScope.launch {
                val j = Api.getRaw("${Api.BASE_URL}/api/index.php?action=app.cracksoft") ?: "{}"
                call(cb, j)
            }
        }

        @JavascriptInterface
        fun watchAd(cb: String) {
            // 激励视频：优先展示已预加载的广告；没有则现场加载，加载成功即展示，失败才放行。
            this@WebAppActivity.runOnUiThread {
                val ready = rewardedAd
                if (ready != null) {
                    showRewarded(ready, cb)
                } else {
                    Toast.makeText(ctx, "广告加载中，请稍候", Toast.LENGTH_SHORT).show()
                    val loader = RewardedAdLoader(this@WebAppActivity).also { rewardedAdLoader = it }
                    loader.setAdLoadListener(object : RewardedAdLoadListener {
                        override fun onAdLoaded(ad: RewardedAd) {
                            rewardedAd = ad
                            showRewarded(ad, cb)
                        }
                        override fun onAdFailedToLoad(e: AdRequestError) {
                            Toast.makeText(ctx, "暂无广告，已直接解锁", Toast.LENGTH_SHORT).show()
                            call(cb, "true")
                        }
                    })
                    loader.loadAd(AdRequestConfiguration.Builder(REWARD_UNIT_ID).build())
                }
            }
        }

        private fun showRewarded(ad: RewardedAd, cb: String) {
            var settled = false
            ad.setAdEventListener(object : RewardedAdEventListener {
                override fun onAdShown() {}
                override fun onAdClicked() {}
                override fun onAdImpression(data: com.yandex.mobile.ads.common.ImpressionData?) {}
                override fun onRewarded(reward: Reward) {
                    if (!settled) { settled = true; YandexMetrica.reportEvent("reward_ad_watched"); call(cb, "true") }
                }
                override fun onAdDismissed() {
                    if (!settled) { settled = true; call(cb, "true") }
                    destroyRewardedAd(); preloadRewardedAd()
                }
                override fun onAdFailedToShow(adError: AdError) {
                    if (!settled) {
                        settled = true
                        Toast.makeText(ctx, "广告展示失败，已直接解锁", Toast.LENGTH_SHORT).show()
                        call(cb, "true")
                    }
                    destroyRewardedAd(); preloadRewardedAd()
                }
            })
            ad.show(this@WebAppActivity)
        }

        @JavascriptInterface
        fun copy(text: String) {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("链接", text))
        }

        /** 保存图片到相册：支持 http(s) URL 与 data:image/...;base64,...（画板保存） */
        @Suppress("DEPRECATION")
        @JavascriptInterface
        fun saveImage(url: String, cb: String) {
            lifecycleScope.launch(Dispatchers.IO) {
                var ok = false
                try {
                    val bytes = if (url.startsWith("data:image/", ignoreCase = true)) {
                        val comma = url.indexOf(',')
                        if (comma < 0) throw IllegalArgumentException("bad dataURL")
                        android.util.Base64.decode(url.substring(comma + 1), android.util.Base64.DEFAULT)
                    } else {
                        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                        conn.connectTimeout = 15000
                        conn.readTimeout = 15000
                        conn.setRequestProperty("User-Agent", "JJSou-Android/1.0")
                        conn.inputStream.readBytes()
                    }
                    val name = "jjsou_${System.currentTimeMillis()}.png"
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        val values = android.content.ContentValues().apply {
                            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/JJ搜")
                        }
                        val uri = ctx.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        if (uri != null) {
                            ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                            ok = true
                        }
                    } else {
                        val dir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_PICTURES), "JJ搜")
                        dir.mkdirs()
                        val f = java.io.File(dir, name)
                        f.writeBytes(bytes)
                        android.media.MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf("image/png"), null)
                        ok = true
                    }
                } catch (e: Exception) { ok = false }
                withContext(Dispatchers.Main) { call(cb, if (ok) "true" else "false") }
            }
        }

        /** 触发服务端转存队列清理（队列模式，能删 APP 目录；WebView 端保留入口） */
        @JavascriptInterface
        fun autoClean(cb: String) {
            lifecycleScope.launch(Dispatchers.IO) {
                val ok = Api.autoClean()
                withContext(Dispatchers.Main) { call(cb, if (ok) "true" else "false") }
            }
        }

        @JavascriptInterface
        fun openApp(disk: String, url: String) {
            val d = disk.lowercase()
            val pkg = when {
                disk.contains("百度") || d.contains("baidu") -> "com.baidu.netdisk"
                disk.contains("夸克") || d.contains("quark") -> "com.quark.browser"
                d.contains("uc") -> "com.UCMobile"
                disk.contains("迅雷") || d.contains("xunlei") -> "com.xunlei.downloadprovider"
                disk.contains("光鸭") || d.contains("guangya") -> "com.guangshanyun.pan"
                d.contains("115") -> "com.yyw.wangpan"
                d.contains("123") -> "com.mfcloudcalculate.networkdisk"
                disk.contains("天翼") || d.contains("ecloud") -> "com.cn21.ecloud"
                disk.contains("移动") || d.contains("mcloud") -> "com.chinamobile.mcloud"
                else -> ""
            }
            if (pkg.isEmpty()) {
                if (!url.isNullOrEmpty()) {
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        Toast.makeText(ctx, "已用浏览器打开保存页", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(ctx, "暂不支持打开该网盘", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(ctx, "暂不支持打开该网盘 APP", Toast.LENGTH_SHORT).show()
                }
                return
            }
            try {
                val pm = ctx.packageManager
                val launch = pm.getLaunchIntentForPackage(pkg)
                val intent: Intent
                if (!url.isNullOrEmpty()) {
                    intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    intent.addCategory(Intent.CATEGORY_BROWSABLE)
                    // 先尝试唤起对应网盘 APP 的分享页
                    if (!disk.contains("光鸭")) intent.setPackage(pkg)
                    if (intent.resolveActivity(pm) != null) {
                        Toast.makeText(ctx, "正在打开 $disk", Toast.LENGTH_SHORT).show()
                    } else {
                        // 未安装：去掉包名改由浏览器打开，并给出提示
                        intent.setPackage(null)
                        Toast.makeText(ctx, "未安装 $disk，已用浏览器打开", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    intent = launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
                }
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(intent)
            } catch (e: Exception) {
                // 兜底：浏览器打开分享页，保证一定能看到保存入口
                if (!url.isNullOrEmpty()) {
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e2: Exception) {}
                } else {
                    Toast.makeText(ctx, "未安装对应网盘 APP", Toast.LENGTH_SHORT).show()
                }
            }
        }

        private fun esc(s: String) = s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n")

        private fun call(cb: String, arg: String) {
            wv.post { wv.evaluateJavascript("javascript:__cb('$cb','${esc(arg)}')", null) }
        }

        private fun call3(cb: String, a: String, b: String, c: String) {
            wv.post { wv.evaluateJavascript("javascript:__cb('$cb','${esc(a)}','${esc(b)}','${esc(c)}')", null) }
        }
    }
}
