package com.namezx.nxchat.ui.chat.selection

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.flow.first

/**
 * 原地选择的外壳：把**照原样渲染**的正文交给系统 `SelectionContainer`，
 * 同时把系统工具条换成自己的卡片。
 *
 * 为什么是 `SelectionContainer` 而不是「只读文本框」：正文是 markdown 渲染出来的
 * （标题 / 代码块 / 表格 / 图片 / 链接），只读文本框那条路要求先把正文洗成一串纯文本，
 * 等于在选择态里把排版丢掉。`SelectionContainer` 是给「已经渲染好的内容」加选区的，
 * 不动布局、不动字号、不动换行，手柄与放大镜也都是系统自带的。
 *
 * 三个写工具条状态的地方：
 *  - 框架：选区一变就回调 `TextToolbar.showMenu(选区矩形, onCopy)`，由 [ProvideSelectionTextToolbar]
 *    转给宿主——这时卡片上有「复制」与「复制整条」两项；
 *  - 本外壳：**还没拉出选区**时每隔一次布局把自己的窗口矩形写进去（跟着滚动走），
 *    卡片上只有「复制整条」。少了这一步，用户进选择态后屏幕上一片空白，
 *    得先自己长按拉一次选区才看得见工具条，「复制整条」等于没有入口；
 *  - 本外壳：进入选择态时补一次长按（[SeedLongPress]），让选区**立刻**出现。
 *    这一条是「点完选择文本就有选区」的关键：`SelectionContainer` 没有公开接口能程序化
 *    设置选区，只能让指针事件再走一遍系统的长按流程。补在原点上没落地（手按在块间留白里）时，
 *    [seedSelection] 会换块内文字点再补一次，**只补一次**。
 *
 * 一条消息的正文块在选择态会由列表并成**一项**（`ChatUnit.Blocks`），这一项里只包一层
 * 本外壳，于是所有块在同一个 `SelectionContainer` 里，手柄可以连续跨过段落边界；只有一块的
 * 消息也并成组（同样由 `BlocksUnit` 承载，复制补齐规则与多块一致）；用户气泡各自一项、各包一层。
 * 选择范围永远限于这一层容器内的正文。
 *
 * @param unitKey 这一层在选择态里的标识：合并组是 `消息id#blocks`，被隔开的孤立单块是
 *   `消息id#b序号`，用户气泡见 [userSelectableUnitKey]。
 * @param seedKeys 认领合成长按的按下单元键集合：手指按住的单元键在这里面，才由这一层派发。
 *   合并组要认领组内任一正文块的 key 与这条消息的 `u#消息id`；孤立单块与用户气泡默认只有自己。
 * @param clipboardOverride 替换系统剪贴板入口：跨块选择复制时用它按块边界补回换行；
 *   块内自己的复制按钮从 [LocalBaseClipboard] 取原始入口，不走这层修整。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun InPlaceSelectable(
    state: TextSelectionState,
    unitKey: String,
    seedKeys: Set<String> = setOf(unitKey),
    clipboardOverride: ClipboardManager? = null,
    content: @Composable () -> Unit,
) {
    val host = state.toolbar
    val seed = state.inPlace?.seed
    val view = LocalView.current
    val currentSeedKeys by rememberUpdatedState(seedKeys)
    val baseClipboard = LocalClipboardManager.current
    val clipboard = clipboardOverride ?: baseClipboard
    // 原地选择启动时选择容器会拿焦点；这里截住焦点带出来的「滚入视口」请求，免得列表被滚走
    val viewport = LocalSelectionViewport.current
    val focusGuard = remember(viewport) { SelectionFocusScrollGuard(viewport) }
    // 这块正文被移出组合（退出选择态、划出屏幕被回收）时把卡片收掉：
    // 否则浮层会留在屏幕上，而它指向的选区已经不存在了
    DisposableEffect(host) {
        onDispose { host.hide() }
    }
    // 同一处把这次合成长按作废：没派发的不再派发（协程取消了就真的不会再跑）
    DisposableEffect(seed) {
        onDispose { seed?.cancel() }
    }
    // 进入选择态就补一次长按：只由认领了「手指原来按住的那个单元键」的这一层发，同一段消息只发一次。
    // 退出选择态时这一层离开组合、协程被取消，`delay` 里的等待跟着取消，不留悬空任务；
    // 已经按下去的那一次会在 [playSeedLongPress] 的 finally 里补一个抬起。
    // 补在原点上没落地（手按在块间留白里）时，[seedSelection] 会换块内文字点再补一次，只补一次。
    LaunchedEffect(seed, unitKey) {
        val press = seed ?: return@LaunchedEffect
        val target = state.inPlace ?: return@LaunchedEffect
        val pressed = target.pressedUnit ?: return@LaunchedEffect
        if (pressed !in currentSeedKeys) return@LaunchedEffect
        val token = press.claim() ?: return@LaunchedEffect
        // 等列表放行：合并正文块后列表项结构变了，滚回去之前按在根坐标上的长按会落错地方
        if (!state.seedReady) snapshotFlow { state.seedReady }.first { it }
        if (!press.isLive(token)) return@LaunchedEffect
        // 先等一帧：`SelectionContainer` 的指针输入这一帧才挂上、正文也才量出来尺寸，
        // 抢在同一帧里派发会打在还没有尺寸的节点上（选区不会出现）
        withFrameNanos { }
        val sink = ViewSeedTouchSink(view)
        // 有没有选区看工具条的复制回调：框架给了 `onCopy` 就是选出来了，没给就是空的。
        // 不当场改界面（工具条上「复制整条」还在，用户仍能复制），只留日志供调试查看。
        seedSelection(
            seed = press,
            token = token,
            sink = sink,
            hasSelection = { state.toolbar.onCopy != null },
        )
    }
    Box(
        Modifier
            .bringIntoViewResponder(focusGuard)
            .onGloballyPositioned { coordinates ->
                focusGuard.updateNode(coordinates)
                // 有选区之后锚点归框架管（它给的是选区矩形，比整块正文准），这里不再覆盖
                if (host.onCopy == null) {
                    val topLeft = coordinates.localToWindow(Offset.Zero)
                    host.showAt(
                        Rect(
                            topLeft,
                            Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat()),
                        ),
                    )
                }
            },
    ) {
        CompositionLocalProvider(
            LocalClipboardManager provides clipboard,
            LocalBaseClipboard provides baseClipboard,
        ) {
            ProvideSelectionTextToolbar(host) {
                SelectionContainer(content = content)
            }
        }
    }
}

/**
 * 列表视口在**根视图坐标**里的矩形；没有列表承载（单独预览/单测）时为 null。
 *
 * 原地选择容器获焦时要把焦点请求里交给列表的矩形收窄到当前可见部分，需要知道列表视口在哪。
 */
