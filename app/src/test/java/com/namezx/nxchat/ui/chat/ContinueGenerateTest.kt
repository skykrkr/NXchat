package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.data.db.StoredThinkingParts

/**
 * 测什么：「停止之后可以继续生成」里**可以纯函数判定**的那几条。
 *
 * 为什么值得测：这三条错了都不会报错，只会在真机上表现成「按钮该出现没出现 / 出现了却点不动 /
 * 续写把前半截吃掉」——前两条靠肉眼在几十条历史里翻，第三条更糟：不会崩，只会悄悄丢内容。
 *
 * 接口口径（`api-docs.deepseek.com` 的「继续生成」）：请求的消息列表以那条未完成的 assistant
 * 消息结尾，服务端只回新增部分；所以「续写 = 写回同一行、不产生新版本」是数据层的硬约束。
 */
class ContinueGenerateTest {

    private val session = "s1"
    private var clock = 0L

    private fun message(
        id: String,
        role: String,
        parentId: String? = null,
        text: String = "正文-$id",
        status: String = MessageStatus.FINISHED,
        thinking: String = "",
        thinkingSeconds: Int? = null,
    ) = MessageEntity(
        id = id,
        sessionId = session,
        role = role,
        text = text,
        createdAt = ++clock,
        status = status,
        parentId = parentId,
        thinking = thinking,
        thinkingSeconds = thinkingSeconds,
    )

    /** 一条提问 + 一条（被停止的）回答，父指针串成链。 */
    private fun stoppedConversation(status: String = MessageStatus.STOPPED): List<MessageEntity> =
        listOf(
            message("q1", "user", parentId = null, text = "写一首诗"),
            message("a1", "assistant", parentId = "q1", text = "秋风起，", status = status),
        )

    // ---------- ① 入口判据：只有「被停止 / 被截断」且是最后一条 ----------

    @Test
    fun `被用户停止的回复可以继续`() {
        assertTrue(
            canContinue(
                status = MessageStatus.STOPPED,
                hasText = true,
                isLastMessage = true,
                busy = false,
            ),
        )
    }

    @Test
    fun `被输出上限截断的回复可以继续`() {
        assertTrue(
            canContinue(
                status = MessageStatus.INCOMPLETE,
                hasText = true,
                isLastMessage = true,
                busy = false,
            ),
        )
    }

    @Test
    fun `正常说完的回复不给继续入口`() {
        assertFalse(
            canContinue(
                status = MessageStatus.FINISHED,
                hasText = true,
                isLastMessage = true,
                busy = false,
            ),
        )
    }

    @Test
    fun `失败与被拒答的回复不给继续入口`() {
        for (status in listOf(MessageStatus.FAILED, MessageStatus.CONTENT_FILTER, MessageStatus.WIP)) {
            assertFalse(
                "状态 $status 不该出现继续生成",
                canContinue(status = status, hasText = true, isLastMessage = true, busy = false),
            )
        }
    }

    @Test
    fun `没有正文的回复不给继续入口_那是重新生成`() {
        assertFalse(
            canContinue(
                status = MessageStatus.STOPPED,
                hasText = false,
                isLastMessage = true,
                busy = false,
            ),
        )
    }

    @Test
    fun `不在当前分支末端的回答不给继续入口`() {
        assertFalse(
            canContinue(
                status = MessageStatus.STOPPED,
                hasText = true,
                isLastMessage = false,
                busy = false,
            ),
        )
    }

    @Test
    fun `流式期间不给继续入口`() {
        assertFalse(
            canContinue(
                status = MessageStatus.STOPPED,
                hasText = true,
                isLastMessage = true,
                busy = true,
            ),
        )
    }

    // ---------- ② 续写计划：写回同一条消息、上下文以它结尾 ----------

    @Test
    fun `续写计划不新建消息行_写回被停止的那条`() {
        val path = stoppedConversation()
        val plan = planContinue(path, "a1")
        assertEquals("a1", plan?.target?.id)
        // prior 里只有它之前的那条提问：容器自己不能出现在「之前的历史」里
        assertEquals(listOf("q1"), plan?.prior?.map { it.id })
    }

    @Test
    fun `续写计划拒绝非末端的消息`() {
        val path = stoppedConversation() + message("a2", "assistant", parentId = "q1", text = "另写一句")
        assertNull("中间那条不能续写：服务端会把它当上下文末尾", planContinue(path, "a1"))
    }

    @Test
    fun `续写计划拒绝正常说完的回答`() {
        val path = stoppedConversation(status = MessageStatus.FINISHED)
        assertNull(planContinue(path, "a1"))
    }

    @Test
    fun `续写计划拒绝空正文与用户消息`() {
        val empty = listOf(
            message("q1", "user", text = "写一首诗"),
            message("a1", "assistant", parentId = "q1", text = "", status = MessageStatus.STOPPED),
        )
        assertNull(planContinue(empty, "a1"))
        assertNull(planContinue(stoppedConversation(), "q1"))
    }

