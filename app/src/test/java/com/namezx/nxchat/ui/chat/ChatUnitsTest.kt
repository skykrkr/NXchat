package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.archive.ToolRead
import com.namezx.nxchat.data.archive.ToolRound
import com.namezx.nxchat.data.archive.ToolSummary
import com.namezx.nxchat.data.archive.ToolTrace
import com.namezx.nxchat.data.archive.searchSummaryOf
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.data.db.encodeThinkingParts
import com.namezx.nxchat.net.SearchHit
import com.namezx.nxchat.net.ToolBlock

/**
 * 测什么：消息长按菜单需要的那部分「单元切分」事实，外加思考分段（多步思考一步一个点）。
 *
 * 为什么值得测：菜单的两条硬要求都落在切分结果上——
 *  1. 「复制」必须复**整条**正文，所以每个 Block 都得带上整条消息的 bodyText（只带本段就错了）；
 *  2. 「重新生成」只对助手消息开放，用户消息根本不该有操作栏单元（也就没有回调可用）。
 * 这两条在界面上只能靠肉眼点，写成断言就能被机器判。
 *
 * 思考分段同理：段数与段首位置只有画出来才看得见，但「3 段是不是 3 个点」不该靠截图肉眼数；
 * 而且历史消息必须降级成 1 段（库里只有整串），这条错了会在老对话上凭空多画点。
 */
class ChatUnitsTest {

    private fun message(
        id: String,
        role: String,
        text: String,
        ordinal: Long = 0,
    ) = MessageEntity(
        id = id,
        sessionId = "s1",
        role = role,
        text = text,
        createdAt = 1_000L + ordinal,
        status = MessageStatus.FINISHED,
        ordinal = ordinal,
    )

    @Test
    fun `正文块带上整条消息的正文供复制`() {
        val body = "第一段\n\n第二段"
        val units = buildChatUnits(listOf(message("a1", "assistant", body)), live = null, busy = false)
        val blocks = units.filterIsInstance<ChatUnit.Block>()

        // 两段正文 → 两个块，每块都要能拿到整条正文
        assertEquals(2, blocks.size)
        assertTrue(blocks.all { it.bodyText == body })
    }

    @Test
    fun `用户消息没有操作栏单元`() {
        val units = buildChatUnits(listOf(message("u1", "user", "你好")), live = null, busy = false)

        assertEquals(1, units.size)
        assertTrue(units.single() is ChatUnit.User)
        // 没有 Actions 就没有「重新生成」入口：用户消息的长按菜单只能是复制 / 选取文字
        assertTrue(units.none { it is ChatUnit.Actions })
    }

    /**
     * 停止且正文为空：当前分支最后一条回答**必须**有页脚。
     *
     * 缺陷现场：点停止时这一轮一个字都没吐出来，老的判据（正文非空 或 有 error）不成立，
     * 页脚整行不产出，界面上一个入口都不剩——没有复制、没有页脚、没有重来。
     * 官方页面按状态挂页脚、不看正文长度（设计约定），所以这里也不能看。
     */
    @Test
    fun `停止且正文为空时最后一条回答仍有页脚`() {
        val units = buildChatUnits(
            listOf(message("u1", "user", "问题", 0), message("a1", "assistant", "", 1)),
            live = null,
            busy = false,
        )
        val actions = units.filterIsInstance<ChatUnit.Actions>()

        assertEquals(1, actions.size)
        assertEquals("a1", actions.single().m.id)
        assertEquals("", actions.single().text)
        // 没有在生成：页脚要能点（重新生成那颗按钮不能被禁用）
        assertTrue(!actions.single().streaming)
    }

    /**
     * 中间那条空正文的回答**不许**出页脚。
     *
     * 宽松口子只开给当前分支末端（停止且没吐字的那一轮）；中间的空回答没有正文、没有错误提示，
     * 维持不出页脚。重发哪一条由 `ChatViewModel.regenerate` 的 targetId 决定，与这里无关。
     */
    @Test
    fun `中间那条正文为空时不出页脚`() {
        val units = buildChatUnits(
            listOf(
                message("u1", "user", "第一问", 0),
                message("a1", "assistant", "", 1),
                message("u2", "user", "第二问", 2),
            ),
            live = null,
            busy = false,
        )

        assertTrue(units.none { it is ChatUnit.Actions })
    }

    @Test
    fun `助手消息的流式正文也进 bodyText`() {
        val live = LiveStream(messageId = "a2", thinking = "", text = "流式中的正文")
        val units = buildChatUnits(
            listOf(message("u2", "user", "问题", 0), message("a2", "assistant", "", 1)),
            live = live,
            busy = true,
        )
        val blocks = units.filterIsInstance<ChatUnit.Block>()

        assertEquals(1, blocks.size)
        // 流式期间正文只存在 LiveStream，库里还是空的；菜单复制必须拿实时正文
        assertEquals("流式中的正文", blocks.single().bodyText)
    }

