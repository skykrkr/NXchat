package com.namezx.nxchat.net

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * 「继续生成」单独走 Chat Completions beta + 对话前缀续写（Beta）。
 *
 * 为什么只给续写开这条路：Anthropic 兼容的 Messages 接口文档没有 `prefix` 字段，实测加它也不生效，
 * 服务端会间歇从段首/开头重写前文；Chat Completions 的 beta 接口要求把最后一条 assistant 消息的
 * `prefix` 设为 true，实测能强制模型从半截回答处接着写。普通发送与重新生成继续走旧路径，不受影响。
 *
 * 带图片/文档附件的 flash 会话也走这条路：历史 user 消息里的附件映射成 Chat 的
 * `{"type":"file","file_id":"…"}` 块，直接复用 Files API 上传得到的 `file_id`（图片与文档同形），
 * 不重传、不转 base64。
 *
 * 本文件只放协议相关的纯逻辑（请求 JSON 构造、路径选择、SSE 解码、字段换算），
 * 网络调用在 [ApiClient.continueChat]；这样这些判据可以脱离网络单测。
 */

/**
 * 只有 deepseek-flash 走 Chat 路径，带不带图片/文档附件都一样。
 *
 * 为什么按模型设闸：
 *  - deepseek-v4-pro 在 Chat 协议下不接受 `latest_reminder` 角色（会 400），也不支持图像理解，
 *    所以 v4-pro 保留旧的 Anthropic 路径与已实测能用的拼接口径；
 *  - 附件不再影响路径选择：Chat 的 `file` 块可以直接引用 Files API 的 `file_id`
 *    （同一账号跨 API 家族通用），图片与文档统一映射成 `file` 块，见 [chatContentOf]。
 */
@Suppress("UNUSED_PARAMETER")
internal fun shouldContinueViaChat(model: String, messages: List<ChatMessage>): Boolean =
    model == MODEL_FLASH

/**
 * Chat 续写请求里的一条消息：只有 role 与 content，最后一条 assistant 带 `prefix: true`。
 *
 * [content] 按消息形态取两种 JSON 值：
 *  - 纯文本消息（system / latest_reminder / assistant / 不带附件的 user）是 JSON 字符串，不带 files 字段；
 *  - 带附件的 user 消息是内容块数组：先按顺序放 `{"type":"file","file_id":"…"}`，文字非空时末尾再放
 *    `{"type":"text","text":"…"}`（见 [chatContentOf]）。
 * 旧的 Anthropic image/document 块不会出现在这里。
 * `prefix` 为 null 时整个键不出现（[appJson] 的 explicitNulls = false），历史 assistant 消息不带它。
 */
@Serializable
internal data class ChatContinueMessage(
    val role: String,
    val content: JsonElement,
    val prefix: Boolean? = null,
)

/**
 * 把一条历史消息的正文与附件拼成 Chat 请求里的 `content`。
 *
 * 只映射 user 消息的附件：Anthropic Files API 上传得到的 `file_id` 在 Chat 里统一用
 * `{"type":"file","file_id":"…"}` 引用（图片与文档都叫 file 块，不再区分 image/document），
 * 先文件块、后文字块；文字为空时只有文件块；多个附件保持原顺序。
 * 其它角色一律保持纯文本字符串：
 *  - assistant 消息带图片/文件块会被服务端按 400 拒绝；
 *  - system 与 latest_reminder 的语义要求原文不变。
 */
private fun chatContentOf(message: ChatMessage): JsonElement {
    if (message.role != ROLE_USER || message.files.isEmpty()) return JsonPrimitive(message.content)
    val blocks = ArrayList<JsonElement>(message.files.size + 1)
    message.files.forEach { file ->
        blocks += buildJsonObject {
            put("type", JsonPrimitive("file"))
            put("file_id", JsonPrimitive(file.source.file_id))
        }
    }
    if (message.content.isNotEmpty()) {
        blocks += buildJsonObject {
            put("type", JsonPrimitive("text"))
            put("text", JsonPrimitive(message.content))
        }
    }
    return JsonArray(blocks)
}

/**
 * POST /beta/chat/completions 的续写请求体。
 *
 * 为什么不带 tools / max_tokens：续写不声明联网工具；输出上限照服务端默认（非思考 8K），
 * 写死一个数只会在上限更小时把回答悄悄截断。思考固定关闭（续写只接半句话，不需要再想一轮），
 * `safety_check` 只在开启审核时出现，关掉时整个键消失（协议没有「关闭」这个取值）。
 */
