package com.namezx.nxchat.net

/**
 * SSE 解码自测（开发期用，不参与界面）。
 *
 * 为什么留在源码里而不是写成单元测试：这个模块没有测试依赖（不改 build.gradle.kts），
 * 而自测的价值在于「随时能重跑」。它是纯 JVM 逻辑，拿 kotlinc 单独编译本文件与 Sse.kt 就能跑：
 *
 *     java -cp <out> com.namezx.nxchat.net.SseSelfTest
 *
 * 全部用例通过时打印 PASS 行并以 0 退出；任一失败打印 FAIL 明细并以 1 退出。
 */
internal object SseSelfTest {

    /** 纯函数：把若干「网络分片」（字符串片）交给解码器，返回解出的事件。不含任何 IO。 */
    fun fromLines(chunks: List<String>): List<SseEvent> {
        val decoder = SseDecoder()
        val events = ArrayList<SseEvent>()
        for (chunk in chunks) events += decoder.push(chunk)
        events += decoder.end()
        return events
    }

    /**
     * 同一条链的字节版：走生产代码用的 decodeSseStream（含 UTF-8 解码与真分片）。
     *
     * 必须用「每次只吐一小段」的流，不能先把分片拼起来：拼起来之后分片边界就没了，
     * 这条用例也就证明不了「多字节字符被切开仍能正确解码」。
     */
    fun fromByteChunks(chunks: List<ByteArray>): List<SseEvent> {
        val events = ArrayList<SseEvent>()
        decodeSseStream(FragmentedStream(chunks)) { events += it }
        return events
    }

    /** 按给定分片逐段返回的字节流；模拟 OkHttp 的 socket 读边界。 */
    private class FragmentedStream(private val chunks: List<ByteArray>) : java.io.InputStream() {
        private var index = 0
        private var offset = 0

        private fun advance() {
            while (index < chunks.size && offset >= chunks[index].size) {
                index++
                offset = 0
            }
        }

        override fun read(): Int {
            advance()
            if (index >= chunks.size) return -1
            return chunks[index][offset++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            advance()
            if (index >= chunks.size) return -1
            val chunk = chunks[index]
            val n = minOf(len, chunk.size - offset)
            System.arraycopy(chunk, offset, b, off, n)
            offset += n
            return n
        }
    }

    private fun render(events: List<SseEvent>): String =
        events.joinToString(" | ") { "[${it.event}]${it.data.replace("\n", "\\n")}" }

    private var failed = 0

    private fun check(name: String, actual: String, expected: String) {
        if (actual == expected) {
            println("PASS  $name  ->  $actual")
        } else {
            failed++
            println("FAIL  $name")
            println("      期望: $expected")
            println("      实际: $actual")
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        // 1. 粘包：一个分片里塞了注释行 + 两条事件，边界必须自己切
        check(
            "粘包（注释+两条事件同片）",
            render(fromLines(listOf(": keep-alive\nevent: message\ndata: {\"n\":1}\n\ndata: second\n\n"))),
            "[message]{\"n\":1} | [message]second",
        )

        // 2. 多行 data：规范要求用 \n 拼成一个 data
        check(
            "多行 data 拼接",
            render(fromLines(listOf("data: line1\ndata: line2\n\n"))),
            "[message]line1\\nline2",
        )

        // 3. 注释行：保活心跳不产生事件，也不影响后面的真事件
        check(
            "注释行忽略",
            render(fromLines(listOf(": ping\n\n: keep-alive\ndata: real\n\n"))),
            "[message]real",
        )

        // 4. 分片切开 CRLF：\r 与 \n 落在两片里，不能当成两个换行（否则多一个空行=多一个事件）
        check(
            "CRLF 被分片切开",
            render(fromLines(listOf("data: x\r", "\n\r\n"))),
            "[message]x",
        )

        // 5. 一个事件被切成两半：半行必须等下一片补齐，不能提前派发
        check(
            "半行跨分片补齐",
            render(fromLines(listOf("data: he", "llo\n", "\n"))),
            "[message]hello",
        )

        // 6. 字节级分片切断 UTF-8 多字节字符：走生产代码的 decodeSseStream
        val chinese = "data: 你好\n\n".toByteArray(Charsets.UTF_8)
        check(
            "UTF-8 多字节被字节切开",
            render(
                fromByteChunks(
                    listOf(
                        chinese.copyOfRange(0, 7), // "data: " 之后，切在「你」的第一个字节中间
                        chinese.copyOfRange(7, chinese.size),
                    )
                )
            ),
            "[message]你好",
        )

        // 7. 流结束但事件没收尾：按规范丢弃半截事件
        check(
            "结尾半截事件丢弃",
            render(fromLines(listOf("data: tail"))),
            "",
        )

        // 8. event 字段独立于 data
        check(
            "event 字段透传",
            render(fromLines(listOf("event: error\ndata: {\"e\":1}\n\n"))),
            "[error]{\"e\":1}",
        )

        // 9. 冒号后只剥一个空格（正文缩进要留给 Markdown）
        check(
            "只剥一个前导空格",
            render(fromLines(listOf("data:  x\n\n"))),
            "[message] x",
        )

        // 10. id 字段跨事件保留（规范要求）
        val withId = fromLines(listOf("id: 7\ndata: a\n\ndata: b\n\n"))
        check("id 保留", render(withId), "[message]a | [message]b")
        check("lastEventId 保留", withId.map { it.lastEventId }.joinToString(","), "7,7")

        // 11. 空 data 行仍然是一次派发（与上游 hasData 语义一致）
        check(
            "空 data 也派发",
            render(fromLines(listOf("data:\n\n"))),
            "[message]",
        )

        // 12. 只有 event 没有 data：不派发
        check(
            "无 data 不派发",
            render(fromLines(listOf("event: ping\n\n"))),
            "",
        )

        println(if (failed == 0) "ALL PASS" else "FAILED: $failed")
        if (failed != 0) kotlin.system.exitProcess(1)
    }
}
