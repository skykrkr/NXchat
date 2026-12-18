package com.namezx.nxchat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.db.MessageEntity

/**
 * 测什么：**多根会话**（同一会话里有不止一条 `parentId == null` 的根）下，「当前可见路径」永远只有一条链。
 *
 * 为什么专门测：多根会话（两条根、都是提问）；`current_message_id` 在样本里
 * 都落在第二条根那条链上。以前 `MessageTree.fromMessages` 在「根不唯一」时返回 null，`visiblePath()`
 * 就退化成整张表——界面把两段对话并排画出来，发送与重新生成还会把两条根一起发给模型
 * （即「上下文污染」）。导入带多根的包就会触发。
 *
 * 判据：
 *  - 口径：当前路径 = `current_message_id` 沿 `parent_id` 上溯到的祖先链（1.3）；
 *  - 规则 R：`current_message_id` 缺失时取 id 最大（ordinal 最大）那条消息上溯到的根，
 *    与样本中的实际当前路径一致（2.3）；
 *  - 8 个多根会话的形状一律是「根 1 提问 + 回答 2、根 3 提问 + 回答 4…」，旧根仍然在库里（2.2）。
 *
 * 消息列表的顺序约定与数据库一致：`ordinal ASC, createdAt ASC, id ASC`。
 */
class MessageTreeMultiRootTest {

    private fun message(
        id: String,
        order: Int,
        role: String = if (order % 2 == 0) "user" else "assistant",
        parentId: String? = null,
        selectedChildId: String? = null,
        sessionId: String = "session-1",
    ) = MessageEntity(
        id = id,
        sessionId = sessionId,
        role = role,
        text = "正文-$id",
        createdAt = order.toLong(),
        ordinal = order.toLong(),
        parentId = parentId,
        selectedChildId = selectedChildId,
    )

    private fun ids(messages: List<MessageEntity>) = messages.map { it.id }

    /**
     * 多根样本 `6d2f9a1c-4e8b-4c72-b1a5-8e3c4f7d2b90` 的形状（14 条里取前 6 条，结构一样）：
     * ```
     * 1(USER) ─ 2(ASSISTANT)          ← 旧根整棵，2 条
     * 3(USER) ─ 4(ASSISTANT) ─ 5(USER) ─ 6(ASSISTANT)   ← 当前链，4 条
     * ```
     * 旧根没有 `selectedChildId`（导入只沿当前路径写），当前链沿途都有。
     */
    private fun officialShaped(): List<MessageEntity> = listOf(
        message("1", 0, role = "user"),
        message("2", 1, parentId = "1"),
        message("3", 2, role = "user", selectedChildId = "4"),
        message("4", 3, parentId = "3", selectedChildId = "5"),
        message("5", 4, role = "user", parentId = "4", selectedChildId = "6"),
        message("6", 5, parentId = "5"),
    )

    /** 多根会话的形状：两条根各带一条回答，`current_message_id` 在第二条根的回答上。 */
    private fun officialTwoTurnShaped(): List<MessageEntity> = listOf(
        message("1", 0, role = "user"),
        message("2", 1, parentId = "1"),
        message("3", 2, role = "user", selectedChildId = "4"),
        message("4", 3, parentId = "3"),
    )

    // ---------- ① 多根：只返回叶子所在那条链 ----------

    @Test
    fun 多根两条链_只返回叶子所在那条链() {
        val messages = officialShaped()

        val tree = MessageTree.fromMessages(messages)

        assertEquals("规则 R：最新链的根是 3（官方 8/8 都是新根）", "3", tree.rootMessageId)
        // 默认根由规则 R 选，根内路径仍按 selectedChildId 向下；currentLeafId 不是给规则 R 写死的叶子
        assertNull("默认路径不钉死叶子，版本切换才能改到 selectedChildId 指向的那条", tree.currentLeafId)
        assertEquals(listOf("3", "4", "5", "6"), ids(tree.visiblePath()))
        assertEquals("旧根那条链不在路径上", "6", tree.leafId)
        assertEquals("旧根与它的回答都在库里，一条都没丢", 6, tree.messages.size)
    }

    @Test
    fun 官方两轮形状_多根时只显示第二条根那条链() {
        val tree = MessageTree.fromMessages(officialTwoTurnShaped())

        assertEquals("3", tree.rootMessageId)
        assertEquals(listOf("3", "4"), ids(tree.visiblePath()))
        assertTrue("旧根（1、2）不许进当前路径", tree.visiblePath().none { it.id in listOf("1", "2") })
    }

    // ---------- ② 多根 + 叶子在旧根链上：返回旧根链，不是最新链 ----------

