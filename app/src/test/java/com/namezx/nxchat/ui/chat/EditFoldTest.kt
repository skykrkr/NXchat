package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus

/**
 * 测什么：**能落成纯函数**的那几条——「修改提问＝建立分支」的计划
 * （[planEdit]）、两个折叠门限（[shouldFoldQuestion] / [shouldFoldCode] / [foldCodeHead]）。
 *
 * 为什么在这层测：这几条改的是「写哪几行、界面上折不折」，
 * 全是纯判断；界面那层（渐变遮罩、滚动补偿）不在 JVM 单测覆盖范围内。
 *
 * 行为依据见 [planEdit] 的注释（修改提问与分支的约定）。
 */
class EditFoldTest {

    private val session = "session-1"
    private var clock = 0L

    private fun message(
        id: String,
        role: String,
        parentId: String? = null,
        selectedChildId: String? = null,
        text: String = "正文-$id",
    ) = MessageEntity(
        id = id,
        sessionId = session,
        role = role,
        text = text,
        createdAt = ++clock,
        status = MessageStatus.FINISHED,
        parentId = parentId,
        selectedChildId = selectedChildId,
    )

    /** 按 `ChatRepository.appendBranch` 的语义落库：写新行、父节点改选新来的那条。 */
    private fun applyTurn(rows: MutableList<MessageEntity>, plan: TurnPlan) {
        val next = messageTreeOf(rows).appendBranch(plan.parentId, plan.newMessages)
        rows.clear()
        rows += next.messages
    }

    private fun ids(rows: List<MessageEntity>) = rows.map { it.id }

    /** 两轮对话：q1→a1→q2→a2；要改的是第二条提问 q2。 */
    private fun twoTurns(): MutableList<MessageEntity> {
        val rows = mutableListOf<MessageEntity>()
        applyTurn(rows, planSend(rows, message("q1", "user"), message("a1", "assistant")))
        applyTurn(rows, planSend(rows, message("q2", "user"), message("a2", "assistant")))
        return rows
    }

    // ---------- 修改提问＝建立分支 ----------

    @Test
    fun 修改第二条提问_新提问挂在它的父节点下_成为兄弟分支() {
        val rows = twoTurns()
        val plan = planEdit(rows, "q2", message("q2b", "user", text = "改过的提问"), message("a2b", "assistant"))!!

        // 父 = 被改那条提问的父节点（a1），不是当前路径末端
        assertEquals("a1", plan.parentId)
        // 新提问与它的回答串成一条链挂上去
        assertEquals("a1", plan.newMessages[0].parentId)
        assertEquals("q2b", plan.newMessages[1].parentId)

        applyTurn(rows, plan)

        // 旧分支一个字都没动：q2 与 a2 还在，父指针也没变
        assertEquals("a1", rows.first { it.id == "q2" }.parentId)
        assertEquals("q2", rows.first { it.id == "a2" }.parentId)
        // 新提问成为 a1 当前选中的子节点，界面因此显示新分支
        assertEquals("q2b", rows.first { it.id == "a1" }.selectedChildId)
        assertEquals(listOf("q1", "a1", "q2b", "a2b"), ids(messageTreeOf(rows).visiblePath()))
        // 两条提问算同一个父下的两个版本：界面上「1 / 2」可切回原来那条
        assertEquals(2, branchSwitchesOf(rows)["q2b"]!!.count)
        assertEquals("q2", branchSwitchesOf(rows)["q2b"]!!.previousId)
    }

    @Test
    fun 修改提问的上下文截到父节点_不含被改的那条与它下面的回答() {
        val rows = twoTurns()
        val plan = planEdit(rows, "q2", message("q2b", "user", text = "改过的提问"), message("a2b", "assistant"))!!

        // 只到 a1 为止 + 新提问；q2 与 a2 一个字都不进上下文，
        // 否则模型会读到自己正在被改写的那一版
        assertEquals(listOf("q1", "a1", "q2b"), ids(plan.history))
    }

