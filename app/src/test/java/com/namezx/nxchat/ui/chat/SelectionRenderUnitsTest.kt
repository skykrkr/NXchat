package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.ui.chat.selection.InPlaceTarget

/**
 * 选择态单元分组：同一条消息连续的正文块并成一个组，其它单元原样保留。
 *
 * 为什么要单测：跨段选择靠「选中消息的正文块在选择态落进同一个列表项」，
 * 分组错一点（吞掉别的消息、把 Actions 也卷进去、单块没有统一进组）在界面上
 * 只会表现成列表跳动、复制规则不一致或选择容器包错内容，很难靠肉眼定位。
 */
class SelectionRenderUnitsTest {

    private fun message(
        id: String,
        role: String,
        text: String,
        ordinal: Long = 0,
        thinking: String = "",
    ) = MessageEntity(
        id = id,
        sessionId = "s1",
        role = role,
        text = text,
        thinking = thinking,
        createdAt = 1_000L + ordinal,
        status = MessageStatus.FINISHED,
        ordinal = ordinal,
    )

    private fun keys(units: List<ChatUnit>): List<String> = units.map { it.key }

    @Test
    fun `非选择态原样返回同一份单元表`() {
        val units = buildChatUnits(
            listOf(message("a1", "assistant", "第一段\n\n第二段")),
            live = null,
            busy = false,
        )
        assertSame(units, selectionRenderUnits(units, null))
    }

    @Test
    fun `选择态把同一消息的连续正文块并成一组并保住顺序与 key`() {
        val units = buildChatUnits(
            listOf(message("a1", "assistant", "第一段\n\n第二段\n\n第三段")),
            live = null,
            busy = false,
        )
        val rendered = selectionRenderUnits(units, "a1")
        val groups = rendered.filterIsInstance<ChatUnit.Blocks>()
        assertEquals(1, groups.size)
        val group = groups.single()
        assertEquals("a1", group.m.id)
        assertEquals("a1#blocks", group.key)
        assertEquals(listOf("a1#b0", "a1#b1", "a1#b2"), group.blocks.map { it.key })
        assertEquals(listOf(true, false, false), group.blocks.map { it.first })
        assertTrue(group.blocks.all { it.bodyText == "第一段\n\n第二段\n\n第三段" })
        // 原正文块不再单独出现在渲染表里；同一个列表位置由组接手
        assertTrue(rendered.none { it is ChatUnit.Block })
        // 组里的块仍归这条消息
        assertEquals("a1", messageIdOf(group))
    }

    @Test
    fun `分组不吞掉其它消息与其它类型单元且保持先后顺序`() {
        val units = buildChatUnits(
            listOf(
                message("u1", "user", "问一", 0),
                message("a1", "assistant", "答一\n\n续一", 1),
                message("u2", "user", "问二", 2),
                message("a2", "assistant", "答二\n\n续二", 3),
            ),
            live = null,
            busy = false,
        )
        val rendered = selectionRenderUnits(units, "a1")
        // 只少了 1 项：a1 的两块并成一组；a2 的块不受影响、仍是两块
        assertEquals(units.size - 1, rendered.size)
        val types = rendered.map { unit ->
            when (unit) {
                is ChatUnit.User -> "user:${unit.m.id}"
                is ChatUnit.Blocks -> "blocks:${unit.m.id}:${unit.blocks.joinToString(",") { it.key }}"
                is ChatUnit.Block -> "block:${unit.key}"
                is ChatUnit.Actions -> "actions:${unit.m.id}"
                is ChatUnit.Think -> "think:${unit.m.id}"
                is ChatUnit.Search -> "search:${unit.m.id}"
                is ChatUnit.Citation -> "cite:${unit.m.id}"
                is ChatUnit.Error -> "err:${unit.m.id}"
                is ChatUnit.Pending -> "pending:${unit.m.id}"
            }
        }
        assertEquals(
            listOf(
                "user:u1",
                "blocks:a1:a1#b0,a1#b1",
                "actions:a1",
                "user:u2",
                "block:a2#b0",
                "block:a2#b1",
                "actions:a2",
            ),
            types,
        )
    }

