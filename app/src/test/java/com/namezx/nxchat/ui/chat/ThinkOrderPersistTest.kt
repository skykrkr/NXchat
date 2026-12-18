package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.archive.ArchiveFragment
import com.namezx.nxchat.data.archive.ThinkFragment
import com.namezx.nxchat.data.archive.ToolOpenFragment
import com.namezx.nxchat.data.archive.ToolSearchFragment
import com.namezx.nxchat.data.archive.ToolTrace
import com.namezx.nxchat.data.archive.archiveJson
import com.namezx.nxchat.data.archive.buildFragments
import com.namezx.nxchat.data.archive.decodeStoredFragments
import com.namezx.nxchat.data.archive.decodeStoredTools
import com.namezx.nxchat.data.archive.encodeFragments
import com.namezx.nxchat.data.archive.searchSummaryOf
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.net.SearchHit
import com.namezx.nxchat.net.ToolBlock

/**
 * 测什么：本机 searchJson 落库时带上的工具内容块序号，读回后思考段与搜索/浏览行能否按块序交错。
 *
 * 流式期界面读内存里的块号，成品/重开后读库里解码出来的摘要；两条路排出来的行序必须一致。
 */
class ThinkOrderPersistTest {

    private fun searchCall(id: String, query: String) = ToolBlock.Call(
        id = id,
        name = "deepseek_web_search",
        kind = "search",
        action = "search",
        queries = listOf(query),
    )

    private fun openCall(id: String, url: String) = ToolBlock.Call(
        id = id,
        name = "deepseek_web_search",
        kind = "deep_search",
        action = "open_page",
        url = url,
    )

    /** 搜索调用块 1 / 结果块 2，打开页面调用块 5 / 结果块 6；一轮里一行搜索、一行浏览。 */
    private fun traceWithSearchAndBrowse(): ToolTrace = ToolTrace().apply {
        accept(searchCall("s1", "示例市天气"), index = 1)
        accept(
            ToolBlock.SearchOutcome("s1", "search", hits = listOf(SearchHit("天气", "https://a.example.com/1"))),
            index = 2,
        )
        accept(openCall("op1", "https://a.example.com/1"), index = 5)
        accept(
            ToolBlock.ReadOutcome(
                toolUseId = "op1",
                kind = "deep_search",
                url = "https://a.example.com/1",
                title = "页面一",
            ),
            index = 6,
        )
    }

    private fun describe(slots: List<ThinkSlot>): List<String> = slots.map { slot ->
        when (slot) {
            is ThinkSlot.Text -> "T${slot.block}:${slot.segment.text}"
            is ThinkSlot.Search -> "S${slot.block}"
            is ThinkSlot.Browse -> "B${slot.block}"
        }
    }

    private fun segments() = thinkSegments(
        "段一段二段三",
        listOf("段一", "段二", "段三"),
        listOf(0, 3, 12),
    )

    /** 落库 → 读回：搜索块号取调用块 1，浏览块号取第一个打开块 5，与流式期完全一致。 */
    @Test
    fun `块号随searchJson落库并读回_与流式期一致`() {
        val trace = traceWithSearchAndBrowse()
        val live = trace.summary()!!.rounds
        val json = trace.searchJson()!!

        // 落库形状是带版本、片段与块号的包装对象
        assertTrue("应为本机包装对象：$json", json.startsWith("{\"v\":1,"))
        assertTrue(json.contains("\"fragments\":"))
        assertTrue(json.contains("\"blocks\":[1,5]"))

        val stored = searchSummaryOf(json)!!.rounds
        assertEquals(1, live.size)
        assertEquals(1, live.single().searchBlock)
        assertEquals(5, live.single().browseBlock)
        assertEquals(live, stored)
        // 既有调用点只取片段仍能工作（导出 buildFragments 走的也是这条）
        assertEquals(2, decodeStoredFragments(json).size)
    }

    /** 收尾路径 finalizeForStore 与流式中途的 searchJson 都带块号（WIP 定稿前后块号不丢）。 */
    @Test
    fun `中途落盘与收尾定稿两条路都带块号`() {
        val trace = ToolTrace().apply {
            accept(searchCall("s1", "示例市天气"), index = 1)
            accept(openCall("op1", "https://a.example.com/1"), index = 5)
        }

        val midway = searchSummaryOf(trace.searchJson()!!)!!.rounds.single()
        assertEquals(1, midway.searchBlock)
        assertEquals(5, midway.browseBlock)
        assertTrue(midway.browsing)

        val finalized = searchSummaryOf(trace.finalizeForStore()!!)!!.rounds.single()
        assertEquals(1, finalized.searchBlock)
        assertEquals(5, finalized.browseBlock)
        assertTrue(!finalized.browsing)
    }

    /** 端到端：思考块 0/3/12 + 工具块 1/5 → 成品界面按块序交错，流式与重开排出来一样。 */
    @Test
    fun `思考段与搜索浏览行按落库块号交错`() {
        val trace = traceWithSearchAndBrowse()
        val rounds = toolRounds(searchSummaryOf(trace.searchJson()!!)!!)
        assertEquals(1, rounds.size)
        assertEquals(1, rounds.single().searchBlock)
        assertEquals(5, rounds.single().browseBlock)

        val slots = thinkSlots(segments(), rounds)
        assertEquals(
            listOf("T0:段一", "S1", "T3:段二", "B5", "T12:段三"),
            describe(slots),
        )
        // 流式路径（live summary）行序不变
        val liveSlots = thinkSlots(segments(), toolRounds(trace.summary()))
        assertEquals(describe(slots), describe(liveSlots))
    }

