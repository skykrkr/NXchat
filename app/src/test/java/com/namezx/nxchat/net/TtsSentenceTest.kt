package com.namezx.nxchat.net

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 朗读的文本侧纯函数：切块、过滤、音色取值、错误文案、流式裁头尾静音。
 *
 * 为什么不测网络与播放：切块是「读出来像不像人话」的唯一决定因素，且完全离线可判；
 * 请求与 AudioTrack 依赖设备环境，JVM 单测只覆盖纯逻辑。
 *
 * 门槛是「第一块 120 字、之后每块 280 字、硬上限 400 字」（见 `SentenceBuffer` 的实测依据），
 * 所以下面凡是「够长可以送出去」的样例都必须真的越过对应门槛。
 */
class TtsSentenceTest {

    /** 一句 14 字，用来凑块；正文里的句子边界就在这 14 字之后。 */
    private val one = "今天天气很好，正好出去走走。"

    // ── 切块 ────────────────────────────────────────────────────────────────

    @Test
    fun `第一块攒够 120 字才送，不再一有句号就送`() {
        val buf = SentenceBuffer()
        // 8 句＝112 字，还差一点到第一块门槛：一个字都不该送出去
        assertTrue(buf.feed(one.repeat(8)).isEmpty())
        // 第 9 句补齐到 126 字，才交出一整块
        assertEquals(listOf(one.repeat(9)), buf.feed(one))
    }

    @Test
    fun `第二块起用 280 字门槛`() {
        val buf = SentenceBuffer()
        buf.feed(one.repeat(9))
        // 再喂 20 句＝280 字，正好在第一块之后的第一个够长边界上切开
        assertEquals(listOf(one.repeat(20)), buf.feed(one.repeat(20)))
    }

    /** 段落结束（空行）且够 60 字就切：一段读完了就该停一下，不必为凑字数跟下一段拼。 */
    @Test
    fun `段落结束且够长就切`() {
        val buf = SentenceBuffer()
        val out = buf.feed(one.repeat(5) + "\n\n" + one.repeat(20))
        assertEquals(2, out.size)
        assertEquals(one.repeat(5), out[0])
        assertEquals(one.repeat(20), out[1])
    }

    /** 太短的段落（2 个字）并到下一段里：单独一次请求只为读两个字，接缝反而更多。 */
    @Test
    fun `过短的段落并到下一块`() {
        val buf = SentenceBuffer()
        val out = buf.feed("短。\n\n" + one.repeat(10))
        assertEquals(1, out.size)
        assertTrue("短段落要并进同一块", out[0].startsWith("短。"))
        assertTrue(out[0].contains("今天天气很好"))
    }

    @Test
    fun `流式小口喂也不会在句边界处切`() {
        val buf = SentenceBuffer()
        val text = one.repeat(9)
        var blocks = 0
        var i = 0
        while (i < text.length) {
            blocks += buf.feed(text.substring(i, minOf(i + 3, text.length))).size
            i += 3
        }
        assertEquals("一块都没到门槛就不该切", 1, blocks)
    }

    @Test
    fun `小数点不切句`() {
        val buf = SentenceBuffer()
        assertTrue(buf.feed("圆周率约等于 3.14，记到两位就够用了。").isEmpty())
        val out = buf.feed(one.repeat(8))
        assertTrue("3.14 不能被当成句号切开", out[0].contains("3.14"))
    }

    @Test
    fun `英文句点后跟空白才切`() {
        val buf = SentenceBuffer()
        val en = "Autumn leaves turn red and gold. "
        val out = buf.feed(en.repeat(6))
        assertEquals(1, out.size)
        assertTrue("切点必须落在句末空白之后", out[0].endsWith("gold."))
    }

    @Test
    fun `换行也算句边界，但仍要攒够一块`() {
        val buf = SentenceBuffer()
        // 每行 3 个字：第 31 行时去标记后的正文（含行内换行）刚好越过第一块门槛 120 字
        val out = buf.feed("第一项\n".repeat(40))
        assertEquals(1, out.size)
        assertEquals(31, out[0].split("\n").size)
        assertTrue("必须是整行整行地成块，不能切在半行上", out[0].split("\n").all { it == "第一项" })
    }

