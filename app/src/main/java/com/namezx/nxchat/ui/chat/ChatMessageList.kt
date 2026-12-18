package com.namezx.nxchat.ui.chat

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.ui.chat.selection.InPlaceTarget
import com.namezx.nxchat.ui.chat.selection.LocalSelectionViewport
import com.namezx.nxchat.ui.chat.selection.LocalTextSelection
import com.namezx.nxchat.ui.chat.selection.SelectionCardPopup
import com.namezx.nxchat.ui.chat.selection.SELECTION_LOG_TAG
import com.namezx.nxchat.ui.chat.selection.rememberScrollFreezeState
import com.namezx.nxchat.ui.chat.selection.rememberTextSelectionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 消息列表：滚动机制与「跟随流式」的全部逻辑都在这个文件里。
 *
 * 为什么单独成文件：这段逻辑是整屏最脆的地方（跟随、鼠标拖动、越界弹簧互相抢手势），
 * 历史上每次改样式都误伤过它。隔离出来后，改外观不必碰到这里。
 * 三处要点不可随手改：
 *  1. 跟随用「自己算剩余距离、每 16ms 按 35% 逼近」，不用 scrollToItem 顶边界；
 *  2. 用户一按下就停（Press 事件里把 following 置 false），超过一屏也停；
 *  3. 关掉系统越界弹簧，否则程序化跟随与弹簧互抢手势，实测会卡住滚动。
 *
 * 第四点（切版本补偿加进来之后立的）：**程序滚动与用户手势分家**。
 * 每个程序滚动都是一次性意图（`branchAnchor`、`following`），执行前后都看 `userTouching`；
 * 用户按下那一刻起，任何程序滚动都不许再发一步，跑不出结果就放弃（判据在
 * `ChatScrollMath.kt` 的 `shouldContinueProgrammaticScroll` / `followStep`）。
 * 反例就是本缺陷：滚完那几帧没退出手势竞争，程序滚动把用户拖动打断，屏幕上零位移。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatMessageList(
    messages: List<MessageEntity>,
    live: LiveStream?,
    busy: Boolean,
    /**
     * 点某条助手回答上的「重新生成」（页脚图标 / 长按菜单）：参数是那条回答的消息 id，
     * 由 `ChatViewModel.regenerate` 在该回答的父提问下长新版本。不是重发最后一条。
     */
    onRegenerate: (String) -> Unit,
    /**
     * 搜索结果定位：要滚到的那条消息 id。一次性请求，滚完由调用方通过 [onFocusConsumed] 清掉。
     * 给默认值是为了不逼每个调用点都关心「定位」这件事。
     */
    focusMessageId: String? = null,
    onFocusConsumed: () -> Unit = {},
    /**
     * 版本切换意图（点了助手消息页脚的 `‹ ›`）。
     *
     * 列表只负责把「把 parentId 底下选中的子节点切到 childId」这一句抛出去：
     * 落库与重算路径在 `ChatViewModel`（见 `data/MessageTree.kt` 的 `selectVersion`），
     * 那条线正在被另一个任务改，所以这里先留回调、默认空实现。
     */
    onBranchSelect: (BranchIntent.Select) -> Unit = {},
    /**
     * 版本表（key = 消息 id），由调用方用**整个会话的全部消息**算好传进来
     * （`ChatViewModel.conversation` 里与消息同一次算出，见 [chatSnapshotOf]）——列表拿到的
     * [messages] 只是当前路径，兄弟版本不在路径上，用路径现算会让切换器永远不出现。
     *
     * 默认空表 = 只有路径、没有版本信息：此时页脚不画切换器（宁可这一帧不画，
     * 也不许画成「1 / 1」这种错值）。
     */
    branchSwitches: Map<String, BranchSwitch> = emptyMap(),
    /**
     * 根切换状态（多根会话第一条提问下方那一行 `‹ n / m ›`）。
     *
     * 由调用方用「根列表 + 当前根下标」算好传进来（`ChatSnapshot.rootSwitch`，见 [rootSwitchOf]）；
     * null = 根数 < 2，第一条提问下面**不渲染**这一行。
     */
    rootSwitch: BranchSwitch? = null,
    /** 点了根切换箭头：目标根 id 抛给 `ChatViewModel.selectRoot`（内存覆盖，不落库）。 */
    onRootSelect: (String) -> Unit = {},
    /**
     * 长按/操作栏的「编辑并新建分支」：把这条提问交回调用方回填输入框。
     * 列表只抛意图，建分支的落库在 `ChatViewModel.send(editOf = …)` 里。
     */
    onEdit: (MessageEntity) -> Unit = {},
    /**
     * 「继续生成」：页脚那颗按钮点了就把「续写这条消息」抛给
     * `ChatViewModel.continueGenerating`。列表只传消息 id，续写写回同一条行，不产生新版本。
     */
    onContinue: (String) -> Unit = {},
) {
    val listState = rememberLazyListState()
    // 选择态总闸：原地选择（这条消息的正文就地拉选区）与原子选中（代码块/图片/公式）都挂在它上面。
    // 下面「跟随」与「鼠标拖拽」两处互斥都读它，见 selection/ScrollFreezeGuard.kt。
    val selection = rememberTextSelectionState()
    // 长按菜单的「原子块互斥」要一张跨项的表：一条助手消息在列表里是一块一项，
    // 原子块的矩形由它自己报进来、消息层那一项长按时按它让开（见 ui/chat/MessagePressRects.kt）
    val atomicRects = remember { AtomicBlockRects() }
    val clipboard = LocalClipboardManager.current
    // 选择态下返回键先退选择，不退会话、不退应用
    BackHandler(enabled = selection.active) { selection.close() }
    // 流式期间不自动滚动：任何滚动都由用户驱动。
    // 只在「新一条消息进来」时滚一次到底，之后交给用户。
    val baseUnits = remember(messages, live, busy, branchSwitches, rootSwitch) {
        buildChatUnits(messages, live, busy, branchSwitches, rootSwitch)
    }
    // 原地选择态：把选中消息的连续正文块并成一个列表项，所有块落进同一个选择容器才能跨段选。
    // 只有选回答正文才合并；选思考栏时列表结构不动（思考内容由 ThinkingBlock 自己的容器承载）。
    // 非选择态原样返回 [baseUnits]；流式每帧重建时只做一次轻量的分组，不重新解析正文。
    val selectingMessageId = selection.inPlace?.messageId
    val selectingTarget = selection.inPlace?.target
    val units = remember(baseUnits, selectingMessageId, selectingTarget) {
        selectionRenderUnits(baseUnits, selectingMessageId, selectingTarget ?: InPlaceTarget.Body)
    }
    // ---- 切版本后的滚动锚点（产品约定：被切消息的下一项）----
    // 点箭头那一刻记「被切消息的下一项」的视口偏移；新版本的单元表到达的那一帧、测量之前，
    // 用一次 requestScrollToItem 把那一项放回原位置（[branchAnchorAt] / [branchScrollTarget]）。
    // 请求在 SideEffect 里发（同帧测量生效、首帧即到位），清理在 LaunchedEffect 里做（多活一帧）。
    var branchAnchor by remember { mutableStateOf<BranchAnchor?>(null) }
    // SideEffect 已经为哪一枚锚发过请求/下过结论：普通字段，不参与快照状态，避免重组循环。
    // 新锚点写入时重置；同一枚锚后续重组不再重复请求。
    val branchAnchorApplied = remember { AppliedBranchAnchor() }
    // 「用户此刻正按在列表上」：**全部程序滚动唯一的刹车**（按下置位、抬手清掉）。
    // 为什么不用 `DragInteraction.Start` 当刹车：程序化滚动会打断正在进行的拖动，
    // 拖动一被取消就再收不到 Start，跟随与补偿于是继续和用户抢滚动——这条本项目踩过。
    var userTouching by remember { mutableStateOf(false) }
    // 贴底跟随的开关。放在这里（而不是跟随那一段）是因为「点箭头」也要能关掉它：
    // 切版本是用户接管，切完不许再有程序滚动去纠正位置。
    var following by remember { mutableStateOf(false) }
    // ---- 切根后的滚动位置（多根会话）----
    // 切根会把**整段对话**换掉（旧根的链 → 新根的链），而下面「消息条数一变就滚到底」那条
    // 会把人甩到末尾。产品约定：在顶部点箭头切换根时，提问气泡的位置保持不动，
    // 回答整块就地替换。所以这里记「点击那一刻首个可见项属于哪条消息、它顶边在视口里的偏移」，
    // 新路径进布局后按**消息**找回同一个位置（不是按下标，见 [RootAnchor]）。
    var rootAnchor by remember { mutableStateOf<RootAnchor?>(null) }
    // 补偿等的是「新内容进布局」，读的必须是**最新**的单元表，不能是启动那一刻的旧表。
    val latestUnits by rememberUpdatedState(units)
    // 新路径是不是已经到了：比对第一条消息 id（根切换后显示的第一条就是选中的那条根）。
    val latestMessages by rememberUpdatedState(messages)
    // 正文块外框的布局坐标（按块 key）。存坐标对象而不是某一帧的数值：滚动后 localToRoot
    // 读到的就是当前位置，不会停在滚动途中的旧值上。
    val blockCoords = remember { HashMap<String, LayoutCoordinates>() }
    val selectAnchor = remember { SelectAnchor() }
    // 列表视口矩形（根视图坐标）：原地选择容器获焦时把焦点请求的矩形收窄到可见部分，列表不滚动
    val listViewport = remember { mutableStateOf<Rect?>(null) }
    val listViewportProvider: () -> Rect? = remember { { listViewport.value } }
    // 进入原地选择的点击发生在单元视图里；列表在状态变之前先记下当时首个可见项的 key 与它的
    // 当前根视图顶边（从坐标对象现读，不读缓存数值）
    SideEffect {
        selection.beforeInPlace = {
            val first = listState.layoutInfo.visibleItemsInfo.firstOrNull()
            selectAnchor.key = first?.key
            selectAnchor.top = (first?.key as? String)?.let { key ->
                blockCoords[key]?.localToRoot(Offset.Zero)?.y
            }
        }
    }
    // 合并正文块会改列表项结构与下标：若进入选择态时视口顶是选中消息的某一正文块，旧的
    // 「首可见项 key」在新表里不存在，LazyColumn 会保持旧下标量到合并项后面去，或停在一个错位的
    // 滚动偏移上，画面就会跳。这里先把合并项滚到视口顶让组量一次，读出锚点块此刻的根视图顶边，
    // 用「新顶边 − 进入前顶边」得到要补滚的像素差，直接定位到合并项下标 + 这个差值；
    // 定位完成前不放行合成长按（否则按在进入前的根坐标上会落到别的字）。
    LaunchedEffect(selection.inPlace) {
        val target = selection.inPlace ?: return@LaunchedEffect
        val list = latestUnits
        val group = list.filterIsInstance<ChatUnit.Blocks>().firstOrNull { it.m.id == target.messageId }
        if (group == null) {
            selection.releaseSeed(target)
            return@LaunchedEffect
        }
        val groupIndex = list.indexOf(group)
        val anchorKey = selectAnchor.key as? String
        val oldTop = selectAnchor.top
        if (anchorKey == null || oldTop == null || group.blocks.none { it.key == anchorKey }) {
            selection.releaseSeed(target)
            return@LaunchedEffect
        }
        // 先让合并项滚到视口顶并重新布局一次：锚点块会拿到新的坐标对象与位置
        blockCoords.remove(anchorKey)
        listState.scrollToItem(groupIndex, 0)
        var laid: LayoutCoordinates? = null
        var waits = 0
        while (laid == null && waits < 8) {
            laid = blockCoords[anchorKey]
            if (laid == null) {
                withFrameNanos { }
                waits++
            }
        }
        if (laid != null) {
            val newTop = laid.localToRoot(Offset.Zero).y
            val delta = newTop - oldTop
            if (abs(delta) > 0.5f) {
                // scrollToItem(groupIndex, 0) 刚把组顶放在视口顶，再往前滚 delta 像素，
                // 锚点块顶边就回到进入前的根视图位置（精确到 1px 以内）
                val targetScroll = delta.roundToInt().coerceAtLeast(0)
                listState.scrollToItem(groupIndex, targetScroll)
                Log.d(
                    SELECTION_LOG_TAG,
                    "合并项定位：$anchorKey oldTop=${oldTop.toInt()} newTop=${newTop.toInt()} scroll=$targetScroll",
                )
            }
        }
        selection.releaseSeed(target)
    }
    // 点箭头时抓锚点：记的是「被切消息的下一项」此刻在视口里的偏移（产品约定）：
    // 切回答版本→下一项是后续提问；切提问版本→下一项是它的回答首单元；切最后一条消息→
    // 下一项是列表末尾的底部占位项（[BOTTOM_ANCHOR_KEY]）。下一项当时不在可见项里就记 null，
    // 新路径到达后按这个 null 不滚。不记被点切换器/操作栏自身的位置。
    val captureAnchor: (String, Int) -> Unit = { childId, clickedIndex ->
        // 用户点了箭头 = 用户接管方向盘：跟随先停，切完不许再自动滚
        following = false
        val visible = listState.layoutInfo.visibleItemsInfo
        branchAnchorApplied.anchor = null
        branchAnchor = branchAnchorAt(units, clickedIndex, childId) { index ->
            visible.firstOrNull { it.index == index }?.offset
        }
    }
    // 点根切换箭头时抓锚点：记「首个可见项是哪条消息」+「它的顶边在视口里的偏移」。
    // 为什么按消息、不按下标：切根换的是整份单元表（旧根 2 条 ↔ 新根 12 条），
    // 同一个下标在新表里指向另一条消息——旧实现记下标，回滚出来就是「内容换了、位置对不上」。
    val captureRootAnchor: (String) -> Unit = { rootId ->
        val first = listState.layoutInfo.visibleItemsInfo.firstOrNull()
        // 用户点了箭头 = 用户接管方向盘：跟随先停，切完不许再自动滚
        following = false
        rootAnchor = RootAnchor(
            rootId = rootId,
            messageId = first?.let { units.getOrNull(it.index) }?.let { messageIdOf(it) },
            offset = first?.offset ?: 0,
        )
    }
    // 切根后的位置还原：**一次性**。等新路径真的进了布局（第一条消息 = 选中的那条根），
    // 再按消息 id 在新链里找回「点击那一刻的首个可见项」；找不到同一条消息（两条根的链天然
    // 互不相交，这是常态）就回列表顶部——绝不滚到底。中途用户一按下就立刻收手，另有帧数上限。
    // 键只有 rootAnchor：新的单元表通过 latestUnits 读进来，换表不该把这次还原重启掉。
    LaunchedEffect(rootAnchor) {
        val anchor = rootAnchor ?: return@LaunchedEffect
        fun canScroll(frames: Int = 0): Boolean = shouldContinueProgrammaticScroll(
            intentStillValid = rootAnchor == anchor,
            userTouching = userTouching,
            framesUsed = frames,
        )
        fun finish() {
            if (rootAnchor == anchor) rootAnchor = null
        }
        // ① 切根是「改内存覆盖 → 重算快照 → 整条路径换掉」，不是一帧的事
        var frames = 0
        while (canScroll(frames) && latestMessages.firstOrNull()?.id != anchor.rootId) {
            withFrameNanos { }
            frames++
        }
        if (!canScroll(frames)) {
            finish()
            return@LaunchedEffect
        }
        // ② 按内容找落点：同一条消息在新链里的新下标 + 原来的偏移；找不到就 (0, 0) = 顶部
        if (latestUnits.isNotEmpty()) {
            val place = rootAnchorPlace(latestUnits, anchor.messageId, anchor.offset)
            listState.scrollToItem(place.index, place.offset)
        }
        // ③ 让这次意图多活一帧再清掉：紧接着启动的「条数变了就滚到底」那条协程读的正是
        //    rootAnchor，同一帧里先清空会让它读到 null，把刚摆好的位置一把甩到会话末尾——
        //    这就是本缺陷「切完直接到底」的来源（两个 LaunchedEffect 在同一帧按声明顺序启动）。
        withFrameNanos { }
        finish()
    }
    // 切版本首帧定位：在组合 apply 之后、同一帧测量/绘制之前，把唯一一次 requestScrollToItem
    // 写进 LazyListState。Compose 1.7.2 的 Recomposer 在帧时钟回调里完成重组并同步跑
    // applyChanges()，SideEffect 就在 applyChanges() 末尾（仍早于同帧 measure/layout/draw）；
    // LaunchedEffect 的协程体要等这一帧结束后的主线程消息才启动，那时新单元表已经按旧滚动
    // 位置画过一帧，再请求就只能下一帧纠正。所以请求放在这里：请求与新的单元表在同一次
    // 测量里生效，新版本第一帧就是正确位置。这里只读状态，不改 branchAnchor（不改状态就不
    // 触发重组）；同一枚锚只处理一次（[branchAnchorApplied]）。
    SideEffect {
        val anchor = branchAnchor ?: return@SideEffect
        val applied = branchAnchorApplied.anchor === anchor
        when (val action = branchFrameAction(anchor, applied, units, busy, userTouching)) {
            is BranchFrameAction.Request -> {
                branchAnchorApplied.anchor = anchor
                listState.requestScrollToItem(action.target.index, action.target.scrollOffset)
            }
            BranchFrameAction.Settled -> branchAnchorApplied.anchor = anchor
            BranchFrameAction.Pending -> Unit
        }
    }
    // 锚的生命周期：**一次性**。SideEffect 已在同帧测量前完成定位（或判定作废）的锚，在这里
    // 多活一帧再清——同帧启动的「条数变了就滚到底」读的正是 branchAnchor，先清会把刚摆好的
    // 位置一把甩到会话末尾。新路径还没到时本效果不滚也不轮询：等下一次 units 变化（键含 units
    // 会重启它）；流式中被拒、或旧路径没了且新路径也定位不到，就清锚、不兜底滚。
    LaunchedEffect(branchAnchor, units, busy) {
        val anchor = branchAnchor ?: return@LaunchedEffect
        val applied = branchAnchorApplied.anchor === anchor
        fun finish() {
            if (branchAnchor == anchor) {
                branchAnchor = null
                if (branchAnchorApplied.anchor === anchor) branchAnchorApplied.anchor = null
            }
        }
        when (val action = branchFrameAction(anchor, applied, units, busy, userTouching)) {
            BranchFrameAction.Settled -> {
                withFrameNanos { }
                finish()
            }
            BranchFrameAction.Pending -> {
                val oldPathHere = units.any { messageIdOf(it) == anchor.fromMessageId }
                val newPathHere = units.any { messageIdOf(it) == anchor.childId }
                if (busy || (!oldPathHere && !newPathHere)) finish()
            }
            is BranchFrameAction.Request -> {
                // 兜底：SideEffect 没来得及发请求时（例如新路径到达另起一次重组）仍只发这一次，
                // 并沿用「多活一帧再清」挡住同帧的滚底。
                branchAnchorApplied.anchor = anchor
                listState.requestScrollToItem(action.target.index, action.target.scrollOffset)
                withFrameNanos { }
                finish()
            }
        }
    }
    LaunchedEffect(messages.size) {
        // 选择态期间不跳到底：会把用户正在看 / 正在选的那一条推出屏幕
        if (messages.isNotEmpty() && !selection.active) {
            // 正在做锚点补偿时绝不「滚到底」：切版本会换掉后面的消息，条数一变就跳底会和补偿打架
            if (branchAnchor != null) return@LaunchedEffect
            // 切根同理：整段对话换掉、条数必然变（旧根 2 条 → 新根 12 条），跳底会把顶上的
            // 那行箭头和它的提问一起甩出屏幕；位置由上面 rootAnchor 那段按内容还原
            if (rootAnchor != null) return@LaunchedEffect
            // 定位目标就在这批消息里时先别跳到底：否则「先滚到末尾、再滚回命中那条」会闪一下。
            // 目标还没进列表时照旧滚到底——那正是切进一个会话时的正常观感。
            val target = focusMessageId
            val pending = target != null && units.any { messageIdOf(it) == target }
            if (!pending) listState.scrollToItem(units.lastIndex)
        }
    }
    // 搜索定位：只做「收到请求 → 滚到那一条 → 回报已消费」，不参与下面的流式跟随。
    // 依赖里带上 units：切会话后消息是异步进流的，首次组合时列表可能还是空的；
    // units 一变就重试，找到才滚。
    LaunchedEffect(focusMessageId, units) {
        val target = focusMessageId ?: return@LaunchedEffect
        val index = units.indexOfFirst { messageIdOf(it) == target }
        if (index >= 0) {
            listState.scrollToItem(index)
            onFocusConsumed()
        } else {
            // 目标一直没出现（那条消息被删了、或被导入覆盖了）时**必须放弃**：
            // 请求挂着不清，下面「新消息进来就滚到底」会一直被它挡住，列表从此不再自动跟随。
            // 2 秒是给「切会话 → Room 推第一条消息」留的宽限，超出就不再等。
            delay(2_000)
            onFocusConsumed()
        }
    }
    // 鼠标拖动滚动：Android 的 LazyColumn 默认只响应触摸/滚轮，
    // 用鼠标左键按住拖动时列表不动。这里显式处理鼠标拖拽，按位移滚动列表。
    // 跟随方式（设计约定）：
    //  · 自己算「还差多少到底」，每帧按比例逼近，不用 scrollToItem 顶边界；
    //  · 用户一按下就停；这条消息的顶边滚出视口就停（即这条已经超过一屏）；
    //  · 越界弹簧已在下面关掉（LocalOverscrollConfiguration 置空）：
    //    弹簧会和程序化跟随互抢手势，实测卡住滚动。
    val streamingId = live?.messageId
    // 「该不该跟随」过一道选择态闸门（设计约定：一开始选就把这个状态冻在进入那一刻的值上，
    // 退出后恢复实时值）。
    val followAllowed = rememberScrollFreezeState(enabled = busy, selection)
    LaunchedEffect(followAllowed) { if (followAllowed) following = true }
    // 贴底跟随：只在「正在生成」时才转。
    // 退出条件写在 [followStep] 里：用户按下即停、贴底且不在生成就关掉开关、
    // 切版本补偿期间让路不滚；另有 FOLLOW_MAX_STEPS 兜底。
    LaunchedEffect(following, streamingId, busy, units.size, selection.active) {
        // 选择态期间一律不跟随：跟随滚动会把用户刚拉出的选区在屏幕上推走，手柄跟着丢
        if (selection.active) return@LaunchedEffect
        if (!following) return@LaunchedEffect
        var steps = 0
        while (following && steps < FOLLOW_MAX_STEPS) {
            steps++
            val info = listState.layoutInfo
            val viewportEnd = info.viewportEndOffset.toFloat() - info.afterContentPadding
            val last = info.visibleItemsInfo.lastOrNull()
            if (last == null) { delay(16); continue }
            // 「这条消息超过一屏就停止跟随」（设计约定）。
            // 参考点必须是当前流式消息自己的首个块，不能是全表首个块：
            // 多轮会话里第一条回答滚出视口后，全表首块永远在视口外，跟随会被永久关掉。
            if (streamingId != null) {
                val firstOfMessage = firstIndexOf(units, streamingId)
                // firstIndexOf 找不到时会退化成 0，这里再确认该下标确实属于这条消息：
                // 流式刚起步、正文还没吐字时列表里还没有它的项，此时不做判定
                if (isStreamingUnit(units.getOrNull(firstOfMessage), streamingId)) {
                    val anchorVisible = info.visibleItemsInfo.any { it.index == firstOfMessage }
                    val firstVisibleIdx = info.visibleItemsInfo.firstOrNull()?.index ?: 0
                    // 顶边滚出视口 = 整项都不在可见项里，且当前首可见项已经排在它后面
                    if (!anchorVisible && firstVisibleIdx > firstOfMessage) {
                        following = false
                        break
                    }
                }
            }
            val remaining = last.offset + last.size - viewportEnd
            when (followStep(remaining, busy, userTouching, branchAnchor != null)) {
                FollowStep.Scroll -> listState.scrollBy(followScrollDistance(remaining))
                FollowStep.Idle -> Unit
                // 贴底且不在生成、或用户已经接管：把开关真的关掉，而不是让循环空转
                FollowStep.Stop -> {
                    following = false
                    break
                }
            }
            delay(16)
        }
    }
    // 关掉系统越界弹簧：它与程序化跟随会互相抢手势，实测会卡住滚动。
    // 外面套一层 Box：轻提示要浮在列表之上（它跟着复制/附件这些动作出现，位置固定在消息区底部）。
    Box(
        Modifier
            .fillMaxSize()
            // 原地选择态下「点空白处」退出：只观察、不消费（见文件末尾的 dismissSelectionOnBlankTap）
            .dismissSelectionOnBlankTap(enabled = selection.inPlace != null) { selection.close() },
    ) {
        // 选择态挂在同一层 CompositionLocal 上（vararg 写法）：单元就地读，不必一路加参数。
        // 越界弹簧与选择态共用这一次 CompositionLocalProvider，不额外套容器。
        CompositionLocalProvider(
            LocalOverscrollConfiguration provides null,
            LocalTextSelection provides selection,
            LocalSelectionViewport provides listViewportProvider,
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { coords ->
                        val topLeft = coords.localToRoot(Offset.Zero)
                        listViewport.value = Rect(
                            topLeft.x,
                            topLeft.y,
                            topLeft.x + coords.size.width,
                            topLeft.y + coords.size.height,
                        )
                    }
                    // 鼠标按住拖动也能滚（Android 的 LazyColumn 默认只认触摸与滚轮）。
                    // 顺带当「用户接管」的总闸：按下置 userTouching、抬手清掉——
                    // 所有程序滚动（切版本补偿、贴底跟随、夹空白）都会先看这一位。
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            var dragging = false
                            var lastY = 0f
                            // carry 累积小数位移：鼠标位移常见不足 1px，取整会整体丢失
                            var carry = 0f
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull() ?: continue
                                when (event.type) {
                                    PointerEventType.Press -> {
                                        // 用户接管：停掉自动跟随、作废还没落地的切版本锚点（按下即让路）
                                        userTouching = true
                                        following = false
                                        branchAnchor = null
                                        branchAnchorApplied.anchor = null
                                        if (change.type == PointerType.Mouse && !selection.active) {
                                            dragging = true
                                            lastY = change.position.y
                                            carry = 0f
                                        }
                                    }
                                    PointerEventType.Move -> {
                                        if (dragging && !selection.active) {
                                            val dy = change.position.y - lastY
                                            lastY = change.position.y
                                            carry += dy
                                            val step = carry.toInt()
                                            if (step != 0) {
                                                carry -= step
                                                // 反号：手往下拖，内容往上走
                                                listState.dispatchRawDelta(-step.toFloat())
                                            }
                                        }
                                    }
                                    PointerEventType.Release -> {
                                        dragging = false
                                        userTouching = false
                                    }
                                    else -> Unit
                                }
                            }
                        }
                    },
                // 底部留白 8dp 由列表末尾的尾项（[BOTTOM_ANCHOR_HEIGHT]）承担；总留白与横向 16dp、
                // 顶部 8dp 的内边距不变。尾项同时是切版本锚点的底部占位项（见下面的 item 与 [branchAnchorAt]）。
                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp),
            ) {
                // 用 itemsIndexed：点箭头时要拿到被点单元在当前单元表里的下标。
                itemsIndexed(units, key = { _, unit -> unit.key }) { index, unit ->
                    when (unit) {
                        // 「编辑并新建分支」：把这条提问回填输入框
                        is ChatUnit.User -> UserUnit(
                            m = unit.m,
                            onEdit = { onEdit(unit.m) },
                            // 多根会话：第一条提问气泡下方那一行 `‹ n / m ›`（其余提问为 null）
                            root = unit.root,
                            rootEnabled = unit.rootEnabled,
                            onSelectRoot = { rootId ->
                                // 先抓锚点再抛意图：切根是异步重算快照，等回调回来再抓就已经换完了
                                captureRootAnchor(rootId)
                                onRootSelect(rootId)
                            },
                            // 改了中间某轮提问：这条提问气泡下方同一行、同一个组件显示兄弟版本
                            branch = unit.branch,
                            branchEnabled = unit.branchEnabled,
                            onSelectBranch = { intent ->
                                // 与助手页脚切版本同一套：先抓锚点再抛意图，落库在 selectBranch
                                captureAnchor(intent.childId, index)
                                onBranchSelect(intent)
                            },
                        )
                        // 长按菜单挂在「一项」的最外层（MessagePressArea）：块与块之间的竖直留白
                        // 属于容器，挂在块自己身上够不到它。原子块由这一层按矩形互斥让开。
                        is ChatUnit.Think -> {
                            // 展开状态提到这一层：长按菜单（要按「展开没有」决定走思考内容还是回答正文）
                            // 与思考块本身读同一份。流式中始终展开、结束后按用户点击，口径不变；
                            // 正在选思考栏时强制展开，流式结束/点标题都不会把选择容器收掉。
                            var thinkOpened by rememberSaveable(unit.key) { mutableStateOf(false) }
                            val selectingThink = selection.inPlace?.let {
                                it.messageId == unit.m.id && it.target == InPlaceTarget.Think
                            } == true
                            val thinkExpanded = unit.streaming || thinkOpened || selectingThink
                            // 各段思考正文的布局锚点：长按菜单点「选择文本」后按落点反推兜底文字点
                            val thinkAnchors = remember(unit.key) { ThinkSeedAnchors() }
                            // 思考全文：流式中是 live 的思考（unit.text 已按 live 取），历史消息取库里的 thinking。
                            // remember 住：正文不变时不换实例，消息层那个菜单入口（LocalMessageMenu）不必跟着重发。
                            val thinkPress = remember(unit.key, thinkExpanded, unit.text, thinkAnchors) {
                                ThinkPress(expanded = thinkExpanded, text = unit.text, anchors = thinkAnchors)
                            }
                            MessagePressArea(
                                messageId = unit.m.id,
                                unitKey = unit.key,
                                // 流式中的正文只在 LiveStream 里（数据库每 500ms 才落一次盘）；
                                // 折叠态的长按菜单与「选择文本」仍按这份回答正文走（旧行为）
                                bodyText = live?.takeIf { it.messageId == unit.m.id }?.text ?: unit.m.text,
                                rects = atomicRects,
                                onRegenerate = { onRegenerate(unit.m.id) },
                                think = thinkPress,
                            ) {
                                ThinkingBlock(
                                    // 思考段落与搜索/浏览行已经按 content_block 顺序交错好，折叠时一起隐藏
                                    slots = unit.slots,
                                    seconds = unit.m.thinkingSeconds,
                                    streaming = unit.streaming,
                                    expanded = thinkExpanded,
                                    opened = thinkOpened,
                                    onToggle = { thinkOpened = !thinkOpened },
                                    messageId = unit.m.id,
                                    unitKey = unit.key,
                                    anchors = thinkAnchors,
                                )
                            }
                        }
                        // 正文块把两样东西交给消息层：整条正文（复制/选择文本要整条）
                        // 与「这一块里文字区在哪」（按下点没落在字上时兜底重试按那里）
                        is ChatUnit.Block -> MessagePressArea(
                            messageId = unit.m.id,
                            unitKey = unit.key,
                            bodyText = unit.bodyText,
                            rects = atomicRects,
                            onRegenerate = { onRegenerate(unit.m.id) },
                            seedMetrics = seedMetricsOf(unit.block, unit.first),
                        ) {
                            BlockView(
                                block = unit.block,
                                first = unit.first,
                                live = unit.live,
                                unitKey = unit.key,
                                messageId = unit.m.id,
                                rects = atomicRects,
                                // 正文里的 `[citation:N]` 靠这张表换成上标数字 + 可点来源
                                citations = unit.citations,
                                onLaid = { key, coords -> blockCoords[key] = coords },
                            )
                        }
                        // 原地选择态下选中消息的正文块并成的一项：一个选择容器包住全部块，可跨段拖选
                        is ChatUnit.Blocks -> BlocksUnit(
                            group = unit,
                            rects = atomicRects,
                            onBlockLaid = { key, coords -> blockCoords[key] = coords },
                        )
                        // 没有思考可挂的联网提示块（关掉深度思考时那一行搜索 / 浏览）：同样包一层
                        // 消息手势——网址药丸长按要弹的是**这条消息**的菜单，而药丸是靠自己那一层的
                        // combinedClickable 把按下点递上来的（见 LocalMessageMenu），没有这一层就没人接。
                        is ChatUnit.Search -> MessagePressArea(
                            messageId = unit.m.id,
                            unitKey = unit.key,
                            bodyText = live?.takeIf { it.messageId == unit.m.id }?.text ?: unit.m.text,
                            rects = atomicRects,
                            onRegenerate = { onRegenerate(unit.m.id) },
                        ) {
                            SearchBlock(unit.summary)
                        }
                        // 正文下方的「引用 N」：点开是这条回答的全部来源（抽屉复用搜索结果那一套）。
                        // 同理包一层消息手势：胶囊长按弹这条消息的菜单，点按照旧弹抽屉。
                        is ChatUnit.Citation -> MessagePressArea(
                            messageId = unit.m.id,
                            unitKey = unit.key,
                            bodyText = live?.takeIf { it.messageId == unit.m.id }?.text ?: unit.m.text,
                            rects = atomicRects,
                            onRegenerate = { onRegenerate(unit.m.id) },
                        ) {
                            CitationEntryRow(unit.sources)
                        }
                        // 错误提示跟着正文显示，不受「是否在流式」影响：断流后用户要能立刻看到原因
                        is ChatUnit.Error -> ErrorUnit(unit.text)
                        // 点击即占位（思考关）：等待首个流内容时回答区左侧的三个脉冲点
                        is ChatUnit.Pending -> PendingReplyDots()
                        // 流式中的最后一条不显示操作栏：按钮会跟着文字往下跳
                        is ChatUnit.Actions -> if (!unit.streaming) {
                            ActionsUnit(
                                m = unit.m,
                                text = unit.text,
                                branch = unit.branch,
                                branchEnabled = unit.branchEnabled,
                                onSelectBranch = { intent ->
                                    // 先抓锚点再抛意图：写库是异步的，等回调回来再抓就已经换完了
                                    captureAnchor(intent.childId, index)
                                    onBranchSelect(intent)
                                },
                                onRegenerate = { onRegenerate(unit.m.id) },
                                continuable = unit.continuable,
                                onContinue = { onContinue(unit.m.id) },
                            )
                        }
                    }
                }
                // 列表末尾常驻的底部占位项（下标 = units.size），高度等于列表的底部留白（8dp），
                // 视觉上就是底部内边距。它等价于官方消息列表末尾那个不可见占位项：切最后一条
                // 消息的版本时它就是「被切消息的下一项」，钉住它的视口偏移就钉住了新版本的尾部与页脚。
                item(key = BOTTOM_ANCHOR_KEY) {
                    Spacer(Modifier.fillMaxWidth().height(BOTTOM_ANCHOR_HEIGHT))
                }
            }
        }
        // 轻提示贴底居中：复制成功、附件不支持预览都走它，1.2 秒后自己消失，不挡输入条
        LightHintHost(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp))
        // 原地选择的工具条：与原子工具条同一套卡片，同样用窗口坐标的 Popup，
        // 所以和列表并列画、不参与列表布局。只在原地选择态里画（原子那一侧自己带工具条）。
        if (selection.inPlace != null) {
            SelectionCardPopup(
                host = selection.toolbar,
                onExit = { selection.close() },
                onCopyAll = {
                    selection.inPlace?.let { target ->
                        clipboard.setText(AnnotatedString(target.copyAllText))
                        LightHint.show()
                    }
                    // 复制完就退出：留在选择态里选区还亮着，用户会以为没复制成功
                    selection.close()
                },
            )
        }
    }
}

