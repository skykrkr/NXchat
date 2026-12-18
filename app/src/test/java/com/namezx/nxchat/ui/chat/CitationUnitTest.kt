package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.archive.ToolTrace
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.markdown.MdBlock
import com.namezx.nxchat.net.SearchHit
import com.namezx.nxchat.net.ToolBlock
import com.namezx.nxchat.ui.components.mdInline

/**
 * 测什么：一条回答的「来源表」怎么挂到界面单元上（接线面）。
 *
 * 四件事只有在这里能判：
 *  1. 正文块都带着**本条消息**的来源表（少带一个块，那一块里的角标就全丢了）；
 *  2. 「引用 N」这一项的 N 等于来源条数、位置在正文之后、页脚之前；
 *  3. 没有来源的回答（普通回答）既不产出「引用 N」，正文角标也整段不画；
 *  4. 导入来的历史回答**一律不产出**「引用 N」——与官方保持一致，判据是 `archiveId` 非空。
 *
 * 数据走的是真实那条路：搜索片段 → `searchJson`（库里那一列）→ `searchSummaryOf` → 来源表，
 * 而不是在测试里手搓一个 ToolSummary——手搓会漏掉反序列化那一步。
 */
class CitationUnitTest {

    private fun message(
        id: String,
        role: String,
        text: String,
        searchJson: String? = null,
        ordinal: Long = 0,
        archiveId: Long? = null,
    ) = MessageEntity(
        id = id,
        sessionId = "s1",
        role = role,
        text = text,
        createdAt = 1_000L + ordinal,
        status = MessageStatus.FINISHED,
        searchJson = searchJson,
        ordinal = ordinal,
        archiveId = archiveId,
    )

    /** 一轮搜索的落库 JSON：与真实流式路径同一个累积器，落盘格式不会跑偏。 */
    private fun searchJson(vararg hits: Pair<String, String>): String {
        val trace = ToolTrace()
        trace.accept(
            ToolBlock.Call("t1", "deepseek_web_search", "search", "search", queries = listOf("问题")),
            1,
        )
        trace.accept(
            ToolBlock.SearchOutcome("t1", "search", hits = hits.map { SearchHit(title = it.first, url = it.second) }),
            1,
        )
        return trace.finalizeForStore()!!
    }

    @Test
    fun `有来源时正文块带着来源表并产出引用入口`() {
        val json = searchJson("第一条" to "https://a.test/1", "第二条" to "https://b.test/2")
        val units = buildChatUnits(
            listOf(message("u1", "user", "问题"), message("a1", "assistant", "答案[citation:1][citation:2]", json, 1)),
            live = null,
            busy = false,
        )

        val blocks = units.filterIsInstance<ChatUnit.Block>()
        assertTrue(blocks.isNotEmpty())
        // 每个正文块都要带整张表：少带一块，那一块里的角标就没了
        assertTrue(blocks.all { it.citations.map { s -> s.url } == listOf("https://a.test/1", "https://b.test/2") })

        val entry = units.filterIsInstance<ChatUnit.Citation>().single()
        assertEquals("a1", entry.m.id)
        assertEquals(2, entry.sources.size)
        assertEquals("引用 2", citationEntryLabel(entry.sources.size))

        // 位置：正文之后、页脚之前
        val lastBlock = units.indexOfLast { it is ChatUnit.Block }
        val citeAt = units.indexOf(entry)
        val actionsAt = units.indexOfFirst { it is ChatUnit.Actions }
        assertTrue(citeAt > lastBlock)
        assertTrue(actionsAt > citeAt)
    }

    /** 普通回答（没联网搜索）：不产出「引用 N」，正文块也没有来源表。 */
    @Test
    fun `没有搜索的回答不出引用入口`() {
        val units = buildChatUnits(
            listOf(message("u1", "user", "问题"), message("a1", "assistant", "答案", null, 1)),
            live = null,
            busy = false,
        )

        assertTrue(units.none { it is ChatUnit.Citation })
        assertTrue(units.filterIsInstance<ChatUnit.Block>().all { it.citations.isEmpty() })
    }