internal val LocalSelectionViewport = staticCompositionLocalOf<() -> Rect?> { { null } }

/**
 * 截住原地选择容器获焦时带出来的「滚入视口」请求。
 *
 * Compose 的 `FocusableNode` 一获焦就对自己的整块布局发起 `scrollIntoView()`；原地选择的
 * `SelectionContainer` 带着 `.focusable()`，而合并后的正文是一整项、可能比视口高。列表收到
 * 「把整块滚进视口」后只能把合并项底边贴到视口底（等于滚到该项的最大可见偏移），画面就跳了。
 *
 * 这个响应者不动任何滚动：`bringChildIntoView` 不做本地滚动；交给列表的矩形用
 * [calculateRectForParent] 收窄成「此刻已经落在列表视口里的那一段」——列表看到的是一个已在
 * 视口内的矩形，算出的补偿量为 0，不会把列表重新定位。选区位置由消息列表自己的锚点恢复负责。
 */
@OptIn(ExperimentalFoundationApi::class)
internal class SelectionFocusScrollGuard(
    private val viewport: () -> Rect?,
) : BringIntoViewResponder {

    private var node: LayoutCoordinates? = null

    fun updateNode(coords: LayoutCoordinates) {
        node = coords
    }

    override fun calculateRectForParent(rect: Rect): Rect {
        val viewportRect = viewport() ?: return rect
        val coords = node?.takeIf { it.isAttached } ?: return rect
        val origin = coords.localToRoot(Offset.Zero)
        val left = maxOf(rect.left, viewportRect.left - origin.x)
        val top = maxOf(rect.top, viewportRect.top - origin.y)
        val right = minOf(rect.right, viewportRect.right - origin.x)
        val bottom = minOf(rect.bottom, viewportRect.bottom - origin.y)
        if (right <= left || bottom <= top) return rect
        return Rect(left, top, right, bottom)
    }

    override suspend fun bringChildIntoView(localRect: () -> Rect?) {
        // 不消费、不滚动：焦点请求只用来让选择工具条有焦点状态，不该移动列表
        Log.d(SELECTION_LOG_TAG, "焦点滚入已截住：保持列表当前位置")
    }
}

/**
 * 把合成的触摸事件塞进宿主视图（`AndroidComposeView`）。
 *
 * 为什么走视图而不是组合：这条链路上没有可以「设置选区」的公开接口，能让系统选区出现的
 * 只有指针事件本身，而事件的入口就是视图的 `dispatchTouchEvent`——Compose 自己的界面测试
 * 注入触摸也是这条路。
 *
 * 坐标用根视图坐标：`SeedLongPress.root` 在长按那一刻由 `LayoutCoordinates.localToRoot`
 * 算好，`MotionEvent` 与 `dispatchTouchEvent` 要的正是这个坐标系，不必再换算。
 *
 * 事件不回收：一次选择只有两条，回收的唯一收益是省一点内存，而回收之后若下游还持有引用
 * 就会读到脏数据，取舍上不回收更稳。
 */
private class ViewSeedTouchSink(private val view: View) : SeedTouchSink {

    override fun down(at: Offset, downTime: Long) {
        send(MotionEvent.ACTION_DOWN, at, downTime)
    }

    override fun up(at: Offset, downTime: Long) {
        send(MotionEvent.ACTION_UP, at, downTime)
    }

    private fun send(action: Int, at: Offset, downTime: Long) {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
        // 不声明触摸来源的话，部分系统版本会把它当外接设备事件处理，长按检测拿不到
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        if (!view.dispatchTouchEvent(event)) {
            // 宿主没接：说明这个视图此刻不在可交互状态（未附着/被别的窗口接管），
            // 这时补一次也拉不出选区，留日志供调试查看
            Log.w(SELECTION_LOG_TAG, "合成事件没有被宿主视图接收（action=$action）")
        }
    }
}