/**
 * 这个单元属于哪条消息（六种单元都带 `m`，所以定位不需要另一套下标表）。
 *
 * internal 而不是 private：切根锚点的下标换算（[rootAnchorPlace]）要按它找消息，
 * 单测也直接用同一条映射算期望值，避免测试里再抄一份六分支的 when。
 */
internal fun messageIdOf(unit: ChatUnit): String = when (unit) {
    is ChatUnit.User -> unit.m.id
    is ChatUnit.Think -> unit.m.id
    is ChatUnit.Search -> unit.m.id
    is ChatUnit.Block -> unit.m.id
    is ChatUnit.Blocks -> unit.m.id
    is ChatUnit.Citation -> unit.m.id
    is ChatUnit.Actions -> unit.m.id
    is ChatUnit.Error -> unit.m.id
    is ChatUnit.Pending -> unit.m.id
}

/**
 * SideEffect 已经为哪一枚锚发过请求/下过结论（普通持有对象：只在主线程副作用与效果里读写，
 * 不是快照状态，不触发重组）。用引用相等判断，新锚点写入时在 captureAnchor 里重置。
 */
private class AppliedBranchAnchor {
    var anchor: BranchAnchor? = null
}

/** 列表末尾底部占位项的 key；单元 key 都带 `#` 后缀，不会与它相撞。 */
private const val BOTTOM_ANCHOR_KEY = "__branch_bottom_anchor__"

