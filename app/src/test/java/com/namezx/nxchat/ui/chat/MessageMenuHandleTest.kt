package com.namezx.nxchat.ui.chat

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 测什么：长按「网址药丸」/「引用 N」胶囊时，按下点有没有被换成根视图坐标、并且交给这条消息的菜单。
 *
 * 为什么值得测：这两个胶囊的失败方式是**完全静默**的——长按 1.2 秒既不弹菜单也不弹抽屉，
 * 不打日志、不崩、不动界面（真机现象）；同一条消息里的正文、搜索行、浏览行长按都正常。
 * 改法是把长按从「靠外层观察」改成「胶囊自己把按下点递上去」（见 ChatUnitViews 的
 * [MessageMenuHandle]），所以这里钉死那条接线的两半：
 *  1. 坐标换算（胶囊内坐标 → 根视图坐标，[rootPressOf]）；
 *  2. 位置还没量出来时**不许**叫菜单——否则菜单会锚到屏幕左上角，看起来像「弹错了地方」。
 *
 * 测不到的那一半：Composable 里 `TrackPress → combinedClickable(onLongClick) → LocalMessageMenu`
 * 这一段要看真实手指的长按时序，只有仪器测试（androidTest / Compose UI Test）或真机能验；
 * 本模块只有 JVM 单测（junit4，没有 Robolectric、没有 androidTest 源集），所以那一段留给真机。
 */
class MessageMenuHandleTest {

    @Test
    fun `长按胶囊把按下点换算成根视图坐标再叫菜单`() {
        val calls = mutableListOf<Offset>()
        val menu = MessageMenuHandle { calls += it }
        // origin：胶囊左上角在根视图里的位置；at：手指在胶囊内的位置
        rootPressOf(originInRoot = Offset(100f, 200f), at = Offset(3f, 4f))?.let(menu::openAt)
        assertEquals(listOf(Offset(103f, 204f)), calls)
    }

    @Test
    fun `还没量出位置的长按不叫菜单`() {
        val calls = mutableListOf<Offset>()
        val menu = MessageMenuHandle { calls += it }
        assertNull("位置没量出来时换算结果必须是 null", rootPressOf(originInRoot = null, at = Offset(3f, 4f)))
        rootPressOf(null, Offset.Zero)?.let(menu::openAt)
        assertTrue("坐标没量出来时不能叫菜单，否则菜单会锚到屏幕左上角", calls.isEmpty())
    }

    @Test
    fun `不在消息里的胶囊长按不崩也不弹`() {
        // LocalMessageMenu 读不到时是 null：那颗胶囊可能出现在没有消息菜单的地方
        val menu: MessageMenuHandle? = null
        val result = runCatching {
            rootPressOf(Offset(1f, 2f), Offset(3f, 4f))?.let { menu?.openAt(it) }
        }
        assertTrue("没有消息层的胶囊长按必须安全地什么都不做", result.isSuccess)
    }

    @Test
    fun `按下点在左上角时根视图坐标就是原点本身`() {
        assertEquals(Offset(10f, 20f), rootPressOf(Offset(10f, 20f), Offset.Zero))
    }
}
