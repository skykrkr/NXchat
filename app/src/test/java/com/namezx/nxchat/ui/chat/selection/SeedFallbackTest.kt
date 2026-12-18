package com.namezx.nxchat.ui.chat.selection

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 兜底重试的点位：从「块矩形」换算到「块内文字上」的那个点。
 *
 * 为什么值得单测：真机上的失败是**看起来什么都没发生**——按下去，屏幕上不出现蓝底选区，
 * 用户以为功能坏了。这一层要保证的是「算出来的点确实在文字行框里」而不是落在内边距、
 * 表格缝隙或块外面；点位错了不会报错，只会再次白按一次，所以只能在这里用几何断言钉住。
 *
 * 用的是 2.0 的密度、1.0 的字体倍率（安卓中等屏的常见值），数值都按 dp/sp × 2 换算。
 */
class SeedFallbackTest {

    private val density = 2f
    private val fontScale = 1f

    /** 一段整行宽的正文块：左 0、上 0、宽 720、高 54（正文 27sp 行高的一行 + 没有段距）。 */
    private val paragraph = Rect(0f, 300f, 720f, 354f)

    @Test
    fun `段落落点在文字行框内`() {
        val metrics = SeedTextMetrics(insetLeftDp = 0f, insetTopDp = 0f, lineHeightSp = 27f)
        val point = seedFallbackPoint(paragraph, metrics, density, fontScale)
        assertNotNull(point)
        // 横向：左沿 + 4dp（8px），落在第一个字上，而不是压在块边界
        assertEquals(8f, point!!.x, 0.01f)
        // 纵向：0.55 行 = 27sp × 2 × 0.55 = 29.7px，块顶 300 往下 29.7，落在这一行里（300～354）
        assertEquals(329.7f, point.y, 0.01f)
        assertTrue(point.y > paragraph.top && point.y < paragraph.bottom)
    }

    @Test
    fun `非首块要把 16dp 段距算进去`() {
        // 非首块的上边距 16dp 在块内部：块矩形从段距上沿开始，文字从 +32px 才开始
        val metrics = SeedTextMetrics(insetLeftDp = 0f, insetTopDp = 16f, lineHeightSp = 27f)
        val block = Rect(0f, 300f, 720f, 380f)
        val point = seedFallbackPoint(block, metrics, density, fontScale)!!
        assertEquals(300f + 32f + 29.7f, point.y, 0.01f)
        // 不能落进那 16dp 段距里：段距一按就是「块间留白」，正是这次要绕开的坑
        assertTrue(point.y > 300f + 32f)
    }

    @Test
    fun `表格落点在表头单元格的文字上`() {
        // 表头行：格内左 16dp、上 10dp，行高 25sp；下面是若干行数据
        val metrics = SeedTextMetrics(insetLeftDp = 16f, insetTopDp = 10f, lineHeightSp = 25f)
        val table = Rect(0f, 500f, 720f, 800f)
        val point = seedFallbackPoint(table, metrics, density, fontScale)!!
        // 横向：16dp 内边距 + 4dp = 40px，落在第一个单元格的字上
        assertEquals(40f, point.x, 0.01f)
        // 表头这一行的文字区是 520～570（20px 上下留白 + 50px 行高）：
        // 落点 520 + 27.5 = 547.5，在表头行里，不会掉进行与行之间的 1dp 缝隙
        assertEquals(547.5f, point.y, 0.01f)
        val headerBottom = 500f + 20f + 50f
        assertTrue(point.y < headerBottom)
    }

    @Test
    fun `代码块落点在代码正文而不是头部`() {
        // 头部一行（6dp + 24sp + 6dp = 36dp）与发丝线之后，代码正文左 12dp、上 12dp
        val metrics = SeedTextMetrics(insetLeftDp = 12f, insetTopDp = 36f + 12f, lineHeightSp = 22f)
        val code = Rect(0f, 100f, 720f, 400f)
        val point = seedFallbackPoint(code, metrics, density, fontScale)!!
        assertEquals(32f, point.x, 0.01f)
        // 96dp 之后 0.55 行：96 × 2 + 22 × 2 × 0.55 = 216.2，落在第一行代码里
        assertEquals(220.2f, point.y, 0.01f)
        assertTrue(point.y > 100f + 96f)
    }

    @Test
    fun `公式取块中线：居中排的行一定覆盖中线`() {
        val metrics = SeedTextMetrics(insetLeftDp = 0f, insetTopDp = 12f, lineHeightSp = 22f, alignCenter = true)
        val math = Rect(100f, 200f, 500f, 260f)
        val point = seedFallbackPoint(math, metrics, density, fontScale)!!
        assertEquals(300f, point.x, 0.01f)
    }

    @Test
    fun `算不出文字点的块返回空：调用方据此跳过重试`() {
        assertNull(seedFallbackPoint(paragraph, metrics = null, density, fontScale))
    }

    @Test
    fun `块小到放不下文字时不重试`() {
        val metrics = SeedTextMetrics(0f, 0f, 27f)
        val sliver = Rect(0f, 0f, 720f, 4f)
        assertNull(seedFallbackPoint(sliver, metrics, density, fontScale))
    }

    @Test
    fun `块比内边距还窄时不重试`() {
        // 表格格内左 16dp，块只有 12dp 宽：算出来的点只会落在留白里
        val metrics = SeedTextMetrics(16f, 10f, 25f)
        val narrow = Rect(0f, 0f, 24f, 200f)
        assertNull(seedFallbackPoint(narrow, metrics, density, fontScale))
    }

    @Test
    fun `落点始终夹在块内`() {
        val metrics = SeedTextMetrics(0f, 0f, 27f)
        val block = Rect(10f, 20f, 200f, 60f)
        val point = seedFallbackPoint(block, metrics, density, fontScale)!!
        assertTrue(point.x > block.left)
        assertTrue(point.x < block.right)
        assertTrue(point.y > block.top)
        assertTrue(point.y < block.bottom)
    }

    @Test
    fun `字号调大后落点仍在第一行里`() {
        // 消息字号档位放大后行高跟着变（MdStyles 已经乘过系数），这里给 35sp 与 27sp 两档
        val block = Rect(0f, 0f, 720f, 70f)
        val big = SeedTextMetrics(0f, 0f, 35f)
        val small = SeedTextMetrics(0f, 0f, 27f)
        val bigPoint = seedFallbackPoint(block, big, density, fontScale)!!
        val smallPoint = seedFallbackPoint(block, small, density, fontScale)!!
        // 两档都落在块内，且大字号的那一档更靠下（不越出块）
        assertTrue(bigPoint.y < block.bottom)
        assertTrue(bigPoint.y > smallPoint.y)
    }
}
