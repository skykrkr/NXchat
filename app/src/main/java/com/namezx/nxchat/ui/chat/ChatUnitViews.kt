package com.namezx.nxchat.ui.chat

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CallSplit
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import coil.compose.AsyncImage
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import com.namezx.nxchat.data.archive.ToolHit
import com.namezx.nxchat.data.archive.ToolRound
import com.namezx.nxchat.data.archive.ToolSummary
import com.namezx.nxchat.data.archive.domainOf
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.markdown.CodeHighlight
import com.namezx.nxchat.markdown.CopyText
import com.namezx.nxchat.markdown.MdBlock
import com.namezx.nxchat.net.TtsReader
// 「选择文本」与原子选中：实现在 ui/chat/selection/，这里只有接线
import com.namezx.nxchat.ui.chat.selection.AtomicBlockSelection
import com.namezx.nxchat.ui.chat.selection.CrossBlockClipboard
import com.namezx.nxchat.ui.chat.selection.CrossBlockCopyFixer
import com.namezx.nxchat.ui.chat.selection.InPlaceSelectable
import com.namezx.nxchat.ui.chat.selection.InPlaceTarget
import com.namezx.nxchat.ui.chat.selection.LocalBaseClipboard
import com.namezx.nxchat.ui.chat.selection.LocalCodeDisplayTexts
import com.namezx.nxchat.ui.chat.selection.LocalTextSelection
import com.namezx.nxchat.ui.chat.selection.SeedTextMetrics
import com.namezx.nxchat.ui.chat.selection.atomicPayloadOf
import com.namezx.nxchat.ui.chat.selection.pressMenuTarget
import com.namezx.nxchat.ui.chat.selection.seedFallbackPoint
import com.namezx.nxchat.ui.chat.selection.seedHoldMillis
import com.namezx.nxchat.ui.chat.selection.selectablePiecesOf
import com.namezx.nxchat.ui.chat.selection.thinkSelectablePieces
import com.namezx.nxchat.ui.chat.selection.userSelectableUnitKey
import com.namezx.nxchat.ui.components.mdInline
import com.namezx.nxchat.ui.components.mdLiveParagraph
import com.namezx.nxchat.ui.components.LinkText
import com.namezx.nxchat.ui.components.MdImageBlock
import com.namezx.nxchat.ui.components.MdMathBlock
import com.namezx.nxchat.ui.components.ToolRowIcons
import com.namezx.nxchat.ui.theme.MdStyles
import com.namezx.nxchat.ui.theme.Palette
import java.io.File
import java.util.Locale

/**
 * 单元外观：每类 ChatUnit 长什么样。
 *
 * 为什么与「单元怎么切」分两个文件：切分规则（ChatUnits.kt）决定滚动位置与 key，
 * 这里只决定像素；调样式时不该碰到 key 逻辑，改动风险被隔离在这一层。
 */

/**
 * 「已复制」的文案。
 *
 * 不用系统 Toast：复制成功走自建的轻提示，缩放 + 淡入淡出，淡入 75ms、淡出 150ms
 * （设计约定）。系统 Toast 在多数机型上至少停 2 秒，还会盖住输入条。
 */
internal const val COPY_OK = "已复制"

/**
 * 轻提示停留时长。
 *
 * 1.2 秒是手感值：短到不打断下一次操作，长到够看清四个字。提示条不排队，
 * 队列长度由调用方决定，没有一个可以直接抄的固定时长，所以这里按本应用的单条提示来定。
 */
internal const val LIGHT_HINT_MILLIS = 1_200L

/**
 * 一条轻提示。带 [serial] 是为了让「先显示、1.2 秒后自己消失」的计时器认得出
 * 「我该清的那条还在不在」——连点两次复制时，第一条的计时器不能把第二条一起清掉。
 */
internal data class LightHintEvent(val text: String, val serial: Int)

/**
 * 全局轻提示总线（复制成功等一次性短提示都走这里）。
 *
 * 为什么做成进程内的一个对象而不是层层传回调：触发点在消息列表的深处
 * （用户气泡操作栏、助手页脚、长按菜单、输入条托盘），显示点在列表容器上；
 * 一路传 lambda 要穿过五个组件，而它又只是个「说一句话」的动作。
 *
 * 状态本身是快照状态：写它就让读过它的宿主重组，不需要协程调度。
 */
internal object LightHint {
    var event by mutableStateOf<LightHintEvent?>(null)
        private set

    private var serial = 0

    fun show(text: String = COPY_OK) {
        serial += 1
        event = LightHintEvent(text, serial)
    }

    internal fun clear() {
        event = null
    }
}

/**
 * 轻提示的宿主：贴在消息区底部的一颗深色小胶囊，淡入淡出，[LIGHT_HINT_MILLIS] 后自己消失。
 *
 * 不拦截触摸（没有 clickable、没有 pointerInput）：它浮在消息上方，误触一下不该被它吃掉。
 */
@Composable
internal fun LightHintHost(modifier: Modifier = Modifier) {
    val event = LightHint.event
    // 淡出动画期间 `event` 已经清空，但文字要留到最后：否则提示会「闪一下就没了」
    var shown by remember { mutableStateOf("") }
    LaunchedEffect(event) {
        val current = event ?: return@LaunchedEffect
        shown = current.text
        delay(LIGHT_HINT_MILLIS)
        // 只清自己这一条：期间又来了新提示时 serial 变了，新的那条留给它自己的计时器
        if (LightHint.event?.serial == current.serial) LightHint.clear()
    }
    AnimatedVisibility(
        visible = event != null,
        enter = fadeIn(tween(120)),
        exit = fadeOut(tween(180)),
        modifier = modifier,
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black.copy(alpha = 0.78f))
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(
                text = shown,
                style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp),
                color = Color.White,
            )
        }
    }
}

/**
 * 全屏看图：点消息里的图片（或托盘里已上传的图片）弹出，双指缩放、拖动平移、右上角关闭。
 *
 * 只做两件必备的事——**能放大看清**、**能关掉**：
 *
 *  - 缩放/平移用 `detectTransformGestures` 一个手势块搞定，缩放范围锁在 1×～4×；
 *    回到 1× 时位移清零，图片不会停在画面外找不回来。
 *  - 双击缩放**不做**：`detectTapGestures` 会消费按下事件，`detectTransformGestures`
 *    检测到事件被消费就会取消手势（两指缩放直接失效）。宁可少一个手势，也不能让缩放坏掉；
 *    放大后右下角给「还原」按钮，效果等价。
 *  - 关闭键在右上角、44dp 触控区：全屏黑底上，小图标很容易点空。
 */
@Composable
internal fun ImagePreview(file: File, onDismiss: () -> Unit) {
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.96f)),
        ) {
            AsyncImage(
                model = file,
                contentDescription = file.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 4f)
                            offset = if (scale > 1f) offset + pan else Offset.Zero
                        }
                    },
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 40.dp, end = 8.dp).size(44.dp),
            ) {
                Icon(Icons.Outlined.Close, contentDescription = "关闭", tint = Color.White)
            }
            if (scale > 1f) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.16f))
                        .clickable { scale = 1f; offset = Offset.Zero }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text("还原", style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp), color = Color.White)
                }
            }
        }
    }
}

/**
 * 长按唤出消息菜单的手势（复制 / 选择文本 / 重新生成 / 编辑并新建分支）。
 *
 * **为什么不用 `combinedClickable`**：它会等一个「未被消费的按下」，而正文那一层是
 * [LinkText]，里面的 `detectTapGestures` 要判断点没点中链接，会在**主传递（Main）**里先把
 * 按下事件消费掉。主传递由子到父，于是 `combinedClickable` 的 `awaitFirstDown` 永远等不到
 * 那一下按下——手势协程根本没起来，长按自然什么都不会发生（菜单、选区、提示全都没有）。
 *
 * 所以改成在**初始传递（Initial）**里接：初始传递由父到子，抢在所有子节点消费之前。
 * 这个手势只观察、不消费：点击照旧落到链接/选区/滚动上，长按只负责把菜单叫出来。
 *
 * 三条判定，缺一条都会误触：
 *  - 手指在 `longPressTimeoutMillis` 内抬起 = 点击，不弹菜单；
 *  - 手指移动越过触摸阈值被滚动接管 = 取消，不弹菜单（`waitForUpOrCancellation` 返回 null
 *    且不是超时，用 [cancelled] 区分「被取消」与「超时」）；
 *  - 超时那一刻还没抬手 = 长按，弹菜单。
 */
private fun Modifier.menuOnLongPress(onLongPress: (Offset) -> Unit): Modifier = this.pointerInput(onLongPress) {
    awaitEachGesture {
        // 初始传递：父节点先看到按下，不会被正文里的链接手势抢先消费
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var cancelled = false
        val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            waitForUpOrCancellation(pass = PointerEventPass.Initial) ?: run {
                cancelled = true
                null
            }
        }
        // up == null 有两种：超时（长按）与提前被取消（滚动/别人接管）。只认前者
        if (up == null && !cancelled) {
            // 把按下点交给调用方：浮层以手指为锚，不是以整块正文为锚
            onLongPress(down.position)
        }
    }
}

/**
 * 「消息里的某个小控件，长按也要弹这条消息的菜单」的通道。
 *
 * 为什么需要它：消息菜单挂在整条消息那一层（[MessagePressArea]），那一层的手势只**观察**、
 * 不消费，正常情况下长按在它那里就成立。但胶囊这种「自己又挂了一个 `combinedClickable`」的
 * 小控件，真机上长按 1.2 秒毫无反应（既不弹菜单也不弹抽屉），而同一条消息里的正文、搜索行、
 * 浏览行都正常——不去赌子节点到底消费了哪一个事件，改成让胶囊长按时直接问这一层要菜单：
 * 把按下点在**根视图坐标**里的位置递上来，菜单照旧锚在手指下方。
 *
 * 只在 [MessagePressArea] 内部提供；读到 null ＝ 这个控件不在可弹菜单的消息里，长按什么都不做
 * （与改造前一致）。点按完全不经过这里，仍归控件自己的 onClick。
 */
internal fun interface MessageMenuHandle {
    /** @param pressInRoot 按下点在**根视图坐标**里的位置（根视图原点＝整页左上角）。 */
    fun openAt(pressInRoot: Offset)
}

/** 见 [MessageMenuHandle]；由 [MessagePressArea] 提供，消息里的胶囊类小控件读取。 */
internal val LocalMessageMenu = staticCompositionLocalOf<MessageMenuHandle?> { null }

/**
 * 胶囊自己的按下点 → 根视图坐标：按钮左上角在根视图里的位置 + 按下点在按钮内的坐标。
 *
 * 为什么不在这里现读 [LayoutCoordinates]：`combinedClickable` 的长按回调只给得到「按钮内的
 * 坐标」，要换成根视图坐标得先有这颗按钮的位置；那个位置由布局回调提前记下
 * （`onGloballyPositioned`），这里只做加法——于是这一步是纯函数，可以单测。
 * 返回 null ＝ 位置还没量出来（首帧、或者这颗按钮根本没进布局），那一刻不叫菜单，
 * 免得把菜单锚到屏幕左上角。
 */
internal fun rootPressOf(originInRoot: Offset?, at: Offset): Offset? =
    originInRoot?.let { it + at }

/**
 * 记下按下点（**不消费**），给同一颗控件上的 `combinedClickable` 当长按锚点用。
 *
 * 为什么在初始传递里接、且不消费：与 [menuOnLongPress] 同一条理由——子节点可能先动手；
 * 这里只把坐标抄下来，点按、滚动、抽屉照旧落到各自的处理器上。
 *
 * 为什么参数是 [MutableState] 而不是一个 `(Offset) -> Unit`：`pointerInput` 的键一变就会
 * 重启手势协程，长按走到一半被重启等于什么都没发生。键写死成 Unit、坐标往状态里写，
 * 这颗按钮怎么重组都不会打断正在进行的那一下按住。
 */
private fun Modifier.trackPress(into: MutableState<Offset>): Modifier = this.pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        into.value = down.position
    }
}

