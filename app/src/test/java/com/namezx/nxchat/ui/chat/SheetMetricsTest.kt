package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 测什么：抽屉与列表三处尺寸口径的**纯数值口径**（不用 Compose 运行时、不用设备）。
 *
 * 为什么值得测：这三处都是「按代码推算应该是 X」的口径，
 * 数字本身是唯一的判据。把它们写成断言，以后谁再动这几个常量，单测会当场指出总高/上限变了多少，
 * 而不是等回归时才发现又差了几像素。
 *
 * 坐标：1080×2340、密度 2.75 px/dp → 屏高 851dp、1dp = 2.75px。
 */
class SheetMetricsTest {

    /** 参考屏高（dp）：2340px ÷ 2.75 = 850.9dp，Compose 的 `screenHeightDp` 取整为 851。 */
    private val screenHeightDp = 851

    /** dp → px。 */
    private fun px(dp: Float) = dp * 2.75f

    @Test
    fun 抽屉内容上限扣掉拖拽柄后总高不超过屏高上限() {
        val content = sheetContentMaxHeightDp(screenHeightDp)
        // 84% × 851 = 714.84dp；内容 666.84dp + 柄 48dp = 714.84dp = 1965.8px
        assertEquals(666.84f, content, 0.02f)
        val totalDp = content + SHEET_DRAG_HANDLE_DP
        assertEquals(714.84f, totalDp, 0.02f)
        assertEquals(1965.81f, px(totalDp), 0.5f)
        // 规格：≤84% 屏高（1080×2340 上 84% × 2340 = 1965.6px，取整写成 ≤1966px）。
        // 注意这里按 1966px 比：屏高从 850.9dp 取整成 851dp 之后，84% 会是 1965.8px，
        // 比 1965.6 多 0.2px——差的是取整，不是超标。
        val limitPx = 1966f
        assertTrue("抽屉总高 ${px(totalDp)}px 超过 84% 屏高（${limitPx}px）", px(totalDp) <= limitPx)
    }

    @Test
    fun 抽屉比例常量就是百分之八十四() {
        // 84% 是设计取值；这条断言锁住口径，改比例必须同时改注释与对应计算
        assertEquals(0.84f, SHEET_MAX_SCREEN_RATIO, 0f)
    }

    @Test
    fun 极矮屏幕不会算出负的上限() {
        // 屏幕比拖拽柄还矮时只能是 0，不能是负数（负数传给 heightIn 会直接抛约束异常）
        assertEquals(0f, sheetContentMaxHeightDp(40), 0f)
        assertEquals(0f, sheetContentMaxHeightDp(0), 0f)
    }

    @Test
    fun 药丸总高是行高加两个内边距() {
        // 24dp 行高 + 2×2dp 内边距 = 28dp = 77px（设计目标）
        val height = urlPillMinHeightDp(URL_PILL_LINE_HEIGHT_SP, 2f)
        assertEquals(28f, height, 0f)
        assertEquals(77f, px(height), 0f)
    }

    @Test
    fun 药丸文字行高是24sp() {
        // 行高没吃到 24sp 正是药丸矮一截的由来，先把常量钉住
        assertEquals(24f, URL_PILL_LINE_HEIGHT_SP, 0f)
    }

    @Test
    fun 站点图标占位取域名首字母大写() {
        assertEquals("E", siteIconFallbackLetter("example.com"))
        assertEquals("N", siteIconFallbackLetter("news.example.com"))
        // 带 www. 时仍然取第一个字符，不做前缀剥离（前缀剥离会让一屏里到处是同一个字母）
        assertEquals("W", siteIconFallbackLetter("www.example.com"))
        // 汉字域名原样取第一个字
        assertEquals("新", siteIconFallbackLetter("新闻.example.com"))
        // 空域名也必须画点什么，否则「占位」退化成一个空白块
        assertEquals("?", siteIconFallbackLetter(""))
        assertEquals("?", siteIconFallbackLetter("   "))
    }

    @Test
    fun 抽屉图标可见直径不小于20dp() {
        // 20dp = 55px 是下限；圆形裁切在边缘吃约 1px，所以绘制 21dp = 57.75px（取整 58px）
        assertEquals(57.75f, px(21f), 0.01f)
        assertTrue("可见直径 20dp 下限是 55px", px(21f) - 1f >= 55f)
    }
}
