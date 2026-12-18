package com.namezx.nxchat.data.archive

import com.namezx.nxchat.net.SearchHit
import com.namezx.nxchat.net.ToolBlock
import java.net.URI

/**
 * 服务端工具块的累积器：把按顺序到达的「调用 → 结果」折成本机已有的归档片段
 * （TOOL_SEARCH / TOOL_OPEN / TOOL_FIND / READ_LINK），并把结果落成 [ToolSummary] 给界面用。
 *
 * 为什么折成归档片段而不是另造一套模型：导出要能还原成同格式归档（见 FragmentMapper 的说明），
 * 导入的归档也已经是这套片段；两套模型并存会在「导出一次再导入」时丢内容。
 *
 * 映射规则照上游 toArchive.ts:47-117：
 *  - action=search → TOOL_SEARCH（queries 取 input.queries，results 取结果块里的有效条目，
 *    状态：结果块没来 → WIP，来且带错误项 → FAILED，否则 FINISHED，见 toArchive.ts:55-60）；
 *  - action=open_page → TOOL_OPEN（url 先用调用里的，结果块的 url/标题到了再覆盖，toArchive.ts:106-116）；
 *  - action=find_in_page → TOOL_FIND（pattern + 状态，toArchive.ts:103-105）；
 *  - action=read_link → READ_LINK（存成功结果与加密页签名，toArchive.ts:79-99）。
 *    上游 `toArchive.ts` 只在成功时产生这个片段，失败与进行中都整条丢掉，所以界面看不到这两种状态；
 *    本端给 READ_LINK 补了 status（见 ArchiveFormat.ReadLinkFragment），失败与「正在读」都记下来。
 *
 * 与上游 `toArchive.ts` 的差别：上游按「调用块」遍历、丢掉孤立的工具块（toArchive.ts:135-162）；
 * 本应用要求界面上不许「点了没反应」，所以孤立的结果块也追加一条片段（queries 为空），
 * 宁可少一个关键词，也不能让一次真实发生的搜索在界面上消失。
 */
internal class ToolTrace {
    private val items = ArrayList<ArchiveFragment>()

    /**
     * 与 [items] 一一对应的 content_block 序号：用作界面把工具行插到对应思考段之间的依据。
     * 本机落库时与片段一起写进 searchJson 的包装对象（见 [encodeStoredTools]），
     * 归档格式里没有这个字段，导出只取片段本身。
     */
    private val blockIndexes = ArrayList<Int>()
    private val byToolId = HashMap<String, Int>()

    /**
     * @param index 这一块的 content_block 序号（`StreamEvent.Tool.index`）；
     *   没有块号的来源（模拟流）传 -1，界面按出现顺序降级排列。
     */
    fun accept(block: ToolBlock, index: Int = -1) {
        when (block) {
            is ToolBlock.Call -> acceptCall(block, index)
            is ToolBlock.SearchOutcome -> acceptSearch(block, index)
            is ToolBlock.ReadOutcome -> acceptRead(block, index)
        }
    }

    fun fragments(): List<ArchiveFragment> = items.toList()

    /** 落库用的 JSON（片段 + 一一对应的内容块序号）；没有任何工具块时返回 null（而不是空数组字符串）。 */
    fun searchJson(): String? = encodeStoredTools(items, blockIndexes)

    /**
     * 收尾定稿并返回要落库的 JSON：任何一条回复结束前都该走这里，而不是直接调 [searchJson]。
     *
     * 为什么必须有这一步：WIP 是「调用已到、结果还没来」的中间态，界面上显示成「搜索 xx」/「正在浏览网页」。
     * 流被中断（用户点停止、切会话、服务端报错）时结果块永远不会到，WIP 若原样写进库，
     * 重开会话那一行就**永远**停在「正在…」——那一轮之后没有任何人会再回来改它。
     * 定稿把每个残留片段一次性落成终态（[finalizePending]），所以落库数据里不再有 WIP。
     */
    fun finalizeForStore(): String? {
        finalizePending()
        return searchJson()
    }