/**
 * 用户消息：气泡 10×16 / 圆角 22 + 下方复制/编辑；长按气泡弹「复制 / 选择文本 / 编辑并新建分支」。
 *
 * @param onEdit 「编辑并新建分支」：把这条提问回填进输入框，提交后成为它的**兄弟分支**
 *   （见 `ChatUnits.planEdit`）。null 表示调用方没有接这条线。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun UserUnit(
    m: MessageEntity,
    onEdit: (() -> Unit)? = null,
    /**
     * 根切换状态（`‹ 2 / 2 ›`）：多根会话的第一条提问下面一行，与页脚版本切换器同一个组件。
     * null = 单根会话 / 不是根提问，这一行整块不渲染。
     */
    root: BranchSwitch? = null,
    /** 流式中禁用（与页脚切换器同一判据）。 */
    rootEnabled: Boolean = true,
    /** 点箭头要抛出的目标根 id；落库/换链在 `ChatViewModel.selectRoot`。 */
    onSelectRoot: (String) -> Unit = {},
    /**
     * 中间轮提问的兄弟版本切换状态（`‹ 2 / 3 ›`）：气泡正下方一行，与 [root] 同一个
     * [BranchSwitcher] 组件、同一个位置；父节点不存在的根提问为 null。
     */
    branch: BranchSwitch? = null,
    /** 提问兄弟版本切换的流式禁用态（与 [rootEnabled] 同一判据）。 */
    branchEnabled: Boolean = true,
    /** 点兄弟版本箭头：把 `(parentId, childId)` 抛给 `ChatViewModel.selectBranch`。 */
    onSelectBranch: (BranchIntent.Select) -> Unit = {},
) {
    val clipboard = LocalClipboardManager.current
    // 「选择文本」是**原地**的（selection/ 那一套）：这条消息被选中时，气泡里的正文交给系统选区，
    // 不再弹任何抽屉
    val selection = LocalTextSelection.current
    // 用户气泡只属于「回答正文」这一选择目标；选思考栏时气泡不进选择容器
    val selecting = selection.inPlace?.let { it.messageId == m.id && it.target == InPlaceTarget.Body } == true
    var menuOpen by remember { mutableStateOf(false) }
    // 长按点（气泡自身坐标）：菜单从手指下方展开，不是从气泡左边或整行左边冒出来
    var pressAt by remember { mutableStateOf(Offset.Zero) }
    // 进入选择态后要按「原来按下的那个点」补一次长按，才拉得出初始选区（见 selection/SeedLongPress.kt）。
    // MotionEvent 与 dispatchTouchEvent 要的是根视图坐标，所以这里记下气泡的布局坐标，长按时换算。
    var node by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var pressRoot by remember { mutableStateOf(Offset.Zero) }
    // 原来那个点没落在字上（按在气泡内边距里）时改按这里：气泡正文区左上偏一点
    var fallbackRoot by remember { mutableStateOf<Offset?>(null) }
    // 补的那一次长按要按住多久：系统长按阈值 + 余量
    val holdMillis = seedHoldMillis(LocalViewConfiguration.current.longPressTimeoutMillis)
    val density = LocalDensity.current
    // 气泡在选择态里的单元标识（正文块用 `消息id#b序号`，气泡用 `u#消息id`）
    val unitKey = userSelectableUnitKey(m.id)
    // 附件挂在气泡上方：图片/文件先出现、正文跟在后面
    val attachments = AttachmentPreviews.of(m.id)
    Column(Modifier.fillMaxWidth().padding(top = 34.dp, bottom = 16.dp)) {
        if (attachments.isNotEmpty()) {
            UserAttachments(attachments)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            // 最宽 320dp：气泡不顶到屏幕两侧，留出视觉呼吸
            Box(
                Modifier
                    .widthIn(max = 320.dp)
                    // 选择态下不接长按：这一下要留给系统拖选，菜单会把拖选的开场吃掉
                    .then(
                        if (selecting) {
                            Modifier
                        } else {
                            Modifier
                                .onGloballyPositioned { node = it }
                                .menuOnLongPress {
                                    pressAt = it
                                    pressRoot = node?.localToRoot(it) ?: Offset.Zero
                                    fallbackRoot = node?.let { laid ->
                                        seedFallbackOf(
                                            metrics = USER_BUBBLE_SEED_METRICS,
                                            laid = laid,
                                            density = density.density,
                                            fontScale = density.fontScale,
                                        )
                                    }
                                    menuOpen = true
                                }
                        },
                    ),
            ) {
                // 只发了图片没写字时不画空气泡
                if (m.text.isNotEmpty()) {
                    if (selecting) {
                        InPlaceSelectable(selection, unitKey) { UserBubbleText(m.text) }
                    } else {
                        UserBubbleText(m.text)
                    }
                }
                // 选择态一并把菜单从组合里拿掉：它可能还挂着「展开中」，留着会盖在选区上
                if (!selecting) {
                    MessageContextMenu(
                        expanded = menuOpen,
                        pressAt = pressAt,
                        onDismiss = { menuOpen = false },
                        text = m.text,
                        onSelectText = {
                            selection.selectInPlace(
                                messageId = m.id,
                                bodyText = m.text,
                                pressedUnit = unitKey,
                                press = pressRoot,
                                holdMillis = holdMillis,
                                fallback = fallbackRoot,
                            )
                        },
                        // 用户消息没有「重新生成」：只有助手回答可以重来
                        onRegenerate = null,
                        onEdit = onEdit,
                    )
                }
            }
        }
        // 提问气泡**正下方**的切换器：根切换（多根会话的第一条提问）与兄弟版本切换（改了中间某轮）
        // 都走这一行、同一个 BranchSwitcher；两者互斥：根走 onSelectRoot，兄弟走 onSelectBranch。
        // 位置：右对齐、独立一行；间距用页脚切换器那一档（操作栏上间距 8dp），不新造视觉。
        // 根为 null 而 branch 非空才是兄弟版本，根非空时绝不再画一行 branch。
        // 只有一版时连容器都不画，不给气泡下面留空白行（BranchSwitcher 自身也会对 count<=1 返回空）。
        val shownRoot = root?.takeIf { it.switchable }
        val shownBranch = if (shownRoot == null) branch?.takeIf { it.switchable } else null
        if (shownRoot != null || shownBranch != null) {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (shownRoot != null) {
                    BranchSwitcher(shownRoot, rootEnabled) { intent -> onSelectRoot(intent.childId) }
                } else if (shownBranch != null) {
                    BranchSwitcher(shownBranch, branchEnabled, onSelectBranch)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActionIcon(Icons.Outlined.ContentCopy, "复制") {
                clipboard.setText(AnnotatedString(m.text))
                // 复制成功给一条轻提示「已复制」（与开源 chat-demo 的 copied 一致）：只写剪贴板的话，
                // 用户拿不到任何「真的复制到了」的反馈，会连点好几次
                LightHint.show()
            }
            // 编辑＝建立分支：图标是分支号、文案是「编辑并新建分支」（设计约定：
            // 与「修改」并列成两条分支，条件看这条有没有回答）。点了回填输入框，
            // 提交后旧分支一个字都不动（设计约定：新提问挂父节点下、成为兄弟分支并选中）。
            ActionIcon(Icons.Outlined.CallSplit, "编辑并新建分支") { onEdit?.invoke() }
        }
    }
}

/**
 * 用户消息里挂着的附件。
 *
 * 图片直接读本地副本画缩略图（Coil 按 File 加载），文档画「文件名 + 大小」的卡片。
 * 走本地副本而不是原始 `content://`：授权只在本次会话内有效，重开应用后原 Uri 读不出来，
 * 缩略图会变成永久花屏。
 */
@Composable
private fun UserAttachments(items: List<AttachmentPreview>) {
    Column(
        Modifier.fillMaxWidth().padding(bottom = 6.dp),
        horizontalAlignment = Alignment.End,
    ) {
        items.forEach { item ->
            if (item.isImage) {
                AttachmentThumb(item)
            } else {
                AttachmentFileCard(item)
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

/**
 * 图片缩略图：宽 140dp、4:3 裁切，圆角 12。点开全屏看。
 *
 * 缩略图只有 140×105，里面的细节（表格数字、报错原文）根本看不清，所以点击必须能放大——
 * 消息里的图片可点开全屏页（设计约定：缩略图自带预览状态与点击回调，
 * 全屏查看是单独一层）。
 */
@Composable
private fun AttachmentThumb(item: AttachmentPreview) {
    val shape = RoundedCornerShape(12.dp)
    val file = item.localPath?.let { File(it) }
    val available = file != null && file.isFile
    // 预览状态挂在这一张缩略图上：一张图一个查看器，关掉就回到列表，不需要页面级状态
    var previewing by remember { mutableStateOf(false) }
    Box(
        Modifier
            .width(140.dp)
            .height(105.dp)
            .clip(shape)
            .background(Palette.userBubble)
            // 原件不在了就没有可看的东西，不给点击（点了也只能弹一个空白页）
            .then(if (available) Modifier.clickable { previewing = true } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (available) {
            AsyncImage(
                model = file,
                contentDescription = item.fileName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().heightIn(min = 105.dp),
            )
        } else {
            // 原件不在了（导入的归档没带图）：不留空白框，直接说清楚
            Text("图片已不可用", style = TextStyle(fontSize = 12.sp), color = Palette.textTertiary)
        }
    }
    if (previewing && file != null) {
        ImagePreview(file = file, onDismiss = { previewing = false })
    }
}

/**
 * 文档卡片：图标 + 文件名（单行省略）+ 大小。静态展示，不响应点击。
 *
 * 成功态的文档附件不可点：没有预览、没有下载，也没有跳转系统其他应用的入口；
 * 附件里只有图片缩略图可以点开全屏查看。文档卡片不挂点击，点它无反应、无提示。
 */
@Composable
private fun AttachmentFileCard(item: AttachmentPreview) {
    Row(
        Modifier
            .widthIn(max = 300.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.userBubble)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.InsertDriveFile,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = Palette.textSecondary,
        )
        Spacer(Modifier.width(8.dp))
        Column {
            Text(
                item.fileName,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
                color = Palette.textPrimary,
            )
            Text(
                formatFileSize(item.fileSize),
                style = TextStyle(fontSize = 11.sp, lineHeight = 16.sp),
                color = Palette.textTertiary,
            )
        }
    }
}

/** 字节数 → 人话。与设置页的大小文案同一套取舍（1 位小数）。 */
internal fun formatFileSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes 字节"
}

/**
 * 用户气泡正文的样式：气泡里只有这一种字号，选择态与普通态共用。
 *
 * 提到常量里是为了与 [USER_BUBBLE_SEED_METRICS] 的行高同源——兜底重试要按在「气泡正文第一行」
 * 上，行高若与排版各写一份，改字号时就会悄悄按偏。
 */
private val USER_BUBBLE_TEXT_STYLE = TextStyle(fontSize = 16.sp, lineHeight = 24.sp)

/**
 * 用户气泡里「正文区」相对气泡左上角的位置：气泡内边距 16dp × 10dp。
 *
 * 气泡里的字不是 `MdStyles` 那一套（不跟消息字号档位缩放），行高就是 [USER_BUBBLE_TEXT_STYLE]。
 */
private val USER_BUBBLE_SEED_METRICS = SeedTextMetrics(
    insetLeftDp = 16f,
    insetTopDp = 10f,
    lineHeightSp = USER_BUBBLE_TEXT_STYLE.lineHeight.value,
)

/**
 * 用户气泡里的正文。抽出来是为了让「可选择态」与普通态共用同一段排版。
 *
 * 长提问折叠：正文超过 [QUESTION_FOLD_CHARS] 字或 [QUESTION_FOLD_LINES] 行时默认折叠，
 * 显示前 6 行 + 底部渐变遮罩 + 「展开」，展开后可以「收起」。
 * 折叠由三部分组成：18dp 的 chevron + 「展开」/「收起」两态文案（设计约定）、
 * 气泡底部的渐变遮罩、末段内容。
 * 门限值（240 字 / 6 行）是项目约定的取值（设计约定）。
 */
@Composable
private fun UserBubbleText(text: String) {
    val foldable = remember(text) { shouldFoldQuestion(text) }
    var expanded by remember(text) { mutableStateOf(false) }
    val folded = foldable && !expanded
    Column(
        modifier = Modifier
            .background(Palette.userBubble, RoundedCornerShape(22.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Box {
            Text(
                text,
                style = USER_BUBBLE_TEXT_STYLE,
                color = Palette.textPrimary,
                maxLines = if (folded) QUESTION_FOLD_LINES else Int.MAX_VALUE,
                overflow = if (folded) TextOverflow.Ellipsis else TextOverflow.Clip,
            )
            if (folded) {
                // 遮罩只盖最后一行的下沿：折是折，但要看得出来下面还有字
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(20.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Palette.userBubble))),
                )
            }
        }
        if (foldable) {
            FoldToggle(expanded = expanded, onToggle = { expanded = !expanded }, dim = Palette.textSecondary)
        }
    }
}

/**
 * 助手消息操作栏：`‹ 2 / 3 ›` 版本切换 / 复制 / 朗读 …… 重新生成（最右）。
 *
 * 版本切换器放**最左**、复制之前，与网页端页脚同序：
 * `[切换器][复制][朗读][弹簧][重新生成]`；App 端它也在助手消息的页脚那一排里，
 * 所以按同一排、同一端来排（设计约定）。
 *
 * @param branch 版本切换状态；null 或 `count <= 1` 时整块不出现（设计约定）。
 * @param branchEnabled 会话正在流式时为 false：整块禁用（对应开源 chat-demo `BranchSwitcher.tsx` 的 `disabled={busy}`）。
 * @param onSelectBranch 把「切哪条」作为纯意图抛出去；落库在 `ChatViewModel.selectBranch`。
 * @param continuable 这条回答能不能「继续生成」；true 时在本排最左出一颗「继续生成」（见 [ContinueChip]）。
 */
@Composable
internal fun ActionsUnit(
    m: MessageEntity,
    text: String,
    branch: BranchSwitch? = null,
    branchEnabled: Boolean = true,
    onSelectBranch: (BranchIntent.Select) -> Unit = {},
    onRegenerate: () -> Unit,
    continuable: Boolean = false,
    onContinue: () -> Unit = {},
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 「继续生成」放这一排的最左：与复制/朗读这些图标动作并列的一颗独立按钮。
        if (continuable) {
            ContinueChip(onClick = onContinue)
        }
        // 版本切换器：页脚的最左一项。间距 2dp 对应网页端 BranchSwitcher.module.css 的 gap: 2px。
        if (branch != null) {
            BranchSwitcher(branch, branchEnabled, onSelectBranch)
            Spacer(Modifier.width(2.dp))
        }
        ActionIcon(Icons.Outlined.ContentCopy, "复制") {
            // 复制原文（保留 Markdown 符号），但不把引用标记源码带进剪贴板
            clipboard.setText(AnnotatedString(CopyText.withoutCitations(text)))
            LightHint.show()
        }
        // 朗读：助手操作栏第二项。引擎在 net/TtsReader，
        // 开关默认关；正在读这条时再点就是停，图标两态由 isReading 驱动。
        ActionIcon(
            Icons.Outlined.VolumeUp,
            if (TtsReader.isReading(m.id)) "停止朗读" else "朗读",
        ) {
            TtsReader.toggle(context, m.id, text)
        }
        Spacer(Modifier.weight(1f))
        // 重新生成放最右：一屏动作的末端。单击直接重新生成。
        RegenerateButton(onRegenerate = onRegenerate)
    }
}

/**
 * 「继续生成」胶囊按钮：页脚那一排最左的一颗。
 *
 * 形状（设计约定）：高 36dp、左右内边距 12dp、上下 6dp、全圆角、
 * 底色用次要表面色（[Palette.inputContainer]）、文字 15sp / 行高 24sp、正文色。
 * 文案为「继续生成」（与开源 chat-demo 的 continueGenerating 一致）。
 *
 * 为什么做成胶囊而不是一个图标：它是与复制/朗读并列的一个**带字**入口，
 * 四个动作图标里塞第五个图标，用户认不出哪颗是「接着写」。
 */
@Composable
private fun ContinueChip(onClick: () -> Unit) {
    Row(
        Modifier
            .heightIn(min = 36.dp)
            .clip(CircleShape)
            .background(Palette.inputContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = CONTINUE_LABEL,
            style = TextStyle(fontSize = 15.sp, lineHeight = 24.sp),
            color = Palette.textPrimary,
        )
    }
    Spacer(Modifier.width(8.dp))
}

/** 「继续生成」按钮文案：一处定义，界面与测试都读它。 */
internal const val CONTINUE_LABEL = "继续生成"

/**
 * 「续写了，但一个字都没回来」的提示文案：这条消息现在无法继续生成（本项目自写文案）。
 *
 * 它说的正是当下这一件事——这条现在续不动；既不冒充「正在生成」，
 * 也不说成「出错了」（服务端没报错，`end_turn` 是正常结束）。界面与测试同读这一处。
 */
internal const val CONTINUE_EMPTY_HINT = "这条消息无法继续生成"

/**
 * 版本切换器 `‹ 2 / 3 ›`：显示当前版本与总数，点击切换（设计约定）。
 *
 * 尺寸与颜色逐条说明：
 *  - **图标**：左右小箭头 20dp，分别对应「上一条 / 下一条」（设计约定）。
 *  - **无障碍文案**：「第 %1$d 条消息（共 %2$d 条）」「上一条」「下一条」，
 *    挂在整块与两个按钮上（设计约定）。
 *  - **计数**：15sp / 行高 18sp / 字重 500、等宽数字（切到 3/10 时宽度不跳）（设计约定）。
 *  - **间距**：数字与 `/` 之间各 4dp；整块高 28dp；与右边「复制」之间 2dp（设计约定）。
 *  - **颜色**：[Palette.branchArrow] / [Palette.branchArrowDisabled]，取值见 `ui/theme/Colors.kt` 的字段注释。
 *  - **不画底色**：容器色与图标色取同一个槽位，照抄会出现「图标与底色同色」，
 *    所以只画箭头与计数（设计约定）。
 *
 * 两种「不出现」要分清：
 *  - `count <= 1` → 整块不渲染（设计约定，不是把按钮画成禁用）；
 *  - 到了最左 / 最右 → 那块仍然渲染，但箭头换成禁用色且点不动。
 */
@Composable
internal fun BranchSwitcher(
    branch: BranchSwitch,
    enabled: Boolean = true,
    onSelect: (BranchIntent.Select) -> Unit = {},
) {
    if (!branch.switchable) return
    Row(
        modifier = Modifier
            .heightIn(min = 28.dp)
            .semantics {
                contentDescription = "第 ${branch.index + 1} 条消息（共 ${branch.count} 条）"
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BranchArrow(
            icon = Icons.Outlined.ChevronLeft,
            label = "上一条",
            enabled = enabled && branch.canGoPrevious,
        ) { branch.previous?.let(onSelect) }
        // 计数三段分开画、中间各 4dp（不是把 "2 / 3" 当一个字符串）
        Row(Modifier.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            BranchCountText("${branch.index + 1}")
            Spacer(Modifier.width(4.dp))
            BranchCountText("/")
            Spacer(Modifier.width(4.dp))
            BranchCountText("${branch.count}")
        }
        BranchArrow(
            icon = Icons.Outlined.ChevronRight,
            label = "下一条",
            enabled = enabled && branch.canGoNext,
        ) { branch.next?.let(onSelect) }
    }
}

/**
 * 版本切换的单个箭头。
 *
 * 禁用态**必须看得见**：禁用时换的是另一个颜色（见 `ui/theme/Colors.kt` 的 branchArrowDisabled），
 * 不只是让点击失效——否则用户分不清「已经到头」和「点了没反应」。
 * 点击区 32dp（与 [ActionIcon] 同一档，手指好点），图标本体 20dp（设计约定）。
 */
@Composable
private fun BranchArrow(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(32.dp)) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) Palette.branchArrow else Palette.branchArrowDisabled,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 计数里的一段（数字或 `/`）：15sp / 行高 18sp / 字重 500 / 等宽数字，取值来源见 [BranchSwitcher]。 */
@Composable
private fun BranchCountText(text: String) {
    Text(
        text = text,
        style = TextStyle(
            fontSize = 15.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            fontFeatureSettings = "tnum",
        ),
        color = Palette.branchArrow,
    )
}

// ---------- 下拉浮层锚点 ----------

/** 浮层与屏幕边的距离：留一点，不贴死屏幕边。 */
private val MenuScreenEdgeMargin = 8.dp

/**
 * 下拉浮层的位置计算：右边缘贴锚点右边缘（[alignEnd]），否则左边缘贴锚点左边缘；
 * 向下展开，下方放不下就翻到锚点上方；横竖都夹在窗口内并留 [edgeMargin] 的边距，
 * 边角项展开也不出屏、不贴死屏幕边。
 *
 * 为什么自己算位置：Material3 的 DropdownMenu 把浮层左边缘贴到锚点左边缘，
 * 锚点一旦是整行（会话项 / 设置控件行）就变成从容器左边冒出来。
 */
private class AnchoredMenuPositionProvider(
    private val alignEnd: Boolean,
    private val edgeMargin: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val minX = edgeMargin.coerceAtMost((windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val maxX = (windowSize.width - popupContentSize.width - edgeMargin).coerceAtLeast(minX)
        val maxY = (windowSize.height - popupContentSize.height - edgeMargin).coerceAtLeast(0)
        val x = if (alignEnd) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val below = anchorBounds.bottom
        val y = if (below <= maxY) below else anchorBounds.top - popupContentSize.height
        return IntOffset(x.coerceIn(minX, maxX), y.coerceIn(0, maxY))
    }
}

/**
 * 下拉浮层的公共外壳：锚点定位、展开/收起动画、面板与点外部关闭都在这里，
 * 内容容器由调用方决定（一次性 `Column` 或惰性 `LazyColumn`）。
 */
@Composable
private fun AnchoredMenuPopup(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    alignEnd: Boolean,
    shape: Shape,
    containerColor: Color,
    tonalElevation: Dp,
    shadowElevation: Dp,
    content: @Composable () -> Unit,
) {
    val expandedState = remember { MutableTransitionState(false) }
    expandedState.targetState = expanded
    // 收起时也要留在组合里，等收起动画跑完再拆 Popup，否则菜单会「啪」地消失
    if (expandedState.currentState || expandedState.targetState) {
        val density = LocalDensity.current
        val edgeMargin = remember(density) { with(density) { MenuScreenEdgeMargin.roundToPx() } }
        val positionProvider = remember(alignEnd, edgeMargin) {
            AnchoredMenuPositionProvider(alignEnd, edgeMargin)
        }
        Popup(
            onDismissRequest = onDismissRequest,
            popupPositionProvider = positionProvider,
            properties = PopupProperties(focusable = true),
        ) {
            val transition = rememberTransition(expandedState, label = "anchoredMenu")
            val scale by transition.animateFloat(
                transitionSpec = {
                    if (false isTransitioningTo true) {
                        tween(durationMillis = 120, easing = LinearOutSlowInEasing)
                    } else {
                        tween(durationMillis = 1, delayMillis = 74)
                    }
                },
                label = "anchoredMenuScale",
            ) { open -> if (open) 1f else 0.8f }
            val alpha by transition.animateFloat(
                transitionSpec = {
                    if (false isTransitioningTo true) tween(durationMillis = 30) else tween(durationMillis = 75)
                },
                label = "anchoredMenuAlpha",
            ) { open -> if (open) 1f else 0f }
            Surface(
                modifier = Modifier.graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    this.alpha = alpha
                },
                shape = shape,
                color = containerColor,
                tonalElevation = tonalElevation,
                shadowElevation = shadowElevation,
            ) {
                content()
            }
        }
    }
}

/**
 * 下拉浮层：面板与 [DropdownMenuItem] 内容照旧，只把默认的「左对齐锚点」换成
 * [alignEnd] 指定的对齐方式，并按控件实际位置夹在屏幕内。
 *
 * 锚点是**调用方包裹触发控件的那个 Box**：菜单挂在同一个 Box 里，位置由它量出来，
 * 不写死像素偏移。面板色 / 圆角 / 阴影仍由调用方传入，与原来的 DropdownMenu 一致。
 */
@Composable
internal fun AnchoredDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    alignEnd: Boolean,
    shape: Shape = MenuDefaults.shape,
    containerColor: Color = MenuDefaults.containerColor,
    tonalElevation: Dp = MenuDefaults.TonalElevation,
    shadowElevation: Dp = MenuDefaults.ShadowElevation,
    content: @Composable ColumnScope.() -> Unit,
) {
    AnchoredMenuPopup(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        alignEnd = alignEnd,
        shape = shape,
        containerColor = containerColor,
        tonalElevation = tonalElevation,
        shadowElevation = shadowElevation,
    ) {
        val scrollState = rememberScrollState()
        Column(
            Modifier
                .padding(vertical = 8.dp)
                .width(IntrinsicSize.Max)
                .verticalScroll(scrollState),
            content = content,
        )
    }
}

/**
 * 条目很多的惰性下拉浮层：锚点、对齐、放不下时翻到上方、边距、动画、点外部关闭与
 * [AnchoredDropdownMenu] 共用同一套外壳，只把一次性组合全部条目的可滚动列换成
 * [LazyColumn]，首帧只组合并测量视口内的几行。
 *
 * [width] 由调用方量好传入：LazyColumn 不能靠子项内在宽度自适应，宽度与下拉行
 * （文字宽 + [DropdownMenuItem] 的水平内边距）对齐即可。
 */
@Composable
internal fun AnchoredLazyDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    alignEnd: Boolean,
    width: Dp,
    shape: Shape = MenuDefaults.shape,
    containerColor: Color = MenuDefaults.containerColor,
    tonalElevation: Dp = MenuDefaults.TonalElevation,
    shadowElevation: Dp = MenuDefaults.ShadowElevation,
    content: LazyListScope.() -> Unit,
) {
    AnchoredMenuPopup(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        alignEnd = alignEnd,
        shape = shape,
        containerColor = containerColor,
        tonalElevation = tonalElevation,
        shadowElevation = shadowElevation,
    ) {
        LazyColumn(
            Modifier
                .padding(vertical = 8.dp)
                .width(width),
            content = content,
        )
    }
}

