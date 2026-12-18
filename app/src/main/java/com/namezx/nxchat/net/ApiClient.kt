package com.namezx.nxchat.net

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * DeepSeek Anthropic 兼容接口的客户端（上游 client.ts 的移植）。
 *
 * 与开源 chat-demo 的差别只有一处：上游用 fetch + AbortSignal，这里用 OkHttp + 协程取消。
 * 语义等价——收集方取消（点「停止」、离开页面、ViewModel 销毁）就 close 连接。
 */
object ApiClient {

    /** 正式环境；联调本地代理时在 Application 里改这一次即可（官方对应构建期 __API_ORIGIN__）。 */
    @Volatile
    var apiOrigin: String = DEFAULT_API_ORIGIN

    /**
     * 流式请求用：读超时必须关掉。
     * 思考阶段服务端可能几十秒不下发一个字节，设了读超时就会被判成网络失败。
     */
    private val streamClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    /** 普通一次性请求用：必须有读超时，否则握手卡住会一直挂着协程。 */
    private val plainClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * POST /anthropic/v1/messages（stream: true），逐个吐出事件。
     *
     * 为什么返回 Flow 而不是回调：取消语义由收集方掌握，`job.cancel()` 就会走到 awaitClose 掐断连接；
     * 回调式写法要靠调用方自己记住怎么停，漏一次就多花一次 token。
     *
     * 失败不抛异常，而是发一条 [StreamEvent.Failed] 后结束：界面在同一个 collect 里就能处理完，
     * 不必再包一层 try/catch。错误分类仍保留在 [ApiError] 里，需要按类型处置时改走内部实现即可。
     *
     * [bearerAuth] 为 true 时改用 Authorization: Bearer（部分网关会吞掉 x-api-key）。
     *
     * **注入内容（latest_reminder 元信息）不在这里拼**：它们由 [com.namezx.nxchat.ui.chat.ChatViewModel]
     * 按库里每条回答的快照组装进 [messages]（见 replayRequestMessages），这里收到的 [messages] 就是最终形态。
     * 这一层不插消息，重放的结果只由库里的快照与当前路径决定。
     */
    suspend fun stream(
        messages: List<ChatMessage>,
        apiKey: String,
        model: String = MODEL_FLASH,
        thinking: Boolean = true,
        system: String? = null,
        bearerAuth: Boolean = false,
        /**
         * 是否带安全审核（官方默认带，值恒为 high）。
         * 关掉时整个 safety_check 键不会出现在请求里：官方协议没有「审核关闭」这个取值，
         * 编一个出来只会被服务端当成非法参数。
         */
        safetyCheck: Boolean = true,
        /**
         * 是否声明联网搜索工具（界面「智能搜索」芯片）。
         * 打开时按上游顺序声明两个工具：阅读链接 + 搜索（store.ts:65-73 先 read_url 再 web_search）。
         * 关闭时整个 tools 字段不出现——本应用没有独立的「读链接」入口，
         * 声明 read_url 而不给用户开关，等于凭空多一个会读网页的模式。
         */
        search: Boolean = false,
    ): Flow<StreamEvent> {
        if (apiKey.isBlank()) {
            // 空 Key 直接拦下：发出去只会拿一个 401，还得让用户等一次往返。
            // 这属于本地前置校验，没有 HTTP 状态码，所以 status 留空、文案由这一条自己带。
            return flowOf(StreamEvent.Failed("未填写 API Key，请先在设置里填入", ApiErrorKind.HTTP))
        }
        // 一行日志就能证明「发出去的消息里有哪些角色、元信息在第几位、内容是什么」：调试时可直接看 logcat，
        // 不必架代理抓包（用户正文一律不打印；latest_reminder 的 content 只有日期/星期/地点/平台/语言）。
        // tools 一并打出来：本轮能否联网只看这里声明了哪些工具，元信息里没有搜索状态。
        Log.d(
            TAG,
            "请求：tools=${toolsOf(search)}；messages=${messages.map { it.role }}；" +
                "元信息=${metaLog(messages)}",
        )
        return streamFlow(httpFor(messages, system, model, thinking, safetyCheck, search, apiKey, bearerAuth))
    }

