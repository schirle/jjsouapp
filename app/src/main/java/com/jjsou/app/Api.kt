package com.jjsou.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class HotCard(val title: String, val desc: String, val action: String)
data class HotItem(val keyword: String, val cnt: Int)
data class FilmPage(val slug: String, val title: String, val desc: String, val toolDesc: String = "")
data class TabItem(val name: String = "", val icon: String = "")
data class CrackUnlockConfig(
    val type: String = "",
    val url: String = "",
    val label: String = "",
    val openMode: String = "browser",
    val plat: String = "",
    val id: String = "",
    val title: String = "",
    val price: String = "",
    val pic: String = "",
    val page: Int = 0,
    val kw: String = ""
)
data class DiscoverContent(val type: String = "", val title: String = "", val desc: String = "", val target: String = "", val icon: String = "", val openMode: String = "browser", val lock: Boolean = false)
data class SplashConfig(val enable: Boolean = true, val image: String = "", val seconds: Int = 3)
data class BannerItem(val title: String = "", val sub: String = "", val type: String = "link", val value: String = "", val img: String = "", val openMode: String = "browser", val bg: String = "", val cfg: String = "")
data class DiscoverIcons(val novel: String = "", val drama: String = "", val life: Map<String, String> = emptyMap(), val lifeOrder: List<String> = emptyList())
data class AppConfig(
    val greeting: String = "找资源，就用勾勾盘搜",
    val appName: String = "勾勾盘搜",
    val appIcon: String = "",
    val cmsCid: String = "oYKybp2",
    val hdk: String = "61ECF643D43A",
    val tbPid: String = "mm_117725994_46178519_114488000127",
    val tbName: String = "邓学松tb",
    val jdUnion: String = "1000212725",
    val pddPid: String = "38955450_276891479",
    val vipPid: String = "vipshop",
    val tbSearchPid: String = "mm_117725994_46178519_110927650171",
    val tabs: List<TabItem> = emptyList(),
    val subtitle: String = "聚合全网公开网盘资源，一键搜索直达",
    val hotTitle: String = "热门资源",
    val hotCards: List<HotCard> = emptyList(),
    val hotList: List<HotItem> = emptyList(),
    val feedbackKey: String = "",
    val downloadUrl: String = "",
    val upstreamHost: String = "",
    val searchPlaceholder: String = "搜索网盘资源",
    val resultPlaceholder: String = "输入关键词搜索",
    val eatFoods: List<String> = emptyList(),
    val platforms: List<String> = emptyList(),
    val defaultPlatform: String = "",
    val versionCode: Int = 0,
    val versionName: String = "",
    val updateDesc: String = "",
    val crackUnlock: CrackUnlockConfig = CrackUnlockConfig(),
    val crackUnlockList: List<CrackUnlockConfig> = emptyList(),
    val discoverContent: List<DiscoverContent> = emptyList(),
    val splash: SplashConfig = SplashConfig(),
    val cleanKey: String = "",
    val filmPages: List<FilmPage> = emptyList(),
    val banners: List<BannerItem> = emptyList(),
    val discoverLayout: String = "",
    val discoverTitle: String = "",
    val discoverSub: String = "",
    val discoverIcons: DiscoverIcons = DiscoverIcons(),
    val clarityProjectId: String = "",
    val clarityLogLevel: String = "",
    val loaded: Boolean = true
)

/**
 * 网络层：直接调用现有 PHP 站点 API。
 * - search / transfer.save 均为 POST（后端非 GET 白名单，GET 会 405）
 * - 不做任何 Cookie / CSRF：这两个接口是公开接口（同站校验在无 Origin/Referer 时放行）
 */
object Api {

    /** 站点根地址，改成你自己的域名（结尾不要带斜杠） */
    const val BASE_URL = "https://www.jjsou.com"
    private const val API = "$BASE_URL/api/index.php"
    private const val UA = "JJSou-Android/1.0"

    /** 网页端同款上游检索 API（直连，失败再回退本站代理）。后台「资源接口」可覆盖，默认同网页端 */
    private const val UPSTREAM_URL = "https://jjsou.pages.dev/api/search"
    @Volatile
    private var upstreamOverride: String = ""

