package com.jjsou.app

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * 网盘分享链接唤起工具。
 *
 * 背景：百度网盘 App 的 https App Link（pan.baidu.com）只会把 App 首页拉起来，
 * 偶尔还会在首页弹一个「识别到链接」的小窗，根本落不到分享/转存页；
 * 百度分享页官方用的是业务深链 bdnetdisk://n/action.SHARE_LINK，
 * 其中 surl 取 https://pan.baidu.com/s/1KEY 里「1」后面的 KEY（去掉首字符 1）。
 */
object NetdiskLinks {
    const val BAIDU_PKG = "com.baidu.netdisk"

    /** 由 https://pan.baidu.com/s/1KEY[?pwd=xxxx] 生成 bdnetdisk://n/action.SHARE_LINK?surl=KEY&pwd=xxxx；非标准链接返回 null */
    fun baiduShareDeepLink(raw: String): String? {
        var key: String? = null
        val m1 = Regex("""pan\.baidu\.com/s/1([A-Za-z0-9_\-]+)""", RegexOption.IGNORE_CASE).find(raw)
        if (m1 != null) key = m1.groupValues.getOrNull(1)
        if (key.isNullOrEmpty()) {
            val m2 = Regex("""[?&]surl=1?([A-Za-z0-9_\-]+)""", RegexOption.IGNORE_CASE).find(raw)
            key = m2?.groupValues?.getOrNull(1)
        }
        if (key.isNullOrEmpty()) return null
        val pwd = Regex("""[?&]pwd=([A-Za-z0-9]{1,12})""", RegexOption.IGNORE_CASE).find(raw)
            ?.groupValues?.getOrNull(1) ?: ""
        val sb = StringBuilder("bdnetdisk://n/action.SHARE_LINK?m_n_v=8.3.0&surl=").append(key)
        if (pwd.isNotEmpty()) sb.append("&pwd=").append(pwd)
        return sb.toString()
    }

    /**
     * 打开网盘分享链接：百度走官方深链直达分享/转存页，其他网盘交给系统默认处理（App Link）。
     * 百度 App 未安装时深链会失败，自动回退普通 https 链接。返回 true 表示已交给系统。
     */
    fun openShare(context: Context, url: String): Boolean {
        val u = url.trim()
        if (u.isEmpty()) return false
        val deep = baiduShareDeepLink(u)
        if (deep != null) {
            try {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(deep))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                        .setPackage(BAIDU_PKG)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return true
            } catch (_: Exception) {
                // 百度网盘没装 / 该版本不认这个 scheme → 回退普通链接
            }
        }
        return try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) { false }
    }
}