/**
 * 消息长按菜单：共 3 项——复制 / 选择文本 / 重新生成。
 *
 * 为什么菜单里不留朗读、赞踩、分享、举报：这些动作在操作栏上（朗读就是），
 * 菜单里塞空位会被当成坏按钮。等这些功能真做出来再进菜单。
 *
 * 观感（设计约定）：Material3 下拉、深色底 #1B1B1C（与代码块同色）、圆角 12、
 * 中文标签 15sp、18dp 次要色图标。
 *
 * 锚点是长按点 [pressAt]（气泡自身的坐标）：浮层从手指下方展开，不贴容器左边，
 * 屏幕下沿放不下时自动翻到手指上方。
 *
 * @param onRegenerate 传 null 表示这条消息不能重来（用户消息），该项直接不出现。
 * @param onEdit 传 null 表示这条消息不能改（助手消息）；用户消息传进来就是「编辑并新建分支」。
 */
@Composable
private fun MessageContextMenu(
    expanded: Boolean,
    pressAt: Offset,
    onDismiss: () -> Unit,
    text: String,
    onSelectText: () -> Unit,
    onRegenerate: (() -> Unit)?,
    onEdit: (() -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    // 0 尺寸的定位点：把长按点变成浮层的锚，菜单位置随手指走
    Box(Modifier.offset { IntOffset(pressAt.x.roundToInt(), pressAt.y.roundToInt()) }) {
        AnchoredDropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismiss,
            alignEnd = false,
            containerColor = Palette.codeBlock,
            shape = RoundedCornerShape(12.dp),
        ) {
            DropdownMenuItem(
                text = { MenuLabel("复制") },
                leadingIcon = { MenuIcon(Icons.Outlined.ContentCopy) },
                onClick = {
                    // 菜单「复制」同样复制原文，只去掉引用标记源码
                    clipboard.setText(AnnotatedString(CopyText.withoutCitations(text)))
                    LightHint.show()
                    onDismiss()
                },
            )
            DropdownMenuItem(
                text = { MenuLabel("选取文字") },
                leadingIcon = { MenuIcon(Icons.Outlined.SelectAll) },
                onClick = {
                    onSelectText()
                    onDismiss()
                },
            )
            if (onEdit != null) {
                DropdownMenuItem(
                    // 文案用「编辑并新建分支」而不是「编辑」：点下去不是就地改字，而是长出一条兄弟分支。
                    text = { MenuLabel("编辑并新建分支") },
                    leadingIcon = { MenuIcon(Icons.Outlined.CallSplit) },
                    onClick = {
                        onEdit()
                        onDismiss()
                    },
                )
            }
            if (onRegenerate != null) {
                DropdownMenuItem(
                    text = { MenuLabel("重新生成") },
                    leadingIcon = { MenuIcon(Icons.Outlined.Refresh) },
                    onClick = {
                        onRegenerate()
                        onDismiss()
                    },
                )
            }
        }
    }
}

/**
 * 「消息级」长按区：包住一条助手消息里的一项（思考分组、正文块），长按弹这条消息的菜单。
 *
 * **为什么挂在消息这一层、而不是每个正文块上**：块与块之间的竖直留白属于**容器**，
 * 不属于正文——思考分组下方那 12dp、原子块上方那 16dp，原来都落在没有任何手势的容器里，
 * 长按过去什么都不发生。抬到一项的最外层之后，留白与正文由同一条判定处理，不留缝。
 *
 * **为什么还要和原子块互斥**：代码块 / 图片 / 公式的长按是整块选中（复制代码 / 完成），
 * 而这条手势在初始传递里先看到按下；不互斥的话两套长按会同时响。判据是几何——
 * 按下点落在这一条消息的任何原子块矩形里就不处理（矩形由 [AtomicBlockRects] 维护，
 * 原子块自己每次布局都会报一次，块卸载就清掉）。
 *
 * 手势仍然只观察、不消费（见 [menuOnLongPress]）：点击照旧落到链接、标题行、工具行上，
 * 拖动照旧交给列表滚动。
 *
 * @param unitKey 这一项在消息里的标识：按在这里再点「选择文本」时，由带这个标识的选择容器
 *   补那次长按（见 selection/ 的 InPlaceSelectable）。
 * @param seedMetrics 按下点没落在字上时的兜底文字点，由调用方按块类型算；null = 算不出来
 *   （思考分组、联网提示行），那时不重试，只进选择态、由工具条的「复制整条」兜住。
 * @param think 这一项是思考分组时传：展开态菜单「复制 / 选择文本」按思考内容走，
 *   折叠态不传或 expanded=false，保持旧的回答正文口径。
 */
