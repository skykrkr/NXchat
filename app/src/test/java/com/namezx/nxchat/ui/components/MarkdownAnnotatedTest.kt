package com.namezx.nxchat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 把行内语法画成 AnnotatedString 之后的断言。
 *
 * 为什么这条要单测：链接的「可点范围」是 [linkUrlAtOffset] 做命中测试的唯一依据，
 * 一旦区间算错（或者没写进去），界面上文字还是蓝的，但点了没反应——
 * 这种坏法肉眼看不出来，只能在这里守住。
 *
 * 另一半同样重要：文本里**不许出现链接注解**。带了链接注解，框架会在抬手那一下自己打开链接，
 * 长按链接松手也照开（真机上表现为「消息菜单弹了、浏览器也开了」），外层手势拦不住。
 */
class MarkdownAnnotatedTest {

    @Test
    fun `链接写进命中区且文字不带方括号`() {
        val a = mdInline("看 [文档](https://a.test/doc) 吧")
        assertEquals("看 文档 吧", a.text)
        val hit = a.getStringAnnotations(LINK_URL_TAG, 0, a.length)
        assertEquals(1, hit.size)
        assertEquals("https://a.test/doc", hit[0].item)
        assertEquals("文档", a.text.substring(hit[0].start, hit[0].end))
    }

    @Test
    fun `命中区只盖住链接那几个字`() {
        val a = mdInline("看 [文档](https://a.test/doc) 吧")
        assertEquals(null, linkUrlAtOffset(a, 0))
        assertEquals("https://a.test/doc", linkUrlAtOffset(a, a.text.indexOf("文档")))
        assertEquals(null, linkUrlAtOffset(a, a.length - 1))
    }

    @Test
    fun `未闭合的链接不产生可点区间也不留源码`() {
        val a = mdInline("看 [文档](https://a.te")
        assertEquals("看 文档", a.text)
        assertTrue(a.getStringAnnotations(LINK_URL_TAG, 0, a.length).isEmpty())
    }

    @Test
    fun `公式与图片都不吐美元符与叹号方括号`() {
        val a = mdInline("质能 \$E=mc^2\$ 见图 ![图](https://a.test/i.png)")
        assertTrue(!a.text.contains("\$"))
        assertTrue(!a.text.contains("!["))
        assertTrue(a.text.contains("E=mc^2"))
        // 行内图片退化成可点文字，目标指向原图
        val urls = a.getStringAnnotations(LINK_URL_TAG, 0, a.length).map { it.item }
        assertTrue(urls.contains("https://a.test/i.png"))
    }

    @Test
    fun `自动链接补全协议头后可点`() {
        val a = mdInline("看 <example.com/a>")
        val urls = a.getStringAnnotations(LINK_URL_TAG, 0, a.length).map { it.item }
        assertEquals(listOf("https://example.com/a"), urls)
    }

    @Test
    fun `钱不会被画成公式`() {
        val a = mdInline("一共 \$5")
        assertEquals("一共 \$5", a.text)
    }

    @Test
    fun `文本里一个链接注解都没有——框架不会自己开链接`() {
        // 长按链接开浏览器的根因守卫：只要文本里没有链接注解，抬手时就没有
        // 「框架直接打开链接」这条通道，开不开全看我们自己的手势。
        val samples = listOf(
            "看 [文档](https://a.test/doc) 吧",
            "看 [文档](https://a.te",
            "质能 \$E=mc^2\$ 见图 ![图](https://a.test/i.png)",
            "看 <example.com/a>",
            "详见 https://a.test/x?y=1 与 example.com/y",
            "`行内代码` 与 [链接](https://a.test/doc) 混排",
        )
        for (s in samples) {
            val a = mdInline(s)
            assertTrue("不该有链接注解：$s", a.getLinkAnnotations(0, a.length).isEmpty())
        }
    }

    @Test
    fun `流式淡入的文本也没有链接注解，命中区照旧`() {
        val a = mdFaded(mdRuns("看 [文档](https://a.test/doc)", predict = true), fade = null, nowMs = 0L)
        assertTrue(a.getLinkAnnotations(0, a.length).isEmpty())
        assertEquals("https://a.test/doc", linkUrlAtOffset(a, a.text.indexOf("文档")))
    }
}