/** 底部占位项的高度，即列表的底部留白（8dp）。 */
private val BOTTOM_ANCHOR_HEIGHT = 8.dp

/**
 * 切根时要还原的滚动位置（多根会话）。
 *
 * 与 [BranchAnchor] 的区别：切版本换的是同一个提问下面的回答（页脚那一排还在，锚点是它）；
 * 切根换的是**整段对话**，锚点只能是「用户当时眼睛落在哪条消息上」——所以记的是
 * [messageId] 与 [offset]（那一项顶边在视口里的位置），新链进布局后按消息找回同一条消息。
 *
 * 为什么不能记下标：切根会把整份单元表换掉（旧根 2 条 ↔ 新根 12 条），同一个下标在新表里
 * 指向另一条消息；旧实现记下标，回滚出来的位置落在别的消息上，看起来就是「内容换了、位置跳了」。
 *
 * [rootId] 只用来判断「新路径到了没有」：显示出来的第一条消息就是选中的那条根。
 * 找不到 [messageId] 时按 [rootAnchorPlace] 的口径回列表顶部（绝不滚到底）。
 */
private data class RootAnchor(
    val rootId: String,
    /** 点击那一刻首个可见项属于哪条消息；null = 当时列表还是空的。 */
    val messageId: String?,
    /** 那个项顶边在视口里的位置（负数 = 它的上沿已经滚出视口顶）。 */
    val offset: Int,
)

