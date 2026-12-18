package com.namezx.nxchat.ui.chat

import com.namezx.nxchat.data.BranchRollback
import com.namezx.nxchat.data.MessageTree
import com.namezx.nxchat.data.archive.searchSummaryOf
import com.namezx.nxchat.data.archive.ToolRound
import com.namezx.nxchat.data.archive.ToolSummary
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.data.db.decodeThinkingParts
import com.namezx.nxchat.markdown.MarkdownParser
import com.namezx.nxchat.markdown.MdBlock
import com.namezx.nxchat.ui.chat.selection.InPlaceTarget

/**
 * 思考正文的一段（＝官方一个思考片段）。
 *
 * [start] 是这一段第一个字在整串思考里的下标：界面不用它（每段各画各的），
 * 留它是为了让「段首位置对不对」能被单测直接判，而不是只能靠肉眼看点。
 *
 * [block] 是这一段对应的 SSE 内容块序号：搜索行 / 浏览行按块号插进段落之间时要用它
 * （没有块号的来源——模拟流、导入的归档、没有块号的旧数据——是 -1，此时按出现顺序降级排列）。
 */
internal data class ThinkSegment(
    val start: Int,
    val text: String,
    val block: Int = -1,
)

/**
 * 整串思考 → 渲染用的分段。
 *
 * [parts] 为 null / 空表示**这一段拿不到分段**，此时降级成「整串一段」（界面画一个点）。
 * 谁会走到这条兜底：只有一段思考的回答、升级前写下的老消息（`thinkingParts` 是 null）、
 * 以及边界解析不可信的脏数据（见 `decodeThinkingParts`）。硬按空行或句号切是猜，
 * 会画出官方没有的点，所以宁可少画。
 *
 * 另一条兜底：分段拼起来必须与整串等长，否则说明分段不可信，同样退回一段。
 */
internal fun thinkSegments(
    whole: String,
    parts: List<String>?,
    blocks: List<Int>? = null,
): List<ThinkSegment> {
    if (whole.isEmpty()) return emptyList()
    // 拿不到分段：整串一段；块号也只能取第一个（没有就不再猜第二个）
    if (parts.isNullOrEmpty()) return listOf(ThinkSegment(0, whole, blocks?.firstOrNull() ?: -1))
    val out = ArrayList<ThinkSegment>(parts.size)
    var at = 0
    parts.forEachIndexed { i, part ->
        // 空段没有字可画点，直接跳过（但它的长度仍要算进下标，否则后面每段都会错位）
        if (part.isNotEmpty()) out += ThinkSegment(at, part, blocks?.getOrNull(i) ?: -1)
        at += part.length
    }
    return if (out.isEmpty() || at != whole.length) {
        listOf(ThinkSegment(0, whole, blocks?.firstOrNull() ?: -1))
    } else {
        out
    }
}

/**
 * 思考分组里的一行：一段思考，或者一行联网提示（搜索 / 浏览）。
 *
 * 为什么要「行」这一层：一次回答里多轮搜索是「思考段落 → 搜索行 → 思考段落 → 浏览行 →
 * 搜索行 → 思考段落」按 content_block 顺序交错，而不是先把思考全画完再画工具行。
 * 分组切分也按片段顺序把同类型工具片段并成一行、再与思考片段按顺序渲染（设计约定）。
 */
internal sealed interface ThinkSlot {
    /** 排序用的 content_block 序号；-1 表示这个来源没有块号。 */
    val block: Int

    /** 一段思考正文。[first] 只对整组的第一行成立：首行不留段间距。 */
    data class Text(val segment: ThinkSegment, val first: Boolean) : ThinkSlot {
        override val block: Int get() = segment.block
    }

    /** 「找到 N 个网页」那一行。 */
    data class Search(val round: ToolRound) : ThinkSlot {
        override val block: Int get() = round.searchBlock
    }

    /** 「浏览了 N 个页面」那一行。 */
    data class Browse(val round: ToolRound) : ThinkSlot {
        override val block: Int get() = round.browseBlock
    }
}

/**
 * 把思考段落与联网提示行按 content_block 序号交错成从上到下的一列。
 *
 * 两条规则：
 *  1. **块号齐全**（都是非负）时按块号升序排；同一块号不会同时出现在两侧，遇到也先画文字。
 *  2. **任一行没有块号**（模拟流、导入的归档、没有块号的旧数据）时，整列退回「思考段落在前、工具行按到达顺序在后」——
 *     宁可退成老样子，也不要按半份块号排出忽前忽后的顺序（那会在流式里抖动）。
 */
internal fun thinkSlots(segments: List<ThinkSegment>, rounds: List<ToolRound>): List<ThinkSlot> {
    val text = segments.mapIndexed { i, seg -> ThinkSlot.Text(seg, first = i == 0) }
    val rows = ArrayList<ThinkSlot>(rounds.size * 2)
    rounds.forEach { round ->
        if (round.showSearchRow) rows += ThinkSlot.Search(round)
        if (round.showBrowseRow) rows += ThinkSlot.Browse(round)
    }
    if (rows.isEmpty()) return text
    val all: List<ThinkSlot> = text + rows
    if (all.any { it.block < 0 }) return all
    return all.sortedWith(compareBy<ThinkSlot>({ it.block }, { if (it is ThinkSlot.Text) 0 else 1 }))
}

/**
 * 摘要 → 逐轮列表。
 *
 * 正常情况下 [ToolSummary.rounds] 已经有逐轮数据（流式与历史消息都走 summarizeTools）；
 * 万一只有汇总（手工构造、旧数据），按「一轮」画——绝不因为缺字段把整块吞掉。
 */
internal fun toolRounds(summary: ToolSummary?): List<ToolRound> {
    if (summary == null) return emptyList()
    if (summary.rounds.isNotEmpty()) return summary.rounds
    return listOf(
        ToolRound(
            queries = summary.queries,
            hasSearch = summary.searching || summary.failed || summary.hitCount > 0,
            hitCount = summary.hitCount,
            hits = summary.hits,
            // 降级路径只有汇总可用：抽屉能列的就是汇总里那几条（本来就是截断版），
            // 比空列表强——空列表会让抽屉弹出来什么都没有，看起来像点了没反应。
            allHits = summary.hits,
            searching = summary.searching,
            failed = summary.failed,
            pages = summary.reads,
            pageCount = summary.readCount,
            allPages = summary.reads,
            // 降级路径没有逐轮数据：整条消息只在「一个页面都没有、又确实在浏览」时才算正在浏览
            browsing = summary.browsing && summary.readCount == 0,
        ),
    )
}

/**
 * 搜索行文案（本项目自写；「搜索中...」「联网搜索暂不可用」等短句与开源 chat-demo 一致）：
 * `找到 %d 个网页`（单条用 `找到 1 个网页`）、`正在搜索 %s`、`搜索中...`、
 * `没有找到合适的内容`、`联网搜索暂不可用`。
 *
 * 三者必须分开：失败是服务不可用、没搜到是搜了但没合适内容、搜到 N 条是成功——
 * 用户看到这三句话该做的事完全不同（重试 / 换问法 / 直接看答案）。
 */
internal fun searchRowText(round: ToolRound): String = when {
    round.failed -> "联网搜索暂不可用"
    round.searching -> round.queries.firstOrNull()?.let { "正在搜索 $it" } ?: "搜索中..."
    round.hitCount == 1 -> "找到 1 个网页"
    round.hitCount > 1 -> "找到 ${round.hitCount} 个网页"
    else -> "没有找到合适的内容"
}

/**
 * 浏览行文案（本项目自写；`浏览页面失败`、`正在浏览网页` 与开源 chat-demo 一致）：
 * `浏览了 1 个页面`、`浏览了 %d 个页面`、`浏览页面失败`、`正在浏览网页`。
 *
 * 「正在浏览网页」只在**还没有任何页面、也没失败**时出现（[ToolRound.browsing] 已按这个口径算好），
 * 页面一到就换成「浏览了 N 个页面」——用的是同一行，所以看起来是原地切换，不会多出一行。
 */
