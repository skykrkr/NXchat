package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus

/**
 * 测什么：切版本滚动锚点的纯计算（[branchAnchorAt] / [branchScrollTarget]）与定位结果。
 *
 * 口径（产品约定）：点击时记「被切消息的下一项」的视口偏移；新版本单元表出来后
 * 一次 `requestScrollToItem(index, -offset)` 把它放回原位置。被切消息是最后一条时，下一项是
 * 列表末尾的底部占位项（下标 = units.size，见 ChatMessageList 末尾的 item）。
 *
 * 这里用一张假的 LazyColumn 布局（按单元类型给固定高度）验证「定位后下一项顶边偏移不变」：
 *  - 中间回答：锚后续提问（长版、短版都原位），页脚贴着提问上方也原位；
 *  - 最后一条回答：锚底部占位项（短→长、长→短都钉在新版本底部，页脚原位）；
 *  - 提问版本切换：锚回答首单元（回答顶边原位，新提问更长时向上长）；
 *  - 锚为 null（下一项不可见）或新路径还没到：不产生滚动请求。
 *
 * 真正读 `LazyListState.layoutInfo`、调 `requestScrollToItem` 的那几行只有 Compose 运行时给得出，
 * 不在这张假布局的射程内。
 */
class BranchAnchorScrollTest {

    // 尺寸只用来说明相对关系，不是真机像素。视口按内容区（不含顶部内边距）算，
    // 与 Compose 的 visibleItemsInfo.offset / firstVisibleItemScrollOffset 同一坐标系。
    private val viewportHeight = 1000
    private val userHeight = 100
    private val blockHeight = 280
    private val footerHeight = 80
    private val sentinelHeight = 24

    private fun message(
        id: String,
        role: String,
        blocks: Int = 1,
        ordinal: Int = 0,
    ) = MessageEntity(
        id = id,
        sessionId = "s-branch-anchor",
        role = role,
        text = if (role == "assistant") (1..blocks).joinToString("\n\n") { "第${it}段" } else "提问$id",
        createdAt = 10_000L + ordinal,
        status = MessageStatus.FINISHED,
        ordinal = ordinal.toLong(),
    )

    private fun unitsOf(vararg messages: MessageEntity): List<ChatUnit> =
        buildChatUnits(messages.toList(), live = null, busy = false)

    private fun actionsIndexOf(units: List<ChatUnit>, messageId: String): Int =
        units.indexOfFirst { it is ChatUnit.Actions && it.m.id == messageId }

    private fun firstIndexOfMessage(units: List<ChatUnit>, messageId: String): Int =
        units.indexOfFirst { messageIdOf(it) == messageId }

    /**
     * 假 LazyColumn：items = units + 底部占位项（下标 = units.size）。
     * 坐标与 Compose 的 mainAxis 坐标一致：`offset(i) = top(i) - scroll`，`scroll ∈ [0, maxScroll]`。
     */
    private inner class FakeList(
        val units: List<ChatUnit>,
        val userHeightOf: (ChatUnit.User) -> Int = { userHeight },
    ) {
        val itemCount = units.size + 1
        val heights: List<Int> = units.map { unit ->
            when (unit) {
                is ChatUnit.User -> userHeightOf(unit)
                is ChatUnit.Actions -> footerHeight
                is ChatUnit.Block -> blockHeight
                else -> 60
            }
        } + sentinelHeight
        val tops: List<Int> = heights.runningFold(0) { acc, h -> acc + h }.dropLast(1)
        val totalHeight = heights.sum()
        val maxScroll = maxOf(0, totalHeight - viewportHeight)

        /** 给定滚动位置时，`visibleItemsInfo.offset` 的等价查询（下标越界或不在视口内返回 null）。 */
        fun visibleOffset(scroll: Int): (Int) -> Int? = { index ->
            if (index !in 0 until itemCount) {
                null
            } else {
                val top = tops[index] - scroll
                if (top < viewportHeight && top + heights[index] > 0) top else null
            }
        }

        /** 应用一次 requestScrollToItem：把第 index 项放在距视口顶 `-scrollOffset` 处，越界夹住。 */
        fun scrollFor(target: BranchScrollTarget): Int =
            (tops[target.index] + target.scrollOffset).coerceIn(0, maxScroll)

        fun offsetOf(index: Int, scroll: Int): Int = tops[index] - scroll
    }

