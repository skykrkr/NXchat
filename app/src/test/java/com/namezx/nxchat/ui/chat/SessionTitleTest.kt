package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 重命名标题的落库规则：去首尾空白，全空回落「新对话」。
 *
 * 为什么单独测这条：对话框允许「不输入直接确定」，若这里漏了回落，
 * 侧边栏会留下一条没有名字的会话（点得进去，但列表里一行空白，再想长按找回也很别扭）。
 */
class SessionTitleTest {

    @Test
    fun `普通标题原样保留`() {
        assertEquals("写一个冒泡排序", normalizeSessionTitle("写一个冒泡排序"))
    }

    @Test
    fun `首尾空白被去掉`() {
        assertEquals("周报草稿", normalizeSessionTitle("  周报草稿\n"))
    }

    @Test
    fun `全空回落为新对话`() {
        assertEquals("新对话", normalizeSessionTitle(""))
    }

    @Test
    fun `只有空白同样回落为新对话`() {
        assertEquals("新对话", normalizeSessionTitle("   \t  "))
    }

    @Test
    fun `中间的空格不被动`() {
        assertEquals("第 1 章 总结", normalizeSessionTitle(" 第 1 章 总结 "))
    }

    @Test
    fun `已经是新对话时不追加后缀`() {
        assertEquals("新对话", normalizeSessionTitle("新对话"))
    }
}