    /**
     * 把仍在 WIP 的片段定稿成终态，返回改了几条（0 = 本来就没有残留）。
     *
     * 定稿口径（能拿到的信息一条都不丢，拿不到的就明确标失败，不留中间态）：
     *  - 搜索：已经收到结果 → FINISHED（界面「找到 N 个网页」）；
     *    结果没来 → FAILED（界面「联网搜索暂不可用」）。不能落成「没搜到」：那是「服务端搜过了但没有合适内容」，
     *    与「还没等到结果就被打断」是两件事，用户该做的事也不同（重试 vs 换问法）。
     *  - 打开页面：调用里带了地址 → FINISHED，按这 1 个页面计（界面「浏览了 1 个页面」）；
     *    连地址都没有 → FAILED（界面「浏览页面失败」）。
     *  - 读链接：已经有页面结果 → FINISHED；没有 → FAILED（读链接的结果是一个整块，没等到就是没读到）。
     *  - 页内查找：结果块没来 → FAILED。
     */
    fun finalizePending(): Int {
        var changed = 0
        for (at in items.indices) {
            val settled: ArchiveFragment? = when (val fragment = items[at]) {
                is ToolSearchFragment -> if (fragment.status == STATUS_WIP) {
                    fragment.copy(
                        status = if (fragment.results.isEmpty()) STATUS_FAILED else STATUS_FINISHED,
                    )
                } else {
                    null
                }
                is ToolOpenFragment -> if (fragment.status == STATUS_WIP) {
                    fragment.copy(
                        status = if (fragment.url.isNullOrBlank()) STATUS_FAILED else STATUS_FINISHED,
                    )
                } else {
                    null
                }
                is ReadLinkFragment -> if (fragment.status == STATUS_WIP) {
                    fragment.copy(
                        status = if (fragment.results.isEmpty()) STATUS_FAILED else STATUS_FINISHED,
                    )
                } else {
                    null
                }
                is ToolFindFragment -> if (fragment.status == STATUS_WIP) {
                    fragment.copy(status = STATUS_FAILED)
                } else {
                    null
                }
                else -> null
            }
            if (settled != null) {
                items[at] = settled
                changed++
            }
        }
        return changed
    }

    fun summary(): ToolSummary? = summarizeTools(items, blockIndexes)

    private fun append(fragment: ArchiveFragment, index: Int) {
        items += fragment
        blockIndexes += index
    }

    private fun acceptCall(call: ToolBlock.Call, index: Int) {
        val fragment: ArchiveFragment = when (call.action) {
            "search" -> ToolSearchFragment(queries = call.queries, status = STATUS_WIP)
            "open_page" -> ToolOpenFragment(status = STATUS_WIP, url = call.url)
            "find_in_page" -> ToolFindFragment(status = STATUS_WIP, pattern = call.pattern.orEmpty())
            // 读链接也要先落一条 WIP：否则「正在浏览网页」这一行没有素材，用户点了芯片到结果之间是空档
            "read_link" -> ReadLinkFragment(results = emptyList(), status = STATUS_WIP)
            else -> return
        }
        byToolId[call.id] = items.size
        append(fragment, index)
    }

    private fun acceptSearch(outcome: ToolBlock.SearchOutcome, index: Int) {
        val status = when {
            outcome.error != null -> STATUS_FAILED
            else -> STATUS_FINISHED
        }
        val results = outcome.hits.map { it.toDto() }
        val at = byToolId[outcome.toolUseId]
        val current = at?.let { items.getOrNull(it) }
        if (current is ToolSearchFragment) {
            // 结果块回来时只是补全同一个片段，块号沿用调用那一条（它才是这一轮在消息里的位置）
            items[at] = current.copy(results = results, status = status)
        } else {
            // 孤立结果块：没有对应的调用，关键词留空，但结果照存、照显示
            append(ToolSearchFragment(queries = emptyList(), results = results, status = status), index)
        }
    }

