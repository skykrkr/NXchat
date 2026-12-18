package com.namezx.nxchat.ui.chat

/**
 * 消息列表「程序滚动」的全部判据（纯函数，不碰 Compose）。
 *
 * 为什么单独拆出来：切版本的锚点（[BranchAnchor] / [BranchFrameAction]）、贴底跟随、
 * 空白夹回这三件事都要回答「滚到哪、什么时候该滚、什么时候收手」，这些判据可以脱离 Compose 测；
 * 真正读 `LazyListState.layoutInfo` 的那几行只有运行时给得出（本项目没有
 * Robolectric / Compose 测试依赖），所以这里只留算术，那边只剩「取值 → 调这里 → 执行」。
 *
 * 一条贯穿全文件的规矩：**程序滚动永远让路给用户手势**。
 * 需要跑帧循环的收手判据只有 [shouldContinueProgrammaticScroll] 一个入口，以后要加新的滚动循环，先过它。
 */

/** 剩余距离小于它就算「已经贴底」：一两个像素是布局取整，不是真的还有内容。 */
internal const val SCROLL_AT_END_PX = 2f

/** 等新内容进布局、以及任何一段程序滚动的帧数上限：40 帧约 0.7 秒，到点必须收手。 */
internal const val PROGRAMMATIC_FRAMES = 40

/**
 * 贴底跟随的硬步数上限（16ms 一步，约 16 分钟）。
 *
 * 正常退出靠「贴底且不在生成」与「用户按下」两条，这条只是兜缺陷：
 * 万一判据写错，循环也不会变成永不结束的拉锯。
 */
internal const val FOLLOW_MAX_STEPS = 60_000

/** 跟随循环下一步该做什么。 */
internal enum class FollowStep {
    /** 还有距离：滚一段。 */
    Scroll,

    /** 已经贴底但还在生成：等下一帧看有没有新内容。 */
    Idle,

    /** 该结束了：贴底且不在生成，或用户已经接管。 */
    Stop,
}

/** 单步跟随的位移：一帧吃掉剩余距离的三分之一强，视觉上是平滑追，不是瞬移。 */
internal fun followScrollDistance(remaining: Float): Float {
    if (remaining <= 0f) return 0f
    return (remaining * 0.35f).coerceAtMost(remaining)
}

/**
 * 跟随循环这一步的判据。
 *
 * 顺序就是优先级：用户按下 > 正在做切版本补偿 > 还有距离 > 贴底等着 > 结束。
 *
 * @param remaining 最后可见项底边到视口内容区底边的距离（负数表示已经贴底还有富余）
 * @param busy 是否正在生成
 * @param userTouching 用户是否正按在列表上（程序滚动唯一的刹车）
 * @param correcting 切版本补偿是否还没跑完（两个程序滚轮不许同时转）
 */
internal fun followStep(
    remaining: Float,
    busy: Boolean,
    userTouching: Boolean,
    correcting: Boolean,
): FollowStep = when {
    userTouching -> FollowStep.Stop
    correcting -> FollowStep.Idle
    remaining > SCROLL_AT_END_PX -> FollowStep.Scroll
    busy -> FollowStep.Idle
    else -> FollowStep.Stop
}

/**
 * 切版本时要钉住的「被切消息的下一项」。
 *
 * 点击的那一刻取被切消息单元的后一项：它在当前可见项里就记下它的下标与视口偏移，
 * 不在可见项里就返回空、这次切换不做任何滚动。被切消息是最后一条时，它的下一项是列表末尾
 * 常驻的底部占位项（[ChatMessageList] 末尾的尾项）：钉住它就等于
 * 把新版本的尾部与页脚钉回点击时的视口位置。
 *
 * @property childId 切换后选中的消息 id（新路径上被切消息的新身份）
 * @property fromMessageId 点击那一刻被切消息的 id（用来判断旧路径还在不在）
 * @property nextMessageId 点击那一刻紧跟在被切消息之后的消息 id；null = 被切消息是最后一条
 * @property nextOffset 下一项顶边在视口里的偏移（`visibleItemsInfo.offset` 原值，可为负）；
 *   null = 下一项当时不可见，这次切换不做任何滚动
 */
