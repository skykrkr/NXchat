package com.namezx.nxchat.data.db

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test
import com.namezx.nxchat.net.MessageEventParser
import com.namezx.nxchat.net.MessageStreamEvent

/**
 * 测什么：一条回复的收尾状态怎么定（data/db/ReplyOutcome.kt 的 statusOfReply / statusOfStopReason），
 * 以及哪些消息能进下一轮上下文（historyMessages）。
 *
 * 为什么值得单测：
 *  - 改之前只看「有没有收到 message_stop」，而被输出上限截断的回复同样会收到 message_stop，
 *    于是半截回答被记成 FINISHED，接着还会被当完整上下文发回服务端——静默错值，界面上看不出来；
 *  - 这条判定决定「下一轮带什么上下文」，错了会连带多花钱、答非所问；
 *  - 判定本身不碰数据库、不碰安卓，可以纯 JVM 跑，所以把它抽成纯函数而不是留在 ViewModel 里。
 *
 * 上游对照表：chat-demo toArchive.ts:184-198 的 replyStatus。
 */
class ReplyOutcomeTest {

    // ---------- stop_reason → 状态 ----------

    @Test
    fun `end_turn 是正常说完`() {
        assertEquals(MessageStatus.FINISHED, statusOfStopReason(StopReason.END_TURN))
    }

    @Test
    fun `max_tokens 是被截断 不能记成完成`() {
        assertEquals(MessageStatus.INCOMPLETE, statusOfStopReason(StopReason.MAX_TOKENS))
    }

    @Test
    fun `refusal 是内容安全拒绝`() {
        assertEquals(MessageStatus.CONTENT_FILTER, statusOfStopReason(StopReason.REFUSAL))
    }

    @Test
    fun `tool_use 正文是完整的 按官方算完成`() {
        assertEquals(MessageStatus.FINISHED, statusOfStopReason(StopReason.TOOL_USE))
    }

    @Test
    fun `Chat 协议的中止与资源不足说明正文没写完 归未完成`() {
        assertEquals(MessageStatus.INCOMPLETE, statusOfStopReason(StopReason.ABORTED))
        assertEquals(MessageStatus.INCOMPLETE, statusOfStopReason(StopReason.INSUFFICIENT_SYSTEM_RESOURCE))
        assertEquals(MessageStatus.INCOMPLETE, statusOfStopReason("aborted"))
        assertEquals(MessageStatus.INCOMPLETE, statusOfStopReason("insufficient_system_resource"))
        // 仍然只认列出的取值：别的陌生值照旧按完成
        assertEquals(MessageStatus.FINISHED, statusOfStopReason("something_new"))
    }

    @Test
    fun `服务端没给原因时按完成处理 与官方 done 分支一致`() {
        assertEquals(MessageStatus.FINISHED, statusOfStopReason(null))
        // 契约外的陌生取值也不猜：不另立状态，落到完成
        assertEquals(MessageStatus.FINISHED, statusOfStopReason("something_new"))
    }

    // ---------- 四种收尾路径的优先级 ----------

    @Test
    fun `用户主动停止优先于服务端说过的任何原因`() {
        val status = statusOfReply(
            stopReason = StopReason.END_TURN,
            sawMessageStop = true,
            stopped = true,
            hasError = false,
        )
        assertEquals(MessageStatus.STOPPED, status)
    }

    @Test
    fun `线路报错优先于 stop_reason`() {
        val status = statusOfReply(
            stopReason = StopReason.MAX_TOKENS,
            sawMessageStop = true,
            stopped = false,
            hasError = true,
        )
        assertEquals(MessageStatus.FAILED, status)
    }

    @Test
    fun `正常收到 message_stop 且 end_turn 才是 FINISHED`() {
        val status = statusOfReply(
            stopReason = StopReason.END_TURN,
            sawMessageStop = true,
            stopped = false,
            hasError = false,
        )
        assertEquals(MessageStatus.FINISHED, status)
    }

    @Test
    fun `被截断的一轮落 INCOMPLETE`() {
        val status = statusOfReply(
            stopReason = StopReason.MAX_TOKENS,
            sawMessageStop = true,
            stopped = false,
            hasError = false,
        )
        assertEquals(MessageStatus.INCOMPLETE, status)
    }

    @Test
    fun `EOF 没见到 message_stop 仍是 INCOMPLETE`() {
        val status = statusOfReply(
            stopReason = null,
            sawMessageStop = false,
            stopped = false,
            hasError = false,
        )
        assertEquals(MessageStatus.INCOMPLETE, status)
    }

    // ---------- 线路 → 状态的联调（用真实报文格式，不经网络） ----------

    @Test
    fun `报文里的 message_delta stop_reason 一路传到状态判定`() {
        val payload = Json.parseToJsonElement(
            """{"type":"message_delta","delta":{"stop_reason":"max_tokens"},"usage":{"output_tokens":4096}}""",
        )
        val event = MessageEventParser.read(payload)
        val stopReason = (event as? MessageStreamEvent.MessageDelta)?.stopReason
        assertEquals(StopReason.MAX_TOKENS, stopReason)
        assertEquals(MessageStatus.INCOMPLETE, statusOfStopReason(stopReason))
    }

    // ---------- 谁能进下一轮上下文 ----------

    private fun msg(
        id: String,
        role: String,
        text: String,
        status: String = MessageStatus.FINISHED,
    ) = MessageEntity(
        id = id,
        sessionId = "s1",
        role = role,
        text = text,
        createdAt = 0L,
        status = status,
    )

    @Test
    fun `INCOMPLETE 的助手消息不进上下文`() {
        val history = historyMessages(
            listOf(
                msg("u1", "user", "问题"),
                msg("a1", "assistant", "被截断的半截回答", MessageStatus.INCOMPLETE),
            ),
            excludeId = "pending",
        )
        assertEquals(listOf("u1"), history.map { it.id })
    }

    @Test
    fun `停止 失败 被拦截 未完成 一律不进上下文`() {
        val dropped = listOf(
            MessageStatus.STOPPED,
            MessageStatus.FAILED,
            MessageStatus.CONTENT_FILTER,
            MessageStatus.INCOMPLETE,
            MessageStatus.WIP,
            MessageStatus.CONTEXT_LENGTH_EXCEEDED,
            MessageStatus.TIMEOUT,
        )
        for (status in dropped) {
            val history = historyMessages(
                listOf(
                    msg("u1", "user", "问题"),
                    msg("a1", "assistant", "回答", status),
                ),
                excludeId = "",
            )
            assertEquals("状态 $status 不该进上下文", listOf("u1"), history.map { it.id })
        }
    }

    @Test
    fun `FINISHED 的助手消息与用户消息一起进上下文`() {
        val history = historyMessages(
            listOf(
                msg("u1", "user", "问题一"),
                msg("a1", "assistant", "回答一"),
                msg("u2", "user", "问题二"),
            ),
            excludeId = "",
        )
        assertEquals(listOf("u1", "a1", "u2"), history.map { it.id })
    }

    @Test
    fun `空正文与被排除的当前回复都不进上下文`() {
        val history = historyMessages(
            listOf(
                msg("u1", "user", "问题"),
                msg("a1", "assistant", "   "),
                msg("a2", "assistant", "正在生成的这条"),
            ),
            excludeId = "a2",
        )
        assertEquals(listOf("u1"), history.map { it.id })
    }
}