@Composable
internal fun MessagePressArea(
    messageId: String,
    unitKey: String,
    bodyText: String,
    rects: AtomicBlockRects,
    onRegenerate: () -> Unit,
    seedMetrics: SeedTextMetrics? = null,
    think: ThinkPress? = null,
    content: @Composable () -> Unit,
) {
    // 「选择文本」是原地选择（selection/ 那一套）：这条消息被选中时，正文交给系统选区
    val selection = LocalTextSelection.current
    // 原地选择态下不挂手势：拖选的开场就是长按，被菜单吃掉就永远选不起来
    val selecting = selection.inPlace?.messageId == messageId
    var menuOpen by remember { mutableStateOf(false) }
    // 长按点（这一项的坐标）：菜单锚在手指下方，不贴整行左边
    var pressAt by remember { mutableStateOf(Offset.Zero) }
    // 合成长按要根视图坐标：记下这一项的布局坐标，长按时换算
    var node by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var pressRoot by remember { mutableStateOf(Offset.Zero) }
    var fallbackRoot by remember { mutableStateOf<Offset?>(null) }
    // 补的那一次长按要按住多久：系统长按阈值 + 余量
    val holdMillis = seedHoldMillis(LocalViewConfiguration.current.longPressTimeoutMillis)
    val density = LocalDensity.current
    // 这一项此刻长按菜单的口径：展开的思考栏走思考内容，折叠态与其它单元走回答正文（旧行为）。
    // 菜单「复制」与「选择文本」共用这一份，避免两处各判一次走岔。
    val menuTarget = pressMenuTarget(bodyText, think?.text, think?.expanded == true)
    /**
     * 长按成立：把菜单叫出来，锚点＝手指下方。
     * 压在原子块上时让开——那一下归原子块自己（整块选中）。
     *
     * 写成局部函数而不是把这段抄两遍：手指长按（下面 [menuOnLongPress]）与消息里的胶囊长按
     * （[LocalMessageMenu]）走的是同一套判定与同一份状态，中间只差「按下点从哪来」。
     */
    fun openMenuAt(pressInRoot: Offset) {
        if (rects.covers(messageId, pressInRoot)) return
        // 本项坐标 = 根视图坐标 − 本项左上角在根视图里的位置
        val origin = node?.localToRoot(Offset.Zero)
        pressAt = if (origin != null) pressInRoot - origin else pressInRoot
        pressRoot = pressInRoot
        // 思考栏的兜底点：按在思考里最近的段落正文上（按在标题行/段间留白时也选得到字）。
        // 算出的点必须仍落在本项范围内，否则宁可不算——按到别的项上会选错地方。
        val thinkFallback = if (think?.expanded == true) {
            thinkFallbackOf(think.anchors, pressInRoot, density.density, density.fontScale)
                ?.takeIf { point -> node?.boundsInRoot()?.contains(point) == true }
        } else {
            null
        }
        fallbackRoot = thinkFallback ?: node?.let { laid ->
            seedFallbackOf(seedMetrics, laid, density.density, density.fontScale)
        }
        menuOpen = true
    }
    // 子控件（网址药丸 / 引用胶囊）拿到的入口。remember 住：流式期间本项每帧重组，
    // 值一变就会让 CompositionLocal 把整棵子树作废、白重排一次正文。键覆盖它捕获的那几个值
    // （openMenuAt 只读 think 的展开位与锚点表，思考正文每帧变长不必换这个入口）。
    val menuHandle = remember(rects, messageId, seedMetrics, density, think?.expanded, think?.anchors) {
        MessageMenuHandle { pressInRoot -> openMenuAt(pressInRoot) }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .then(
                if (selecting) {
                    Modifier
                } else {
                    Modifier
                        .onGloballyPositioned { node = it }
                        .menuOnLongPress { at -> openMenuAt(node?.localToRoot(at) ?: Offset.Zero) }
                },
            ),
    ) {
        // 选择态里不给这扇门：那一下要留给系统拖选，菜单会把拖选的开场吃掉
        CompositionLocalProvider(LocalMessageMenu provides if (selecting) null else menuHandle) {
            content()
        }
        // 选择态一并把菜单从组合里拿掉：它可能还挂着「展开中」，留着会盖在选区上
        if (!selecting) {
            MessageContextMenu(
                expanded = menuOpen,
                pressAt = pressAt,
                onDismiss = { menuOpen = false },
                text = menuTarget.text,
                onSelectText = {
                    selection.selectInPlace(
                        messageId = messageId,
                        bodyText = menuTarget.text,
                        pressedUnit = unitKey,
                        press = pressRoot,
                        holdMillis = holdMillis,
                        fallback = fallbackRoot,
                        target = menuTarget.target,
                    )
                },
                onRegenerate = onRegenerate,
            )
        }
    }
}

/**
 * 思考分组的菜单口径：展开时把思考全文交给长按菜单与「选择文本」。
 *
 * 折叠态调用方不传（或 expanded = false），[pressMenuTarget] 退回旧的回答正文口径。
 */
internal class ThinkPress(
    val expanded: Boolean,
    val text: String,
    val anchors: ThinkSeedAnchors,
)

/** 一段思考正文的布局锚点：外框坐标（含它自己的上间距）与上间距（dp）。 */
internal class ThinkTextAnchor(val coords: LayoutCoordinates, val topGapDp: Float)

/**
 * 一个思考分组里各段正文的布局锚点，供长按菜单点「选择文本」后算兜底文字点。
 *
 * 只是普通容器、不是快照状态：每次布局原地更新，不触发重组。
 * 折叠/离开组合时由 [ThinkSlotColumn] 清空，免得拿旧坐标算点。
 */
internal class ThinkSeedAnchors {
    private val bySlot = LinkedHashMap<Int, ThinkTextAnchor>()

    fun put(slot: Int, anchor: ThinkTextAnchor) {
        bySlot[slot] = anchor
    }

    fun clear() {
        bySlot.clear()
    }

    /** 离长按点最近的一段思考正文（按纵向距离；落点在某段内就是它）。 */
    fun nearest(point: Offset): ThinkTextAnchor? {
        var best: ThinkTextAnchor? = null
        var bestDist = Float.MAX_VALUE
        for (anchor in bySlot.values) {
            val coords = anchor.coords
            if (!coords.isAttached) continue
            val rect = coords.boundsInRoot()
            val dy = when {
                point.y < rect.top -> rect.top - point.y
                point.y > rect.bottom -> point.y - rect.bottom
                else -> 0f
            }
            if (dy < bestDist) {
                bestDist = dy
                best = anchor
            }
        }
        return best
    }
}

/**
 * 思考栏的兜底文字点（根视图坐标）：取离落点最近的一段思考正文，按它的第一行反推一个文字点。
 *
 * 与正文块同一套 [seedFallbackPoint] 算法：思考正文左缩进 24dp（[THINK_INDENT]）、
 * 字号 15sp / 行高 [MdStyles.small]；锚点外框含该段自己的上间距 [ThinkTextAnchor.topGapDp]。
 */
private fun thinkFallbackOf(
    anchors: ThinkSeedAnchors,
    pressInRoot: Offset,
    density: Float,
    fontScale: Float,
): Offset? {
    val anchor = anchors.nearest(pressInRoot) ?: return null
    if (!anchor.coords.isAttached) return null
    return seedFallbackPoint(
        rect = anchor.coords.boundsInRoot(),
        metrics = SeedTextMetrics(
            insetLeftDp = THINK_INDENT.value,
            insetTopDp = anchor.topGapDp,
            lineHeightSp = MdStyles.small.lineHeight.value,
        ),
        density = density,
        fontScale = fontScale,
    )
}

@Composable
private fun MenuLabel(text: String) {
    Text(text, style = TextStyle(fontSize = 15.sp, lineHeight = 22.sp), color = Palette.textPrimary)
}

@Composable
private fun MenuIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, tint = Palette.textSecondary, modifier = Modifier.size(18.dp))
}

/**
 * 联网提示块（没有思考可挂时单独成项）：逐行画「搜索行 / 浏览行」。
 *
 * 一行 = 一个 content_block：搜索块画「找到 N 个网页 + 站点图标」，浏览块画
 * 「浏览了 N 个页面 + 首个网址」。两类共用同一个外壳、各配一种 15dp 图标
 * （见 `ui/components/ToolRowIcons.kt`），文案见 ChatUnits 的两个 rowText。
 *
 * 行与行之间由本层按 [ROW_GAP] 隔开（行自己不带间距）；一轮里既有搜索行又有浏览行时，
 * 两行同样隔开，不会贴在一起。
 */
@Composable
internal fun SearchBlock(summary: ToolSummary) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
        var firstRow = true
        toolRounds(summary).forEach { round ->
            if (round.showSearchRow) {
                if (!firstRow) Spacer(Modifier.height(ROW_GAP))
                SearchRow(round)
                firstRow = false
            }
            if (round.showBrowseRow) {
                if (!firstRow) Spacer(Modifier.height(ROW_GAP))
                BrowseRow(round)
                firstRow = false
            }
        }
    }
}

/** 两行联网提示之间的间隔：与「文案 → 站点图标」的 6dp 同档再加 2dp，行与行才不糊在一起。 */
private val ROW_GAP = 8.dp

/**
 * 一行搜索提示：图标 15dp + 8dp + 文案，文案下面 6dp 再一条站点图标（18dp 圆形）。
 *
 * 各段尺寸（都是定值，别回退）：
 *  - 左侧图标 15dp：成功用 `ToolRowIcons.SearchOutline`、失败/无结果用
 *    `ToolRowIcons.SearchWarningOutline`（设计约定）；四个图标都在
 *    `ui/components/ToolRowIcons.kt` 里，路径来自开源 chat-demo（MIT）；
 *  - 图标后 8dp，再一行文案（设计约定）；
 *  - 文案样式：**15sp / 行高 24**、次要色、**单行省略**（设计约定）；
 *  - 站点图标**在文案下面**、不在右边：先垫 6dp，再画图标条；每个图标 18dp 圆形，相邻紧贴
 *    （`offset(x = -k dp)` 与 `padding(start = 1dp)` 正好抵消）（设计约定）。
 *
 * 点整行弹结果抽屉（设计约定「整行可点」）：抽屉里列**这一轮的全部命中**（带摘要），
 * 一条命中都没有时不弹（搜索中、失败时点开只会是一个空抽屉）。
 * 抽屉状态放在本行自己的 `remember` 里：整组折叠、行被回收时它跟着一起消失，不会残留。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchRow(round: ToolRound) {
    // 失败与「搜了但没结果」用同一个警告图标，覆盖这两种（设计约定）
    val warning = round.failed || (!round.searching && round.hitCount == 0)
    var sheetOpen by remember { mutableStateOf(false) }
    val entries = remember(round.allHits) { searchSheetEntries(round.allHits) }
    // 自带一列：调用点会把它放进 Box/Row 里，多个兄弟节点必须先在内部排成列，否则会叠在一起
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                // 长按归消息菜单：空的长按分支让长按之后抬手不再退化成点击（否则抽屉会盖在菜单上）
                .then(
                    if (entries.isEmpty()) {
                        Modifier
                    } else {
                        Modifier.combinedClickable(onClick = { sheetOpen = true }, onLongClick = {})
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (warning) ToolRowIcons.SearchWarningOutline else ToolRowIcons.SearchOutline,
                contentDescription = null,
                tint = Palette.textSecondary,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = searchRowText(round),
                style = TextStyle(fontSize = 15.sp, lineHeight = 24.sp),
                color = Palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        // 搜索中/失败时没有结果可画图标，只留文案
        val icons = if (warning || round.searching) emptyList() else round.hits.take(SITE_ICON_LIMIT)
        if (icons.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            SiteIconStrip(icons)
        }
        if (sheetOpen) {
            SearchResultSheet(
                title = SEARCH_SHEET_TITLE,
                entries = entries,
                onDismiss = { sheetOpen = false },
            )
        }
    }
}

/** 搜索抽屉的列表头：搜索结果。 */
private const val SEARCH_SHEET_TITLE = "搜索结果"

/** 一格最多 4 个站点图标（设计约定）。 */
private const val SITE_ICON_LIMIT = 4

/** 站点图标：18dp 圆形，相邻紧贴、不重叠（见上面说明）。 */
private val SiteIconSize = 18.dp

@Composable
private fun SiteIconStrip(hits: List<ToolHit>) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        hits.forEach { hit ->
            SiteIcon(domain = domainOf(hit.url))
        }
    }
}

/**
 * 单个站点图标。
 *
 * **为什么必须有占位**（[placeholder] = true 的用法）：站点图标要临时去站点抓，抓不到是常态；
 * 我们只能临时去站点抓 `favicon.ico`，抓不到是常态——不留占位的话，抽屉里第 2 条起就会
 * 「序号后面空一块」，看起来像渲染坏了。占位规则统一为：同尺寸圆形底块 + 域名首字符
 * （10sp、次要色、居中），真图加载出来盖在上面，加载中/失败都是同一块占位，
 * 所以不会逐条高度跳动、也不会在图片到达时重排。
 *
 * [placeholder] = false 时保持老行为：取不到就整块消失、不占位（搜索行的图标条、网址药丸
 * 都在一行文字里，塞一个空圆圈反而更扎眼）。
 *
 * [size] 默认 18dp（搜索行的图标条）；结果抽屉与网址药丸各自传自己要的尺寸。
 */
