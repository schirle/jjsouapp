package com.jjsou.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.microsoft.clarity.Clarity
import com.microsoft.clarity.ClarityConfig
import com.microsoft.clarity.models.LogLevel

/**
 * Microsoft Clarity 埋点封装（APP 端：会话录制 / 热图 / 交互洞察 / 漏斗）。
 *
 * 三条硬规则（都是踩过坑才定下来的，改动前先读完）：
 *
 *  1.【必须具名参数】ClarityConfig 除了主构造外，还有只收一个 String 的构造。
 *     虽然字节码确认它内部也是走 projectId，但写 ClarityConfig(id) 依赖「重载恰好选对」，
 *     换 SDK 版本就可能落到别的参数位上。
 *     所以只能用 ClarityConfig(projectId = id) 让编译器锁定主构造的第一个参数。
 *
 *  2.【必须主线程】SDK 的 setCurrentScreenName / sendCustomEvent / setCustomUserId
 *     都要求在主线程调用。而 JS Bridge 的方法（@JavascriptInterface）跑在后台线程，
 *     所以所有调用统一走 onMain() 切回主线程，绝不在调用方直接调 SDK。
 *
 *  3.【返回值可空】SDK 的 initialize() 返回的是装箱 Boolean（Kotlin 侧是 Boolean?，
 *     可能为 null），不能直接赋给 Boolean 字段，要用 == true 判定。
 *
 * 另外两点：
 *  - Clarity Android SDK 只有在 Android 10（API 29）及以上才真正上传数据，
 *    低版本设备能正常安装运行，只是没有会话数据。
 *  - 日志级别由 gradle.properties 的 clarityLogLevel 控制（默认 None 不输出），
 *    调试期改成 Verbose 后重新出包即可在 Logcat 看 SDK 日志。
 */
object ClarityTracker {

    private const val PREFS = "jjsou_clarity"
    private const val KEY_PID = "project_id"
    private const val KEY_LEVEL = "log_level"

    /** APP 内置兜底值（gradle.properties 的 clarityProjectId / clarityLogLevel） */
    private val builtinProjectId: String get() = BuildConfig.CLARITY_PROJECT_ID.trim()
    private val builtinLogLevel: String get() = BuildConfig.CLARITY_LOG_LEVEL.trim()

    /** 后台「APP 设置」下发的配置（app.config），空表示未配置 */
    @Volatile
    private var remoteProjectId: String = ""

    @Volatile
    private var remoteLogLevel: String = ""

    @Volatile
    private var prefs: android.content.SharedPreferences? = null

    /** initialize() 是否成功（SDK 装了但可能没初始化成功） */
    @Volatile
    private var initialized = false

    /** initialize() 是否已被调用（会话回调可能早于 initialize 返回，故单独标记） */
    @Volatile
    private var sdkStarted = false

    /** 已上报过的会话地址，用于去重（每个会话只上报一次） */
    @Volatile
    private var lastSessionUrl = ""

    private val main = Handler(Looper.getMainLooper())

    /** 切到主线程执行（JS Bridge / 后台线程 / SDK 回调线程调用时必须经过这里） */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    /**
     * 生效的项目 ID：后台配置 > 本地缓存（上次拿到的） > APP 内置默认值。
     *
     * 为什么要有本地缓存：Clarity 必须在 Application.onCreate 里初始化，
     * 那时还没法发网络请求去拿后台配置。用上次缓存的值兜底，
     * 既不拖慢启动，也不会因为后台临时改配置导致 SDK 初始化失败。
     */
    private fun effectiveProjectId(): String {
        val remote = remoteProjectId.trim()
        if (remote.isNotEmpty()) return remote
        val cached = try { prefs?.getString(KEY_PID, "") ?: "" } catch (_: Throwable) { "" }
        if (cached.isNotEmpty()) return cached
        return builtinProjectId
    }

    private fun effectiveLogLevel(): String {
        val remote = remoteLogLevel.trim()
        if (remote.isNotEmpty()) return remote
        val cached = try { prefs?.getString(KEY_LEVEL, "") ?: "" } catch (_: Throwable) { "" }
        if (cached.isNotEmpty()) return cached
        return builtinLogLevel
    }

    private fun toLogLevel(name: String): LogLevel = when (name.trim()) {
        "Verbose" -> LogLevel.Verbose
        "Debug" -> LogLevel.Debug
        "Info" -> LogLevel.Info
        "Warning" -> LogLevel.Warning
        "Error" -> LogLevel.Error
        else -> LogLevel.None
    }

