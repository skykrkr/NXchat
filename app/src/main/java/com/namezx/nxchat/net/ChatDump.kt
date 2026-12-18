package com.namezx.nxchat.net

/**
 * 开发期「提问缓存检测」的接入点：把每一轮**真正发出去的请求体**与**响应里的 usage** 交给实现方落盘。
 *
 * ## 为什么主源集里只有这张「票」，没有一行写盘代码
 * 真正的实现放在 debug 源集（`app/src/debug/java/com/namezx/nxchat/net/ChatDumpDebug.kt`），
 * release 构建根本不编译那个目录，所以正式包里既没有抓取代码，也没有标记文件名这类字符串——
 * 比 `if (BuildConfig.DEBUG)` 守卫更彻底：守卫只是不执行，类还是会进 dex。
 * 主源集靠一次 [Class.forName] 找实现：找不到（release）就永久空转，每进程只试一次。
 *
 * ## 抓什么、不抓什么
 * 只落 `payload`（请求体 JSON 原文）与响应里的 `usage` 对象。**Key 只在 HTTP 头里**，
 * 请求体里没有，所以这里与文件里都不会出现 Key；头一律不记。
 *
 * ## 空转成本
 * 每轮一次 [begin]：release 下是「读一个 volatile 字段返回 null」，debug 下多一次 `File.exists()`。
 */
internal object ChatDump {

    /** debug 源集里唯一的实现类名；release 包里不存在。 */
    private const val IMPL = "com.namezx.nxchat.net.ChatDumpDebug"

    @Volatile
    private var resolved = false

    @Volatile
    private var sink: ChatDumpSink? = null

    /**
     * 一次请求开始时调用；返回 null＝这次不抓（未开启、写盘失败，或正式包）。
     *
     * @param payloadJson 请求体原文，与真正发出去的字节逐字一致
     */
    fun begin(payloadJson: String, meta: ChatDumpMeta): ChatDumpTicket? =
        runCatching { sink()?.begin(payloadJson, meta) }.getOrNull()

    /** 这次请求结束（成功／失败／取消）都调一次；写入 [ChatDumpTicket] 收集到的 usage。 */
    fun finish(ticket: ChatDumpTicket?) {
        if (ticket == null) return
        runCatching { sink()?.finish(ticket) }
    }

    private fun sink(): ChatDumpSink? {
        if (resolved) return sink
        synchronized(this) {
            if (!resolved) {
                sink = runCatching {
                    Class.forName(IMPL).getDeclaredConstructor().newInstance() as? ChatDumpSink
                }.getOrNull()
                resolved = true
            }
        }
        return sink
    }
}

/** 抓取实现方（只有 debug 源集有）。 */
internal interface ChatDumpSink {
    fun begin(payloadJson: String, meta: ChatDumpMeta): ChatDumpTicket?
    fun finish(ticket: ChatDumpTicket)
}

/** 请求体里看不出来的那几项（请求体本身照原样落盘，不再抄一份）。 */
internal data class ChatDumpMeta(
    val path: String,
    val model: String,
    val thinking: Boolean,
    val tools: List<String>,
    val hasFiles: Boolean,
    val bearerAuth: Boolean,
)

/**
 * 一轮请求的收集容器：序号在 [ChatDump.begin] 时定下，请求体当场落盘；
 * usage 在读到 SSE 事件时往这里追加，[ChatDump.finish] 时整体写成响应文件。
 *
 * 为什么收集在内存、结束时一次成文：一轮里 usage 会出现两次（message_start 的输入侧、
 * message_delta 的输出侧），中途写会把同一个序号的文件写两遍，事后分不清哪份是全的。
 */
internal class ChatDumpTicket(
    val seq: Int,
    val startedAtMillis: Long,
    val meta: ChatDumpMeta,
) {
    /** 响应里出现的原始 usage 对象，按到达顺序；[where] 说明它出自哪个事件。 */
    val usageEvents = ArrayList<ChatDumpUsageEvent>(2)

    var status: Int? = null

    var contentType: String? = null

    var stopReason: String? = null

    /** 失败时的一句话原因（不含 Key，也不含整段错误页）。 */
    var error: String? = null

    fun usage(where: String, usageJson: String) {
        usageEvents += ChatDumpUsageEvent(where, usageJson)
    }
}

/** 一条原始 usage 对象；[usageJson] 是服务端下发的 JSON 原文，字段一个不改。 */
internal data class ChatDumpUsageEvent(val where: String, val usageJson: String)

/**
 * 从一条 SSE 事件的 JSON 里取出 usage 原文，顺带说明它出自哪一处。
 *
 * 位置有两处（与 [MessageEventParser] 一致）：`message_start` 在 `message.usage`，
 * `message_delta` 在顶层 `usage`。这里按**结构**认，不按事件名认：事件名是发方填的，
 * 结构才是协议。返回的是原文而不是解析后的模型——解析会按协议只留四个字段，
 * 而这里要看服务端到底给了什么（比如 DeepSeek 风格的 `prompt_cache_hit_tokens`）。
 */
internal fun usageJsonOf(payload: kotlinx.serialization.json.JsonObject): Pair<String, String>? {
    (payload["message"] as? kotlinx.serialization.json.JsonObject)?.get("usage")?.let {
        return "message.usage" to it.toString()
    }
    payload["usage"]?.let { return "usage" to it.toString() }
    return null
}