internal data class BranchAnchor(
    val childId: String,
    val fromMessageId: String,
    val nextMessageId: String?,
    val nextOffset: Int?,
)

/**
 * 点击那一刻算锚点：取 [units] 里 [clickedIndex] 这条消息紧后面的第一项（下一条消息的首单元；
 * 没有下一条消息就是下标 = `units.size` 的底部占位项），从 [visibleOffset] 读它此刻的视口偏移。
 * 下一项当时不在可见项里（[visibleOffset] 返回 null）也照样返回锚，只是 [BranchAnchor.nextOffset]
 * 为 null：调用方据此不滚，但仍要知道「切版本正在进行」，免得「条数变了就滚到底」把视口甩到末尾。
 */
internal fun branchAnchorAt(
    units: List<ChatUnit>,
    clickedIndex: Int,
    childId: String,
    visibleOffset: (Int) -> Int?,
): BranchAnchor? {
    val clicked = units.getOrNull(clickedIndex) ?: return null
    val fromMessageId = messageIdOf(clicked)
    var nextIndex = clickedIndex + 1
    while (nextIndex < units.size && messageIdOf(units[nextIndex]) == fromMessageId) nextIndex++
    val nextMessageId = units.getOrNull(nextIndex)?.let(::messageIdOf)
    return BranchAnchor(
        childId = childId,
        fromMessageId = fromMessageId,
        nextMessageId = nextMessageId,
        nextOffset = visibleOffset(nextIndex),
    )
}

/** 一次 `requestScrollToItem` 的参数：把第 [index] 项放在视口里距顶 [scrollOffset] 的位置。 */
internal data class BranchScrollTarget(val index: Int, val scrollOffset: Int)

/**
 * 新路径到达后算一次定位参数：把点击时记下的「下一项」放回原来的视口位置。
 *
 *  - 新路径里被切消息（[BranchAnchor.childId]）有单元：下一项就是它最后一项之后的那一项
 *    （下标可能等于 `units.size`，即底部占位项）；
 *  - 新版本一条单元都没有（空回答）：退回点击时记下的后续消息 id 找它现在的首单元；
 *  - 新旧路径都不在（切换没发生）、或 [BranchAnchor.nextOffset] 为 null：返回 null，不滚。
 *
 * 偏移取负：`LazyListState.requestScrollToItem(index, scrollOffset)` 的 scrollOffset 正值表示
 * 让该项往视口上方移（顶边 = 视口顶 − scrollOffset），所以「顶边保持在 oldOffset」就是传
 * `-oldOffset`（官方传的是 `-item.getOffset()`）。`LazyListState.requestScrollToItem` 在下次测量
 * 时按请求的 (index, scrollOffset) 定位，不依赖数据变更前的可见项 key。
 */
internal fun branchScrollTarget(units: List<ChatUnit>, anchor: BranchAnchor): BranchScrollTarget? {
    val offset = anchor.nextOffset ?: return null
    val lastOfClicked = units.indexOfLast { messageIdOf(it) == anchor.childId }
    val index = if (lastOfClicked >= 0) {
        lastOfClicked + 1
    } else {
        // 新版本还没到：旧路径（被切消息原来的那条消息）还在表里，此时绝不能按旧下标先滚一下
        if (units.any { messageIdOf(it) == anchor.fromMessageId }) return null
        val nextId = anchor.nextMessageId ?: return null
        val at = units.indexOfFirst { messageIdOf(it) == nextId }
        if (at < 0) return null else at
    }
    return BranchScrollTarget(index, -offset)
}

/**
 * 同帧（组合 apply 之后、测量之前）对切版本锚点的处理结论。
 *
 * 为什么单独成一步：Compose 1.7.2 里 Recomposer 在帧时钟回调内完成重组并同步执行
 * `applyChanges()`（`SideEffect` 就在 `applyChanges()` 末尾、同帧 measure/layout/draw 之前），
 * 而 `LaunchedEffect` 的协程体要等这一帧结束后的主线程消息才启动——那时新单元表已经按旧滚动
 * 位置量过、画过一帧。所以「发出唯一一次 requestScrollToItem」必须是可在 `SideEffect` 里
 * 同步执行的纯判断；`LaunchedEffect` 只负责让锚多活一帧再清理。
 */
