package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.BranchRollback
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus

/**
 * 测什么：「三个灰点占位期点停止 / 切会话留下 STOPPED、正文 0 字空版本」的
 * 判定与回滚记录（纯函数层）。
 *
 * 为什么在纯函数上测：真正的数据库事务写在 `ChatRepository.rollbackAppendedBranch`（JVM 单测
 * 起不了 Room，见 `PlaceholderRollbackStoreTest` 用同一个 SQLite 引擎验同一套语义），
 * 而「什么情况该回滚、回滚要删哪些 id、父节点旧选中是谁」是这次最容易写错的地方：
 *  - 只有「占位起手的 send / regenerate + 用户取消 + 一点内容都没收到」才回滚；
 *  - 收到首段思考 / 正文 / 工具任一条后仍按旧语义落盘；报错失败、正常空回复、继续生成都不回滚；
 *  - 记录必须用 appendBranch **之前**的树：重新生成记旧版本、修改提问记旧提问分支、
 *    普通发送记父节点旧选中；新会话的普通发送额外记「空了就删会话」。
 */
class PlaceholderRollbackTest {

    private val session = "session-1"
    private var clock = 0L

    private fun message(
        id: String,
        role: String,
        parentId: String? = null,
        selectedChildId: String? = null,
        text: String = "正文-$id",
        status: String = MessageStatus.FINISHED,
    ) = MessageEntity(
        id = id,
        sessionId = session,
        role = role,
        text = text,
        createdAt = ++clock,
        ordinal = clock,
        status = status,
        parentId = parentId,
        selectedChildId = selectedChildId,
    )

    /** 按 `ChatRepository.appendBranch` 的语义落库（写新行 + 链内选中 + 父节点改选新首条）。 */
    private fun append(rows: MutableList<MessageEntity>, plan: TurnPlan) {
        val next = messageTreeOf(rows).appendBranch(plan.parentId, plan.newMessages)
        rows.clear()
        rows += next.messages
    }

    /**
     * 按 `ChatRepository.rollbackAppendedBranch` 的语义在内存行上回滚：
     * 只删本轮记下的 id；父节点当前选中的仍是本轮首条新行时才恢复旧选中，否则保留新选择。
     * 这个判据与数据层事务里的条件完全一致。
     */
    private fun rollbackRows(rows: List<MessageEntity>, rollback: BranchRollback): List<MessageEntity> {
        val firstNew = rollback.newMessageIds.firstOrNull()
        return rows
            .filterNot { it.id in rollback.newMessageIds }
            .map { row ->
                if (rollback.parentId != null && firstNew != null &&
                    row.id == rollback.parentId && row.selectedChildId == firstNew
                ) {
                    row.copy(selectedChildId = rollback.previousSelectedChildId)
                } else {
                    row
                }
            }
    }

    private fun ids(rows: List<MessageEntity>) = rows.map { it.id }

    private fun oneTurn(): MutableList<MessageEntity> {
        val rows = mutableListOf<MessageEntity>()
        append(rows, planSend(rows, message("q1", "user"), message("a1", "assistant", text = "原回答")))
        return rows
    }

    // ---------- ① 回滚判定（纯布尔函数） ----------

    @Test
    fun 占位期被用户取消且一点内容都没有_只在这种情况下回滚() {
        assertTrue(
            shouldRollbackPendingPlaceholder(
                pending = true,
                stopped = true,
                finished = false,
                hasError = false,
                isContinuation = false,
                hasRollback = true,
                thinkingLength = 0,
                textLength = 0,
                toolsVersion = 0,
            ),
        )
    }

    @Test
    fun 收到首段思考_正文_工具任一条后_停止不再回滚() {
        val base = arrayOf(
            true,   // pending
            true,   // stopped
            false,  // finished
            false,  // hasError
            false,  // isContinuation
            true,   // hasRollback
        )
        fun decision(thinking: Int, text: Int, tools: Int) = shouldRollbackPendingPlaceholder(
            pending = base[0], stopped = base[1], finished = base[2], hasError = base[3],
            isContinuation = base[4], hasRollback = base[5],
            thinkingLength = thinking, textLength = text, toolsVersion = tools,
        )
        assertFalse("首段思考到达后占位已被替换", decision(thinking = 1, text = 0, tools = 0))
        assertFalse("首段正文到达后占位已被替换", decision(thinking = 0, text = 1, tools = 0))
        assertFalse("工具块到达后占位已被替换", decision(thinking = 0, text = 0, tools = 1))
        assertTrue("三者全 0 仍在占位期", decision(0, 0, 0))
    }