    private fun acceptRead(outcome: ToolBlock.ReadOutcome, index: Int) {
        val failed = outcome.error != null
        val status = if (failed) STATUS_FAILED else STATUS_FINISHED
        val at = byToolId[outcome.toolUseId]
        when (val current = at?.let { items.getOrNull(it) }) {
            is ReadLinkFragment -> {
                // 失败时没有可展示的页面信息，保持空结果；但**状态要写进去**——片段是唯一落库的载体，
                // 不写状态界面上这一轮就无声（上游正是在这里整条丢掉，所以界面看不到失败）。
                items[at] = current.copy(
                    status = status,
                    results = if (failed) current.results else listOf(
                        ReadLinkResultDto(
                            signature = outcome.signature.orEmpty(),
                            url = outcome.url.orEmpty(),
                            title = outcome.title,
                        ),
                    ),
                )
            }
            is ToolOpenFragment -> items[at] = current.copy(
                status = status,
                url = outcome.url ?: current.url,
                title = outcome.title ?: current.title,
                publishedAt = outcome.publishedAt ?: current.publishedAt,
            )
            is ToolFindFragment -> items[at] = current.copy(status = status)
            else -> {
                // 孤立结果块也留一条，界面才知道这轮真的读过链接（失败同样要留：不许「点了没反应」）
                val results = if (failed) emptyList() else listOf(
                    ReadLinkResultDto(
                        signature = outcome.signature.orEmpty(),
                        url = outcome.url.orEmpty(),
                        title = outcome.title,
                    ),
                )
                append(ReadLinkFragment(results = results, status = status), index)
            }
        }
    }

    private fun SearchHit.toDto(): SearchResultDto = SearchResultDto(
        url = url,
        title = title,
        snippet = snippet,
        publishedAt = pageAge,
        siteName = siteName,
        siteIcon = siteIcon,
    )
}

/** 片段状态：与上游同名（toArchive.ts:55-60；schema.ts:69 只认这三个值）。 */
private const val STATUS_WIP = "WIP"
private const val STATUS_FINISHED = "FINISHED"
private const val STATUS_FAILED = "FAILED"

/**
 * 一条可直接展示的命中来源。
 *
 * [snippet] 是服务端给的摘要原文（可能为空，空就不留）：只有搜索结果抽屉要显示它，
 * 站点图标条与行文案都不用，所以给默认值，既有调用点不受影响。
 */
data class ToolHit(
    val title: String,
    val url: String,
    val siteName: String?,
    val snippet: String? = null,
)

/** 一条读过的网页。 */
data class ToolRead(val url: String, val title: String?)

/**
 * 界面上那一块「搜索」需要的最小信息量。
 *
 * 为什么不用原始片段：界面只关心「搜了什么词 / 命中几条 / 哪几条 / 成没成 / 读了几页」，
 * 把 WIP、去重、取前几条这些判断放在数据层，界面就不会各处各算一遍、算出不同结果。
 *
 * [hitCount] / [queries] / [hits] 是**整条消息**的汇总（其它地方还在用）；逐轮的分行数据在 [rounds]。
 */
data class ToolSummary(
    val queries: List<String>,
    val hitCount: Int,
    /** 前几条命中（标题 + 地址 + 站点名），按服务端给的结果顺序去重后取前 [HIT_PREVIEW] 条。 */
    val hits: List<ToolHit>,
    /** 有搜索还没等到结果：界面显示「正在搜索」。 */
    val searching: Boolean,
    /** 至少一次搜索失败：界面显示「联网搜索暂不可用」。 */
    val failed: Boolean,
    /** 读过的网页条数（READ_LINK / TOOL_OPEN 成功）。 */
    val readCount: Int,
    val reads: List<ToolRead>,
    /**
     * 逐轮的联网活动（一轮 = 一次搜索 + 它之后读过的页面），按到达顺序。
     * 界面靠它「每轮一行」；每轮的搜索/浏览块号从本机 searchJson 读回，没有块号的来源为 -1。
     */
    val rounds: List<ToolRound> = emptyList(),
    /**
     * 有没有「正在浏览、还没有页面落地」的轮次。
     * 只在 [rounds] 缺失的降级路径（[com.namezx.nxchat.ui.chat.toolRounds]）上用；
     * 正常情况界面读 [rounds] 里每一轮自己的 [ToolRound.browsing]。
     */
    val browsing: Boolean = false,
) {
    /** 一次搜索都没成功、也没有在搜：显示「没有找到合适的内容」。 */
    val empty: Boolean get() = !searching && !failed && hitCount == 0
}

