package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 测什么：Chat 前缀续写（prefix: true）的拼接规则 [appendContinuation]，以及
 * 显示 / 落库 / 朗读三处按 [StreamState.exactContinuation] 同源分派。
 *
 * 为什么值得测：Chat beta 返回的是紧跟前缀的精确新增——词尾自带前导空格、词中没有空格。
 * 如果仍套旧的 joinContinuation，`appl` + `esto` 会被补成 `appl esto` 把词拆开；
 * 而只改了显示没改落库（或反过来）又会出现屏上 / 库里 / 朗读三份正文不一致。
 */
class ExactContinuationTest {

    // ---------- ① 原样拼接 ----------

    @Test
    fun `词中续写不插空格 新增原文直接接在基干后面`() {
        // 原文一字不改：…appl + esto → …applesto（旧路径会补成 …appl esto，把词拆开）
        assertEquals("…applesto", appendContinuation("…appl", "esto"))
        // 新增正好是词的剩余部分时，拼出来就是完整单词
        assertEquals("…apples", appendContinuation("…appl", "es"))
        assertEquals("Mountain", appendContinuation("Moun", "tain"))
    }

    @Test
    fun `词尾续写保留新增自带的前导空格`() {
        assertEquals("…red apples and ripe", appendContinuation("…red apples and", " ripe"))
        assertEquals("…red apples and deep", appendContinuation("…red apples and", " deep"))
    }

    @Test
    fun `新增为空或只有空白时返回原前缀`() {
        val base = "The sample works as"
        assertEquals(base, appendContinuation(base, ""))
        assertEquals(base, appendContinuation(base, " "))
        assertEquals(base, appendContinuation(base, " \n\t　"))
        assertEquals("", appendContinuation("", " \n"))
    }

    @Test
    fun `前缀为空时新增原样返回`() {
        assertEquals("hello", appendContinuation("", "hello"))
        assertEquals(" 前导空白", appendContinuation("", " 前导空白"))
        assertEquals("", appendContinuation("", ""))
    }

    @Test
    fun `中文与标点原样拼不补空格`() {
        assertEquals("苹果是一种深受喜爱的水果", appendContinuation("苹果是一种", "深受喜爱的水果"))
        assertEquals("前半截，后面新增的内容", appendContinuation("前半截", "，后面新增的内容"))
        assertEquals("mix the flour with two cups of water, then stir", appendContinuation("mix the flour with two cups of water", ", then stir"))
        assertEquals("第一段\n\n第二段", appendContinuation("第一段", "\n\n第二段"))
    }

    @Test
    fun `已有空白不重复加也不删`() {
        assertEquals("as  a simple", appendContinuation("as ", " a simple"))
        assertEquals("as a simple", appendContinuation("as", " a simple"))
        assertEquals("as a simple", appendContinuation("as ", "a simple"))
    }

    @Test
    fun `旧路径 joinContinuation 规则保持不变`() {
        // 同样的输入在新路径原样拼、在旧路径按已知规则补空格：两条路径互不影响
        assertEquals("…appl esto", joinContinuation("…appl", "esto"))
        assertEquals("…applesto", appendContinuation("…appl", "esto"))
        // 新增已带前导空格时两条路径结果相同：都不重复加空格
        assertEquals("red apples and ripe", joinContinuation("red apples and", " ripe"))
        assertEquals("red apples and ripe", appendContinuation("red apples and", " ripe"))
    }

    // ---------- ② 状态三处同源分派 ----------

    @Test
    fun `exactContinuation 为 true 时显示落库朗读都原样拼`() {
        val state = StreamState(assistantId = "a1", baseText = "…appl", exactContinuation = true)
        state.text.append("esto")
        assertEquals("…applesto", state.fullText())
        assertEquals("…applesto", state.storedBody())
        assertEquals("…applesto", liveReplyText("…appl", state.text, exactContinuation = true))
        assertEquals("…applesto", continuationText("…appl", state.text, exact = true))
        // 原始新增不改写：状态里仍只有本轮收到的字
        assertEquals("esto", state.text.toString())
    }

    @Test
    fun `exactContinuation 为 true 时前导空格版同源`() {
        val state = StreamState(assistantId = "a1", baseText = "…red apples and", exactContinuation = true)
        state.text.append(" ripe")
        val expected = "…red apples and ripe"
        assertEquals(expected, state.fullText())
        assertEquals(expected, state.storedBody())
        assertEquals(expected, liveReplyText("…red apples and", state.text, exactContinuation = true))
    }

    @Test
    fun `exactContinuation 为 true 时只有空白的新增不往尾巴补`() {
        val state = StreamState(assistantId = "a1", baseText = "…red apples and", exactContinuation = true)
        state.text.append(" \n\n")
        assertEquals("…red apples and", state.fullText())
        assertEquals("…red apples and", state.storedBody())
        assertEquals("…red apples and", liveReplyText("…red apples and", state.text, exactContinuation = true))
    }

    @Test
    fun `exactContinuation 默认 false 时旧规则不变`() {
        val state = StreamState(assistantId = "a1", baseText = "The sample works as")
        state.text.append("a simple demo")
        val expected = "The sample works as a simple demo"
        assertEquals(expected, state.fullText())
        assertEquals(expected, state.storedBody())
        assertEquals(expected, liveReplyText("The sample works as", state.text))
        assertEquals(expected, continuationText("The sample works as", state.text, exact = false))
    }

    @Test
    fun `exactContinuation 为 true 但基干为空时与全新回复一致`() {
        val state = StreamState(assistantId = "a1", exactContinuation = true)
        state.text.append("hello world")
        assertEquals("hello world", state.fullText())
        assertEquals("hello world", state.storedBody())
        assertEquals("hello world", liveReplyText("", state.text, exactContinuation = true))
    }
}