@Composable
internal fun SiteIcon(
    domain: String,
    modifier: Modifier = Modifier,
    size: Dp = SiteIconSize,
    placeholder: Boolean = false,
) {
    var failed by remember(domain) { mutableStateOf(false) }
    if (!placeholder && (failed || domain.isEmpty())) return
    // 占位与真图共用这一个方框：尺寸、圆形裁切完全一致，图片到与不到都不改布局
    Box(modifier.size(size).clip(CircleShape)) {
        if (placeholder) SiteIconPlaceholder(domain)
        if (domain.isNotEmpty() && !failed) {
            AsyncImage(
                model = "https://$domain/favicon.ico",
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** 占位底块：输入条同一档浅灰 + 域名首字符（10sp、次要色、居中）。 */
@Composable
private fun SiteIconPlaceholder(domain: String) {
    Box(
        modifier = Modifier.fillMaxSize().background(Palette.inputContainer),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = siteIconFallbackLetter(domain),
            style = TextStyle(fontSize = 10.sp, lineHeight = 10.sp),
            color = Palette.textSecondary,
            maxLines = 1,
        )
    }
}

/**
 * 占位里的那个字符：域名首字符大写（`example.com` → `E`）。
 *
 * 域名是空串、或者已经取不到时退回「?」——占位块本身必须始终有东西画，
 * 否则「占位」就退化成了空白块。域名是中文时原样取第一个字（[Char.uppercaseChar] 不动汉字）。
 */
internal fun siteIconFallbackLetter(domain: String): String {
    val first = domain.trim().firstOrNull() ?: return "?"
    return first.uppercaseChar().toString()
}

/**
 * 表格每一列的下限宽度占比：任何一列都不会被前几列挤没。
 *
 * 为什么要下限：`Row` 量未加权子项时给的是「剩余宽度」，前几列一长，最后一列能拿到 0 宽；
 * 0 宽里的中文会一个汉字占一行，整行高度按字数翻番——看上去是一大片空白，
 * 实际是一行一两千像素高的表格，把页脚顶出视口。
 */
internal const val TABLE_COLUMN_FLOOR = 0.2f

/**
 * 表格各列的宽度权重（列宽 = 权重 ÷ 权重总和 × 整行宽）。
 *
 * 分摊依据是每列**最长单元格的显示宽度**：内容长的那一列多分一点，
 * 「项目 / 日期」这类短列不会平白占掉三分之一，也不会有哪一列被挤成 0 宽。
 * 权重总和为 1；列太多时下限自动退让（见 [tableColumnFloor]），保证「下限 × 列数」不超过整行。
 *
 * 纯函数，不碰 Compose：单测在 `TableColumnWeightsTest`。
 */
internal fun tableColumnWeights(header: List<String>, rows: List<List<String>>): List<Float> {
    val columns = maxOf(header.size, rows.maxOfOrNull { it.size } ?: 0)
    if (columns <= 0) return emptyList()
    val grow = DoubleArray(columns)
    fun addRow(cells: List<String>) {
        cells.forEachIndexed { i, cell ->
            if (i < columns) grow[i] = maxOf(grow[i], cellDisplayWidth(cell).toDouble())
        }
    }
    addRow(header)
    rows.forEach { addRow(it) }
    val total = grow.sum()
    val floor = tableColumnFloor(columns)
    val free = (1.0 - floor * columns).coerceAtLeast(0.0)
    return (0 until columns).map { i ->
        val share = if (total <= 0.0) 1.0 / columns else grow[i] / total
        (floor + free * share).toFloat()
    }
}

/** 单列下限：列数一多就得退（10 列时每列只能 1/10，否则下限之和会超过整行）。 */
internal fun tableColumnFloor(columns: Int): Double =
    if (columns <= 0) 0.0 else minOf(TABLE_COLUMN_FLOOR.toDouble(), 1.0 / columns)

/**
 * 单元格的显示宽度：全角字符（汉字、中文标点）按 2 列算，半角按 1 列算。
 *
 * 只用于分摊列宽，不做精确排版：同一个表里长短列的比例对了，列宽就是对的。
 */
internal fun cellDisplayWidth(text: String): Int =
    text.fold(0) { width, c -> width + if (c.code >= 0x2E80) 2 else 1 }

/**
 * 一行浏览提示：「浏览了 N 个页面」+ 网址药丸，点整行（或药丸）弹结果抽屉（设计约定）。
 *
 * 拆解：
 *  - 图标 15dp 用 `ToolRowIcons.BrowseOutline`、失败用 `ToolRowIcons.BrowseWarningOutline`，后面 8dp
 *    （设计约定）；两者都是线稿：成功是圆角框加两条横条，失败是同款框断成 8 段；
 *    只在**还没打开任何页面**时画「正在浏览网页」，图标仍是浏览图标、
 *    尺寸仍是 15dp：换图标会让行宽跳动，「正在」与「已浏览」看起来就不是同一行了；
 *  - 文案：`浏览了 N 个页面` / `浏览了 1 个页面` / `浏览页面失败` / `正在浏览网页`，
 *    15sp / 行高 24、次要色、单行省略（设计约定）；
 *  - 文案后面 **4dp** 挂一颗网址药丸：圆角 12dp、内边距 8×2dp、内含站点图标 + 标题
 *    （标题为空时是域名）、文字 15sp / 24 单行省略（设计约定）。
 *
 * 为什么点开是抽屉而不是就地展开：这一轮的结果交给底部抽屉，行本身只是一条摘要。
 * 就地展开的旧实现（`expanded` / `showAll` / 页面标题列表 / 「查看全部」）已经删掉，
 * 页面列表改在 [SearchResultSheet] 里滚动查看、点一条用浏览器打开。
 *
 * 抽屉状态放在本行自己的 `remember` 里（不是 `rememberSaveable`）：
 * 状态跟着这一行的生命周期走，整组折叠或行被回收时抽屉一起消失，
 * 存到 SavedState 里反而会在滑回来时「自己又弹出来」。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BrowseRow(round: ToolRound) {
    var sheetOpen by remember { mutableStateOf(false) }
    // 失败才换警告图标；「正在浏览」仍然是浏览图标（同一个 15dp 浏览图标）
    val failed = round.pageCount == 0 && !round.browsing
    // 抽屉列的是**完整**页面列表（allPages，不截断）；没有页面时没有可弹的内容，整行不可点
    val entries = remember(round.allPages) { pageSheetEntries(round.allPages) }
    // 上间距由外层统一给：在思考分组里用 THINK_ITEM_GAP，单独成块时用 ROW_GAP
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                // 长按归消息菜单：空的长按分支让长按之后抬手不再退化成点击（否则抽屉会盖在菜单上）
                .then(
                    if (entries.isEmpty()) {
                        Modifier
                    } else {
                        Modifier.combinedClickable(onClick = { sheetOpen = true }, onLongClick = {})
                    },
                )
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (failed) ToolRowIcons.BrowseWarningOutline else ToolRowIcons.BrowseOutline,
                contentDescription = null,
                tint = Palette.textSecondary,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = browseRowText(round),
                style = TextStyle(fontSize = 15.sp, lineHeight = 24.sp),
                color = Palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entries.isNotEmpty()) {
                Spacer(Modifier.width(4.dp))
                // `weight(fill = false)`：药丸只吃剩下的宽度，不把左边那行文案挤走；
                // 剩下的宽度不够时药丸里的文字自己省略
                UrlPill(
                    label = entries.first().title,
                    domain = domainOf(entries.first().url),
                    onClick = { sheetOpen = true },
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
        if (sheetOpen) {
            SearchResultSheet(
                title = "已阅读 ${round.pageCount} 个页面",
                entries = entries,
                onDismiss = { sheetOpen = false },
            )
        }
    }
}

/**
 * 网址药丸（设计约定）：圆角 12dp + 内边距 8×2dp + 底色，内含站点图标与一行标题/域名。
 *
 * 底色取 [Palette.inputContainer]（浅色 #F5F5F5 / 深色 #242424），与输入条同一档（设计约定）。
 *
 * 图标 16dp、与文字间隔 6dp（设计约定）：16dp 配合 24dp 行高 + 2dp 上下内边距（药丸高 28dp）不显臃肿。
 *
 * 药丸总高写成 [URL_PILL_MIN_HEIGHT] 的硬下限，而不是只靠「行高 + 内边距」凑：
 * 文字盒高一旦由字体度量决定，24sp 行高可能吃不满，药丸会矮一截。
 * 所以既把行高钉成 24sp（[PlatformTextStyle] 关掉字体内边距，行盒恰好 24dp），
 * 又给整颗药丸加 28dp 的下限；字体放大时文字撑得更高，下限只是兜底、不裁剪。
 *
 * 手势两条，互不影响：
 *  - 点按 → [onClick]（弹这一轮的结果抽屉，行为不变）；
 *  - 长按 → 这条消息的菜单。走 [LocalMessageMenu] 而不是靠外层那一条观察手势：
 *    药丸自己是 `combinedClickable`，外层长按在它身上不成立（同一条消息的浏览行却正常）。
 *    按下点由 [trackPress] 抄下来、左上角位置由布局回调记下，两者相加换成根视图坐标递给外层。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UrlPill(
    label: String,
    domain: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val menu = LocalMessageMenu.current
    // 左上角在根视图里的位置：null ＝ 还没量出来（首帧），那一下长按不叫菜单
    val origin = remember { mutableStateOf<Offset?>(null) }
    // 按下点（药丸内坐标）：由 trackPress 在初始传递里抄下来
    val pressAt = remember { mutableStateOf(Offset.Zero) }
    Row(
        modifier
            .onGloballyPositioned { origin.value = it.localToRoot(Offset.Zero) }
            .trackPress(pressAt)
            .heightIn(min = URL_PILL_MIN_HEIGHT)
            .clip(RoundedCornerShape(URL_PILL_RADIUS))
            .background(Palette.inputContainer)
            .combinedClickable(
                onClick = onClick,
                onLongClick = { rootPressOf(origin.value, pressAt.value)?.let { menu?.openAt(it) } },
            )
            .padding(horizontal = URL_PILL_PADDING_H, vertical = URL_PILL_PADDING_V),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SiteIcon(domain = domain, size = URL_PILL_ICON)
        Spacer(Modifier.width(URL_PILL_ICON_GAP))
        Text(
            text = label,
            style = TextStyle(
                fontSize = 15.sp,
                lineHeight = URL_PILL_LINE_HEIGHT_SP.sp,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            color = Palette.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 药丸圆角 12dp、内边距 8×2dp（设计约定）。 */
private val URL_PILL_RADIUS = 12.dp
private val URL_PILL_PADDING_H = 8.dp
private val URL_PILL_PADDING_V = 2.dp

/** 药丸文字行高 24sp（设计约定）：fontScale = 1 时 1sp = 1dp，即 24dp。 */
internal const val URL_PILL_LINE_HEIGHT_SP = 24f

/** 药丸总高（dp）＝ 行高 + 上下内边距，24 + 2×2 = 28dp。 */
internal fun urlPillMinHeightDp(lineHeightDp: Float, paddingVerticalDp: Float): Float =
    lineHeightDp + paddingVerticalDp * 2

/** 药丸的硬下限高度，见 [UrlPill] 的说明。 */
private val URL_PILL_MIN_HEIGHT = urlPillMinHeightDp(URL_PILL_LINE_HEIGHT_SP, URL_PILL_PADDING_V.value).dp

/** 药丸内的站点图标 16dp、图标与文字之间 6dp（设计约定，见 [UrlPill] 的说明）。 */
private val URL_PILL_ICON = 16.dp
private val URL_PILL_ICON_GAP = 6.dp

// ---------------------------------------------------------------------------------------------
// 引用来源
// ---------------------------------------------------------------------------------------------

/**
 * 「引用 N」的文案（本项目自写）。
 *
 * N 是**本条消息涉及的来源条数**（跨轮去重后的全量），不是「当前这一轮搜到几条」：
 * 一次回答可以搜好几轮、正文角标从 1 连到 N，点开就要能看到 N 条。
 */
internal fun citationEntryLabel(count: Int): String = "引用 $count"

/** 「引用 N」胶囊的高度下限：与网址药丸同一档 28dp（一排控件不参差）。 */
private val CITATION_ENTRY_MIN_HEIGHT = urlPillMinHeightDp(URL_PILL_LINE_HEIGHT_SP, URL_PILL_PADDING_V.value).dp

/** 圆角 12dp、左右内边距 12dp：都沿用网址药丸那一套（不新造一种按钮视觉）。 */
private val CITATION_ENTRY_RADIUS = 12.dp
private val CITATION_ENTRY_PADDING_H = 12.dp

/**
 * 正文下方的「引用 N」入口：一颗小胶囊，点开是这条回答的全部来源。
 *
 * 位置与顺序：紧跟在正文最后一块之后、错误提示与操作栏之前（由 `ChatUnit.Citation` 在单元表里的
 * 位置决定）。「引用 N」是来源**入口**，点开可以查看这条回答引用的全部来源。
 *
 * 点开的抽屉复用 [SearchResultSheet]（搜索结果那一套：序号徽标 + 站点图标 + 标题 + 摘要），
 * 列表头为「搜索结果」，不另起一套视觉。
 *
 * 手势两条，与网址药丸同一套：点按弹抽屉（行为不变）；长按弹**这条消息**的菜单，
 * 走 [LocalMessageMenu]（按下点先抄在 [trackPress] 里，再换成根视图坐标递给消息层，
 * 见 [rootPressOf]）。这一项在列表里是独立的一项，消息层由调用方用 [MessagePressArea] 包起来。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CitationEntryRow(sources: List<CitationSource>) {
    var sheetOpen by remember { mutableStateOf(false) }
    val entries = remember(sources) { citationSheetEntries(sources) }
    val menu = LocalMessageMenu.current
    val origin = remember { mutableStateOf<Offset?>(null) }
    val pressAt = remember { mutableStateOf(Offset.Zero) }
    // 没有来源就没有这一行（调用方已经按这个判据决定生不生成单元，这里再兜一层）
    if (entries.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp)) {
        Row(
            Modifier
                .onGloballyPositioned { origin.value = it.localToRoot(Offset.Zero) }
                .trackPress(pressAt)
                .heightIn(min = CITATION_ENTRY_MIN_HEIGHT)
                .clip(RoundedCornerShape(CITATION_ENTRY_RADIUS))
                .background(Palette.inputContainer)
                .combinedClickable(
                    onClick = { sheetOpen = true },
                    onLongClick = { rootPressOf(origin.value, pressAt.value)?.let { menu?.openAt(it) } },
                )
                .padding(horizontal = CITATION_ENTRY_PADDING_H, vertical = URL_PILL_PADDING_V),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = citationEntryLabel(sources.size),
                style = TextStyle(
                    fontSize = 15.sp,
                    lineHeight = URL_PILL_LINE_HEIGHT_SP.sp,
                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                ),
                color = Palette.textSecondary,
                maxLines = 1,
            )
        }
        if (sheetOpen) {
            SearchResultSheet(
                title = SEARCH_SHEET_TITLE,
                entries = entries,
                onDismiss = { sheetOpen = false },
            )
        }
    }
}

/**
 * 错误提示行：一句中文说明 + 原文细节（拼在文末），排在正文之后、操作栏之前。
 * 用错误色而不是正文色：这条回复没有正常完成，用户需要一眼看到而不是当正文读。
 */
@Composable
internal fun ErrorUnit(text: String) {
    Text(
        text = text,
        style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp),
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
}

/**
 * 等待首个流内容的占位（思考开 / 关统一）：回答区左侧三个脉冲圆点，没有文字。
 *
 * 观感照开源实现的等待点：行高 34dp、三个直径 6dp 的圆点、间距 6dp、
 * 0.9 秒一个周期线性循环、依次延迟 0.1 秒，透明度 0.3 ↔ 1；颜色用现有三级文字色 [Palette.textTertiary]。
 * 一个 [rememberInfiniteTransition] 驱动一个 0..1 的相位，每个点按 [waitingDotAlpha] 取自己的透明度
 * （在 graphicsLayer 里读相位，只重绘不重组）。
 *
 * 它只在 `ChatUnit.Pending` 时出现；第一份内容（思考 / 工具 / 正文）写进 `_live` 的同一次更新里
 * 单元表换成 Think / Search / 正文块，不经过空白帧。停止 / 失败 / 切会话由 ViewModel 清 `_live`，这里随之卸载。
 */
@Composable
internal fun PendingReplyDots() {
    val transition = rememberInfiniteTransition(label = "pendingReplyDots")
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = WAITING_DOTS_PERIOD_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pendingReplyDotsPhase",
    )
    val dotColor = Palette.textTertiary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(WAITING_DOTS_ROW_HEIGHT),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WAITING_DOTS_GAP),
    ) {
        repeat(WAITING_DOTS_COUNT) { index ->
            Box(
                Modifier
                    .size(WAITING_DOTS_SIZE)
                    .graphicsLayer { alpha = waitingDotAlpha(phase.value, index) }
                    .background(dotColor, CircleShape),
            )
        }
    }
}

/** 三点占位的几何与节奏：与开源实现的等待点一致（6dp 点、6dp 间距、34dp 行高、0.9s 循环、0.1s 依次延迟）。 */
private val WAITING_DOTS_SIZE = 6.dp
private val WAITING_DOTS_GAP = 6.dp
private val WAITING_DOTS_ROW_HEIGHT = 34.dp
private const val WAITING_DOTS_COUNT = 3
private const val WAITING_DOTS_PERIOD_MS = 900
private const val WAITING_DOT_STAGGER_FRACTION = 0.1f / 0.9f
internal const val WAITING_DOT_MIN_ALPHA = 0.3f