    @Test
    fun 不是取消或不是占位起手或无回滚记录时不回滚() {
        fun check(
            pending: Boolean = true,
            stopped: Boolean = true,
            finished: Boolean = false,
            hasError: Boolean = false,
            isContinuation: Boolean = false,
            hasRollback: Boolean = true,
        ) = shouldRollbackPendingPlaceholder(
            pending = pending, stopped = stopped, finished = finished, hasError = hasError,
            isContinuation = isContinuation, hasRollback = hasRollback,
            thinkingLength = 0, textLength = 0, toolsVersion = 0,
        )
        assertFalse("正常结束空回复按原语义落盘", check(stopped = false, finished = true))
        assertFalse("服务端报错按原语义落 FAILED 行", check(stopped = false, hasError = true))
        assertFalse("被停止但已收到报错，仍按原语义落盘", check(hasError = true))
        assertFalse("被停止但服务端已说完，不算占位期取消", check(finished = true))
        assertFalse("继续生成不占位、不新建行", check(pending = false, isContinuation = true))
        assertFalse("没有回滚记录（未挂行 / 继续生成）", check(hasRollback = false))
        assertFalse("待命状态（没被取消）不回滚", check(stopped = false))
    }

    // ---------- ② StreamState 入口读同一批事实 ----------

    private fun rollbackOf(assistantId: String = "a2") = PendingRollback(
        branch = BranchRollback(
            sessionId = session,
            parentId = "q1",
            previousSelectedChildId = "a1",
            newMessageIds = listOf(assistantId),
        ),
        sessionEpoch = 0,
    )

    @Test
    fun `StreamState 收尾判定_从同一对象读占位_内容_错误与续写标记`() {
        val pending = StreamState(assistantId = "a2", pending = true, rollback = rollbackOf())
        assertFalse("未停止时收尾不该判回滚（正常收尾会走 persistFinal）", shouldRollbackPendingPlaceholder(pending))
        pending.stopped = true
        assertTrue("占位期 + 停止 + 全空 → 回滚", shouldRollbackPendingPlaceholder(pending))

        val withText = StreamState(assistantId = "a2", pending = true, rollback = rollbackOf()).also {
            it.stopped = true
            it.text.append("首字")
        }
        assertFalse("收到正文后不回滚", shouldRollbackPendingPlaceholder(withText))

        val withThink = StreamState(assistantId = "a2", pending = true, rollback = rollbackOf()).also {
            it.stopped = true
            it.thinking.accept(0, "先想")
        }
        assertFalse("收到思考后不回滚", shouldRollbackPendingPlaceholder(withThink))

        val withTool = StreamState(assistantId = "a2", pending = true, rollback = rollbackOf()).also {
            it.stopped = true
            it.toolsVersion = 1
        }
        assertFalse("收到工具块后不回滚", shouldRollbackPendingPlaceholder(withTool))

        val failed = StreamState(assistantId = "a2", pending = true, rollback = rollbackOf()).also {
            it.stopped = true
            it.error = "请求失败：HTTP 400"
        }
        assertFalse("有错误时不回滚", shouldRollbackPendingPlaceholder(failed))

        val finished = StreamState(assistantId = "a2", pending = true, rollback = rollbackOf()).also {
            it.stopped = true
            it.finished = true
        }
        assertFalse("已说完时即便被标记 stopped 也不按占位回滚", shouldRollbackPendingPlaceholder(finished))

        val continuing = StreamState(
            assistantId = "a1",
            baseText = "半截",
            resumeFrom = message("a1", "assistant", text = "半截", status = MessageStatus.STOPPED),
        ).also { it.stopped = true }
        assertFalse("继续生成不新建行、不参与占位回滚", shouldRollbackPendingPlaceholder(continuing))

        val noRollback = StreamState(assistantId = "a2", pending = true).also { it.stopped = true }
        assertFalse("没有回滚记录就不回滚", shouldRollbackPendingPlaceholder(noRollback))
    }