    /** 旧数据的裸数组仍能解码，块号 -1，整列退回「思考在前、工具行按到达顺序在后」。 */
    @Test
    fun `旧裸数组无块号仍解码并降级排列`() {
        val trace = traceWithSearchAndBrowse()
        val bare = encodeFragments(trace.fragments())!!
        assertTrue("旧形状应为裸数组：$bare", bare.startsWith("["))

        assertEquals(2, decodeStoredFragments(bare).size)
        val stored = decodeStoredTools(bare)
        assertNull(stored.blocks)
        val rounds = toolRounds(searchSummaryOf(bare))
        assertEquals(1, rounds.size)
        assertEquals(-1, rounds.single().searchBlock)
        assertEquals(-1, rounds.single().browseBlock)
        assertEquals(
            listOf("T0:段一", "T3:段二", "T12:段三", "S-1", "B-1"),
            describe(thinkSlots(segments(), rounds)),
        )
    }

    /** 坏块号：长度不符、非数字、负数、JSON 损坏都安全退回 -1（或没有摘要），不崩不越界。 */
    @Test
    fun `坏块号安全退回缺省值`() {
        val trace = traceWithSearchAndBrowse()
        val bare = encodeFragments(trace.fragments())!!
        fun wrapped(blocks: String) = """{"v":1,"fragments":$bare,"blocks":$blocks}"""

        // 长度不符：整份块号作废
        val short = searchSummaryOf(wrapped("[1]"))!!.rounds.single()
        assertEquals(-1, short.searchBlock)
        assertEquals(-1, short.browseBlock)

        // 非数字（字符串 / 小数 / null）：整份块号作废
        listOf("""[1,"5"]""", "[1,5.5]", "[1,null]").forEach { blocks ->
            val round = searchSummaryOf(wrapped(blocks))!!.rounds.single()
            assertEquals("blocks=$blocks", -1, round.searchBlock)
            assertEquals("blocks=$blocks", -1, round.browseBlock)
        }

        // 负数只把那一项当没有块号；只要有一行缺块号，整列仍降级为思考在前
        val negative = searchSummaryOf(wrapped("[1,-5]"))!!.rounds
        assertEquals(1, negative.single().searchBlock)
        assertEquals(-1, negative.single().browseBlock)
        assertEquals(
            listOf("T0:段一", "T3:段二", "T12:段三", "S1", "B-1"),
            describe(thinkSlots(segments(), toolRounds(searchSummaryOf(wrapped("[1,-5]"))))),
        )

        // JSON 损坏 / 未知版本：当作没有，不崩
        assertNull(searchSummaryOf("{不是 JSON"))
        assertEquals(emptyList<Any>(), decodeStoredFragments("{不是 JSON"))
        assertNull(decodeStoredTools("""{"v":99,"fragments":$bare,"blocks":[1,5]}""").blocks)
        assertEquals(emptyList<Any>(), decodeStoredTools("""{"v":99,"fragments":$bare,"blocks":[1,5]}""").fragments)
        // 包装里的片段数少于块号数同样退 -1（不越界）
        val one = archiveJson.encodeToString(ArchiveFragment.serializer(), trace.fragments().first())
        val fewer = searchSummaryOf("""{"v":1,"fragments":[$one],"blocks":[1,5]}""")!!
        assertTrue(fewer.rounds.all { it.searchBlock == -1 && it.browseBlock == -1 })
    }

    /** 导出只写标准工具片段：本机包装字段与块号不进归档（与官方导出同格式）。 */
    @Test
    fun `导出不出现包装字段与块号`() {
        val trace = traceWithSearchAndBrowse()
        val message = MessageEntity(
            id = "a1",
            sessionId = "s1",
            role = "assistant",
            text = "答案",
            thinking = "段一段二段三",
            thinkingParts = "v1|2,2,2|0,3,12",
            createdAt = 1_000L,
            status = MessageStatus.FINISHED,
            searchJson = trace.searchJson(),
        )

        val fragments = buildFragments(message, emptyList()) { null }
        assertEquals(3, fragments.filterIsInstance<ThinkFragment>().size)
        assertEquals(1, fragments.filterIsInstance<ToolSearchFragment>().size)
        assertEquals(1, fragments.filterIsInstance<ToolOpenFragment>().size)
        assertEquals(1, fragments.filterIsInstance<com.namezx.nxchat.data.archive.ResponseFragment>().size)
        assertEquals(6, fragments.size)

        val exported = encodeFragments(fragments.filter { it !is ThinkFragment })!!
        assertTrue("导出是裸数组：$exported", exported.startsWith("["))
        assertTrue("不许出现包装字段：$exported", !exported.contains("\"blocks\""))
        assertTrue("不许出现包装字段：$exported", !exported.contains("\"fragments\""))
        assertTrue("不许出现包装字段：$exported", !exported.contains("\"v\":1"))
    }
}
