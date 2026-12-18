package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.archive.ToolSummary
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus

/**
 * 测什么：点击发送 / 重新生成后、首个流内容到达前的占位（三个脉冲点）。
 *
 * 为什么值得测：占位只活在内存里（不写库、不进请求体），外观对不对不在 JVM 单测覆盖范围内，
 * 但「占位一律是三点、思考开也不提前出思考栏、什么时候清掉、会不会串到别的消息或残留」都能在单元里判死：
 *  - 思考开 / 关的占位期都产出 `ChatUnit.Pending`（三点），不产出 Think / Block；
 *  - 「正在思考」只在首段思考正文到达后出现：`ChatUnit.Think` 此时才产出（streaming=true、slots 非空）；
 *  - 首份内容（思考 / 工具 / 已铺正文）写入 `_live` 的同一帧清掉占位，换成 Think / Search / Block；
 *  - 停止 / 失败 / 非最后一条 / 非生成中 / live 指向别的消息时一律不画占位；继续生成不设占位。
 *
 * 真实渲染与请求时序（点击到三点是否立即出现）不在这里验证，留给设备验证。
 */
class ReplyPlaceholderTest {

    private fun user(id: String = "u1", text: String = "问题", ordinal: Long = 0) = MessageEntity(
        id = id,
        sessionId = "s1",
        role = "user",
        text = text,
        createdAt = 1_000L + ordinal,
        ordinal = ordinal,
        status = MessageStatus.FINISHED,
    )

    private fun assistant(
        id: String = "a1",
        text: String = "",
        ordinal: Long = 1,
        status: String = MessageStatus.WIP,
        error: String? = null,
    ) = MessageEntity(
        id = id,
        sessionId = "s1",
        role = "assistant",
        text = text,
        createdAt = 1_000L + ordinal,
        ordinal = ordinal,
        status = status,
        error = error,
    )

    private fun searchSummary() = ToolSummary(
        queries = listOf("问题"),
        hitCount = 1,
        hits = emptyList(),
        searching = false,
        failed = false,
        readCount = 0,
        reads = emptyList(),
    )

    // ---------- ① 占位形态：思考开 / 关一律三个脉冲点 ----------

    @Test
    fun `点击占位统一为三点_思考关`() {
        val live = pendingLiveStream("a1")
        val units = buildChatUnits(listOf(user(), assistant()), live = live, busy = true)

        val pending = units.filterIsInstance<ChatUnit.Pending>().single()
        assertEquals("a1", pending.m.id)
        assertEquals("a1#pending", pending.key)
        assertTrue("占位期不画思考栏", units.none { it is ChatUnit.Think })
        assertTrue("占位期还没有正文块", units.none { it is ChatUnit.Block })
        // 占位期间页脚即便产出也是 streaming 态：界面不画操作栏（与流式中一致）
        assertTrue(units.filterIsInstance<ChatUnit.Actions>().all { it.streaming })
    }

    @Test
    fun `点击占位统一为三点_思考开也不提前出思考栏`() {
        // 思考开与思考关用同一个占位 live（没有思维开关字段）：占位永远是三个点，
        // 「正在思考」标题要等首段思考正文到达（见下方 Think 用例），不在点击时出现。
        val live = pendingLiveStream("a1")
        val units = buildChatUnits(listOf(user(), assistant()), live = live, busy = true)

        assertEquals(1, units.filterIsInstance<ChatUnit.Pending>().size)
        assertTrue(units.none { it is ChatUnit.Think })
        assertTrue(units.none { it is ChatUnit.Block })
    }

    @Test
    fun `占位消息的 id 从待处理单元取得到`() {
        val units = buildChatUnits(
            listOf(user(), assistant()),
            live = pendingLiveStream("a1"),
            busy = true,
        )
        val pending = units.filterIsInstance<ChatUnit.Pending>().single()
        assertEquals("a1", messageIdOf(pending))
    }

    // ---------- ② 何时清掉占位：纯函数（pumpLive 每帧判定） ----------

    @Test
    fun `还没有任何流内容时保持占位`() {
        assertTrue(pendingAfterFrame(pending = true, thinkingLength = 0, textLength = 0, toolsVersion = 0))
    }

    @Test
    fun `思考到达即清占位`() {
        assertFalse(pendingAfterFrame(pending = true, thinkingLength = 1, textLength = 0, toolsVersion = 0))
    }

    @Test
    fun `首段正文铺出即清占位`() {
        assertFalse(pendingAfterFrame(pending = true, thinkingLength = 0, textLength = 2, toolsVersion = 0))
    }