    // ---------- ③ 续写时的思考分段：旧段不丢、新段接在后面 ----------

    @Test
    fun `续写把旧思考分段原样留在前面_新段接在后面`() {
        val stored = StoredThinkingParts(
            parts = listOf("先想第一步。", "再想第二步。"),
            blocks = listOf(0, 2),
        )
        val blocks = ThinkingBlocks(stored.parts, stored.blocks)
        // 续写请求的块号整体后移（这里 offset = 2 + 1 = 3），否则会并进旧段
        assertTrue("旧段占用的最大块号是 2", blocks.maxBlock == 2)
        blocks.accept(blocks.maxBlock + 1, "继续想。")

        assertEquals("先想第一步。再想第二步。继续想。", blocks.whole)
        assertEquals(3, blocks.parts.size)
        assertEquals(listOf(0, 2, 3), blocks.blockIndexes)
        // 落盘编码必须仍然自洽（段拼起来 = 整串、段数 = 块号数），否则读取端会退回整串一段
        assertEquals("v1|6,6,4|0,2,3", blocks.storedParts)
    }

    @Test
    fun `续写拿到的是整串旧思考时旧内容一个字都不丢`() {
        // 库里没有分段边界（老数据）：整串当一段灌进去，然后接新段
        val blocks = ThinkingBlocks(listOf("旧的一整段思考。"))
        blocks.accept(blocks.maxBlock + 1, "新的一步。")
        assertEquals("旧的一整段思考。新的一步。", blocks.whole)
        assertEquals(listOf(0, 1), blocks.blockIndexes)
    }

    @Test
    fun `没有续写基数时行为与全新回复一致`() {
        val blocks = ThinkingBlocks()
        assertEquals(-1, blocks.maxBlock)
        blocks.accept(0, "第一步")
        blocks.accept(1, "第二步")
        assertEquals("第一步第二步", blocks.whole)
        assertEquals(listOf(0, 1), blocks.blockIndexes)
    }

    // ---------- ④ 续写的请求形状：最后一条必须是 assistant 前缀 ----------

    @Test
    fun `续写请求以那条半截回答结尾_内容原样`() {
        val plan = planContinue(stoppedConversation(), "a1")!!
        val history = plan.prior.map { com.namezx.nxchat.net.ChatMessage(it.role, it.text) } +
            com.namezx.nxchat.net.ChatMessage(plan.target.role, plan.target.text)
        assertEquals("assistant", history.last().role)
        assertEquals("秋风起，", history.last().content)
        // 前面几轮不变（服务端只回新增部分，前缀本身不能改一个字）
        assertEquals(listOf("user"), history.dropLast(1).map { it.role })
    }

    /** 「继续生成」按钮文案：界面与这条断言必须同源。 */
    @Test
    fun `继续生成用的是界面文案`() {
        assertEquals("继续生成", CONTINUE_LABEL)
    }

    // ---------- ⑤ 续写了却什么都没回来：不能静默 ----------

    /**
     * 实际场景：一条已经写到结论的回答被停止后续写，服务端回 `end_turn`
     * 但一个字都没再吐；界面上与点之前一模一样，用户以为按钮没反应。
     * 所以「有没有新增」必须自己判——这是判定表的三种边界。
     */
    @Test
    fun `续写什么都没回来_空串也算空白也算`() {
        assertTrue(
            "一个字都没回",
            continueGainedNothing(added = "", finished = true, hasError = false, stopped = false),
        )
        assertTrue(
            "只回了空白与换行（拼进正文就是看不见的脏数据）",
            continueGainedNothing(added = " \n\n\t　\r\n", finished = true, hasError = false, stopped = false),
        )
    }

    @Test
    fun `续写回来了正文就不算空`() {
        assertFalse(
            "有正文",
            continueGainedNothing(added = "结论：就这样。", finished = true, hasError = false, stopped = false),
        )
        assertFalse(
            "首尾带空白但有字，仍然算有内容",
            continueGainedNothing(added = "\n 好 ", finished = true, hasError = false, stopped = false),
        )
    }

    @Test
    fun `不是正常结束的场景不算「续不动」`() {
        assertFalse(
            "用户自己点的停止：不该弹「这条消息无法继续生成」",
            continueGainedNothing(added = "", finished = true, hasError = false, stopped = true),
        )
        assertFalse(
            "服务端报错：错误行已经说了原因",
            continueGainedNothing(added = "", finished = true, hasError = true, stopped = false),
        )
        assertFalse(
            "没收到 message_stop（进程被杀 / 切走会话）：那叫断流，不叫续不动",
            continueGainedNothing(added = "", finished = false, hasError = false, stopped = false),
        )
    }

    /** 续写无新增时的提示文案：与这条断言必须同源。 */
    @Test
    fun `续不动的提示用界面文案`() {
        assertEquals("这条消息无法继续生成", CONTINUE_EMPTY_HINT)
    }
}