/**
 * 进入原地选择前的滚动锚点：旧单元表里首个可见项的 key 与它那一瞬的根视图顶边。
 *
 * 只在点击「选择文本」那一瞬由 [ChatMessageList] 的钩子写一次；合并项后用它判断
 * 首个可见项是不是被并掉的正文块、以及要把哪一块补回原来的位置。
 */
private class SelectAnchor {
    var key: Any? = null
    var top: Float? = null
}

/**
 * 切根后要滚到哪里：在新单元表里按**消息 id** 找回锚点那条消息的第一个单元。
 *
 * [anchorOffset] 原样带过去：同一条消息在新链里还在时，它顶边的视口位置一像素不动。
 * 找不到（切根时两条根的链天然互不相交，这是常态）就回 [index] = 0、[offset] = 0，
 * 也就是列表顶部：用户看得见第一条提问与它下面的根切换器，绝不会被甩到会话末尾。
 *
 * @param units 切根之后的新单元表（`latestUnits`）
 * @param anchorMessageId 点击那一刻首个可见项所属的消息 id
 */
internal fun rootAnchorPlace(
    units: List<ChatUnit>,
    anchorMessageId: String?,
    anchorOffset: Int,
): RootAnchorPlace {
    if (units.isEmpty()) return RootAnchorPlace(0, 0)
    val at = if (anchorMessageId == null) {
        -1
    } else {
        units.indexOfFirst { messageIdOf(it) == anchorMessageId }
    }
    return if (at >= 0) RootAnchorPlace(at, anchorOffset) else RootAnchorPlace(0, 0)
}

