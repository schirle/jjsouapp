package com.jjsou.app

/** 搜索结果条目，字段对齐后端 wp_normalize 的输出 */
data class ResourceItem(
    val id: String = "",
    val title: String = "",
    val desc: String = "",
    val url: String = "",
    val disk: String = "",
    val code: String = "",
    val channel: String = "",
    val size: String = "",
    val date: String = "",
    val source: String = ""
)

/** 搜索响应 */
data class SearchResult(
    val results: List<ResourceItem> = emptyList(),
    val total: Int = 0,
    val source: String = "",
    val error: String? = null
)

/** 转存响应 */
data class TransferResult(
    val ok: Boolean = false,
    val url: String = "",
    val code: String = "",
    val disk: String = "",
    val note: String = "",
    val error: String = ""
)