    /**
     * 继续生成专用：POST /beta/chat/completions（stream: true），用对话前缀续写（Beta）的 `prefix: true`。
     *
     * 与 [stream] 的差别：请求体是 Chat Completions 形态（system 进 messages、最后一条 assistant 带
     * prefix、历史 user 附件映射为 `file` 块、固定关思考、不带工具），认证恒用
     * `Authorization: Bearer`，响应按 Chat SSE 解码。
     * 路径选择由调用方用 [shouldContinueViaChat] 决定；失败仍以 [StreamEvent.Failed] 发一条后结束，
     * 取消语义与 [stream] 完全一致（同一个 [streamFlow]）。
     */
    suspend fun continueChat(
        messages: List<ChatMessage>,
        apiKey: String,
        model: String = MODEL_FLASH,
        system: String? = null,
        safetyCheck: Boolean = true,
    ): Flow<StreamEvent> {
        if (apiKey.isBlank()) {
            return flowOf(StreamEvent.Failed("未填写 API Key，请先在设置里填入", ApiErrorKind.HTTP))
        }
        return streamFlow(chatHttpFor(messages, system, model, safetyCheck, apiKey)) { scope, response, dump ->
            pumpChat(scope, response, dump)
        }
    }

    /**
     * 用消息列表与 system 拼出 HTTP 请求。
     *
     * 带文件块的请求必须声明 Files 测试版（上游 client.ts:144 用 hasFile(body) 决定），
     * 不带会被服务端按「未知块类型」拒掉，而不是忽略附件。
     *
     * 返回 [HttpPlan] 而不是裸 [Request]：抓包要的是**请求体原文**，它已经被塞进 body、
     * 从 Request 上取不回来（`RequestBody` 只有字节），所以在拼的时候留一份。
     */
    private fun httpFor(
        messages: List<ChatMessage>,
        system: String?,
        model: String,
        thinking: Boolean,
        safetyCheck: Boolean,
        search: Boolean,
        apiKey: String,
        bearerAuth: Boolean,
    ): HttpPlan {
        val request = ChatRequest(
            model = model,
            thinking = ThinkingConfig(if (thinking) "enabled" else "disabled"),
            system = system,
            safety_check = if (safetyCheck) SafetyCheck() else null,
            tools = if (search) {
                listOf(ServerToolDeclaration.READ_URL, ServerToolDeclaration.WEB_SEARCH)
            } else {
                null
            },
            messages = messages,
        )
        val payload = encodeChatRequestJson(request)
        val hasFiles = messages.any { it.files.isNotEmpty() }
        val http = Request.Builder()
            .url("$apiOrigin$ANTHROPIC_PATH/messages")
            .apply {
                if (bearerAuth) header("Authorization", "Bearer $apiKey") else header("x-api-key", apiKey)
                if (hasFiles) header("anthropic-beta", FilesApi.FILES_BETA)
            }
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(payload.toRequestBody(JSON))
            .build()
        return HttpPlan(
            request = http,
            payload = payload,
            meta = ChatDumpMeta(
                path = ANTHROPIC_PATH + "/messages",
                model = model,
                thinking = thinking,
                tools = request.tools?.map { it.name }.orEmpty(),
                hasFiles = hasFiles,
                bearerAuth = bearerAuth,
            ),
        )
    }

    /**
     * 拼 Chat Completions beta 的续写请求。
     *
     * 认证恒用 Bearer：这条路与旧路径的 `x-api-key` 不同，不能由调用方切回密钥头。
     * 抓包元信息：关思考、无工具，附件按历史实际是否有附件填，认证恒为 Bearer。
     */
    private fun chatHttpFor(
        messages: List<ChatMessage>,
        system: String?,
        model: String,
        safetyCheck: Boolean,
        apiKey: String,
    ): HttpPlan {
        val request = buildContinueChatRequest(
            model = model,
            system = system,
            history = messages,
            safetyCheck = safetyCheck,
        )
        val payload = encodeContinueChatRequest(request)
        val http = Request.Builder()
            .url("$apiOrigin$CHAT_CONTINUE_PATH")
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(payload.toRequestBody(JSON))
            .build()
        return HttpPlan(
            request = http,
            payload = payload,
            meta = chatContinueDumpMeta(model, messages),
        )
    }

