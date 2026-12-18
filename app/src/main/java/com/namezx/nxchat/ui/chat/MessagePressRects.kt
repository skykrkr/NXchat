package com.namezx.nxchat.ui.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect

/**
 * 每条助手消息里「原子块」（代码块 / 图片 / 公式）此刻在根视图里占的矩形。
 *
 * 为什么需要这张表：长按菜单挂在**整条消息**那一层之后，手势不再认得自己压在什么块上，
 * 而原子块的长按是整块选中（复制代码 / 完成）。两套长按不能同时响，判据只能是几何：
 * 按下点落在某个原子块的矩形里，消息层就不处理这一下。
 *
 * 为什么用根视图坐标：写入方是原子块自己的布局回调（布局坐标 → 根视图矩形），
 * 读取方是消息层手势拿到的按下点；两边换算到同一个坐标系才比得了，
 * `localToRoot` 与 `boundsInRoot` 正是同一个坐标系。
 *
 * 为什么按消息分组：判定只在「同一条消息」内部做。不同消息的矩形混在一张表里，
 * 换会话、切版本之后残留的旧矩形会按屏幕坐标误判——那个位置现在可能是留白。
 *
 * 这张表只在主线程读写（布局期写、手势回调读），不加锁。
 */
internal class AtomicBlockRects {

    private val byMessage = HashMap<String, HashMap<String, Rect>>()

    /** 记下（或更新）某条消息里一个原子块的矩形。 */
    fun put(messageId: String, unitKey: String, rect: Rect) {
        byMessage.getOrPut(messageId) { HashMap() }[unitKey] = rect
    }

    /** 块离开组合时清掉它的矩形，否则它会被当成「还在屏幕上」参与判定。 */
    fun remove(messageId: String, unitKey: String) {
        val ofMessage = byMessage[messageId] ?: return
        ofMessage.remove(unitKey)
        if (ofMessage.isEmpty()) byMessage.remove(messageId)
    }

    /** 这个点（根视图坐标）是不是落在这条消息的某个原子块里。 */
    fun covers(messageId: String, point: Offset): Boolean =
        byMessage[messageId]?.values?.any { it.contains(point) } == true
}
