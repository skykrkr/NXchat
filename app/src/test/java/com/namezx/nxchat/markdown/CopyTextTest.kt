package com.namezx.nxchat.markdown

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 原文复制去引用标记的纯函数单测。
 *
 * 守住口径：只删引用标记源码，其余字符（Markdown 符号、换行、空白、标点）逐个原样保留；
 * 行内代码与围栏代码块里的同类字面是代码内容，不能动；转义写法和普通方括号不误删。
 */
class CopyTextTest {

    // ---- 三种标记形态：整段删除，前后字不丢 ----

    @Test
    fun 方括号纯序号标记被删() {
        assertEquals("答案是四十二。", CopyText.withoutCitations("答案是四十二[citation:3]。"))
    }

    @Test
    fun 方括号带行号标记被删() {
        assertEquals("某发现。", CopyText.withoutCitations("某发现[citation:3+L14]。"))
    }

    @Test
    fun 全角带行号标记被删() {
        assertEquals("某发现。", CopyText.withoutCitations("某发现【3+L14】。"))
    }

    @Test
    fun 相邻与连续标点都不丢() {
        val src = "甲[citation:1][citation:12]乙【2+L5】，丙[citation:3+L14]；丁"
        assertEquals("甲乙，丙；丁", CopyText.withoutCitations(src))
    }

    // ---- Markdown 符号保留（与「复制整条」不同，原文口径） ----

    @Test
    fun 标题粗体列表链接语法完整保留() {
        val src = "## 标题\n\n- **粗体**与*斜体*\n- [链接](https://example.com/a)[citation:1]\n> 引用[citation:2]"
        val expected = "## 标题\n\n- **粗体**与*斜体*\n- [链接](https://example.com/a)\n> 引用"
        assertEquals(expected, CopyText.withoutCitations(src))
    }

    // ---- 代码里的同类字面原样保留 ----

    @Test
    fun 行内代码里的标记保留() {
        val src = "写法 `[citation:3]` 与 `【3+L14】` 都是代码，正文[citation:4]删掉"
        assertEquals("写法 `[citation:3]` 与 `【3+L14】` 都是代码，正文删掉", CopyText.withoutCitations(src))
    }

    @Test
    fun 围栏代码块里的标记逐字保留() {
        val src = "前言[citation:1]\n```kotlin\nval s = \"[citation:2] 【3+L14】\"\n```\n后记[citation:3]"
        val expected = "前言\n```kotlin\nval s = \"[citation:2] 【3+L14】\"\n```\n后记"
        assertEquals(expected, CopyText.withoutCitations(src))
    }

    @Test
    fun 多个围栏代码块之间的正文仍会清洗() {
        val src = "```\n[citation:1]\n```\n中间[citation:2]文字\n```\n【3+L14】\n```\n尾[citation:4]"
        val expected = "```\n[citation:1]\n```\n中间文字\n```\n【3+L14】\n```\n尾"
        assertEquals(expected, CopyText.withoutCitations(src))
    }

    @Test
    fun 未闭合围栏一直保留到结尾() {
        val src = "外[citation:1]\n```\n内[citation:2]\n【3+L14】"
        assertEquals("外\n```\n内[citation:2]\n【3+L14】", CopyText.withoutCitations(src))
    }

    // ---- 转义与普通方括号不误删 ----

    @Test
    fun 转义的标记保持原始写法() {
        val src = "转义写法 \\[citation:3\\] 不是引用，\\[citation:3+L14\\] 也不是"
        assertEquals(src, CopyText.withoutCitations(src))
    }

    @Test
    fun 普通方括号与形状不符的全角括号不删() {
        val src = "普通[文字]与[1]和【3+14】以及【普通】都保留"
        assertEquals(src, CopyText.withoutCitations(src))
    }

    @Test
    fun 链接文字里的引用源码不按引用处理() {
        // 与 InlineSyntax 判断一致：链接标签整体是可见文字，不再拆里面的方括号
        val src = "[说明[citation:3]](https://example.com/a)"
        assertEquals(src, CopyText.withoutCitations(src))
    }

    // ---- 无标记文本恒等 ----

    @Test
    fun 无标记文本含换行空白与CRLF时逐字符不变() {
        val src = "第一行  \r\n\t第二行 **粗体**\n\n`` ` ``\n结尾 "
        assertEquals(src, CopyText.withoutCitations(src))
    }

    @Test
    fun 空串恒等() {
        assertEquals("", CopyText.withoutCitations(""))
    }
}