internal fun browseRowText(round: ToolRound): String = when {
    round.pageCount == 1 -> "浏览了 1 个页面"
    round.pageCount > 1 -> "浏览了 ${round.pageCount} 个页面"
    round.browsing -> "正在浏览网页"
    else -> "浏览页面失败"
}

/**
 * 这一段思考现在是否还在逐字增长：只有**最后一段**在长，前面几段都已经完成。
 * 抽成纯函数是为了能单测——「前面几段不该再淡入」错了只会看起来一直在闪，肉眼很难判。
 */
internal fun thinkTextLive(streaming: Boolean, textIndex: Int, textCount: Int): Boolean =
    streaming && textCount > 0 && textIndex == textCount - 1

/**
 * 列表单元：把一条消息拆成可独立重排的项。
 *
 * 为什么单独拆成文件：这是「渲染层的契约」——消息怎么切成行、每行用什么 key，
 * 改了它整屏的滚动位置与复用行为都会变；把它与滚动机制（ChatMessageList.kt）、
 * 单元外观（ChatUnitViews.kt）分开，三处可以并行改动而互不冲突。
 */
internal sealed interface ChatUnit {
    val key: String

    // key 里带 # 后缀：同一条助手消息会派生出思考 / 多个正文块 / 操作栏，
    // 只用 m.id 会撞 key 导致 LazyColumn 复用错行。
    data class User(
        val m: MessageEntity,
        /**
         * 根切换状态（`‹ 2 / 2 ›`，画在这条提问气泡正下方的那一行）。
         *
         * 只有**当前这条根的第一条提问**、且会话根数 ≥ 2 时非空（见 [rootSwitchOf]）；
         * null = 整块不渲染（单根会话没有这一行，不是画成禁用）。
         */
        val root: BranchSwitch? = null,
        /**
         * 提问的兄弟版本切换状态（`‹ n / m ›`，画在这条提问气泡正下方的那一行）。
         *
         * 只有父节点存在且有兄弟版本（改了中间某一轮 / 重发了某一轮）时非空，与助手页脚用同一份
         * [branchSwitchesOf] 结果；根提问的父为 null，归 [root] 这条特例管，这里为 null，
         * 两者不会同时画两行。null 时整块不渲染，也不占一行空白。
         */
        val branch: BranchSwitch? = null,
        /**
         * 会话正在流式时为 false：根切换与页脚版本切换同一个判据（官方 `disabled={busy}`），
         * 流式中途换根会让正在写的那条落进另一条链。
         */
        val rootEnabled: Boolean = true,
        /** 提问兄弟版本切换的流式禁用态；与 [rootEnabled] 同一个判据。 */
        val branchEnabled: Boolean = true,
    ) : ChatUnit {
        override val key: String get() = "${m.id}#u"
    }

    /**
     * 思考分组：标题行 +（展开时）思考内容 + 搜索行。
     *
     * 搜索行为什么挂在思考项里而不是另起一项：它放在**同一个分组内**，折叠时一起隐藏
     * （分组内按片段顺序渲染 思考 → TOOL_SEARCH，设计约定）；开了深度思考时
     * SEARCH 合并块被塞回文本组，而不是单独成项。所以我们这边也必须是「折叠思考 = 连搜索提示一起收起」。
     *
     * **搜索结果条目也在同一分组内**：搜索行与它下面的结果条目是同一个 composable
     * （「找到 N 个网页」这句与结果网格由同一处画出，中间只隔 6dp，设计约定）。
     * 我们的结果表现是搜索行右侧的站点图标条，同样画在 SearchBlock 里、同样跟着分组收起——
     * 位置对齐，不需要另起一项。
     */
    data class Think(
        val m: MessageEntity,
        val text: String,
        /**
         * 分段：每段画「段首一个点 + 竖线延续」。
         * 一般是 1 段（一步思考，或拿不到边界时的降级），多步思考时几段就是几个点。
         * 切分规则见 [thinkSegments]。
         */
        val segments: List<ThinkSegment>,
        /**
         * 从上到下的行：思考段落与搜索/浏览行**按 content_block 顺序交错**（见 [thinkSlots]）。
         * 折叠整组时这些行一起隐藏——这就是为什么搜索行不是常显的独立一项。
         */
        val slots: List<ThinkSlot>,
        val streaming: Boolean,
        /** 本轮的搜索记录；null 表示这一轮没搜。 */
        val search: ToolSummary? = null,
    ) : ChatUnit {
        override val key: String get() = "${m.id}#think"
    }

    /**
     * 没有思考内容时的搜索行：独立一项，常显。
     *
     * 为什么还留着它：关掉深度思考时没有「思考分组」可挂，搜索提示必须照样看得见
     * （官方同一套分组切分在这种情况会把 SEARCH 合并块单独成项）。
     * 位置：正文之前——服务端先搜后答，用户看到的顺序也该如此。
     */
    data class Search(val m: MessageEntity, val summary: ToolSummary) : ChatUnit {
        override val key: String get() = "${m.id}#search"
    }

    data class Block(
        val m: MessageEntity,
        val index: Int,
        val block: MdBlock,
        val first: Boolean,
        val live: Boolean,
        /** 整条消息的正文：长按菜单的「复制」复的是整条，不是这一段。 */
        val bodyText: String,
        /**
         * 整条消息的来源表（跨轮去重后的全量命中，见 [citationSourcesOf]）。
         *
         * 正文里的 `[citation:N]` 靠它换成上标数字：N 就是这张表里的序号。
         * 空表＝这条消息没有可对的来源（历史消息、导入归档），此时角标整段不画。
         */
        val citations: List<CitationSource> = emptyList(),
    ) : ChatUnit {
        override val key: String get() = "${m.id}#b$index"
    }

    /**
     * 原地选择态下，同一条消息连续的正文块并成的一个列表项。
     *
     * 为什么不直接复用 [Block]：一块一个列表项时，每块各自被一个 `SelectionContainer` 包住，
     * 系统选区跨不出这个容器。要跨段连续选，选中消息的所有正文块必须落在同一个选择容器里；
     * 列表项是懒加载的单元，能跨项的只有列表本身，所以把这些块并成一项、占第一个块的位置。
     * 组内每块的原 key 与顺序都保留（[blocks]），退出选择态后按原样拆回 [Block]。
     *
     * 只由 [selectionRenderUnits] 产出；[buildChatUnits] 不产出它，非选择态列表结构不变。
     * 一条消息只有一个正文块时，选择态也由它承载，让单块与多块共用选择容器和复制补齐规则。
     */
    data class Blocks(
        val m: MessageEntity,
        /** 这条消息连续的正文块（原 [Block] 单元，顺序与 key 不变）。 */
        val blocks: List<Block>,
    ) : ChatUnit {
        override val key: String get() = "${m.id}#blocks"
    }

    /**
     * 正文下方的「引用 N」入口：N = 本条消息的来源条数。
     *
     * 只给本机生成的回答：导入来的历史会话一律不产出（判据是 [MessageEntity.archiveId] 非空，
     * 理由见 [buildChatUnits] 里产出这一项的地方）。
     *
     * 为什么单独成一项而不是塞进 [Actions]：操作栏是「复制 / 朗读 / 重来」那一排图标，
     * 位置在正文之后很靠下；引用入口紧贴正文，用户读完那句带角标的话就能顺手点开，
     * 两者不是同一排的东西。也不塞进正文块：块是 Markdown 排版的产物，不该长出一个与
     * 块内容无关的页脚控件（代码块、表格后面都不该各长一个）。
     */
    data class Citation(
        val m: MessageEntity,
        /** 来源表；非空才会出现这一项（空表＝不渲染，不是渲染一个「引用 0」）。 */
        val sources: List<CitationSource>,
    ) : ChatUnit {
        override val key: String get() = "${m.id}#cite"
    }

