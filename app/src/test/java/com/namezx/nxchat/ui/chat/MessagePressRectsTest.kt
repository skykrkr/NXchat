package com.namezx.nxchat.ui.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 消息层长按与原子块长按的互斥判定：按下点是不是落在某个原子块的矩形里。
 *
 * 为什么值得单测：判定错了不会有异常——要么代码块上长按同时弹出消息菜单与「复制代码」两套浮层，
 * 要么块上方 16dp 的留白永远长按不出菜单。这两种都只会在真机上被看见，所以在这里用几何钉住。
 *
 * 坐标一律用「根视图坐标」（真机上就是像素），矩形由原子块每次布局重新报一次。
 */
class MessagePressRectsTest {

    private val messageId = "m1"

    /** 一段代码块：左 0、上 800、宽 720、高 300。 */
    private val code = Rect(0f, 800f, 720f, 1100f)

    @Test
    fun `按下点在原子块矩形里就不交给消息长按`() {
        val rects = AtomicBlockRects()
        rects.put(messageId, "m1#b1", code)

        // 块正中间、左上角都在里面
        assertTrue(rects.covers(messageId, Offset(360f, 950f)))
        assertTrue(rects.covers(messageId, code.topLeft))
    }

    @Test
    fun `按在块上方那段留白里不算原子块`() {
        val rects = AtomicBlockRects()
        rects.put(messageId, "m1#b1", code)

        // 段距 16dp 在 2.0 密度下是 32px：块顶往上那一段必须算「留白」
        assertFalse(rects.covers(messageId, Offset(360f, 800f - 16f)))
        // 块下沿往下、左右两侧之外同样不算
        assertFalse(rects.covers(messageId, Offset(360f, 1100f + 1f)))
        assertFalse(rects.covers(messageId, Offset(720f + 1f, 950f)))
    }

    @Test
    fun `矩形跟着重新布局走：滚动之后按的是新位置`() {
        val rects = AtomicBlockRects()
        rects.put(messageId, "m1#b1", code)
        assertTrue(rects.covers(messageId, Offset(360f, 950f)))

        // 列表往下滚，这一块跟着上移 300px：同一次布局回调会把它重新报一遍
        rects.put(messageId, "m1#b1", Rect(0f, 500f, 720f, 800f))

        // 旧位置现在是留白，不再算原子块；新位置算
        assertFalse(rects.covers(messageId, Offset(360f, 950f)))
        assertTrue(rects.covers(messageId, Offset(360f, 650f)))
    }

    @Test
    fun `块卸载后旧矩形不再参与判定`() {
        val rects = AtomicBlockRects()
        rects.put(messageId, "m1#b1", code)
        assertTrue(rects.covers(messageId, Offset(360f, 950f)))

        rects.remove(messageId, "m1#b1")
        assertFalse(rects.covers(messageId, Offset(360f, 950f)))
    }

    @Test
    fun `别的消息的矩形不影响这条消息`() {
        val rects = AtomicBlockRects()
        rects.put("m2", "m2#b0", code)

        // 同一个屏幕坐标，但属于另一条消息：这条消息的留白仍是留白
        assertFalse(rects.covers(messageId, Offset(360f, 950f)))
        assertTrue(rects.covers("m2", Offset(360f, 950f)))
    }

    @Test
    fun `同一条消息里两个原子块：按在第二个里同样算原子块`() {
        val rects = AtomicBlockRects()
        rects.put(messageId, "m1#b1", code)
        rects.put(messageId, "m1#b3", Rect(0f, 1200f, 720f, 1400f))

        assertFalse(rects.covers(messageId, Offset(360f, 1150f)))
        assertTrue(rects.covers(messageId, Offset(360f, 1300f)))
    }

    @Test
    fun `清掉一条消息的一个块不会带走同消息的另一个块`() {
        val rects = AtomicBlockRects()
        rects.put(messageId, "m1#b1", code)
        rects.put(messageId, "m1#b2", Rect(0f, 1200f, 720f, 1400f))

        rects.remove(messageId, "m1#b1")
        assertFalse(rects.covers(messageId, Offset(360f, 950f)))
        assertTrue(rects.covers(messageId, Offset(360f, 1300f)))
    }
}