/**
 * 三点中第 [index] 个点在相位 [phase]（0..1，一个周期）时的透明度。
 *
 * 每个点按 0.1s（周期的 1/9）依次错开；单点曲线：0 → 1 线性升到周期 1/3，保持到 2/3，再线性降回 0.3。
 * 抽成纯函数是为了能单测「范围不越界、周期首尾相接、三点确实错开」。
 */
internal fun waitingDotAlpha(phase: Float, index: Int): Float {
    val shifted = ((phase - index * WAITING_DOT_STAGGER_FRACTION) % 1f + 1f) % 1f
    val third = 1f / 3f
    val span = 1f - WAITING_DOT_MIN_ALPHA
    return when {
        shifted < third -> WAITING_DOT_MIN_ALPHA + span * (shifted / third)
        shifted < 2f * third -> 1f
        else -> 1f - span * ((shifted - 2f * third) / third)
    }
}

/**
 * 思考区三态（设计约定）：
 *  - 思考中：「正在思考」；
 *  - 正文开始：收成「已思考（用时 N 秒）」，N 取服务端给的秒数；
 *    多段思考时按组内所有思考片段的 elapsed_secs 求和，且至少算 1 秒（设计约定）；
 *  - 「已停止」态这里不实现，理由见 thinkTitleText。
 *
 * 标题行排版（设计约定）：文字 `typography.bodyMedium.copy(fontSize = 17.sp,
 * lineHeight = 26.sp, fontWeight = 400)`，次要色。箭头**紧跟文字**、不顶到屏幕右边：
 * 扣掉 20dp 图标自身的留白，与文字约留 8dp 间距，行尾留空。
 *
 * 箭头形状分两态（设计约定）：
 *  - 思考中/预览态：**上下双箭头**（`Icons.Outlined.UnfoldMore`）；
 *  - 已完成：单个右箭头（`Icons.AutoMirrored.Outlined.KeyboardArrowRight`），展开时 `animateFloatAsState`
 *    转 +90° 朝下，无障碍文案取「展开/折叠」。
 *
 * 内容排版用 15sp/24，比正文小两号（设计约定）。整组内容左侧只有**一条**竖线：
 * `drawLine(线心 x = 8dp, y = 3dp → y = 高−3dp, 1dp 粗, 圆头)`，深色 #474849 / 浅色 #E5E5E5
 * （设计约定），由 [ThinkSlotColumn] 画在整组内容底下，从上往下贯穿所有行，只在工具行处断开；
 * 正文文字左缩进 24dp（设计约定），工具行不缩进。
 *
 * 每个思考段的正文首行左侧有一个**分步点**（半径 3dp）：段首那一段线用页面底色挖掉，点落在挖口里。
 * 一个思考片段一个点。多步思考（搜一次 → 接着想）在同一个回答里是多个片段，
 * 所以这里按 [ThinkSlot] 逐行渲染，段首各一个点；组内相邻两行统一留 [THINK_ITEM_GAP]。
 *
 * 展开/折叠带动画：高度用 expandVertically / shrinkVertically，
 * 弹簧刚度 1400；透明度进入用 fadeIn 刚度 1600、退出用 fadeOut 刚度 3800（设计约定）。
 *
 * 搜索行 / 浏览行排在**分组内部**、而且与思考段落按 content_block 顺序交错（[ThinkSlot]）：
 * THINK 与 TOOL_SEARCH / TOOL_OPEN 同属一个分组、按片段顺序渲染，
 * 分组折叠时一起隐藏——这就是为什么搜索提示不是常显的独立一行（设计约定）。
 *
 * 为什么展开状态由列表那一层持有：长按菜单（[MessagePressArea]）要按「此刻展开没有」决定
 * 菜单「复制 / 选择文本」走思考内容还是回答正文，而折叠点击又住在这一块的标题行里；
 * 状态提到单元层，两处读同一份（流式中始终展开、结束后按用户点击，口径不变）。
 *
 * 选择态：**只有展开时、且本次选择目标是思考栏**，才把展开的内容包进 [InPlaceSelectable]，
 * 多段思考文字在同一个选择容器里可以连续选；折叠态不可选。
 * 选思考栏期间内容强制保持展开（流式结束了也不收），选择态里点标题不改折叠。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ThinkingBlock(
    slots: List<ThinkSlot>,
    seconds: Int?,
    streaming: Boolean,
    /** 此刻是不是展开态（流式中、用户点开、或正在选思考栏时恒为 true）。 */
    expanded: Boolean,
    /** 用户是否手动点开过：决定流式预览框（false）还是完整内容（true），沿用旧口径。 */
    opened: Boolean,
    onToggle: () -> Unit,
    messageId: String,
    /** 这一项在消息里的稳定 key（`消息id#think`）：选思考栏时由它认领合成长按。 */
    unitKey: String,
    /** 各段思考正文的布局锚点：菜单点「选择文本」后按落点反推兜底文字点。 */
    anchors: ThinkSeedAnchors? = null,
) {
    val selection = LocalTextSelection.current
    val inPlace = selection.inPlace
    // 选的是这条消息的思考栏（不是回答正文）：只有这时才把思考内容包进选择容器
    val selectingThink = inPlace?.messageId == messageId && inPlace.target == InPlaceTarget.Think
    // 本条消息正处在原地选择态（正文或思考）：选择态里点标题不改折叠——
    // 思考选择要求内容始终展开；正文选择时收起思考会让列表项高度突变、选区跟着漂。
    val selectingThisMessage = inPlace?.messageId == messageId
    // 进入思考选择态之后，从流式跑到结束也不许把内容收掉（否则选择容器连同选区一起没了）
    val shown = expanded || selectingThink
    // 展开的思考内容在选择态里按段补回换行（系统把多个 Text 节点拼在一起时不带分隔符）
    val baseClipboard = LocalClipboardManager.current
    val copyFixer = remember { CrossBlockCopyFixer() }
    val pieces = remember(slots, streaming) { thinkSelectablePieces(slots, streaming) }
    SideEffect { copyFixer.blocks = pieces }
    val thinkClipboard = remember(baseClipboard, copyFixer) { CrossBlockClipboard(baseClipboard, copyFixer) }
    val seedKeys = remember(unitKey) { setOf(unitKey) }

    Column(Modifier.fillMaxWidth().padding(bottom = THINK_BLOCK_BOTTOM)) {
        Row(
            Modifier
                .fillMaxWidth()
                // 长按归消息菜单（消息层那一级在初始传递里接）。这里补一个空的长按分支：
                // 长按成立后抬手就不再退化成一次点击，否则「长按弹菜单」会顺手把思考折叠掉。
                .combinedClickable(onClick = { if (!selectingThisMessage) onToggle() }, onLongClick = {})
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = thinkTitleText(streaming, seconds),
                style = TextStyle(fontSize = 17.sp, lineHeight = 26.sp),
                color = Palette.textSecondary,
            )
            Spacer(Modifier.width(8.dp))
            ThinkFoldIcon(streaming = streaming, expanded = shown)
        }
        AnimatedVisibility(
            visible = shown,
            enter = expandVertically(animationSpec = ThinkExpand) + fadeIn(animationSpec = ThinkFadeIn),
            exit = shrinkVertically(animationSpec = ThinkExpand) + fadeOut(animationSpec = ThinkFadeOut),
        ) {
            if (selectingThink) {
                InPlaceSelectable(
                    state = selection,
                    unitKey = unitKey,
                    seedKeys = seedKeys,
                    clipboardOverride = thinkClipboard,
                ) {
                    ThinkingBody(slots, full = opened, streaming = streaming, anchors = anchors)
                }
            } else {
                ThinkingBody(slots, full = opened, streaming = streaming, anchors = anchors)
            }
        }
    }
}

/** 高度展开/收起：spring(刚度 1400)。透明度：进入 1600、退出 3800（设计约定）。 */
private val ThinkExpand = spring<IntSize>(stiffness = 1400f)
private val ThinkFadeIn = spring<Float>(stiffness = 1600f)
private val ThinkFadeOut = spring<Float>(stiffness = 3800f)

/**
 * 整组思考与下一个块之间的间隙：只挂在 `ThinkingBlock` 外层 Column 的 `padding(bottom = …)` 上。
 *
 * 组内任意相邻两行（思考段↔思考段、思考段↔工具行、工具行↔工具行）之间的间距一律用
 * [THINK_ITEM_GAP]；两个值各管一层，不要混用。
 */
private val THINK_BLOCK_BOTTOM = 12.dp

/**
 * 组内任意相邻两行的间距 14dp——思考段之间、思考段与工具行之间、工具行之间都用这一个值。
 *
 * 与设计约定的分组间隔同值（每项之间留 14dp 的空隙）。
 */
private val THINK_ITEM_GAP = 14.dp

/** 正文左缩进 24dp——正文文字距片段左边缘 24dp（设计约定）。工具行不缩进，图标从 x = 0 起。 */
private val THINK_INDENT = 24.dp

/**
 * 竖线（设计约定）：在思考内容列的祖先层画一整条。
 *
 * 画法：`drawLine(颜色 = thinkRule, start = (8dp, 3dp), end = (8dp, height − 3dp), strokeWidth = 1dp,
 * cap = Round)`——线心在 **x = 8dp**，两端各留 3dp，1dp 粗、圆头。颜色深色 #474849 / 浅色 #E5E5E5。
 *
 * 我们取 [Palette.thinkRule]（浅色 #E5E5E5 / 深色 #474849），几何完全按上面的规格。
 */
private val THINK_RULE_CENTER = 8.dp
private val THINK_RULE_WIDTH = 1.dp
private val THINK_RULE_END_INSET = 3.dp

/**
 * 分步点（设计约定）：思考片段首行左侧画一个半径 3dp 的实心圆。
 *
 * 三个定值：
 *  - 圆点半径 3dp，直径 6dp；
 *  - 圆心纵向 12dp——正好是思考正文首行行高 24sp 的一半，
 *    也就是「点压在第一行的垂直中线上」；
 *  - 圆心横向离片段左边缘 8dp（RTL 镜像成 width−8dp）——与上面那条竖线的线心重合，
 *    点是**骑在线上**的。
 *
 * 那个 16dp×24dp 的底色块（画成页面底色）是**把首行那一段竖线盖掉**的：线从整组上方穿下来，
 * 段首这一行让给点，所以点周围看不到线；同一组的其余行与行间空隙里线连着。
 * 16dp 这个宽度同时也是工具行遮线块的宽度——两处挖的是同一条线。
 */
private val THINK_DOT_RADIUS = 3.dp
private val THINK_DOT_CENTER_Y = 12.dp
private val THINK_DOT_MASK_WIDTH = 16.dp
private val THINK_DOT_MASK_HEIGHT = 24.dp

/**
 * 分步点颜色：深色 #8E9094 / 浅色 #A2A4A6（设计约定）。
 *
 * 为什么不直接用 `Palette.textTertiary`：深色那一档主题里是 #ADB2B8，比这两个值亮一格；
 * 这里按分步点的设计色值取，等主题统一后再删这两个常量。
 */
private val ThinkDotDark = Color(0xFF8E9094)
private val ThinkDotLight = Color(0xFFA2A4A6)

@Composable
private fun ThinkFoldIcon(streaming: Boolean, expanded: Boolean) {
    if (streaming) {
        // 思考中：上下双箭头，不旋转
        Icon(
            imageVector = Icons.Outlined.UnfoldMore,
            contentDescription = null,
            tint = Palette.textSecondary,
            modifier = Modifier.size(20.dp),
        )
    } else {
        // 0° = 折叠（朝右），90° = 展开（朝下）；用同一颗右箭头旋转，不换图标
        val angle by animateFloatAsState(if (expanded) 90f else 0f, label = "thinkFold")
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = if (expanded) "折叠" else "展开",
            tint = Palette.textSecondary,
            modifier = Modifier
                .size(20.dp)
                .rotate(angle),
        )
    }
}

/**
 * 思考正文：整组一条竖线 + 每段段首一个分步点 + 缩进后的 markdown 小字。
 *
 * 一组思考在界面上是一叠「行」：一段思考（[ThinkSlot.Text]）或一行工具提示
 * （[ThinkSlot.Search] / [ThinkSlot.Browse]）。竖线属于**整组**、不属于某一行，绘制次序如下：
 * 1. 整组竖线在 [ThinkSlotColumn] 的祖先层画（线心 x = 8dp、1dp 粗、圆头，3dp → 高度−3dp，见 THINK_RULE_*），
 *    垫在所有子内容之下；
 * 2. 每个思考段在自己的图层里画「16dp×24dp 底色块 + 半径 3dp 的分步点」，圆心 (8dp, 12dp)：
 *    底色块把段首那一段线挖掉（见 THINK_DOT_* 的说明）；
 * 3. 工具行在自己的图层里画 16dp×(行高+6dp) 底色块，把整行的线挖断。
 *
 * 于是肉眼看到的是：一条线从上往下贯穿所有思考段、穿过行与行之间的空隙，**只在工具行处断开**；
 * 一段一个点、点周围无线。相邻两行之间统一留 [THINK_ITEM_GAP]。
 *
 * 颜色：点 = 深色 #8E9094 / 浅色 #A2A4A6（见 [ThinkDotDark] / [ThinkDotLight]），
 * 盖色 = 页面底色 [Palette.bg]，线 = 深色 #474849 / 浅色 #E5E5E5（与 [Palette.thinkRule] 同值）。
 *
 * 竖线用 `drawBehind` 画、高度取 `size.height`：不用 `fillMaxHeight` + 内联测量，是因为正文在流式
 * 期间外面包了一层 `verticalScroll`，内联测量对它不友好。
 */
@Composable
private fun ThinkingBody(
    slots: List<ThinkSlot>,
    full: Boolean,
    streaming: Boolean,
    anchors: ThinkSeedAnchors? = null,
) {
    // 流式预览框的高度：5 × 字号 + 10dp（设计约定），15sp 字号下约 85dp。
    // 不写死 85dp：用当前密度把字号换成 dp 再乘，系统字体放大时框跟着长，否则大字体会被裁掉。
    val previewMaxHeight = with(LocalDensity.current) {
        ThinkPreviewFontSize.toDp() * THINK_PREVIEW_LINES + THINK_PREVIEW_EXTRA
    }
    Column(Modifier.fillMaxWidth()) {
        if (full) {
            ThinkSlotColumn(slots, streaming, anchors)
        } else {
            // 流式中收着看：不限高就会把正文顶出屏幕
            val scroll = rememberScrollState()
            LaunchedEffect(slots) { scroll.scrollTo(scroll.maxValue) }
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = previewMaxHeight)
                    .verticalScroll(scroll),
            ) {
                ThinkSlotColumn(slots, streaming, anchors)
            }
        }
    }
}

/** 预览框的字号：与思考正文同档 15sp；框高 = 5 × 字号 + 10dp（设计约定）。 */
private val ThinkPreviewFontSize = 15.sp
private const val THINK_PREVIEW_LINES = 5
private val THINK_PREVIEW_EXTRA = 10.dp