    data class Actions(
        val m: MessageEntity,
        val text: String,
        val streaming: Boolean,
        /**
         * 版本切换状态（`‹ 2 / 3 ›`）；null 或 [BranchSwitch.switchable] 为 false 时整块不渲染。
         *
         * 挂在操作栏单元上而不是另起一项：切换器画在助手消息的页脚那一排里（设计约定），
         * 另起一项会让它脱离那一排。
         */
        val branch: BranchSwitch? = null,
        /**
         * 会话正在流式时为 false：上游整块禁用切换器（`BranchSwitcher.tsx` 的 `disabled={busy}`），
         * 流式中途切版本会让正在写的那条落进另一条路径。
         */
        val branchEnabled: Boolean = true,
        /**
         * 这条回答能不能「继续生成」：判据见 [canContinue]。
         *
         * 为 true 时页脚多一颗「继续生成」，点了把这条半截回答当 assistant 前缀续写，
         * **写回同一条消息**（不新开回答、不产生新版本）。
         */
        val continuable: Boolean = false,
    ) : ChatUnit {
        override val key: String get() = "${m.id}#act"
    }

    /**
     * 失败/中断提示，单独一行挂在正文之后。
     * 为什么独立成一项而不是塞进操作栏：操作栏只拿文本去剪贴板，界面上一个字都不显示，
     * 之前「点了没反应」就是这么来的。
     */
    data class Error(val m: MessageEntity, val text: String) : ChatUnit {
        override val key: String get() = "${m.id}#err"
    }

    /**
     * 等待首个流内容的占位（回答区左侧的三个脉冲点，无文字）。
     *
     * 只在 `busy` 且这条就是 `_live.pending` 指向的末端回答时产出；思考开 / 关一律用它，
     * 占位期不画思考标题（「正在思考」只在首段思考正文到达、有了 Think 内容后才出现）。
     * 第一份流内容写进 `_live` 的同一次更新里占位清空、这里换成 [Think]/[Search]/[Block]，不经过空白帧。
     */
    data class Pending(val m: MessageEntity) : ChatUnit {
        override val key: String get() = "${m.id}#pending"
    }
}

/** 找到流式消息在 units 里的首个下标（思考项、搜索块或第一个正文块）。 */
internal fun firstIndexOf(units: List<ChatUnit>, streamingId: String?): Int {
    if (streamingId == null) return 0
    val i = units.indexOfFirst {
        (it is ChatUnit.Think && it.m.id == streamingId) ||
            (it is ChatUnit.Search && it.m.id == streamingId) ||
            (it is ChatUnit.Block && it.m.id == streamingId) ||
            (it is ChatUnit.Blocks && it.m.id == streamingId) ||
            (it is ChatUnit.Pending && it.m.id == streamingId)
    }
    return if (i >= 0) i else 0
}

/**
 * 选择态要渲染的单元表：把正在原地选择的那条消息**连续**的正文块并成一个 [ChatUnit.Blocks]。
 *
 * 规则（纯函数，列表与单测共用同一份）：
 *  - [selectingMessageId] 为 null（非选择态）原样返回输入的列表；
 *  - 只有属于这条消息、且彼此相邻的 [ChatUnit.Block] 才合并成一组（在首个块的位置）；
 *  - 其它消息、其它类型单元原样保留原顺序，绝不跨过它们把同消息的块拉在一起——
 *    那样会把夹在中间的单元排到组外，内容顺序就变了；
 *  - 一条消息只有一个正文块时也包成组：选择容器与跨段复制的补齐规则（列表符号后补空格、
 *    表格分格等）统一由 `BlocksUnit` 承载，单块与多块走同一条路；
 *  - 多个块被其它单元隔开时，孤立的一块不包组（一段只包成一块的组会与同消息的组撞 key）；
 *  - 组内块保持原顺序与原 key，组的 key 是 `消息id#blocks`，不会与 `#b序号` 等撞；
 *  - 只有选回答正文（[InPlaceTarget.Body]）才合并；选思考栏（[InPlaceTarget.Think]）时
 *    列表结构原样不动，思考内容由 `ThinkingBlock` 自己的选择容器承载，正文块不进选择态。
 */
internal fun selectionRenderUnits(
    units: List<ChatUnit>,
    selectingMessageId: String?,
    target: InPlaceTarget = InPlaceTarget.Body,
): List<ChatUnit> {
    if (selectingMessageId == null || target != InPlaceTarget.Body) return units
    val totalBlocks = units.count { it is ChatUnit.Block && it.m.id == selectingMessageId }
    val out = ArrayList<ChatUnit>(units.size)
    var run = ArrayList<ChatUnit.Block>()
    fun flushRun() {
        when {
            run.isEmpty() -> Unit
            run.size == 1 && totalBlocks > 1 -> out += run[0]
            else -> out += ChatUnit.Blocks(run[0].m, run.toList())
        }
        run = ArrayList()
    }
    for (unit in units) {
        if (unit is ChatUnit.Block && unit.m.id == selectingMessageId) {
            run += unit
        } else {
            flushRun()
            out += unit
        }
    }
    flushRun()
    return out
}

/**
 * 把数据库里的消息列表摊平成渲染单元。
 *
 * 为什么在这里拼流式数据：流式中的正文只存在 LiveStream（按帧更新），
 * 数据库是每 500ms 才落一次盘；渲染必须读 LiveStream，否则会出现「回跳」。
 */