    /**
     * 初始化（Application.onCreate 里调用一次即可；SDK 要求主线程）。
     *
     * 官方推荐写法：先注册 setOnSessionStartedCallback，再 initialize。
     * initialize() 是异步的，回调触发时 SDK 才真正就绪，这时取会话地址才准。
     */
    fun init(app: Context, did: String) {
        if (initialized || sdkStarted) return
        try {
            prefs = try {
                app.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            } catch (_: Throwable) { null }
            val id = effectiveProjectId()
            if (id.isEmpty()) {
                android.util.Log.w("JJSouClarity", "未配置 Clarity 项目 ID，跳过初始化")
                return
            }
            // 先标记已启动：会话回调可能在 initialize() 返回前就触发
            sdkStarted = true
            Clarity.setOnSessionStartedCallback { _ ->
                // 新会话开始：重新绑定用户标识（保证关联到本会话），并上报会话回放地址
                setUser(did)
                reportSessionUrl()
            }
            // 具名参数：确保传的是 projectId，而不是已废弃的 userId
            val ok = Clarity.initialize(
                app.applicationContext,
                ClarityConfig(projectId = id, logLevel = toLogLevel(effectiveLogLevel()))
            )
            // initialize() 返回 Boolean?（装箱，可能为 null），用 == true 判定
            initialized = (ok == true)
            android.util.Log.i("JJSouClarity", "Clarity 初始化结果=$ok projectId=$id")
            if (initialized) setUser(did)
        } catch (e: Throwable) {
            sdkStarted = false
            android.util.Log.w("JJSouClarity", "Clarity 初始化失败：${e.message}")
        }
    }

    /**
     * 接收后台「APP 设置」下发的 Clarity 配置（项目 ID / 日志级别）。
     *
     * 注意：Clarity 已经在 Application.onCreate 里 initialize 过了，
     * 换项目 ID 需要重新初始化整个 SDK，官方不保证运行时切换安全，
     * 所以这里只把新值存进本地缓存，**下次启动生效**（不丢数据、不崩）。
     */
    fun applyRemoteConfig(projectId: String, logLevel: String) {
        val pid = projectId.trim()
        val lvl = logLevel.trim()
        remoteProjectId = pid
        remoteLogLevel = lvl
        try {
            val sp = prefs ?: return
            val ed = sp.edit()
            if (pid.isNotEmpty()) ed.putString(KEY_PID, pid) else ed.remove(KEY_PID)
            if (lvl.isNotEmpty()) ed.putString(KEY_LEVEL, lvl) else ed.remove(KEY_LEVEL)
            ed.apply()
        } catch (e: Throwable) {
            android.util.Log.w("JJSouClarity", "保存 Clarity 配置失败：${e.message}")
        }
        android.util.Log.i("JJSouClarity", "收到后台 Clarity 配置 projectId=$pid logLevel=$lvl（下次启动生效）")
    }

    /** 绑定匿名用户标识（用本站随机 DID，不含任何个人信息） */
    fun setUser(did: String) {
        if (!sdkStarted || did.isBlank()) return
        onMain {
            try {
                Clarity.setCustomUserId(did)
            } catch (e: Throwable) {
                android.util.Log.w("JJSouClarity", "setCustomUserId 失败：${e.message}")
            }
        }
    }

    /** 设置当前屏幕名（原生 Activity 切换时调用） */
    fun screen(name: String?) {
        if (!sdkStarted) return
        val n = name?.trim().orEmpty()
        if (n.isEmpty()) return
        onMain {
            try {
                Clarity.setCurrentScreenName(n)
            } catch (e: Throwable) {
                android.util.Log.w("JJSouClarity", "setCurrentScreenName 失败：${e.message}")
            }
        }
    }

    /** 自定义事件（搜索 / 转存 / 页面访问等），用于看板的 Smart Events 与漏斗 */
    fun event(name: String) {
        if (!sdkStarted) return
        val n = name.trim()
        if (n.isEmpty()) return
        onMain {
            try {
                Clarity.sendCustomEvent(n)
            } catch (e: Throwable) {
                android.util.Log.w("JJSouClarity", "sendCustomEvent 失败：${e.message}")
            }
        }
    }

    /** 当前会话在 Clarity 后台的回放地址（没有会话时返回空串） */
    fun sessionUrl(): String {
        if (!sdkStarted) return ""
        return try {
            Clarity.getCurrentSessionUrl() ?: ""
        } catch (e: Throwable) {
            android.util.Log.w("JJSouClarity", "getCurrentSessionUrl 失败：${e.message}")
            ""
        }
    }

    /**
     * 会话地址变化时上报到本站后台，这样在「后台 → APP 统计 → 实时事件」里
     * 能直接点开看真实用户的会话回放，不用等 Clarity 后台最长 2 小时的入库延迟。
     *
     * 地址为空时做有限次延迟重试：会话刚建立的那一瞬间可能还取不到地址。
     */
    fun reportSessionUrl() {
        reportSessionUrl(0L)
    }

    private fun reportSessionUrl(delayMs: Long) {
        onMain {
            val url = sessionUrl()
            if (url.isEmpty()) {
                // 会话还没建立：延迟重试（0s → 5s → 15s），最多 3 次
                val next = when (delayMs) { 0L -> 5000L; else -> 15000L }
                if (delayMs < 15000L) {
                    main.postDelayed({ reportSessionUrl(next) }, next)
                }
                return@onMain
            }
            if (url == lastSessionUrl) return@onMain
            if (url.length > 300) return@onMain // app_events.extra 字段长度上限
            lastSessionUrl = url
            try {
                Stats.add("clarity", extra = url)
                Stats.flush()
            } catch (e: Throwable) {
                android.util.Log.w("JJSouClarity", "上报会话地址失败：${e.message}")
            }
        }
    }
}
