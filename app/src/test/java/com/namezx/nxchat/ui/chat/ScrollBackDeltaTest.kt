package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 测什么：列表底部空白该往回拉多少（[scrollBackDelta]）。
 *
 * 为什么值得测：切到更短的版本后，列表的滚动偏移还停在旧位置，
 * 内容底边在视口底边上方——中间那段空白会把页脚顶出屏幕。
 * 「拉回多少」是一句纯算术，这里钉住它；真正去滚动的那几行在读
 * `LazyListState.layoutInfo`，只有 Compose 运行时给得出，不在这条测试的射程里。
 */
class ScrollBackDeltaTest {

    @Test
    fun 内容刚好填满时不拉() {
        assertEquals(0f, scrollBackDelta(contentEnd = 1600, viewportEnd = 1600), 0f)
    }

    @Test
    fun 内容比视口长时不拉() {
        // 后面还有内容（甚至超出一屏），视口下方那块是正文本身，不是偏移越界
        assertEquals(0f, scrollBackDelta(contentEnd = 2400, viewportEnd = 1600), 0f)
    }

    @Test
    fun 内容短一截时按差值往回拉() {
        // 真机现场：内容底边比视口底边高约 700px，那就是正文下方那片空白
        assertEquals(-700f, scrollBackDelta(contentEnd = 900, viewportEnd = 1600), 0f)
    }

    @Test
    fun 只差一像素也拉回一像素() {
        assertEquals(-1f, scrollBackDelta(contentEnd = 1599, viewportEnd = 1600), 0f)
    }

    @Test
    fun 永远不返回正数() {
        // 正数会变成「往下滚」，而正文已经到底了，滚出去只会再多留一片空白
        val cases = listOf(0 to 0, 0 to 1000, 1000 to 0, 999 to 1000, 3999 to 1000)
        cases.forEach { (contentEnd, viewportEnd) ->
            val delta = scrollBackDelta(contentEnd, viewportEnd)
            assertTrue("($contentEnd, $viewportEnd) 不该要求往下滚，实得 $delta", delta <= 0f)
        }
    }
}