    @Test
    fun `句尾引号跟着上一句`() {
        val buf = SentenceBuffer()
        val out = buf.feed("他说：“今天天气真不错，我们出去走走吧，正好散散心。”" + one.repeat(8))
        assertTrue("引号必须跟上一句走，不能拆到块首", out[0].contains("散散心。”"))
    }

    /**
     * 真实回复的形状：三句都很短，加起来也不到第一块门槛。
     * 这种情况不能提前切——一提前就是三处接缝、三份头尾静音。
     */
    @Test
    fun `整段都不够一块时凑够再一次送出，尾巴等 flush`() {
        val buf = SentenceBuffer()
        assertTrue(buf.feed("你好喵！很高兴见到你喵！有什么想聊的吗喵？").isEmpty())
        assertEquals("你好喵！很高兴见到你喵！有什么想聊的吗喵？", buf.flush())
    }

    /** 反过来：够长的块一到边界就送出去，不用等 flush。 */
    @Test
    fun `够长的一到边界就送出，不等 flush`() {
        val buf = SentenceBuffer()
        assertEquals(listOf(one.repeat(9)), buf.feed(one.repeat(9)))
        assertNull(buf.flush())
    }

    /** 标记占掉的字数不算数：`1. `、`- `、空行不能把三字碎片凑成「够长」。 */
    @Test
    fun `标记不算字数，碎片仍要并到下一块`() {
        val buf = SentenceBuffer()
        // 原始长度 14（含 "1. "、两撇星号与换行），去掉标记只剩「重点在这」四个字
        assertTrue(buf.feed("1. **重点在这**\n").isEmpty())
        val out = buf.feed(one.repeat(9))
        assertEquals(1, out.size)
        assertTrue("短碎片要并到同一块里", out[0].startsWith("重点在这"))
    }

    /** 真实回复的形状二：英文编号列表，每行一句；编号「1.」不能被当成句号切开。 */
    @Test
    fun `真实英文列表：编号不当句号`() {
        val buf = SentenceBuffer()
        val text = "1. Autumn leaves turn red and gold.\n2. They drift slowly to the ground.\n" +
            "3. The wind carries them far away.\n4. Winter is coming soon enough.\n" +
            "5. Everything sleeps beneath the snow.\n"
        val out = buf.feed(text)
        assertEquals(1, out.size)
        assertTrue("编号被去掉但整句要完整", out[0].startsWith("Autumn leaves turn red and gold."))
        assertTrue(out[0].contains("They drift slowly to the ground."))
    }

    @Test
    fun `没有标点的长句会按上限断开`() {
        val buf = SentenceBuffer()
        val out = buf.feed("啊".repeat(500))
        assertEquals(1, out.size)
        assertEquals("到 400 字硬上限就断开，不能一直等", 400, out[0].length)
    }

    @Test
    fun `只有标点的片段被丢弃`() {
        val buf = SentenceBuffer()
        assertTrue(buf.feed("。。。".repeat(60)).isEmpty())
        assertNull("全是标点，没有可朗读的内容", buf.flush())
    }

    @Test
    fun `flush 交出最后半块`() {
        val buf = SentenceBuffer()
        assertTrue(buf.feed("这一句到最后也没有标点").isEmpty())
        assertEquals("这一句到最后也没有标点", buf.flush())
    }

    // ── 正文过滤 ────────────────────────────────────────────────────────────

    @Test
    fun `围栏代码块一个字都不朗读`() {
        val body = "先看代码：\n```kotlin\nval secret = 42\nprintln(secret)\n```\n然后就没有了。"
        val speakable = TtsText.speakablePrefix(body)
        assertFalse("代码块内容不能被朗读", speakable.contains("secret"))
        assertFalse(speakable.contains("```"))
        assertTrue(speakable.contains("先看代码"))
        assertTrue(speakable.contains("然后就没有了"))
    }

