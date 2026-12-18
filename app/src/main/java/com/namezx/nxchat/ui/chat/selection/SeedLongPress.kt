package com.namezx.nxchat.ui.chat.selection

import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.delay

/**
 * 进原地选择态时**补的那一次长按**：按在原来手指按下的那个点，把初始选区「替用户拉出来」。
 *
 * 为什么非补不可：`SelectionContainer` 没有公开接口能程序化设置选区，选区只能由手势产生。
 * 长按菜单点「选择文本」那一刻手指已经抬起，进选择态后容器里的选区是空的——没有选区就没有
 * 复制回调、没有手柄，工具条上只剩「复制整条」，用户必须再长按一次正文才选得起来，
 * 点完不会立刻出现选区。补一次长按，系统就会就地选中手指下面那个词。
 *
 * 只在主线程读写：进入选择态在组合、派发在组合起的协程里，二者都在主线程。
 *
 * @param root 原来按下的点，**根视图坐标**（`AndroidComposeView` 的坐标系，也正是
 *   `MotionEvent` 与 `dispatchTouchEvent` 用的坐标系）。
 * @param holdMillis 按住多久再抬手：见 [seedHoldMillis]。
 * @param fallback 兜底重试的点，同样根视图坐标：**那一块正文的文字区**里的一个固定位置
 *   （怎么算见 [seedFallbackPoint]）。null = 这一块算不出可靠文字点（图片、分割线之类），
 *   那时不重试，只留日志。
 */
internal class SeedLongPress(
    val root: Offset,
    val holdMillis: Long,
    val fallback: Offset? = null,
) {

    private var ticket = 0
    private var claimed = false
    private var cancelled = false
    private var retried = false

    /** 领一次派发任务：同一段消息只给一次；退出选择态之后不再给。 */
    fun claim(): Int? {
        if (claimed || cancelled) return null
        claimed = true
        ticket += 1
        return ticket
    }

    /**
     * 领那**一次**兜底重试：第一次合成长按没落地时问一次。
     *
     * 只给一次是硬约束：重试要是能循环，一次没落地的按就会变成无限派发（每轮都按一次、
     * 每次都超时），把主线程与输入系统一起拖住。所以这里用一位记录「已经重试过」。
     */
    fun claimRetry(token: Int): Boolean {
        if (!isLive(token) || retried) return false
        retried = true
        return true
    }

    /** 这次任务还算数吗：退出选择态、换一条消息之后一律作废。 */
    fun isLive(token: Int): Boolean = !cancelled && token == ticket

    /** 退出选择态：还没执行的那一次不再执行。 */
    fun cancel() {
        cancelled = true
    }
}

/** 按住时长比系统长按阈值多出来的余量：卡着阈值派发时，真机上偶尔差一帧就不算长按。 */
internal const val SEED_HOLD_MARGIN_MILLIS = 150L

/** 合成长按的按住时长：系统长按阈值 + [SEED_HOLD_MARGIN_MILLIS]。 */
internal fun seedHoldMillis(longPressTimeoutMillis: Long): Long =
    longPressTimeoutMillis + SEED_HOLD_MARGIN_MILLIS

/**
 * 合成事件往哪里发：视图与 `MotionEvent` 的细节收在实现里，时序只认这个口，
 * 单测才能不碰 Android（见 `SeedLongPressTest`）。
 */
internal interface SeedTouchSink {
    fun down(at: Offset, downTime: Long)

    fun up(at: Offset, downTime: Long)
}

/**
 * 合成一次长按：按下 → 按住 [SeedLongPress.holdMillis] → 抬起。
 *
 * 时钟与等待都可注入：单测里用假时钟、等零毫秒；实现里用 [SystemClock.uptimeMillis] 与
 * `delay`。返回 true 表示这一次按正常走完了（按下与抬起都发了）。
 *
 * 中途作废（退出选择态、组件销毁、协程被取消）时，已经发出去的按下**必须补一次抬起**：
 * 否则系统里留着一根永远不抬的手指，下一次真实触摸会按在「已经按下的指针」上。
 *
 * @param point 这次按在哪里，默认 [SeedLongPress.root]；兜底重试时换成块内文字点。
 */
internal suspend fun playSeedLongPress(
    seed: SeedLongPress,
    token: Int,
    sink: SeedTouchSink,
    clock: () -> Long = { SystemClock.uptimeMillis() },
    wait: suspend (Long) -> Unit = { delay(it) },
    point: Offset = seed.root,
): Boolean {
    if (!seed.isLive(token)) return false
    val downTime = clock()
    sink.down(point, downTime)
    var upSent = false
    try {
        wait(seed.holdMillis)
        if (!seed.isLive(token)) return false
        sink.up(point, clock())
        upSent = true
        return true
    } finally {
        // 走到这里却没抬起（作废或被取消）：补一次抬起，别在系统里留一根没抬的手指
        if (!upSent) sink.up(point, clock())
    }
}

/**
 * 进选择态后的整套补按：先按原点，没落地再按一次块内文字点。
 *
 * 为什么原点会没落地：菜单点「选择文本」时，手指按的地方可能根本不在字上——标题与正文之间、
 * 两段之间、表格行下方的留白都算（那一块的手势区包含块的内边距）。合成长按派发在原点上，
 * 系统在这一块里量不到任何字符，选中不了任何词，选区始终是空的。换到块内文字区的固定点
 * （[seedFallbackPoint]）再按一次就一定能选中一个词。
 *
 * 只重试**一次**（[SeedLongPress.claimRetry]）：再不行就只留日志，工具条上的「复制整条」还在，
 * 用户仍能复制，不会卡在一个什么都不发生的界面上。
 *
 * @param hasSelection 此刻有没有选区（实现里读工具条的复制回调：有回调就是有选区）。
 * @param log 日志出口；单测里换成收集器，不碰 `android.util.Log`。
 * @return 最终有没有选区。
 */
internal suspend fun seedSelection(
    seed: SeedLongPress,
    token: Int,
    sink: SeedTouchSink,
    hasSelection: () -> Boolean,
    log: (String) -> Unit = { Log.w(SELECTION_LOG_TAG, it) },
    clock: () -> Long = { SystemClock.uptimeMillis() },
    wait: suspend (Long) -> Unit = { delay(it) },
): Boolean {
    if (!playSeedLongPress(seed, token, sink, clock, wait)) return false
    // 抬起之后再等一会儿，看框架给没给复制回调：没给就是这次合成长按没落地
    wait(SELECTION_LANDED_CHECK_MILLIS)
    if (hasSelection()) return true
    log("合成长按没落地：进入选择态后选区仍是空的")
    val fallback = seed.fallback
    if (fallback == null) {
        log("兜底重试跳过：这一类块算不出可靠的文字点")
        return false
    }
    if (!seed.claimRetry(token)) return false
    log("兜底重试：改派到块内文字点（${fallback.x.toInt()}，${fallback.y.toInt()}）")
    if (!playSeedLongPress(seed, token, sink, clock, wait, point = fallback)) return false
    wait(SELECTION_LANDED_CHECK_MILLIS)
    if (hasSelection()) return true
    log("兜底重试仍没落地：保留「复制整条」入口")
    return false
}

/** 选择这条链路的日志标签：调试时看「合成长按有没有落地」全靠它。 */
internal const val SELECTION_LOG_TAG = "ChatSelection"

/** 抬起之后等多久再检查选区有没有落地：没落地就据此决定要不要兜底重试。 */
internal const val SELECTION_LANDED_CHECK_MILLIS = 500L
