package com.namezx.nxchat.data.db

/**
 * 内部 stop_reason 的取值：前四个是 Messages 协议的 stop_reason，后两个来自 Chat 协议
 * finish_reason 的原样透传（Chat 的 stop/length/content_filter/tool_calls 已映射成前四个）。
 *
 * 抓成常量而不是到处写字符串：拼错一个字不会报错，只会让判定静默落进 else 分支，
 * 表现为「被截断的回答也被当成完成品」，界面上完全看不出来。
 */
object StopReason {
    /** 模型自己说完了。 */
    const val END_TURN = "end_turn"

    /** 撞到输出上限被服务端截断：内容是真的半截，不能当成完成品。 */
    const val MAX_TOKENS = "max_tokens"

    /** 模型停下来要求调用工具；正文本身是完整的。 */
    const val TOOL_USE = "tool_use"

    /** 内容安全拒绝。 */
    const val REFUSAL = "refusal"

    /** Chat 协议的中止原因：服务端主动中止，正文没写完。 */
    const val ABORTED = "aborted"

    /** Chat 协议的服务端资源不足原因：同样意味着正文没写完。 */
    const val INSUFFICIENT_SYSTEM_RESOURCE = "insufficient_system_resource"
}

/**
 * stop_reason → 消息状态（对应 chat-demo toArchive.ts:184-198 的 replyStatus）。
 *
 * | stop_reason | 状态 |
 * | --- | --- |
 * | end_turn | FINISHED |
 * | tool_use | FINISHED（只有 max_tokens 记为未完成，其余正常结束都算完成）|
 * | max_tokens | INCOMPLETE |
 * | aborted / insufficient_system_resource | INCOMPLETE（Chat 协议的中止/资源不足，正文没写完）|
 * | refusal | CONTENT_FILTER |
 * | null / 未知值 | FINISHED（收到了 message_stop，只是服务端没给原因）|
 *
 * 未知值不另立状态：容错策略是「认不出来的不猜」，而这一轮确实正常收到了
 * message_stop，按完成处理。
 */
internal fun statusOfStopReason(stopReason: String?): String = when (stopReason) {
    StopReason.MAX_TOKENS,
    StopReason.ABORTED,
    StopReason.INSUFFICIENT_SYSTEM_RESOURCE,
    -> MessageStatus.INCOMPLETE
    StopReason.REFUSAL -> MessageStatus.CONTENT_FILTER
    else -> MessageStatus.FINISHED
}

/**
 * 一条流式回复的收尾状态。
 *
 * 判定顺序有意如此：
 *  1. 用户点了停止 —— 这一轮是被主动掐掉的，不管上一帧 stop_reason 说过什么；
 *  2. 本地/线路错误 —— 同理，没走完就不该记成完成；
 *  3. 收到了 message_stop —— 只有这种情况才轮到 stop_reason 区分「说完」与「被截断」；
 *  4. 其余（EOF、连接被掐）—— 内容可能不完整。
 */
internal fun statusOfReply(
    stopReason: String?,
    sawMessageStop: Boolean,
    stopped: Boolean,
    hasError: Boolean,
): String = when {
    stopped -> MessageStatus.STOPPED
    hasError -> MessageStatus.FAILED
    sawMessageStop -> statusOfStopReason(stopReason)
    else -> MessageStatus.INCOMPLETE
}

/**
 * 能进下一轮上下文的消息。
 *
 * 只认 FINISHED 的助手消息：被截断（INCOMPLETE）、被拦截（CONTENT_FILTER）、
 * 失败（FAILED）、用户停止（STOPPED）的半截回答塞回上下文，会让下一轮回答跟着跑偏，
 * 而且服务端还会按整段重新计费。
 *
 * 用户消息不判断状态：它本来就不存在「没生成完」这回事；空正文一律丢掉，
 * 服务端会拒绝 content 为空的 message。
 */
internal fun historyMessages(messages: List<MessageEntity>, excludeId: String): List<MessageEntity> =
    messages
        .filter { it.id != excludeId }
        .filter { it.role == "user" || it.role == "assistant" }
        .filter { it.text.isNotBlank() }
        .filter { it.role == "user" || it.status == MessageStatus.FINISHED }
