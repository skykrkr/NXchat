package com.namezx.nxchat.ui.chat.selection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import com.namezx.nxchat.markdown.MarkdownParser
import com.namezx.nxchat.markdown.MdBlock

/**
 * 「复制整条」的纯文本转换，与原子选中的判据。
 *
 * 守这两件事是因为它们都**只在界面上看一眼就会被当成正常**：
 *  - 整条复制出去要是还夹着 `**`、`###`、``` ```，用户复制出去拿去用就是脏数据；
 *  - 代码块 / 图片 / 公式要是被当成「可以逐字选」的普通段落，
 *    整块复制那条路径就永远走不到（长按会去拉选区，而不是选中整块）。
 *
 * 都是纯函数，不需要 Android 环境。
 */
class TextSelectionPlainTextTest {

    // ---- 行内标记：一律去掉，只留人能读的字 ----

    @Test
    fun 粗体行内代码链接的标记都被去掉() {
        val src = "看 **重点** 和 `code`，详见[文档](https://example.com/a)"
        assertEquals("看 重点 和 code，详见文档", MarkdownPlainText.of(src))
    }

    @Test
    fun 链接没有可见文字时用地址本身() {
        assertEquals("见 https://example.com/x", MarkdownPlainText.of("见 [](https://example.com/x)"))
    }

    @Test
    fun 标题去掉井号() {
        assertEquals("二级标题", MarkdownPlainText.of("## 二级标题"))
    }

    // ---- 块级：代码 / 列表 / 表格 / 公式 / 图片 ----

    @Test
    fun 代码块去掉围栏但正文一个字不动() {
        val src = "```kotlin\nval a = 1\nval b = 2\n```"
        assertEquals("val a = 1\nval b = 2", MarkdownPlainText.of(src))
    }

    @Test
    fun 无序列表每项加圆点() {
        assertEquals("• 甲\n• 乙", MarkdownPlainText.of("- 甲\n- 乙"))
    }

    @Test
    fun 有序列表保留序号且重新编号() {
        // 原文手动写乱了序号也要按实际顺序重排，否则复制出去是一条错序清单
        assertEquals("1. 甲\n2. 乙", MarkdownPlainText.of("3. 甲\n7. 乙"))
    }

    @Test
    fun 表格按列摊平() {
        val src = "| 名 | 值 |\n|---|---|\n| a | 1 |"
        assertEquals("名 | 值\na | 1", MarkdownPlainText.of(src))
    }

    @Test
    fun 公式只留公式源码() {
        assertEquals("a^2 + b^2 = c^2", MarkdownPlainText.of("$$\na^2 + b^2 = c^2\n$$"))
    }

    @Test
    fun 独立图片给地址() {
        assertEquals("https://example.com/p.png", MarkdownPlainText.of("![示意图](https://example.com/p.png)"))
    }

    @Test
    fun 分隔线不进纯文本() {
        assertEquals("上\n\n下", MarkdownPlainText.of("上\n\n---\n\n下"))
    }

    // ---- 引用角标：在抽屉里抹掉（设计约定） ----

    @Test
    fun 引用角标被抹掉() {
        assertEquals("答案是四十二。", MarkdownPlainText.of("答案是四十二[citation:3]。"))
    }

    @Test
    fun 多个角标与连续角标都抹掉() {
        assertEquals("甲乙", MarkdownPlainText.of("甲[citation:1][citation:12]乙"))
    }

    // ---- 原子选中：哪些块整块选、复制什么 ----

    @Test
    fun 代码块原子选中复制正文() {
        val payload = atomicPayloadOf(MdBlock.Code("kotlin", "val a = 1"), "m1#b0")
        assertNotNull(payload)
        assertEquals(AtomicKind.Code, payload!!.kind)
        assertEquals("val a = 1", payload.copyText)
        assertEquals("m1#b0", payload.key)
        assertEquals("复制代码", payload.kind.copyLabel)
    }

    @Test
    fun 图片原子选中复制地址() {
        val payload = atomicPayloadOf(MdBlock.Image("图", "https://example.com/p.png"), "m1#b2")
        assertNotNull(payload)
        assertEquals(AtomicKind.Image, payload!!.kind)
        assertEquals("https://example.com/p.png", payload.copyText)
        assertEquals("复制链接", payload.kind.copyLabel)
    }

    @Test
    fun 公式原子选中复制latex() {
        val payload = atomicPayloadOf(MdBlock.Math("a+b"), "m1#b3")
        assertNotNull(payload)
        assertEquals(AtomicKind.Math, payload!!.kind)
        assertEquals("a+b", payload.copyText)
    }

    @Test
    fun 没有地址的图片不参与原子选中() {
        // 复制出去是空串，等于给了个坏按钮
        assertNull(atomicPayloadOf(MdBlock.Image("只有说明", ""), "m1#b4"))
    }

    @Test
    fun 段落标题表格不是原子块() {
        // 这些是连续文字，应该走原地选择逐字选
        assertNull(atomicPayloadOf(MdBlock.Paragraph("正文"), "m1#b5"))
        assertNull(atomicPayloadOf(MdBlock.Heading(1, "标题"), "m1#b5"))
        assertNull(atomicPayloadOf(MdBlock.Table(listOf("a"), listOf(listOf("1"))), "m1#b5"))
        assertNull(atomicPayloadOf(MdBlock.Divider, "m1#b6"))
    }

    @Test
    fun 解析器给出的块能直接喂给原子判据() {
        // 防止「解析器改了块的切法、原子选中没跟上」这类漂移
        val blocks = MarkdownParser.parse("前言\n\n```\nx = 1\n```\n\n![图](https://e.com/a.png)")
        val payloads = blocks.mapIndexedNotNull { i, block -> atomicPayloadOf(block, "m#b$i") }
        assertEquals(2, payloads.size)
        assertEquals(AtomicKind.Code, payloads[0].kind)
        assertEquals(AtomicKind.Image, payloads[1].kind)
    }
}