/**
 * 一行一行地画（思考段落与搜索/浏览行混排，顺序由 [thinkSlots] 定）。
 *
 * 行间距与整组竖线都只在这一层做：
 *  - 除第一行外，每一行统一加 [THINK_ITEM_GAP] 上间距——思考段与工具行同一个值；
 *  - `drawBehind` 在子内容之下画一条竖线，高度取整列的 `size.height`，所以线会穿过思考段、
 *    穿过行与行之间的空隙，只在工具行处被它自己的底色块断开。
 */
@Composable
private fun ThinkSlotColumn(
    slots: List<ThinkSlot>,
    streaming: Boolean,
    anchors: ThinkSeedAnchors? = null,
) {
    val textTotal = slots.count { it is ThinkSlot.Text }
    // 颜色在组合期读出来再进 draw lambda：Palette 是快照状态，读在哪一层决定失效范围
    val ruleColor = Palette.thinkRule
    // 离开组合（折叠 / 换整项）时把布局锚点清掉：留着旧坐标会让兜底重试按到已经不在屏上的地方
    DisposableEffect(anchors) { onDispose { anchors?.clear() } }
    // 只有最后一段思考还在长（前面几段已经完成，硬走淡入会让它们每帧重算透明度）
    var textAt = -1
    Column(
        Modifier
            .fillMaxWidth()
            // 整组只有这一条线（设计约定）：父层 drawBehind 垫在所有子内容之下
            .drawBehind {
                val centerX = THINK_RULE_CENTER.toPx()
                val inset = THINK_RULE_END_INSET.toPx()
                drawLine(
                    color = ruleColor,
                    start = Offset(centerX, inset),
                    end = Offset(centerX, size.height - inset),
                    strokeWidth = THINK_RULE_WIDTH.toPx(),
                    cap = StrokeCap.Round,
                )
            },
    ) {
        slots.forEachIndexed { index, slot ->
            // 同一组里任意相邻两行都是这一个间距
            val gap = if (index == 0) 0.dp else THINK_ITEM_GAP
            when (slot) {
                is ThinkSlot.Text -> {
                    textAt++
                    ThinkSegmentText(
                        text = slot.segment.text,
                        topGap = gap,
                        live = thinkTextLive(streaming, textAt, textTotal),
                        slotIndex = index,
                        anchors = anchors,
                    )
                }
                // 工具行不是可选文字：在选择容器里也要把「找到 / 浏览了」这些系统提示排除掉
                is ThinkSlot.Search -> ThinkToolRow(gap) { DisableSelection { SearchRow(slot.round) } }
                is ThinkSlot.Browse -> ThinkToolRow(gap) { DisableSelection { BrowseRow(slot.round) } }
            }
        }
    }
}

/**
 * 一行工具提示（搜索 / 浏览）的外壳：上间距 + 遮线块。
 *
 * 图标从 x = 0 起、不做 24dp 缩进（设计约定只针对思考正文）。
 * 遮线块用页面底色画一个「x 0→16dp、y −3dp→高+3dp」的矩形，把整组的线在这一行挖断——
 * 线在工具行「断开」就是这么画出来的，没有别的断口。挖口画在本行自己的图层里，
 * 所以它盖得住父层那条线。
 */
@Composable
private fun ThinkToolRow(topGap: Dp, content: @Composable () -> Unit) {
    val maskColor = Palette.bg
    Box(
        Modifier
            .padding(top = topGap)
            .drawBehind {
                val inset = THINK_RULE_END_INSET.toPx()
                drawRect(
                    color = maskColor,
                    topLeft = Offset(0f, -inset),
                    size = Size(THINK_DOT_MASK_WIDTH.toPx(), size.height + inset * 2),
                )
            },
    ) {
        content()
    }
}

/**
 * 一段思考正文：段首分步点 + 缩进 24dp 的文字。
 *
 * 竖线不归本段画（整组一条，见 [ThinkSlotColumn]）；本段只在首行画「16dp×24dp 底色块 +
 * 半径 3dp 的分步点」，把父层那条线让给点。
 *
 * 正文走**与正文块同一条流式管线**（[mdLiveParagraph]）：逐字淡入是时间轴 alpha 渐变
 * （300ms、`CubicBezier(0,0,0.2,1)`、从 0.35 的可见灰升到满亮、上一段淡入进度<1/3 时并段），已完成段落不重算样式。
 * 区别只在样式：思考用小两号的 [MdStyles.small] + 次要色（设计约定）。
 *
 * 不做块级解析（标题/代码块/表格）：思考内容按段显示为小字，
 * 真按块渲染反而会把竖线与点挤乱；行内语法（粗体/行内代码/链接）照常生效。
 */
@Composable
private fun ThinkSegmentText(
    text: String,
    topGap: Dp,
    live: Boolean,
    slotIndex: Int = -1,
    anchors: ThinkSeedAnchors? = null,
) {
    // 颜色在组合期读出来再进 draw lambda：Palette 是快照状态，读在哪一层决定失效范围
    val maskColor = Palette.bg
    val dotColor = if (Palette.isDark) ThinkDotDark else ThinkDotLight
    val onOpenLink = localLinkOpener()
    val annotated = if (live) {
        // 底色传次要色：思考里正在淡入的字与周围同色，只是透明度在涨
        mdLiveParagraph(text, live = true, baseColor = Palette.textSecondary)
    } else {
        // Palette.current 进 key：切深浅色后链接色要跟着换，否则缓存里留着旧主题的颜色
        remember(text, Palette.current) { mdInline(text) }
    }
    LinkText(
        text = annotated,
        onOpenLink = onOpenLink,
        style = MdStyles.small,
        color = Palette.textSecondary,
        modifier = Modifier
            // 布局锚点挂在最外层（含这段自己的上间距）：兜底重试据此反推文字区里的点。
            // 普通容器原地更新，不是快照状态，不会引起重组。
            .onGloballyPositioned { coords ->
                if (anchors != null && slotIndex >= 0) {
                    anchors.put(slotIndex, ThinkTextAnchor(coords, topGap.value))
                }
            }
            .fillMaxWidth()
            // 行间距由 [ThinkSlotColumn] 统一给，本段不再自己加
            .padding(top = topGap)
            .drawBehind {
                val centerX = THINK_RULE_CENTER.toPx()
                // 段首那一段线让给点：用页面底色块盖住（设计约定）
                drawRect(
                    color = maskColor,
                    topLeft = Offset(0f, 0f),
                    size = Size(THINK_DOT_MASK_WIDTH.toPx(), THINK_DOT_MASK_HEIGHT.toPx()),
                )
                drawCircle(
                    color = dotColor,
                    radius = THINK_DOT_RADIUS.toPx(),
                    center = Offset(centerX, THINK_DOT_CENTER_Y.toPx()),
                )
            }
            .padding(start = THINK_INDENT),
    )
}

/**
 * 思考标题文案，前两态与规格一致（「正在思考」/「已思考（用时 N 秒）」）。
 *
 * 「已停止」态（组已经结束、消息已不在流式中）不按这个判：本应用没有服务端下发的 elapsed_secs，
 * 「秒数为空」既可能是被停止，也可能是历史消息/导入数据没带秒数，一律显示「已停止」会把老对话全标错。
 * 这类情况退回「已思考」。
 */
private fun thinkTitleText(streaming: Boolean, seconds: Int?): String = when {
    streaming -> "正在思考"
    seconds != null -> "已思考（用时 $seconds 秒）"
    else -> "已思考"
}

/**
 * 单块渲染（供列表逐块使用）：增长时只重测这一块。
 *
 * 长按菜单不在这里：它挂在整条消息那一层（[MessagePressArea]），块与块之间的竖直留白
 * 因此也能长按出菜单。这一块只做两件事——把正文交出去渲染、把原子块的矩形报给消息层
 * （[AtomicBlockRects]），让消息层认出「这一下压在原子块上，别抢」。
 *
 * @param unitKey 这一块在列表里的稳定 key（`ChatUnit.Block.key` = `消息id#b序号`）。
 *   原子选中靠它认「选的是哪一块」：不能拿 [block] 实例当标识——流式期间列表每帧重建单元，
 *   `MdBlock` 每帧都是新实例，用实例比较会让选中态每帧丢一次。
 * @param messageId 这一块属于哪条消息：原地选择要按消息 id 判断「这块是不是正在选的那一条」。
 * @param rects 消息层那张「原子块在根视图里占哪」的表：原子块每次布局往里报一次。
 * @param citations 本条消息的来源表：正文里的 `[citation:N]` 换成上标数字 + 可点来源
 *   （序号 → 来源的唯一映射见 [citationSourcesOf]）。空表＝角标整段不画。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BlockView(
    block: MdBlock,
    first: Boolean,
    live: Boolean,
    unitKey: String,
    messageId: String,
    rects: AtomicBlockRects,
    citations: List<CitationSource> = emptyList(),
    /**
     * 这一块外框的布局坐标，每次布局报一次。列表靠它把进入选择态前的滚动锚点补回来
     * （合并正文块会改列表项结构）；存坐标对象而不是某一帧的数值，滚动后读到的才是当前位置。
     */
    onLaid: ((String, LayoutCoordinates) -> Unit)? = null,
) {
    // 「选择文本」是原地选择（selection/ 那一套）：这条消息的**回答正文**被选中时，本块正文交给系统选区
    val selection = LocalTextSelection.current
    val selecting = selection.inPlace?.let { it.messageId == messageId && it.target == InPlaceTarget.Body } == true
    // 原子块（代码 / 图片 / 公式）的长按归 selection/ 的原子选中：消息层靠消息级那张矩形表让开它。
    // 判据与 [BlockContent] 里的 wrapper 同一个函数，不会两处漂移。
    val atomic = atomicPayloadOf(block, unitKey) != null
    BlockFrame(
        atomic = atomic,
        first = first,
        messageId = messageId,
        unitKey = unitKey,
        rects = rects,
        onLaid = onLaid,
    ) {
        if (selecting) {
            InPlaceSelectable(selection, unitKey) {
                // 选择态里代码 / 图片 / 公式不再走原子选中：它那套长按会和系统拖选抢同一个手势，
                // 而这一段正是用户想逐字选的地方。整块复制的入口在菜单里（退出选择态后照旧）。
                // `first || atomic`：原子块的段距上面那一层已经给过，块内不能再给一次
                BlockContent(block, first || atomic, live, unitKey, atomicEnabled = false, citations = citations)
            }
        } else {
            BlockContent(block, first || atomic, live, unitKey, atomicEnabled = true, citations = citations)
        }
    }
}

/**
 * 一个正文块的公共外框：段距、原子块矩形登记与块内本体。
 *
 * 原子块的段距留在这一层外面：原子块自己的长按区要正好是**块本身**。
 * 段距算在里面的话，块上方那 16dp 会同时属于「原子块」（整块选中）与「消息层」（菜单），
 * 一处留白两条路，按下去响哪一个就说不清了。
 * [onLaid] 挂在段距外面的最外层节点上，给的是这一块（含段距）在根视图里的位置。
 */