/**
 * 一轮联网活动：一次搜索（可缺）＋它之后读过的页面。
 *
 * 为什么按轮拆而不是只给一个总数：一次回答里多轮搜索是「每轮一行」，不合并成一个总数
 * （对照：搜索到 36 个网页 → 思考 → 浏览 8 个页面 → 搜索到 36 个网页 → 下一个思考段落）。
 * 界面会把同类型的工具片段合并成一个 merged 片段、只画一行「浏览了 N 个页面」；
 * 这一处按网页端做（设计约定），单轮时两者输出一致（都是一行），多轮时才有差别。
 *
 * [searchBlock] / [browseBlock] 是这两行各自的 content_block 序号，界面按它把行插到思考段落之间。
 */
data class ToolRound(
    /** 本轮搜了什么词（直接读链接的轮为空）。 */
    val queries: List<String> = emptyList(),
    /** 本轮有没有搜索（没有 = 只读了页面）。 */
    val hasSearch: Boolean = false,
    /** 本轮去重后的命中条数。 */
    val hitCount: Int = 0,
    /** 本轮用于站点图标的前几条命中（最多 [SITE_ICON_COUNT] 条）。 */
    val hits: List<ToolHit> = emptyList(),
    /**
     * 本轮的**完整**命中列表：去重后、按服务端给的顺序，带摘要，**不截断**。
     *
     * 搜索结果抽屉要列全，所以另存一份；[hits] 的截断语义（站点图标最多 4 个）保持不变，
     * 行文案与图标条照旧读它。条数与 [hitCount] 一致。
     */
    val allHits: List<ToolHit> = emptyList(),
    val searching: Boolean = false,
    val failed: Boolean = false,
    /** 本轮打开/读过、拿得到地址的页面（按到达顺序，最多 [PAGE_ROWS] 条，总数看 [pageCount]）。 */
    val pages: List<ToolRead> = emptyList(),
    val pageCount: Int = 0,
    /**
     * 本轮的**完整**页面列表：按到达顺序，带标题（缺标题时数据层已兜成域名），**不截断**。
     * 抽屉要列全，所以另存一份；[pages] 仍是给行内预览的截断版，语义不变。
     */
    val allPages: List<ToolRead> = emptyList(),
    /** 本轮有页面没打开（浏览失败）。 */
    val browseFailed: Boolean = false,
    /**
     * 本轮正在浏览、还没有任何页面落地（WIP）。
     * 为真时界面要**先画一行「正在浏览网页」**，等页面到了再无缝换成「浏览了 N 个页面」。
     * 只在「这一轮没有任何页面也没失败」时成立——已经有页面或已经失败，就按既有两种文案画。
     */
    val browsing: Boolean = false,
    /** 搜索那一块的 content_block 序号；-1 = 不知道（模拟流、导入的归档，或没有块号的旧数据）。 */
    val searchBlock: Int = -1,
    /** 浏览那一块（本轮第一个打开/阅读块）的 content_block 序号；-1 同上。 */
    val browseBlock: Int = -1,
) {
    /** 这一轮要不要画「找到 N 个网页」那一行。 */
    val showSearchRow: Boolean get() = hasSearch

    /**
     * 这一轮要不要画「浏览了 N 个页面」那一行。
     * WIP 也算：页面数为 0 时同样要出一行「正在浏览网页」，否则调用与结果之间是一段没有任何反馈的空档。
     */
    val showBrowseRow: Boolean get() = pageCount > 0 || browseFailed || browsing
}