internal fun buildChatUnits(
    messages: List<MessageEntity>,
    live: LiveStream?,
    busy: Boolean,
    /**
     * 版本表，key = 消息 id（见 [branchSwitchesOf]）。
     *
     * **必须用「整个会话的全部消息」算出来再传进来**：界面渲染的 [messages] 只是当前路径，
     * 兄弟版本不在路径上，拿路径现算会让每条消息都只有自己一个版本，切换器永远不出现。
     * 默认空表 = 不画切换器（宁可这一帧少一个控件，也不给出「1 / 1」这种错值）。
     */
    branches: Map<String, BranchSwitch> = emptyMap(),
    /**
     * 根切换状态（`‹ n / m ›`），由 [rootSwitchOf] 从快照的「根列表 + 当前根下标」算出。
     * 非空时挂在**第一条提问**的单元上（气泡下方那一行）；null = 根数 < 2，整块不渲染。
     */
    rootSwitch: BranchSwitch? = null,
): List<ChatUnit> {
    val out = ArrayList<ChatUnit>(messages.size * 3)
    // 根切换器只出现一次：当前这条根的起点（路径上的第一条提问）
    var rootPlaced = false
    messages.forEachIndexed { index, m ->
        if (m.role == "user") {
            out += ChatUnit.User(
                m = m,
                root = if (rootSwitch != null && !rootPlaced) rootSwitch else null,
                // 父节点存在且真有兄弟版本的提问才挂切换器（中间轮修改 / 重发）；根组交给上面的
                // root 特例，同一份版本表里的根组不再重复挂一次，避免画两行切换器。
                // 只有一版时为 null：不在气泡下方留一行空占位。
                branch = if (m.parentId != null) branches[m.id]?.takeIf { it.switchable } else null,
                // 流式期间与页脚切换器同一判据：整块禁用，不让换根把正在写的那条换掉
                rootEnabled = !busy,
                branchEnabled = !busy,
            )
            rootPlaced = true
        } else {
            val isLast = index == messages.lastIndex
            val isLive = live?.messageId == m.id
            val body = if (isLive) live.text else m.text
            val think = if (isLive) live.thinking else m.thinking
            // 分段来源分两条：流式期间读内存里的实时分段；历史消息读库里存的边界
            // （`messages.thinkingParts`，只存段长与块号，正文仍从 `thinking` 按长度切）。
            // 没存 / 解析不可信时返回 null，交给 thinkSegments 统一降级成整串一段——
            // 降级规则只在前端这一处判，库里不必写「整串一段」这种等价的冗余数据。
            val storedParts = if (isLive) null else decodeThinkingParts(m.thinkingParts, think)
            val thinkParts = if (isLive) live.thinkingSegments else storedParts?.parts
            // 思考段块号两路：流式期读内存，历史消息读 thinkingParts；
            // 工具行块号由 searchSummaryOf 从本机 searchJson 的包装对象读回。
            // 任一行没有块号时 thinkSlots 退回「思考在前、工具行按到达顺序在后」的降级排列。
            val thinkBlocks = if (isLive) live.thinkingBlocks else storedParts?.blocks
            // 「正在生成」只认 live + busy，不能只看正文是否为空：
            // 被用户停止或失败的回复往往只有思考没有正文，那样会永远显示「正在思考」。
            val generating = busy && isLast && live?.messageId == m.id
            // 点击即占位：只在生成本条且 _live 还标着占位时成立（非最后一条 / busy=false 一律不画）。
            val pending = generating && live?.pending == true
            // 流式中的值来自 live（按帧更新），落库前也能立刻看到「正在搜索」，
            // 不会出现「点了芯片半天没反应」；历史消息读库里的 searchJson（连同工具行的块号）。
            val summary = if (live?.messageId == m.id) live.search else searchSummaryOf(m.searchJson)
            // 本条消息的来源表：正文里的 `[citation:N]`、下方「引用 N」、抽屉里的列表
            // 三处都读这一份，序号不可能各自算一套。没搜过 / 归档里没有结果时是空表。
            val citations = citationSourcesOf(summary)
            if (think.isNotEmpty()) {
                // 正文一开始出现，思考块就自动收成「已思考（用时 N 秒）」；
                // 搜索行 / 浏览行跟着进这个分组，折叠时一起隐藏。
                val rounds = toolRounds(summary)
                // 多步思考（搜一次 → 接着想）在同一个回答里是多个思考片段，一段一个点
                val segments = thinkSegments(think, thinkParts, thinkBlocks)
                out += ChatUnit.Think(
                    m = m,
                    text = think,
                    segments = segments,
                    // 思考段落与搜索/浏览行按块号交错：这就是「每轮一行、插在对应段落之间」
                    slots = thinkSlots(segments, rounds),
                    streaming = generating && body.isEmpty(),
                    search = summary,
                )
            } else if (summary != null) {
                // 没有思考可挂（关掉了深度思考）：搜索行单独成项，常显
                out += ChatUnit.Search(m, summary)
            } else if (pending) {
                // 首个流事件还没来：思考开 / 关一律先画三个脉冲点（不画思考栏、没有文字）。
                // 首份思考正文到达后 think 非空，同一次重组里改走上方 Think 分支（标题「正在思考」那时才出现）。
                out += ChatUnit.Pending(m)
            }
            // 正文先渲染：失败之前往往已经吐了一大段，那段内容对用户仍然有价值。
            // 原来是 if (error != null) … else if (body 非空)，两者互斥，等于把正文吞掉。
            if (body.isNotEmpty()) {
                val blocks = streamingBlocks(body, streaming = generating)
                blocks.forEachIndexed { bi, block ->
                    // 只有「真正的最后一条 + 正在生成」才走逐字淡入，历史消息不重算
                    out += ChatUnit.Block(
                        m = m,
                        index = bi,
                        block = block,
                        first = bi == 0,
                        live = generating && bi == blocks.lastIndex,
                        bodyText = body,
                        citations = citations,
                    )
                }
            }
            // 「引用 N」紧跟正文（在错误提示与页脚之前）：N 是来源条数，点开列全部来源。
            // 两个条件同时成立才产出：
            //  1. 有来源——否则会是画一个点不动的「引用 0」；
            //  2. **这条消息不是导入来的**（`archiveId == null`）。导入的消息这两列有原编号，
            //     本机新建的消息为 null，见 `MessageEntity.archiveId` 的注释。
            //
            // 为什么导入会话不给这个入口：历史回答没有「引用 N」入口，
            // 它只在本机新生成的回答上出现。导入数据里的工具记录（`searchJson`）仍然要还原成
            // 来源表给正文角标用，但**不能因为还原得出了一张表就多长出一个原本没有的入口**。
            // 正文里的 `[citation:N]` 角标规则不跟着变：它的条件本来就只是「有来源且序号对得上」。
            if (citations.isNotEmpty() && m.archiveId == null) {
                out += ChatUnit.Citation(m, citations)
            }
            // 错误单独成行，且正文为空时也要出现：否则失败消息在界面上什么都没有
            m.error?.let { out += ChatUnit.Error(m, it) }
            // 页脚（复制 / 朗读 / 重新生成 / 版本切换）的显示条件**只有三条**：
            //  1. 正文非空——正常说完的回答；
            //  2. 有 error——失败也要有话说、有地方重来；
            //  3. **这是当前分支的最后一条助手消息**——哪怕一个字都没吐出来（点停止时最常见）。
            //
            // 第三条是缺陷修复：原来没有它，用户点了停止、这一轮正文是空的，页脚整行不产出，
            // 界面上就一个入口都不剩（没有复制、没有页脚、没有重来），只能手动再打一遍。
            //
            // 页脚按**消息状态**筛动作、不按正文长度筛：只看 finished / incomplete /
            // content_filter / interrupted 这几个状态；页脚外壳与动作项都挂在「这条消息存在」上
            // （设计约定）。也就是说「已停止」回答即使没有正文，页脚照旧在。
            //
            // 为什么只在「最后一条」上放宽：中间的空回答（无正文、无错误）不出页脚。
            // 重新生成按点击的那条回答定位（`ChatViewModel.regenerate` 的 targetId），
            // 这里的放宽范围只决定空回答有没有页脚，与重发哪一条无关。
            val footerEligible = body.isNotEmpty() || m.error != null || isLast
            if (footerEligible) {
                out += ChatUnit.Actions(
                    m = m,
                    text = body,
                    streaming = generating,
                    branch = branches[m.id],
                    branchEnabled = !busy,
                    continuable = canContinue(
                        status = m.status,
                        hasText = body.isNotEmpty(),
                        isLastMessage = isLast,
                        busy = busy,
                    ),
                )
            }
        }
    }
    return out
}

/**
 * 流式正文 → 块列表，两条渲染约定：
 *
 * 1. **未闭合的语法不提前上样式**：只对粗体和行内代码做"预测"，
 *    代码围栏 / `$$` 公式 / 表格 / 链接都不预测。这里没有节点级 token，
 *    所以在解析前把最后那段半截源码"降级成普通文字"：围栏的 ``` 行去掉、公式的 $$ 去掉，
 *    内容按段落画；等闭合了整块自然变回代码块/公式，视觉上是"突然出现"。
 * 2. **已完成片段不重解析**：在最后一个空行处切开，前半段走缓存，只有尾巴那段重新解析。
 *
 * 另外流式时先剥掉结尾孤立的 `*`（设计约定：结尾连续的 `(\*\s*)+$` 在流式时先去掉）：
 * 否则 `**粗体` 打一半时屏幕上会先闪一个普通字重的「粗」。
 */
private fun streamingBlocks(src: String, streaming: Boolean): List<MdBlock> {
    if (!streaming) return MarkdownParser.parse(src)
    val visible = streamingVisibleSource(src)
    val cut = stableCut(visible)
    return if (cut > 0) {
        BlockCache.parseStable(visible.substring(0, cut)) + MarkdownParser.parse(visible.substring(cut))
    } else {
        MarkdownParser.parse(visible)
    }
}

private val TRAILING_STARS = Regex("(\\*\\s*)+$")

/** 以 ``` 起头的围栏行（允许前导空白，与解析器一致）。 */
private fun isFence(line: String): Boolean = line.trimStart().startsWith("```")

/** 以 $$ 起头的块公式行。 */
private fun isMathLine(line: String): Boolean = line.trimStart().startsWith("$$")

