package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 测什么：继续生成的拼接边界 [joinContinuation]（续写丢空格），
 * 以及显示 / 落库 / 朗读三处读到的全文是不是同一条规则。
 *
 * 为什么值得测：服务端续写的首个 text_delta 会丢前导空白（已复现），
 * 停止稿末尾又没有尾随空白；裸拼会把 `as`+`a simple` 拼成 `asa`、`and`+`The` 拼成 `andThe`。
 * 修法只是客户端边界补一个空格，不能改请求前缀 / 不能动已有空白 / 不能给中文加空格。
 */
class ContinuationJoinTest {

    // ---------- ① 合成案例：停止在词尾后继续 ----------

    @Test
    fun `停止在 as 后继续 a simple_补一个空格`() {
        assertEquals(
            "The sample works as a simple demo for this check.",
            joinContinuation("The sample works as", "a simple demo for this check."),
        )
    }

    @Test
    fun `合成样例_and 加 The_补一个空格`() {
        assertEquals(
            "…orchard apples and The harvest begins…",
            joinContinuation("…orchard apples and", "The harvest begins…"),
        )
    }

    @Test
    fun `配料文本_加 with_补一个空格`() {
        assertEquals(
            "stir the mixture with with a wooden spoon…",
            joinContinuation("stir the mixture with", "with a wooden spoon…"),
        )
    }

    // ---------- ② 已有空白不重复加 ----------

    @Test
    fun `前缀末尾已有空格_不再补`() {
        assertEquals("as a simple", joinContinuation("as ", "a simple"))
    }

    @Test
    fun `新增开头已有空格_不再补`() {
        assertEquals("as a simple", joinContinuation("as", " a simple"))
    }

    @Test
    fun `两边都有空白_原样拼不加也不删`() {
        assertEquals("as  a simple", joinContinuation("as ", " a simple"))
    }

    @Test
    fun `前缀以换行结尾_不再补空格`() {
        assertEquals("第一段\nSecond", joinContinuation("第一段\n", "Second"))
    }

    @Test
    fun `新增以换行开头_不再补空格`() {
        assertEquals("as\nsimple", joinContinuation("as", "\nsimple"))
    }

    // ---------- ③ 新增为空 / 只有空白 ----------

    @Test
    fun `新增为空_原样返回前缀`() {
        assertEquals("The sample works as", joinContinuation("The sample works as", ""))
    }

    @Test
    fun `新增只有空白_不往正文尾巴补空白`() {
        assertEquals("The sample works as", joinContinuation("The sample works as", " \n\t　"))
        assertEquals("The sample works as", joinContinuation("The sample works as", " "))
    }

    @Test
    fun `前缀为空_新增原样返回`() {
        assertEquals("hello", joinContinuation("", "hello"))
        assertEquals("", joinContinuation("", ""))
        assertEquals("", joinContinuation("", " \n"))
    }

    // ---------- ④ 中文 / 日文不加 ----------

    @Test
    fun `中文之间不加空格`() {
        assertEquals("前半截，后面新增的内容", joinContinuation("前半截", "，后面新增的内容"))
        assertEquals("苹果是一种深受喜爱的水果", joinContinuation("苹果是一种", "深受喜爱的水果"))
    }

    @Test
    fun `中文句号后接英文也不加空格`() {
        assertEquals("cultures喵。Apples are", joinContinuation("cultures喵。", "Apples are"))
    }

    @Test
    fun `日文之间不加空格`() {
        assertEquals("りんごは果物です", joinContinuation("りんごは", "果物です"))
    }

    @Test
    fun `中文标点结尾不加空格`() {
        assertEquals("他说：你好", joinContinuation("他说：", "你好"))
        assertEquals("真的吗？是的", joinContinuation("真的吗？", "是的"))
        assertEquals("好，走吧", joinContinuation("好，", "走吧"))
    }

    // ---------- ⑤ 标点 / 数字 / 其它符号 ----------

    @Test
    fun `英文逗号后接新词_补一个空格`() {
        assertEquals("dietary fiber, Nutritionally, apples", joinContinuation("dietary fiber,", "Nutritionally, apples"))
        assertEquals("dietary fiber, Vitamin C", joinContinuation("dietary fiber,", "Vitamin C"))
    }

    @Test
    fun `分号冒号叹号问号与闭括号后接新词_补一个空格`() {
        assertEquals("one; two", joinContinuation("one;", "two"))
        assertEquals("note: this", joinContinuation("note:", "this"))
        assertEquals("Stop! Now", joinContinuation("Stop!", "Now"))
        assertEquals("Why? Because", joinContinuation("Why?", "Because"))
        assertEquals("(see above) and", joinContinuation("(see above)", "and"))
        assertEquals("[note] Then", joinContinuation("[note]", "Then"))
    }

    @Test
    fun `英文句号后接新句_补一个空格`() {
        assertEquals("goodness. The next", joinContinuation("goodness.", "The next"))
    }

    @Test
    fun `句号后接数字_不拆小数`() {
        assertEquals("3.14", joinContinuation("3.", "14"))
        assertEquals("版本 3.14", joinContinuation("版本 3.", "14"))
    }

