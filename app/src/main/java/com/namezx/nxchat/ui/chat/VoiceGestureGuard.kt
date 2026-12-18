package com.namezx.nxchat.ui.chat

/**
 * 一次「按住说话」按压的收尾保护。
 *
 * 为什么需要它：手势循环跑在 pointerInput 的协程里，Compose 随时可能把它取消
 * （父级拦截事件、页面销毁、节点被重建）。协程被取消时循环后面的代码不会执行，
 * 状态就永远停在「录音中」——这正是「松手后界面卡在录音态」的成因。
 * 把「正常松手」和「其余一切结束方式」分开记：只有前者才继续走转写，
 * 后者必须把状态收回来。
 *
 * 单独成一个类是为了能脱离 Compose 用单元测试钉住这条契约。
 */
internal class VoiceGestureGuard(private val onAborted: () -> Unit) {

    private var released = false

    /** 手指正常抬起（松手或上滑取消都算正常结束）。 */
    fun onReleased() {
        released = true
    }

    /**
     * 收尾，必须在 `finally` 里调用：正常松手时什么都不做；没松手就调用一次 [onAborted]。
     * 重复调用安全。
     */
    fun settle() {
        if (released) return
        // 先把标志立住再回调：回调里即便抛异常，也不会让第二次 settle 又收一遍
        released = true
        onAborted()
    }
}
