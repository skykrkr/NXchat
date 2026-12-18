package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.graphics.Color
import com.namezx.nxchat.data.MessageTree
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.ui.theme.DarkColors
import com.namezx.nxchat.ui.theme.LightColors

/**
 * 测什么：版本切换器（助手消息页脚的 `‹ 2 / 3 ›`）背后的纯函数与纯意图。
 *
 * 为什么值得测：这四件事在界面上全都要靠肉眼点——
 *  1. `2 / 3` 那个数字对不对（序号顺序错了，用户点右箭头会跳到别的版本）；
 *  2. 只有一条版本时整块该**不出现**（不是画成灰色）；
 *  3. 两端禁用（首条左边、末条右边），且禁用不是「点了没反应」而是换颜色；
 *  4. 点的是一条、切的是另一条（`(parentId, childId)` 传错就会切到别的分叉上）。
 *
 * 判据全部来自既有规格，不是自己编的语义：
 *  - 版本切换器：当前序号、总数与切换回调；
 *  - 左 `index-1` / 右 `index+1`、两端禁用；
 *  - `count <= 1` 整块不渲染；
 *  - 切换 = 改父节点的 `selectedChildId`：`data/MessageTree.kt`；
 *  - 样本用合成会话 `5c0e8f3a`（10 条消息、3 个回答版本、`current_message_id = 10`）。
 */
class BranchSwitcherTest {

    private val session = "5c0e8f3a-2b7d-4e61-9a34-7f1c2d9b6a10"

    private fun message(
        id: String,
        order: Int,
        role: String = if (order % 2 == 0) "user" else "assistant",
        parentId: String? = null,
        selectedChildId: String? = null,
    ) = MessageEntity(
        id = id,
        sessionId = session,
        role = role,
        text = "正文-$id",
        createdAt = order.toLong(),
        status = MessageStatus.FINISHED,
        ordinal = order.toLong(),
        parentId = parentId,
        selectedChildId = selectedChildId,
    )

    /**
     * 合成会话 `5c0e8f3a` 的树（与 `MessageTreeTest.realBranchedTree` 同一份数据）：
     * ```
     * 1(USER) ─┬─ 2(ASSISTANT) ─ 3(USER) ─ 4(ASSISTANT) ─ 5(USER) ─┬─ 6
     *          │                                                   ├─ 8
     *          │                                                   └─ 10  ← current
     *          ├─ 7
     *          └─ 9
     * ```
     * 第 1 个提问下 3 个回答版本（2 / 7 / 9），第 3 个提问下 3 个版本（6 / 8 / 10）。
     */
    private fun allMessages(): List<MessageEntity> = listOf(
        message("1", 0, role = "user", selectedChildId = "2"),
        message("2", 1, parentId = "1", selectedChildId = "3"),
        message("3", 2, role = "user", parentId = "2", selectedChildId = "4"),
        message("4", 3, parentId = "3", selectedChildId = "5"),
        message("5", 4, role = "user", parentId = "4", selectedChildId = "10"),
        message("6", 5, parentId = "5"),
        message("7", 6, parentId = "1"),
        message("8", 7, parentId = "5"),
        message("9", 8, parentId = "1"),
        message("10", 9, parentId = "5"),
    )

    /** 界面渲染的那一份 = 当前路径（`ChatViewModel.messages` 就是 `visiblePath()`）。 */
    private fun currentPath(): List<MessageEntity> = messageTreeOf(allMessages()).visiblePath()

    private fun switchOf(id: String): BranchSwitch =
        branchSwitchOf(allMessages(), id) ?: error("消息 $id 应当有版本信息")

    // ---------- 1. 「n / m」计数，版本 ≤ 1 时整块不渲染 ----------

    @Test
    fun 三条版本时当前是第二个_显示二分之三() {
        // 第 1 个提问下 3 个回答版本，7 排在中间
        val middle = switchOf("7")

        assertEquals(1, middle.index)
        assertEquals(3, middle.count)
        assertEquals("2 / 3", middle.display)
        assertTrue("两个以上版本才画切换器", middle.switchable)
    }

    @Test
    fun 只有一条版本时整块不渲染() {
        // 提问（1）与只有一条回答的 4 号：版本数 1
        listOf("1", "3", "4", "5").forEach { id ->
            val only = switchOf(id)
            assertEquals("$id 只有自己一个版本", 1, only.count)
            assertFalse("版本数 ≤ 1 时整块不渲染（不是画成禁用）", only.switchable)
            assertNull(only.previousId)
            assertNull(only.nextId)
        }
    }

