package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus

/**
 * 测什么：多根会话的「切换根」（第一条提问气泡下方那一行 `‹ n / m ›`）背后的纯函数。
 *
 * 为什么值得测：这一行在界面上只有肉眼点得出对错，而它把三件事绑在一起——
 *  1. **根数**（只有 ≥ 2 才渲染，单根会话没有这一行）；
 *  2. **下标**（`n / m` 里的 n 是「当前显示的是哪条根」，不是「最新那条」）；
 *  3. **路径**（切根后整段对话换成另一条单链，发送的上下文也只走那一条）。
 *
 * 判据来自可观察行为：
 *  - 切根**不落库**：退出会话再进、force-stop 重开都回到最新根。这里用「清空覆盖 = 重进会话」表达；
 *  - 计数文案与页脚版本切换器同一套「第 N 条消息（共 M 条）」；
 *  - 两条根的第一问正文**可以完全一样**（同一个问题隔十秒重发），所以判断在哪条根只看 id / 序号；
 *  - 位置在第一条提问气泡正下方（挂载判据见 `ChatUnit.User.root`）。
 *
 * 样本是官方多根会话的形状：旧根子树 2 条、新根子树 12 条，两条根的第一问正文相同。
 */
class MultiRootSwitchTest {

    private fun message(
        id: String,
        order: Int,
        role: String,
        parentId: String? = null,
        selectedChildId: String? = null,
        text: String = "正文-$id",
    ) = MessageEntity(
        id = id,
        sessionId = "session-mroot",
        role = role,
        text = text,
        createdAt = order.toLong(),
        status = MessageStatus.FINISHED,
        ordinal = order.toLong(),
        parentId = parentId,
        selectedChildId = selectedChildId,
    )

    /**
     * 多根样例：
     * ```
     * old-q ─ old-a                           ← 旧根那条链，2 条
     * q1 ─ a1 ─ q2 ─ a2 ─ … ─ q6 ─ a6        ← 新根那条链，12 条（默认显示这条）
     * ```
     * 两条根的第一问正文**故意写成同一句**：真机上就是同一个问题隔十秒重发，
     * 靠正文分不出在哪条根，只能靠 id。
     */
    private fun multiRoot(wireOldRoot: Boolean = true): List<MessageEntity> {
        val sameQuestion = "同一个问题"
        val rows = mutableListOf(
            message(
                "old-q", 0, "user",
                // 上游活库里每一步都由 appendBranch 写选中子节点；导入的归档只沿当前路径写（见下面那条用例）
                selectedChildId = if (wireOldRoot) "old-a" else null,
                text = sameQuestion,
            ),
            message("old-a", 1, "assistant", parentId = "old-q"),
        )
        var order = 2
        var parent: String? = null
        for (turn in 1..6) {
            val question = "q$turn"
            rows += message(question, order++, "user", parentId = parent, text = if (turn == 1) sameQuestion else "问-$turn")
            parent?.let { p ->
                val at = rows.indexOfFirst { it.id == p }
                rows[at] = rows[at].copy(selectedChildId = question)
            }
            val answer = "a$turn"
            rows += message(answer, order++, "assistant", parentId = question)
            val qAt = rows.indexOfFirst { it.id == question }
            rows[qAt] = rows[qAt].copy(selectedChildId = answer)
            parent = answer
        }
        return rows
    }

    private fun snapshot(rootOverride: String? = null): ChatSnapshot =
        chatSnapshotOf(messageTreeOf(multiRoot()), rootOverride)

    // ---------- 1. 根数 < 2：整块不渲染 ----------

    @Test
    fun 单根会话根数是一_不渲染切换器() {
        val rows = listOf(
            message("q", 0, "user", selectedChildId = "a"),
            message("a", 1, "assistant", parentId = "q"),
        )

        val snap = chatSnapshotOf(messageTreeOf(rows))

        assertEquals("单根会话的根列表只有它自己", listOf("q"), snap.roots)
        assertEquals(0, snap.rootIndex)
        assertNull("根数 < 2 时整块不渲染（不是画成禁用）", snap.rootSwitch)

        // 挂到单元上同样为空：这行根本不该出现
        val users = buildChatUnits(snap.messages, live = null, busy = false, branches = snap.branches, rootSwitch = snap.rootSwitch)
            .filterIsInstance<ChatUnit.User>()
        assertTrue(users.single().root == null)
    }

    @Test
    fun 线性老数据规范化后只有一个根() {
        // 迁移前的 v5 行 / 导入的线性老归档：每行都没父指针，规范化后是一条直链，不是多根
        val rows = listOf(
            message("a", 0, "user"),
            message("b", 1, "assistant"),
            message("c", 2, "user"),
        )

        val snap = chatSnapshotOf(messageTreeOf(rows))

        assertEquals("规范化后只算一个根", 1, snap.roots.size)
        assertNull(snap.rootSwitch)
    }

    // ---------- 2. 根数 2 且当前在最新根：显示 2 / 2，左箭头指向旧根 ----------

