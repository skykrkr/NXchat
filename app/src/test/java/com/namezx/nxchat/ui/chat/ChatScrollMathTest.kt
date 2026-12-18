package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 测什么：消息列表「程序滚动」的判据——
 * 空白夹回（[blankClampDelta]）、贴底跟随（[followStep] / [followScrollDistance]）、
 * 跑帧循环时的收手（[shouldContinueProgrammaticScroll]，切根还原还在用）。
 * 切版本锚点的纯计算在 `BranchAnchorScrollTest`。
 *
 * 为什么值得测：这类缺陷是「切版本后程序滚动没退出手势竞争，用户拖动被吞、屏幕上零位移」。
 * 这些判据决定了程序什么时候**必须收手**，钉住它们，以后改跟随或补偿就不会再把这条弄回去。
 *
 * 射程之外的：真正调 `scrollBy` / 读 `LazyListState.layoutInfo` 的那几行只有 Compose 运行时
 * 给得出（本项目没有 Robolectric / Compose 测试依赖），所以那些行只保留「取值 → 调这里 → 执行」。
 */
class ChatScrollMathTest {

    // ---- 空白夹回 ----

    @Test
    fun 最后可见项就是最后一项才夹空白() {
        // 真机现场：切到更短的版本后，内容底边比视口底边高 700px
        val delta = blankClampDelta(
            lastVisibleIndex = 12,
            lastIndex = 12,
            contentEnd = 900,
            viewportEnd = 1600,
        )
        assertEquals(-700f, delta, 0f)
    }

    @Test
    fun 后面还有内容时视口下方不是空白() {
        // 最后一项还没出现：视口下方那块是正文本身，动了就是把正文顶出去
        val delta = blankClampDelta(
            lastVisibleIndex = 5,
            lastIndex = 12,
            contentEnd = 900,
            viewportEnd = 1600,
        )
        assertEquals(0f, delta, 0f)
    }

    @Test
    fun 内容刚好填满时不夹() {
        assertEquals(
            0f,
            blankClampDelta(lastVisibleIndex = 3, lastIndex = 3, contentEnd = 1600, viewportEnd = 1600),
            0f,
        )
    }

    @Test
    fun 内容比视口长时不夹() {
        assertEquals(
            0f,
            blankClampDelta(lastVisibleIndex = 3, lastIndex = 3, contentEnd = 2400, viewportEnd = 1600),
            0f,
        )
    }

    @Test
    fun 空列表不夹也不炸() {
        assertEquals(
            0f,
            blankClampDelta(lastVisibleIndex = -1, lastIndex = -1, contentEnd = 0, viewportEnd = 1600),
            0f,
        )
    }

    // ---- 贴底跟随与收手 ----

    @Test
    fun 还有距离就按比例滚一段() {
        // 真机读数：还差 900px 时一帧滚 315px，约四五帧追平，视觉上是平滑追不是瞬移
        assertEquals(315f, followScrollDistance(900f), 0.01f)
        assertEquals(35f, followScrollDistance(100f), 0.01f)
        assertEquals(3.5f, followScrollDistance(10f), 0.001f)
        assertEquals(0f, followScrollDistance(0f), 0f)
        // 已经贴底（甚至越界）不许往回滚
        assertEquals(0f, followScrollDistance(-30f), 0f)
    }

    @Test
    fun 用户一按下跟随立刻停() {
        // 最关键的一条：不是「下次事件才停」，而是判据当场返回 Stop
        val step = followStep(remaining = 900f, busy = true, userTouching = true, correcting = false)
        assertEquals(FollowStep.Stop, step)
    }

    @Test
    fun 切版本补偿期间跟随让路() {
        // 两个程序滚动不许同时转：补偿在跑，跟随只等着，不许滚
        val step = followStep(remaining = 900f, busy = true, userTouching = false, correcting = true)
        assertEquals(FollowStep.Idle, step)
    }

    @Test
    fun 生成中还有距离就继续贴底() {
        val step = followStep(remaining = 900f, busy = true, userTouching = false, correcting = false)
        assertEquals(FollowStep.Scroll, step)
    }

    @Test
    fun 生成中贴底就等着不许停() {
        // 贴底但还在吐字：停掉循环就再也跟不上了，只能等着
        val step = followStep(remaining = 0f, busy = true, userTouching = false, correcting = false)
        assertEquals(FollowStep.Idle, step)
    }

    @Test
    fun 生成结束且贴底就真的结束() {
        // 明确终止条件：不再让循环空转（旧代码 break 之后 following 仍是 true）
        val step = followStep(remaining = -17f, busy = false, userTouching = false, correcting = false)
        assertEquals(FollowStep.Stop, step)
    }

    @Test
    fun 一两个像素算贴底() {
        assertEquals(
            FollowStep.Stop,
            followStep(remaining = SCROLL_AT_END_PX, busy = false, userTouching = false, correcting = false),
        )
        assertEquals(
            FollowStep.Scroll,
            followStep(remaining = SCROLL_AT_END_PX + 1f, busy = false, userTouching = false, correcting = false),
        )
    }

    // ---- 程序滚动收手的三个条件 ----

    @Test
    fun 用户按住时任何程序滚动都必须收手() {
        assertFalse(
            shouldContinueProgrammaticScroll(intentStillValid = true, userTouching = true, framesUsed = 0),
        )
    }

    @Test
    fun 意图被换掉或撤销后不再滚() {
        assertFalse(
            shouldContinueProgrammaticScroll(intentStillValid = false, userTouching = false, framesUsed = 0),
        )
    }

    @Test
    fun 帧数用尽就放弃() {
        assertTrue(
            shouldContinueProgrammaticScroll(
                intentStillValid = true,
                userTouching = false,
                framesUsed = PROGRAMMATIC_FRAMES - 1,
            ),
        )
        assertFalse(
            shouldContinueProgrammaticScroll(
                intentStillValid = true,
                userTouching = false,
                framesUsed = PROGRAMMATIC_FRAMES,
            ),
        )
    }
}