/** 搜索行里最多列 3 条文字命中（站点图标另算，见 [SITE_ICON_COUNT]，设计约定）。 */
private const val HIT_PREVIEW = 3

/** 一行站点图标最多 4 个（设计约定）。 */
private const val SITE_ICON_COUNT = 4

/** 一轮里最多保留多少个页面给行内预览（抽屉用 [ToolRound.allPages]，不截断；计数另算，不因此少报）。 */
private const val PAGE_ROWS = 30

/** 从已落库的片段算摘要；没有任何搜索/阅读片段时返回 null（界面就不出现这一块）。 */
internal fun summarizeTools(
    fragments: List<ArchiveFragment>,
    /** 与 [fragments] 一一对应的 content_block 序号；没有可信块号时传 null（各项按 -1 处理）。 */
    blockIndexes: List<Int>? = null,
): ToolSummary? {
    val searches = fragments.filterIsInstance<ToolSearchFragment>()
    val opens = fragments.filterIsInstance<ToolOpenFragment>()
    val readLinks = fragments.filterIsInstance<ReadLinkFragment>()
    val reads = readLinks.flatMap { it.results }
    // 读链接片段本身也算「有联网活动」：正在读（WIP）或读失败时它一条结果都没有，
    // 只按 results 判空会让这两种状态整块消失，界面上就回到「点了没反应」。
    if (searches.isEmpty() && readLinks.isEmpty() && opens.isEmpty()) return null

    val queries = searches.flatMap { it.queries }.distinct()
    // 同一个 URL 只算一条：一次提问常常搜多个词，重复命中的是同一批网页
    val hitsByUrl = LinkedHashMap<String, ToolHit>()
    for (result in searches.flatMap { it.results }) {
        if (result.url.isBlank() || hitsByUrl.containsKey(result.url)) continue
        hitsByUrl[result.url] = ToolHit(
            title = result.title.ifBlank { domainOf(result.url) },
            url = result.url,
            siteName = result.siteName,
            snippet = result.snippet.takeIf { it.isNotBlank() },
        )
    }
    val hitList = hitsByUrl.values.toList()
    val rounds = roundsOf(fragments, blockIndexes)
    return ToolSummary(
        queries = queries,
        hitCount = hitList.size,
        hits = hitList.take(HIT_PREVIEW),
        searching = searches.any { it.status == STATUS_WIP },
        failed = searches.any { it.status == STATUS_FAILED },
        readCount = reads.size + opens.count { it.status != STATUS_WIP },
        reads = reads.take(HIT_PREVIEW).map { ToolRead(it.url, it.title) },
        rounds = rounds,
        browsing = rounds.any { it.browsing },
    )
}

/**
 * 本机库里的 searchJson 列 → 摘要。
 * 包装对象里的块号一起读回，重开/成品后的 searchBlock/browseBlock 与流式期一致；
 * 旧裸数组没有块号（按 -1），坏 JSON 当作没有。
 */
internal fun searchSummaryOf(searchJson: String?): ToolSummary? {
    val stored = decodeStoredTools(searchJson)
    return summarizeTools(stored.fragments, stored.blocks)
}

/**
 * 把片段切成「一轮一行」。
 *
 * 切法：**每遇到一个搜索片段就开新的一轮**；打开页面 / 阅读链接的片段挂在当前这一轮上
 * （还没有任何搜索时——比如用户链接被直接阅读——就自己开一轮）。
 * 这样「搜一次 → 读几页 → 再搜一次」正好是两轮，与网页端的 step 一致。
 */