    @Test
    fun 两根且在最新根_显示二分之二且左箭头指向旧根() {
        val snap = snapshot()

        // 根列表顺序 = 稳定顺序里的先后：旧根在前、最新根在后，与官方「切到旧根是 1/2」一致
        assertEquals(listOf("old-q", "q1"), snap.roots)
        assertEquals("默认显示最新那条根", 1, snap.rootIndex)
        assertEquals("新根链 12 条", 12, snap.messages.size)
        assertEquals("q1", snap.messages.first().id)
        assertEquals("a6", snap.leafId)

        val switcher = snap.rootSwitch ?: error("根数 2 必须有切换器")
        assertEquals("2 / 2", switcher.display)
        assertEquals("old-q", switcher.previousId)
        assertNull("已经在最新根：右箭头禁用", switcher.nextId)
        assertTrue(switcher.canGoPrevious)
        assertFalse(switcher.canGoNext)
        assertTrue(switcher.switchable)
    }

    @Test
    fun 切换器只挂在第一条提问下面() {
        val snap = snapshot()
        val users = buildChatUnits(snap.messages, live = null, busy = false, branches = snap.branches, rootSwitch = snap.rootSwitch)
            .filterIsInstance<ChatUnit.User>()

        assertEquals("路径上一共 6 条提问", 6, users.size)
        val first = users.first { it.m.id == "q1" }
        assertEquals("第一条提问下方那一行就是根切换器", "2 / 2", first.root?.display)
        assertNull("根切换器归 root，不重复挂 branch", first.branch)
        assertTrue("其余提问没有这一行", users.filter { it.m.id != "q1" }.all { it.root == null })
    }

    // ---------- 3. 切根：路径换成另一条单链，条数正确 ----------

    @Test
    fun 切到旧根_路径变成旧根那条单链() {
        val old = snapshot("old-q")

        assertEquals("旧根子树 2 条", listOf("old-q", "old-a"), old.messages.map { it.id })
        assertEquals("old-a", old.leafId)
        assertEquals("当前显示第 1 条根", 0, old.rootIndex)
        assertEquals("1 / 2", old.rootSwitch?.display)
        assertEquals("q1", old.rootSwitch?.nextId)
        assertNull("已经在最旧根：左箭头禁用", old.rootSwitch?.previousId)
        assertFalse(old.rootSwitch!!.canGoPrevious)
        assertTrue(old.rootSwitch!!.canGoNext)
    }

    @Test
    fun 导入的归档里旧根没写选中子节点_切过去仍然给整段对话() {
        // 归档只沿**当前路径**写 selectedChildId，旧根那条链一个子节点都没写（真实导入形状）。
        // 只按 selectedChildId 向下会只剩那条提问一条，切回来又是整段——所以这里退回规则 R 的子树版。
        val rows = multiRoot(wireOldRoot = false)

        val old = chatSnapshotOf(messageTreeOf(rows), "old-q")
        assertEquals("旧根子树仍然是 2 条", listOf("old-q", "old-a"), old.messages.map { it.id })
        assertEquals("1 / 2", old.rootSwitch?.display)

        // 默认那条链（规则 R）不受影响：切根只换显示，不改默认规则
        val def = chatSnapshotOf(messageTreeOf(rows))
        assertEquals(12, def.messages.size)
        assertEquals("q1", def.messages.first().id)
        assertEquals("2 / 2", def.rootSwitch?.display)
    }

    @Test
    fun 从旧根切回最新根_路径恢复十二条() {
        val back = snapshot("q1")

        assertEquals(12, back.messages.size)
        assertEquals("q1", back.messages.first().id)
        assertEquals(1, back.rootIndex)
        assertEquals("2 / 2", back.rootSwitch?.display)
    }

    @Test
    fun 两条根的第一问正文相同_靠id区分当前在哪条根() {
        val newRoot = snapshot()
        val oldRoot = snapshot("old-q")

        assertEquals(
            "同一个问题重发：正文一模一样",
            oldRoot.messages.first().text,
            newRoot.messages.first().text,
        )
        assertEquals("old-q", oldRoot.messages.first().id)
        assertEquals("q1", newRoot.messages.first().id)
    }

    @Test
    fun 切到旧根后发送_新消息挂在旧根链末端() {
        // 发送的父 = 当前路径末端：界面上切过根，就续写在那个根那条链上
        val path = snapshot("old-q").messages
        val user = message("new-q", 90, "user")
        val assistant = message("new-a", 91, "assistant")
        val plan = planSend(path, user, assistant)

        assertEquals("old-a", plan.parentId)
        assertEquals("old-a", plan.newMessages.first().parentId)
        assertEquals(listOf("old-q", "old-a", "new-q"), plan.history.map { it.id })
    }

    // ---------- 4. 覆盖清除（模拟重进会话）：回到默认链 ----------

    @Test
    fun 覆盖清除后回到叶子链_也就是最新根() {
        // 切到旧根（覆盖存在）
        val switched = snapshot("old-q")
        assertEquals(2, switched.messages.size)

        // 重进会话 = 覆盖被清空（`ChatViewModel.openSession` 就是这么做的）：回到规则 R 那条链
        val reopened = snapshot(null)

        assertEquals("回到默认的最新根那条链", 12, reopened.messages.size)
        assertEquals("q1", reopened.messages.first().id)
        assertEquals(1, reopened.rootIndex)
        assertEquals("2 / 2", reopened.rootSwitch?.display)
    }