    @Test
    fun `没闭合的围栏也整段不朗读`() {
        val speakable = TtsText.speakablePrefix("说明一句。\n```python\nprint('还没写完")
        assertFalse(speakable.contains("print"))
        assertTrue(speakable.contains("说明一句"))
    }

    @Test
    fun `行内标记不影响朗读文本`() {
        val plain = TtsText.plainForSpeech(
            "## 标题\n- 列表项 **重点**\n> 引用一句\n[点这里](https://example.com/x)\n![图注](https://example.com/a.png)\n1. 第一步",
        )
        assertFalse(plain.contains("#"))
        assertFalse(plain.contains("**"))
        assertFalse(plain.contains("- "))
        assertFalse(plain.contains("https://"))
        assertFalse("图片的图注不是正文，不朗读", plain.contains("图注"))
        assertTrue(plain.contains("标题"))
        assertTrue(plain.contains("重点"))
        assertTrue(plain.contains("点这里"))
        assertTrue(plain.contains("第一步"))
    }

    @Test
    fun `表格行不朗读`() {
        val plain = TtsText.plainForSpeech("| 列一 | 列二 |\n|---|---|\n正常一句话。")
        assertFalse(plain.contains("列一"))
        assertTrue(plain.contains("正常一句话"))
    }

    // ── 音色取值 ────────────────────────────────────────────────────────────

    @Test
    fun `音色取值域照开源 chat`() {
        // 开源 chat：services/api/speech.ts:11 `TtsVoice = 'stella' | 'tide'`
        assertEquals(listOf("stella", "tide"), TtsVoice.entries.map { it.id })
        // 默认 stella（services/settings.ts:97）
        assertEquals(TtsVoice.STELLA, TtsVoice.fromId(null))
        assertEquals(TtsVoice.STELLA, TtsVoice.fromId(""))
        assertEquals(TtsVoice.TIDE, TtsVoice.fromId("tide"))
        // 不认识的值回落默认，不抛异常
        assertEquals(TtsVoice.STELLA, TtsVoice.fromId("nova"))
    }

    // ── 失败文案 ────────────────────────────────────────────────────────────

    @Test
    fun `朗读失败都有中文提示`() {
        assertEquals("这条回答暂时无法朗读", describeTtsError(ApiError.Http(400, "bad")))
        assertEquals("API Key 无效或已过期，请到设置里重新填写", describeTtsError(ApiError.Http(401, "x")))
        assertEquals("网络连接异常，请稍后重试", describeTtsError(ApiError.Network(java.io.IOException("boom"))))
        assertEquals("朗读失败，请稍后再试", describeTtsError(IllegalStateException("?")))
        // 本地前置校验（没填 Key / 没有正文）直接用 detail 那句人话
        assertEquals(TtsApi.MISSING_KEY, describeTtsError(ApiError.Http(0, TtsApi.MISSING_KEY)))
    }

    // ── 流式裁头尾静音 ──────────────────────────────────────────────────────