    // ---------- ③ 重新生成：记旧选中版本，回滚后旧版本原样 ----------

    @Test
    fun 重新生成占位期回滚_记录旧选中版本_回滚后不新增空版本() {
        val rows = oneTurn()
        append(rows, planRegenerate(rows, message("a2", "assistant", text = "第二版"))!!)
        assertEquals("a2", rows.first { it.id == "q1" }.selectedChildId)
        val before = rows.map { it.copy() }

        val newAssistant = message("a3", "assistant", text = "")
        val tree = messageTreeOf(rows)
        val plan = planRegenerate(tree, newAssistant, targetId = "a2")!!
        val rollback = planBranchRollback(session, tree, plan)
        assertEquals("父 = 被重新生成回答的提问", "q1", rollback.parentId)
        assertEquals("记录点击前选中的旧版本 a2", "a2", rollback.previousSelectedChildId)
        assertEquals("本轮只新建占位回答 a3", listOf("a3"), rollback.newMessageIds)
        assertFalse("已有会话不删会话", rollback.deleteSessionIfEmpty)

        append(rows, plan)
        assertEquals("全表 = 旧两版 + 新占位回答", listOf("q1", "a1", "a2", "a3"), ids(rows))
        assertEquals("当前路径 = q1 → 新占位回答", listOf("q1", "a3"), messageTreeOf(rows).visiblePath().map { it.id })
        assertEquals("a3", rows.first { it.id == "q1" }.selectedChildId)

        val after = rollbackRows(rows, rollback)
        assertEquals("新占位回答已删除，旧版本一条不少", listOf("q1", "a1", "a2"), ids(after))
        assertEquals("父提问的选中恢复为点击前的 a2", "a2", after.first { it.id == "q1" }.selectedChildId)
        assertEquals("界面回到取消前：q1 → a2", listOf("q1", "a2"), messageTreeOf(after).visiblePath().map { it.id })
        assertEquals("版本切换器仍只有两个版本，不新增空版本", 2, messageTreeOf(after).versions()["a2"]!!.count)
        val old1 = before.first { it.id == "a1" }
        val old2 = before.first { it.id == "a2" }
        assertEquals("旧版本 a1 原样", old1, after.first { it.id == "a1" })
        assertEquals("旧版本 a2 原样", old2, after.first { it.id == "a2" })
    }

    @Test
    fun 切到旧版本后重新生成_占位期取消恢复点击前选中的旧版本() {
        val rows = oneTurn()
        append(rows, planRegenerate(rows, message("a2", "assistant", text = "第二版"))!!)
        // 用户切回旧版本 a1
        rows.replaceAll { if (it.id == "q1") it.copy(selectedChildId = "a1") else it }
        val tree = messageTreeOf(rows)
        val plan = planRegenerate(tree, message("a3", "assistant"), targetId = "a1")!!
        val rollback = planBranchRollback(session, tree, plan)
        assertEquals("a1", rollback.previousSelectedChildId)
        assertEquals(listOf("a3"), rollback.newMessageIds)

        append(rows, plan)
        val after = rollbackRows(rows, rollback)
        assertEquals(listOf("q1", "a1", "a2"), ids(after))
        assertEquals("a1", after.first { it.id == "q1" }.selectedChildId)
        assertEquals(listOf("q1", "a1"), messageTreeOf(after).visiblePath().map { it.id })
    }

    // ---------- ④ 修改提问：删新提问 + 占位回答，恢复旧提问分支 ----------