    @Test
    fun `只有一块时也并成一组_统一走 BlocksUnit 的复制规则`() {
        val units = buildChatUnits(
            listOf(message("a1", "assistant", "只有一段")),
            live = null,
            busy = false,
        )
        val rendered = selectionRenderUnits(units, "a1")
        val group = rendered.filterIsInstance<ChatUnit.Blocks>().single()
        assertEquals("a1", group.m.id)
        assertEquals("a1#blocks", group.key)
        assertEquals(listOf("a1#b0"), group.blocks.map { it.key })
        assertTrue(rendered.none { it is ChatUnit.Block })
        // 组外的单元（这条消息的页脚）原样保留
        assertTrue(rendered.any { it is ChatUnit.Actions })
    }

    @Test
    fun `用户消息在选择态不受影响`() {
        val units = buildChatUnits(
            listOf(message("u1", "user", "提问"), message("a1", "assistant", "一\n\n二", 1)),
            live = null,
            busy = false,
        )
        val rendered = selectionRenderUnits(units, "u1")
        // 只有 a1 的正文块变化；这里选的是用户消息，整张表等于原表
        assertEquals(units, rendered)
        assertTrue(rendered.none { it is ChatUnit.Blocks })
    }

    @Test
    fun `不存在正文块的消息 id 返回等价单元表`() {
        val units = buildChatUnits(
            listOf(message("a1", "assistant", "一\n\n二")),
            live = null,
            busy = false,
        )
        assertEquals(units, selectionRenderUnits(units, "没有这条"))
    }

    @Test
    fun `流式正文照常合并且保留最后一块的实时标记`() {
        val text = "流一\n\n流二\n\n流三"
        val live = LiveStream(messageId = "a1", thinking = "", text = text)
        val units = buildChatUnits(
            listOf(message("u1", "user", "问", 0), message("a1", "assistant", "", 1)),
            live = live,
            busy = true,
        )
        val group = selectionRenderUnits(units, "a1").filterIsInstance<ChatUnit.Blocks>().single()
        assertEquals(listOf("a1#b0", "a1#b1", "a1#b2"), group.blocks.map { it.key })
        assertEquals(listOf(false, false, true), group.blocks.map { it.live })
        assertTrue(group.blocks.all { it.bodyText == text })
    }

    @Test
    fun `选择思考栏时不合并正文块_列表结构原样保留`() {
        val units = buildChatUnits(
            listOf(message("a1", "assistant", "第一段\n\n第二段\n\n第三段", thinking = "先想一步\n再想一步")),
            live = null,
            busy = false,
        )
        val rendered = selectionRenderUnits(units, "a1", InPlaceTarget.Think)
        // 选思考栏时正文块不进选择容器：不产出 Blocks、顺序与 key 全部保持原样
        assertFalse(rendered.any { it is ChatUnit.Blocks })
        assertEquals(units, rendered)
        assertEquals(listOf("a1#think", "a1#b0", "a1#b1", "a1#b2", "a1#act"), keys(rendered))
    }

    @Test
    fun `显式选择回答正文时仍把连续正文块并成一组`() {
        val units = buildChatUnits(
            listOf(message("a1", "assistant", "第一段\n\n第二段", thinking = "先想一步")),
            live = null,
            busy = false,
        )
        val rendered = selectionRenderUnits(units, "a1", InPlaceTarget.Body)
        val group = rendered.filterIsInstance<ChatUnit.Blocks>().single()
        assertEquals(listOf("a1#b0", "a1#b1"), group.blocks.map { it.key })
        // 思考项不受影响、仍在组外
        assertEquals(1, rendered.count { it is ChatUnit.Think })
    }

    @Test
    fun `中间夹着别的单元时不跨过去合并_顺序不变`() {
        val a1 = buildChatUnits(
            listOf(message("a1", "assistant", "一\n\n二")),
            live = null,
            busy = false,
        ).filterIsInstance<ChatUnit.Block>()
        val a2 = buildChatUnits(
            listOf(message("a2", "assistant", "三")),
            live = null,
            busy = false,
        ).filterIsInstance<ChatUnit.Block>().single()
        assertEquals(2, a1.size)
        val interleaved = listOf<ChatUnit>(a1[0], a2, a1[1])
        val rendered = selectionRenderUnits(interleaved, "a1")
        // 两个 a1 块被 a2 隔开：各自成段，都不满足「连续两块」，原样留下，顺序不乱
        assertEquals(listOf("a1#b0", "a2#b0", "a1#b1"), keys(rendered))
        assertFalse(rendered.any { it is ChatUnit.Blocks })
    }
}
