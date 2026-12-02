package com.jjsou.app

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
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
import com.yandex.mobile.ads.common.MobileAds
import com.yandex.mobile.ads.rewarded.Reward
import com.yandex.mobile.ads.rewarded.RewardedAd
import com.yandex.mobile.ads.rewarded.RewardedAdEventListener
import com.yandex.mobile.ads.rewarded.RewardedAdLoadListener
import com.yandex.mobile.ads.rewarded.RewardedAdLoader
import com.yandex.metrica.YandexMetrica
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

// Yandex Ads 激励视频广告单元 ID（后台「APP 设置」可覆盖）
private const val DEFAULT_REWARD_UNIT_ID = "R-M-20535370-1"
private var rewardUnitId: String = DEFAULT_REWARD_UNIT_ID

class WebAppActivity : AppCompatActivity() {

    private lateinit var wv: WebView
    private var schemeUri: String? = null
    private var rewardedAd: RewardedAd? = null
    private var rewardedAdLoader: RewardedAdLoader? = null
    private lateinit var bridge: Bridge
    private var pendingSave: Pair<String, String>? = null
    private val reqStorage = 2001
    private var sbColor: Int = android.graphics.Color.WHITE
    private var sbLightIcons: Boolean = true
    private var cachedConfigJson: String = ""
    private var configJob: Job? = null
    private val adTimeouts = mutableListOf<Runnable>()
    private val configPrefs by lazy { getSharedPreferences("jjsou_config_cache", Context.MODE_PRIVATE) }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqStorage) {
            val p = pendingSave
            pendingSave = null
            val granted = grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (p != null) bridge.doSave(p.first, p.second, granted)
        }
    }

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
        bridge = Bridge(this)
        cachedConfigJson = try { configPrefs.getString("json", "") ?: "" } catch (_: Exception) { "" }
        wv.addJavascriptInterface(bridge, "Bridge")
        wv.loadUrl("file:///android_asset/app.html")
        // SDK 7.x：初始化完成后再预加载激励视频，避免未初始化导致加载失败
        MobileAds.initialize(this) {
            preloadRewardedAd()
            bridge.preloadConfig()
        }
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
                    override fun onAdFailedToLoad(e: AdRequestError) {
                        android.util.Log.w("JJSouAd", "预加载失败 ${e} unit=$rewardUnitId")
                        rewardedAd = null
                    }
                })
            }
        }
        val cfg = AdRequestConfiguration.Builder(rewardUnitId).build()
        rewardedAdLoader?.loadAd(cfg)
    }

    private fun destroyRewardedAd() {
        rewardedAd?.setAdEventListener(null)
        rewardedAd = null
    }

    /** 恢复系统默认亮度，避免手电筒页调暗后离开仍保持暗屏 */
    private fun resetBrightness() {
        try {
            val lp = window.attributes
            if (lp.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = lp
            }
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        adTimeouts.forEach { wv.removeCallbacks(it) }
        adTimeouts.clear()
        rewardedAdLoader?.setAdLoadListener(null)
        rewardedAdLoader = null
        destroyRewardedAd()
        resetBrightness()
        super.onDestroy()
    }

    inner class Bridge(private val ctx: Context) {
        @JavascriptInterface
        fun configCached(): String = cachedConfigJson

        private suspend fun loadConfigOnce() {
            try {
                val c = Api.appConfig()
                applyRewardConfig(c)
                // 网络失败返回的是默认对象，不能覆盖已有的线上配置缓存
                if (c.loaded) saveConfigJson(buildConfigJson(c).toString())
            } catch (e: Exception) {
                android.util.Log.w("JJSouConfig", "加载失败 ${e.message}")
            }
        }

        /** 预加载仍在进行时，H5 的 config 调用复用同一次请求 */
        fun preloadConfig() {
            val current = configJob
            if (current == null || !current.isActive) {
                configJob = lifecycleScope.launch { loadConfigOnce() }
            }
        }

        @JavascriptInterface
        fun config(cb: String) {
            lifecycleScope.launch {
                val current = configJob
                val job = if (current != null && current.isActive) current
                else lifecycleScope.launch { loadConfigOnce() }.also { configJob = it }
                job.join()
                call(cb, cachedConfigJson)
            }
        }

        private fun applyRewardConfig(c: AppConfig) {
            if (c.rewardUnitId.isNotBlank() && c.rewardUnitId != rewardUnitId) {
                rewardUnitId = c.rewardUnitId.trim()
                destroyRewardedAd()
                preloadRewardedAd()
            }
        }

        private fun saveConfigJson(json: String) {
            cachedConfigJson = json
            try { configPrefs.edit().putString("json", json).apply() } catch (_: Exception) {}
        }

        private fun buildConfigJson(c: AppConfig): JSONObject = JSONObject().apply {
            put("slogan", c.subtitle)
            put("appName", c.appName)
            put("appIcon", c.appIcon)
            put("cmsCid", c.cmsCid)
            put("hdk", c.hdk)
            put("tbPid", c.tbPid)
            put("tbName", c.tbName)
            put("jdUnion", c.jdUnion)
            put("pddPid", c.pddPid)
            put("vipPid", c.vipPid)
            put("tbSearchPid", c.tbSearchPid)
            put("feedbackKey", c.feedbackKey)
            put("downloadUrl", c.downloadUrl)
            put("searchPlaceholder", c.searchPlaceholder)
            put("resultPlaceholder", c.resultPlaceholder)
            put("serverVersionCode", c.versionCode)
            put("serverVersionName", c.versionName)
            put("updateDesc", c.updateDesc)
            put("appVersionCode", com.jjsou.app.BuildConfig.VERSION_CODE)
            put("appVersionName", com.jjsou.app.BuildConfig.VERSION_NAME)
            put("hotTitle", c.hotTitle)
            val tabsArr = org.json.JSONArray()
            c.tabs.forEach { tabsArr.put(JSONObject().put("name", it.name).put("icon", it.icon)) }
            put("tabs", tabsArr)
            val cardsArr = org.json.JSONArray()
            c.hotCards.forEach { cardsArr.put(JSONObject().put("title", it.title).put("desc", it.desc).put("action", it.action)) }
            put("hotCards", cardsArr)
            val hotListArr = org.json.JSONArray()
            c.hotList.forEach { hotListArr.put(JSONObject().put("keyword", it.keyword).put("cnt", it.cnt)) }
            put("hotList", hotListArr)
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
            val filmArr = org.json.JSONArray()
            c.filmPages.forEach { filmArr.put(JSONObject().put("slug", it.slug).put("title", it.title).put("desc", it.desc).put("toolDesc", it.toolDesc)) }
            put("filmPages", filmArr)
        }

        @JavascriptInterface
        fun searchLog(kw: String) {
            if (kw.isBlank()) return
            lifecycleScope.launch {
                try {
                    val body = org.json.JSONObject().put("q", kw).put("source", "app")
                    Api.postRaw("search.log", body)
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun search(kw: String, disk: String, cb: String) {
            YandexMetrica.reportEvent("search", mapOf("kw" to kw, "disk" to disk))
            lifecycleScope.launch {
                // 前端按当前平台发起检索，服务端按 disk 过滤；空值一律回退全平台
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
                        val r = httpGetText(b.build().toString(), 10000)?.trim() ?: ""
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

        /** 真手电筒：开/关（CameraManager 从 API 23 起可用，低版本由 H5 回退屏幕照明） */
        @JavascriptInterface
        fun torch(on: Boolean) {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M) return
            try {
                val cm = ctx.getSystemService(Context.CAMERA_SERVICE)
                    as? android.hardware.camera2.CameraManager ?: return
                val id = cm.cameraIdList.firstOrNull() ?: return
                cm.setTorchMode(id, on)
            } catch (e: Throwable) {}
        }

        /** 调节屏幕亮度（1-100）；<=0 恢复系统默认亮度 */
        @JavascriptInterface
        fun setBrightness(level: Int) {
            (ctx as? android.app.Activity)?.let { act ->
                try {
                    val lp = act.window.attributes
                    lp.screenBrightness = if (level <= 0) {
                        WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    } else {
                        level.coerceIn(1, 100) / 100f
                    }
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
                    val r = httpGetText(api, 8000)?.trim().orEmpty()
                    if (r.startsWith("http")) { short = r; break }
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

        /** 让状态栏配色跟随当前页面顶部背景色：color 为 #RRGGBB，lightIcons=true 表示深色图标 */
        @JavascriptInterface
        fun setStatusBar(color: String, lightIcons: Boolean) {
            (ctx as? android.app.Activity)?.let { act ->
                act.runOnUiThread {
                    try {
                        val c = android.graphics.Color.parseColor(color)
                        sbColor = c
                        sbLightIcons = lightIcons
                        act.window.statusBarColor = c
                        val ctrl = WindowInsetsControllerCompat(act.window, act.window.decorView)
                        ctrl.isAppearanceLightStatusBars = lightIcons
                    } catch (_: Exception) {}
                }
            }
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
                        act.window.statusBarColor = sbColor
                        c.isAppearanceLightStatusBars = sbLightIcons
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

        /** 按 slug 取指定榜单页数据（APP 工具页入口 → 通用影视榜单模板页） */
        @JavascriptInterface
        fun film(slug: String, cb: String) {
            lifecycleScope.launch {
                val enc = java.net.URLEncoder.encode(slug, "UTF-8")
                val j = Api.getRaw("${Api.BASE_URL}/api/index.php?action=app.film&slug=$enc") ?: "{\"ok\":false}"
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
            val unit = rewardUnitId
            if (unit.isBlank()) {
                runOnUiThread { Toast.makeText(ctx, "未配置广告单元，已解锁", Toast.LENGTH_SHORT).show() }
                call(cb, "true")
                return
            }
            // 激励视频：优先展示已预加载的广告；没有则现场加载，成功即展示，失败/超时放行。
            this@WebAppActivity.runOnUiThread {
                val ready = rewardedAd
                if (ready != null) {
                    showRewarded(ready, cb)
                } else {
                    Toast.makeText(ctx, "广告加载中，请稍候", Toast.LENGTH_SHORT).show()
                    var settled = false
                    var timeout: Runnable? = null
                    fun cancelTimeout() {
                        timeout?.let { t ->
                            wv.removeCallbacks(t)
                            adTimeouts.remove(t)
                        }
                        timeout = null
                    }
                    val finish: (String) -> Unit = { msg ->
                        if (!settled) {
                            settled = true
                            cancelTimeout()
                            if (msg.isNotEmpty()) Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                            call(cb, "true")
                        }
                    }
                    // 超时兜底：SDK 既不成功也不回调时，保证点击后一定有反馈
                    timeout = Runnable { finish("广告加载超时，已直接解锁") }
                        .also { adTimeouts.add(it); wv.postDelayed(it, 7000) }
                    // 复用预加载 loader；新监听器只接管本次回调，预加载监听器仅负责填充 rewardedAd
                    val loader = rewardedAdLoader ?: RewardedAdLoader(this@WebAppActivity)
                        .also { rewardedAdLoader = it }
                    loader.setAdLoadListener(object : RewardedAdLoadListener {
                        override fun onAdLoaded(ad: RewardedAd) {
                            rewardedAd = ad
                            if (!settled) { settled = true; cancelTimeout(); showRewarded(ad, cb) }
                        }
                        override fun onAdFailedToLoad(e: AdRequestError) {
                            android.util.Log.w("JJSouAd", "现场加载失败 ${e} unit=$unit")
                            finish("暂无广告，已直接解锁")
                        }
                    })
                    try { loader.loadAd(AdRequestConfiguration.Builder(unit).build()) }
                    catch (e: Exception) { finish("广告加载失败，已直接解锁") }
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
            (ctx as? android.app.Activity)?.runOnUiThread {
                try {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("链接", text))
                } catch (_: Exception) {}
            }
        }

        /** 保存图片到相册：先申请存储权限（Android 9 及以下），授权后再保存并提示结果 */
        @JavascriptInterface
        fun saveImage(url: String, cb: String) {
            val needPerm = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q &&
                androidx.core.content.ContextCompat.checkSelfPermission(
                    ctx, android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            if (needPerm) {
                pendingSave = Pair(url, cb)
                androidx.core.app.ActivityCompat.requestPermissions(
                    this@WebAppActivity,
                    arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), reqStorage
                )
                return
            }
            doSave(url, cb, true)
        }

        /** 实际执行保存；granted=false 表示用户拒绝了存储权限 */
        @Suppress("DEPRECATION")
        fun doSave(url: String, cb: String, granted: Boolean) {
            lifecycleScope.launch(Dispatchers.IO) {
                var ok = false
                try {
                    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q && !granted) {
                        throw SecurityException("storage permission denied")
                    }
                    val bytes = if (url.startsWith("data:image/", ignoreCase = true)) {
                        val comma = url.indexOf(',')
                        if (comma < 0) throw IllegalArgumentException("bad dataURL")
                        android.util.Base64.decode(url.substring(comma + 1), android.util.Base64.DEFAULT)
                    } else {
                        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                        try {
                            conn.connectTimeout = 15000
                            conn.readTimeout = 15000
                            conn.setRequestProperty("User-Agent", "JJSou-Android/1.0")
                            conn.inputStream.use { it.readBytes() }
                        } finally {
                            conn.disconnect()
                        }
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
                            ok = ctx.contentResolver.openOutputStream(uri)?.use { out ->
                                out.write(bytes)
                                true
                            } ?: false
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

        /**
         * 唤起 APP。全部在 UI 线程执行，结果通过 cb 同步给 H5（true=已唤起，false=失败需 H5 回退浏览器）。
         * - 电商/外卖：url 是 scheme（taobao:// / openapp.jdmobile:// / pinduoduo:// / vipshop://），
         *   先按 scheme 匹配；匹配不到再用已知包名显式拉起对应 APP 主页。
         * - 网盘：url 是 https 分享链接，先用网盘 APP 的深链 scheme 唤起并带上链接；
         *   拉不起 APP 则回退浏览器打开分享页。
         */
        @JavascriptInterface
        fun openApp(disk: String, url: String, cb: String) {
            val act = ctx as? android.app.Activity
            if (act == null) { call(cb, "false"); return }
            act.runOnUiThread {
                var done = false
                fun finish(ok: Boolean) { if (!done) { done = true; call(cb, if (ok) "true" else "false") } }
                val d = disk.lowercase()
                // 平台 → 包名 / 唤起 scheme
                val (pkg, homeScheme) = when {
                    disk.contains("淘宝") || disk.contains("闪购") || d.contains("taobao") ->
                        Pair("com.taobao.taobao", "taobao://")
                    disk.contains("京东") || d.contains("jd") || d.contains("jingdong") ->
                        Pair("com.jingdong.app.mall", "openapp.jdmobile://")
                    disk.contains("拼多多") || d.contains("pdd") || d.contains("pinduoduo") ->
                        Pair("com.xunmeng.pinduoduo", "pinduoduo://")
                    disk.contains("唯品会") || d.contains("vip") ->
                        Pair("com.vipshop.vip", "vipshop://")
                    disk.contains("美团") || d.contains("meituan") || d.contains("waimai") ->
                        Pair("com.meituan.waimai", "meituanwaimai://waimai.meituan.com/")
                    disk.contains("百度") || d.contains("baidu") ->
                        Pair("com.baidu.netdisk", "baiduboxapp://")
                    disk.contains("夸克") || d.contains("quark") ->
                        Pair("com.quark.browser", "quark://")
                    d.contains("uc") -> Pair("com.UCMobile", "uc://")
                    disk.contains("迅雷") || d.contains("xunlei") ->
                        Pair("com.xunlei.downloadprovider", "xunlei://")
                    else -> Pair("", "")
                }
                val pm = act.packageManager
                val installed = pkg.isNotEmpty() && try {
                    pm.getPackageInfo(pkg, 0); true
                } catch (_: Exception) { false }

                fun tryStart(intent: Intent): Boolean = try {
                    if (intent.resolveActivity(pm) != null) { act.startActivity(intent); true } else false
                } catch (_: Exception) { false }

                // 1) 已有 scheme（电商转链生成的深链）：优先限定目标 APP 包，避免被浏览器抢走
                if (url.isNotEmpty() && !url.startsWith("http", ignoreCase = true)) {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (installed && pkg.isNotEmpty()) i.setPackage(pkg)
                    if (tryStart(i)) { finish(true); return@runOnUiThread }
                }
                // 2) 已安装：显式 setPackage 拉起该 APP（最稳，避开 scheme 匹配歧义）
                if (installed && url.isNotEmpty()) {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                        .setPackage(pkg)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (tryStart(i)) { finish(true); return@runOnUiThread }
                    // 网盘分享页不一定接受普通 https ACTION_VIEW，再试各网盘自有 scheme
                    val deepLinks = when (pkg) {
                        "com.baidu.netdisk" -> listOf("baidupcs://", "baiduboxapp://")
                        "com.quark.browser" -> listOf("quark://")
                        "com.UCMobile" -> listOf("uc://")
                        "com.xunlei.downloadprovider" -> listOf("xunlei://")
                        else -> emptyList()
                    }
                    for (s in deepLinks) {
                        val di = Intent(Intent.ACTION_VIEW, Uri.parse(s))
                            .addCategory(Intent.CATEGORY_BROWSABLE)
                            .setPackage(pkg)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        if (tryStart(di)) { finish(true); return@runOnUiThread }
                    }
                    // 都不行就拉 APP 主页
                    pm.getLaunchIntentForPackage(pkg)?.let {
                        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        if (tryStart(it)) { finish(true); return@runOnUiThread }
                    }
                }
                // 3) 未安装但有主页 scheme：试用 scheme 唤起
                if (!installed && homeScheme.isNotEmpty()) {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse(homeScheme))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (tryStart(i)) { finish(true); return@runOnUiThread }
                }
                // 4) 都没有：回退浏览器打开网页链接；无网页链接则跳应用市场
                if (url.startsWith("http", ignoreCase = true)) {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    finish(tryStart(i))
                } else if (pkg.isNotEmpty()) {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    finish(tryStart(i))
                } else finish(false)
            }
        }

        /** 用 JSON 引号生成 JS 字符串字面量，并额外处理 JS 的行分隔符 */
        private fun jsString(s: String): String = JSONObject.quote(s)
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")

        private fun call(cb: String, arg: String) {
            wv.post { wv.evaluateJavascript("javascript:__cb(${jsString(cb)},${jsString(arg)})", null) }
        }

        private fun call3(cb: String, a: String, b: String, c: String) {
            wv.post {
                wv.evaluateJavascript(
                    "javascript:__cb(${jsString(cb)},${jsString(a)},${jsString(b)},${jsString(c)})",
                    null
                )
            }
        }

        /** Bridge 内的短文本 GET：统一关闭流与连接 */
        private fun httpGetText(url: String, timeoutMs: Int): String? {
            var conn: java.net.HttpURLConnection? = null
            return try {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                conn = c
                c.requestMethod = "GET"
                c.connectTimeout = timeoutMs
                c.readTimeout = timeoutMs
                c.setRequestProperty("User-Agent", "JJSou-Android/1.0")
                c.inputStream.use {
                    java.io.BufferedReader(java.io.InputStreamReader(it, "UTF-8")).readText()
                }
            } catch (e: Exception) {
                null
            } finally {
                conn?.disconnect()
            }
        }
    }
}