/** [rootAnchorPlace] 的结论：滚到第 [index] 个单元，把它的顶边放在视口内 [offset] 处。 */
internal data class RootAnchorPlace(val index: Int, val offset: Int)

/**
 * 这个单元是不是「切到 [childId] 之后屏幕上切换器所在的那一项」。
 *
 * 上游找的是 `[data-message-version="${切到的那条}"]`（`MessageList.tsx:183-187`），也就是
 * 新版本的切换器。切到一条回答＝它自己的操作栏；切到一条提问（兄弟版本切换、或重发后
 * 切到提问）＝提问气泡那一项本身，切换器就画在它正下方。
 */
private fun isBranchTargetOf(unit: ChatUnit, childId: String): Boolean =
    (unit is ChatUnit.User && unit.m.id == childId) ||
        (unit is ChatUnit.Actions && (unit.m.id == childId || unit.m.parentId == childId))

/** 这个单元是不是流式消息自己的（思考项、搜索块、正文块或占位）。 */
private fun isStreamingUnit(unit: ChatUnit?, streamingId: String): Boolean = when (unit) {
    is ChatUnit.Think -> unit.m.id == streamingId
    is ChatUnit.Search -> unit.m.id == streamingId
    is ChatUnit.Block -> unit.m.id == streamingId
    is ChatUnit.Blocks -> unit.m.id == streamingId
    is ChatUnit.Pending -> unit.m.id == streamingId
    else -> false
}