    @Test
    fun 单链老数据上一条切换器都不出现() {
        // 导入的线性老归档 / 迁移前的 v5 行：没有父子信息，规范化后是一条直链
        val linear = listOf(
            message("a", 0, role = "user"),
            message("b", 1, parentId = null, selectedChildId = null),
            message("c", 2, role = "user"),
            message("d", 3, parentId = null),
        )

        val switches = branchSwitchesOf(linear)

        assertEquals(4, switches.size)
        assertTrue("一条直链上不该有人能切版本", switches.values.none { it.switchable })
    }

    // ---------- 2. 左右目标：两端禁用 ----------

    @Test
    fun 首条左禁用_中间两边可点_末条右禁用() {
        val first = switchOf("6")     // 第 3 个提问的第 1 版
        assertEquals("1 / 3", first.display)
        assertNull("最左：左箭头禁用", first.previousId)
        assertFalse(first.canGoPrevious)
        assertTrue(first.canGoNext)
        assertEquals("8", first.nextId)

        val middle = switchOf("8")
        assertEquals("2 / 3", middle.display)
        assertEquals("6", middle.previousId)
        assertEquals("10", middle.nextId)
        assertTrue(middle.canGoPrevious)
        assertTrue(middle.canGoNext)

        val last = switchOf("10")     // 当前停在的那条
        assertEquals("3 / 3", last.display)
        assertEquals("8", last.previousId)
        assertNull("最右：右箭头禁用", last.nextId)
        assertTrue(last.canGoPrevious)
        assertFalse(last.canGoNext)
    }

    @Test
    fun 一左一右各走一步回到同一组的两端() {
        // 2 → 7 → 9：往右两步到末条，再往左两步回首条
        assertEquals("1 / 3", switchOf("2").display)
        assertEquals("2 / 3", switchOf("7").display)
        assertEquals("3 / 3", switchOf("9").display)
        assertEquals(listOf("2", "7", "9"), switchOf("7").let { listOf(it.previousId, "7", it.nextId) })
    }

    // ---------- 3. 切换意图携带正确的 (parentId, childId) ----------

    @Test
    fun 切换意图带的是这一组的父节点与目标版本() {
        val middle = switchOf("7")

        // 三个版本同属一条提问（1），切的就是「把 1 的选中子节点改成 X」
        assertEquals("1", middle.parentId)
        assertEquals(BranchIntent.Select(parentId = "1", childId = "2"), middle.previous)
        assertEquals(BranchIntent.Select(parentId = "1", childId = "9"), middle.next)

        // 两端不产生意图：按钮本身就是禁用的，不会抛
        assertNull(switchOf("2").previous)
        assertNull(switchOf("9").next)
    }

    @Test
    fun 意图能直接喂给消息树的切版本函数() {
        // 接线时 ViewModel 只需 (parentId, childId)：childId 喂给 selectVersion 即可
        val intent = switchOf("7").next!!
        val switched = messageTreeOf(allMessages()).selectVersion(intent.childId)

        assertEquals(listOf("1", "9"), switched.visiblePath().map { it.id })
    }

    // ---------- 4. 当前分支不受影响：别的版本仍是隐藏的 ----------

    @Test
    fun 算版本表不改动当前路径_别的版本仍然隐藏() {
        val all = allMessages()
        val before = messageTreeOf(all).visiblePath().map { it.id }

        // 算一遍全部版本信息（界面每次重绘都会算）
        val switches = branchSwitchesOf(all)

        assertEquals("版本表只做坐标换算，不许改树", before, messageTreeOf(all).visiblePath().map { it.id })
        assertEquals(listOf("1", "2", "3", "4", "5", "10"), before)
        // 6 / 7 / 8 / 9 都在表里、都有各自的版本序号，但一条都不出现在当前路径上
        assertEquals(10, switches.size)
        listOf("6", "7", "8", "9").forEach { hidden ->
            assertTrue("$hidden 不在当前路径上", before.none { it == hidden })
            assertTrue("$hidden 同样算得出自己的版本序号", switches.getValue(hidden).count == 3)
        }
        // 正文也没被就地改掉（纯函数不许写回入参）
        assertEquals("正文-7", all.first { it.id == "7" }.text)
    }

