package com.namezx.nxchat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.db.MessageEntity

/**
 * 测什么：消息树的四个纯函数（路径 / 版本 / 挂分支 / 切版本）。
 *
 * 判据来自公开语义与合成样本：
 *  - 结构：chat-demo 的 `src/services/chat/branches.ts`（117 行）与 `history/toLocal.ts:238-271`；
 *  - 样本：按归档格式构造的两个会话（合成数据，含多版本分支与多根两种形状）。
 *
 * 消息列表的顺序约定与数据库一致：`createdAt ASC, ordinal ASC, id ASC`。
 * 下面构造夹具时用 `order` 递增的时间戳把「库里的顺序」直接写出来，读起来就是数据库读出来的样子。
 */
class MessageTreeTest {

    private val session = "5c0e8f3a-2b7d-4e61-9a34-7f1c2d9b6a10"
    private val multiRootSession = "6d2f9a1c-4e8b-4c72-b1a5-8e3c4f7d2b90"

    private fun message(
        id: String,
        order: Int,
        role: String = if (order % 2 == 0) "user" else "assistant",
        parentId: String? = null,
        selectedChildId: String? = null,
        text: String = "正文-$id",
        sessionId: String = session,
    ) = MessageEntity(
        id = id,
        sessionId = sessionId,
        role = role,
        text = text,
        createdAt = order.toLong(),
        ordinal = order.toLong(),
        parentId = parentId,
        selectedChildId = selectedChildId,
    )

    /**
     * 合成会话 `5c0e8f3a-2b7d-4e61-9a34-7f1c2d9b6a10` 的消息树（10 条，`current_message_id = 10`）：
     * ```
     * 1(USER) ─┬─ 2(ASSISTANT) ─ 3(USER) ─ 4(ASSISTANT) ─ 5(USER) ─┬─ 6
     *          │                                                   ├─ 8
     *          │                                                   └─ 10  ← current
     *          ├─ 7
     *          └─ 9
     * ```
     * 第 1 个提问有 3 个回答版本（2 / 7 / 9），第 3 个提问有 3 个版本（6 / 8 / 10），
     * 用户最后停在最早的 2 号版本上、第三轮停在最新的 10 号版本上。
     */
    private fun realBranchedTree(): MessageTree = MessageTree(
        messages = listOf(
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
        ),
        rootMessageId = "1",
    )

    private fun ids(messages: List<MessageEntity>) = messages.map { it.id }

    // ---------- 1. 线性老数据 → 单链 ----------

    /**
     * 迁移前的 v5 库、导入的线性老归档都长这样：有顺序、没有父子。
     * 规范化的结果必须等于「原来那条直线」：路径 = 全列表，每条消息的版本数恒为 1。
     */
    @Test
    fun 线性老数据_规范化后路径等于全列表且版本数恒为1() {
        val linear = MessageTree(
            messages = listOf(
                message("a", 0),
                message("b", 1),
                message("c", 2),
                message("d", 3),
            ),
            rootMessageId = null,
        )

        val normalized = linear.normalize()

        assertEquals("根必须是第一条", "a", normalized.rootMessageId)
        assertEquals(listOf("a", "b", "c", "d"), ids(normalized.visiblePath()))
        assertEquals("b 的父是 a", "a", normalized.messages[1].parentId)
        assertEquals("c 选中的子节点是 d", "d", normalized.messages[2].selectedChildId)
        assertNull("末条没有后续", normalized.messages.last().selectedChildId)

        val versions = normalized.versions()
        assertEquals(4, versions.size)
        normalized.messages.forEach { m ->
            assertEquals("单链上每个节点的版本数都是 1", 1, versions.getValue(m.id).count)
            assertEquals(0, versions.getValue(m.id).index)
            assertTrue("只有一个版本时不该显示切换器", !versions.getValue(m.id).switchable)
        }
    }

    /** 空会话：没有根也没有消息，路径为空，不许抛异常。 */
    @Test
    fun 空会话_路径为空() {
        val empty = MessageTree(emptyList(), null)

        assertEquals(emptyList<MessageEntity>(), empty.visiblePath())
        assertNull(empty.leafId)
        assertTrue(empty.normalize().messages.isEmpty())
    }

    // ---------- 2. 多版本会话 ----------

    @Test
    fun 分支会话_当前路径是根到叶子的那条链() {
        val tree = realBranchedTree()

        assertEquals(
            "样本里 current_message_id=10，回溯的路径就是这 6 条",
            listOf("1", "2", "3", "4", "5", "10"),
            ids(tree.visiblePath()),
        )
        assertEquals("路径末端就是导出时的 current_message_id", "10", tree.leafId)
    }