    @Test
    fun `数字连写不拆_数字与字母之间补空格`() {
        assertEquals("2024", joinContinuation("20", "24"))
        assertEquals("Chapter 2", joinContinuation("Chapter", "2"))
        assertEquals("2024 year", joinContinuation("2024", "year"))
        assertEquals("1, 2", joinContinuation("1,", "2"))
    }

    @Test
    fun `连字符破折号斜杠引号不补空格`() {
        assertEquals("well-known", joinContinuation("well-", "known"))
        assertEquals("word—another", joinContinuation("word—", "another"))
        assertEquals("and/or", joinContinuation("and/", "or"))
        assertEquals("said \"hello\"", joinContinuation("said \"", "hello\""))
    }

    @Test
    fun `带重音的拉丁字母也算字母_照常补空格`() {
        assertEquals("un café au lait", joinContinuation("un café", "au lait"))
    }

    @Test
    fun `词中续写_纯文本无法区分_appl 加 e 按规则会补空格_已知限制`() {
        // 合成示例：前缀 `…there is an appl` 之后续写可能返回 `e for nearly…`（续完 apple）。
        // 规则只看边界字符，与 `as`+`a` 无法区分，按「两侧是拉丁字母」补空格；限制写在 joinContinuation 注释里。
        assertEquals(
            "…there is an appl e for nearly every taste",
            joinContinuation("…there is an appl", "e for nearly every taste"),
        )
    }

    @Test
    fun `判据纯函数直接可测`() {
        assertTrue(continuationNeedsSpace('d', 'T'))
        assertTrue(continuationNeedsSpace('s', 'a'))
        assertTrue(continuationNeedsSpace('g', 'a'))
        assertTrue(continuationNeedsSpace(',', 'N'))
        assertTrue(continuationNeedsSpace('.', 'T'))
        assertTrue(continuationNeedsSpace(')', 'a'))
        assertTrue(continuationNeedsSpace('4', 'y'))
        assertFalse(continuationNeedsSpace('3', '1'))
        assertFalse(continuationNeedsSpace('.', '1'))
        assertFalse(continuationNeedsSpace('。', 'A'))
        assertFalse(continuationNeedsSpace('—', 'a'))
        assertFalse(continuationNeedsSpace('-', 'k'))
    }

    // ---------- ⑥ 显示 / 落库 / 朗读同源 ----------

    @Test
    fun `显示_落库_朗读三处读同一条拼接规则`() {
        val state = StreamState(assistantId = "a1", baseText = "The sample works as")
        state.text.append("a simple snack")
        val expected = "The sample works as a simple snack"
        assertEquals(expected, state.fullText())
        assertEquals(expected, state.storedBody())
        assertEquals(expected, liveReplyText("The sample works as", state.text))
        // 原始新增不改写：状态里仍只放本轮收到的字
        assertEquals("a simple snack", state.text.toString())
    }

    @Test
    fun `逐拍到达_首拍起就带空格_后续不再重复加`() {
        val base = "The sample works as"
        val received = StringBuilder()
        received.append("a")
        assertEquals("The sample works as a", liveReplyText(base, received))
        assertEquals("The sample works as a", joinContinuation(base, received))
        received.append(" simple")
        assertEquals("The sample works as a simple", liveReplyText(base, received))
        received.append(" snack")
        assertEquals("The sample works as a simple snack", liveReplyText(base, received))
    }

    @Test
    fun `只有空白的新增_全文与落库都退回原文_显示也不拖空白`() {
        val state = StreamState(assistantId = "a1", baseText = "The sample works as")
        state.text.append(" \n\n")
        assertEquals("The sample works as", state.fullText())
        assertEquals("The sample works as", state.storedBody())
        assertEquals("The sample works as", liveReplyText("The sample works as", state.text))
    }

    @Test
    fun `已有前导空格的续写_落库与显示一致且不重复加`() {
        val state = StreamState(assistantId = "a1", baseText = "The sample works as")
        state.text.append(" a simple snack")
        val expected = "The sample works as a simple snack"
        assertEquals(expected, state.fullText())
        assertEquals(expected, state.storedBody())
        assertEquals(expected, liveReplyText("The sample works as", state.text))
    }

    @Test
    fun `中途落盘读到的 storedBody 与收尾 fullText 一致`() {
        val state = StreamState(assistantId = "a1", baseText = "…orchard apples and")
        state.text.append("The ")
        // 新增自己带着尾随空格就原样保留（只补边界那一个空格，不改新增内部的空白）
        assertEquals("…orchard apples and The ", state.storedBody())
        assertEquals(state.storedBody(), state.fullText())
        state.text.append("harvest")
        assertEquals("…orchard apples and The harvest", state.storedBody())
        assertEquals(state.storedBody(), state.fullText())
    }

    @Test
    fun `全新回复不走续写拼接_空基干原样`() {
        val state = StreamState(assistantId = "a1")
        state.text.append("hello world")
        assertEquals("hello world", state.fullText())
        assertEquals("hello world", state.storedBody())
        assertEquals("hello world", liveReplyText("", state.text))
    }
}