    @Test
    fun 切到别的版本再切回来_当前分支与序号都复原() {
        val tree = messageTreeOf(allMessages())

        // 往前切：走的是 (parentId=1, childId=9) 这条路
        val after = tree.selectVersion(switchOf("7").next!!.childId)
        assertEquals(listOf("1", "9"), after.visiblePath().map { it.id })

        // 在新路径上重算版本表：9 成了 3/3，2 与 7 仍然各有自己的序号（都还能切回去）
        val switches = branchSwitchesOf(after.messages)
        assertEquals("3 / 3", switches.getValue("9").display)
        assertEquals("1 / 3", switches.getValue("2").display)
        assertEquals("2 / 3", switches.getValue("7").display)

        // 切回 2：深层选择（3 → 4 → 5 → 10）原样恢复
        val back = after.selectVersion("2")
        assertEquals(listOf("1", "2", "3", "4", "5", "10"), back.visiblePath().map { it.id })
    }

    // ---------- 5. 单元接线：切换状态挂在助手消息的操作栏上 ----------

    @Test
    fun 版本状态挂在助手消息的操作栏单元上() {
        val all = allMessages()
        val path = currentPath()
        // 界面只渲染路径，版本表必须用全表算（接线时 ChatViewModel 传的就是这张表）
        val branches = branchSwitchesOf(all)

        val units = buildChatUnits(path, live = null, busy = false, branches = branches)
        val actions = units.filterIsInstance<ChatUnit.Actions>()

        // 路径上每条助手消息都有一个操作栏；当前停的是 10（3 / 3）
        assertEquals(3, actions.size)
        assertEquals("3 / 3", actions.single { it.m.id == "10" }.branch?.display)
        assertEquals("1 / 3", actions.single { it.m.id == "2" }.branch?.display)
        // 只有一条回答的 4 号：分支信息在，但整块不渲染
        assertFalse(actions.single { it.m.id == "4" }.branch!!.switchable)
        // 用户消息没有操作栏，所以也没有切换器
        assertTrue(units.none { it is ChatUnit.Actions && it.m.role == "user" })
    }

    @Test
    fun 只拿当前路径去算版本表会一条切换器都没有() {
        // 这条专门锁住「别拿路径当全表」：路径上每条消息都只有自己一个版本
        val switchesFromPath = branchSwitchesOf(currentPath())

        assertTrue(switchesFromPath.values.none { it.switchable })
        // 而同一批消息放在全表里就能算出来
        assertTrue(branchSwitchesOf(allMessages()).getValue("2").switchable)
    }

    @Test
    fun 流式中整块禁用() {
        val branches = branchSwitchesOf(allMessages())
        val path = currentPath()

        val idle = buildChatUnits(path, live = null, busy = false, branches = branches)
        val busy = buildChatUnits(path, live = null, busy = true, branches = branches)

        assertTrue(idle.filterIsInstance<ChatUnit.Actions>().all { it.branchEnabled })
        // 官方 `disabled={busy}`：流式期间切版本会把正在写的那条落进另一条路径
        assertTrue(busy.filterIsInstance<ChatUnit.Actions>().none { it.branchEnabled })
    }

    // ---------- 5b. 打开会话的首帧：路径与版本表同生同灭 ----------

    /**
     * 「打开会话」那一刻的状态（`ChatViewModel.conversation`）：
     * 同一 `parentId` 下两条 assistant，页脚**第一帧**就得带 `2 / 2`。
     *
     * 这条锁的是状态形状，不是渲染细节：路径与版本表由 [chatSnapshotOf] 一次算出来，
     * 只要画得出消息，就一定拿得到用**全表**算的版本表——不存在「消息到了、兄弟版本还没到」
     * 的中间帧（那正是真机上「打开会话页脚没有 n/m、一操作就出现」的那个窗口）。
     */
    @Test
    fun 首帧_同一父下两条回答时页脚直接显示二分之二() {
        val rows = listOf(
            message("q", 0, role = "user", selectedChildId = "a2"),
            message("a1", 1, role = "assistant", parentId = "q"),
            message("a2", 2, role = "assistant", parentId = "q"),
        )

        val snapshot = chatSnapshotOf(messageTreeOf(rows))

        // 首帧的路径只画选中的那条，兄弟版本不在路径上
        assertEquals(listOf("q", "a2"), snapshot.messages.map { it.id })
        assertEquals("a2", snapshot.leafId)
        // 版本表仍然来自整张表：2 条回答都算得出，不是「1 / 1」
        assertEquals(3, snapshot.branches.size)
        assertEquals("2 / 2", snapshot.branches.getValue("a2").display)
        assertEquals("1 / 2", snapshot.branches.getValue("a1").display)

        val actions = buildChatUnits(snapshot.messages, live = null, busy = false, branches = snapshot.branches)
            .filterIsInstance<ChatUnit.Actions>()
        val footer = actions.single { it.m.id == "a2" }
        assertEquals("2 / 2", footer.branch?.display)
        assertTrue("两条版本才画切换器", footer.branch!!.switchable)
    }

