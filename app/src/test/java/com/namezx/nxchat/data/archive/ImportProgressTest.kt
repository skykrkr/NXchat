package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导入进度计数（纯函数）：已处理 / 总数 / 百分比。
 *
 * 为什么要钉边界：进度条上的百分比是用户判断「卡死没卡死」的唯一依据。
 * 中途就报 100% 会让人以为已经导完（其实还有几个会话、几百张图在落盘）；
 * 总数还没数出来时报一个假的 0 / 0 又会让人以为归档是空的。
 */
class ImportProgressTest {

    @Test
    fun 一个都没处理时百分比是零() {
        val progress = ImportProgress(processed = 0, total = 785)
        assertEquals(0, progress.percent)
        assertFalse(progress.finished)
    }

    @Test
    fun 全部处理完时百分比是一百() {
        val progress = ImportProgress(processed = 785, total = 785)
        assertEquals(100, progress.percent)
        assertTrue(progress.finished)
    }

    @Test
    fun 中途百分比向下取整() {
        // 123 * 100 / 785 = 15.66 → 15：宁可少报一点，也不许提前报满
        assertEquals(15, ImportProgress(processed = 123, total = 785).percent)
        assertEquals(50, ImportProgress(processed = 1, total = 2).percent)
        assertEquals(99, ImportProgress(processed = 784, total = 785).percent)
    }

    @Test
    fun 总数未知时不报百分比也不许算完成() {
        val progress = ImportProgress()
        assertEquals(0, progress.percent)
        assertFalse("总数未知时不能报「已完成」", progress.finished)
        assertEquals(0, ImportProgress(processed = 5, total = 0).percent)
    }

    @Test
    fun 计数越界也不许超出范围() {
        // 防御性：真出现「处理数比总数还多」时，界面不能显示 120%
        assertEquals(100, ImportProgress(processed = 800, total = 785).percent)
        assertEquals(0, ImportProgress(processed = -1, total = 785).percent)
    }
}