    @Test
    fun `工具块到达即清占位`() {
        assertFalse(pendingAfterFrame(pending = true, thinkingLength = 0, textLength = 0, toolsVersion = 1))
    }

    @Test
    fun `本来就没有占位时不会被造出来`() {
        assertFalse(pendingAfterFrame(pending = false, thinkingLength = 0, textLength = 0, toolsVersion = 0))
        assertFalse(pendingAfterFrame(pending = false, thinkingLength = 1, textLength = 2, toolsVersion = 1))
    }

    // ---------- ③ 占位 → 首份内容：同帧换单元，不残留 ----------

    @Test
    fun `首段思考到达后三点换成思考分组_正在思考由内容触发`() {
        // 首段思考正文到达：pending 被清成 false，think 非空 → 产出 streaming=true 的 Think。
        // 界面标题 thinkTitleText(streaming=true, seconds=null) 即「正在思考」，slots 已带首段思考正文。
        val live = LiveStream(
            messageId = "a1",
            thinking = "先想",
            thinkingSegments = listOf("先想"),
            thinkingBlocks = listOf(0),
            text = "",
            pending = false,
        )
        val units = buildChatUnits(listOf(user(), assistant()), live = live, busy = true)

        val think = units.filterIsInstance<ChatUnit.Think>().single()
        assertEquals("a1", think.m.id)
        assertTrue("首段思考到达后标题才是「正在思考」", think.streaming)
        assertEquals("先想", think.text)
        assertEquals(1, think.slots.size)
        assertTrue(units.none { it is ChatUnit.Pending })
        assertTrue(units.none { it is ChatUnit.Block })
    }

    @Test
    fun `首段正文到达后三点换成正文块`() {
        val live = LiveStream(messageId = "a1", thinking = "", text = "你", pending = false)
        val units = buildChatUnits(listOf(user(), assistant()), live = live, busy = true)

        val block = units.filterIsInstance<ChatUnit.Block>().single()
        assertEquals("你", block.bodyText)
        assertTrue(block.live)
        assertTrue(units.none { it is ChatUnit.Pending })
        assertTrue(units.none { it is ChatUnit.Think })
    }

    @Test
    fun `思考开但响应没有思考_首份正文直接换成正文`() {
        val live = LiveStream(messageId = "a1", thinking = "", text = "直接回答", pending = false)
        val units = buildChatUnits(listOf(user(), assistant()), live = live, busy = true)

        assertEquals(1, units.filterIsInstance<ChatUnit.Block>().size)
        assertTrue(units.none { it is ChatUnit.Think })
        assertTrue(units.none { it is ChatUnit.Pending })
    }

    @Test
    fun `首段工具到达后三点换成搜索行`() {
        val live = LiveStream(
            messageId = "a1",
            thinking = "",
            text = "",
            search = searchSummary(),
            pending = false,
        )
        val units = buildChatUnits(listOf(user(), assistant()), live = live, busy = true)

        val search = units.filterIsInstance<ChatUnit.Search>().single()
        assertEquals("a1", search.m.id)
        assertTrue(units.none { it is ChatUnit.Pending })
        assertTrue(units.none { it is ChatUnit.Think })
        assertTrue(units.none { it is ChatUnit.Block })
    }

    // ---------- ④ 停止 / 失败 / 切会话 / 非末端：占位不残留、不串 ----------

    @Test
    fun `停止后占位消失只留可重来的页脚`() {
        val msgs = listOf(user(), assistant(text = "", status = MessageStatus.STOPPED))
        val units = buildChatUnits(msgs, live = null, busy = false)

        assertTrue(units.none { it is ChatUnit.Pending })
        assertTrue(units.none { it is ChatUnit.Think })
        val actions = units.filterIsInstance<ChatUnit.Actions>().single()
        assertFalse("停止后页脚要能点重新生成", actions.streaming)
        assertEquals("a1", actions.m.id)
    }

    @Test
    fun `失败后占位消失只留错误提示与页脚`() {
        val msgs = listOf(user(), assistant(text = "", status = MessageStatus.FAILED, error = "请求失败：HTTP 400"))
        val units = buildChatUnits(msgs, live = null, busy = false)

        assertTrue(units.none { it is ChatUnit.Pending })
        assertTrue(units.none { it is ChatUnit.Think })
        assertEquals("请求失败：HTTP 400", units.filterIsInstance<ChatUnit.Error>().single().text)
        assertFalse(units.filterIsInstance<ChatUnit.Actions>().single().streaming)
    }

