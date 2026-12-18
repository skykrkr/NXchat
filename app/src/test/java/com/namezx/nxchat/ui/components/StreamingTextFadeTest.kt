package com.namezx.nxchat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 逐字淡入的时间轴状态机（对齐淡入时长与时间轴约定）。
 *
 * 为什么要单测：这是「随时间渐变」而不是「按字符位置渐变」的唯一证明方式。
 * 位置渐变（旧的 RAMP）在任意时刻拍一张截图，同一段文字的透明度**沿字符位置递增**；
 * 时间渐变则是「同一批新到的字透明度相同、整批随时间从 0 涨到 1」。
 * 这条区别在设备上要用三帧截图才能看出来，在 JVM 里可以直接采样时间轴。
 */
class StreamingTextFadeTest {

    /** 独立实现的三次贝塞尔（0,0,0.2,1）求值，用来核对实现里的曲线没被换成别的缓动。 */
    private fun referenceEase(x: Float): Float {
        fun sample(t: Float, c1: Float, c2: Float): Float {
            val u = 1f - t
            return 3f * u * u * t * c1 + 3f * u * t * t * c2 + t * t * t
        }
        // x(t) 单调，二分求 t 使 x(t)=x
        var lo = 0f
        var hi = 1f
        repeat(40) {
            val mid = (lo + hi) / 2f
            if (sample(mid, 0f, 0.2f) < x) lo = mid else hi = mid
        }
        return sample((lo + hi) / 2f, 0f, 1f)
    }

    @Test
    fun `新到的字按时间从 0_35 涨到 1，三帧取样递增`() {
        val fade = StreamingTextFade()
        fade.update("你好", live = true, nowMs = 1_000L)
        assertEquals(1, fade.active.size)
        // 新字先灰（可见的 0.3–0.4）再淡成满亮：初始不是 0（全透明）
        assertTrue("初始 alpha 应在 0.3–0.4", FADE_START_ALPHA >= 0.3f && FADE_START_ALPHA <= 0.4f)

        // 三帧：0ms / 100ms / 200ms / 300ms（时间轴取样）
        val samples = listOf(0L, 100L, 200L, 300L).map { fade.alphaAt(0, 1_000L + it) }
        println("fade samples t=0/100/200/300ms -> $samples")
        assertEquals(FADE_START_ALPHA, samples[0], 1e-4f)
        assertTrue("100ms 应在起点与 1 之间", samples[1] > FADE_START_ALPHA && samples[1] < 1f)
        assertTrue("200ms 应比 100ms 更亮", samples[2] > samples[1])
        assertEquals(1f, samples[3], 1e-4f)
        // 300ms 内从 0.35 按 CubicBezier(0,0,0.2,1) 升到 1，不是默认 FastOutSlowIn
        fun expected(x: Float) = FADE_START_ALPHA + (1f - FADE_START_ALPHA) * referenceEase(x)
        assertEquals(expected(100f / 300f), samples[1], 2e-3f)
        assertEquals(expected(200f / 300f), samples[2], 2e-3f)
    }

    @Test
    fun `同一批新字透明度相同——随时间变，不随位置变`() {
        val fade = StreamingTextFade()
        fade.update("abcdefghij", live = true, nowMs = 0L)
        val at150 = (0 until 10).map { fade.alphaAt(it, 150L) }
        println("同批 10 个字在 t=150ms 的 alpha -> ${at150.distinct()}")
        // 旧 RAMP 在这个采样点会拿到 10 个不同的值（越靠后越亮）；时间轴版整批一个值
        assertEquals(1, at150.distinct().size)
        val at300 = (0 until 10).map { fade.alphaAt(it, 300L) }
        assertEquals(1f, at300.first(), 1e-4f)
    }

    @Test
    fun `上一段淡入还没到三分之一进度就并成一段，过了三分之一另起一段`() {
        val merged = StreamingTextFade()
        merged.update("abc", live = true, nowMs = 0L)
        // 30ms 时上一段 alpha≈0.53，低于合并门槛 0.35+(1−0.35)/3≈0.567 → 走合并分支（设计约定）
        // （曲线前段很陡：50ms 就已经 0.64 了，过了三分之一进度就不再合并）
        merged.update("abcde", live = true, nowMs = 30L)
        assertEquals(1, merged.active.size)
        assertEquals(0, merged.active[0].start)
        assertEquals(5, merged.active[0].end)

        val separate = StreamingTextFade()
        separate.update("abc", live = true, nowMs = 0L)
        // 200ms 时上一段 alpha≈0.9 > 1/3 → 新到的一批自己开一段
        separate.update("abcde", live = true, nowMs = 200L)
        assertEquals(2, separate.active.size)
        assertEquals(0, separate.active[0].start)
        assertEquals(3, separate.active[0].end)
        assertEquals(3, separate.active[1].start)
        assertEquals(5, separate.active[1].end)
    }

    @Test
    fun `淡完就从列表里删掉，所有字回到不透明——稳定文字不再参与每帧计算`() {
        val fade = StreamingTextFade()
        fade.update("abc", live = true, nowMs = 0L)
        assertTrue(fade.advance(100L))
        println("t=100ms 活跃段 -> ${fade.active.size}")
        assertTrue("还没淡完，要继续走帧", !fade.idle())
        assertTrue("淡完之后 advance 返回 false，组合可以停下每帧回调", !fade.advance(300L))
        assertTrue(fade.idle())
        assertEquals(1f, fade.alphaAt(0, 300L), 1e-4f)
    }

    @Test
    fun `流式结束或整段被替换时全部不透明`() {
        val done = StreamingTextFade()
        done.update("abc", live = true, nowMs = 0L)
        done.update("abc", live = false, nowMs = 30L)
        assertTrue(done.idle())
        assertEquals(1f, done.alphaAt(0, 30L), 1e-4f)

        val replaced = StreamingTextFade()
        replaced.update("abc", live = true, nowMs = 0L)
        // 不是前缀追加（换会话/回滚）：没有「新增的尾巴」，不淡入
        replaced.update("xyz", live = true, nowMs = 10L)
        assertTrue(replaced.idle())
    }

    @Test
    fun `稳定文字不再逐字挂 span——长段落每帧只有淡入那一段的开销`() {
        val long = "一二三四五六七八九十".repeat(30) // 300 字
        val fade = StreamingTextFade()
        fade.update(long, live = true, nowMs = 0L)
        // 淡入中：整段只有一段淡入，所以 span 只有 1 个（旧 RAMP 会给 300 个字各建一个）
        val fading = mdFaded(mdRuns(long, predict = true), fade, 100L)
        println("淡入中 spanStyles=${fading.spanStyles.size}，文本长度=${fading.length}")
        assertEquals(1, fading.spanStyles.size)
        assertTrue(fading.spanStyles[0].item.color.alpha < 1f)

        // 淡完之后：一个 span 都没有，等于「已稳定文字不参与每帧计算」
        fade.advance(300L)
        val stable = mdFaded(mdRuns(long, predict = true), fade, 300L)
        assertEquals(0, stable.spanStyles.size)
        assertEquals(long.length, stable.length)
    }
}
