package com.jjsou.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class HotWord(val title: String, val kw: String)
data class HotCard(val title: String, val desc: String, val action: String)
data class HotItem(val keyword: String, val cnt: Int)
data class FilmPage(val slug: String, val title: String, val desc: String, val toolDesc: String = "")
data class TabItem(val name: String = "", val icon: String = "")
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
    val hotWords: List<HotWord> = emptyList(),
    val feedbackKey: String = "",
    val downloadUrl: String = "",
    val searchPlaceholder: String = "搜索网盘资源",
    val resultPlaceholder: String = "输入关键词搜索",
    val eatFoods: List<String> = emptyList(),
    val platforms: List<String> = emptyList(),
    val defaultPlatform: String = "",
    val versionCode: Int = 0,
    val versionName: String = "",
    val updateDesc: String = "",
    val rewardUnitId: String = "",
    val filmPages: List<FilmPage> = emptyList()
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

    /** 网页端同款上游检索 API（直连，失败再回退本站代理） */
    private const val UPSTREAM_URL = "https://jjsou.pages.dev/api/search"

    /** 与前端 api.js 一致的 channel 映射 */
    private val DISK_TO_CHANNEL = mapOf(
        "夸克网盘" to "quark", "百度网盘" to "baidu", "迅雷网盘" to "xunlei", "UC网盘" to "uc",
        "阿里云盘" to "aliyun", "123网盘" to "123", "115网盘" to "115",
        "天翼云盘" to "tianyi", "移动云盘" to "mobile", "BT" to "magnet"
    )
    private val CHANNEL_TO_DISK = mapOf(
        "quark" to "夸克网盘", "baidu" to "百度网盘", "xunlei" to "迅雷网盘", "uc" to "UC网盘",
        "guangya" to "光鸭网盘", "gy" to "光鸭网盘", "aliyun" to "阿里云盘", "123" to "123网盘",
        "115" to "115网盘", "tianyi" to "天翼云盘", "mobile" to "移动云盘", "magnet" to "BT"
    )

    /** 网盘中文名 -> 上游 channel（筛选时用），与前端 api.js 的 DISK_CHANNEL 一致 */
    val DISK_CHANNELS = listOf("全部", "夸克网盘", "百度网盘", "UC网盘", "迅雷网盘", "阿里云盘", "123网盘", "115网盘", "天翼云盘", "BT")

    /** 通用 POST：返回原始 JSON（供 WebView bridge 调 novel/short 等接口） */
    suspend fun postRaw(action: String, body: JSONObject): String? = withContext(Dispatchers.IO) {
        val r = post(action, body)
        if (r.isNullOrEmpty()) null else r
    }

    /** 通用 GET：返回原始文本（供 WebView bridge 读静态 json） */
    suspend fun getRaw(url: String, timeoutMs: Int = 15000): String? = withContext(Dispatchers.IO) {
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("User-Agent", "JJSou-Android/1.0")
            val reader = BufferedReader(InputStreamReader(conn.inputStream, "UTF-8"))
            val text = reader.readText()
            reader.close()
            conn.disconnect()
            text
        } catch (e: Exception) { null }
    }

    private fun post(action: String, body: JSONObject, timeoutMs: Int = 25000): String? {
        return try {
            val conn = URL("$API?action=$action").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "JJSou-Android/1.0")
            // 注意：不设置 Origin / Referer，后端同站校验在无这些头时直接放行
            val writer = OutputStreamWriter(conn.outputStream, "UTF-8")
            writer.write(body.toString())
            writer.flush()
            writer.close()
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val reader = BufferedReader(InputStreamReader(stream, "UTF-8"))
            val text = reader.readText()
            reader.close()
            conn.disconnect()
            text
        } catch (e: Exception) {
            null
        }
    }

    /** 网页同款：直连上游 GET 检索，解析 merged_by_type；失败或无结果返回 null */
    private suspend fun searchUpstream(keyword: String, disk: String): SearchResult? = withContext(Dispatchers.IO) {
        try {
            val ct = DISK_TO_CHANNEL[disk]
            val url = StringBuilder(UPSTREAM_URL).append("?kw=").append(URLEncoder.encode(keyword, "UTF-8"))
            if (ct != null) url.append("&cloud_types=").append(ct)
            val conn = URL(url.toString()).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 20000
            conn.readTimeout = 20000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "JJSou-Android/1.0")
            val text = BufferedReader(InputStreamReader(conn.inputStream, "UTF-8")).readText()
            conn.disconnect()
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

    /** 搜索关键词：先直连上游（网页同款），失败再回退本站代理 */
    suspend fun search(keyword: String, disk: String = "全部", sort: String = "hot"): SearchResult = withContext(Dispatchers.IO) {
        searchUpstream(keyword, disk)?.let { return@withContext it }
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
            if (j.optBoolean("ok", false) && j.has("error")) {
                return@withContext SearchResult(error = j.optString("error", "搜索失败"))
            }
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
            val conn = URL("$API?action=app.config").openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", "JJSou-Android/1.0")
            val reader = BufferedReader(InputStreamReader(conn.inputStream, "UTF-8"))
            val text = reader.readText()
            reader.close()
            conn.disconnect()
            val j = JSONObject(text)
            val arr = j.optJSONArray("hotWords")
            val hot = mutableListOf<HotWord>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    hot.add(HotWord(o.optString("title", ""), o.optString("kw", "")))
                }
            }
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
                hotWords = hot,
                feedbackKey = j.optString("feedbackKey", ""),
                downloadUrl = j.optString("downloadUrl", ""),
                searchPlaceholder = j.optString("searchPlaceholder", "搜索网盘资源"),
                resultPlaceholder = j.optString("resultPlaceholder", "输入关键词搜索"),
                eatFoods = foods,
                platforms = platforms,
                defaultPlatform = j.optString("defaultPlatform", ""),
                versionCode = j.optInt("versionCode", 0),
                versionName = j.optString("versionName", ""),
                updateDesc = j.optString("updateDesc", ""),
                rewardUnitId = j.optString("rewardUnitId", ""),
                filmPages = filmPages
            )
        } catch (e: Exception) {
            AppConfig()
        }
    }

    /** APP 意见反馈：直连 Web3Forms，返回原始响应 */
    suspend fun feedback(accessKey: String, name: String, email: String, message: String): String? = withContext(Dispatchers.IO) {
        if (accessKey.isBlank()) return@withContext null
        try {
            val conn = URL("https://api.web3forms.com/submit").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "JJSou-Android/1.0")
            val body = JSONObject().apply {
                put("access_key", accessKey)
                put("subject", "APP意见反馈：$name")
                put("from_name", "勾勾盘搜APP")
                put("name", name)
                put("email", email)
                put("message", message)
            }
            val writer = OutputStreamWriter(conn.outputStream, "UTF-8")
            writer.write(body.toString())
            writer.flush()
            writer.close()
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val reader = BufferedReader(InputStreamReader(stream, "UTF-8"))
            val text = reader.readText()
            reader.close()
            conn.disconnect()
            text
        } catch (e: Exception) { null }
    }

    /** 查询哪些网盘已开启转存（公开只读） */
    suspend fun transferStatus(): List<String> = withContext(Dispatchers.IO) {
        try {
            val conn = URL("$API?action=transfer.status").openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            val reader = BufferedReader(InputStreamReader(conn.inputStream, "UTF-8"))
            val text = reader.readText()
            reader.close()
            conn.disconnect()
            val j = JSONObject(text)
            val arr = j.optJSONArray("enabled") ?: return@withContext emptyList()
            (0 until arr.length()).map { arr.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** 触发服务端转存队列清理（APP 专用 key，与后台 key 独立；只走队列模式） */
    suspend fun autoClean(): Boolean = withContext(Dispatchers.IO) {
        try {
            val conn = URL("$API?action=transfer.cron&key=jjsou_app_clean_2026&all=1&skip=10").openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent", "JJSou-Android/1.0")
            val reader = BufferedReader(InputStreamReader(conn.inputStream, "UTF-8"))
            val text = reader.readText()
            reader.close()
            conn.disconnect()
            JSONObject(text).optBoolean("ok", false)
        } catch (e: Exception) { false }
    }
}