    @Test
    fun `停止或切会话后即便 live 晚到也不画占位`() {
        // busy=false 是 stop / cancelStream / 收尾后的界面口径；占位只在生成本条时成立
        val units = buildChatUnits(
            listOf(user(), assistant()),
            live = pendingLiveStream("a1"),
            busy = false,
        )
        assertTrue(units.none { it is ChatUnit.Pending })
        assertTrue(units.none { it is ChatUnit.Think })
    }

    @Test
    fun `占位不串消息_旧回答内容照常显示`() {
        val live = pendingLiveStream("a2")
        val units = buildChatUnits(
            listOf(
                user("u1", "第一问", 0),
                assistant("a1", "第一轮回答", 1, status = MessageStatus.FINISHED),
                user("u2", "第二问", 2),
                assistant("a2", "", 3),
            ),
            live = live,
            busy = true,
        )

        assertEquals("a2", units.filterIsInstance<ChatUnit.Pending>().single().m.id)
        val oldBlocks = units.filterIsInstance<ChatUnit.Block>()
        assertEquals(1, oldBlocks.size)
        assertEquals("a1", oldBlocks.single().m.id)
        assertEquals("第一轮回答", oldBlocks.single().bodyText)
    }

    @Test
    fun `live 指向别的会话或旧消息时不画占位`() {
        // 例：切会话后 live 还没被清，旧 id 不在当前 messages 里 → 不产生任何占位
        val units = buildChatUnits(
            listOf(user(), assistant("a9", "旧回答", 1, status = MessageStatus.FINISHED)),
            live = pendingLiveStream("a1"),
            busy = true,
        )
        assertTrue(units.none { it is ChatUnit.Pending })
        assertTrue(units.none { it is ChatUnit.Think })
    }

    @Test
    fun `占位消息不是最后一条时不画占位`() {
        // 正常发送 / 重新生成的新回答是路径末端；万一不是末端，generating 不成立，不许画占位
        val units = buildChatUnits(
            listOf(
                user("u1", "问一", 0),
                assistant("a1", "", 1),
                user("u2", "问二", 2),
            ),
            live = pendingLiveStream("a1"),
            busy = true,
        )
        assertTrue(units.none { it is ChatUnit.Pending })
        assertTrue(units.none { it is ChatUnit.Think })
    }

    @Test
    fun `继续生成不设占位_半截回答照常显示`() {
        // 继续生成写回同一条半截回答：不产出 ReplyPlan.pending，live 也没有占位标记
        val live = LiveStream(messageId = "a1", thinking = "", text = "前半截", pending = false)
        val msgs = listOf(user(), assistant(text = "前半截", status = MessageStatus.WIP))
        val units = buildChatUnits(msgs, live = live, busy = true)

        assertTrue(units.none { it is ChatUnit.Pending })
        assertTrue(units.none { it is ChatUnit.Think })
        val block = units.filterIsInstance<ChatUnit.Block>().single()
        assertEquals("前半截", block.bodyText)
    }

    // ---------- ⑤ 三点脉冲的透明度曲线 ----------

    @Test
    fun `等待圆点透明度在范围内且周期首尾相接`() {
        assertEquals(WAITING_DOT_MIN_ALPHA, waitingDotAlpha(0f, 0), 1e-4f)
        assertEquals(WAITING_DOT_MIN_ALPHA, waitingDotAlpha(1f, 0), 1e-4f)
        assertEquals(1f, waitingDotAlpha(1f / 3f, 0), 1e-4f)
        assertEquals(1f, waitingDotAlpha(0.5f, 0), 1e-4f)
        for (step in 0..17) {
            val phase = step / 18f
            for (dot in 0 until 3) {
                val alpha = waitingDotAlpha(phase, dot)
                assertTrue("alpha=$alpha 越界", alpha >= WAITING_DOT_MIN_ALPHA - 1e-4f && alpha <= 1f + 1e-4f)
            }
        }
    }

    @Test
    fun `三个圆点依次错开`() {
        val first = (0..17).map { waitingDotAlpha(it / 18f, 0) }
        val second = (0..17).map { waitingDotAlpha(it / 18f, 1) }
        val third = (0..17).map { waitingDotAlpha(it / 18f, 2) }
        assertNotEquals(first, second)
        assertNotEquals(second, third)
        // 每 0.1 秒（周期的 1/9）依次错开：第一个点到峰值时，后两个正依次升上来
        assertTrue(
            waitingDotAlpha(1f / 3f, 0) > waitingDotAlpha(1f / 3f, 1) &&
                waitingDotAlpha(1f / 3f, 1) > waitingDotAlpha(1f / 3f, 2),
        )
    }
}