    @Test
    fun 真实分支会话_兄弟版本列表与当前序号() {
        val versions = realBranchedTree().versions()

        // 第 1 个提问（1）下挂了 3 个回答版本，用户停在最早的 2 号：1 / 3
        assertEquals(listOf("2", "7", "9"), versions.getValue("2").ids)
        assertEquals(0, versions.getValue("2").index)
        assertEquals("1 / 3", versions.getValue("2").display)
        assertEquals(listOf("2", "7", "9"), versions.getValue("7").ids)
        assertEquals("2 / 3", versions.getValue("7").display)
        assertEquals("3 / 3", versions.getValue("9").display)

        // 第三个提问（5）下挂了 3 个版本（6 / 8 / 10），用户停在最新的 10 号：3 / 3
        assertEquals(listOf("6", "8", "10"), versions.getValue("10").ids)
        assertEquals("3 / 3", versions.getValue("10").display)
        assertEquals("1 / 3", versions.getValue("6").display)

        // 单版本的位置不显示切换器（上游 BranchSwitcher.tsx:28-55 的 ids.length <= 1 就不渲染）
        assertTrue(!versions.getValue("1").switchable)
        assertTrue(!versions.getValue("3").switchable)
        assertEquals("4 只有自己一个版本", listOf("4"), versions.getValue("4").ids)
    }

    /** 版本表算两遍、内容没变时必须原样返回上一份（TS 用这个技巧避免流式正文更新时重绘历史）。 */
    @Test
    fun 版本表内容没变时复用上一份() {
        val tree = realBranchedTree()
        val first = tree.versions()
        val second = tree.versions(first)

        assertSame("内容没变应当返回同一个对象", first, second)

        val changed = MessageTree(
            messages = tree.messages + message("11", 10, parentId = "5"),
            rootMessageId = "1",
        )
        val third = changed.versions(first)
        assertTrue("新增了兄弟版本，必须重算", third !== first)
        assertEquals("4 / 4", third.getValue("11").display)
    }

    // ---------- 3. 切换版本 ----------

    @Test
    fun 切到另一个版本后路径重建_切回去深层选择还在() {
        val tree = realBranchedTree()

        // 切到第 1 个提问的第三个版本（9）：它没有后续，路径就到这里
        val switched = tree.selectVersion("9")
        assertEquals(listOf("1", "9"), ids(switched.visiblePath()))
        assertEquals("2 / 3 … 3 / 3", "3 / 3", switched.versions().getValue("9").display)

        // 再切回原来的 2 号：3 → 4 → 5 → 10 这条深层选择必须原样恢复
        val restored = switched.selectVersion("2")
        assertEquals(listOf("1", "2", "3", "4", "5", "10"), ids(restored.visiblePath()))

        // 切版本不改正文：三条版本的正文各自保留
        assertEquals("正文-2", restored.messages.first { it.id == "2" }.text)
        assertEquals("正文-7", restored.messages.first { it.id == "7" }.text)
        assertEquals("正文-9", restored.messages.first { it.id == "9" }.text)
    }

    @Test
    fun 切到不在当前路径上的节点会被拒绝() {
        val tree = realBranchedTree()
        // 先切到 7：当前路径变成 1 → 7，3 与 4 都不在路径上了
        val switched = tree.selectVersion("7")
        assertEquals(listOf("1", "7"), ids(switched.visiblePath()))

        // 4 的父（3）不在当前路径上：拒绝，树必须原样返回
        assertSame(switched, switched.selectVersion("4"))
        // 不存在的 id 同样拒绝
        assertSame(switched, switched.selectVersion("不存在"))

        // 而 2 的父（1）在路径上：允许切回
        assertEquals(listOf("1", "2", "3", "4", "5", "10"), ids(switched.selectVersion("2").visiblePath()))
    }

    /** 左右箭头：`onSelect(index - 1)` / `onSelect(index + 1)`，两端越界不动。 */
    @Test
    fun 按相对位置切版本_两端越界不动() {
        val tree = realBranchedTree()

        assertEquals(listOf("1", "2", "3", "4", "5", "8"), ids(tree.selectSibling("10", -1).visiblePath()))
        assertEquals(listOf("1", "2", "3", "4", "5", "6"), ids(tree.selectSibling("10", -2).visiblePath()))
        assertSame(tree, tree.selectSibling("10", -3))
        assertSame(tree, tree.selectSibling("10", 1))
        assertEquals(listOf("1", "7"), ids(tree.selectSibling("2", 1).visiblePath()))
    }

    // ---------- 4. 追加新兄弟版本 ----------

