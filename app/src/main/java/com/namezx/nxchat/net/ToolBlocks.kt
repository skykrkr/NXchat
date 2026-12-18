package com.namezx.nxchat.net

/**
 * 服务端联网工具块的结构化结果。
 *
 * 为什么单独一个文件：三个工具块（调用 / 搜索结果 / 阅读结果）是「网络层解析 → 界面展示」之间唯一
 * 的数据契约；放在 Api.kt 里会让那个文件同时承担「请求体定义」和「响应块定义」两件事，
 * 解析层（MessageEvent.kt）与展示层（ui 包）都得跨过来改。
 *
 * 字段全部照上游开源实现：工具名与动作见 services/api/types.ts:37-55，搜索结果见 57-86，
 * 阅读结果见 88-114。
 */

/** 文字搜索与图搜的工具名（types.ts:50-51）。 */
const val TOOL_WEB_SEARCH = "deepseek_web_search"

/** 阅读链接的工具名（types.ts:50-51）；与搜索独立声明（types.ts:169-173）。 */
const val TOOL_READ_URL = "deepseek_read_url"

/**
 * 服务端工具块（types.ts:116-119 的 ServerToolBlock），按「调用」与「两种结果」拆开。
 *
 * 上游把结果块与调用块分开下发、用 tool_use_id 关联（types.ts:48 tool_use_id），
 * 所以这里也保留 id：累积层要靠它把「搜了什么词」和「搜到几条」拼成一条记录。
 */
sealed interface ToolBlock {
    /** server_tool_use：上游原子下发，content_block_start 就带完整 input（types.ts:45-55）。 */
    data class Call(
        val id: String,
        val name: String,
        val kind: String,
        /** input.action（types.ts:38-43）：search / open_page / find_in_page / read_link。 */
        val action: String,
        /** 仅 action = search 时非空（types.ts:39）。 */
        val queries: List<String> = emptyList(),
        /** open_page / find_in_page / read_link 的目标地址（types.ts:40-43）。 */
        val url: String? = null,
        /** find_in_page 的关键词（types.ts:42）。 */
        val pattern: String? = null,
    ) : ToolBlock

    /**
     * web_search_tool_result（types.ts:80-86）。
     * [error] 非空时语义是「失败」，[hits] 一般为空；成功且无可见结果时上游给空数组（types.ts:83）。
     */
    data class SearchOutcome(
        val toolUseId: String,
        val kind: String,
        val error: String? = null,
        val hits: List<SearchHit> = emptyList(),
    ) : ToolBlock

    /**
     * web_fetch_tool_result（types.ts:107-114）。
     * [signature] 仅 read_link 成功时由服务端返回，是加密后的页面（types.ts:112-113）。
     */
    data class ReadOutcome(
        val toolUseId: String,
        val kind: String,
        val url: String? = null,
        val title: String? = null,
        val publishedAt: String? = null,
        val signature: String? = null,
        val error: String? = null,
    ) : ToolBlock
}

/** 一条搜索结果（types.ts:57-73）。标题与地址必有；站点名、发布时间等按上游可缺省。 */
data class SearchHit(
    val title: String,
    val url: String,
    val snippet: String = "",
    val siteName: String? = null,
    val siteIcon: String? = null,
    val pageAge: String? = null,
)