@Serializable
internal data class ChatContinueRequest(
    val model: String,
    val stream: Boolean = true,
    val thinking: ThinkingConfig = ThinkingConfig("disabled"),
    val safety_check: SafetyCheck? = null,
    val messages: List<ChatContinueMessage>,
)

/**
 * 把 Chat 续写要发的消息拼成协议形态：system 非空白时放第一位，随后原样保留 history 的顺序与角色
 * （`latest_reminder` 留在原位），只有最后一条 assistant 消息加 `prefix: true`。
 *
 * 元信息与正文一个字都不改：同一份 history 只是换一种协议形态发出去，重放语义不变。
 */
internal fun continueChatMessages(system: String?, history: List<ChatMessage>): List<ChatContinueMessage> {
    val messages = ArrayList<ChatContinueMessage>(history.size + 1)
    if (!system.isNullOrBlank()) {
        messages += ChatContinueMessage(role = "system", content = JsonPrimitive(system))
    }
    val lastAssistant = history.indexOfLast { it.role == "assistant" }
    history.forEachIndexed { index, message ->
        messages += ChatContinueMessage(
            role = message.role,
            content = chatContentOf(message),
            prefix = if (index == lastAssistant) true else null,
        )
    }
    return messages
}

/** 组装 Chat 续写请求体（纯函数，单测直接断言 JSON）。 */
internal fun buildContinueChatRequest(
    model: String,
    system: String?,
    history: List<ChatMessage>,
    safetyCheck: Boolean,
): ChatContinueRequest = ChatContinueRequest(
    model = model,
    safety_check = if (safetyCheck) SafetyCheck() else null,
    messages = continueChatMessages(system, history),
)

/** 序列化 Chat 续写请求体；真正发出去的字节与单测断言的是同一份。 */
internal fun encodeContinueChatRequest(request: ChatContinueRequest): String =
    appJson.encodeToString(ChatContinueRequest.serializer(), request)

/** 抓包元信息：续写固定关思考、不带工具，`hasFiles` 按历史实际是否带附件填，认证恒为 Bearer。 */
internal fun chatContinueDumpMeta(model: String, history: List<ChatMessage> = emptyList()): ChatDumpMeta = ChatDumpMeta(
    path = CHAT_CONTINUE_PATH,
    model = model,
    thinking = false,
    tools = emptyList(),
    hasFiles = history.any { it.files.isNotEmpty() },
    bearerAuth = true,
)

/** 正常结束标记：Chat 流以 `data: [DONE]` 收尾，不是 JSON 对象。 */
internal const val CHAT_DONE_MARK = "[DONE]"

/**
 * 把 Chat 的 `finish_reason` 映射成内部 stop_reason。
 *
 * 映射表：stop→end_turn、length→max_tokens、content_filter→refusal、tool_calls→tool_use；
 * 其余原样透传（如 aborted / insufficient_system_resource），由收尾状态判定按「未写完」处理。
 * 不认识的值也不猜成正常完成——内部判定表里只把明确列出的值归为截断。
 */
internal fun mapChatFinishReason(reason: String): String = when (reason) {
    "stop" -> "end_turn"
    "length" -> "max_tokens"
    "content_filter" -> "refusal"
    "tool_calls" -> "tool_use"
    else -> reason
}

/**
 * 把 Chat 响应的 `usage` 换算成内部 [TokenUsage]。
 *
 * 字段对应（Chat 协议报告缓存命中，和 Messages 的 `cache_read_input_tokens` 是两个名字）：
 *  - outputTokens = completion_tokens；
 *  - cacheRead = prompt_cache_hit_tokens，缺失时回退 prompt_tokens_details.cached_tokens；
 *  - inputTokens = prompt_cache_miss_tokens（内部语义就是「未命中缓存的输入」），缺失时若
 *    prompt_tokens 与命中量都有则用 prompt_tokens - 命中量，再否则用 prompt_tokens；
 *  - cacheCreation = null：Chat 协议没有对应字段，不编造 0。
 *
 * 输入或输出缺一侧就整体返回 null（不补 0）；只要一侧缺失，上层保持「未知」而不是记成 0。
 */