    /** 由 app.config 下发的上游域名覆盖（后台配置，跟随网页端） */
    fun setUpstream(url: String) {
        val u = url.trim()
        upstreamOverride = if (u.startsWith("http", ignoreCase = true)) u.trimEnd('/') else ""
    }

    private fun upstreamUrl(): String = upstreamOverride.ifEmpty { UPSTREAM_URL }

    private val CHANNEL_TO_DISK = mapOf(
        "quark" to "夸克网盘", "baidu" to "百度网盘", "xunlei" to "迅雷网盘", "uc" to "UC网盘",
        "guangya" to "光鸭网盘", "gy" to "光鸭网盘", "aliyun" to "阿里云盘", "123" to "123网盘",
        "115" to "115网盘", "tianyi" to "天翼云盘", "mobile" to "移动云盘", "magnet" to "BT"
    )
    /** 中文平台名 -> 上游 cloud_types 键（POST 搜索时下推给上游，拿该平台全量结果） */
    private val DISK_TO_CHANNEL = mapOf(
        "夸克网盘" to "quark", "百度网盘" to "baidu", "迅雷网盘" to "xunlei", "UC网盘" to "uc",
        "光鸭网盘" to "guangya", "阿里云盘" to "aliyun", "123网盘" to "123", "115网盘" to "115",
        "天翼云盘" to "tianyi", "移动云盘" to "mobile", "BT" to "magnet"
    )

    /** 网盘中文名 -> 上游 channel（筛选时用），与前端 api.js 的 DISK_CHANNEL 一致 */
    val DISK_CHANNELS = listOf("全部", "夸克网盘", "百度网盘", "UC网盘", "迅雷网盘", "阿里云盘", "123网盘", "115网盘", "天翼云盘", "BT")

    /**
     * 统一 HTTP 请求：保证流与连接一定关闭。
     * readErrorBody=true 时保留网站代理原有的「非 2xx 也读 errorStream」语义。
     */
    private fun request(
        method: String,
        url: String,
        body: String? = null,
        timeoutMs: Int = 15000,
        headers: Map<String, String> = emptyMap(),
        readErrorBody: Boolean = false
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            conn = c
            c.requestMethod = method
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.setRequestProperty("User-Agent", UA)
            val did = Stats.did()
            if (did.isNotEmpty()) c.setRequestProperty("X-JJSou-DID", did)
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                OutputStreamWriter(c.outputStream, "UTF-8").use { w ->
                    w.write(body)
                    w.flush()
                }
            }
            val code = c.responseCode
            if (code !in 200..299 && !readErrorBody) return null
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            stream?.use { BufferedReader(InputStreamReader(it, "UTF-8")).readText() }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** 通用 POST：返回原始 JSON（供 WebView bridge 调 novel/short 等接口） */
    suspend fun postRaw(action: String, body: JSONObject): String? = withContext(Dispatchers.IO) {
        val r = post(action, body)
        if (r.isNullOrEmpty()) null else r
    }

    /** 通用 GET：返回原始文本（供 WebView bridge 读静态 json） */
    suspend fun getRaw(url: String, timeoutMs: Int = 15000): String? = withContext(Dispatchers.IO) {
        request("GET", url, timeoutMs = timeoutMs)
    }

    private fun post(action: String, body: JSONObject, timeoutMs: Int = 25000): String? {
        // 注意：不设置 Origin / Referer，后端同站校验在无这些头时直接放行
        return request(
            method = "POST",
            url = "$API?action=$action",
            body = body.toString(),
            timeoutMs = timeoutMs,
            headers = mapOf(
                "Content-Type" to "application/json; charset=utf-8",
                "Accept" to "application/json"
            ),
            readErrorBody = true
        )
    }

