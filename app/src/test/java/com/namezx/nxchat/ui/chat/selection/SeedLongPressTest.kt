package com.namezx.nxchat.ui.chat.selection

import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 进入选择态时补的那一次长按：时序、只派发一次、退出时作废并补抬起。
 *
 * 为什么值得单测：这套东西的失败方式是**静默**的——真机上要么选区没出现（用户得再长按一次），
 * 要么取消得不够干净（系统里留一根没抬起的手指，下一次触摸就乱）。前者只能真机看，
 * 后者是纯状态与调用序列，可以在这里钉死。
 */
class SeedLongPressTest {

    /** 只记「按了什么、按在哪、什么时候按的」，不碰 Android。 */
    private class RecordingSink : SeedTouchSink {
        val calls = mutableListOf<String>()
        val points = mutableListOf<Offset>()
        val times = mutableListOf<Long>()

        override fun down(at: Offset, downTime: Long) {
            calls += "down"
            points += at
            times += downTime
        }

        override fun up(at: Offset, downTime: Long) {
            calls += "up"
            points += at
            times += downTime
        }
    }

    // ---- 时序 ----

    @Test
    fun `按住时长是系统长按阈值加 150 毫秒`() {
        assertEquals(650L, seedHoldMillis(500L))
        assertEquals(950L, seedHoldMillis(800L))
        // 少一点也不算长按：余量不能为负、不能为零
        assertTrue(SEED_HOLD_MARGIN_MILLIS > 0)
    }

    @Test
    fun `先按下再抬起且中间正好按住 holdMillis`() = runBlocking {
        val press = SeedLongPress(Offset(12f, 34f), holdMillis = 650L)
        val token = press.claim()!!
        val sink = RecordingSink()
        var now = 1_000L
        var waited = 0L
        val played = playSeedLongPress(
            seed = press,
            token = token,
            sink = sink,
            clock = { now },
            wait = { millis ->
                waited = millis
                now += millis
            },
        )
        assertTrue(played)
        assertEquals(listOf("down", "up"), sink.calls)
        assertEquals(650L, waited)
        // 两个事件必须落在同一个点上，否则「长按选中手指下面那个词」就选错位置了
        assertEquals(Offset(12f, 34f), sink.points[0])
        assertEquals(Offset(12f, 34f), sink.points[1])
        // 按下时刻 = downTime；抬起在 holdMillis 之后
        assertEquals(1_000L, sink.times[0])
        assertEquals(1_650L, sink.times[1])
    }

    // ---- 只派发一次 ----

    @Test
    fun `同一段消息只给一次派发任务`() {
        val press = SeedLongPress(Offset(1f, 2f), holdMillis = 650L)
        assertNotNull(press.claim())
        assertNull(press.claim())
    }

    @Test
    fun `派发过的任务不再算数`() {
        val press = SeedLongPress(Offset.Zero, holdMillis = 650L)
        val token = press.claim()!!
        assertTrue(press.isLive(token))
        assertFalse(press.isLive(token + 1))
    }

    // ---- 退出时作废 ----

    @Test
    fun `退出选择态之后领不到任务`() {
        val press = SeedLongPress(Offset.Zero, holdMillis = 650L)
        press.cancel()
        assertNull(press.claim())
        assertFalse(press.isLive(1))
    }

    @Test
    fun `按住中途被退出时补一次抬起`() = runBlocking {
        val press = SeedLongPress(Offset(3f, 4f), holdMillis = 650L)
        val token = press.claim()!!
        val sink = RecordingSink()
        val played = playSeedLongPress(
            seed = press,
            token = token,
            sink = sink,
            clock = { 7L },
            // 还没到时间就被退出（选择态关了 / 组件被回收）
            wait = { press.cancel() },
        )
        assertFalse(played)
        // 手指已经按下去了：作废之后也得补抬起，不能在系统里留一根没抬的手指
        assertEquals(listOf("down", "up"), sink.calls)
    }

    @Test
    fun `已经抬起的不会因为作废再补一次`() = runBlocking {
        val press = SeedLongPress(Offset.Zero, holdMillis = 10L)
        val token = press.claim()!!
        val sink = RecordingSink()
        assertTrue(
            playSeedLongPress(
                seed = press,
                token = token,
                sink = sink,
                clock = { 0L },
                wait = { },
            ),
        )
        press.cancel()
        assertEquals(listOf("down", "up"), sink.calls)
    }

    // ---- 兜底重试：只补一次 ----

    /** 记日志的收集器：单测里不碰 `android.util.Log`。 */
    private class RecordingLog {
        val lines = mutableListOf<String>()
        fun log(line: String) {
            lines += line
        }

        fun any(fragment: String): Boolean = lines.any { it.contains(fragment) }
    }

