package com.jjsou.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.google.zxing.integration.android.IntentIntegrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class WebAppActivity : AppCompatActivity() {

    private lateinit var wv: WebView
    private var inAppWeb: WebView? = null
    private var splashView: View? = null
    private var splashIv: android.widget.ImageView? = null
    private var schemeUri: String? = null
    private lateinit var bridge: Bridge
    private var pendingSave: Pair<String, String>? = null
    private val reqStorage = 2001
    private val reqScan = 2002
    private var pendingScanCb: String? = null
    private var sbColor: Int = android.graphics.Color.WHITE
    private var sbLightIcons: Boolean = true
    private var cachedConfigJson: String = ""
    private var configJob: Job? = null
    private var torchOn: Boolean = false
    private var torchCameraId: String? = null
    private val configPrefs by lazy { getSharedPreferences("jjsou_config_cache", Context.MODE_PRIVATE) }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqStorage) {
            val p = pendingSave
            pendingSave = null
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (p != null) bridge.doSave(p.first, p.second, granted)
        } else if (requestCode == reqScan) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (granted) startQrScan()
            else {
                Toast.makeText(this, "需要相机权限才能扫码", Toast.LENGTH_SHORT).show()
                finishQrScan("")
            }
        }
    }

    private fun startQrScan() {
        try {
            IntentIntegrator(this)
                .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                .setPrompt("对准二维码即可扫描")
                .setBeepEnabled(false)
                .initiateScan()
        } catch (e: Exception) {
            android.util.Log.w("JJSouScan", "启动扫码失败 ${e.message}")
            finishQrScan("")
        }
    }

    private fun finishQrScan(text: String) {
        val cb = pendingScanCb ?: return
        pendingScanCb = null
        bridge.call(cb, text)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val result = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (result != null) finishQrScan(result.contents ?: "")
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
        bridge.preloadConfig()
        showSplashFromCache()
    }

    private var splashTimer: Job? = null

    private fun closeSplash() {
        splashTimer?.cancel(); splashTimer = null
        splashView?.let { v -> (v.parent as? ViewGroup)?.removeView(v) }
        splashView = null
        splashIv = null
    }

    /** 开屏停留 seconds 秒后自动关闭；每次换图都重新计时，保证配图完整展示 */
    private fun armSplashTimer(seconds: Int) {
        splashTimer?.cancel()
        splashTimer = lifecycleScope.launch {
            kotlinx.coroutines.delay(seconds * 1000L)
            closeSplash()
        }
    }

    private fun loadSplashImage(image: String, iv: android.widget.ImageView) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val bmp = java.net.URL(image).openStream().use { android.graphics.BitmapFactory.decodeStream(it) }
                withContext(Dispatchers.Main) {
                    if (splashIv === iv && bmp != null) {
                        iv.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                        iv.setImageBitmap(bmp)
                    }
                }
            } catch (_: Exception) {
                // 配图加载失败时回退默认图标，不留白屏
                withContext(Dispatchers.Main) {
                    if (splashIv === iv) iv.setImageResource(R.mipmap.ic_launcher)
                }
            }
        }
    }

    /** 配置拉取回来后刷新开屏：换成后台配图并按配置秒数重新计时 */
    private fun refreshSplashFromCache() {
        splashView ?: return
        val iv = splashIv ?: return
        val sp = try { JSONObject(cachedConfigJson).optJSONObject("splash") } catch (_: Exception) { null } ?: return
        if (!sp.optBoolean("enable", true)) { closeSplash(); return }
        val image = sp.optString("image", "")
        val seconds = sp.optInt("seconds", 3).coerceIn(1, 10)
        if (image.startsWith("http", ignoreCase = true)) {
            val sid = resources.getIdentifier("status_bar_height", "dimen", "android")
            val statusH = if (sid > 0) resources.getDimensionPixelSize(sid) else 0
            iv.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ).apply { setMargins(0, statusH, 0, 0) }
            loadSplashImage(image, iv)
        }
        armSplashTimer(seconds)
    }

    private fun showSplashFromCache() {
        try {
            val sp = try { JSONObject(cachedConfigJson).optJSONObject("splash") } catch (_: Exception) { null }
            if (!(sp?.optBoolean("enable", true) ?: true)) return
            val image = sp?.optString("image", "") ?: ""
            val seconds = (sp?.optInt("seconds", 3) ?: 3).coerceIn(1, 10)
            val root = window.decorView as ViewGroup
            val box = FrameLayout(this).apply { setBackgroundColor(android.graphics.Color.WHITE) }
            val sid = resources.getIdentifier("status_bar_height", "dimen", "android")
            val statusH = if (sid > 0) resources.getDimensionPixelSize(sid) else 0
            val hasImage = image.startsWith("http", ignoreCase = true)
            val iconSize = (130 * resources.displayMetrics.density).toInt()
            val iv = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }
            iv.setImageResource(R.mipmap.ic_launcher)
            val ivLp = if (hasImage) {
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                ).apply { setMargins(0, statusH, 0, 0) }
            } else {
                FrameLayout.LayoutParams(iconSize, iconSize, android.view.Gravity.CENTER)
                    .apply { setMargins(0, statusH, 0, 0) }
            }
            box.addView(iv, ivLp)
            root.addView(box, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            splashView = box
            splashIv = iv
            if (hasImage) {
                loadSplashImage(image, iv)
                armSplashTimer(seconds)
            } else {
                // 缓存无配图：等线上配置回来刷新（refreshSplashFromCache 会用配置秒数重新计时）。
                // 兜底 12 秒（大于配置请求 10 秒超时）：确保配图总能等到，接口彻底失败也能自动关闭。
                armSplashTimer(12)
            }
        } catch (_: Exception) {}
    }

    private var webPrevSbColor: Int? = null
    private var webPrevSbLight: Boolean? = null

    private fun openInAppWeb(url: String) {
        if (url.isBlank()) return
        try {
            closeInAppWeb()
            // 记录进入网页前的状态栏配色，关闭网页时恢复（否则复用发现页颜色）
            webPrevSbColor = sbColor
            webPrevSbLight = sbLightIcons
            val web = WebView(this)
            web.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                loadWithOverviewMode = true
                useWideViewPort = true
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                userAgentString = "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36 JJSouApp"
            }
            web.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    // 识别网页顶部背景色，让状态栏与网页一致
                    view?.evaluateJavascript(
                        "(function(){var els=[document.body,document.documentElement," +
                        "document.querySelector('header'),document.querySelector('nav'),document.querySelector('.header')];" +
                        "for(var i=0;i<els.length;i++){var e=els[i];if(!e)continue;var c=getComputedStyle(e).backgroundColor;" +
                        "if(c&&c!=='transparent'&&c!=='rgba(0, 0, 0, 0)')return c;}return '#FFFFFF';})()"
                    ) { raw ->
                        try {
                            var hex = raw?.trim()?.trim('"') ?: "#FFFFFF"
                            val m = Regex("rgba?\\((\\d+),\\s*(\\d+),\\s*(\\d+)").find(hex)
                            if (m != null) {
                                val r = m.groupValues[1].toInt(); val g = m.groupValues[2].toInt(); val b = m.groupValues[3].toInt()
                                hex = "#" + listOf(r, g, b).joinToString("") { "%02X".format(it) }
                            }
                            val c = Color.parseColor(hex)
                            val lum = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000f
                            val light = lum > 150
                            sbColor = c; sbLightIcons = light
                            runOnUiThread {
                                window.statusBarColor = c
                                WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = light
                            }
                        } catch (_: Exception) {}
                    }
                }
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    if (url.isNullOrBlank()) return false
                    val lower = url.lowercase()
                    if (lower.startsWith("http://") || lower.startsWith("https://")) return false
                    if (!lower.contains("://")) return false
                    try {
                        val intent = if (lower.startsWith("intent://")) {
                            Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                        } else {
                            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(intent)
                    } catch (_: Exception) {
                        Toast.makeText(this@WebAppActivity, "无法打开该应用，请用浏览器访问原网页", Toast.LENGTH_SHORT).show()
                    }
                    view?.post { closeInAppWeb() }
                    return true
                }
            }
            web.webChromeClient = WebChromeClient()
            val root = window.decorView as ViewGroup
            val sid = resources.getIdentifier("status_bar_height", "dimen", "android")
            val statusH = if (sid > 0) resources.getDimensionPixelSize(sid) else 0
            val lp = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ).apply { setMargins(0, statusH, 0, 0) }
            root.addView(web, lp)
            inAppWeb = web
            web.loadUrl(url)
        } catch (e: Exception) {
            inAppWeb = null
            Toast.makeText(this, "APP 内打开失败，已改用浏览器", Toast.LENGTH_SHORT).show()
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {}
        }
    }

    private fun closeInAppWeb() {
        inAppWeb?.let { web ->
            (web.parent as? ViewGroup)?.removeView(web)
            web.stopLoading()
            web.destroy()
        }
        inAppWeb = null
        // 关闭网页后恢复进入前的状态栏配色（主页面自己会再按当前页刷新）
        webPrevSbColor?.let { c ->
            sbColor = c
            sbLightIcons = webPrevSbLight ?: true
            runOnUiThread {
                window.statusBarColor = c
                WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = sbLightIcons
            }
        }
        webPrevSbColor = null
        webPrevSbLight = null
    }

    override fun onBackPressed() {
        if (splashView != null) { closeSplash(); return }
        if (inAppWeb != null) { closeInAppWeb(); return }
        wv.evaluateJavascript("javascript:(function(){if(window.appBack){window.appBack();return true}return false})()") { r ->
            if (r != "true") super.onBackPressed()
        }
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

    private fun closeTorch() {
        if (!torchOn) return
        try {
            torchCameraId?.let { id ->
                (getSystemService(Context.CAMERA_SERVICE) as? android.hardware.camera2.CameraManager)
                    ?.setTorchMode(id, false)
            }
        } catch (_: Throwable) {}
        torchOn = false
        torchCameraId = null
    }

    override fun onStop() {
        closeTorch()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        Stats.onAppResume("webview")
        ClarityTracker.screen("WebAppActivity")
        ClarityTracker.setUser(Stats.did())
        ClarityTracker.reportSessionUrl()
    }

    override fun onPause() {
        Stats.onAppPause()
        super.onPause()
    }

    override fun onDestroy() {
        closeTorch()
        closeSplash()
        closeInAppWeb()
        resetBrightness()
        super.onDestroy()
    }

    inner class Bridge(private val ctx: Context) {
        @JavascriptInterface
        fun configCached(): String = cachedConfigJson

        /** H5 埋点：app.html 页面进入 / 破解软件等事件 */
        @JavascriptInterface
        fun stat(ev: String, page: String, kw: String, disk: String, extra: String) {
            try {
                Stats.add(ev, page, kw, disk, extra)
                if (ev == "page" || ev == "cs") Stats.flush()
                // Clarity：H5 页面浏览 → 自定义事件
                // （WebView 内 pushState 导航不产生原生帧，setCurrentScreenName 可能不生效，事件更可靠）
                if (ev == "page") {
                    val label = page.trim().take(40)
                    if (label.isNotEmpty()) {
                        ClarityTracker.event("page_$label")
                        ClarityTracker.screen(label)
                    }
                }
            } catch (_: Exception) {}
        }

        private suspend fun loadConfigOnce() {
            try {
                val c = Api.appConfig()
                // 网络失败返回的是默认对象，不能覆盖已有的线上配置缓存
                if (c.loaded) {
                    saveConfigJson(buildConfigJson(c).toString())
                    // Clarity 项目 ID / 日志级别：后台「APP 设置」可配，存本地缓存后下次启动生效
                    try {
                        ClarityTracker.applyRemoteConfig(c.clarityProjectId, c.clarityLogLevel)
                    } catch (e: Exception) {
                        android.util.Log.w("JJSouClarity", "应用后台 Clarity 配置失败 ${e.message}")
                    }
                    withContext(Dispatchers.Main) { refreshSplashFromCache() }
                }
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
            put("upstreamHost", c.upstreamHost)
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
            val foods = org.json.JSONArray()
            c.eatFoods.forEach { foods.put(it) }
            put("eatFoods", foods)
            val platforms = org.json.JSONArray()
            c.platforms.forEach { platforms.put(it) }
            put("platforms", platforms)
            put("defaultPlatform", c.defaultPlatform)
            fun crackJson(u: CrackUnlockConfig) = JSONObject()
                .put("type", u.type)
                .put("url", u.url)
                .put("label", u.label)
                .put("openMode", u.openMode)
                .put("plat", u.plat)
                .put("id", u.id)
                .put("title", u.title)
                .put("price", u.price)
                .put("pic", u.pic)
                .put("page", u.page)
                .put("kw", u.kw)
            put("crackUnlock", crackJson(c.crackUnlock))
            val crackArr = org.json.JSONArray()
            c.crackUnlockList.forEach { crackArr.put(crackJson(it)) }
            put("crackUnlockList", crackArr)
            put("splash", JSONObject()
                .put("enable", c.splash.enable)
                .put("image", c.splash.image)
                .put("seconds", c.splash.seconds))
            put("cleanKey", c.cleanKey)
            val discoverArr = org.json.JSONArray()
            c.discoverContent.forEach { discoverArr.put(JSONObject().put("type", it.type).put("title", it.title).put("desc", it.desc).put("target", it.target).put("icon", it.icon).put("openMode", it.openMode).put("lock", it.lock)) }
            put("discoverContent", discoverArr)
            val bannerArr = org.json.JSONArray()
            c.banners.forEach { b -> bannerArr.put(JSONObject().put("title", b.title).put("sub", b.sub).put("type", b.type).put("value", b.value).put("cfg", b.cfg).put("img", b.img).put("openMode", b.openMode).put("bg", b.bg)) }
            put("banners", bannerArr)
            if (c.discoverLayout.isNotBlank()) put("discoverLayout", JSONObject(c.discoverLayout))
            put("discoverTitle", c.discoverTitle)
            put("discoverSub", c.discoverSub)
            val lifeIconObj = JSONObject()
            c.discoverIcons.life.forEach { (k, v) -> lifeIconObj.put(k, v) }
            val lifeOrderArr = org.json.JSONArray()
            c.discoverIcons.lifeOrder.forEach { lifeOrderArr.put(it) }
            put("discoverIcons", JSONObject()
                .put("novel", c.discoverIcons.novel)
                .put("drama", c.discoverIcons.drama)
                .put("life", lifeIconObj)
                .put("lifeOrder", lifeOrderArr))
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

        /** 实时热搜榜：与后台「热搜管理」同源（search.hot），不受 app.config 缓存影响 */
        @JavascriptInterface
        fun hotRank(cb: String) {
            lifecycleScope.launch {
                var out = "[]"
                try {
                    val text = Api.getRaw("${Api.BASE_URL}/api/index.php?action=search.hot&limit=10")
                    if (!text.isNullOrEmpty()) {
                        val j = JSONObject(text)
                        val arr = j.optJSONArray("hotList") ?: j.optJSONArray("list") ?: j.optJSONArray("data")
                        if (arr != null) {
                            val outArr = org.json.JSONArray()
                            for (i in 0 until arr.length()) {
                                val o = arr.optJSONObject(i) ?: continue
                                outArr.put(JSONObject().apply {
                                    put("keyword", o.optString("keyword", ""))
                                    put("cnt", o.optInt("cnt", 0))
                                })
                            }
                            out = outArr.toString()
                        }
                    }
                } catch (_: Exception) {}
                call(cb, out)
            }
        }

        @JavascriptInterface
        fun search(kw: String, disk: String, cb: String) {
            lifecycleScope.launch {
                // 前端按当前平台发起检索，服务端按 disk 过滤；空值一律回退全平台
                val realDisk = if (disk.isBlank() || disk == "全部") "全部" else disk
                ClarityTracker.event("search")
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
                ClarityTracker.event("transfer")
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
                torchOn = on
                torchCameraId = if (on) id else null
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
        fun qrScan(cb: String) {
            pendingScanCb = cb
            this@WebAppActivity.runOnUiThread {
                if (ContextCompat.checkSelfPermission(this@WebAppActivity, Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED
                ) {
                    startQrScan()
                } else {
                    ActivityCompat.requestPermissions(
                        this@WebAppActivity, arrayOf(Manifest.permission.CAMERA), reqScan
                    )
                }
            }
        }

        @JavascriptInterface
        fun openInApp(url: String) {
            this@WebAppActivity.runOnUiThread { openInAppWeb(url) }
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
                            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36 JJSouApp")
                            conn.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                            val maxBytes = 20 * 1024 * 1024
                            if (conn.contentLength > maxBytes) throw IllegalArgumentException("image too large")
                            conn.inputStream.use { input ->
                                val out = java.io.ByteArrayOutputStream()
                                val buf = ByteArray(8192)
                                var total = 0
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    total += n
                                    if (total > maxBytes) throw IllegalArgumentException("image too large")
                                    out.write(buf, 0, n)
                                }
                                out.toByteArray()
                            }
                        } finally {
                            conn.disconnect()
                        }
                    }
                    val isPng = bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
                    val isJpg = bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
                    val isGif = bytes.size > 6 && bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte()
                    val isWebp = bytes.size > 12 && bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte() && bytes[8] == 0x57.toByte() && bytes[9] == 0x45.toByte() && bytes[10] == 0x42.toByte() && bytes[11] == 0x50.toByte()
                    if (!(isPng || isJpg || isGif || isWebp)) throw IllegalArgumentException("downloaded content is not an image")
                    val ext = when { isJpg -> "jpg"; isGif -> "gif"; isWebp -> "webp"; else -> "png" }
                    val mime = when { isJpg -> "image/jpeg"; isGif -> "image/gif"; isWebp -> "image/webp"; else -> "image/png" }
                    val name = "jjsou_${System.currentTimeMillis()}.$ext"
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        val values = android.content.ContentValues().apply {
                            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                            put(android.provider.MediaStore.Images.Media.MIME_TYPE, mime)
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
                        android.media.MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf(mime), null)
                        ok = true
                    }
                } catch (e: Exception) { ok = false }
                withContext(Dispatchers.Main) {
                    call(cb, if (ok) "true" else "false")
                    Toast.makeText(ctx, if (ok) "图片已保存到相册 Pictures/JJ搜" else "保存失败，请重试", Toast.LENGTH_SHORT).show()
                }
            }
        }

        /** 触发服务端转存队列清理（队列模式，能删 APP 目录；WebView 端保留入口） */
        @JavascriptInterface
        fun autoClean(cb: String) {
            lifecycleScope.launch(Dispatchers.IO) {
                val key = try { JSONObject(cachedConfigJson).optString("cleanKey", "") } catch (_: Exception) { "" }
                val ok = Api.autoClean(key)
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
                val u = url.lowercase()
                // 深链 scheme 已明确目标 APP 时，优先按 scheme 选包，避免被平台名绑错
                // （淘宝闪购接口同时返回 tbopen:// 淘宝APP 和 eleme:// 饿了么APP）
                val (pkg, homeScheme) = when {
                    u.startsWith("weixin://") || u.startsWith("wechat://") ->
                        Pair("com.tencent.mm", "weixin://")
                    u.startsWith("eleme://") || u.startsWith("ele://") ->
                        Pair("me.ele", "eleme://")
                    u.startsWith("tbopen://") || u.startsWith("taobao://") ->
                        Pair("com.taobao.taobao", "taobao://")
                    u.startsWith("imeituan://") || u.startsWith("meituanwaimai://") ->
                        Pair("com.meituan.waimai", "meituanwaimai://waimai.meituan.com/")
                    disk.contains("淘宝") || disk.contains("闪购") || d.contains("taobao") ->
                        Pair("com.taobao.taobao", "taobao://")
                    disk.contains("京东") || d.contains("jd") || d.contains("jingdong") ->
                        Pair("com.jingdong.app.mall", "openapp.jdmobile://")
                    disk.contains("拼多多") || d.contains("pdd") || d.contains("pinduoduo") ->
                        Pair("com.xunmeng.pinduoduo", "pinduoduo://")
                    disk.contains("唯品会") || d.contains("vip") ->
                        Pair("com.achievo.vipshop", "vipshop://")
                    disk.contains("美团") || d.contains("meituan") || d.contains("waimai") ->
                        Pair("com.meituan.waimai", "meituanwaimai://waimai.meituan.com/")
                    disk.contains("微信") || d.contains("weixin") || d.contains("wechat") ->
                        Pair("com.tencent.mm", "weixin://")
                    disk.contains("百度") || d.contains("baidu") ->
                        // 百度网盘自己的 scheme 是 bdnetdisk://；baiduboxapp:// 属于「百度 APP」，会把网盘分享链接带偏
                        Pair("com.baidu.netdisk", "bdnetdisk://")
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

                // 1) 已有 scheme（电商转链生成的深链）
                // 微信/饿了么/淘宝/美团深链先不带包名直接 ACTION_VIEW，让系统按 scheme 匹配目标 APP；
                // setPackage 可能因 Android 11 包可见性或 APP 未声明该 scheme 而 resolveActivity=null。
                if (url.isNotEmpty() && !url.startsWith("http", ignoreCase = true)) {
                    val byScheme = u.startsWith("weixin://") || u.startsWith("wechat://") ||
                            u.startsWith("eleme://") || u.startsWith("ele://") ||
                            u.startsWith("tbopen://") || u.startsWith("taobao://") ||
                            u.startsWith("imeituan://")
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (!byScheme && installed && pkg.isNotEmpty()) i.setPackage(pkg)
                    if (tryStart(i)) { finish(true); return@runOnUiThread }
                    // 系统按 scheme 匹配失败时，再试显式限定目标包
                    if (byScheme && installed && pkg.isNotEmpty()) {
                        val i2 = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            .addCategory(Intent.CATEGORY_BROWSABLE)
                            .setPackage(pkg)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        if (tryStart(i2)) { finish(true); return@runOnUiThread }
                    }
                }
                // 2) 已安装：显式 setPackage 拉起该 APP（最稳，避开 scheme 匹配歧义）
                if (installed && url.isNotEmpty()) {
                    // ②a 百度网盘：必须先走官方业务深链 bdnetdisk://n/action.SHARE_LINK。
                    //     直接用 https + setPackage，App Link 只会把 App 首页拉起来（有时还会在首页
                    //     弹一个「识别到链接」的小窗），根本落不到分享/转存页。
                    if (pkg == "com.baidu.netdisk") {
                        val deep = NetdiskLinks.baiduShareDeepLink(url)
                        if (!deep.isNullOrEmpty()) {
                            val di = Intent(Intent.ACTION_VIEW, Uri.parse(deep))
                                .addCategory(Intent.CATEGORY_BROWSABLE)
                                .setPackage(pkg)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            if (tryStart(di)) { finish(true); return@runOnUiThread }
                        }
                    }
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                        .setPackage(pkg)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (tryStart(i)) { finish(true); return@runOnUiThread }
                    // 网盘分享页不一定接受普通 https ACTION_VIEW，再试各网盘自有 scheme
                    val deepLinks = when (pkg) {
                        // 百度网盘只有 bdnetdisk://；baidupcs:// 未注册、baiduboxapp:// 属于「百度 APP」
                        "com.baidu.netdisk" -> listOf("bdnetdisk://")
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

        fun call(cb: String, arg: String) {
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