    /** 网页同款：直连上游 POST 检索，解析 merged_by_type；失败或无结果返回 null
     *  指定平台时带 cloud_types——上游对该分类全量返回；不带则每类只给默认6条。
     *  请求体四键固定（kw, cloud_types, key, type）：与网页端 api.js / 后端 lib/zjapi.php 完全一致
     *  （上游按请求体缓存，键或顺序变了缓存就不命中；key/type 是新参数名，两套并存上游按哪套都能用）。 */
    private suspend fun searchUpstream(keyword: String, disk: String): SearchResult? = withContext(Dispatchers.IO) {
        try {
            val channel = DISK_TO_CHANNEL[disk] ?: ""
            val body = JSONObject().apply {
                put("kw", keyword)
                put("cloud_types", channel)
                put("key", keyword)
                put("type", channel)
            }.toString()
            val text = request(
                method = "POST", url = upstreamUrl(), body = body, timeoutMs = 20000,
                headers = mapOf(
                    "Content-Type" to "application/json;charset=utf-8",
                    "Accept" to "application/json"
                )
            ) ?: return@withContext null
            val j = JSONObject(text)
            if (j.optInt("code", -1) != 0) return@withContext null
            val merged = j.optJSONObject("data")?.optJSONObject("merged_by_type") ?: return@withContext null
            val seen = HashSet<String>()
            val list = mutableListOf<ResourceItem>()
            val channels = merged.keys()
            while (channels.hasNext()) {
                val ch = channels.next()
                val arr = merged.optJSONArray(ch) ?: continue
                for (i in 0 until arr.length()) {
                    val it = arr.optJSONObject(i) ?: continue
                    var link = it.optString("url", "")
                    if (link.isEmpty()) link = it.optString("link", "")
                    link = link.trim()
                    if (link.isEmpty() || !seen.add(link)) continue
                    var pwd = it.optString("password", "")
                    if (pwd.isEmpty()) pwd = it.optString("pwd", "")
                    if (pwd.isEmpty()) pwd = it.optString("code", "")
                    var title = it.optString("note", "")
                    if (title.isEmpty()) title = it.optString("title", "")
                    if (title.isEmpty()) title = "网盘资源"
                    val date = it.optString("datetime", "")
                        .replace("T", " ").replace(Regex("\\.\\d+.*$"), "")
                    list.add(ResourceItem(
                        url = link, title = title.trim(), code = pwd.trim().ifEmpty { "无" },
                        disk = CHANNEL_TO_DISK[ch] ?: ch, channel = ch,
                        date = date, source = "zjapi"
                    ))
                }
            }
            if (list.isEmpty()) null else SearchResult(results = list, total = list.size, source = "zjapi")
        } catch (e: Exception) { null }
    }