    /** 按 24kHz 拼一段 PCM：每项是「多少个样本 to 幅度」。 */
    private fun pcm(vararg parts: Pair<Int, Int>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for ((count, amp) in parts) {
            repeat(count) {
                out.write(amp and 0xFF)
                out.write((amp shr 8) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    private fun sampleCount(pcm: ByteArray): Int = pcm.size / TtsApi.BYTES_PER_SAMPLE

    private fun ms(count: Int): Int = TtsApi.SAMPLE_RATE * count / 1000

    /**
     * 实测形状：服务端每块段首约 280ms、段尾约 190ms 的真 0 静音。
     * 流式裁完只剩「整段语音 ＋ 段尾保留 60ms」，段首一点不留——
     * 接缝从 280+190=470ms 降到 60ms，这就是「隔一段断一下」被拿掉的地方。
     */
    @Test
    fun `块首静音全丢、块尾只留保留量`() {
        val raw = pcm(ms(280) to 0, ms(1000) to 8000, ms(190) to 0)
        val cutter = TtsPcm.EdgeCutter()
        val head = cutter.feed(raw)
        val tail = cutter.finish()
        // 送进播放器的只有「1 秒语音 + 60ms 尾巴」，段首 280ms 与多出来的 130ms 尾巴都没了
        assertEquals(ms(1000) + ms(TtsPcm.KEEP_TAIL_MS), sampleCount(head) + sampleCount(tail))
        assertEquals(280 + (190 - TtsPcm.KEEP_TAIL_MS), cutter.droppedMs())
    }

    @Test
    fun `整块都是静音时不产出任何字节`() {
        val cutter = TtsPcm.EdgeCutter()
        assertTrue(cutter.feed(pcm(ms(500) to 0)).isEmpty())
        assertTrue(cutter.finish().isEmpty())
    }

    @Test
    fun `首尾本来就没有静音时不改长度`() {
        val cutter = TtsPcm.EdgeCutter()
        val raw = pcm(ms(1000) to 8000)
        assertEquals(raw.size, cutter.feed(raw).size)
        assertTrue(cutter.finish().isEmpty())
    }

    /** 门限只是挡底噪：正常的轻声（-30 dBFS 左右）不能被当成静音吃掉。 */
    @Test
    fun `轻声不被裁掉`() {
        val quiet = TtsPcm.SILENCE_THRESHOLD + 200
        val cutter = TtsPcm.EdgeCutter()
        val raw = pcm(ms(300) to quiet, ms(500) to 8000, ms(300) to quiet)
        assertEquals("轻声算语音，一点都不该被裁", raw.size, cutter.feed(raw).size + cutter.finish().size)
    }

    /** 幅度恰好等于门限的算静音（服务端的真 0 与底噪都在门限以内）。 */
    @Test
    fun `等于门限的样本算静音`() {
        val thr = TtsPcm.SILENCE_THRESHOLD
        val cutter = TtsPcm.EdgeCutter()
        val raw = pcm(ms(300) to thr, ms(500) to 8000, ms(300) to thr)
        val total = sampleCount(cutter.feed(raw)) + sampleCount(cutter.finish())
        assertTrue("头尾静音应当被裁掉", total < sampleCount(raw))
        assertEquals(ms(500) + ms(TtsPcm.KEEP_TAIL_MS), total)
    }

    // ── 半帧续接（回归：`read()` 返回奇数长度） ──────────────────────────────

    /**
     * 防复发：`InputStream.read()` 返回奇数长度时，尾部半个样本不能丢。
     *
     * 丢一次后面全部错位半帧，听到的是满刻度噪声（实测相邻样本相关性 0.90→0.05）。
     * 这里把同一段 PCM 用「奇数长度的读」切开发，断言拼出来的字节序列与一次性读取**完全一致**。
     */
    @Test
    fun `奇数长度的读也能拼回原来的样本序列`() {
        val raw = pcm(61 to 1234, 7 to -5000, 200 to 20000, 1 to 0, 33 to 777, 9 to 30000)
        val aligner = FrameAligner()
        val got = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64)
        val sizes = intArrayOf(3, 5, 7, 11, 1, 2, 13)
        var i = 0
        var k = 0
        while (i < raw.size) {
            val take = minOf(sizes[k % sizes.size], raw.size - i)
            k += 1
            // 与生产代码同一姿势：先 prepare 拿到「从哪写」，写完再 align 取可用长度
            val start = aligner.prepare(buffer)
            System.arraycopy(raw, i, buffer, start, take)
            i += take
            val usable = aligner.align(buffer, start + take)
            got.write(buffer, 0, usable)
        }
        assertArrayEquals("半帧续接后必须和一次性读取逐字节相同", raw, got.toByteArray())
        assertTrue("这条用例必须真的触发奇数读，否则等于没测", aligner.oddReads > 0)
    }
}