/** 一行里出现几个 `$$`：单行公式 `$$x$$` 是 2 个（自己闭合），`$$` 单独一行是 1 个。 */
private fun dollarCount(line: String): Int {
    var n = 0
    var from = 0
    while (true) {
        val at = line.indexOf("$$", from)
        if (at < 0) return n
        n++
        from = at + 2
    }
}

/**
 * 流式正文的可视化源码：把还没闭合的围栏 / 块公式降级成普通文字，并剥掉尾部孤立星号。
 *
 * 只处理"最后一段还没闭合的"，前面已经闭合的块不动——闭合块的内容已经不会再变。
 */
internal fun streamingVisibleSource(src: String): String {
    // 1) 尾部孤立星号：`**粗` 打到一半时不显示这两个星号，避免字重闪一下
    var text = TRAILING_STARS.replace(src, "")
    // 2) 未闭合的代码围栏：最后一行 ``` 起头的围栏没有收尾 → 去掉这行标记，内容按段落画
    text = dropUnclosedFence(text)
    // 3) 未闭合的块公式 `$$…`：同样去掉开头那个标记（块公式不做预测）
    text = dropUnclosedMath(text)
    return text
}

private fun dropUnclosedFence(text: String): String {
    val lines = text.split("\n")
    var open = -1
    var count = 0
    lines.forEachIndexed { i, line ->
        if (isFence(line)) {
            count++
            open = i
        }
    }
    if (count % 2 == 0 || open < 0) return text
    // 未闭合：删掉那个开标记行（含语言名），其余内容（已收到的代码）按普通文字继续显示
    return (lines.subList(0, open) + lines.subList(open + 1, lines.size)).joinToString("\n")
}

private fun dropUnclosedMath(text: String): String {
    val lines = text.split("\n")
    var open = -1
    var parity = 0
    lines.forEachIndexed { i, line ->
        if (isMathLine(line)) {
            parity += dollarCount(line)
            open = i
        }
    }
    if (parity % 2 == 0 || open < 0) return text
    // 未闭合：去掉这行里那个落单的 `$$`，剩下的内容（已收到的公式）按普通文字显示
    val withoutMarker = lines[open].replaceFirst("$$", "")
    return (lines.subList(0, open) + withoutMarker + lines.subList(open + 1, lines.size)).joinToString("\n")
}

/**
 * 稳定切点：最后一个空行，且切点之前围栏/公式都是成对的（否则前半段会切在代码块中间）。
 * 返回 0 表示找不到安全切点，整篇照常解析。
 */
private fun stableCut(text: String): Int {
    var idx = text.lastIndexOf("\n\n")
    while (idx > 0) {
        if (balanced(text.substring(0, idx))) return idx + 2
        idx = text.lastIndexOf("\n\n", idx - 1)
    }
    return 0
}

/** 切点之前 ``` 与 $$ 都是成对的，说明没切在未闭合块里。 */
private fun balanced(prefix: String): Boolean {
    var fences = 0
    var dollars = 0
    prefix.split("\n").forEach { line ->
        if (isFence(line)) fences++
        if (isMathLine(line)) dollars += dollarCount(line)
    }
    return fences % 2 == 0 && dollars % 2 == 0
}

/**
 * 已完成前缀的解析缓存。
 *
 * 为什么只缓存"前缀"：流式期间正文每秒变几十次，但只有最后一段在长；
 * 前缀（最后一个空行之前）字符串完全不变，命中缓存就不用每次重跑整篇解析。
 * 单线程使用（组合期调用），加锁只是防御。
 */
private object BlockCache {
    private var source: String? = null
    private var blocks: List<MdBlock> = emptyList()

    fun parseStable(prefix: String): List<MdBlock> = synchronized(this) {
        if (prefix == source) return blocks
        val parsed = MarkdownParser.parse(prefix)
        source = prefix
        blocks = parsed
        parsed
    }
}

// ---------- 一轮回复的落库计划（send / regenerate 共用，纯函数） ----------
// 这一节不含任何 Android / 数据库依赖：父子关系与上下文截断是这套改动最容易写错的两件事，
// 放在纯函数里，单测可以直接断言（ChatBranchPlanTest），不必为了一个字段起 Room 与网络。

/**
 * 一轮回复要写进库的新行、挂在谁底下、以及发给模型的那段上下文。
 *
 * send 与 regenerate 的差别只有「新行是 2 条还是 1 条」，其余（父指针指哪、上下文截到哪）
 * 完全一样，所以两者都走这一个结构，[ChatViewModel] 只负责写库与起流。
 */
internal data class TurnPlan(
    /** 新行挂在谁底下；null = 这个会话的第一条（新的根）。 */
    val parentId: String?,
    /** 要写进库的行，已带上各自的 parentId（写库时由 `ChatRepository.appendBranch` 再确认一次）。 */
    val newMessages: List<MessageEntity>,
    /**
     * 这一轮发给模型的上下文候选：**当前分支**上、截到本轮提问为止的那一段。
     * 还没过滤「能不能作为上下文」（那条规则在 [contextMessages] 里，服务端拒空 content 等）。
     */
    val history: List<MessageEntity>,
)

/**
 * 为一次 [TurnPlan] 记下回滚所需的事实：父节点追加前选中的子节点、本轮新行的 id、是否新建会话。
 *
 * 必须在 [ChatRepository.appendBranch] **之前**、用追加前读到的 [tree] 调：追加之后父节点的
 * `selectedChildId` 已经被改成新行，再读就只能是新行，旧版本 / 旧提问分支的选中就丢掉了。
 * 纯函数，不碰数据库；单测可以直接拿 `planSend` / `planEdit` / `planRegenerate` 的输出来断言。
 */
internal fun planBranchRollback(
    sessionId: String,
    tree: MessageTree,
    plan: TurnPlan,
    createdSession: Boolean = false,
): BranchRollback = BranchRollback(
    sessionId = sessionId,
    parentId = plan.parentId,
    previousSelectedChildId = plan.parentId?.let { parentId ->
        tree.messages.firstOrNull { it.id == parentId }?.selectedChildId
    },
    newMessageIds = plan.newMessages.map { it.id },
    deleteSessionIfEmpty = createdSession,
)

/**
 * 发送一条提问的计划。
 *
 * 父 = 当前路径末端（[MessageTree.leafId]）；新提问与它的回答串成一条链挂上去。
 * 切到旧版本之后再提问，新提问就挂在旧版本底下——原主线一条都不动，这就是「分叉」。
 *
 * 传整张消息表（[List]）时先装成树再取当前路径；[ChatViewModel] 手上已经是带切根覆盖的
 * 当前树，直接传 [MessageTree]，不再把一条已经筛过的路径当整张表重新推导——那份推导
 * 只看 `selectedChildId`，与「当前显示到哪条叶子」不一致时会把新提问挂到别的版本下，
 * 甚至让上下文里出现两条相邻提问。
 */
internal fun planSend(
    messages: List<MessageEntity>,
    userMessage: MessageEntity,
    assistantMessage: MessageEntity,
): TurnPlan = planSend(messageTreeOf(messages), userMessage, assistantMessage)

/** 发送一条提问的计划；路径直接取自 [tree] 的当前可见路径（含切根覆盖 / 显式叶子）。 */
internal fun planSend(
    tree: MessageTree,
    userMessage: MessageEntity,
    assistantMessage: MessageEntity,
): TurnPlan {
    val path = tree.visiblePath()
    val parentId = path.lastOrNull()?.id
    return TurnPlan(
        parentId = parentId,
        newMessages = listOf(
            userMessage.copy(parentId = parentId),
            assistantMessage.copy(parentId = userMessage.id),
        ),
        // 新提问也是本轮输入的一部分，所以上下文 = 旧路径 + 这条提问
        history = path + userMessage,
    )
}