/**
 * 列表底部还留着多少空白：返回要把列表往回拉多少（≤ 0，0 表示不用动）。
 *
 * 什么时候会有空白：内容比视口短了，而列表的滚动偏移还停在切版本之前的位置
 * （切到更短的版本、删掉一条消息都会这样）。这时最后一个可见项就是最后一项，
 * 它的底边在视口底边上方——中间那段就是空白，页脚被顶出视口。
 *
 * @param contentEnd 最后一个可见项的底边（视口坐标）
 * @param viewportEnd 视口内容区的底边（已扣掉列表的内容内边距）
 */
internal fun scrollBackDelta(contentEnd: Int, viewportEnd: Int): Float {
    val blank = viewportEnd - contentEnd
    return if (blank > 0) -blank.toFloat() else 0f
}

/**
 * 把 [blankClampDelta] 算出来的空白夹掉。
 *
 * 最多看三帧（帧数有上限，不是「一直纠正」）：刚换完版本时，一帧之内量到的高度可能还是旧的，
 * 所以每帧量一次、有空白才补；量到 0 就收手，不空转。
 *
 * 每一帧先问 [stillAllowed]：用户在按（或这次补偿意图已经作废）就立刻收手，一步都不滚。
 * 为什么不再像原来那样「分三帧各滚一次」：那三帧正好落在用户开始拖动之后，程序滚动会打断拖动，
 * 拖动被打断后要等下一次手势才重新生效——屏幕上就是「零位移」（本次缺陷）。
 *
 * 为什么这段没有单测：它读的是 `LazyListState.layoutInfo` 与滚动 API，
 * 只有 Compose 运行时才给得出这两个值；本项目没有 Robolectric / Compose 测试依赖，
 * 所以把「要不要夹、夹多少」（含「最后可见项必须是最后一项」这条规则）抽成
 * [blankClampDelta] 单独测，这里只留「什么时候量、什么时候收手」。
 */
