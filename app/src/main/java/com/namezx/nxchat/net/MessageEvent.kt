package com.namezx.nxchat.net

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Messages API 流式事件的解析（移植自开源 chat-demo 的 `parseEvent.ts`，MIT）。
 *
 * 为什么在运行时逐字段校验而不是直接用 @Serializable 反序列化：
 * 上游实现刻意只校验「消费这条事件所需」的字段，其余原样放过；反序列化遇到一个新字段类型不符
 * 会整条事件抛异常，一条坏帧就打断整段回答。这里按同一思路做结构判断，认不出来的事件静默丢弃。
 */
sealed interface MessageStreamEvent {
    /** [usage] 来自 message.usage；服务端不给就是 null，不猜。 */
    data class MessageStart(val id: String, val model: String, val usage: TokenUsage? = null) : MessageStreamEvent
    data class ContentBlockStart(val index: Int, val block: OutputBlock) : MessageStreamEvent
    data class ContentBlockDelta(val index: Int, val delta: BlockDelta) : MessageStreamEvent
    data class ContentBlockStop(val index: Int) : MessageStreamEvent

    /** [usage] 来自事件自身的 usage；这段通常只带 output_tokens。 */
    data class MessageDelta(val stopReason: String, val usage: TokenUsage? = null) : MessageStreamEvent

    /** 正常结束的唯一信号：只有它才算「服务端说完了」。 */
    data object MessageStop : MessageStreamEvent
}

/** content_block_start 携带的初始块；正文、思考、服务端工具各一路，其余归 [Other]。 */
sealed interface OutputBlock {
    data class Text(val text: String) : OutputBlock
    data class Thinking(val thinking: String, val signature: String?) : OutputBlock

    /**
     * 服务端工具块（调用 / 搜索结果 / 阅读结果），已按官方规则校验过字段。
     * 为什么包一层而不是直接在 OutputBlock 里开三个分支：界面与累积层只认 [ToolBlock] 这一套类型，
     * 解析出来的形状只此一份，不必在两个包之间转换一次。
     */
    data class Tool(val block: ToolBlock) : OutputBlock

    /** 认得出类型但本轮不消费的块（客户端 tool_use）；保留类型名只为日志与排错。 */
    data class Other(val type: String) : OutputBlock
}

sealed interface BlockDelta {
    data class Text(val text: String) : BlockDelta
    data class Thinking(val thinking: String) : BlockDelta

    /** 思考块的签名，只在把思考块回传给服务端时有用，界面不展示。 */
    data class Signature(val signature: String) : BlockDelta

    /**
     * 引用定位（`citations_delta`）：服务端用结构化字段下发引用，指向本轮搜索命中的网页。
     * 三个字段缺失或类型不符时按「不存在」记为 null，不丢整条事件；来源匹配只靠 [url]。
     */
    data class Citation(
        val url: String?,
        val title: String? = null,
        val citedText: String? = null,
    ) : BlockDelta
}

internal object MessageEventParser {

    /** 官方允许的终止原因；出现别的值说明契约变了，按「不认识」丢弃，不猜。 */
    private val STOP_REASONS = setOf("end_turn", "max_tokens", "tool_use", "refusal")

    /** 本轮不消费但属于合法契约的块，遇到时不要当成坏帧。 */
    private val OTHER_BLOCK_TYPES = setOf("tool_use")

    /** 上游允许的工具名（types.ts:51）与调用所属能力 kind（types.ts:30-35）。 */
    private val SERVER_TOOL_NAMES = setOf(TOOL_WEB_SEARCH, TOOL_READ_URL)
    private val TOOL_KINDS = setOf("search", "deep_search", "read_link", "image_search", "deep_image_search")

    /** 搜索结果块的 kind（types.ts:85）比调用少 read_link 一项。 */
    private val SEARCH_RESULT_KINDS = setOf("search", "deep_search", "image_search", "deep_image_search")

    /** 阅读结果块的 kind（types.ts:111）。 */
    private val FETCH_RESULT_KINDS = setOf("read_link", "deep_search")