/**
 * 重新生成的计划：**不新增提问、不动旧回答**，只在同一个提问下再挂一条兄弟回答。
 *
 * 上游语义（开源 chat-demo `services/chat/store.ts` 的 `regenerateReply`）：老回答与它的 status 一个字都不改，
 * 新回答成为父节点当前选中的子节点；连点 n 次就是这个提问下有 n+1 条回答。
 *
 * 上游接口（Anthropic 兼容的 `/messages`）没有 parent_id，树只建在本地：请求内容 = 同一段
 * 上下文再流一次。因此上下文截到**该提问为止**——旧回答（以及别的版本）一条都不能进去，
 * 否则模型会看见自己上一版的答案，回答跟着跑偏。
 *
 * 返回 null 表示没有可重发的目标（空会话、只有提问没有回答、目标不是助手消息）：
 * 调用方按「静默结束」处理，不写库、不动界面。
 *
 * [targetId] 为空时取当前路径上最后一条助手消息（界面上页脚刷新图标就是这一条）。
 *
 * 传整张消息表（[List]）时先装成树再取当前路径；[ChatViewModel] 直接传当前树（含切根覆盖），
 * 目标必须在这棵树真正显示的路径上——不能把一条筛过的路径再按 `selectedChildId` 重推一遍，
 * 否则切过版本后显示的是新回答、重推却停在旧回答，点「重新生成」会因为找不到目标而静默结束。
 */
internal fun planRegenerate(
    messages: List<MessageEntity>,
    newAssistant: MessageEntity,
    targetId: String? = null,
): TurnPlan? = planRegenerate(messageTreeOf(messages), newAssistant, targetId)

/** 重新生成的计划；路径直接取自 [tree] 的当前可见路径（含切根覆盖 / 显式叶子）。 */
internal fun planRegenerate(
    tree: MessageTree,
    newAssistant: MessageEntity,
    targetId: String? = null,
): TurnPlan? {
    val path = tree.visiblePath()
    val target = if (targetId == null) {
        path.lastOrNull { it.role == "assistant" }
    } else {
        // 只认当前路径上的节点：看不见的那条分支上「重新生成」，用户会点完没有任何反应
        path.firstOrNull { it.id == targetId }
    } ?: return null
    if (target.role != "assistant") return null
    // 目标的父必须是一条提问（重新生成入口只出现在助手消息上），
    // 挂在非提问下面会长出「助手接助手」的链，下一轮的上下文就乱了
    val questionAt = path.indexOfFirst { it.id == target.parentId && it.role == "user" }
    if (questionAt < 0) return null
    val question = path[questionAt]
    return TurnPlan(
        parentId = question.id,
        newMessages = listOf(newAssistant.copy(parentId = question.id)),
        history = path.subList(0, questionAt + 1),
    )
}

// ---------- 继续生成 ----------
// 界面口径：页脚那一排里有一颗「继续生成」，与被停止的回答同一屏。
// 接口口径见 `api-docs.deepseek.com/zh-cn/guides/web_tools` 的「继续生成」：
// 让消息列表以这条未完成的 assistant 消息结尾，服务端**只回新增部分**。
// 所以这里只回答两件事：界面上什么时候给入口、点了之后续写哪条消息。

/**
 * 一条助手消息能不能「继续生成」。
 *
 * 四个条件缺一不可（每一条都有明确理由）：
 *  1. **只有被用户停止 [MessageStatus.STOPPED] 或被截断 [MessageStatus.INCOMPLETE]**：
 *     正常说完（FINISHED）、被审核拒答（CONTENT_FILTER）、失败（FAILED）的回复都没有「接着写」这件事，
 *     给它们入口等于让用户把一条已经完整的回答再说一遍；
 *  2. **正文非空**：一个字都没有的回复续写就是重新生成，不该叫「继续」；
 *  3. **必须是当前路径最后一条**：只允许续写最后一条，
 *     续写中间那条会把新内容插进旧对话中间，后面的历史全部作废；
 *  4. **会话不在流式中**（[busy]）：流式期间页脚本来就不渲染，这里再兜一层，避免两条流同时写一条消息。
 */
internal fun canContinue(
    status: String,
    hasText: Boolean,
    isLastMessage: Boolean,
    busy: Boolean,
): Boolean {
    if (busy || !isLastMessage || !hasText) return false
    return status == MessageStatus.STOPPED || status == MessageStatus.INCOMPLETE
}

/**
 * 「点了继续生成」要续写哪条消息、用什么上下文。
 *
 * **不新建行**：续写把新内容追加到同一条消息、同一个思考分组后面，所以这个计划里没有
 * [TurnPlan.newMessages]——这也是「不产生新版本」在数据层的全部含义。
 */
internal data class ContinuePlan(
    /** 被续写的助手消息；写回它自己那一行。 */
    val target: MessageEntity,
    /** 它之前的历史（当前路径上、截到它之前），不含它自己。 */
    val prior: List<MessageEntity>,
)

/**
 * 续写的计划；返回 null 表示不能续写（调用方静默结束，界面上本来也不给入口）。
 *
 * [messageId] 必须正好是当前路径末端：给中间那条发 prefill，服务端会把它当上下文末尾，
 * 后面对话在这一轮全被截掉。
 */
internal fun planContinue(path: List<MessageEntity>, messageId: String): ContinuePlan? {
    val target = path.lastOrNull() ?: return null
    if (target.id != messageId || target.role != "assistant") return null
    if (target.text.isBlank()) return null
    if (!canContinue(
            status = target.status,
            hasText = true,
            isLastMessage = true,
            busy = false,
        )
    ) {
        return null
    }
    return ContinuePlan(target = target, prior = path.subList(0, path.lastIndex))
}

/**
 * 续写这一轮**什么都没新增**：请求正常结束，但新增正文为空（或只有空白/换行）。
 *
 * 为什么要在客户端判一次：服务端对一条**已经写到结论**的回答可能一个字都不再吐——
 * 它照样回 `end_turn`、没有任何错误，于是界面上什么都不变，用户以为「点继续生成没反应」。
 *
 * 判定只看四件收尾那一刻现成的事：正常收到 message_stop、没有报错、不是用户点的停止、
 * 新增正文 [added] 去掉空白之后为空。用 `isBlank()` 而不是 `isEmpty()`：只回了几个换行/空格的
 * 续写同样是「没有新内容」，拼进正文只会在那条消息尾巴上加一段看不见的空白。
 *
 * 命中之后怎么处理由调用方决定（不拼空内容、状态还原成续写前那个、给一句提示），
 * 这个函数只回答「是不是什么都没回来」。
 */
internal fun continueGainedNothing(
    added: String,
    finished: Boolean,
    hasError: Boolean,
    stopped: Boolean,
): Boolean = finished && !hasError && !stopped && added.isBlank()

/**
 * 把一段路径过滤成「能作为上下文发给模型」的消息。
 *
 * 过滤条件与 `historyMessages`（ReplyOutcome.kt，有单测）保持一致，只多开一个口子：
 * 正文为空但有附件的用户消息**要保留**——只发了图片、一个字没打的那种提问，图片本身就是输入内容，
 * 丢掉它下一轮就变成「它忘了我发过图」。改任何一条都要同步 ReplyOutcome.kt 的测试。
 *
 * [attachedIds] 是这批消息里挂了附件的消息 id：调用方从附件表取，纯函数不碰数据库。
 */
internal fun contextMessages(
    rows: List<MessageEntity>,
    attachedIds: Set<String>,
): List<MessageEntity> = rows
    .filter { it.role == "user" || it.role == "assistant" }
    .filter { it.text.isNotBlank() || it.id in attachedIds }
    .filter { it.role == "user" || it.status == MessageStatus.FINISHED }

