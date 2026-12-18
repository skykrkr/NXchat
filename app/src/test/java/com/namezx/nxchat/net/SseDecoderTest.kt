package com.namezx.nxchat.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream

/**
 * 测什么：text/event-stream 解码器（net/Sse.kt 的 SseDecoder 与 decodeSseStream）。
 *
 * 为什么这么测：
 *  - 解码是整条流式链最上游的纯逻辑，出错的后果不是「报错」而是「界面卡住 / 内容重复 / 首字丢失」，
 *    这类故障在真机上极难复现，只能靠固定输入 + 固定期望把它钉死在单测里；
 *  - 输入按「网络分片」给出（字符串片、字节片），而不是先拼成完整报文再喂：
 *    拼起来分片边界就没了，粘包、半行、\r\n 被切开这三种真实故障就测不出来；
 *  - 只用内存流，不碰网络、不碰 Android，任何机器上结果一致。
 *
 * 一处有意的偏离（记录在此，避免后人误判）：
 *  需求里提到「结尾没有空行也要产出最后一个事件」，但 WHATWG 规范规定事件由空行派发，
 *  未以空行收尾的半截事件必须丢弃（Sse.kt 的 end() 注释亦如此声明）。本文件按规范锁定行为：
 *  半截事件不派发；而「末尾孤立 \r 由 end() 补成换行、于是最后一个事件照样产出」这一条有专门用例。
 */
class SseDecoderTest {

    /** 生产代码同一条链（字节 → 字符 → 事件），用来验证 UTF-8 多字节被切开的场景。 */
    private class FragmentedStream(private val chunks: List<ByteArray>) : InputStream() {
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

    private fun decode(vararg chunks: String): List<SseEvent> {
        val decoder = SseDecoder()
        val events = ArrayList<SseEvent>()
        for (chunk in chunks) events += decoder.push(chunk)
        events += decoder.end()
        return events
    }

    private fun decodeBytes(chunks: List<ByteArray>): List<SseEvent> {
        val events = ArrayList<SseEvent>()
        decodeSseStream(FragmentedStream(chunks)) { events += it }
        return events
    }

    private fun render(events: List<SseEvent>): String =
        events.joinToString(" | ") { "[${it.event}]${it.data.replace("\n", "\\n")}" }

    // ---------- 第 1 组：粘包（一个分片里多帧，以及分片切在字段中间） ----------

    @Test
    fun 粘包_一个分片里的注释与两条事件都要各自切开() {
        val events = decode(": keep-alive\nevent: message\ndata: {\"n\":1}\n\ndata: second\n\n")
        assertEquals("[message]{\"n\":1} | [message]second", render(events))
    }

    @Test
    fun 粘包_分片切在字段中间时半行要等下一片补齐() {
        // 切在 "data: he" 之后：此时 buffer 里是一个半行，既不能派发也不能丢
        assertEquals("[message]hello", render(decode("data: he", "llo\n", "\n")))
    }

    // ---------- 第 2 组：多行 data 用 \n 拼接 ----------

    @Test
    fun 多行data_同一个事件的多行要按规范用换行拼成一个data() {
        assertEquals("[message]line1\\nline2", render(decode("data: line1\ndata: line2\n\n")))
    }

    @Test
    fun 多行data_跨分片仍然拼在同一个事件里() {
        assertEquals("[message]a\\nb\\nc", render(decode("data: a\ndata: b\n", "data: c\n\n")))
    }

    // ---------- 第 3 组：`: 注释`行忽略 ----------

    @Test
    fun 注释行_保活心跳不产生事件也不影响后面的真事件() {
        assertEquals("[message]real", render(decode(": ping\n\n: keep-alive\ndata: real\n\n")))
    }

    // ---------- 第 4 组：\r\n ----------

    @Test
    fun CRLF_整块CRLF换行只算一次换行() {
        assertEquals("[message]x", render(decode("data: x\r\n\r\n")))
    }

    @Test
    fun CRLF_被分片切开时不能当成两个换行否则会凭空多派发一个事件() {
        // 若把 \r 和 \n 各算一次换行，这里会解出两个空行 = 两个事件（第二个还是空的）
        assertEquals("[message]x", render(decode("data: x\r", "\n\r\n")))
        assertEquals(1, decode("data: x\r", "\n\r\n").size)
    }

    // ---------- 第 5 组：收尾 ----------

    @Test
    fun 收尾_末尾孤立的CR在流结束时补成换行于是最后一个事件照样产出() {
        // 这是「结尾没有空行也产出最后一个事件」唯一成立的情形：CRLF 的 \n 还没到，流就断了
        assertEquals("[message]x", render(decode("data: x\r\n\r")))
    }

    @Test
    fun 收尾_未以空行收尾的半截事件按规范丢弃() {
        // 半截 data 在 JSON 里必然解析失败，补派发只会多一条噪音，所以规范要求丢弃
        assertTrue(decode("data: tail").isEmpty())
        assertTrue(decode("data: tail\n").isEmpty())
        // 同一段输入补上空行就应当产出，说明丢弃的是「未收尾」而不是「内容」
        assertEquals("[message]tail", render(decode("data: tail\n\n")))
    }

    // ---------- 其余容易回归的细节 ----------

    @Test
    fun event字段_与data独立透传() {
        assertEquals("[error]{\"e\":1}", render(decode("event: error\ndata: {\"e\":1}\n\n")))
    }

    @Test
    fun 数据行_只剥掉冒号后的一个空格以保留正文缩进() {
        assertEquals("[message] x", render(decode("data:  x\n\n")))
    }

    @Test
    fun id字段_跨事件保留() {
        val events = decode("id: 7\ndata: a\n\ndata: b\n\n")
        assertEquals("[message]a | [message]b", render(events))
        assertEquals(listOf("7", "7"), events.map { it.lastEventId })
    }

    @Test
    fun 空data行_仍然是一次派发() {
        assertEquals("[message]", render(decode("data:\n\n")))
    }

    @Test
    fun 没有data的事件_不派发() {
        assertTrue(decode("event: ping\n\n").isEmpty())
    }

    @Test
    fun 开头的BOM_要被吃掉否则第一行的字段名永远认不出来() {
        assertEquals("[message]x", render(decode("\uFEFFdata: x\n\n")))
    }

    @Test
    fun 字节级_UTF8多字节被字节边界切开仍能正确解码() {
        val bytes = "data: 你好\n\n".toByteArray(Charsets.UTF_8)
        // "data: " 是 6 字节，第 7 字节起是「你」的第一个字节，切在这里正好把三字节字符切开
        val events = decodeBytes(listOf(bytes.copyOfRange(0, 7), bytes.copyOfRange(7, bytes.size)))
        assertEquals("[message]你好", render(events))
    }

    @Test
    fun 字节级_一次读一小段的流也能完整解出多个事件() {
        val bytes = "data: one\n\ndata: two\n\n".toByteArray(Charsets.UTF_8)
        val chunks = bytes.toList().chunked(3).map { it.toByteArray() }
        assertEquals("[message]one | [message]two", render(decodeBytes(chunks)))
    }
}