    @Test
    fun `同一个令牌只能领一次兜底重试`() {
        val press = SeedLongPress(Offset.Zero, holdMillis = 1L, fallback = Offset(9f, 9f))
        val token = press.claim()!!
        assertTrue(press.claimRetry(token))
        // 再问就不给了：允许循环重试会把一次没落地的按变成无限派发
        assertFalse(press.claimRetry(token))
    }

    @Test
    fun `退出选择态之后领不到兜底重试`() {
        val press = SeedLongPress(Offset.Zero, holdMillis = 1L, fallback = Offset(9f, 9f))
        val token = press.claim()!!
        press.cancel()
        assertFalse(press.claimRetry(token))
    }

    @Test
    fun `原点按下去就选出来时不重试`() = runBlocking {
        val press = SeedLongPress(Offset(5f, 6f), holdMillis = 1L, fallback = Offset(40f, 20f))
        val token = press.claim()!!
        val sink = RecordingSink()
        val log = RecordingLog()
        val landed = seedSelection(
            seed = press,
            token = token,
            sink = sink,
            hasSelection = { true },
            log = { log.log(it) },
            clock = { 0L },
            wait = { },
        )
        assertTrue(landed)
        // 只按了一次：按下 + 抬起，两点都在原点
        assertEquals(listOf("down", "up"), sink.calls)
        assertEquals(Offset(5f, 6f), sink.points[0])
        assertEquals(Offset(5f, 6f), sink.points[1])
        assertFalse(log.any("兜底重试：改派"))
    }

    @Test
    fun `原点没落地时改按块内文字点且只改一次`() = runBlocking {
        val press = SeedLongPress(Offset(5f, 6f), holdMillis = 1L, fallback = Offset(40f, 20f))
        val token = press.claim()!!
        val sink = RecordingSink()
        val log = RecordingLog()
        // 第一次按完仍没有选区，第二次按完才有
        var checks = 0
        val landed = seedSelection(
            seed = press,
            token = token,
            sink = sink,
            hasSelection = { checks++ > 0 },
            log = { log.log(it) },
            clock = { 0L },
            wait = { },
        )
        assertTrue(landed)
        assertEquals(listOf("down", "up", "down", "up"), sink.calls)
        // 第二次的按下与抬起都在块内文字点上，不在原点
        assertEquals(Offset(40f, 20f), sink.points[2])
        assertEquals(Offset(40f, 20f), sink.points[3])
        assertTrue(log.any("合成长按没落地"))
        assertTrue(log.any("兜底重试：改派到块内文字点"))
    }

    @Test
    fun `重试之后仍没落地只留日志不再按第三次`() = runBlocking {
        val press = SeedLongPress(Offset(5f, 6f), holdMillis = 1L, fallback = Offset(40f, 20f))
        val token = press.claim()!!
        val sink = RecordingSink()
        val log = RecordingLog()
        val landed = seedSelection(
            seed = press,
            token = token,
            sink = sink,
            hasSelection = { false },
            log = { log.log(it) },
            clock = { 0L },
            wait = { },
        )
        assertFalse(landed)
        // 两次按下就是上限：第一次 + 兜底一次
        assertEquals(2, sink.calls.count { it == "down" })
        assertTrue(log.any("兜底重试仍没落地：保留「复制整条」入口"))
    }

    @Test
    fun `算不出文字点时跳过重试并留日志`() = runBlocking {
        val press = SeedLongPress(Offset(5f, 6f), holdMillis = 1L, fallback = null)
        val token = press.claim()!!
        val sink = RecordingSink()
        val log = RecordingLog()
        val landed = seedSelection(
            seed = press,
            token = token,
            sink = sink,
            hasSelection = { false },
            log = { log.log(it) },
            clock = { 0L },
            wait = { },
        )
        assertFalse(landed)
        assertEquals(listOf("down", "up"), sink.calls)
        assertTrue(log.any("兜底重试跳过：这一类块算不出可靠的文字点"))
    }

    @Test
    fun `重试之前被退出就不再派发第二次`() = runBlocking {
        val press = SeedLongPress(Offset(5f, 6f), holdMillis = 1L, fallback = Offset(40f, 20f))
        val token = press.claim()!!
        val sink = RecordingSink()
        val log = RecordingLog()
        var waited = 0
        val landed = seedSelection(
            seed = press,
            token = token,
            sink = sink,
            hasSelection = { false },
            log = { log.log(it) },
            clock = { 0L },
            // 等「选区落地」的那一次里退出选择态
            wait = {
                waited += 1
                if (waited == 2) press.cancel()
            },
        )
        assertFalse(landed)
        // 已经派发过的那一次正常抬手，第二次不再派发
        assertEquals(listOf("down", "up"), sink.calls)
    }
}
