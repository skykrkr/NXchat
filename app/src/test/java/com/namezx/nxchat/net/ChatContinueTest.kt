package com.namezx.nxchat.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 测什么：继续生成切到 Chat Completions beta + 对话前缀续写（Beta）后的纯逻辑：
 * 请求 JSON 形状、路径选择、Chat SSE 解码（空首帧 / 前导空白 / finish_reason / usage / [DONE] / 错误帧）、
 * 以及抓包元信息与 usage 原文。
 *
 * 为什么这么测：这条路径的错误都不会抛异常，只会静默发错字段或拼错正文
 * （不带 prefix → 服务端又从开头重写；把空 content 当正文发 → 屏上多出空段；usage 算错 → 缓存量记错），
 * 所以直接用 JSON 原文与确定性输入钉住。
 */
class ChatContinueTest {

    private fun sse(data: String, event: String = "message") =
        SseEvent(event = event, data = data, lastEventId = "")

    private fun chatJson(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject

    private fun requestJson(
        model: String = MODEL_FLASH,
        system: String? = "你是助手",
        history: List<ChatMessage>,
        safetyCheck: Boolean = true,
    ): String = encodeContinueChatRequest(
        buildContinueChatRequest(model = model, system = system, history = history, safetyCheck = safetyCheck),
    )

    private fun sampleHistory(): List<ChatMessage> = listOf(
        ChatMessage(ROLE_LATEST_REMINDER, "2026-12-19,星期六,示例市,App,中文"),
        ChatMessage(ROLE_USER, "这种食物为什么受欢迎？"),
        ChatMessage("assistant", "因为这种食物口感丰富，"),
        ChatMessage(ROLE_LATEST_REMINDER, "2026-12-19,星期六,示例市,App,中文"),
        ChatMessage(ROLE_USER, "继续写"),
        ChatMessage("assistant", "而且种类很多，比如红富士 and"),
    )

    // ---------- ① 请求 JSON 形状 ----------

    @Test
    fun `system 非空白时放 messages 第一位且原文不变`() {
        val system = "该助手为DeepSeek。\n第二行：中文不转义。"
        val json = chatJson(requestJson(system = system, history = listOf(ChatMessage("user", "你好"), ChatMessage("assistant", "你好…"))))
        val messages = json["messages"]!!.jsonArray
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals(system, messages[0].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals(3, messages.size)
        // 原文里的中文不应被转成 \uXXXX
        assertTrue(json.toString().contains("该助手为DeepSeek"))
        assertFalse(json.toString().contains("\\u"))
    }

    @Test
    fun `system 为 null 或空白时不放 system 消息`() {
        for (system in listOf(null, "", "   \n\t ")) {
            val json = chatJson(requestJson(system = system, history = listOf(ChatMessage("user", "你好"), ChatMessage("assistant", "你好…"))))
            val messages = json["messages"]!!.jsonArray
            assertEquals(2, messages.size)
            assertEquals("user", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
            assertFalse(json.toString().contains("\"system\""))
        }
    }

    @Test
    fun `latest_reminder 位置与原文不变`() {
        val history = sampleHistory()
        val messages = chatJson(requestJson(history = history))["messages"]!!.jsonArray
        // 第一位是补的 system，其余逐条对应 history（含两条 latest_reminder 的原位置）
        assertEquals(listOf("system", "latest_reminder", "user", "assistant", "latest_reminder", "user", "assistant"), messages.map { it.jsonObject["role"]!!.jsonPrimitive.content })
        for (index in history.indices) {
            assertEquals(history[index].role, messages[index + 1].jsonObject["role"]!!.jsonPrimitive.content)
            assertEquals(history[index].content, messages[index + 1].jsonObject["content"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun `只有最后一条 assistant 带 prefix 其余历史 assistant 不带`() {
        val raw = requestJson(history = sampleHistory())
        val messages = chatJson(raw)["messages"]!!.jsonArray
        // 历史 assistant 在下标 3 与 6（0 是 system）
        assertFalse(messages[3].jsonObject.containsKey("prefix"))
        val last = messages[6].jsonObject
        assertEquals("assistant", last["role"]!!.jsonPrimitive.content)
        assertEquals("而且种类很多，比如红富士 and", last["content"]!!.jsonPrimitive.content)
        assertTrue(last["prefix"]!!.jsonPrimitive.boolean)
        // 全文只出现一次 prefix
        assertEquals(1, Regex("\"prefix\"").findAll(raw).count())
    }

    @Test
    fun `请求体固定关思考且不带工具与 max_tokens`() {
        val raw = requestJson(history = sampleHistory())
        val json = chatJson(raw)
        assertEquals(MODEL_FLASH, json["model"]!!.jsonPrimitive.content)
        assertTrue(json["stream"]!!.jsonPrimitive.boolean)
        assertEquals("disabled", json["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertFalse(json.containsKey("tools"))
        assertFalse(json.containsKey("max_tokens"))
        assertFalse(raw.contains("tools"))
        assertFalse(raw.contains("max_tokens"))
    }

    @Test
    fun `开启审核带 safety_check high 关闭时整个键不出现`() {
        val on = chatJson(requestJson(history = sampleHistory(), safetyCheck = true))
        assertEquals("high", on["safety_check"]!!.jsonObject["level"]!!.jsonPrimitive.content)
        val offRaw = requestJson(history = sampleHistory(), safetyCheck = false)
        assertFalse(offRaw.contains("safety_check"))
        assertFalse(offRaw.contains("\"level\""))
    }

    // ---------- 附件 → Chat file 块 ----------

    @Test
    fun `图片附件映射为 Chat file 块且先文件后文字`() {
        val history = listOf(
            ChatMessage(ROLE_USER, "请看这张截图", files = listOf(FileBlockParam.of("file-api-img-1", isImage = true))),
            ChatMessage("assistant", "看到了，"),
        )
        val raw = requestJson(history = history)
        val content = chatJson(raw)["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
        assertEquals(2, content.size)
        assertEquals(chatJson("""{"type":"file","file_id":"file-api-img-1"}"""), content[0].jsonObject)
        assertEquals(chatJson("""{"type":"text","text":"请看这张截图"}"""), content[1].jsonObject)
        // 旧的 Anthropic 块形态与 files 字段都不该出现；中文不转义
        assertFalse(raw.contains("\"image\""))
        assertFalse(raw.contains("\"document\""))
        assertFalse(raw.contains("\"source\""))
        assertFalse(raw.contains("files"))
        assertTrue(raw.contains("请看这张截图"))
        assertFalse(raw.contains("\\u"))
    }

    @Test
    fun `文档附件同样映射为 file 块而不是 document 块`() {
        val history = listOf(
            ChatMessage(ROLE_USER, "总结一下这份文档", files = listOf(FileBlockParam.of("file-api-doc-1", isImage = false))),
            ChatMessage("assistant", "好的，"),
        )
        val raw = requestJson(history = history)
        val content = chatJson(raw)["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
        assertEquals(2, content.size)
        assertEquals(chatJson("""{"type":"file","file_id":"file-api-doc-1"}"""), content[0].jsonObject)
        assertEquals(chatJson("""{"type":"text","text":"总结一下这份文档"}"""), content[1].jsonObject)
        assertFalse(raw.contains("\"document\""))
        assertFalse(raw.contains("\"image\""))
    }

    @Test
    fun `附件提问文字为空时 content 只有文件块`() {
        val history = listOf(
            ChatMessage(ROLE_USER, "", files = listOf(FileBlockParam.of("file-api-img-2", isImage = true))),
            ChatMessage("assistant", "这是"),
        )
        val content = chatJson(requestJson(history = history))["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
        assertEquals(1, content.size)
        assertEquals(chatJson("""{"type":"file","file_id":"file-api-img-2"}"""), content[0].jsonObject)
    }

    @Test
    fun `多个附件按原顺序映射且只有带附件的那条 user 消息变成数组`() {
        val files = listOf(
            FileBlockParam.of("file-api-img-a", isImage = true),
            FileBlockParam.of("file-api-doc-b", isImage = false),
            FileBlockParam.of("file-api-img-c", isImage = true),
        )
        val history = listOf(
            ChatMessage(ROLE_LATEST_REMINDER, "2026-12-19,星期六,示例市,App,中文"),
            ChatMessage(ROLE_USER, "旧问题"),
            ChatMessage("assistant", "旧回答"),
            ChatMessage(ROLE_LATEST_REMINDER, "2026-12-19,星期六,示例市,App,中文"),
            ChatMessage(ROLE_USER, "对比这三份", files = files),
            ChatMessage("assistant", "第一份是"),
        )
        val raw = requestJson(history = history)
        val messages = chatJson(raw)["messages"]!!.jsonArray
        // 0 system、1 latest_reminder、2 旧 user、3 旧 assistant、4 latest_reminder、6 末条 assistant 均为字符串
        for (index in listOf(0, 1, 2, 3, 4, 6)) {
            assertTrue("messages[$index] 应为纯文本", messages[index].jsonObject["content"]!!.jsonPrimitive.isString)
        }
        assertEquals("2026-12-19,星期六,示例市,App,中文", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("2026-12-19,星期六,示例市,App,中文", messages[4].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("旧问题", messages[2].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("旧回答", messages[3].jsonObject["content"]!!.jsonPrimitive.content)
        val content = messages[5].jsonObject["content"]!!.jsonArray
        assertEquals(4, content.size)
        assertEquals(
            listOf("file-api-img-a", "file-api-doc-b", "file-api-img-c"),
            content.take(3).map { it.jsonObject["file_id"]!!.jsonPrimitive.content },
        )
        assertTrue(content.take(3).all { it.jsonObject["type"]!!.jsonPrimitive.content == "file" })
        assertEquals(chatJson("""{"type":"text","text":"对比这三份"}"""), content[3].jsonObject)
        // prefix 仍只出现在最后一条 assistant 上，且其内容仍是纯文本字符串
        assertFalse(messages[3].jsonObject.containsKey("prefix"))
        assertTrue(messages[6].jsonObject["prefix"]!!.jsonPrimitive.boolean)
        assertEquals("第一份是", messages[6].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals(1, Regex("\"prefix\"").findAll(raw).count())
    }

    @Test
    fun `assistant 消息即使带 files 也保持纯文本字符串不映射成 file 块`() {
        val history = listOf(
            ChatMessage(ROLE_USER, "看图", files = listOf(FileBlockParam.of("file-api-img-9", isImage = true))),
            ChatMessage("assistant", "半截回答", files = listOf(FileBlockParam.of("file-api-attached-x", isImage = true))),
        )
        val raw = requestJson(history = history)
        val messages = chatJson(raw)["messages"]!!.jsonArray
        val last = messages[2].jsonObject
        assertTrue(last["content"]!!.jsonPrimitive.isString)
        assertEquals("半截回答", last["content"]!!.jsonPrimitive.content)
        assertTrue(last["prefix"]!!.jsonPrimitive.boolean)
        // assistant 的附件不会被塞进请求；user 的附件仍正常映射
        assertFalse(raw.contains("file-api-attached-x"))
        assertTrue(raw.contains("file-api-img-9"))
    }

    @Test
    fun `无附件时 content 仍为字符串且请求里不出现任何 file 块`() {
        val raw = requestJson(history = sampleHistory())
        val messages = chatJson(raw)["messages"]!!.jsonArray
        assertTrue(messages.all { it.jsonObject["content"]!!.jsonPrimitive.isString })
        assertFalse(raw.contains("\"file\""))
        assertFalse(raw.contains("file_id"))
        assertFalse(raw.contains("files"))
    }

    // ---------- ② 路径选择 ----------

    @Test
    fun `flash 且无附件走 Chat 路径`() {
        assertTrue(shouldContinueViaChat(MODEL_FLASH, sampleHistory()))
    }

    @Test
    fun `v4-pro 回退旧路径`() {
        assertFalse(shouldContinueViaChat(MODEL_PRO, sampleHistory()))
        assertFalse(shouldContinueViaChat("unknown-model", sampleHistory()))
        val withFiles = sampleHistory().toMutableList().also {
            it[1] = it[1].copy(files = listOf(FileBlockParam.of("f1", isImage = true)))
        }
        assertFalse(shouldContinueViaChat(MODEL_PRO, withFiles))
    }

    @Test
    fun `flash 带图片或文档附件也走 Chat 路径`() {
        val withUserImage = sampleHistory().toMutableList().also {
            it[1] = it[1].copy(files = listOf(FileBlockParam.of("f1", isImage = true)))
        }
        val withUserDoc = sampleHistory().toMutableList().also {
            it[4] = it[4].copy(files = listOf(FileBlockParam.of("f2", isImage = false)))
        }
        assertTrue(shouldContinueViaChat(MODEL_FLASH, withUserImage))
        assertTrue(shouldContinueViaChat(MODEL_FLASH, withUserDoc))
        val withTargetFile = sampleHistory().dropLast(1) +
            ChatMessage("assistant", "半截回答", files = listOf(FileBlockParam.of("f3", isImage = true)))
        assertTrue(shouldContinueViaChat(MODEL_FLASH, withTargetFile))
    }

    // ---------- ③ Chat SSE 解码：文本与空白 ----------

    @Test
    fun `空 content 的首帧被跳过 前导空格原样保留`() {
        val decoder = ChatContinueDecoder()
        assertTrue(
            decoder.read(sse("""{"choices":[{"index":0,"delta":{"role":"assistant","content":""},"finish_reason":null}]}""")).isEmpty(),
        )
        assertEquals(
            listOf(StreamEvent.Text(" sweet")),
            decoder.read(sse("""{"choices":[{"index":0,"delta":{"content":" sweet"},"finish_reason":null}]}""")),
        )
        assertEquals(
            listOf(StreamEvent.Text(" deep")),
            decoder.read(sse("""{"choices":[{"index":0,"delta":{"content":" deep"},"finish_reason":null}]}""")),
        )
    }

    @Test
    fun `多 delta 原样按到达顺序产出`() {
        val decoder = ChatContinueDecoder()
        val chunks = listOf(
            """{"choices":[{"index":0,"delta":{"content":" sweet"},"finish_reason":null}]}""" to " sweet",
            """{"choices":[{"index":0,"delta":{"content":", crisp pears"},"finish_reason":null}]}""" to ", crisp pears",
            """{"choices":[{"index":0,"delta":{"content":"喵. Green"},"finish_reason":null}]}""" to "喵. Green",
            """{"choices":[{"index":0,"delta":{"content":" apples"},"finish_reason":null}]}""" to " apples",
            """{"choices":[{"index":0,"delta":{"content":" are"},"finish_reason":null}]}""" to " are",
        )
        val out = ArrayList<StreamEvent>()
        for ((raw, expected) in chunks) {
            val events = decoder.read(sse(raw))
            assertEquals(listOf(StreamEvent.Text(expected)), events)
            out += events
        }
        val text = out.filterIsInstance<StreamEvent.Text>().joinToString("") { it.text }
        assertEquals(" sweet, crisp pears喵. Green apples are", text)
    }

    @Test
    fun `词中续写 esto 原样产出不加空格`() {
        val decoder = ChatContinueDecoder()
        val events = decoder.read(sse("""{"choices":[{"index":0,"delta":{"content":"esto"},"finish_reason":null}]}"""))
        assertEquals(listOf(StreamEvent.Text("esto")), events)
    }

    @Test
    fun `只有空白的正文增量也原样保留`() {
        val decoder = ChatContinueDecoder()
        assertEquals(
            listOf(StreamEvent.Text(" ")),
            decoder.read(sse("""{"choices":[{"index":0,"delta":{"content":" "},"finish_reason":null}]}""")),
        )
        assertEquals(
            listOf(StreamEvent.Text("\n")),
            decoder.read(sse("""{"choices":[{"index":0,"delta":{"content":"\n"},"finish_reason":null}]}""")),
        )
    }

    @Test
    fun `reasoning_content 原样走思考路径块号为零`() {
        val decoder = ChatContinueDecoder()
        assertEquals(
            listOf(StreamEvent.Thinking("先想一想", 0)),
            decoder.read(sse("""{"choices":[{"index":0,"delta":{"reasoning_content":"先想一想"},"finish_reason":null}]}""")),
        )
        // 空思考不产出事件
        assertTrue(
            decoder.read(sse("""{"choices":[{"index":0,"delta":{"reasoning_content":""},"finish_reason":null}]}""")).isEmpty(),
        )
    }

    // ---------- ④ finish_reason 映射与记录 ----------

    @Test
    fun `finish_reason 四种映射与其余透传`() {
        fun stopAfter(raw: String): String? {
            val decoder = ChatContinueDecoder()
            decoder.read(sse("""{"choices":[{"index":0,"delta":{},"finish_reason":"$raw"}]}"""))
            return decoder.stopReason
        }
        assertEquals("end_turn", stopAfter("stop"))
        assertEquals("max_tokens", stopAfter("length"))
        assertEquals("refusal", stopAfter("content_filter"))
        assertEquals("tool_use", stopAfter("tool_calls"))
        assertEquals("aborted", stopAfter("aborted"))
        assertEquals("insufficient_system_resource", stopAfter("insufficient_system_resource"))
        assertEquals("something_new", stopAfter("something_new"))
    }

    @Test
    fun `中间块的 finish_reason 也记录且不被后续 null 覆盖`() {
        val decoder = ChatContinueDecoder()
        decoder.read(sse("""{"choices":[{"index":0,"delta":{"content":"半"},"finish_reason":"length"}]}"""))
        assertEquals("max_tokens", decoder.stopReason)
        decoder.read(sse("""{"choices":[{"index":0,"delta":{"content":"截"},"finish_reason":null}]}"""))
        assertEquals("max_tokens", decoder.stopReason)
        val done = decoder.read(sse(CHAT_DONE_MARK))
        assertEquals(listOf(StreamEvent.Finished("max_tokens", null)), done)
    }

    // ---------- ⑤ usage 换算 ----------

    private fun usage(raw: String): TokenUsage? = tokenUsageOfChat(chatJson(raw))

    @Test
    fun `usage 完整字段按命中与未命中换算`() {
        val u = usage("""{"prompt_tokens":100,"completion_tokens":20,"prompt_cache_hit_tokens":30,"prompt_cache_miss_tokens":70}""")
        assertEquals(TokenUsage(inputTokens = 70, outputTokens = 20, cacheCreation = null, cacheRead = 30), u)
        // Chat 协议没有 cache_creation 字段：不编成 0
        assertNull(u!!.cacheCreation)
    }

    @Test
    fun `usage 缺 miss 时由 prompt 与 hit 相减`() {
        byHit("""{"prompt_tokens":100,"completion_tokens":20,"prompt_cache_hit_tokens":30}""", input = 70, output = 20, cacheRead = 30)
    }

    private fun byHit(raw: String, input: Int, output: Int, cacheRead: Int?) {
        assertEquals(TokenUsage(input, output, null, cacheRead), usage(raw))
    }

    @Test
    fun `usage 缺 hit 时回退 prompt_tokens_details`() {
        val u = usage("""{"prompt_tokens":100,"completion_tokens":20,"prompt_tokens_details":{"cached_tokens":40}}""")
        assertEquals(TokenUsage(inputTokens = 60, outputTokens = 20, cacheCreation = null, cacheRead = 40), u)
    }

    @Test
    fun `usage 优先 prompt_cache_hit_tokens 而非 details`() {
        val u = usage("""{"prompt_tokens":100,"completion_tokens":20,"prompt_cache_hit_tokens":30,"prompt_tokens_details":{"cached_tokens":40}}""")
        assertEquals(TokenUsage(inputTokens = 70, outputTokens = 20, cacheCreation = null, cacheRead = 30), u)
    }

    @Test
    fun `usage 只有 prompt_tokens 时输入取绝对值 缓存未知`() {
        assertEquals(TokenUsage(inputTokens = 100, outputTokens = 20, cacheCreation = null, cacheRead = null),
            usage("""{"prompt_tokens":100,"completion_tokens":20}"""))
    }

    @Test
    fun `usage 只有 miss 与 hit 时不再相减`() {
        assertEquals(TokenUsage(inputTokens = 70, outputTokens = 20, cacheCreation = null, cacheRead = 30),
            usage("""{"prompt_cache_miss_tokens":70,"prompt_cache_hit_tokens":30,"completion_tokens":20}"""))
    }

    @Test
    fun `usage 输入或输出缺一侧就整体 null`() {
        assertNull(usage("""{"prompt_tokens":100}"""))
        assertNull(usage("""{"completion_tokens":20}"""))
        assertNull(usage("""{}"""))
        assertNull(tokenUsageOfChat(null))
    }

    @Test
    fun `usage 真实零值保留不当缺失`() {
        assertEquals(TokenUsage(inputTokens = 100, outputTokens = 0, cacheCreation = null, cacheRead = null),
            usage("""{"prompt_tokens":100,"completion_tokens":0}"""))
    }

    @Test
    fun `usage 为 null 的块不覆盖已有用量`() {
        val decoder = ChatContinueDecoder()
        decoder.read(sse("""{"choices":[{"index":0,"delta":{"content":"a"},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":2,"prompt_cache_hit_tokens":4,"prompt_cache_miss_tokens":6}}"""))
        assertEquals(TokenUsage(6, 2, null, 4), decoder.usage)
        decoder.read(sse("""{"choices":[],"usage":null}"""))
        assertEquals(TokenUsage(6, 2, null, 4), decoder.usage)
        assertEquals(listOf(StreamEvent.Finished("end_turn", TokenUsage(6, 2, null, 4))), decoder.read(sse(CHAT_DONE_MARK)))
        assertTrue(decoder.done)
    }

    // ---------- ⑥ 结束与容错 ----------

    @Test
    fun `收到 DONE 才发 Finished 且之后不再产出`() {
        val decoder = ChatContinueDecoder()
        decoder.read(sse("""{"choices":[{"index":0,"delta":{"content":"尾巴"},"finish_reason":"stop"}]}"""))
        assertEquals(listOf(StreamEvent.Finished("end_turn", null)), decoder.read(sse(CHAT_DONE_MARK)))
        assertTrue(decoder.done)
        assertTrue(decoder.read(sse("""{"choices":[{"index":0,"delta":{"content":"多余"}}]}""")).isEmpty())
        // 已见过 DONE 时 EOF 检查放行
        decoder.endOfStream()
    }

    @Test
    fun `经 SseDecoder 的完整字节流按空首帧_正文_用量_DONE 顺序解出`() {
        val raw = buildString {
            append("data: {\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"\"},\"finish_reason\":null}]}\n\n")
            append("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\" sweet\"},\"finish_reason\":null}]}\n\n")
            append("data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":2,\"prompt_cache_hit_tokens\":4,\"prompt_cache_miss_tokens\":6}}\n\n")
            append("data: [DONE]\n\n")
        }
        val decoder = ChatContinueDecoder()
        val out = ArrayList<StreamEvent>()
        decodeSseStream(raw.byteInputStream(Charsets.UTF_8)) { sse -> out += decoder.read(sse) }
        assertEquals(
            listOf(
                StreamEvent.Text(" sweet"),
                StreamEvent.Finished("end_turn", TokenUsage(6, 2, null, 4)),
            ),
            out,
        )
        assertTrue(decoder.done)
        // 正常收到 DONE 后 EOF 检查放行
        decoder.endOfStream()
    }

    @Test
    fun `读到 EOF 却没见 DONE 抛 Interrupted`() {
        val decoder = ChatContinueDecoder()
        decoder.read(sse("""{"choices":[{"index":0,"delta":{"content":"半截"},"finish_reason":null}]}"""))
        val error = assertThrows(ApiError.Interrupted::class.java) { decoder.endOfStream() }
        assertEquals(ApiErrorKind.INTERRUPTED, error.kind)
    }

    @Test
    fun `流内错误对象与 event error 都抛 Stream 错误`() {
        val decoder = ChatContinueDecoder()
        val fromBody = assertThrows(ApiError.Stream::class.java) {
            decoder.read(sse("""{"error":{"message":"等待生成超时"}}"""))
        }
        assertTrue(fromBody.describe().contains("等待生成超时"))
        val fromEvent = assertThrows(ApiError.Stream::class.java) {
            decoder.read(sse("boom", event = "error"))
        }
        assertEquals("boom", fromEvent.message)
        val blank = assertThrows(ApiError.Stream::class.java) {
            decoder.read(sse("  ", event = "error"))
        }
        assertEquals("服务端返回错误帧", blank.message)
    }

    @Test
    fun `坏帧与非对象 JSON 被跳过 空 choices 不崩`() {
        val decoder = ChatContinueDecoder()
        assertTrue(decoder.read(sse("不是 JSON")).isEmpty())
        assertTrue(decoder.read(sse("[1,2,3]")).isEmpty())
        assertTrue(decoder.read(sse("""{"choices":[]}""")).isEmpty())
        assertTrue(decoder.read(sse("""{"choices":[{"delta":"不是对象"}]}""")).isEmpty())
        assertTrue(decoder.read(sse("""{"choices":[{"index":0}]}""")).isEmpty())
        // 坏帧之后仍能正常解码
        assertEquals(
            listOf(StreamEvent.Text("还能继续")),
            decoder.read(sse("""{"choices":[{"index":0,"delta":{"content":"还能继续"},"finish_reason":null}]}""")),
        )
        assertEquals(listOf(StreamEvent.Finished(null, null)), decoder.read(sse(CHAT_DONE_MARK)))
    }

    @Test
    fun `空 choices 的 usage 块仍能取到用量`() {
        val decoder = ChatContinueDecoder()
        assertTrue(
            decoder.read(sse("""{"choices":[],"usage":{"prompt_tokens":10,"completion_tokens":2,"prompt_cache_hit_tokens":4,"prompt_cache_miss_tokens":6}}""")).isEmpty(),
        )
        assertEquals(TokenUsage(6, 2, null, 4), decoder.usage)
        assertEquals(listOf(StreamEvent.Finished(null, TokenUsage(6, 2, null, 4))), decoder.read(sse(CHAT_DONE_MARK)))
    }

    // ---------- ⑦ 抓包元信息与 usage 原文 ----------

    @Test
    fun `抓包元信息固定为 Chat beta 无思考无工具无附件时 hasFiles 为 false 且 Bearer`() {
        assertEquals(
            ChatDumpMeta(
                path = "/beta/chat/completions",
                model = MODEL_FLASH,
                thinking = false,
                tools = emptyList(),
                hasFiles = false,
                bearerAuth = true,
            ),
            chatContinueDumpMeta(MODEL_FLASH),
        )
        assertFalse(chatContinueDumpMeta(MODEL_FLASH, sampleHistory()).hasFiles)
    }

    @Test
    fun `抓包元信息 hasFiles 随历史是否带附件变化`() {
        val withImage = sampleHistory().toMutableList().also {
            it[1] = it[1].copy(files = listOf(FileBlockParam.of("file-api-img-1", isImage = true)))
        }
        val withDoc = sampleHistory().toMutableList().also {
            it[4] = it[4].copy(files = listOf(FileBlockParam.of("file-api-doc-1", isImage = false)))
        }
        for (history in listOf(withImage, withDoc)) {
            val meta = chatContinueDumpMeta(MODEL_FLASH, history)
            assertEquals(
                ChatDumpMeta(
                    path = "/beta/chat/completions",
                    model = MODEL_FLASH,
                    thinking = false,
                    tools = emptyList(),
                    hasFiles = true,
                    bearerAuth = true,
                ),
                meta,
            )
        }
    }

    @Test
    fun `Chat 响应的 usage 原文可整段取出`() {
        val payload = chatJson("""{"id":"x","choices":[],"usage":{"prompt_tokens":10,"completion_tokens":2,"prompt_cache_hit_tokens":4,"extra_field":"keep"}}""")
        val (where, raw) = usageJsonOf(payload)!!
        assertEquals("usage", where)
        assertEquals(chatJson("""{"prompt_tokens":10,"completion_tokens":2,"prompt_cache_hit_tokens":4,"extra_field":"keep"}"""), chatJson(raw))
        // 中间块的 usage: null 不是对象，不当作可用用量
        assertNull(chatJson("""{"choices":[],"usage":null}""")["usage"] as? JsonObject)
    }
}
