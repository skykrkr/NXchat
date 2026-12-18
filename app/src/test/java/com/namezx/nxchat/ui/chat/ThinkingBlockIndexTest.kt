package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test
import com.namezx.nxchat.data.archive.ToolTrace
import com.namezx.nxchat.net.ToolBlock

/**
 * 测什么：服务端 content_block 序号 → 本条消息块号的映射（BlockIndexMap），
 * 以及思考段、工具块两个累积器公用这份映射时的分段结果。
 *
 * 服务端一个 thinking 块内所有增量的 index 不变，块的边界靠 content_block_start/stop 区分；
 * 因此偏移量必须在回复开始时定死，否则每条增量都会拿到新块号、一段思考被拆成一条一行。
 */
class ThinkingBlockIndexTest {

    private fun searchCall(id: String = "t1") = ToolBlock.Call(
        id = id,
        name = "deepseek_web_search",
        kind = "search",
        action = "search",
        queries = listOf("今天天气"),
    )

    @Test
    fun `新回复同一块的细碎增量并成一段_不同块才分段`() {
        val thinking = ThinkingBlocks()
        val map = BlockIndexMap.after(thinking)
        // 服务端同一 thinking 块内 index 恒定，增量逐条到达
        listOf("用户", "发", "来", "测试").forEach { thinking.accept(map.at(0), it) }
        listOf("再核", "对一下").forEach { thinking.accept(map.at(3), it) }

        assertEquals(listOf("用户发来测试", "再核对一下"), thinking.parts)
        assertEquals(listOf(0, 3), thinking.blockIndexes)
        assertEquals("用户发来测试再核对一下", thinking.whole)
        assertEquals("v1|6,5|0,3", thinking.storedParts)
    }

    @Test
    fun `映射偏移在一次回复内固定_不随已收段数增长`() {
        val thinking = ThinkingBlocks()
        val map = BlockIndexMap.after(thinking)
        thinking.accept(map.at(0), "一")
        // 收到第一段后 maxBlock 已经是 0；同 index 的后续增量仍要落回同一块
        assertEquals(0, thinking.maxBlock)
        thinking.accept(map.at(0), "二")
        thinking.accept(map.at(0), "三")

        assertEquals(listOf("一二三"), thinking.parts)
        assertEquals(listOf(0), thinking.blockIndexes)
    }

    @Test
    fun `续写的新块接在旧块之后_不并进旧段`() {
        val thinking = ThinkingBlocks(
            seedParts = listOf("旧一", "旧二"),
            seedBlocks = listOf(0, 2),
        )
        val map = BlockIndexMap.after(thinking)
        // 偏移 = 已有最大块号 2 + 1 = 3；服务端本轮 index 0 → 3，index 3 → 6
        thinking.accept(map.at(0), "新一")
        thinking.accept(map.at(0), "续写")
        thinking.accept(map.at(3), "新二")

        assertEquals(listOf("旧一", "旧二", "新一续写", "新二"), thinking.parts)
        assertEquals(listOf(0, 2, 3, 6), thinking.blockIndexes)
        assertEquals("旧一旧二新一续写新二", thinking.whole)
        assertEquals("v1|2,2,4,2|0,2,3,6", thinking.storedParts)
    }

    @Test
    fun `续写拿到整串旧思考时新块仍从旧段之后开始`() {
        val thinking = ThinkingBlocks(listOf("旧整段。"))
        val map = BlockIndexMap.after(thinking)
        thinking.accept(map.at(0), "新一")
        thinking.accept(map.at(0), "续")

        assertEquals(listOf(0, 1), thinking.blockIndexes)
        assertEquals(listOf("旧整段。", "新一续"), thinking.parts)
    }

    @Test
    fun `无块号的负数序号原样保留`() {
        val fresh = ThinkingBlocks()
        val freshMap = BlockIndexMap.after(fresh)
        assertEquals(-1, freshMap.at(-1))
        assertEquals(-3, freshMap.at(-3))
        fresh.accept(freshMap.at(-1), "模拟")
        fresh.accept(freshMap.at(-1), "流")
        assertEquals(listOf("模拟流"), fresh.parts)

        val seeded = ThinkingBlocks(listOf("旧"), listOf(5))
        val seededMap = BlockIndexMap.after(seeded)
        assertEquals(-1, seededMap.at(-1))
        seeded.accept(seededMap.at(-1), "新")
        assertEquals(listOf("旧", "新"), seeded.parts)
        assertEquals(listOf(5, -1), seeded.blockIndexes)
    }

    @Test
    fun `工具块与思考段共用同一份固定映射`() {
        val thinking = ThinkingBlocks(listOf("旧思考"), listOf(2))
        val map = BlockIndexMap.after(thinking)
        // 续写偏移 = 2 + 1 = 3：服务端 index 0 的思考 → 3，index 1 的搜索调用 → 4
        thinking.accept(map.at(0), "新思考")
        val trace = ToolTrace()
        trace.accept(searchCall(), map.at(1))
        trace.accept(ToolBlock.SearchOutcome(toolUseId = "t1", kind = "search"), map.at(2))

        val round = trace.summary()!!.rounds.single()
        assertEquals(4, round.searchBlock)
        assertEquals(listOf(2, 3), thinking.blockIndexes)
        assertEquals("旧思考新思考", thinking.whole)
    }

    @Test
    fun `工具块没有块号时保持降级值`() {
        val map = BlockIndexMap.after(ThinkingBlocks())
        val trace = ToolTrace()
        trace.accept(searchCall(), map.at(-1))

        assertEquals(-1, trace.summary()!!.rounds.single().searchBlock)
    }
}