    /**
     * 累积层按内容块分段：同一块的增量并进同一段，不同块另起一段，整串仍是顺序拼接。
     * 这是「一步一个点」的数据前提——分段丢了，渲染层就只能画一个点。
     */
    @Test
    fun `同块的增量并成一段_异块另起一段`() {
        val acc = ThinkingBlocks()
        acc.accept(0, "先查")
        acc.accept(0, "资料")
        acc.accept(1, "再核对")

        assertEquals("先查资料再核对", acc.whole)
        assertEquals(listOf("先查资料", "再核对"), acc.parts)
    }

    /**
     * 三段思考 → 三个段首。
     * 段首下标按整串算（「先查资料」4 字 + 「再核对」3 字 → 第三段从 7 开始），
     * 界面一段画一个点，所以三个段首就是三个点的位置。
     */
    @Test
    fun `三段思考画三个点且段首位置正确`() {
        val acc = ThinkingBlocks()
        acc.accept(0, "先查资料")
        acc.accept(1, "再核对")
        acc.accept(2, "最后下结论")
        val live = LiveStream(
            messageId = "a3",
            thinking = acc.whole,
            thinkingSegments = acc.parts,
            text = "",
        )
        val think = buildChatUnits(
            listOf(message("u3", "user", "问题", 0), message("a3", "assistant", "", 1)),
            live = live,
            busy = true,
        ).filterIsInstance<ChatUnit.Think>().single()

        // 整串不变：落盘、上下文、复制读的都还是这一串
        assertEquals("先查资料再核对最后下结论", think.text)
        assertEquals(listOf(0, 4, 7), think.segments.map { it.start })
        assertEquals(listOf("先查资料", "再核对", "最后下结论"), think.segments.map { it.text })
    }

    /**
     * 历史消息（重开会话）**没有**分段边界：只能降级成一段。
     * 谁会走到这里：升级前写下的老消息（`thinkingParts` 是 NULL）、以及本来就只有一段的回答。
     * 恢复不出片段边界就降级——宁可少画一个点，也不按空行猜着画。
     */
    @Test
    fun `历史消息拿不到分段时降级成一段`() {
        val history = MessageEntity(
            id = "a4",
            sessionId = "s1",
            role = "assistant",
            text = "历史回答",
            thinking = "库里只有这一整串思考",
            createdAt = 1_000L,
            status = MessageStatus.FINISHED,
            ordinal = 0,
        )
        val think = buildChatUnits(listOf(history), live = null, busy = false)
            .filterIsInstance<ChatUnit.Think>()
            .single()

        assertEquals(1, think.segments.size)
        assertEquals(0, think.segments.single().start)
        assertEquals("库里只有这一整串思考", think.segments.single().text)
    }

    /**
     * 历史消息**带了**分段边界：重开会话后仍是一段一个分步点。
     *
     * 这是分段落库要解决的正题——以前分段只活在流式状态里，落库只剩整串，
     * 回答一写完再点开思考就变成一段。现在边界（段长 + 块号）跟着正文一起落库，
     * 读回来的段首与块号必须与流式期间算出来的一模一样，否则搜索行会插错位置。
     */
    @Test
    fun `历史消息存了边界时按段画出多个点`() {
        val whole = "先查资料再核对最后下结论"
        val parts = listOf("先查资料", "再核对", "最后下结论")
        val blocks = listOf(0, 2, 4)
        val history = MessageEntity(
            id = "a5",
            sessionId = "s1",
            role = "assistant",
            text = "回答",
            thinking = whole,
            thinkingParts = encodeThinkingParts(whole, parts, blocks),
            createdAt = 1_000L,
            status = MessageStatus.FINISHED,
            ordinal = 0,
        )
        val think = buildChatUnits(listOf(history), live = null, busy = false)
            .filterIsInstance<ChatUnit.Think>()
            .single()

        assertEquals(parts, think.segments.map { it.text })
        assertEquals(listOf(0, 4, 7), think.segments.map { it.start })
        // 块号也读回来了：搜索行 / 浏览行才能按块序插在对应的两段之间
        assertEquals(blocks, think.segments.map { it.block })
    }

    /** 有序号的槽位排成一行便于断言的字符串：T=思考段落、S=搜索行、B=浏览行。 */
    private fun describe(slots: List<ThinkSlot>): List<String> = slots.map { slot ->
        when (slot) {
            is ThinkSlot.Text -> "T${slot.block}:${slot.segment.text}"
            is ThinkSlot.Search -> "S${slot.block}"
            is ThinkSlot.Browse -> "B${slot.block}"
        }
    }