    /** 解析一条事件；返回 null 表示这条事件不认识或字段不足，调用方应当跳过。 */
    fun read(value: JsonElement?): MessageStreamEvent? {
        val obj = value as? JsonObject ?: return null
        return when (obj.str("type")) {
            "message_start" -> {
                val message = obj["message"] as? JsonObject ?: return null
                MessageStreamEvent.MessageStart(
                    message.str("id").orEmpty(),
                    message.str("model").orEmpty(),
                    usageOf(message["usage"]),
                )
            }
            "content_block_start" -> {
                val index = obj.index() ?: return null
                val block = readBlock(obj["content_block"]) ?: return null
                MessageStreamEvent.ContentBlockStart(index, block)
            }
            "content_block_delta" -> {
                val index = obj.index() ?: return null
                val delta = readDelta(obj["delta"]) ?: return null
                MessageStreamEvent.ContentBlockDelta(index, delta)
            }
            "content_block_stop" -> {
                val index = obj.index() ?: return null
                MessageStreamEvent.ContentBlockStop(index)
            }
            "message_delta" -> {
                val delta = obj["delta"] as? JsonObject ?: return null
                val stopReason = delta.str("stop_reason")
                if (stopReason == null || stopReason !in STOP_REASONS) return null
                MessageStreamEvent.MessageDelta(stopReason, usageOf(obj["usage"]))
            }
            "message_stop" -> MessageStreamEvent.MessageStop
            // ping 与未识别事件静默丢弃：它们不影响后续正文，也不影响正常结束
            else -> null
        }
    }

    private fun readBlock(value: JsonElement?): OutputBlock? {
        val obj = value as? JsonObject ?: return null
        val type = obj.str("type") ?: return null
        return when (type) {
            "text" -> obj.str("text")?.let { OutputBlock.Text(it) }
            "thinking" -> obj.str("thinking")?.let { OutputBlock.Thinking(it, obj.str("signature")) }
            // 三个服务端工具块：上游 parseEvent.ts:50-140 逐个校验自己消费的字段，认不出来就整块丢
            "server_tool_use" -> readToolCall(obj)?.let { OutputBlock.Tool(it) }
            "web_search_tool_result" -> readSearchOutcome(obj)?.let { OutputBlock.Tool(it) }
            "web_fetch_tool_result" -> readReadOutcome(obj)?.let { OutputBlock.Tool(it) }
            else -> if (type in OTHER_BLOCK_TYPES) OutputBlock.Other(type) else null
        }
    }

    /**
     * server_tool_use（上游 parseEvent.ts:50-83）：id / name / kind / input 四样齐全才认，
     * input 还按 action 分四种形状逐字段校验（types.ts:37-43）。
     */
    private fun readToolCall(obj: JsonObject): ToolBlock.Call? {
        val id = obj.str("id") ?: return null
        val name = obj.str("name")?.takeIf { it in SERVER_TOOL_NAMES } ?: return null
        val kind = obj.str("kind")?.takeIf { it in TOOL_KINDS } ?: return null
        val input = obj["input"] as? JsonObject ?: return null
        val action = input.str("action") ?: return null
        return when (action) {
            "search" -> {
                val queries = input["queries"] as? JsonArray ?: return null
                if (!queries.all { it is JsonPrimitive && it.isString }) return null
                ToolBlock.Call(
                    id, name, kind, action,
                    queries = queries.map { (it as JsonPrimitive).content },
                )
            }
            "open_page", "read_link" -> {
                val url = input.str("url") ?: return null
                ToolBlock.Call(id, name, kind, action, url = url)
            }
            "find_in_page" -> {
                val url = input.str("url") ?: return null
                val pattern = input.str("pattern") ?: return null
                ToolBlock.Call(id, name, kind, action, url = url, pattern = pattern)
            }
            // 四种 server_tool_use 动作之外的值：契约变了，按不认识丢弃
            else -> null
        }
    }

    /**
     * web_search_tool_result（上游 parseEvent.ts:84-113）：块只要求 tool_use_id / kind / content 数组，
     * 单条结果字段不合规则只丢那一条，不让整块作废（官方 content.filter 的语义）。
     */
    private fun readSearchOutcome(obj: JsonObject): ToolBlock.SearchOutcome? {
        val toolUseId = obj.str("tool_use_id") ?: return null
        val kind = obj.str("kind")?.takeIf { it in SEARCH_RESULT_KINDS } ?: return null
        val content = obj["content"] as? JsonArray ?: return null
        var error: String? = null
        val hits = ArrayList<SearchHit>(content.size)
        for (item in content) {
            val el = item as? JsonObject ?: continue
            when (el.str("type")) {
                "web_search_tool_result_error" -> error = el.str("error_code") ?: continue
                "web_search_result" -> {
                    val url = el.str("url") ?: continue
                    val title = el.str("title") ?: continue
                    // 上游对这些字段只要求「缺失或字符串」（parseEvent.ts:107-110），类型不符的单条丢掉
                    val optional = el.nullableStrings(SEARCH_RESULT_OPTIONAL) ?: continue
                    hits += SearchHit(
                        title = title,
                        url = url,
                        snippet = optional["snippet"].orEmpty(),
                        siteName = optional["site_name"],
                        siteIcon = optional["site_icon"],
                        pageAge = optional["page_age"],
                    )
                }
                else -> Unit
            }
        }
        return ToolBlock.SearchOutcome(toolUseId, kind, error, hits)
    }