    @Test
    fun 修改提问占位期回滚_删除新提问与占位回答_恢复父选中旧提问() {
        val rows = oneTurn()
        append(rows, planSend(rows, message("q2", "user", text = "第二问"), message("a2", "assistant", text = "第二答")))
        val before = rows.map { it.copy() }

        val tree = messageTreeOf(rows)
        val plan = planEdit(tree, "q2", message("q2b", "user", text = "改过的第二问"), message("a2b", "assistant", text = ""))!!
        val rollback = planBranchRollback(session, tree, plan)
        assertEquals("新提问挂在被改提问的父节点 a1 下", "a1", rollback.parentId)
        assertEquals("记录追加前父节点选中的旧提问 q2", "q2", rollback.previousSelectedChildId)
        assertEquals("本轮新建提问与占位回答都要删", listOf("q2b", "a2b"), rollback.newMessageIds)

        append(rows, plan)
        assertEquals(listOf("q1", "a1", "q2b", "a2b"), ids(messageTreeOf(rows).visiblePath()))

        val after = rollbackRows(rows, rollback)
        assertEquals("新提问与新回答都已删除", listOf("q1", "a1", "q2", "a2"), ids(after))
        assertEquals("父回答恢复选中旧提问分支 q2", "q2", after.first { it.id == "a1" }.selectedChildId)
        assertEquals("旧提问与旧回答原样", before, after)
        assertEquals(listOf("q1", "a1", "q2", "a2"), messageTreeOf(after).visiblePath().map { it.id })
    }

    @Test
    fun 修改第一条提问占位期回滚_删除新根_旧根恢复为当前视图() {
        val rows = oneTurn()
        val before = rows.map { it.copy() }
        val tree = messageTreeOf(rows)
        val plan = planEdit(tree, "q1", message("q1b", "user", text = "改过的问题"), message("a1b", "assistant", text = ""))!!
        val rollback = planBranchRollback(session, tree, plan)
        assertNull("改第一条提问的新提问是根", rollback.parentId)
        assertNull("根没有父节点旧选中", rollback.previousSelectedChildId)
        assertEquals(listOf("q1b", "a1b"), rollback.newMessageIds)

        append(rows, plan)
        assertEquals(listOf("q1", "q1b"), chatSnapshotOf(messageTreeOf(rows)).roots)
        assertEquals(listOf("q1b", "a1b"), messageTreeOf(rows).visiblePath().map { it.id })

        val after = rollbackRows(rows, rollback)
        assertEquals("旧根整棵原样回来", before, after)
        assertEquals("根只剩旧根 q1", listOf("q1"), chatSnapshotOf(messageTreeOf(after)).roots)
        assertEquals(listOf("q1", "a1"), messageTreeOf(after).visiblePath().map { it.id })
    }

    @Test
    fun 切到旧根后改它的第一条提问_回滚记录旧根覆盖_恢复后仍看旧根() {
        // q1 → a1 是旧根，q1b → a1b 是新根；用户用切根覆盖 q1 看着旧根，对 q1 改第一条提问。
        val rows = mutableListOf(
            message("q1", "user", text = "旧问"),
            message("a1", "assistant", parentId = "q1", text = "旧答"),
            message("q1b", "user", text = "新问"),
            message("a1b", "assistant", parentId = "q1b", text = "新答"),
        )
        rows.replaceAll { if (it.id == "q1") it.copy(selectedChildId = "a1") else it }
        rows.replaceAll { if (it.id == "q1b") it.copy(selectedChildId = "a1b") else it }
        val before = rows.map { it.copy() }
        assertEquals("默认根是规则 R 的新根 q1b", "q1b", messageTreeOf(rows).rootMessageId)

        val tree = messageTreeOf(rows).withRoot("q1")
        assertEquals(listOf("q1", "a1"), tree.visiblePath().map { it.id })
        val plan = planEdit(tree, "q1", message("q1c", "user", text = "再改旧问"), message("a1c", "assistant", text = ""))!!
        val rollback = planBranchRollback(session, tree, plan)
        assertNull("新提问又是根", rollback.parentId)
        assertEquals(listOf("q1c", "a1c"), rollback.newMessageIds)

        append(rows, plan)
        val after = rollbackRows(rows, rollback)
        assertEquals(before, after)
        // ViewModel 在改新根前清空 _rootOverride，回滚时恢复成取消前的 q1，界面回到旧根那条链。
        val previousRootOverride = "q1"
        assertEquals(listOf("q1", "a1"), chatSnapshotOf(messageTreeOf(after), previousRootOverride).messages.map { it.id })
    }