    // ---------- 中间回答：锚下一项 = 后续提问 ----------

    @Test
    fun 中间回答_切到更长和更短版本_后续提问与页脚顶边都保持原位() {
        val oldUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1", "assistant", blocks = 3, ordinal = 1),
            message("u2", "user", ordinal = 2),
            message("a2", "assistant", blocks = 4, ordinal = 3),
        )
        assertEquals(3, oldUnits.count { it is ChatUnit.Block && it.m.id == "a1" })
        val oldLayout = FakeList(oldUnits)
        val oldU2 = firstIndexOfMessage(oldUnits, "u2")
        val oldFooter = actionsIndexOf(oldUnits, "a1")
        val clickOffsetU2 = 180
        val oldScroll = oldLayout.tops[oldU2] - clickOffsetU2
        val oldFooterOffset = oldLayout.offsetOf(oldFooter, oldScroll)
        // 下一项（后续提问）此刻可见，锚记的是它的顶边偏移
        val anchor = branchAnchorAt(oldUnits, oldFooter, "a1v", oldLayout.visibleOffset(oldScroll))!!
        assertEquals("a1v", anchor.childId)
        assertEquals("a1", anchor.fromMessageId)
        assertEquals("u2", anchor.nextMessageId)
        assertEquals(clickOffsetU2, anchor.nextOffset)