    /** GET /models：只校验 Key 是否可用，不产生费用。成功返回，失败抛 [ApiError]。 */
    suspend fun verifyKey(apiKey: String): Unit = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$apiOrigin/models")
            .header("Authorization", "Bearer $apiKey")
            .get()
            .build()
        plainClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw httpError(response)
        }
    }

    /**
     * 发请求、读事件流。一次调用对应一次真正发出去的请求。
     *
     * 抓取（[ChatDump]）的每一「票」对应一次请求：只有走到 `call.execute()` 才算一轮。
     * 请求被拒绝时把服务端的错误原样交给界面，不在客户端改写成另一种形态重试。
     */
    private fun streamFlow(
        http: HttpPlan,
        reader: (ProducerScope<StreamEvent>, Response, ChatDumpTicket?) -> Unit = ::pump,
    ): Flow<StreamEvent> = channelFlow {
        // 收集方取消要掐断当前这一次调用，所以用引用存着
        val active = AtomicReference<Call?>(null)
        launch(Dispatchers.IO) {
            try {
                val call = streamClient.newCall(http.request)
                active.set(call)
                // 抓包：本轮请求体当场落盘，响应侧等流结束再合成一个文件（见 ChatDumpTicket）
                val dump = ChatDump.begin(http.payload, http.meta)
                if (dump != null) {
                    Log.d(TAG, "抓包：第 ${dump.seq} 轮请求已落盘（tools=${http.meta.tools}）")
                }
                try {
                    call.execute().use { response ->
                        if (response.isSuccessful) {
                            reader(this@channelFlow, response, dump)
                        } else {
                            val error = httpError(response)
                            dump?.status = response.code
                            dump?.error = error.describe()
                            trySend(StreamEvent.Failed(error.describe(), error.kind, error.status))
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 用户点「停止」会掐断连接，这里收到的 IOException 是预期内的取消，
                    // 不能再报一条失败，否则界面会在已停止的回复后面补一行错误
                    if (isActive) {
                        val error = asApiError(e)
                        dump?.error = error.describe()
                        trySend(StreamEvent.Failed(error.describe(), error.kind, (error as? ApiError.Http)?.status))
                    } else {
                        dump?.error = "cancelled"
                    }
                } finally {
                    ChatDump.finish(dump)
                }
            } finally {
                close()
            }
        }
        awaitClose {
            // 收集方取消时立刻掐断连接：否则服务端会继续生成，token 照扣
            active.get()?.cancel()
        }
    }.buffer(Channel.UNLIMITED)

    /**
     * 读一条响应，把事件推给 [scope]。
     *
     * 用 trySend 而不是 send：这里跑在阻塞的读循环里，不能挂起等下游消费；
     * 缓冲由上面的 buffer(UNLIMITED) 保证，真丢了事件说明流已经关闭（取消），本来也不需要。
     *
     * [dump] 非空时把这条响应里出现的 `usage` 原文与状态码收进这一轮的抓取票，
     * 由调用方在流结束后一次性写盘（见 [ChatDump]）。
     */
    private fun pump(scope: ProducerScope<StreamEvent>, response: Response, dump: ChatDumpTicket?) {
        dump?.status = response.code
        dump?.contentType = response.header("Content-Type")
        if (!response.isSuccessful) {
            val error = httpError(response)
            dump?.error = error.describe()
            scope.trySend(StreamEvent.Failed(error.describe(), error.kind, error.status))
            return
        }
        val contentType = response.header("Content-Type").orEmpty()
        val body = response.body
        if (body == null || !contentType.contains("text/event-stream", ignoreCase = true)) {
            // 官方把这种情况归为协议错误：最典型的是中间代理把 SSE 换成了 JSON 错误页
            val error = ApiError.Protocol(response.code, readErrorDetail(response))
            dump?.error = error.describe()
            scope.trySend(StreamEvent.Failed(error.describe(), error.kind, response.code))
            return
        }

        var stopReason: String? = null
        // 用量要跨事件合并：输入侧（含缓存两项）只在 message_start，输出侧只在 message_delta，
        // 拿不全就不下发 usage（null），让上层保持「未知」而不是记成 0
        var inputTokens: Int? = null
        var outputTokens: Int? = null
        var cacheCreationTokens: Int? = null
        var cacheReadTokens: Int? = null
        try {
            body.byteStream().use { input ->
                decodeSseStream(input) { sse ->
                    val payload = runCatching { appJson.parseToJsonElement(sse.data) }.getOrNull()
                    // 顺序照官方：先认 error 对象，再认 event: error，最后才当成正常事件
                    errorMessageOf(payload)?.let { throw ApiError.Stream(it) }
                    if (sse.event == ERROR_EVENT) {
                        throw ApiError.Stream(sse.data.ifBlank { "服务端返回错误帧" })
                    }
                    // 解析失败的帧直接跳过：保活、心跳、非 JSON 内容都不该打断回答
                    if (payload == null) return@decodeSseStream
                    // 抓包：usage 原文按到达顺序收进本轮的那张票（message_start 的输入侧、
                    // message_delta 的输出侧各一次；缓存字段就在这两处）
                    (payload as? JsonObject)?.let { json ->
                        usageJsonOf(json)?.let { (where, usage) -> dump?.usage(where, usage) }
                    }
                    when (val event = MessageEventParser.read(payload)) {
                        null -> Unit
                        is MessageStreamEvent.MessageStart -> {
                            inputTokens = event.usage?.inputTokens
                            outputTokens = event.usage?.outputTokens ?: outputTokens
                            cacheCreationTokens = event.usage?.cacheCreation ?: cacheCreationTokens
                            cacheReadTokens = event.usage?.cacheRead ?: cacheReadTokens
                        }
                        is MessageStreamEvent.ContentBlockStart -> when (val block = event.block) {
                            is OutputBlock.Text ->
                                if (block.text.isNotEmpty()) scope.trySend(StreamEvent.Text(block.text))
                            is OutputBlock.Thinking ->
                                if (block.thinking.isNotEmpty()) {
                                    scope.trySend(StreamEvent.Thinking(block.thinking, event.index))
                                }
                            // 工具块原样交给上层：搜索记录要进库、要在消息里显示，不能再在这里丢掉
                            is OutputBlock.Tool -> scope.trySend(StreamEvent.Tool(block.block, event.index))
                            is OutputBlock.Other -> Unit
                        }
                        is MessageStreamEvent.ContentBlockDelta -> when (val delta = event.delta) {
                            is BlockDelta.Text ->
                                if (delta.text.isNotEmpty()) scope.trySend(StreamEvent.Text(delta.text))
                            is BlockDelta.Thinking ->
                                if (delta.thinking.isNotEmpty()) {
                                    scope.trySend(StreamEvent.Thinking(delta.thinking, event.index))
                                }
                            // 签名只在回传历史时有用，界面不展示
                            is BlockDelta.Signature -> Unit
                            // 结构化引用交给累积层：按当前来源表折成正文标记，位置由事件顺序决定
                            is BlockDelta.Citation ->
                                scope.trySend(StreamEvent.Citation(delta.url, delta.title, delta.citedText))
                        }
                        is MessageStreamEvent.ContentBlockStop -> Unit
                        is MessageStreamEvent.MessageDelta -> {
                            stopReason = event.stopReason
                            dump?.stopReason = event.stopReason
                            outputTokens = event.usage?.outputTokens ?: outputTokens
                            inputTokens = event.usage?.inputTokens ?: inputTokens
                            cacheCreationTokens = event.usage?.cacheCreation ?: cacheCreationTokens
                            cacheReadTokens = event.usage?.cacheRead ?: cacheReadTokens
                        }
                        is MessageStreamEvent.MessageStop -> {
                            scope.trySend(
                                StreamEvent.Finished(
                                    stopReason,
                                    usageOrNull(inputTokens, outputTokens, cacheCreationTokens, cacheReadTokens),
                                ),
                            )
                            // 用控制异常跳出读循环：use 会关掉响应体，连接随之释放
                            throw StopStream()
                        }
                    }
                }
            }
        } catch (_: StopStream) {
            return
        }
        // 读到 EOF 却没见到 message_stop：内容可能被截断，按协议语义报 interrupted，不猜原因
        throw ApiError.Interrupted()
    }

    /**
     * 读 Chat Completions 的续写响应，把事件推给 [scope]。
     *
     * 解码规则全在 [ChatContinueDecoder]（纯逻辑、可单测），这里只做 I/O 粘合：
     * 非 SSE 响应按协议错误处理，错误帧/EOF 的异常交给 [streamFlow] 统一转成 [StreamEvent.Failed]，
     * 抓包只额外记录原始 `usage` 原文与 `finish_reason`。
     */
    private fun pumpChat(scope: ProducerScope<StreamEvent>, response: Response, dump: ChatDumpTicket?) {
        dump?.status = response.code
        dump?.contentType = response.header("Content-Type")
        val contentType = response.header("Content-Type").orEmpty()
        val body = response.body
        if (body == null || !contentType.contains("text/event-stream", ignoreCase = true)) {
            // 中间代理把 SSE 换成 JSON 错误页时，这里与旧路径同判为协议错误
            val error = ApiError.Protocol(response.code, readErrorDetail(response))
            dump?.error = error.describe()
            scope.trySend(StreamEvent.Failed(error.describe(), error.kind, response.code))
            return
        }
        val decoder = ChatContinueDecoder()
        try {
            body.byteStream().use { input ->
                decodeSseStream(input) { sse ->
                    val events = decoder.read(sse)
                    // 抓包：usage 原文只在块里真的有非 null 的 usage 对象时收（Chat 的 usage 在顶层）
                    val json = runCatching { appJson.parseToJsonElement(sse.data) }.getOrNull() as? JsonObject
                    if (json != null && json["usage"] is JsonObject) {
                        usageJsonOf(json)?.let { (where, usage) -> dump?.usage(where, usage) }
                    }
                    decoder.stopReason?.let { dump?.stopReason = it }
                    for (event in events) scope.trySend(event)
                    // 用控制异常跳出读循环：use 会关掉响应体，连接随之释放
                    if (decoder.done) throw StopStream()
                }
            }
        } catch (_: StopStream) {
            return
        }
        // 读到 EOF 却没见到 [DONE]：内容可能被截断，与旧路径缺 message_stop 同义
        decoder.endOfStream()
    }

    private fun httpError(response: Response): ApiError.Http =
        ApiError.Http(response.code, readErrorDetail(response))

    /**
     * 取错误文案：优先服务端 error.message，退而取原文。
     * 截断原文是因为代理返回的 HTML 错误页可能有整页标签，塞进气泡会把界面撑坏。
     */
    private fun readErrorDetail(response: Response): String {
        val text = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
        if (text.isBlank()) return response.message
        val message = errorMessageOf(runCatching { appJson.parseToJsonElement(text) }.getOrNull())
        return message ?: text.take(MAX_ERROR_TEXT)
    }

    private const val ERROR_EVENT = "error"
    private const val MAX_ERROR_TEXT = 300
    private const val TAG = "ApiClient"
    private val JSON = "application/json".toMediaType()
}

/**
 * 拼好的一次 HTTP 调用：请求本身、**真正发出去的请求体原文**、以及抓包用的元信息。
 *
 * 为什么要把 payload 留一份：`RequestBody` 只有字节，请求发出去之后从 [Request] 上取不回来，
 * 而开发期抓取要的正是「发了什么」的原文（见 [ChatDump]）。留着它也不占额外带宽，
 * 请求体本来就要在内存里拼一次。
 */
internal data class HttpPlan(val request: Request, val payload: String, val meta: ChatDumpMeta)

/** 日志用：这一轮到底声明了哪些工具（关闭时整个 tools 字段都不发，所以写「无」）。 */
private fun toolsOf(search: Boolean): String =
    if (search) "${TOOL_READ_URL},${TOOL_WEB_SEARCH}" else "无"

/**
 * 日志用：本轮请求里各条 latest_reminder 的原文（只有日期/星期/地点/平台/语言，不含用户正文）；
 * 没有就返回「无」。
 */
internal fun metaLog(messages: List<ChatMessage>): String {
    val lines = messages.filter { it.role == ROLE_LATEST_REMINDER }.map { it.content }
    return if (lines.isEmpty()) "无" else lines.joinToString("；")
}

/** 只用来结束读循环的控制异常，不承载错误信息；关掉栈以便廉价抛出。 */
private class StopStream : RuntimeException(null, null, false, false)

/**
 * 输入侧与输出侧都拿到才算一份完整的用量。
 * 只拿到一半时返回 null：宁可让数据库留着「未知」，也不要把缺失的一侧当成 0 写进去。
 * 缓存两项不参与这个判定——它们缺失只是「这项没命中/没说」，不影响总量里输入输出两端的完整性。
 */
private fun usageOrNull(
    inputTokens: Int?,
    outputTokens: Int?,
    cacheCreation: Int?,
    cacheRead: Int?,
): TokenUsage? =
    if (inputTokens == null || outputTokens == null) {
        null
    } else {
        TokenUsage(inputTokens, outputTokens, cacheCreation, cacheRead)
    }

/** 对应上游 isErrorBody：只认 { error: { message: String } } 这一种形状。 */
internal fun errorMessageOf(payload: JsonElement?): String? {
    val obj = payload as? JsonObject ?: return null
    val error = obj["error"] as? JsonObject ?: return null
    return (error["message"] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
