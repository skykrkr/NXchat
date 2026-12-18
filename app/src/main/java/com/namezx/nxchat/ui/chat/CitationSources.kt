package com.namezx.nxchat.ui.chat

import com.namezx.nxchat.data.archive.ToolRound
import com.namezx.nxchat.data.archive.ToolSummary

/**
 * 一条引用来源：正文下方的「引用 N」点开之后列的就是这一批东西。
 *
 * [index] 是**本条消息**里的序号（1 基），正文里的 `[citation:N]` 里的 N 直接对到它。
 * 这个号不是「第几次搜索」，而是「整条回答的第几条来源」——一条回答可以搜好几轮，
 * 来源表是**跨轮去重**的一张总表（口径见 [citationSourcesOf]）。
 *
 * [title] 已经在数据层兜过底（缺标题时是域名），所以列表里不会出现空标题行；
 * [snippet] 是服务端给的摘要原文，可能为空——空时列表项不画摘要那一行。
 *
 * 不加 `internal`：`ui/components/Markdown.kt` 的 `mdInline` / `mdLiveParagraph` 是公开函数
 * （行内渲染对其它渲染入口也开放），它们要收这张表。
 */
data class CitationSource(
    val index: Int,
    val title: String,
    val url: String,
    val siteName: String? = null,
    val snippet: String? = null,
)

/**
 * 这条回答的来源表；没有联网搜索、或历史消息里没有搜索结果时是空表。
 *
 * 传 null ＝ 这条消息根本没有工具记录（[ToolSummary] 为空），同样给空表而不是崩。
 */
internal fun citationSourcesOf(summary: ToolSummary?): List<CitationSource> =
    if (summary == null) emptyList() else citationSourcesOf(toolRounds(summary))

/**
 * 逐轮记录 → 来源表（序号 → 具体来源的**唯一**映射，界面与单测都只看这一处）。
 *
 * 规则三条，每一条都是为了「标记序号不许错位」：
 *  1. **只收搜索命中**（[ToolRound.allHits]），不收打开/阅读过的页面：正文里的 `[citation:N]`
 *     是服务端照着它自己那批搜索结果写的，浏览过的页面没有角标（官方那边是另一套 reference 标记）。
 *     把页面也算进来，序号立刻整体错位。
 *  2. **跨轮去重、按首次出现排序**：第 1 轮命中 a、b，第 2 轮又命中 b、c，来源表就是 a、b、c。
 *     服务端的序号是「整条消息」一套（跨工具轮统一编号），
 *     不去重会让同一个网页占两个号。
 *  3. **不截断**、也不重新排序：顺序严格等于「服务端给的结果顺序」，与搜索抽屉里的一致；
 *     序号就是这张表的下标 + 1。
 *
 * 空地址的命中跳过：点不开的来源不该占一个号，否则它下面每条来源的号都会跟着偏。
 */
internal fun citationSourcesOf(rounds: List<ToolRound>): List<CitationSource> {
    val out = ArrayList<CitationSource>(rounds.size * 4)
    val seen = HashSet<String>(rounds.size * 4)
    for (round in rounds) {
        for (hit in round.allHits) {
            if (hit.url.isBlank() || !seen.add(hit.url)) continue
            out += CitationSource(
                index = out.size + 1,
                title = hit.title,
                url = hit.url,
                siteName = hit.siteName,
                snippet = hit.snippet?.takeIf { it.isNotBlank() },
            )
        }
    }
    return out
}

/**
 * 按序号取来源；取不到返回 null（序号越界、或这条消息压根没有来源表）。
 *
 * 调用方（`ui/components/Markdown.kt`）拿到 null 就**整段不渲染**：
 * 宁可少一颗角标，也不画一个点开没有东西的数字。历史消息与导入的归档走的就是这条路。
 */
internal fun citationSourceAt(sources: List<CitationSource>, index: Int): CitationSource? {
    if (index <= 0) return null
    // 正常情况序号就是下标 + 1；仍然按 index 字段找一遍，表被外部构造错时也不会对错行
    return sources.getOrNull(index - 1)?.takeIf { it.index == index } ?: sources.firstOrNull { it.index == index }
}