    // ---------- 5. 覆盖指向不存在的根：忽略覆盖，回到默认链 ----------

    @Test
    fun 覆盖指向不存在的根_忽略覆盖且不崩不空() {
        val snap = snapshot("不存在的根")

        assertEquals("默认链原样给出，不是空对话", 12, snap.messages.size)
        assertEquals("q1", snap.messages.first().id)
        assertEquals(listOf("old-q", "q1"), snap.roots)
        assertEquals(1, snap.rootIndex)
        assertEquals("2 / 2", snap.rootSwitch?.display)
    }

    @Test
    fun 覆盖指向不是根的消息_同样被忽略() {
        // a3 是回答，不是根：拿它当根会把一条链从中间切开（还会丢掉它自己的父）
        val snap = snapshot("a3")

        assertEquals(12, snap.messages.size)
        assertEquals("q1", snap.messages.first().id)
        assertEquals(1, snap.rootIndex)
    }

    // ---------- 6. 流式中整块禁用（与页脚切换器同一判据） ----------

    @Test
    fun 流式中根切换器整块禁用() {
        val snap = snapshot()

        val idle = buildChatUnits(snap.messages, live = null, busy = false, branches = snap.branches, rootSwitch = snap.rootSwitch)
            .filterIsInstance<ChatUnit.User>()
        val busy = buildChatUnits(snap.messages, live = null, busy = true, branches = snap.branches, rootSwitch = snap.rootSwitch)
            .filterIsInstance<ChatUnit.User>()

        assertTrue("空闲时箭头可点", idle.first { it.m.id == "q1" }.rootEnabled)
        assertFalse("流式中禁用，切根会把正在写的那条换掉", busy.first { it.m.id == "q1" }.rootEnabled)
        // 禁用不等于消失：那一行还在，只是箭头点不动
        assertEquals("2 / 2", busy.first { it.m.id == "q1" }.root?.display)
    }

    // ---------- 7. 切根后的滚动锚点：按内容找位置，找不到回顶部 ----------

    private fun unitsOf(snap: ChatSnapshot): List<ChatUnit> =
        buildChatUnits(snap.messages, live = null, busy = false, branches = snap.branches, rootSwitch = snap.rootSwitch)

    /**
     * 锚点消息在新链里还在时，落点是「它第一个单元的新下标」，视口偏移原样带过去。
     *
     * 判据的核心是「按消息、不按旧下标」：同一条消息前面的单元数一变，下标就跟着挪，
     * 但落点仍然锁在同一条消息上（旧实现直接拿旧下标去滚，就会落到别的消息上）。
     */
    @Test
    fun 锚点消息还在新链里_下标按消息重算_视口偏移原样保留() {
        val units = unitsOf(snapshot())
        val at = units.indexOfFirst { messageIdOf(it) == "a2" }
        assertTrue("样例里第二条回答的第一个单元必须在表里", at > 1)

        val place = rootAnchorPlace(units, "a2", -120)
        assertEquals("按消息找到它第一个单元的新下标", at, place.index)
        assertEquals("顶边偏移原样带过去", -120, place.offset)

        // 同一条消息前面的单元少一个（例如它上面的思考块收起）：下标跟着挪，仍落在同一条消息上
        val shifted = rootAnchorPlace(units.drop(1), "a2", -120)
        assertEquals(at - 1, shifted.index)
        assertEquals(-120, shifted.offset)
    }

    /**
     * 切根时锚点消息在新链里不存在（两条根的链天然互不相交）：回**顶部**，绝不滚到底。
     *
     * 已知缺陷是「切完直接跳到会话末尾」：旧实现把 12 条链上取到的下标夹进 2 条的表里，
     * 或者意图被提前清掉后由「条数变了就滚到底」那条接管，两种都会离开顶部。
     */
    @Test
    fun 切根后旧链那条消息不在新链_锚点回顶部而不是末尾() {
        // 当前在 12 条的新根上，首个可见项是它的第一条提问 q1；切到 2 条的旧根
        val target = unitsOf(snapshot("old-q"))
        assertTrue("旧根那条链不止一项", target.size > 1)

        val place = rootAnchorPlace(target, "q1", -320)

        assertEquals("找不到同一条消息就回顶部", 0, place.index)
        assertEquals("偏移一并归零，不带着旧视口的量", 0, place.offset)
        assertTrue("落点绝不是末尾", place.index < target.lastIndex)
    }

    /** 没有锚点消息（点击那一刻列表还是空的）或新表为空：一律回顶部。 */
    @Test
    fun 锚点消息为空或新表为空_同样回顶部() {
        val target = unitsOf(snapshot("old-q"))

        assertEquals(RootAnchorPlace(0, 0), rootAnchorPlace(target, null, -50))
        assertEquals(RootAnchorPlace(0, 0), rootAnchorPlace(emptyList(), "q1", -50))
    }
}