/**
 * 库里的一批消息 → 消息树，顺带给「还没有父子信息的老数据」补一条直链（只在内存里补）。
 *
 * 什么时候会有这种老数据：S1（schema 6）之前写下的行，`addMessage` 只写正文、不写父指针；
 * 导入的线性老归档同样。它们按 `(createdAt, ordinal, id)` 就是一条直线，[MessageTree.normalize]
 * 正是为这一步准备的。不补的话每行的父指针都空，路径只能按兜底规则取「最后一条上溯」，
 * 之前那些轮次全部看不见。
 *
 * 落盘不在这里做：这里只回答「这棵树长什么样」，写库是 `ChatRepository.normalizeTree` 的事。
 *
 * 多根会话**不在这里猜**：`parentId` 已经写在部分行上时，[MessageTree.fromMessages] 会按规则 R
 * 选「最新那条链」并只走那一条（见那边的注释），
 * 这里原样返回，不再出现「根不唯一 → 整张表」那种跨根合并。
 */
internal fun messageTreeOf(rows: List<MessageEntity>): MessageTree {
    val tree = MessageTree.fromMessages(rows)
    if (tree.rootMessageId != null) return tree
    val linear = rows.isNotEmpty() && rows.all { it.parentId == null && it.selectedChildId == null }
    return if (linear) tree.normalize() else tree
}

// ---------- 版本切换：左右箭头 + 「n / m」（纯函数与纯意图） ----------
//
// 这一节只回答两件事：某条消息**现在是第几版、共几版、左右各切到谁**，以及**点了该发什么意图**。
// 落库与重算路径属于 ViewModel（语义是「改父节点的 selectedChildId」，见
// `data/MessageTree.kt` 的 `selectVersion`），这次不改 `ChatViewModel.kt`，
// UI 只把意图抛给 `ChatMessageList` 的回调。

/**
 * 一条消息的版本切换状态——界面要的全部数字与目标 id。
 *
 * 传进来的就是「当前序号 + 总数 + 选中回调」三个东西，这里一一对应（设计约定）。
 * 序号 0 基（与 [MessageVersions.index] 一致），
 * 界面显示用 [display]（1 基）。
 */
internal data class BranchSwitch(
    /**
     * 版本组的父节点 id——**切版本改的就是它的 `selectedChildId`**。
     * 同一组兄弟的 parentId 相同；根节点组的 parentId 为 null。
     */
    val parentId: String?,
    val messageId: String,
    val index: Int,
    val count: Int,
    /** 左箭头目标（`versions.ids[index - 1]`）；null = 已经在最左，箭头禁用。 */
    val previousId: String?,
    /** 右箭头目标（`versions.ids[index + 1]`）；null = 已经在最右，箭头禁用。 */
    val nextId: String?,
) {
    /** 界面上写的「2 / 3」（上游 `BranchSwitcher.tsx` 的 `{index + 1} / {ids.length}`）。 */
    val display: String get() = "${index + 1} / $count"

    /** 版本数 ≤ 1 时整块不渲染（上游 `if (ids.length <= 1) return null`，`BranchSwitcher.tsx:28-31`）。 */
    val switchable: Boolean get() = count > 1

    /** 左箭头可点（设计约定：`enabled = index > 0`）。 */
    val canGoPrevious: Boolean get() = previousId != null

    /** 右箭头可点（设计约定：`enabled = index < total - 1`）。 */
    val canGoNext: Boolean get() = nextId != null

    /** 点左箭头要抛出的意图；已经在最左时为 null（按钮禁用，不会抛）。 */
    val previous: BranchIntent.Select? get() = previousId?.let { BranchIntent.Select(parentId, it) }

    /** 点右箭头要抛出的意图；已经在最右时为 null。 */
    val next: BranchIntent.Select? get() = nextId?.let { BranchIntent.Select(parentId, it) }
}

/**
 * 「点了切换该做什么」的纯意图。不写库、不改状态、不认识 ViewModel。
 *
 * 只带 `(parentId, childId)`：上游 `selectVersion` 的全部语义就是「把 parentId 这条消息的
 * `selectedChildId` 改成 childId」（`services/chat/branches.ts:104-117`），
 * `MessageTree.selectVersion(childId)` 拿到 childId 自己就能查到父。多带字段只会让两处不一致。
 *
 * 为什么做成意图而不是直接调 ViewModel：不改动 `ChatViewModel.kt`，UI 只把意图抛给回调。
 * 接线时只要把它翻成一句
 * `repo.selectVersion(intent.parentId, intent.childId)` 即可，UI 一行都不用动。
 */
internal sealed interface BranchIntent {
    /** 把 [parentId] 底下选中的子节点切到 [childId]。 */
    data class Select(val parentId: String?, val childId: String) : BranchIntent
}

/**
 * 某条消息的版本切换状态；这条消息不在树里时返回 null。
 *
 * 单条查询走 [branchSwitchesOf]：批量调用请直接用后者，逐条调用是平方级。
 */
internal fun branchSwitchOf(messages: List<MessageEntity>, messageId: String): BranchSwitch? =
    branchSwitchesOf(messages)[messageId]

/**
 * 整批消息的版本切换状态，key = 消息 id。
 *
 * 为什么复用 [MessageTree.versions] 而不在这里自己分组：版本的顺序就是「n / m」里的 n，
 * 谁排第一决定了用户点右箭头会切到哪一条。这个顺序由 [MessageTree] 那一条约定
 * （`ordinal ASC, createdAt ASC, id ASC`）定死，两处各写一套必然对不上。
 *
 * 版本表的 key 是**全部**消息（含不在当前路径上的分支），所以「别的版本仍是隐藏的」这件事
 * 由 [MessageTree.visiblePath] 负责，这里只做坐标换算，不碰路径。
 */
internal fun branchSwitchesOf(messages: List<MessageEntity>): Map<String, BranchSwitch> {
    val tree = messageTreeOf(messages)
    val versions = tree.versions()
    if (versions.isEmpty()) return emptyMap()
    val out = HashMap<String, BranchSwitch>(versions.size)
    tree.messages.forEach { message ->
        val v = versions[message.id] ?: return@forEach
        out[message.id] = BranchSwitch(
            parentId = message.parentId,
            messageId = message.id,
            index = v.index,
            count = v.count,
            // 越界取到 null 正好就是「到头了」——不另设禁用条件，避免与版本表算出两套结论
            previousId = v.ids.getOrNull(v.index - 1),
            nextId = v.ids.getOrNull(v.index + 1),
        )
    }
    return out
}

// ---------- 根切换：多根会话第一条提问下面那一行 `‹ n / m ›` ----------

/**
 * 根切换状态：根列表 + 当前根下标 → 与版本切换同一个数据类（[BranchSwitch]）。
 *
 * 为什么复用：根切换器与版本切换器是**同一个组件**的两种用法（计数文案也一样是
 * 「第 N 条消息（共 M 条）」），所以这里只把「父节点 + 兄弟版本」换成「根列表 + 当前根」，
 * 视觉与无障碍都交给 [BranchSwitcher]，不再造第二套。
 *
 * 与版本切换的一处结构差别：[BranchSwitch.parentId] 为 null（根没有父节点），
 * 点箭头**不是**改某个节点的 `selectedChildId`，而是换一条从根开始的链
 * （见 `ChatViewModel.selectRoot` / [MessageTree.withRoot]）。
 *
 * 根数 < 2 时返回 null = 整块不渲染（官方单根会话没有这一行）；[rootIndex] 越界时夹回最近一端。
 */
internal fun rootSwitchOf(roots: List<String>, rootIndex: Int): BranchSwitch? {
    if (roots.size < 2) return null
    val index = rootIndex.coerceIn(0, roots.lastIndex)
    return BranchSwitch(
        parentId = null,
        messageId = roots[index],
        index = index,
        count = roots.size,
        previousId = roots.getOrNull(index - 1),
        nextId = roots.getOrNull(index + 1),
    )
}

// ---------- 打开的会话：路径与版本表一起发布（首帧就要有 n / m） ----------