    /** 导入的历史回答：正文里有角标、库里却没有工具记录——不崩、不出入口、也没画出源码。 */
    @Test
    fun `导入的历史回答没有工具记录时角标不画`() {
        val units = buildChatUnits(
            listOf(message("u1", "user", "问题"), message("a1", "assistant", "答案是四十二[citation:3]。", null, 1)),
            live = null,
            busy = false,
        )

        assertTrue(units.none { it is ChatUnit.Citation })
        val block = units.filterIsInstance<ChatUnit.Block>().single()
        assertTrue(block.citations.isEmpty())
        val paragraph = block.block as MdBlock.Paragraph
        assertEquals("答案是四十二。", mdInline(paragraph.text, block.citations).text)
    }

    /**
     * 导入的历史回答**即使能还原出来源表**也不出「引用 N」：与官方保持一致——
     * 历史回答只有正文与页脚，没有这个入口。判据是 `archiveId` 非空（导入时写入原编号）。
     *
     * 但正文角标不跟着这条判据走：来源表照样挂在正文块上、序号照样能对上。
     * 导入数据里本来就没有 `[citation:N]` 标记，这条断言只是把「角标规则没有被一起收窄」钉住。
     */
    @Test
    fun `导入的历史回答即使有来源也不出引用入口`() {
        val json = searchJson("第一条" to "https://a.test/1", "第二条" to "https://b.test/2")
        val units = buildChatUnits(
            listOf(
                message("u1", "user", "问题"),
                message("a1", "assistant", "答案[citation:1]", json, 1, archiveId = 2),
            ),
            live = null,
            busy = false,
        )

        assertTrue(units.none { it is ChatUnit.Citation })
        // 正文角标不受影响：来源表还在，序号还能对上
        val block = units.filterIsInstance<ChatUnit.Block>().single()
        assertEquals(listOf("https://a.test/1", "https://b.test/2"), block.citations.map { it.url })
    }

    /** 本机生成的回答（`archiveId` 为 null）有来源时照旧产出：判据只挡导入消息。 */
    @Test
    fun `本机生成的回答有来源时照旧出引用入口`() {
        val json = searchJson("第一条" to "https://a.test/1")
        val units = buildChatUnits(
            listOf(
                message("u1", "user", "问题"),
                message("a1", "assistant", "答案[citation:1]", json, 1, archiveId = null),
            ),
            live = null,
            busy = false,
        )

        val entry = units.filterIsInstance<ChatUnit.Citation>().single()
        assertEquals("a1", entry.m.id)
        assertEquals(listOf("https://a.test/1"), entry.sources.map { it.url })
    }

    /** 本机生成的回答但没搜过：同样不产出（这一条挡的是「空表」而不是导入）。 */
    @Test
    fun `本机生成的回答没有来源时不出引用入口`() {
        val units = buildChatUnits(
            listOf(
                message("u1", "user", "问题"),
                message("a1", "assistant", "答案", null, 1, archiveId = null),
            ),
            live = null,
            busy = false,
        )

        assertTrue(units.none { it is ChatUnit.Citation })
    }

    /** 同一会话里两条回答各搜各的：来源表不许串号（串了就点到别人的来源）。 */
    @Test
    fun `两条回答各自的来源表互不串号`() {
        val first = searchJson("A" to "https://a.test/1")
        val second = searchJson("B" to "https://b.test/2", "C" to "https://c.test/3")
        val units = buildChatUnits(
            listOf(
                message("u1", "user", "第一问"),
                message("a1", "assistant", "答一[citation:1]", first, 1),
                message("u2", "user", "第二问", ordinal = 2),
                message("a2", "assistant", "答二[citation:2]", second, 3),
            ),
            live = null,
            busy = false,
        )

        val cites = units.filterIsInstance<ChatUnit.Citation>()
        assertEquals(listOf("a1", "a2"), cites.map { it.m.id })
        assertEquals(listOf("https://a.test/1"), cites[0].sources.map { it.url })
        assertEquals(listOf("https://b.test/2", "https://c.test/3"), cites[1].sources.map { it.url })
        // 第二问的 bodyText/角标按它自己的表算：`[citation:2]` 是 c.test，不是 a.test
        val blockA2 = units.filterIsInstance<ChatUnit.Block>().last()
        assertEquals("https://c.test/3", citationSourceAt(blockA2.citations, 2)?.url)
        val paragraph = blockA2.block as MdBlock.Paragraph
        assertEquals("答二\u20092\u2009", mdInline(paragraph.text, blockA2.citations).text)
    }
}
