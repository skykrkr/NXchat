package com.namezx.nxchat.ui.components

import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.ui.chat.CitationSource

/**
 * 测什么：正文里的 `[citation:N]` 画出来是什么（「正文标记」一半）。
 *
 * 三条硬要求都落在这里：
 *  1. **不许再看到源码**：渲染后的文本里不能有 `citation` 字样，也不能出现 `[`、`]`；
 *  2. **序号对到具体来源**：N 那颗数字要带上第 N 条来源的地址（点一下才开得对）；
 *  3. **降级不崩**：没有来源表（历史消息、导入归档）或序号越界时整段不画，不画坏数字、不抛异常。
 *
 * 还额外钉了「行内代码里的标记保持原文」与「相邻角标之间有细空格」——前者是别把用户要看的
 * 代码吃掉，后者是别把 `1``2` 粘成「12」。
 */
class CitationRenderTest {

    private val sources = listOf(
        CitationSource(index = 1, title = "第一条", url = "https://a.test/1", siteName = "A 站", snippet = "摘要一"),
        CitationSource(index = 2, title = "第二条", url = "https://b.test/2", siteName = "B 站", snippet = null),
    )

    /** 第 [at] 个字符上挂的链接目标（没有就 null）。 */
    private fun urlAt(text: AnnotatedString, at: Int): String? =
        text.getStringAnnotations(LINK_URL_TAG, at, at + 1).firstOrNull()?.item

    @Test
    fun `角标渲染成上标数字并指向对应来源`() {
        val a = mdInline("答案[citation:2]。", sources)

        assertEquals("答案\u20092\u2009。", a.text)
        assertTrue(!a.text.contains("citation"))
        assertTrue(!a.text.contains("["))
        // 数字那颗字上挂的就是第 2 条来源的地址
        val digit = a.text.indexOf('2')
        assertEquals("https://b.test/2", urlAt(a, digit))
    }

    /** 上标样式：字号比正文小、基线上移；行高不动（只改 span，不涉及行距）。 */
    @Test
    fun `角标字比正文小且抬到基线以上`() {
        val a = mdInline("答案[citation:1]。", sources)
        val digit = a.text.indexOf('1')
        val span = a.spanStyles.firstOrNull { digit >= it.start && digit < it.end }?.item

        assertNotNull(span)
        assertEquals(10f, span!!.fontSize.value, 0.001f)
        assertNotNull(span.baselineShift)
        assertTrue(span.baselineShift!!.multiplier > 0f)
    }

    /** 没有来源表：历史消息 / 导入归档走这条——整段角标不画，正文其余字一个不少。 */
    @Test
    fun `没有来源表时角标整段不画`() {
        val a = mdInline("答案[citation:1]和[citation:2]都在", emptyList())

        assertEquals("答案和都在", a.text)
    }

    /** 序号越界：不许崩、也不许画一颗点开没东西的数字。 */
    @Test
    fun `序号越界时角标整段不画`() {
        val a = mdInline("答案[citation:9]。", sources)

        assertEquals("答案。", a.text)
        // 0 不是合法序号（来源从 1 起）
        assertEquals("答案。", mdInline("答案[citation:0]。", sources).text)
    }

    /** 相邻两颗角标：各自成段、各挂各的地址，中间有细空格（不然会看成「12」）。 */
    @Test
    fun `相邻角标各自映射且不粘连`() {
        val a = mdInline("甲[citation:1][citation:2]乙", sources)

        assertEquals("甲\u20091\u2009\u20092\u2009乙", a.text)
        assertEquals("https://a.test/1", urlAt(a, a.text.indexOf('1')))
        assertEquals("https://b.test/2", urlAt(a, a.text.indexOf('2')))
    }

    /** 行内代码里写的是要给用户看的原文，不许变成角标。 */
    @Test
    fun `行内代码里的标记保持原文`() {
        val a = mdInline("写法是 `[citation:1]`", sources)

        assertEquals("写法是 [citation:1]", a.text)
        assertTrue(a.getStringAnnotations(LINK_URL_TAG, 0, a.length).isEmpty())
    }

    /** 角标与链接共存时互不影响：链接仍指向它自己的地址。 */
    @Test
    fun `角标与链接共存`() {
        val a = mdInline("见 [文档](https://doc.test/a)[citation:1]", sources)
        val digit = a.text.indexOf('1')

        assertEquals("https://doc.test/a", urlAt(a, a.text.indexOf("文档")))
        assertEquals("https://a.test/1", urlAt(a, digit))
    }
}