internal sealed interface BranchFrameAction {
    /** 发唯一一次定位请求：把 [target] 对应项放回点击时的视口位置。 */
    data class Request(val target: BranchScrollTarget) : BranchFrameAction

    /** 这次锚已有结论（同帧已请求过，或已判定作废）：不再请求，等下一帧清锚。 */
    data object Settled : BranchFrameAction

    /** 还没有结论（锚为空、新路径未到、下一项不可见、流式中）：不请求，等状态变化。 */
    data object Pending : BranchFrameAction
}

/**
 * 这一帧该拿锚怎么办（纯函数，SideEffect 与 LaunchedEffect 共用同一份判据）。
 *
 * 顺序就是优先级：
 *  1. 没有锚、或这枚锚已经处理过 → [BranchFrameAction.Pending] / [BranchFrameAction.Settled]；
 *  2. 流式中不允许切版本 → [BranchFrameAction.Pending]，由清理效果清锚；
 *  3. 旧路径还在表里（`childId` 未出现、旧 `fromMessageId` 仍在）→ [BranchFrameAction.Pending]，
 *     绝不按旧下标预滚；
 *  4. 新路径已到（`childId` 出现，或旧消息已消失＝空版本靠 `nextMessageId` 回退）：
 *     - 定位不到（点击时下一项不可见，即 [BranchScrollTarget] 为 null）→ [BranchFrameAction.Settled]，
 *       作废不滚，但这一帧仍占住锚，挡住同帧的「条数变了就滚到底」；
 *     - 用户正按着（[userTouching]）→ [BranchFrameAction.Settled]，按下即让路、不滚；
 *     - 否则 → [BranchFrameAction.Request]，同一帧测量前发出唯一一次定位请求。
 */
internal fun branchFrameAction(
    anchor: BranchAnchor?,
    alreadyApplied: Boolean,
    units: List<ChatUnit>,
    busy: Boolean,
    userTouching: Boolean,
): BranchFrameAction {
    if (anchor == null) return BranchFrameAction.Pending
    if (alreadyApplied) return BranchFrameAction.Settled
    if (busy) return BranchFrameAction.Pending
    val newPathHere = units.any { messageIdOf(it) == anchor.childId }
    val oldPathHere = units.any { messageIdOf(it) == anchor.fromMessageId }
    if (!newPathHere && oldPathHere) return BranchFrameAction.Pending
    val target = branchScrollTarget(units, anchor) ?: return BranchFrameAction.Settled
    if (userTouching) return BranchFrameAction.Settled
    return BranchFrameAction.Request(target)
}

/**
 * 夹空白：列表底部还留着多少空白、要不要夹。
 *
 * 只有「最后一个可见项就是最后一项」才动手：后面还有内容时，
 * 视口下方那块是正文本身，不是偏移越界，不能动。
 *
 * @param lastVisibleIndex 最后一个可见项的下标
 * @param lastIndex 全表最后一项的下标
 * @param contentEnd 最后一个可见项的底边（视口坐标）
 * @param viewportEnd 视口内容区的底边（已扣掉列表的内容内边距）
 * @return 要往回拉的量（≤ 0，0 = 不用动）
 */
internal fun blankClampDelta(
    lastVisibleIndex: Int,
    lastIndex: Int,
    contentEnd: Int,
    viewportEnd: Int,
): Float {
    if (lastIndex < 0 || lastVisibleIndex < lastIndex) return 0f
    return scrollBackDelta(contentEnd, viewportEnd)
}

/**
 * 这段程序滚动是不是还该继续：意图还在吗（没被换掉 / 撤销）、用户按住了吗、帧数用尽了吗。
 *
 * 三个条件任何一个不成立都必须立刻收手：程序滚动只允许在「用户没在动、意图还有效」的窗口里跑，
 * 又没有长跑的可能——帧数到点就退出。滚动状态不许长期挂在程序手里。
 */
internal fun shouldContinueProgrammaticScroll(
    intentStillValid: Boolean,
    userTouching: Boolean,
    framesUsed: Int,
): Boolean = intentStillValid && !userTouching && framesUsed < PROGRAMMATIC_FRAMES