    /**
     * web_fetch_tool_result（上游 parseEvent.ts:114-140）：content 要么是错误项，要么是 web_fetch_result。
     * 失败时只有 error_code，成功时才有 url / 标题；签名原样留给累积层存盘。
     */
    private fun readReadOutcome(obj: JsonObject): ToolBlock.ReadOutcome? {
        val toolUseId = obj.str("tool_use_id") ?: return null
        val kind = obj.str("kind")?.takeIf { it in FETCH_RESULT_KINDS } ?: return null
        val content = obj["content"] as? JsonObject ?: return null
        val signature = obj.str("signature")
        when (content.str("type")) {
            "web_fetch_tool_result_error" -> {
                val code = content.str("error_code") ?: return null
                return ToolBlock.ReadOutcome(toolUseId, kind, error = code, signature = signature)
            }
            "web_fetch_result" -> {
                val url = content.str("url") ?: return null
                val document = content["content"] as? JsonObject ?: return null
                // 上游 types.ts:88-99：title 与 published_at 都允许为 null（缺省即 null），
                // 只要求「缺失、null 或字符串」。把它们当必填会让「没有发布时间的页面」整块丢失，
                // 界面上就少一条浏览记录——而浏览行只靠 url 就能画。
                val docFields = document.nullableStrings(listOf("title")) ?: return null
                val outerFields = content.nullableStrings(listOf("published_at")) ?: return null
                return ToolBlock.ReadOutcome(
                    toolUseId,
                    kind,
                    url,
                    docFields["title"],
                    outerFields["published_at"],
                    signature,
                )
            }
            else -> return null
        }
    }

    private fun readDelta(value: JsonElement?): BlockDelta? {
        val obj = value as? JsonObject ?: return null
        return when (obj.str("type")) {
            "text_delta" -> obj.str("text")?.let { BlockDelta.Text(it) }
            "thinking_delta" -> obj.str("thinking")?.let { BlockDelta.Thinking(it) }
            "signature_delta" -> obj.str("signature")?.let { BlockDelta.Signature(it) }
            // citations_delta：citation 不是对象就算坏帧；里面的字段各自可缺，类型不符按缺处理
            "citations_delta" -> {
                val citation = obj["citation"] as? JsonObject ?: return null
                BlockDelta.Citation(
                    url = citation.str("url"),
                    title = citation.str("title"),
                    citedText = citation.str("cited_text"),
                )
            }
            // input_json_delta 等其余增量不消费
            else -> null
        }
    }
}

private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * 上游 isNullableString 的判据（parseEvent.ts:13）：缺失或 JSON null 算「没有」，字符串算值，
 * 其它类型（数字、对象、数组）算非法——返回 null 表示这一项非法，调用方据此丢掉整条结果。
 */
private fun JsonObject.nullableStrings(keys: List<String>): Map<String, String?>? {
    val out = HashMap<String, String?>(keys.size)
    for (key in keys) {
        val element = this[key]
        out[key] = when {
            element == null || element is JsonNull -> null
            else -> {
                val primitive = element as? JsonPrimitive ?: return null
                if (!primitive.isString) return null
                primitive.content
            }
        }
    }
    return out
}

/** 一条搜索结果里允许缺失的字段（types.ts:57-73）。 */
private val SEARCH_RESULT_OPTIONAL = listOf("snippet", "site_name", "site_icon", "page_age")

/** index 必须是非负整数：分块索引错乱说明流已不可信，宁可丢这条也不要拼错位置。 */
private fun JsonObject.index(): Int? =
    (this["index"] as? JsonPrimitive)?.takeIf { !it.isString }?.content
        ?.toIntOrNull()
        ?.takeIf { it >= 0 }

/**
 * 解析 usage 对象（message_start 的 message.usage / message_delta 的 usage）。
 *
 * 各字段可能只出现一部分：message_start 带输入侧（含缓存两项），message_delta 带输出侧。
 * 四个字段一个都没有就返回 null——「服务端没说」和「说了 0」是两件事，
 * 混成一个 0 会让导出看起来有真实用量。
 *
 * 缓存两项必须解析：累计 token 口径 = input + cache_creation + cache_read + output，
 * 只读 input/output 会把命中缓存的那部分上下文整段漏掉。
 */
private fun usageOf(value: JsonElement?): TokenUsage? {
    val obj = value as? JsonObject ?: return null
    val input = obj.int("input_tokens")
    val cacheCreation = obj.int("cache_creation_input_tokens")
    val cacheRead = obj.int("cache_read_input_tokens")
    val output = obj.int("output_tokens")
    return if (input == null && output == null && cacheCreation == null && cacheRead == null) {
        null
    } else {
        TokenUsage(input, output, cacheCreation, cacheRead)
    }
}

private fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