    /**
     * 降级用例：只有当前路径、没有版本表时（例如别处只拿到一份 `visiblePath()`），
     * 页脚**不画**切换器，而不是画成「1 / 1」。
     *
     * 为什么这条重要：宁可这一帧少一个控件，也不许给用户一个错的数字——
     * 错的数字点下去还会切到不存在的版本。下一帧真拿到全量版本表时，
     * 同一个操作栏会直接变成正确值（下面第二次构建就是那一帧），不需要任何交互去触发。
     */
    @Test
    fun 只有当前路径时页脚不画切换器而不是画成一条() {
        val snapshot = chatSnapshotOf(messageTreeOf(allMessages()))
        val actions = buildChatUnits(snapshot.messages, live = null, busy = false, branches = emptyMap())
            .filterIsInstance<ChatUnit.Actions>()

        assertEquals("每条助手消息仍然有页脚（复制 / 朗读 / 重新生成）", 3, actions.size)
        assertTrue("没有版本表时一个数字都不许出现", actions.all { it.branch == null })

        // 下一帧：同一批消息配上全量版本表 → 直接是正确的 n / m
        val next = buildChatUnits(snapshot.messages, live = null, busy = false, branches = snapshot.branches)
            .filterIsInstance<ChatUnit.Actions>()
        assertEquals("3 / 3", next.single { it.m.id == "10" }.branch?.display)
        assertEquals("1 / 3", next.single { it.m.id == "2" }.branch?.display)
    }

    /** 空会话的快照与默认值：不抛、也不给出任何版本信息。 */
    @Test
    fun 空会话的快照是空的() {
        val empty = chatSnapshotOf(MessageTree(emptyList(), null))

        assertEquals(emptyList<ChatUnit>(), buildChatUnits(empty.messages, live = null, busy = false, branches = empty.branches))
        assertTrue(empty.messages.isEmpty())
        assertTrue(empty.branches.isEmpty())
        assertNull(empty.leafId)
        assertEquals(ChatSnapshot(), empty)
    }

    /** 空会话不抛、也不给出任何版本信息。 */
    @Test
    fun 空消息集合没有版本表() {
        assertTrue(branchSwitchesOf(emptyList()).isEmpty())
        assertNull(branchSwitchOf(emptyList(), "不存在"))
        assertEquals(emptyList<ChatUnit>(), buildChatUnits(emptyList(), live = null, busy = false))
        assertTrue(MessageTree(emptyList(), null).versions().isEmpty())
    }

    // ---------- 6. 禁用态必须看得见 ----------

    /**
     * 「到头了」不能只靠点不动来表达：禁用时要换另一个颜色。
     * 这条把它钉住——两个颜色一旦被改成同一个值，界面上就分不清「到头」与「没点上」。
     */
    @Test
    fun 禁用态与启用态是两个不同颜色() {
        assertNotEquals(DarkColors.branchArrow, DarkColors.branchArrowDisabled)
        assertNotEquals(LightColors.branchArrow, LightColors.branchArrowDisabled)
        // 主题色值：启用 = 深浅同值 #8E9094；禁用 = 浅 #D4D4D4 / 深 #5E6063
        assertEquals(Color(0xFF8E9094), LightColors.branchArrow)
        assertEquals(Color(0xFF8E9094), DarkColors.branchArrow)
        assertEquals(Color(0xFFD4D4D4), LightColors.branchArrowDisabled)
        assertEquals(Color(0xFF5E6063), DarkColors.branchArrowDisabled)
    }
}