@Composable
private fun BlockFrame(
    atomic: Boolean,
    first: Boolean,
    messageId: String,
    unitKey: String,
    rects: AtomicBlockRects,
    onLaid: ((String, LayoutCoordinates) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (atomic) {
        // 块卸载就把矩形清掉：留着的话它会被当成「屏幕上还有这个原子块」参与判定
        DisposableEffect(messageId, unitKey) { onDispose { rects.remove(messageId, unitKey) } }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .then(
                if (onLaid != null) {
                    Modifier.onGloballyPositioned { onLaid(unitKey, it) }
                } else {
                    Modifier
                },
            )
            .then(if (atomic && !first) Modifier.padding(top = 16.dp) else Modifier),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .then(
                    // 原子块每次布局都把矩形报给消息层：滚动、换字号、块内容变长都会重新报一次
                    if (atomic) {
                        Modifier.onGloballyPositioned {
                            rects.put(messageId, unitKey, it.boundsInRoot())
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            content()
        }
    }
}

/**
 * 原地选择态下，同一条消息连续的正文块合在一项里渲染：**一个** `SelectionContainer` 包住所有块，
 * 所以拖手柄可以连续越过段落 / 标题 / 列表 / 表格 / 代码块的边界。
 *
 * 非选择态不走这里（仍是每块一个 [BlockView]）。一条消息只有一个正文块时，选择态同样走本层，
 * 单块与多块共用同一个选择容器与跨段复制补齐规则。组内每块保留原来的 [BlockFrame]、段距与
 * 原子块矩形登记，原子块在选择态里不再套原子选中的长按外壳（`atomicEnabled = false`）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BlocksUnit(
    group: ChatUnit.Blocks,
    rects: AtomicBlockRects,
    onBlockLaid: ((String, LayoutCoordinates) -> Unit)? = null,
) {
    val selection = LocalTextSelection.current
    // 这一组认领属于这条消息的按下单元：组内任一块的 key，或这条消息的用户气泡键
    val seedKeys = remember(group.blocks) {
        buildSet {
            group.blocks.forEach { add(it.key) }
            add(userSelectableUnitKey(group.m.id))
        }
    }
    val baseClipboard = LocalClipboardManager.current
    // 代码块当前画出来的文字（折叠/展开会变），由 CodeBlockView 回报，用来重建可选文字
    val codeTexts = remember { mutableStateMapOf<String, String>() }
    val copyFixer = remember { CrossBlockCopyFixer() }
    val blockPieces = group.blocks.map { item ->
        selectablePiecesOf(item.block, item.citations, item.live, codeTexts[item.key])
    }
    SideEffect { copyFixer.blocks = blockPieces }
    val clipboard = remember(baseClipboard, copyFixer) { CrossBlockClipboard(baseClipboard, copyFixer) }
    CompositionLocalProvider(LocalCodeDisplayTexts provides codeTexts) {
        InPlaceSelectable(
            state = selection,
            unitKey = group.key,
            seedKeys = seedKeys,
            clipboardOverride = clipboard,
        ) {
            Column(Modifier.fillMaxWidth()) {
                group.blocks.forEach { item ->
                    val atomic = atomicPayloadOf(item.block, item.key) != null
                    BlockFrame(
                        atomic = atomic,
                        first = item.first,
                        messageId = item.m.id,
                        unitKey = item.key,
                        rects = rects,
                        onLaid = onBlockLaid,
                    ) {
                        BlockContent(
                            block = item.block,
                            first = item.first || atomic,
                            live = item.live,
                            unitKey = item.key,
                            atomicEnabled = false,
                            citations = item.citations,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 兜底重试按在哪：把一块的布局坐标换算成「块内文字点」（根视图坐标）。
 *
 * 内边距与行高由 [metrics] 给出（见 [seedMetricsOf] 与 [USER_BUBBLE_SEED_METRICS]），
 * 算不出可靠点位的块传 null，那时不重试、只留日志——按不准的比不按更糟：会在屏幕上乱选一处。
 */
private fun seedFallbackOf(
    metrics: SeedTextMetrics?,
    laid: LayoutCoordinates,
    density: Float,
    fontScale: Float,
): Offset? {
    if (metrics == null) return null
    val topLeft = laid.localToRoot(Offset.Zero)
    val size = Size(laid.size.width.toFloat(), laid.size.height.toFloat())
    return seedFallbackPoint(Rect(topLeft, size), metrics, density, fontScale)
}

/**
 * 各类块里「文字区」相对块左上角的位置。
 *
 * 数值来源都在 [BlockContentInner] 同一段排版里：段距 16dp、标题上方 32dp、单元格 16/10dp、
 * 代码块头部（6dp + 24sp 行 + 6dp）与发丝线之后正文再让 12dp。
 *
 * 给消息层用（[MessagePressArea] 的兜底重试点）：两处必须同源，所以在文件内可见即可。
 */
internal fun seedMetricsOf(block: MdBlock, first: Boolean): SeedTextMetrics? {
    val indent = if (first) 0f else 16f
    return when (block) {
        is MdBlock.Heading -> SeedTextMetrics(
            insetLeftDp = 0f,
            // 标题上方留 32dp：比正文段距大一倍，首块不留
            insetTopDp = if (first) 0f else 32f,
            lineHeightSp = when (block.level) {
                1 -> MdStyles.h1.lineHeight.value
                2 -> MdStyles.h2.lineHeight.value
                3 -> MdStyles.h3.lineHeight.value
                else -> MdStyles.h4.lineHeight.value
            },
        )

        is MdBlock.Paragraph -> SeedTextMetrics(0f, indent, MdStyles.base.lineHeight.value)
        is MdBlock.Quote -> SeedTextMetrics(0f, indent, MdStyles.base.lineHeight.value)
        // 列表项：前面是「•」/「1.」再空 8dp，文字从 24dp 左右开始
        is MdBlock.Bullet, is MdBlock.Ordered -> SeedTextMetrics(24f, indent, MdStyles.base.lineHeight.value)
        // 表格：落点取表头那一行（格内左 16dp、上 10dp），不会落进行与行之间那 1dp 缝隙
        is MdBlock.Table -> SeedTextMetrics(16f, indent + 10f, MdStyles.tableHead.lineHeight.value)
        // 代码块：头部那一行与发丝线之后，代码正文左 12dp、上 12dp
        is MdBlock.Code -> SeedTextMetrics(
            insetLeftDp = 12f,
            insetTopDp = indent + SEED_CODE_HEADER_DP + 12f,
            lineHeightSp = MdStyles.codeBlock.lineHeight.value,
        )
        // 独立公式：文字居中排，横向取块中线（居中的行一定覆盖中线）
        is MdBlock.Math -> if (block.latex.isBlank()) {
            null
        } else {
            SeedTextMetrics(0f, indent + 12f, MdStyles.codeBlock.lineHeight.value, alignCenter = true)
        }
        // 图片里没有字、分割线整块没字：算不出可靠点位
        is MdBlock.Image, is MdBlock.Divider -> null
    }
}

/** 代码块头部那一行的高度（dp）：上下各 6dp 内边距 + 一行 24sp 的语言标签。 */
private const val SEED_CODE_HEADER_DP = 36f

/**
 * 单块入口：原子块（代码 / 图片 / 公式）套一层「整块选中」的外壳，其余直接画。
 *
 * 接线只放在这一处：`ChatUnitViews.kt` 里就多出这个 wrapper，
 * 里面那两百行 `when (block)` 一个字都不用动——三条并行分支合并时冲突面最小。
 *
 * @param atomicEnabled false = 这一块此刻不要原子选中的长按外壳（原地选择态里用）。
 */
@Composable
private fun BlockContent(
    block: MdBlock,
    first: Boolean,
    live: Boolean,
    unitKey: String,
    atomicEnabled: Boolean,
    citations: List<CitationSource> = emptyList(),
) {
    val payload = remember(block, unitKey) { atomicPayloadOf(block, unitKey) }
    if (payload != null && atomicEnabled) {
        AtomicBlockSelection(payload) { BlockContentInner(block, first, live, unitKey, citations) }
    } else {
        BlockContentInner(block, first, live, unitKey, citations)
    }
}

/** 单块的排版本体：只管像素，不掺手势与选区。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BlockContentInner(
    block: MdBlock,
    first: Boolean,
    live: Boolean,
    unitKey: String,
    citations: List<CitationSource> = emptyList(),
) {
    // 块与块之间 16dp 由「后一块自己带上边距」实现，首块不留白
    val top = if (first) 0.dp else 16.dp
    // 链接点击统一走系统浏览器（Intent.ACTION_VIEW）
    val onOpenLink = localLinkOpener()
    when (block) {
        is MdBlock.Heading -> LinkText(
            text = mdInline(block.text, citations),
            onOpenLink = onOpenLink,
            style = when (block.level) {
                1 -> MdStyles.h1
                2 -> MdStyles.h2
                3 -> MdStyles.h3
                else -> MdStyles.h4
            },
            color = Palette.textPrimary,
            // 标题上方留 32dp：比正文段距大一倍，读起来才有层级
            modifier = Modifier.padding(top = if (first) 0.dp else 32.dp, bottom = 16.dp),
        )

        is MdBlock.Paragraph -> {
            // 只有正在生成的那一段才走逐字淡入；其余段落按文本做 memo：
            // 流式期间每 16ms 重建一次 units，MdBlock 是不稳定类型，不 memo 就要每帧重跑一遍行内解析。
            // `Palette.current` 进 key：切深浅色后链接色要跟着换，否则缓存里的 AnnotatedString
            // 会留着旧主题的颜色（key(dark) 去掉之后这是唯一还欠的一处）。
            val annotated = if (live) {
                mdLiveParagraph(block.text, live = true, citations = citations)
            } else {
                remember(block.text, Palette.current, citations) { mdInline(block.text, citations) }
            }
            LinkText(
                text = annotated,
                onOpenLink = onOpenLink,
                style = MdStyles.base,
                color = Palette.textPrimary,
                modifier = Modifier.padding(top = top),
            )
        }

        // 独立公式：等宽 + 底色块 + 居中，界面上不会出现 `$$`
        is MdBlock.Math -> MdMathBlock(block.latex, Modifier.padding(top = top))

        // 独占一行的图片：Coil 加载，宽度填满、保持比例、8dp 圆角。
        // 图片没有可选的正文文字；加载失败占位里的 alt/地址也不进选区（跨段复制只带走正文）。
        is MdBlock.Image -> DisableSelection {
            MdImageBlock(block.alt, block.url, Modifier.padding(top = top))
        }

        is MdBlock.Code -> CodeBlockView(block, top, live, unitKey)

        is MdBlock.Bullet -> Column(Modifier.padding(top = top)) {
            block.items.forEach { item ->
                Row(Modifier.padding(bottom = 6.dp)) {
                    Text("•", style = MdStyles.base, color = Palette.textPrimary, modifier = Modifier.padding(end = 8.dp))
                    LinkText(mdInline(item, citations), onOpenLink, style = MdStyles.base, color = Palette.textPrimary)
                }
            }
        }

        is MdBlock.Ordered -> Column(Modifier.padding(top = top)) {
            block.items.forEachIndexed { n, item ->
                Row(Modifier.padding(bottom = 6.dp)) {
                    Text("${n + 1}.", style = MdStyles.base, color = Palette.textPrimary, modifier = Modifier.padding(end = 8.dp))
                    LinkText(mdInline(item, citations), onOpenLink, style = MdStyles.base, color = Palette.textPrimary)
                }
            }
        }

        is MdBlock.Quote -> LinkText(
            text = mdInline(block.text, citations),
            onOpenLink = onOpenLink,
            style = MdStyles.base,
            color = Palette.textSecondary,
            modifier = Modifier.padding(top = top),
        )

        is MdBlock.Table -> {
            // 列宽按内容分摊（[tableColumnWeights]），不按内容自然宽：
            // Row 量未加权子项时给的是「剩余宽度」，前几列一长就把最后一列挤到接近 0 宽，
            // 而 0 宽里的中文会一个汉字占一行——整行高度按字数翻番，屏幕上看到的是
            // 正文下方一大片空白，页脚被顶出视口。
            val weights = tableColumnWeights(block.header, block.rows)
            Column(Modifier.padding(top = top).fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().background(Palette.codeBlock)) {
                    block.header.forEachIndexed { i, cell ->
                        LinkText(
                            text = mdInline(cell, citations),
                            onOpenLink = onOpenLink,
                            style = MdStyles.tableHead,
                            color = Palette.textPrimary,
                            modifier = Modifier
                                .weight(weights.getOrElse(i) { 1f })
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
                block.rows.forEach { row ->
                    // 1dp 缝隙露出底色，等效表格描边
                    Row(Modifier.fillMaxWidth().padding(top = 1.dp)) {
                        row.forEachIndexed { i, cell ->
                            LinkText(
                                text = mdInline(cell, citations),
                                onOpenLink = onOpenLink,
                                style = MdStyles.table,
                                color = Palette.textPrimary,
                                modifier = Modifier
                                    .weight(weights.getOrElse(i) { 1f })
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }

        MdBlock.Divider -> Column(
            Modifier
                .padding(vertical = 32.dp)
                .fillMaxWidth()
                .background(Palette.borderL2)
                .padding(bottom = 1.dp),
        ) {}
    }
}

/** 消息操作图标：16dp、次要色、点击区 32dp。 */
@Composable
internal fun ActionIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(32.dp)) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = Palette.textSecondary,
            modifier = Modifier.size(16.dp),
        )
    }
}

/**
 * 链接点击：交给系统浏览器，走 `Intent.ACTION_VIEW`。
 *
 * 为什么用 remember 记住这个 lambda：mdInline 的结果按 (文本, 回调) 做 memo，回调每次组合都新建
 * 就会把 memo 打掉，流式期间每帧要重跑一遍行内解析。
 * 打不开的地址（畸形 URI、系统里没有可处理的应用）在这里静默咽掉——点一下没反应，好过闪退。
 */
@Composable
internal fun localLinkOpener(): (String) -> Unit {
    val context = LocalContext.current
    return remember(context) {
        { url: String ->
            val uri = runCatching { Uri.parse(url) }.getOrNull()
            if (uri != null) {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
        }
    }
}

// ---------- 重新生成入口 ----------

/**
 * 页脚的重新生成按钮：单击直接重新生成（[onRegenerate]），与长按菜单里的「重新生成」
 * 同一语义——在该回答的提问下新增一个回答版本，旧版本原样保留，新版本选中。
 *
 * 页脚最右的一颗刷新图标：16dp、次要色、点击区 32dp（[ActionIcon]），
 * 点击即触发，不弹菜单、没有风格选项。
 */
@Composable
internal fun RegenerateButton(onRegenerate: () -> Unit) {
    ActionIcon(Icons.Outlined.Refresh, "重新生成", onRegenerate)
}

// ---------- 代码块：超 15 行折叠 ----------

/**
 * 代码块：头部（语言标签 + 复制）+ 0.5dp 分割线 + 高亮代码；超过 [CODE_FOLD_LINES] 行时折叠。
 *
 * 约定与差异：
 *  - 头部这一行与「复制」排在同一行（设计约定），语言标签空时显示 `code`。
 *  - 代码块头部动作只有「复制」与「全屏/保存」，15 行门限按项目约定取（设计约定）。
 *    折叠态画前 15 行 + 底部渐变遮罩 + 「展开」，展开后「收起」
 *    （按钮形态见 [FoldToggle] 的设计约定）。
 *  - 正在流式生成的那一块不折（同一条约定）：一边长一边折会跳。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CodeBlockView(
    block: MdBlock.Code,
    top: androidx.compose.ui.unit.Dp,
    live: Boolean,
    unitKey: String,
) {
    // 「复制代码」不走跨段选区的补换行入口，取原始剪贴板
    val clipboard = LocalBaseClipboard.current ?: LocalClipboardManager.current
    val foldable = remember(block.code, live) { !live && shouldFoldCode(block.code) }
    var expanded by remember(block.code) { mutableStateOf(false) }
    val folded = foldable && !expanded
    val displayedCode = if (folded) foldCodeHead(block.code) else block.code
    // 跨段选择复制要按画面上的代码文字重建选区：折叠时只有前几行可选，展开后是全文
    val codeTexts = LocalCodeDisplayTexts.current
    SideEffect { codeTexts?.put(unitKey, displayedCode) }
    Column(
        Modifier
            .padding(top = top)
            .fillMaxWidth()
            .background(Palette.codeBlock, RoundedCornerShape(12.dp)),
    ) {
        // 头部（语言标签 + 复制）是操作区不是正文，不进选区
        DisableSelection {
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    // 无语言标注时显示 code，避免头部空一块
                    text = block.lang.ifEmpty { "code" },
                    style = MdStyles.small,
                    color = Palette.textTertiary,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { clipboard.setText(AnnotatedString(block.code)) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.ContentCopy,
                        contentDescription = "复制代码",
                        tint = Palette.textSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("复制", style = MdStyles.small, color = Palette.textSecondary)
                }
            }
        }
        // 0.5dp 细分割线：头部与代码之间只有一条发丝线
        HorizontalDivider(color = Palette.borderL2, thickness = 0.5.dp)
        Box {
            Text(
                text = CodeHighlight.highlight(displayedCode, block.lang),
                style = MdStyles.codeBlock,
                color = Palette.textPrimary,
                softWrap = true,
                modifier = Modifier.padding(12.dp),
            )
            if (folded) {
                // 底部渐变遮罩：最后一行逐渐融进底色，不做硬切（长文气泡用的是同一种做法）
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(32.dp)
                        .background(
                            Brush.verticalGradient(listOf(Color.Transparent, Palette.codeBlock)),
                        ),
                )
            }
        }
        if (foldable) {
            DisableSelection {
                FoldToggle(expanded = expanded, onToggle = { expanded = !expanded }, dim = Palette.textTertiary)
            }
        }
    }
}

/**
 * 「展开 / 收起」按钮：右对齐一小行，图标 18dp + 13sp 文案。
 *
 * 按钮形态：18dp 的 chevron + 文案两态（设计约定），
 * 展开时图标朝上；文案为「展开」/「收起」。
 */
@Composable
private fun FoldToggle(expanded: Boolean, onToggle: () -> Unit, dim: Color) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { onToggle() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (expanded) "收起" else "展开",
            style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
            color = dim,
        )
        Icon(
            // 朝下的 chevron，展开时朝上（设计约定）
            imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
            contentDescription = null,
            tint = dim,
            modifier = Modifier.size(18.dp),
        )
    }
}