    @Test
    fun 修改第一条提问_新提问成为第二个根_旧根整棵保留() {
        val rows = twoTurns()
        val plan = planEdit(rows, "q1", message("q1b", "user", text = "改过的第一问"), message("a1b", "assistant"))!!

        // 父为 null：新提问成为新的根，不挂在任何节点下面
        assertNull(plan.parentId)
        assertNull(plan.newMessages[0].parentId)
        assertEquals("q1b", plan.newMessages[1].parentId)
        // 上下文只含新提问：被改的 q1 与它下面的回答都不进上下文
        assertEquals(listOf("q1b"), ids(plan.history))

        applyTurn(rows, plan)

        // 旧根整棵原样保留：q1 → a1 → q2 → a2 一条不少
        val old = rows.filter { it.id in setOf("q1", "a1", "q2", "a2") }
        assertEquals(listOf("q1", "a1", "q2", "a2"), ids(old))
        assertNull("旧根仍然是根", rows.first { it.id == "q1" }.parentId)
        assertEquals("a1", rows.first { it.id == "q2" }.parentId)
        // 两条根：旧根 q1 在前、新根 q1b 在后；默认显示最新写入的新根那条链
        val tree = messageTreeOf(rows)
        assertEquals(listOf("q1", "q1b"), tree.messages.filter { it.parentId == null }.map { it.id })
        assertEquals(listOf("q1b", "a1b"), ids(tree.visiblePath()))
    }

    @Test
    fun 改第一条后的根切换器_新根是二分之二_可切回旧根() {
        val rows = twoTurns()
        val plan = planEdit(rows, "q1", message("q1b", "user"), message("a1b", "assistant"))!!
        applyTurn(rows, plan)

        // 从库里现建（不传覆盖）也必须看到新根：规则 R 取最新写入的那条链
        val reopened = messageTreeOf(rows)
        assertEquals("q1b", reopened.rootMessageId)
        assertEquals(listOf("q1b", "a1b"), ids(reopened.visiblePath()))

        val snap = chatSnapshotOf(reopened)
        assertEquals(listOf("q1", "q1b"), snap.roots)
        assertEquals(1, snap.rootIndex)
        assertEquals("2 / 2", snap.rootSwitch?.display)
        assertEquals("q1", snap.rootSwitch?.previousId)
        assertNull(snap.rootSwitch?.nextId)

        // 点左箭头切回旧根：旧根整条链（q1→a1→q2→a2）还在
        val old = chatSnapshotOf(reopened, "q1")
        assertEquals(listOf("q1", "a1", "q2", "a2"), ids(old.messages))
        assertEquals(0, old.rootIndex)
        assertEquals("1 / 2", old.rootSwitch?.display)
        assertEquals("q1b", old.rootSwitch?.nextId)

        // rootSwitchOf 纯函数同样给出正确的根列表下标
        assertEquals("2 / 2", rootSwitchOf(listOf("q1", "q1b"), 1)?.display)
        assertEquals("1 / 2", rootSwitchOf(listOf("q1", "q1b"), 0)?.display)
    }

    @Test
    fun 改第一条后_根切换器只画一行_不重复挂兄弟版本() {
        val rows = twoTurns()
        applyTurn(rows, planEdit(rows, "q1", message("q1b", "user"), message("a1b", "assistant"))!!)
        val snap = chatSnapshotOf(messageTreeOf(rows))
        val users = buildChatUnits(
            snap.messages,
            live = null,
            busy = false,
            branches = snap.branches,
            rootSwitch = snap.rootSwitch,
        ).filterIsInstance<ChatUnit.User>()

        // 新根那条链只有一条提问（q1b）+ 回答（a1b）
        assertEquals(1, users.size)
        val first = users.single()
        assertEquals("q1b", first.m.id)
        assertEquals("2 / 2", first.root?.display)
        assertNull("根组不再重复挂到 branch 上，避免画两行", first.branch)
    }

    @Test
    fun 修改中间提问_用户气泡挂上兄弟版本切换器并可切回() {
        val rows = twoTurns()
        val plan = planEdit(rows, "q2", message("q2b", "user", text = "改过的提问"), message("a2b", "assistant"))!!
        applyTurn(rows, plan)

        // 版本表里用户提问与助手回答一样有兄弟版本：q2 → q2b 同挂 a1 下
        val switches = branchSwitchesOf(rows)
        val q2bSwitch = switches.getValue("q2b")
        assertEquals("a1", q2bSwitch.parentId)
        assertEquals("2 / 2", q2bSwitch.display)
        assertEquals("q2", q2bSwitch.previousId)
        assertTrue(q2bSwitch.switchable)

        val snap = chatSnapshotOf(messageTreeOf(rows))
        val users = buildChatUnits(
            snap.messages,
            live = null,
            busy = false,
            branches = snap.branches,
            rootSwitch = snap.rootSwitch,
        ).filterIsInstance<ChatUnit.User>()

        // 单根会话：第一条提问不挂切换器；改过的中间轮提问下方挂同一份 BranchSwitch
        val first = users.single { it.m.id == "q1" }
        assertNull(first.root)
        assertNull(first.branch)
        val edited = users.single { it.m.id == "q2b" }
        assertNull("这不是根切换器", edited.root)
        assertEquals(q2bSwitch, edited.branch)
        assertTrue(edited.branchEnabled)

        // 点左箭头：意图指向 (a1, q2)，切回旧提问后变成 1 / 2、右箭头指向 q2b
        val intent = edited.branch!!.previous!!
        assertEquals(BranchIntent.Select(parentId = "a1", childId = "q2"), intent)
        val back = messageTreeOf(rows).selectVersion(intent.childId)
        assertEquals(listOf("q1", "a1", "q2", "a2"), ids(back.visiblePath()))
        val backRoot = chatSnapshotOf(back).rootSwitch
        val backUser = buildChatUnits(
            back.visiblePath(),
            live = null,
            busy = false,
            branches = branchSwitchesOf(back.messages),
            rootSwitch = backRoot,
        ).filterIsInstance<ChatUnit.User>().single { it.m.id == "q2" }
        assertEquals("1 / 2", backUser.branch?.display)
        assertEquals("q2b", backUser.branch?.nextId)
    }