    /**
     * 重新生成的核心语义：老回答一条都不删，新版本自动成为当前。
     * 多个版本可以挂在同一个提问下，失败的回答同样占一个版本位。
     */
    @Test
    fun 追加新兄弟版本_新版本自动成为当前且老版本原样保留() {
        val tree = realBranchedTree()
        val before = tree.visiblePath()
        val regenerated = message("11", 10, role = "assistant", parentId = "5", text = "新回答")

        val after = tree.appendBranch("5", regenerated)

        assertEquals("新版本必须自动成为当前", listOf("1", "2", "3", "4", "5", "11"), ids(after.visiblePath()))
        assertEquals("第 3 个提问现在有 4 个版本", "4 / 4", after.versions().getValue("11").display)
        assertEquals(listOf("6", "8", "10", "11"), after.versions().getValue("11").ids)
        // 老版本一个字都没变
        after.messages.filter { it.id in listOf("6", "8", "10") }.forEach { message ->
            val original = tree.messages.first { it.id == message.id }
            assertEquals(original.text, message.text)
            assertNull("老版本本来就没有后续，追加兄弟不许给它接上", message.selectedChildId)
        }
        // 路径上原有的前 5 条完全没动
        assertEquals(ids(before.dropLast(1)), ids(after.visiblePath().dropLast(1)))
    }

    /** 在一段旧版本上继续提问：新提问挂到当前停住的那个节点下面，主线原样留着。 */
    @Test
    fun 在旧版本上继续提问_挂到该版本下且主线不变() {
        val tree = realBranchedTree().selectVersion("7")
        val followUp = message("11", 10, role = "user", parentId = "7", text = "接着问")

        val forked = tree.appendBranch("7", followUp)
        assertEquals(listOf("1", "7", "11"), ids(forked.visiblePath()))

        // 切回 2 号版本，原来的 3→4→5→10 这条主线还在
        assertEquals(listOf("1", "2", "3", "4", "5", "10"), ids(forked.selectVersion("2").visiblePath()))
        // 再切回 7 号，刚才挂上去的追问也还在
        assertEquals(listOf("1", "7", "11"), ids(forked.selectVersion("7").visiblePath()))
    }

    @Test
    fun 追加一批消息_按顺序串成链() {
        val empty = MessageTree(emptyList(), null)

        val tree = empty.appendBranch(
            null,
            listOf(
                message("u1", 0, role = "user", text = "问"),
                message("a1", 1, role = "assistant", text = "答"),
            ),
        )

        assertEquals("u1", tree.rootMessageId)
        assertEquals(listOf("u1", "a1"), ids(tree.visiblePath()))
        assertEquals("u1", tree.messages[1].parentId)
        assertEquals("a1", tree.messages[0].selectedChildId)
        assertNull(tree.messages[1].selectedChildId)
    }

    // ---------- 5. 多根会话 ----------

    /**
     * 多根会话来自「两个根」（第一条被删/改过的历史残留）。
     * 路径只走当前根，另一条根整棵不出现——这也是官方行为：`current_message_id` 只串其中一条。
     * 当前根由规则 R 现算（叶子 = ordinal 最大的 6，上溯到根 3），不再返回 null 退化成整张表。
     */
    @Test
    fun 多根会话_路径只走当前根() {
        val messages = listOf(
            message("1", 0, role = "user", sessionId = multiRootSession),
            message("2", 1, parentId = "1", sessionId = multiRootSession),
            message("3", 2, role = "user", sessionId = multiRootSession, selectedChildId = "4"),
            message("4", 3, parentId = "3", sessionId = multiRootSession, selectedChildId = "5"),
            message("5", 4, role = "user", parentId = "4", sessionId = multiRootSession, selectedChildId = "6"),
            message("6", 5, parentId = "5", sessionId = multiRootSession),
        )

        val tree = MessageTree.fromMessages(messages)
        assertEquals("多根时规则 R 认最新链的根", "3", tree.rootMessageId)
        // 规则 R 只选默认根；根内路径跟 selectedChildId 走，所以这里不把叶子写死进 currentLeafId
        assertNull(tree.currentLeafId)
        assertEquals(listOf("3", "4", "5", "6"), ids(tree.visiblePath()))
        // 另一个根 1 与它的子树还在表里（不许丢），只是不在当前路径上
        assertEquals(6, tree.messages.size)
        assertTrue("另一条根不在路径上", tree.visiblePath().none { it.id in listOf("1", "2") })
    }

    @Test
    fun 唯一根时自动认根() {
        val tree = MessageTree.fromMessages(realBranchedTree().messages)

        assertEquals("1", tree.rootMessageId)
        assertEquals(listOf("1", "2", "3", "4", "5", "10"), ids(tree.visiblePath()))
    }

    /** 坏数据成环时停下而不是死循环：界面宁可少一条，不许卡死。 */
    @Test
    fun 选中的子节点成环时不死循环() {
        val cyclic = MessageTree(
            messages = listOf(
                message("1", 0, role = "user", selectedChildId = "2"),
                message("2", 1, parentId = "1", selectedChildId = "1"),
            ),
            rootMessageId = "1",
        )

        assertEquals(listOf("1", "2"), ids(cyclic.visiblePath()))
    }
}