    private fun searchRound(block: Int, hits: Int = 36) =
        ToolRound(hasSearch = true, hitCount = hits, searchBlock = block)

    private fun browseRound(searchBlock: Int, browseBlock: Int, pages: Int = 8) =
        ToolRound(
            hasSearch = true,
            hitCount = 36,
            searchBlock = searchBlock,
            pageCount = pages,
            pages = List(pages) { ToolRead("https://example.com/$it", "页面 $it") },
            browseBlock = browseBlock,
        )

    /**
     * 交错：思考段落与搜索行 / 浏览行按 content_block 序号升序混排。
     * 这就是对照图里的「思考段落 → 搜索轮1 → 思考段落 → 浏览行 → 搜索轮2」。
     */
    @Test
    fun `思考段落与搜索浏览行按块号交错`() {
        val segments = thinkSegments("先想后想", listOf("先想", "后想"), listOf(0, 2))
        val slots = thinkSlots(
            segments,
            listOf(searchRound(1), browseRound(searchBlock = 4, browseBlock = 3)),
        )

        assertEquals(listOf("T0:先想", "S1", "T2:后想", "B3", "S4"), describe(slots))
    }

    /**
     * 任一行没有块号（模拟流、历史消息）时整列退回出现顺序：
     * 思考段落在前、工具行按到达顺序在后。确定性优先，不许按半份块号排出忽前忽后的顺序。
     */
    @Test
    fun `块号缺失时退回出现顺序`() {
        val segments = thinkSegments("先想后想", listOf("先想", "后想"), null)
        // 第二轮只有浏览（没有搜索），正好一行 S + 一行 B
        val slots = thinkSlots(
            segments,
            listOf(
                searchRound(-1),
                ToolRound(pageCount = 8, pages = List(8) { ToolRead("https://example.com/$it", "页面 $it") }),
            ),
        )

        assertEquals(listOf("T-1:先想", "T-1:后想", "S-1", "B-1"), describe(slots))
    }

    /** 思考正文与搜索行都在同一个 Think 单元里：折叠整组时它们一起隐藏。 */
    @Test
    fun `思考单元同时带着思考段落与搜索行`() {
        val summary = ToolSummary(
            queries = listOf("问题"),
            hitCount = 2,
            hits = emptyList(),
            searching = false,
            failed = false,
            readCount = 0,
            reads = emptyList(),
            rounds = listOf(searchRound(1, hits = 2)),
        )
        val live = LiveStream(
            messageId = "a5",
            thinking = "先想后想",
            thinkingSegments = listOf("先想", "后想"),
            thinkingBlocks = listOf(0, 2),
            text = "",
            search = summary,
        )
        val think = buildChatUnits(
            listOf(message("u5", "user", "问题", 0), message("a5", "assistant", "", 1)),
            live = live,
            busy = true,
        ).filterIsInstance<ChatUnit.Think>().single()

        assertEquals(listOf("T0:先想", "S1", "T2:后想"), describe(think.slots))
        // 整串不变：落盘、上下文、复制读的还是这一串
        assertEquals("先想后想", think.text)
    }

    /** 只有最后一段思考还在逐字淡入；前面几段已经完成，不该跟着闪。 */
    @Test
    fun `只有最后一段思考在淡入`() {
        assertTrue(!thinkTextLive(streaming = true, textIndex = 0, textCount = 2))
        assertTrue(thinkTextLive(streaming = true, textIndex = 1, textCount = 2))
        assertTrue(!thinkTextLive(streaming = false, textIndex = 1, textCount = 2))
        assertTrue(!thinkTextLive(streaming = true, textIndex = 0, textCount = 0))
    }

    /**
     * 端到端（数据层 → 渲染层的行序）：一段真实的「边想边搜」SSE 块序
     * 0 思考 → 1 搜索 → 2 思考 → 3 打开页面 → 4 思考 → 5 再搜 → 6 思考，
     * 累积成片段后，界面上的行必须按块号升序交错，且第二轮搜索不并进第一轮。
     */
    @Test
    fun `多轮搜索的行序跟随 SSE 块号`() {
        val trace = ToolTrace()
        fun search(id: String, query: String, block: Int) {
            trace.accept(
                ToolBlock.Call(id, "deepseek_web_search", "search", "search", queries = listOf(query)),
                block,
            )
            trace.accept(
                ToolBlock.SearchOutcome(id, "search", hits = listOf(SearchHit("标题 $query", "https://$id.example.com/1"))),
                block,
            )
        }
        search("s1", "第一轮", 1)
        trace.accept(
            ToolBlock.Call("op1", "deepseek_web_search", "deep_search", "open_page", url = "https://nvidianews.nvidia.com/1"),
            3,
        )
        trace.accept(
            ToolBlock.ReadOutcome(
                toolUseId = "op1", kind = "deep_search",
                url = "https://nvidianews.nvidia.com/1", title = "英伟达发布财报",
            ),
            3,
        )
        search("s2", "第二轮", 5)

        val summary = trace.summary()!!
        val segments = thinkSegments("第一段思考第二段思考第三段思考", listOf("第一段思考", "第二段思考", "第三段思考"), listOf(0, 2, 6))
        val slots = thinkSlots(segments, toolRounds(summary))

        assertEquals(
            listOf("T0:第一段思考", "S1", "T2:第二段思考", "B3", "S5", "T6:第三段思考"),
            describe(slots),
        )
        // 两轮搜索没有合并
        assertEquals(2, toolRounds(summary).count { it.showSearchRow })
    }