    /** 轻量本地检索：只取后台手动添加的资源，供直连上游时置顶合并 */
    private suspend fun searchLocal(keyword: String, disk: String): List<ResourceItem> = withContext(Dispatchers.IO) {
        try {
            val body = JSONObject().apply { put("q", keyword); put("disk", disk); put("localOnly", 1) }
            val text = post("search", body) ?: return@withContext emptyList()
            val arr = JSONObject(text).optJSONArray("results") ?: return@withContext emptyList()
            val list = mutableListOf<ResourceItem>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(ResourceItem(
                    id = o.optString("id", ""), title = o.optString("title", ""),
                    desc = o.optString("desc", ""), url = o.optString("url", ""),
                    disk = o.optString("disk", ""), code = o.optString("code", ""),
                    channel = o.optString("channel", ""), size = o.optString("size", ""),
                    date = o.optString("date", ""), source = "local"
                ))
            }
            list
        } catch (e: Exception) { emptyList() }
    }

    /** 搜索关键词：后台自定义资源优先直出，未命中再走上游 */
    suspend fun search(keyword: String, disk: String = "全部", sort: String = "hot"): SearchResult = withContext(Dispatchers.IO) {
        Stats.add("search", kw = keyword, disk = disk)
        // 后台自定义资源优先：本地命中就不再等上游，避免慢加载；也不需要转存
        val local = searchLocal(keyword, disk)
        if (local.isNotEmpty()) {
            return@withContext SearchResult(results = local, total = local.size, source = "local")
        }
        val up = searchUpstream(keyword, disk)
        if (up != null) return@withContext up
        val body = JSONObject().apply {
            put("q", keyword)
            put("cat", "全部")
            put("fileType", "全部")
            put("disk", disk)
            put("sort", sort)
            put("page", 1)
        }
        val text = post("search", body) ?: return@withContext SearchResult(error = "网络请求失败，请检查网络或域名配置")
        try {
            val j = JSONObject(text)
            // 兼容 {"ok":false,"error":"..."} 与 {"error":true,"message":"..."} 两种错误形态
            val err = when {
                j.optBoolean("error", false) -> j.optString("message", j.optString("error", ""))
                j.has("ok") && !j.optBoolean("ok", true) -> j.optString("error", j.optString("message", ""))
                else -> j.optString("error", "")
            }
            if (err.isNotBlank()) return@withContext SearchResult(error = err)
            val arr = j.optJSONArray("results")
            val list = mutableListOf<ResourceItem>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    list.add(ResourceItem(
                        id = o.optString("id", ""),
                        title = o.optString("title", ""),
                        desc = o.optString("desc", ""),
                        url = o.optString("url", ""),
                        disk = o.optString("disk", ""),
                        code = o.optString("code", ""),
                        channel = o.optString("channel", ""),
                        size = o.optString("size", ""),
                        date = o.optString("date", ""),
                        source = o.optString("source", "")
                    ))
                }
            }
            SearchResult(
                results = list,
                total = j.optInt("total", list.size),
                source = j.optString("source", "")
            )
        } catch (e: Exception) {
            SearchResult(error = "解析数据失败：${e.message ?: ""}")
        }
    }

    /** 一键转存（转存到站长网盘账号，生成新分享链接） */
    suspend fun transfer(url: String, code: String, disk: String): TransferResult = withContext(Dispatchers.IO) {
        Stats.add("transfer", disk = disk)
        val body = JSONObject().apply {
            put("url", url)
            put("code", code)
            put("disk", disk)
        }
        val text = post("transfer.save", body, timeoutMs = 120000) ?: return@withContext TransferResult(error = "网络请求失败")
        try {
            val j = JSONObject(text)
            TransferResult(
                ok = j.optBoolean("ok", false),
                url = j.optString("url", ""),
                code = j.optString("code", ""),
                disk = j.optString("disk", disk),
                note = j.optString("note", ""),
                error = j.optString("error", "")
            )
        } catch (e: Exception) {
            TransferResult(error = "解析数据失败：${e.message ?: ""}")
        }
    }

    /** APP 首页配置（公开只读）：问候语 / 副标题 / 热门推荐，后台「APP 设置」可配 */
    suspend fun appConfig(): AppConfig = withContext(Dispatchers.IO) {
        try {
            val text = request("GET", "$API?action=app.config", timeoutMs = 10000)
                ?: return@withContext AppConfig(loaded = false)
            val j = JSONObject(text)
            val cardsArr = j.optJSONArray("hotCards")
            val cards = mutableListOf<HotCard>()
            if (cardsArr != null) {
                for (i in 0 until cardsArr.length()) {
                    val o = cardsArr.getJSONObject(i)
                    cards.add(HotCard(o.optString("title", ""), o.optString("desc", ""), o.optString("action", "")))
                }
            }
            val hotListArr = j.optJSONArray("hotList")
            val hotList = mutableListOf<HotItem>()
            if (hotListArr != null) {
                for (i in 0 until hotListArr.length()) {
                    val o = hotListArr.getJSONObject(i)
                    hotList.add(HotItem(o.optString("keyword", ""), o.optInt("cnt", 0)))
                }
            }
            val filmArr = j.optJSONArray("filmPages")
            val filmPages = mutableListOf<FilmPage>()
            if (filmArr != null) {
                for (i in 0 until filmArr.length()) {
                    val o = filmArr.getJSONObject(i)
                    val slug = o.optString("slug", "").trim()
                    if (slug.isNotEmpty()) filmPages.add(FilmPage(slug, o.optString("title", ""), o.optString("desc", ""), o.optString("toolDesc", "")))
                }
            }
            val bannerArr = j.optJSONArray("banners")
            val banners = mutableListOf<BannerItem>()
            if (bannerArr != null) {
                for (i in 0 until bannerArr.length()) {
                    val o = bannerArr.optJSONObject(i) ?: continue
                    val title = o.optString("title", "").trim()
                    if (title.isNotEmpty()) banners.add(BannerItem(title, o.optString("sub", ""), o.optString("type", "link"), o.optString("value", ""), o.optString("img", ""), o.optString("openMode", "browser"), o.optString("bg", ""), o.optString("cfg", "")))
                }
            }
            val iconObj = j.optJSONObject("discoverIcons")
            val lifeIconObj = iconObj?.optJSONObject("life")
            val lifeIcons = mutableMapOf<String, String>()
            if (lifeIconObj != null) {
                val keys = lifeIconObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = lifeIconObj.optString(key, "").trim()
                    if (value.isNotEmpty()) lifeIcons[key] = value
                }
            }
            val lifeOrderArr = iconObj?.optJSONArray("lifeOrder")
            val lifeOrder = mutableListOf<String>()
            if (lifeOrderArr != null) {
                for (i in 0 until lifeOrderArr.length()) {
                    val key = lifeOrderArr.optString(i, "").trim()
                    if (key.isNotEmpty()) lifeOrder.add(key)
                }
            }
            val discoverIcons = DiscoverIcons(
                novel = (iconObj?.optString("novel", "") ?: "").trim(),
                drama = (iconObj?.optString("drama", "") ?: "").trim(),
                life = lifeIcons,
                lifeOrder = lifeOrder
            )
            val foodsArr = j.optJSONArray("eatFoods")
            val foods = mutableListOf<String>()
            if (foodsArr != null) {
                for (i in 0 until foodsArr.length()) {
                    val v = foodsArr.optString(i, "").trim()
                    if (v.isNotEmpty()) foods.add(v)
                }
            }
            val tabsArr = j.optJSONArray("tabs")
            val tabs = mutableListOf<TabItem>()
            if (tabsArr != null) {
                for (i in 0 until tabsArr.length()) {
                    val o = tabsArr.optJSONObject(i) ?: continue
                    tabs.add(TabItem(o.optString("name", ""), o.optString("icon", "")))
                }
            }
            val platformsArr = j.optJSONArray("platforms")
            val platforms = mutableListOf<String>()
            if (platformsArr != null) {
                for (i in 0 until platformsArr.length()) {
                    val v = platformsArr.optString(i, "").trim()
                    if (v.isNotEmpty()) platforms.add(v)
                }
            }
            val crackObj = j.optJSONObject("crackUnlock")
            val crackUnlock = if (crackObj != null) CrackUnlockConfig(
                type = crackObj.optString("type", ""),
                url = crackObj.optString("url", ""),
                label = crackObj.optString("label", ""),
                openMode = crackObj.optString("openMode", "browser"),
                plat = crackObj.optString("plat", ""),
                id = crackObj.optString("id", ""),
                title = crackObj.optString("title", ""),
                price = crackObj.optString("price", ""),
                pic = crackObj.optString("pic", ""),
                page = crackObj.optInt("page", 0),
                kw = crackObj.optString("kw", "")
            ) else CrackUnlockConfig()
            val crackArr = j.optJSONArray("crackUnlockList")
            val crackUnlockList = mutableListOf<CrackUnlockConfig>()
            if (crackArr != null) {
                for (i in 0 until crackArr.length()) {
                    val o = crackArr.optJSONObject(i) ?: continue
                    crackUnlockList.add(CrackUnlockConfig(
                        type = o.optString("type", ""), url = o.optString("url", ""),
                        label = o.optString("label", ""), openMode = o.optString("openMode", "browser"),
                        plat = o.optString("plat", ""), id = o.optString("id", ""),
                        title = o.optString("title", ""), price = o.optString("price", ""),
                        pic = o.optString("pic", ""), page = o.optInt("page", 0), kw = o.optString("kw", "")
                    ))
                }
            }
            if (crackUnlockList.isEmpty() && crackUnlock.type.isNotEmpty()) crackUnlockList.add(crackUnlock)
            val discoverArr = j.optJSONArray("discoverContent")
            val discoverContentList = mutableListOf<DiscoverContent>()
            if (discoverArr != null) {
                for (i in 0 until discoverArr.length()) {
                    val o = discoverArr.optJSONObject(i) ?: continue
                    discoverContentList.add(DiscoverContent(
                        type = o.optString("type", ""), title = o.optString("title", ""),
                        desc = o.optString("desc", ""), target = o.optString("target", ""), icon = o.optString("icon", ""),
                        openMode = o.optString("openMode", "browser"), lock = o.optBoolean("lock", false)
                    ))
                }
            }
            val sp = j.optJSONObject("splash")
            val splash = SplashConfig(
                enable = sp?.optBoolean("enable", true) ?: true,
                image = sp?.optString("image", "") ?: "",
                seconds = (sp?.optInt("seconds", 3) ?: 3).coerceIn(1, 10)
            )
            val upstream = j.optString("upstreamHost", "")
            setUpstream(upstream)
            AppConfig(
                greeting = j.optString("greeting", "想搜点什么？"),
                appName = j.optString("appName", "勾勾盘搜"),
                appIcon = j.optString("appIcon", ""),
                cmsCid = j.optString("cmsCid", "oYKybp2"),
                hdk = j.optString("hdk", "61ECF643D43A"),
                tbPid = j.optString("tbPid", "mm_117725994_46178519_114488000127"),
                tbName = j.optString("tbName", "邓学松tb"),
                jdUnion = j.optString("jdUnion", "1000212725"),
                pddPid = j.optString("pddPid", "38955450_276891479"),
                vipPid = j.optString("vipPid", "vipshop"),
                tbSearchPid = j.optString("tbSearchPid", "mm_117725994_46178519_110927650171"),
                tabs = tabs,
                subtitle = j.optString("subtitle", "聚合全网公开网盘资源，一键搜索直达"),
                hotTitle = j.optString("hotTitle", "热门资源"),
                hotCards = cards,
                hotList = hotList,
                feedbackKey = j.optString("feedbackKey", ""),
                downloadUrl = j.optString("downloadUrl", ""),
                upstreamHost = upstream,
                searchPlaceholder = j.optString("searchPlaceholder", "搜索网盘资源"),
                resultPlaceholder = j.optString("resultPlaceholder", "输入关键词搜索"),
                eatFoods = foods,
                platforms = platforms,
                defaultPlatform = j.optString("defaultPlatform", ""),
                versionCode = j.optInt("versionCode", 0),
                versionName = j.optString("versionName", ""),
                updateDesc = j.optString("updateDesc", ""),
                crackUnlock = crackUnlock,
                crackUnlockList = crackUnlockList,
                discoverContent = discoverContentList,
                splash = splash,
                cleanKey = j.optString("cleanKey", ""),
                filmPages = filmPages,
                banners = banners,
                discoverLayout = j.optJSONObject("discoverLayout")?.toString() ?: "",
                discoverTitle = j.optString("discoverTitle", ""),
                discoverSub = j.optString("discoverSub", ""),
                discoverIcons = discoverIcons,
                clarityProjectId = j.optString("clarityProjectId", ""),
                clarityLogLevel = j.optString("clarityLogLevel", "")
            )
        } catch (e: Exception) {
            AppConfig(loaded = false)
        }
    }

    /** APP 意见反馈：直连 Web3Forms，返回原始响应 */
    suspend fun feedback(accessKey: String, name: String, email: String, message: String): String? = withContext(Dispatchers.IO) {
        if (accessKey.isBlank()) return@withContext null
        val body = JSONObject().apply {
            put("access_key", accessKey)
            put("subject", "APP意见反馈：$name")
            put("from_name", "勾勾盘搜APP")
            put("name", name)
            put("email", email)
            put("message", message)
        }
        request(
            method = "POST",
            url = "https://api.web3forms.com/submit",
            body = body.toString(),
            headers = mapOf(
                "Content-Type" to "application/json; charset=utf-8",
                "Accept" to "application/json"
            ),
            readErrorBody = true
        )
    }

    /** 查询哪些网盘已开启转存（公开只读） */
    suspend fun transferStatus(): List<String> = withContext(Dispatchers.IO) {
        try {
            val text = request("GET", "$API?action=transfer.status") ?: return@withContext emptyList()
            val j = JSONObject(text)
            val arr = j.optJSONArray("enabled") ?: return@withContext emptyList()
            (0 until arr.length()).map { arr.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** 触发服务端转存队列清理（使用后台配置的 APP Key；未配置则不清理） */
    suspend fun autoClean(key: String): Boolean = withContext(Dispatchers.IO) {
        if (key.isBlank()) return@withContext false
        try {
            val enc = java.net.URLEncoder.encode(key, "UTF-8")
            val text = request("GET", "$API?action=transfer.cron&key=$enc&all=1&skip=10")
                ?: return@withContext false
            JSONObject(text).optBoolean("ok", false)
        } catch (e: Exception) { false }
    }
}
