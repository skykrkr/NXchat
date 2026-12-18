package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 语音卡死那次的根因就是「手势协程被取消后没有收尾」，这条契约必须能单独验证：
 * 只有明确看到手指抬起（[VoiceGestureGuard.onReleased]）才算正常结束，
 * 其余任何结束方式（包括异常与取消）都要走中断收尾，而且只走一次。
 */
class VoiceGestureGuardTest {

    @Test
    fun `正常松手后收尾什么都不做`() {
        var aborted = 0
        val guard = VoiceGestureGuard { aborted++ }
        guard.onReleased()
        guard.settle()
        assertEquals(0, aborted)
    }

    @Test
    fun `没松手就结束算中断并只回调一次`() {
        var aborted = 0
        val guard = VoiceGestureGuard { aborted++ }
        guard.settle()
        guard.settle()
        assertEquals(1, aborted)
    }

    @Test
    fun `协程被取消时 finally 里仍会收尾`() {
        // 复刻手势块的结构：try 里是手势循环，被取消时循环后面的代码不执行，
        // 收尾只能靠 finally
        var aborted = 0
        val guard = VoiceGestureGuard { aborted++ }
        try {
            try {
                throw CancellationExceptionStub("pointerInput 被取消")
            } finally {
                guard.settle()
            }
        } catch (e: CancellationExceptionStub) {
            // 取消继续往外抛，不影响断言
        }
        assertEquals(1, aborted)
    }

    @Test
    fun `收尾回调抛异常也不会重复收尾`() {
        var calls = 0
        val guard = VoiceGestureGuard {
            calls++
            error("收尾本身炸了")
        }
        runCatching { guard.settle() }
        guard.settle()
        assertEquals(1, calls)
    }

    /** 用一个自己的异常类表示「协程取消」，避免测试依赖 kotlinx.coroutines 的调度器。 */
    private class CancellationExceptionStub(message: String) : Exception(message)
}
