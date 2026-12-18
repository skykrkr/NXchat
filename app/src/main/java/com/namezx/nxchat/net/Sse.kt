package com.namezx.nxchat.net

import java.io.InputStream
import java.io.InputStreamReader

/**
 * text/event-stream 解码，按 WHATWG 规范实现：
 * https://html.spec.whatwg.org/multipage/server-sent-events.html#event-stream-interpretation
 *
 * 为什么按规范逐行做而不是「按 data: 前缀切」：服务端保活会发 `: keep-alive` 注释行，
 * 事件之间用空行分隔，多行 data 要按换行拼接，而且网络分片会把 \r\n 从中间切开。
 * 只切开前缀的写法在这三种情况下都会出错，导致界面卡住或内容重复。
 */

/** 一条解析完成的事件。[data] 已把多行 data 用 \n 拼好；[event] 缺省为 message。 */
data class SseEvent(
    val event: String,
    val data: String,
    val lastEventId: String,
)

/**
 * 增量解码器：喂进任意切分的文本片，吐出其中已经完整的事件。
 *
 * 状态要跨分片保留（半行、未派发的 data、上一次的 id），所以不能写成无状态的纯函数。
 */
class SseDecoder {
    private val buffer = StringBuilder()
    private var data: StringBuilder? = null
    private var eventType = ""
    private var lastEventId = ""
    private var atStreamStart = true

    /**
     * 输入一段已解码文本，返回这段里完整的事件。
     *
     * 末尾孤立的一个 \r 不当成换行处理：它可能是下一片 \r\n 的前半，
     * 现在就算换行会把一个换行拆成两个，凭空多出一个空行（也就是凭空多派发一个事件）。
     */
    fun push(text: String): List<SseEvent> {
        if (text.isEmpty()) return emptyList()
        if (atStreamStart) {
            atStreamStart = false
            // 浏览器的 TextDecoder 默认吃掉开头的 BOM；不补这一步，第一行的字段名会带着 U+FEFF 而永远认不出来
            buffer.append(if (text[0] == '\uFEFF') text.substring(1) else text)
        } else {
            buffer.append(text)
        }

        val events = ArrayList<SseEvent>(2)
        var lineStart = 0
        var i = 0
        while (i < buffer.length) {
            val ch = buffer[i]
            if (ch != '\r' && ch != '\n') {
                i++
                continue
            }
            var next = i + 1
            if (ch == '\r') {
                if (next >= buffer.length) break
                if (buffer[next] == '\n') next++
            }
            processLine(buffer.substring(lineStart, i))?.let(events::add)
            lineStart = next
            i = next
        }
        if (lineStart > 0) buffer.delete(0, lineStart)
        return events
    }

    /**
     * 流结束：末尾孤立的 CR 此时可以确定是一个完整换行；其余没有以空行收尾的半个事件按规范丢弃。
     * 丢弃而不是补派发，是因为半截 data 在 JSON 里必然解析失败，补派发只会多出一条噪音。
     */
    fun end(): List<SseEvent> {
        val events = ArrayList<SseEvent>(1)
        if (buffer.isNotEmpty() && buffer[buffer.length - 1] == '\r') {
            processLine(buffer.substring(0, buffer.length - 1))?.let(events::add)
        }
        buffer.setLength(0)
        data = null
        eventType = ""
        atStreamStart = true
        // lastEventId 不清：规范要求它跨事件保留
        return events
    }

    private fun processLine(line: String): SseEvent? {
        if (line.isEmpty()) return dispatch()
        if (line[0] == ':') return null // 注释行（服务端保活），没有语义
        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        var value = if (colon < 0) "" else line.substring(colon + 1)
        // 规范只剥掉冒号后的一个空格，多剥会吃掉正文开头的缩进（Markdown 代码块靠它）
        if (value.startsWith(" ")) value = value.substring(1)
        when (field) {
            "data" -> {
                val d = data
                if (d == null) data = StringBuilder(value) else d.append('\n').append(value)
            }
            "event" -> eventType = value
            "id" -> if (!value.contains('\u0000')) lastEventId = value
            // retry 只影响 EventSource 的重连，这里是一次性的 POST 流，用不上
        }
        return null
    }

    private fun dispatch(): SseEvent? {
        val d = data
        val event = d?.let { SseEvent(event = eventType.ifEmpty { "message" }, data = it.toString(), lastEventId = lastEventId) }
        data = null
        eventType = ""
        return event
    }
}

/**
 * 从字节流里按 SSE 逐个推出事件。
 *
 * 为什么单独抽成函数而不是塞在 ApiClient 里：这样「字节 → 字符 → 事件」这条链可以脱离网络被验证
 * （SseSelfTest 直接喂切片好的字节），否则解码正确性只能靠线上服务器来证明。
 *
 * 用 InputStreamReader 而不是手动 new String(bytes)：它自带解码状态，UTF-8 多字节字符被分片切开时不会乱码。
 * [sink] 抛异常即可提前结束读取（调用方的 use 会关掉响应体，进而断开连接）。
 */
internal fun decodeSseStream(input: InputStream, sink: (SseEvent) -> Unit) {
    val reader = InputStreamReader(input, Charsets.UTF_8)
    val decoder = SseDecoder()
    val buf = CharArray(8 * 1024)
    while (true) {
        val n = reader.read(buf)
        if (n < 0) break
        for (event in decoder.push(String(buf, 0, n))) sink(event)
    }
    for (event in decoder.end()) sink(event)
}