internal fun tokenUsageOfChat(usage: JsonObject?): TokenUsage? {
    if (usage == null) return null
    val prompt = usage.num("prompt_tokens")
    val completion = usage.num("completion_tokens")
    val hit = usage.num("prompt_cache_hit_tokens")
        ?: (usage["prompt_tokens_details"] as? JsonObject)?.num("cached_tokens")
    val miss = usage.num("prompt_cache_miss_tokens")
        ?: (if (prompt != null && hit != null) (prompt - hit).coerceAtLeast(0) else null)
        ?: prompt
    if (miss == null || completion == null) return null
    return TokenUsage(
        inputTokens = miss,
        outputTokens = completion,
        cacheCreation = null,
        cacheRead = hit,
    )
}

/**
 * Chat Completions 流式块的解码器：喂入 [SseEvent]，吐出要交给上层的 [StreamEvent] 列表并保留状态。
 *
 * 与 Anthropic 事件解析分开写，因为协议形态完全不同：每帧只有 `data: {...}`、没有 event 名，
 * 文本增量在 `choices[0].delta.content`，结束靠 `data: [DONE]`，`usage` 在最后一块的顶层。
 * 状态（[stopReason] / [usage] / [done]）跨帧保留：finish_reason 可能出现在中间块，usage 只在最终块。
 *
 * 容错照旧路径：坏帧、非对象 JSON、空 choices 一律跳过不打断回答；错误帧（`event: error` 或
 * `{"error":{"message":...}}`）抛 [ApiError.Stream]；读到 EOF 还没见到 `[DONE]` 由 [endOfStream] 抛
 * [ApiError.Interrupted]（与旧路径缺 message_stop 同义）。
 */
internal class ChatContinueDecoder {

    /** 已记录的服务端结束原因（已映射成内部 stop_reason）。 */
    var stopReason: String? = null
        private set

    /** 最近一次带 `usage` 对象的块换算出的用量；输入/输出不全时为 null。 */
    var usage: TokenUsage? = null
        private set

    /** 是否已收到 `data: [DONE]`。 */
    var done: Boolean = false
        private set

    fun read(sse: SseEvent): List<StreamEvent> {
        if (done) return emptyList()
        if (sse.event == ERROR_EVENT_NAME) {
            throw ApiError.Stream(sse.data.ifBlank { "服务端返回错误帧" })
        }
        if (sse.data.trim() == CHAT_DONE_MARK) {
            done = true
            return listOf(StreamEvent.Finished(stopReason, usage))
        }
        // 解析失败的帧直接跳过：保活、心跳、非 JSON 内容都不该打断回答
        val payload = runCatching { appJson.parseToJsonElement(sse.data) }.getOrNull() ?: return emptyList()
        errorMessageOf(payload)?.let { throw ApiError.Stream(it) }
        val json = payload as? JsonObject ?: return emptyList()
        return readChunk(json)
    }

    /** 读到 EOF 时调用：没见到 `[DONE]` 说明连接在结束前断了，按中断处理。 */
    fun endOfStream() {
        if (!done) throw ApiError.Interrupted()
    }

    private fun readChunk(json: JsonObject): List<StreamEvent> {
        // usage 只在非 null 时取：中间块常见 "usage": null，不能让它把已有值覆盖成「未知」
        (json["usage"] as? JsonObject)?.let { usage = tokenUsageOfChat(it) }
        val choice = (json["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return emptyList()
        choice.str("finish_reason")?.let { stopReason = mapChatFinishReason(it) }
        val delta = choice["delta"] as? JsonObject ?: return emptyList()
        val events = ArrayList<StreamEvent>(2)
        // 本路径固定关思考，预期没有 reasoning_content；真有就按块 0 原样交给思考累积层
        delta.str("reasoning_content")?.takeIf { it.isNotEmpty() }?.let {
            events += StreamEvent.Thinking(it, 0)
        }
        // 首个块常见 content: ""，必须跳过；非空内容一字不改（含前导/尾随空白与词中续写）
        delta.str("content")?.takeIf { it.isNotEmpty() }?.let {
            events += StreamEvent.Text(it)
        }
        return events
    }
}

/** Chat 流里错误帧的 event 名；协议里正常帧不带 event 名。 */
private const val ERROR_EVENT_NAME = "error"

private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.num(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