internal fun roundsOf(fragments: List<ArchiveFragment>, blockIndexes: List<Int>? = null): List<ToolRound> {
    val accs = ArrayList<RoundAcc>()
    fragments.forEachIndexed { at, fragment ->
        val block = blockIndexes?.getOrNull(at) ?: -1
        when (fragment) {
            is ToolSearchFragment -> accs += RoundAcc(block).apply {
                hasSearch = true
                queries = fragment.queries
                status = fragment.status
                fragment.results.forEach { addHit(it) }
            }
            is ToolOpenFragment -> accForBrowse(accs, block).apply {
                when (fragment.status) {
                    STATUS_FAILED -> browseFailed = true
                    // 还没有结果块：这一轮正在浏览（页面地址先不上行，页面还没打开）
                    STATUS_WIP -> browsing = true
                    else -> fragment.url?.let { addPage(it, fragment.title) }
                }
            }
            is ReadLinkFragment -> accForBrowse(accs, block).apply {
                when (fragment.status) {
                    STATUS_FAILED -> browseFailed = true
                    STATUS_WIP -> if (fragment.results.isEmpty()) browsing = true
                    else -> Unit
                }
                fragment.results.forEach { result -> if (result.url.isNotBlank()) addPage(result.url, result.title) }
            }
            else -> Unit
        }
    }
    return accs.mapNotNull { it.toRound() }
}

/** 浏览片段落进「当前这一轮」；没有当前轮（先读后搜）就自己开一轮。 */
private fun accForBrowse(accs: MutableList<RoundAcc>, block: Int): RoundAcc {
    val last = accs.lastOrNull()
    if (last != null) {
        if (last.browseBlock < 0) last.browseBlock = block
        return last
    }
    return RoundAcc(-1).apply { browseBlock = block }.also { accs += it }
}

/** 一轮的累加器（片段是流式替换的，先收集再定格成 [ToolRound]）。 */
private class RoundAcc(val searchBlock: Int) {
    var queries: List<String> = emptyList()
    var hasSearch = false
    var status = STATUS_FINISHED
    var browseFailed = false
    var browsing = false
    var browseBlock = -1

    private val hits = LinkedHashMap<String, ToolHit>()
    /**
     * 页面全量（不截断）：抽屉要列全部。
     * [pages] 只留前 [PAGE_ROWS] 条给行内预览，两者的去重都按这里算，页数才不会因为截断多算。
     */
    private val allPages = ArrayList<ToolRead>()
    private val pages = ArrayList<ToolRead>()
    private var pageCount = 0

    fun addHit(result: SearchResultDto) {
        if (result.url.isBlank() || hits.containsKey(result.url)) return
        hits[result.url] = ToolHit(
            title = result.title.ifBlank { domainOf(result.url) },
            url = result.url,
            siteName = result.siteName,
            snippet = result.snippet.takeIf { it.isNotBlank() },
        )
    }

    fun addPage(url: String, title: String?) {
        if (allPages.any { it.url == url }) return
        pageCount++
        val page = ToolRead(url, title?.takeIf { it.isNotBlank() } ?: domainOf(url))
        allPages += page
        if (pages.size < PAGE_ROWS) pages += page
    }

    fun toRound(): ToolRound? {
        if (!hasSearch && pageCount == 0 && !browseFailed && !browsing) return null
        return ToolRound(
            queries = queries,
            hasSearch = hasSearch,
            hitCount = hits.size,
            hits = hits.values.take(SITE_ICON_COUNT),
            allHits = hits.values.toList(),
            searching = hasSearch && status == STATUS_WIP,
            failed = hasSearch && status == STATUS_FAILED,
            pages = pages.toList(),
            pageCount = pageCount,
            allPages = allPages.toList(),
            browseFailed = browseFailed,
            // 「正在浏览」只在还没有任何页面、也没失败时成立：一旦有页面或已失败，
            // 文案该换成「浏览了 N 个页面」/「浏览页面失败」，这就是「完成后无缝切换」的那一步。
            browsing = browsing && pageCount == 0 && !browseFailed,
            searchBlock = searchBlock,
            browseBlock = browseBlock,
        )
    }
}

/**
 * 域名兜底：站点名缺失时用它代替标题。
 * 解析失败就原样截断，宁可显示怪地址，也不要空字符串让这一行看起来「没结果」。
 */
internal fun domainOf(url: String): String {
    val host = runCatching { URI(url).host }.getOrNull()
    if (!host.isNullOrBlank()) return host.removePrefix("www.")
    return url.removePrefix("https://").removePrefix("http://").substringBefore('/')
}