    @Test
    fun 单版本的中间提问_不挂切换器也不占空行() {
        // 没改过的对话里，每条提问都只有一版：版本表里有这条消息，但别挂到气泡下方占一行
        val rows = twoTurns()
        val snap = chatSnapshotOf(messageTreeOf(rows))
        assertEquals("版本表里仍有这条消息的记录", 1, snap.branches.getValue("q2").count)
        val users = buildChatUnits(
            snap.messages,
            live = null,
            busy = false,
            branches = snap.branches,
            rootSwitch = snap.rootSwitch,
        ).filterIsInstance<ChatUnit.User>()

        assertEquals(listOf("q1", "q2"), users.map { it.m.id })
        assertTrue("单版本不挂切换器", users.all { it.branch == null && it.root == null })
    }

    @Test
    fun 修改中间提问_流式中用户提问版本切换器禁用() {
        val rows = twoTurns()
        applyTurn(rows, planEdit(rows, "q2", message("q2b", "user"), message("a2b", "assistant"))!!)
        val snap = chatSnapshotOf(messageTreeOf(rows))

        val idle = buildChatUnits(snap.messages, live = null, busy = false, branches = snap.branches, rootSwitch = snap.rootSwitch)
            .filterIsInstance<ChatUnit.User>().single { it.m.id == "q2b" }
        val busy = buildChatUnits(snap.messages, live = null, busy = true, branches = snap.branches, rootSwitch = snap.rootSwitch)
            .filterIsInstance<ChatUnit.User>().single { it.m.id == "q2b" }

        // 禁用不等于消失：那一行还在，只是箭头点不动
        assertTrue(idle.branchEnabled)
        assertFalse(busy.branchEnabled)
        assertEquals("2 / 2", busy.branch?.display)
    }

    @Test
    fun 不存在的id与助手消息_仍然返回null() {
        val rows = twoTurns()
        assertNull(planEdit(rows, "nope", message("x", "user"), message("y", "assistant")))
        // 助手消息没有「修改助手回答」这条入口
        assertNull(planEdit(rows, "a2", message("x", "user"), message("y", "assistant")))
    }

    // ---------- 折叠门限 ----------

    @Test
    fun 长提问门限_240字或6行() {
        assertFalse(shouldFoldQuestion("短提问"))
        // 正好 240 字不折（门限是「超过」）
        assertFalse(shouldFoldQuestion("字".repeat(QUESTION_FOLD_CHARS)))
        assertTrue(shouldFoldQuestion("字".repeat(QUESTION_FOLD_CHARS + 1)))
        // 6 行不折、7 行折
        assertFalse(shouldFoldQuestion(List(QUESTION_FOLD_LINES) { "行" }.joinToString("\n")))
        assertTrue(shouldFoldQuestion(List(QUESTION_FOLD_LINES + 1) { "行" }.joinToString("\n")))
    }

    @Test
    fun 代码块门限_超过15行才折_折叠态给前15行() {
        // 门限 15 行：正好 15 行不折、16 行折
        val fifteen = List(CODE_FOLD_LINES) { "line$it" }.joinToString("\n")
        val sixteen = List(CODE_FOLD_LINES + 1) { "line$it" }.joinToString("\n")
        assertEquals(15, CODE_FOLD_LINES)
        assertFalse(shouldFoldCode(fifteen))
        assertTrue(shouldFoldCode(sixteen))
        // 前 15 行原样给出（不带第 16 行、尾巴不带换行）
        assertEquals(fifteen, foldCodeHead(sixteen))
        // 不够 15 行时原样返回，不截也不补
        assertEquals(fifteen, foldCodeHead(fifteen))
        assertEquals("a\nb", foldCodeHead("a\nb"))
    }
}