        for (newBlocks in listOf(1, 6)) {
            val newUnits = unitsOf(
                message("u1", "user", ordinal = 0),
                message("a1v", "assistant", blocks = newBlocks, ordinal = 1),
                message("u2", "user", ordinal = 2),
                message("a2", "assistant", blocks = 4, ordinal = 3),
            )
            assertEquals(newBlocks, newUnits.count { it is ChatUnit.Block && it.m.id == "a1v" })
            val newLayout = FakeList(newUnits)
            val target = branchScrollTarget(newUnits, anchor)!!
            assertEquals(firstIndexOfMessage(newUnits, "u2"), target.index)
            assertEquals(-clickOffsetU2, target.scrollOffset)
            val newScroll = newLayout.scrollFor(target)
            // 提问顶边保持点击时的偏移，页脚（紧贴提问上方）也保持原位
            assertEquals(clickOffsetU2, newLayout.offsetOf(target.index, newScroll))
            assertEquals(oldFooterOffset, newLayout.offsetOf(actionsIndexOf(newUnits, "a1v"), newScroll))
        }
    }

    // ---------- 最后一条回答：锚底部占位项（等价官方的末尾不可见占位） ----------

    @Test
    fun 最后回答_短到长_一次定位后尾项与页脚顶边原位且贴底() {
        val oldUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1", "assistant", blocks = 3, ordinal = 1),
        )
        val oldLayout = FakeList(oldUnits)
        val oldScroll = oldLayout.maxScroll // 已滚到底
        val oldSentinel = oldUnits.size
        val oldFooter = actionsIndexOf(oldUnits, "a1")
        val oldTailOffset = oldLayout.offsetOf(oldSentinel, oldScroll)
        assertEquals(viewportHeight - sentinelHeight, oldTailOffset)
        val oldFooterOffset = oldLayout.offsetOf(oldFooter, oldScroll)

        // 点击最后一条回答的页脚：下一项是底部占位项
        val anchor = branchAnchorAt(oldUnits, oldFooter, "a1v", oldLayout.visibleOffset(oldScroll))!!
        assertNull("最后一条没有后续消息", anchor.nextMessageId)
        assertEquals(oldTailOffset, anchor.nextOffset)

        val newUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1v", "assistant", blocks = 6, ordinal = 1),
        )
        val newLayout = FakeList(newUnits)
        val target = branchScrollTarget(newUnits, anchor)!!
        assertEquals(newUnits.size, target.index) // 新版本自己的底部占位项
        assertEquals(-oldTailOffset, target.scrollOffset)
        val newScroll = newLayout.scrollFor(target)
        assertEquals(newLayout.maxScroll, newScroll) // 一次钉到新版本底部
        assertEquals(oldTailOffset, newLayout.offsetOf(newUnits.size, newScroll))
        assertEquals(
            oldFooterOffset,
            newLayout.offsetOf(actionsIndexOf(newUnits, "a1v"), newScroll),
        )
    }

    @Test
    fun 最后回答_长到短_一次定位后尾项与页脚顶边原位且贴底() {
        val oldUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1", "assistant", blocks = 6, ordinal = 1),
        )
        val oldLayout = FakeList(oldUnits)
        val oldScroll = oldLayout.maxScroll
        val oldTailOffset = oldLayout.offsetOf(oldUnits.size, oldScroll)
        val oldFooterOffset = oldLayout.offsetOf(actionsIndexOf(oldUnits, "a1"), oldScroll)
        val anchor = branchAnchorAt(
            oldUnits,
            actionsIndexOf(oldUnits, "a1"),
            "a1v",
            oldLayout.visibleOffset(oldScroll),
        )!!
        assertEquals(oldTailOffset, anchor.nextOffset)

        val newUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1v", "assistant", blocks = 3, ordinal = 1),
        )
        val newLayout = FakeList(newUnits)
        val target = branchScrollTarget(newUnits, anchor)!!
        assertEquals(newUnits.size, target.index)
        val newScroll = newLayout.scrollFor(target)
        assertEquals(newLayout.maxScroll, newScroll)
        assertEquals(oldTailOffset, newLayout.offsetOf(newUnits.size, newScroll))
        assertEquals(
            oldFooterOffset,
            newLayout.offsetOf(actionsIndexOf(newUnits, "a1v"), newScroll),
        )
    }

    @Test
    fun 最后回答_新版本不足一屏时定位夹到顶部不越界() {
        val oldUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1", "assistant", blocks = 6, ordinal = 1),
        )
        val oldLayout = FakeList(oldUnits)
        val oldScroll = oldLayout.maxScroll
        val anchor = branchAnchorAt(
            oldUnits,
            actionsIndexOf(oldUnits, "a1"),
            "a1v",
            oldLayout.visibleOffset(oldScroll),
        )!!
        val newUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1v", "assistant", blocks = 1, ordinal = 1),
        )
        val newLayout = FakeList(newUnits)
        assertEquals(0, newLayout.maxScroll)
        val target = branchScrollTarget(newUnits, anchor)!!
        assertEquals(newUnits.size, target.index)
        // tops[sentinel] - oldTailOffset 为负：LazyList 夹到 0（内容不足一屏，贴顶显示）
        assertEquals(0, newLayout.scrollFor(target))
    }

    // ---------- 锚为 null：下一项不可见就不动作 ----------

    @Test
    fun 最后回答_尾项不可见时锚为空且不产生滚动() {
        val oldUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1", "assistant", blocks = 6, ordinal = 1),
        )
        val oldLayout = FakeList(oldUnits)
        val footer = actionsIndexOf(oldUnits, "a1")
        // 页脚刚好完整可见在视口底边，它下面的底部占位项刚好在视口外（top == 视口底）
        val scroll = oldLayout.tops[footer] + oldLayout.heights[footer] - viewportHeight
        assertEquals(viewportHeight, oldLayout.offsetOf(oldUnits.size, scroll))
        assertNull("下一项不在可见项里", oldLayout.visibleOffset(scroll)(oldUnits.size))
        assertEquals(viewportHeight - footerHeight, oldLayout.offsetOf(footer, scroll))

        val anchor = branchAnchorAt(oldUnits, footer, "a1v", oldLayout.visibleOffset(scroll))!!
        assertNull(anchor.nextOffset)
        val newUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1v", "assistant", blocks = 6, ordinal = 1),
        )
        assertNull("锚为 null 不产生定位请求", branchScrollTarget(newUnits, anchor))
    }

    @Test
    fun 中间回答_后续提问不可见时锚为空且不产生滚动() {
        val oldUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1", "assistant", blocks = 4, ordinal = 1),
            message("u2", "user", ordinal = 2),
            message("a2", "assistant", blocks = 2, ordinal = 3),
        )
        val oldLayout = FakeList(oldUnits)
        val footer = actionsIndexOf(oldUnits, "a1")
        val u2 = firstIndexOfMessage(oldUnits, "u2")
        val scroll = oldLayout.tops[footer] + oldLayout.heights[footer] - viewportHeight
        assertEquals(viewportHeight, oldLayout.offsetOf(u2, scroll))
        assertNull(oldLayout.visibleOffset(scroll)(u2))

        val anchor = branchAnchorAt(oldUnits, footer, "a1v", oldLayout.visibleOffset(scroll))!!
        assertEquals("u2", anchor.nextMessageId)
        assertNull(anchor.nextOffset)
        val newUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1v", "assistant", blocks = 1, ordinal = 1),
            message("u2", "user", ordinal = 2),
            message("a2", "assistant", blocks = 2, ordinal = 3),
        )
        assertNull(branchScrollTarget(newUnits, anchor))
    }

    // ---------- 提问版本切换：锚回答首单元 ----------

    @Test
    fun 提问版本切换_锚回答首单元_切后回答顶边原位() {
        val oldUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1", "assistant", blocks = 3, ordinal = 1),
            message("u2", "user", ordinal = 2),
            message("a2", "assistant", blocks = 2, ordinal = 3),
        )
        val oldLayout = FakeList(oldUnits)
        val oldScroll = 0
        val oldAnswerFirst = firstIndexOfMessage(oldUnits, "a1")
        val oldAnswerOffset = oldLayout.offsetOf(oldAnswerFirst, oldScroll)
        // 点提问气泡下方的切换器：下一项是它的回答首单元
        val anchor = branchAnchorAt(oldUnits, 0, "u1v", oldLayout.visibleOffset(oldScroll))!!
        assertEquals("u1", anchor.fromMessageId)
        assertEquals("a1", anchor.nextMessageId)
        assertEquals(oldAnswerOffset, anchor.nextOffset)

        // 切到的提问版本更高（160px），它的回答是新消息 id（a1v），旧回答 id 在新路径不存在
        val newUnits = unitsOf(
            message("u1v", "user", ordinal = 0),
            message("a1v", "assistant", blocks = 2, ordinal = 1),
            message("u2", "user", ordinal = 2),
            message("a2", "assistant", blocks = 2, ordinal = 3),
        )
        val newLayout = FakeList(newUnits) { unit -> if (unit.m.id == "u1v") 160 else userHeight }
        val target = branchScrollTarget(newUnits, anchor)!!
        val newAnswerFirst = firstIndexOfMessage(newUnits, "a1v")
        assertEquals(newAnswerFirst, target.index)
        assertEquals(-oldAnswerOffset, target.scrollOffset)
        val newScroll = newLayout.scrollFor(target)
        // 锚的是回答首单元：回答顶边停留在原偏移，更高的提问气泡向上长
        assertEquals(oldAnswerOffset, newLayout.offsetOf(newAnswerFirst, newScroll))
        assertEquals(-60, newLayout.offsetOf(0, newScroll))
    }

    // ---------- 新路径到达前的保护、偏移符号、回退 ----------

    @Test
    fun 新路径未到达时_即使旧表里有同名后续消息也不按旧下标滚() {
        val oldUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1", "assistant", blocks = 3, ordinal = 1),
            message("u2", "user", ordinal = 2),
            message("a2", "assistant", blocks = 4, ordinal = 3),
        )
        val oldLayout = FakeList(oldUnits)
        val footer = actionsIndexOf(oldUnits, "a1")
        val u2 = firstIndexOfMessage(oldUnits, "u2")
        val oldScroll = oldLayout.tops[u2] - 180
        val anchor = branchAnchorAt(oldUnits, footer, "a1v", oldLayout.visibleOffset(oldScroll))!!
        assertEquals("u2", anchor.nextMessageId)

        // 旧表里 childId 还没出现、旧消息 a1 还在：此时不能解析出目标（否则会先滚一下旧列表）
        assertNull(branchScrollTarget(oldUnits, anchor))

        val newUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1v", "assistant", blocks = 6, ordinal = 1),
            message("u2", "user", ordinal = 2),
            message("a2", "assistant", blocks = 4, ordinal = 3),
        )
        val target = branchScrollTarget(newUnits, anchor)!!
        assertEquals(firstIndexOfMessage(newUnits, "u2"), target.index)
        assertEquals(-180, target.scrollOffset)
    }

    @Test
    fun 偏移符号_下一项在视口上方时scrollOffset为正() {
        val units = unitsOf(
            message("u1", "user", ordinal = 0),
            message("x", "assistant", blocks = 1, ordinal = 1),
        )
        val anchor = BranchAnchor(
            childId = "x",
            fromMessageId = "old",
            nextMessageId = null,
            nextOffset = -48,
        )
        val target = branchScrollTarget(units, anchor)!!
        assertEquals(units.size, target.index) // 最后一项之后 = 底部占位项
        assertEquals(48, target.scrollOffset)
    }

    @Test
    fun 新版本空回答没有单元时_按下一问id回退定位() {
        val anchor = BranchAnchor(
            childId = "a1v",
            fromMessageId = "a1",
            nextMessageId = "u2",
            nextOffset = 180,
        )
        // a1v 是中间的空回答（非末条、无正文无错误）：不产出任何单元
        val newUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1v", "assistant", blocks = 0, ordinal = 1),
            message("u2", "user", ordinal = 2),
            message("a2", "assistant", blocks = 4, ordinal = 3),
        )
        assertEquals(0, newUnits.count { messageIdOf(it) == "a1v" })
        val target = branchScrollTarget(newUnits, anchor)!!
        assertEquals(firstIndexOfMessage(newUnits, "u2"), target.index)
        assertEquals(-180, target.scrollOffset)
    }

    @Test
    fun 无效点击下标不产生锚() {
        val units = unitsOf(message("u1", "user"))
        assertNull(branchAnchorAt(units, -1, "x") { 0 })
        assertNull(branchAnchorAt(units, units.size, "x") { 0 })
    }

    // ---------- 同帧定位的决策顺序（SideEffect 与 LaunchedEffect 共用 branchFrameAction） ----------

    private fun middleAnswerAnchor(oldUnits: List<ChatUnit>): BranchAnchor {
        val oldLayout = FakeList(oldUnits)
        val footer = actionsIndexOf(oldUnits, "a1")
        val u2 = firstIndexOfMessage(oldUnits, "u2")
        val scroll = oldLayout.tops[u2] - 180
        return branchAnchorAt(oldUnits, footer, "a1v", oldLayout.visibleOffset(scroll))!!
    }

    @Test
    fun 同帧决策_新路径到达的第一帧就给Request_已应用后不再重复请求() {
        val oldUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1", "assistant", blocks = 3, ordinal = 1),
            message("u2", "user", ordinal = 2),
            message("a2", "assistant", blocks = 4, ordinal = 3),
        )
        val anchor = middleAnswerAnchor(oldUnits)
        // 新路径还没到（旧路径还在）：不请求、不按旧下标预滚
        assertEquals(
            BranchFrameAction.Pending,
            branchFrameAction(anchor, alreadyApplied = false, units = oldUnits, busy = false, userTouching = false),
        )
        val newUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1v", "assistant", blocks = 6, ordinal = 1),
            message("u2", "user", ordinal = 2),
            message("a2", "assistant", blocks = 4, ordinal = 3),
        )
        // 新路径到达的这一帧直接给出唯一一次 Request（SideEffect 随即在测量前 requestScrollToItem）
        val action = branchFrameAction(anchor, alreadyApplied = false, units = newUnits, busy = false, userTouching = false)
        assertTrue("新路径到达应立刻请求: $action", action is BranchFrameAction.Request)
        action as BranchFrameAction.Request
        assertEquals(firstIndexOfMessage(newUnits, "u2"), action.target.index)
        assertEquals(-180, action.target.scrollOffset)
        // 同一枚锚后续重组：Settled，不重复请求；侧效应用它标记已处理、等下一帧清锚
        assertEquals(
            BranchFrameAction.Settled,
            branchFrameAction(anchor, alreadyApplied = true, units = newUnits, busy = false, userTouching = false),
        )
    }

    @Test
    fun 同帧决策_锚为空或下一项不可见时不请求() {
        val oldUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1", "assistant", blocks = 3, ordinal = 1),
            message("u2", "user", ordinal = 2),
            message("a2", "assistant", blocks = 4, ordinal = 3),
        )
        // 没有锚
        assertEquals(
            BranchFrameAction.Pending,
            branchFrameAction(null, alreadyApplied = false, units = oldUnits, busy = false, userTouching = false),
        )
        // 点击时下一项不可见：锚的 nextOffset 为 null；旧路径还在 → Pending，新路径到达 → Settled（不滚）
        val unseen = BranchAnchor("a1v", "a1", "u2", nextOffset = null)
        assertEquals(
            BranchFrameAction.Pending,
            branchFrameAction(unseen, alreadyApplied = false, units = oldUnits, busy = false, userTouching = false),
        )
        val newUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1v", "assistant", blocks = 6, ordinal = 1),
            message("u2", "user", ordinal = 2),
            message("a2", "assistant", blocks = 4, ordinal = 3),
        )
        assertEquals(
            BranchFrameAction.Settled,
            branchFrameAction(unseen, alreadyApplied = false, units = newUnits, busy = false, userTouching = false),
        )
    }

    @Test
    fun 同帧决策_流式中不请求_用户按下即让路() {
        val newUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("a1v", "assistant", blocks = 6, ordinal = 1),
            message("u2", "user", ordinal = 2),
            message("a2", "assistant", blocks = 4, ordinal = 3),
        )
        val anchor = BranchAnchor("a1v", "a1", "u2", nextOffset = 180)
        // busy：不请求（由清理效果清锚）
        assertEquals(
            BranchFrameAction.Pending,
            branchFrameAction(anchor, alreadyApplied = false, units = newUnits, busy = true, userTouching = false),
        )
        // 用户已按下：作废不滚（Settled → 侧效应记已处理 → 下一帧清锚）
        assertEquals(
            BranchFrameAction.Settled,
            branchFrameAction(anchor, alreadyApplied = false, units = newUnits, busy = false, userTouching = true),
        )
        // 正常情况同一份输入给出请求
        assertTrue(
            branchFrameAction(anchor, alreadyApplied = false, units = newUnits, busy = false, userTouching = false)
                is BranchFrameAction.Request,
        )
    }

    @Test
    fun 同帧决策_列表被换掉或定位不到时不请求() {
        val anchor = BranchAnchor("a1v", "a1", "u2", nextOffset = 180)
        // 旧路径、新路径都不在（切会话/切根把列表换掉，且找不到旧 nextMessageId）：作废不滚
        val otherUnits = unitsOf(
            message("u9", "user", ordinal = 0),
            message("a9", "assistant", blocks = 2, ordinal = 1),
        )
        assertEquals(
            BranchFrameAction.Settled,
            branchFrameAction(anchor, alreadyApplied = false, units = otherUnits, busy = false, userTouching = false),
        )
        // 只有后续消息 id 还在、childId 与旧消息都不在：按 nextMessageId 回退到它的首单元（空回答场景）
        val fallbackUnits = unitsOf(
            message("u1", "user", ordinal = 0),
            message("u2", "user", ordinal = 2),
        )
        val action = branchFrameAction(anchor, alreadyApplied = false, units = fallbackUnits, busy = false, userTouching = false)
        assertTrue(action is BranchFrameAction.Request)
        action as BranchFrameAction.Request
        assertEquals(firstIndexOfMessage(fallbackUnits, "u2"), action.target.index)
        assertEquals(-180, action.target.scrollOffset)
    }
}