    // ---------- ⑤ 普通发送：删新提问 + 占位回答，恢复父节点旧选中 ----------

    @Test
    fun 普通发送占位期回滚_删除新提问与占位回答_不留悬挂提问() {
        val rows = oneTurn()
        val before = rows.map { it.copy() }
        val tree = messageTreeOf(rows)
        val plan = planSend(tree, message("q2", "user", text = "新问题"), message("a2", "assistant", text = ""))
        val rollback = planBranchRollback(session, tree, plan)
        assertEquals("新提问挂在当前路径末端 a1 后", "a1", rollback.parentId)
        assertNull("a1 原本是叶子、没有选中子节点", rollback.previousSelectedChildId)
        assertEquals("提问与占位回答整体回滚", listOf("q2", "a2"), rollback.newMessageIds)
        assertFalse(rollback.deleteSessionIfEmpty)

        append(rows, plan)
        assertEquals(listOf("q1", "a1", "q2", "a2"), ids(rows))
        val after = rollbackRows(rows, rollback)
        assertEquals("不留「无回答的悬挂提问」", before, after)
        assertNull("父节点选中恢复为空（回到叶子）", after.first { it.id == "a1" }.selectedChildId)
        assertEquals(listOf("q1", "a1"), messageTreeOf(after).visiblePath().map { it.id })
    }

    @Test
    fun 普通发送新建会话_回滚记录空会话标记_删空会话后才回到无消息态() {
        val rows = mutableListOf<MessageEntity>()
        val tree = messageTreeOf(rows)
        val plan = planSend(tree, message("q1", "user", text = "新会话第一问"), message("a1", "assistant", text = ""))
        val rollback = planBranchRollback(session, tree, plan, createdSession = true)
        assertNull("空会话第一条提问是新根", rollback.parentId)
        assertEquals(listOf("q1", "a1"), rollback.newMessageIds)
        assertTrue("本轮新建的会话在空掉后要一并删除", rollback.deleteSessionIfEmpty)

        append(rows, plan)
        assertEquals(2, rows.size)
        val after = rollbackRows(rows, rollback)
        assertTrue("新会话的行全部删掉", after.isEmpty())
        assertTrue("回滚后没有消息，数据层据此删空会话；界面应回到空态", messageTreeOf(after).visiblePath().isEmpty())
    }

    @Test
    fun 已有会话的普通发送回滚_不标记删会话() {
        val rows = oneTurn()
        val tree = messageTreeOf(rows)
        val plan = planSend(tree, message("q2", "user"), message("a2", "assistant"))
        val rollback = planBranchRollback(session, tree, plan, createdSession = false)
        assertFalse("已有会话不能因为回滚而删除", rollback.deleteSessionIfEmpty)
        assertEquals("a1", rollback.parentId)
        assertEquals(listOf("q2", "a2"), rollback.newMessageIds)
    }

    // ---------- ⑥ 竞态兜底：父节点选中已被改走时不覆盖 ----------

    @Test
    fun 回滚前父节点的选中已被新操作改走_保留新选择不覆盖() {
        val rows = oneTurn()
        append(rows, planRegenerate(rows, message("a2", "assistant", text = "第二版"))!!)
        val tree = messageTreeOf(rows)
        val plan = planRegenerate(tree, message("a3", "assistant", text = ""), targetId = "a2")!!
        val rollback = planBranchRollback(session, tree, plan)
        assertEquals("a2", rollback.previousSelectedChildId)

        append(rows, plan)
        assertEquals("a3", rows.first { it.id == "q1" }.selectedChildId)
        // 竞态：本轮收尾前父节点已被改选成 a1（例如用户切了版本 / 新操作改了选中）
        rows.replaceAll { if (it.id == "q1") it.copy(selectedChildId = "a1") else it }

        val after = rollbackRows(rows, rollback)
        assertEquals("本轮占位行仍被删掉", listOf("q1", "a1", "a2"), ids(after))
        assertEquals("父节点当前选中不是本轮新行时，不把旧值覆盖回去", "a1", after.first { it.id == "q1" }.selectedChildId)
    }
}