private suspend fun LazyListState.clampBlankBelow(
    lastIndex: Int,
    stillAllowed: () -> Boolean,
) {
    repeat(3) {
        withFrameNanos { }
        if (!stillAllowed()) return
        val info = layoutInfo
        val last = info.visibleItemsInfo.lastOrNull() ?: return
        val viewportEnd = info.viewportEndOffset - info.afterContentPadding
        val delta = blankClampDelta(last.index, lastIndex, last.offset + last.size, viewportEnd)
        if (delta == 0f) return
        scrollBy(delta)
    }
}

/**
 * 原地选择态下「点空白处退出选择」：只观察、不消费。
 *
 * 为什么不能盖一层透明遮罩去接点击：遮罩会把按下吃掉，正文里的长按拖选就再也起不来
 * （选区手势和遮罩抢的是同一个按下事件）。所以这里在**初始传递**里接——父节点先看到按下，
 * 而且看完就放行，正文、按钮、列表滚动全都照常。
 *
 * 三条判定：
 *  - 任何子节点消费了这次按下（点链接、点按钮、拉选区手柄）＝ 不关，交给它自己处理；
 *  - 按住超过长按时长 ＝ 不关：那是拖选的开场，不是点空白；
 *  - 抬起时没人消费 ＝ 点空白，退出选择态。
 */
private fun Modifier.dismissSelectionOnBlankTap(enabled: Boolean, onDismiss: () -> Unit): Modifier =
    if (!enabled) {
        this
    } else {
        pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                // 被消费或被取消时都返回 null：两种都不该当成「点空白」
                val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    waitForUpOrCancellation(pass = PointerEventPass.Initial)
                }
                if (up != null) onDismiss()
            }
        }
    }