    @Test
    fun 多根且叶子在旧根链_返回旧根链而不是最新链() {
        val messages = officialShaped()

        // 归档 / 库里记的 current_message_id = 2（旧根的回答），根由这条链唯一决定
        val tree = MessageTree.fromMessages(messages, currentLeafId = "2")

        assertEquals("根跟着叶子走，不是规则 R 的最新根", "1", tree.rootMessageId)
        assertEquals("2", tree.currentLeafId)
        assertEquals(listOf("1", "2"), ids(tree.visiblePath()))
        assertTrue("最新那条链这时候不许出现", tree.visiblePath().none { it.id in listOf("3", "4", "5", "6") })
    }

    @Test
    fun 官方两轮形状_叶子在旧根链时返回旧根那两条() {
        val tree = MessageTree.fromMessages(officialTwoTurnShaped(), currentLeafId = "2")

        assertEquals("1", tree.rootMessageId)
        assertEquals(listOf("1", "2"), ids(tree.visiblePath()))
    }

    // ---------- ③ 叶子失效：退回规则 R 的单链，绝不返回整张表 ----------

    @Test
    fun 叶子指向不存在的消息_退回规则R单链且不返回整张表() {
        val messages = officialShaped()

        val tree = MessageTree.fromMessages(messages, currentLeafId = "不存在")

        assertEquals("失效叶子当作没给，走规则 R", "3", tree.rootMessageId)
        assertEquals(listOf("3", "4", "5", "6"), ids(tree.visiblePath()))
        assertTrue("整张表有 6 条，路径只有 4 条", tree.visiblePath().size < 6)
        assertTrue("旧根不许混进路径", tree.visiblePath().none { it.id == "1" })
    }

    @Test
    fun 叶子指向已删消息_同样只给一条链() {
        val messages = officialShaped()

        // 叶子曾经是 6，但 6 被删掉了（表里没有 7 号）
        val tree = MessageTree.fromMessages(messages, currentLeafId = "7")

        assertEquals("3", tree.rootMessageId)
        assertEquals(listOf("3", "4", "5", "6"), ids(tree.visiblePath()))
    }

    // ---------- ④ 单根会话：行为与以前完全一致 ----------

    /** 多版本会话的形状：单根 1，一条当前路径 + 多个回答版本。 */
    private fun singleRootBranched(): List<MessageEntity> = listOf(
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

    @Test
    fun 单根会话_路径与以前完全一致() {
        val tree = MessageTree.fromMessages(singleRootBranched())

        assertEquals("唯一根", "1", tree.rootMessageId)
        assertNull("单根会话不需要叶子提示，路径照 selectedChildId 走", tree.currentLeafId)
        assertEquals(listOf("1", "2", "3", "4", "5", "10"), ids(tree.visiblePath()))
        assertEquals("路径末端就是 current_message_id", "10", tree.leafId)
    }

    @Test
    fun 单根会话_叶子提示有效时也走同一条链() {
        val tree = MessageTree.fromMessages(singleRootBranched(), currentLeafId = "10")

        assertEquals("1", tree.rootMessageId)
        assertEquals(listOf("1", "2", "3", "4", "5", "10"), ids(tree.visiblePath()))
    }

    // ---------- ⑤ 线性老数据不能被误判成「多根」 ----------

    /**
     * 迁移前的 v5 库、导入的线性老归档：每行都没有父指针、也没有选中子节点——每条看起来都像根，
     * 但它不是多根会话，必须留给 [MessageTree.normalize] 串成单链（否则路径只剩最后一条）。
     */
    @Test
    fun 线性老数据_不按多根处理而是串成单链() {
        val rows = listOf(
            message("a", 0),
            message("b", 1),
            message("c", 2),
            message("d", 3),
        )

        assertNull("一条父指针都没有 = 老数据，交给 normalize()", MessageTree.fromMessages(rows).rootMessageId)

        val normalized = MessageTree.fromMessages(rows).normalize()
        assertEquals("a", normalized.rootMessageId)
        assertEquals(listOf("a", "b", "c", "d"), ids(normalized.visiblePath()))
    }

    // ---------- ⑥ 坏数据：父指针成环时停下，不死循环 ----------

    @Test
    fun 父指针成环时不死循环() {
        val rows = listOf(
            message("1", 0, role = "user", parentId = "2"),
            message("2", 1, parentId = "1"),
        )

        val tree = MessageTree.fromMessages(rows)

        assertNull("一条根都没有", tree.rootMessageId)
        assertEquals("兜底链也只有一个方向，重复的节点只出现一次", 2, tree.visiblePath().size)
    }
}