/**
 * 打开会话后界面要用的那一份状态：**当前路径 + 版本表，同一棵树算一次、一起给出**。
 *
 * 为什么必须合成一个对象，而不是「消息一条流、版本表另一条流」：
 *  - 界面渲染的只是当前路径（[MessageTree.visiblePath]），而版本表必须用**整个会话的全部消息**算
 *    （[branchSwitchesOf]）。两件事若各自成为一条状态流，「路径已经到了、版本表还没到」这一帧
 *    在类型上是合法的：页脚拿到 `branches[消息id] == null`，就只剩复制 / 朗读 / 重新生成，
 *    看起来像「这条消息本来就没有版本」。打开会话正是这个窗口最容易踩到的地方
 *    （首帧要读库、建树、排版，中间隔着好几次重组；重新生成等交互会再写一次库，所以一操作就恢复）。
 *  - 合成一个不可变对象后，**能画出消息的那一帧一定带着同一棵树算出来的版本表**：要么两个都在，
 *    要么一条消息都没有。也就不存在「先按当前路径算成 1 / 1、下一帧再纠正」这种错值——
 *    版本表只从全表算，路径从不参与。
 */
internal data class ChatSnapshot(
    /** 界面渲染的对话 = 当前路径（[MessageTree.visiblePath]）。 */
    val messages: List<MessageEntity> = emptyList(),
    /** 版本表，key = 消息 id；由整个会话的全部消息算出（[branchSwitchesOf]）。 */
    val branches: Map<String, BranchSwitch> = emptyMap(),
    /** 当前路径末端；空会话为 null。 */
    val leafId: String? = null,
    /**
     * 多根会话的根列表（消息 id，稳定顺序：`ordinal ASC, createdAt ASC, id ASC`，与消息同源）。
     *
     * 根数 < 2 时 [rootSwitch] 为 null：界面据此**不渲染**根切换器（官方单根会话没有这一行），
     * 列表本身仍如实给出（1 条根 = 它自己）；空会话才是空列表。
     * 列表顺序就是界面上 `n / m` 的 n：旧根在前、最新根在后，与官方「切到旧根是 1/2」一致。
     */
    val roots: List<String> = emptyList(),
    /** 当前显示的是 [roots] 里的第几个（0 基）；没有根时为 0。 */
    val rootIndex: Int = 0,
) {
    /** 根切换状态；根数 < 2 时为 null = 整块不渲染。 */
    val rootSwitch: BranchSwitch? get() = rootSwitchOf(roots, rootIndex)
}

/**
 * 一棵树 → 一份界面状态（纯函数，单测直接断言「首帧就带着全量兄弟信息」）。
 *
 * 路径与版本表读的是**同一个** [MessageTree.messages]，因此不可能来自两棵不同的树，
 * 也不可能退化成「只用当前路径算版本表」——那样每条消息都只剩自己一个版本，
 * 切换器整块不渲染（见 `BranchSwitcherTest` 里那两条用例）。
 *
 * [rootOverride] 是「切根」的内存覆盖（官方切根不落库，见 [MessageTree.withRoot]）：
 * 非空且真的是本会话的根时，路径改为「从该根沿 `selectedChildId` 向下」的单链；
 * 指向不存在的根时被忽略、回到默认链（不许崩、也不许给出空对话）。
 */
internal fun chatSnapshotOf(tree: MessageTree, rootOverride: String? = null): ChatSnapshot {
    val shown = tree.withRoot(rootOverride)
    val path = shown.visiblePath()
    val roots = shown.messages.filter { it.parentId == null }.map { it.id }
    // 当前根由显示出来的那条链自己决定（不靠覆盖值）：覆盖被忽略时也能报对下标
    val currentRoot = path.firstOrNull()?.takeIf { it.parentId == null }?.id
    return ChatSnapshot(
        messages = path,
        branches = branchSwitchesOf(shown.messages),
        leafId = path.lastOrNull()?.id,
        roots = roots,
        rootIndex = roots.indexOf(currentRoot).coerceAtLeast(0),
    )
}

// ---------- 修改提问＝建立分支 ----------

/**
 * 「修改提问」的计划：**旧分支一个字都不动**，新提问挂在**被改那条的父节点**底下，
 * 成为它的兄弟分支，并成为当前选中的那条（父的 `selectedChildId` 指向新提问）；
 * 父节点为 null 时新提问直接成为第二个根（见下）。
 *
 * 依据三处：
 *  1. 入口与文案（设计约定）：「编辑并新建分支」，与「修改」是两条分支，条件看这条有没有回答；
 *  2. 数据结构语义（设计约定，`appendBranch`）：新节点挂到 parentId 下、
 *     父节点改选新节点，其余节点原样保留（与开源 chat-demo 网页端行为一致）；
 *  3. 网页端把「改过的提问」与「重发」当作同一套机制（同父下的 USER 兄弟 11 处）。
 *
 * 被改的是当前根的第一条提问（`parentId == null`）时，新提问成为**新的根**：
 * 父节点保持 null，旧根整棵原样保留；新根按最新写入拿到最大的 ordinal，默认按规则 R 显示
 * （见 [MessageTree.fromMessages]）。多根会话第一条提问下方有根切换器（[rootSwitchOf]），
 * 用户可以切回旧根；切根只改内存覆盖，不写库（见 `ChatViewModel.selectRoot`）。
 *
 * [history] 截到父节点为止：被改的那条提问**与它下面的回答都不进上下文**，
 * 否则模型会读到自己正在被改写的那一版。
 */
internal fun planEdit(
    messages: List<MessageEntity>,
    editedId: String,
    userMessage: MessageEntity,
    assistantMessage: MessageEntity,
): TurnPlan? = planEdit(messageTreeOf(messages), editedId, userMessage, assistantMessage)

/** 修改提问的计划；路径直接取自 [tree] 的当前可见路径（含切根覆盖 / 显式叶子）。 */
internal fun planEdit(
    tree: MessageTree,
    editedId: String,
    userMessage: MessageEntity,
    assistantMessage: MessageEntity,
): TurnPlan? {
    val path = tree.visiblePath()
    val index = path.indexOfFirst { it.id == editedId && it.role == "user" }
    if (index < 0) return null
    val parentId = path[index].parentId
    return TurnPlan(
        parentId = parentId,
        newMessages = listOf(
            userMessage.copy(parentId = parentId),
            assistantMessage.copy(parentId = userMessage.id),
        ),
        history = path.subList(0, index) + userMessage,
    )
}

// ---------- 折叠门限（纯函数，界面只读结论） ----------

/**
 * 长提问折叠门限：正文超过 240 字、或超过 6 行就折（项目约定的取值，
 * 对应「展开/收起」条、气泡底部渐变遮罩、末段内容三块（设计约定）；
 * 两态文案为「展开」/「收起」。
 * 门限取 240 字 / 6 行（项目约定）。
 */
internal const val QUESTION_FOLD_CHARS = 240
internal const val QUESTION_FOLD_LINES = 6

/**
 * 代码块折叠门限：超过 15 行就折。
 *
 * 取值按项目约定（「代码块超 15 行折叠，流式中不折叠」）。
 * 代码块的头部动作只有「复制」与「全屏/保存」，15 行门限按项目约定取（设计约定）。
 */
internal const val CODE_FOLD_LINES = 15

/** 正文是否该折（**或**的关系：长了折，行数多了也折）。 */
internal fun shouldFoldQuestion(text: String): Boolean =
    text.length > QUESTION_FOLD_CHARS || lineCount(text) > QUESTION_FOLD_LINES

/** 代码块是否该折。 */
internal fun shouldFoldCode(code: String): Boolean = lineCount(code) > CODE_FOLD_LINES

/** 折叠态下要显示的那几行（保留换行，尾部不带空行）。 */
internal fun foldCodeHead(code: String, limit: Int = CODE_FOLD_LINES): String {
    if (lineCount(code) <= limit) return code
    var seen = 0
    var end = code.length
    for (i in code.indices) {
        if (code[i] == '\n') {
            seen++
            if (seen == limit) {
                end = i
                break
            }
        }
    }
    return code.substring(0, end)
}

private fun lineCount(text: String): Int {
    if (text.isEmpty()) return 0
    var lines = 1
    for (c in text) if (c == '\n') lines++
    return lines
}