    /** 文案：单条与多条、失败、搜索中各有各的说法。 */
    @Test
    fun `搜索行与浏览行文案`() {
        assertEquals("找到 36 个网页", searchRowText(searchRound(1, hits = 36)))
        assertEquals("找到 1 个网页", searchRowText(searchRound(1, hits = 1)))
        assertEquals("没有找到合适的内容", searchRowText(ToolRound(hasSearch = true, hitCount = 0)))
        assertEquals("联网搜索暂不可用", searchRowText(ToolRound(hasSearch = true, failed = true)))
        assertEquals("正在搜索 今天的新闻", searchRowText(ToolRound(hasSearch = true, searching = true, queries = listOf("今天的新闻"))))
        assertEquals("搜索中...", searchRowText(ToolRound(hasSearch = true, searching = true)))

        assertEquals("浏览了 8 个页面", browseRowText(browseRound(1, 3)))
        assertEquals("浏览了 1 个页面", browseRowText(browseRound(1, 3, pages = 1)))
        assertEquals("浏览页面失败", browseRowText(ToolRound(browseFailed = true)))
        // 还没打开任何页面：「正在浏览网页」
        assertEquals("正在浏览网页", browseRowText(ToolRound(browsing = true)))
    }

    /**
     * 读链接三种状态的整条链路（数据层 → 文案）：调用到了还没结果 → 失败 → 成功。
     * 每一档都必须有话说，而且成功后是「浏览了 1 个页面」而不是继续「正在浏览网页」。
     */
    @Test
    fun `读链接从正在浏览到失败到完成的文案`() {
        val trace = ToolTrace()
        trace.accept(
            ToolBlock.Call("rl1", "deepseek_read_url", "read_link", "read_link", url = "https://example.com/p"),
            index = 0,
        )
        // 1) 调用已到、结果未到：WIP 中间态
        assertEquals("正在浏览网页", browseRowText(trace.summary()!!.rounds.single()))

        // 2) 结果回来说读不了：失败态（以前这一档界面无声）
        trace.accept(ToolBlock.ReadOutcome("rl1", "read_link", error = "url_not_accessible"), index = 0)
        assertEquals("浏览页面失败", browseRowText(trace.summary()!!.rounds.single()))
        // 失败也穿过落库：重开会话仍然看得到这一行
        assertEquals("浏览页面失败", browseRowText(searchSummaryOf(trace.searchJson())!!.rounds.single()))
    }

    /** 成功路径：同一轮从「正在浏览网页」原地换成「浏览了 1 个页面」，行数不变。 */
    @Test
    fun `浏览完成后同一行换成完成文案`() {
        val trace = ToolTrace()
        trace.accept(
            ToolBlock.Call("rl1", "deepseek_read_url", "read_link", "read_link", url = "https://example.com/p"),
            index = 0,
        )
        assertEquals(1, toolRounds(trace.summary()).size)

        trace.accept(
            ToolBlock.ReadOutcome(
                toolUseId = "rl1", kind = "read_link",
                url = "https://example.com/p", title = "页面标题", signature = "sig",
            ),
            index = 0,
        )
        val rounds = toolRounds(trace.summary())
        assertEquals(1, rounds.size)
        assertEquals("浏览了 1 个页面", browseRowText(rounds.single()))
    }

    /**
     * 旧归档包（早期导出没有 status 字段）：导入后仍然画成「浏览了 N 个页面」，不崩。
     * 这条防的是「新加的 status 变成必填」——那会让所有旧包在导入时整条片段作废。
     */
    @Test
    fun `旧归档包缺status的读链接仍显示完成文案`() {
        val legacy = """
            [{"type":"READ_LINK","results":[{"signature":"sig","url":"https://example.com/p","title":"旧页面"}]}]
        """.trimIndent()
        val rounds = toolRounds(searchSummaryOf(legacy))
        assertEquals(1, rounds.size)
        assertTrue(rounds.single().showBrowseRow)
        assertEquals("浏览了 1 个页面", browseRowText(rounds.single()))
    }
}
