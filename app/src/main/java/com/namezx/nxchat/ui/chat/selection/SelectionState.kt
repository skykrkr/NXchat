package com.namezx.nxchat.ui.chat.selection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset

/**
 * 「选择文本」的会话状态：**谁在选、选到第几步**，全在这里。
 *
 * 选择是**原地**的：长按菜单点「选择文本」之后，这条消息的正文就地交给系统的
 * `SelectionContainer`（手柄、拖选、放大镜都是系统自带的），工具条换成自己的卡片，
 * 不再弹出任何抽屉。正文照原样渲染（markdown 的标题、代码块、表格、图片都还在），
 * 不做纯文本降级——这正是选 `SelectionContainer` 而不是只读文本框的原因。
 *
 * 为什么这套东西单独一个包（`ui/chat/selection/`）：它是一条贯穿「长按 → 进入选择态 →
 * 手柄 → 工具条 → 与滚动互斥」的独立链路，而 `ChatUnitViews.kt` 正被另外两条分支同时改。
 * 把链路收在这几个文件里，`ChatUnitViews` 只留两句接线。
 *
 * 与实现的对应关系（设计约定）：
 *  - [SelectionRegistry] ≈ 选择登记表 + 选择态；
 *  - [TextSelectionState] ≈ 一套「选择会话」的整体（登记表、选中的消息、工具条、退出）；
 *  - 「宿主被按住」的那面旗（[SelectionRegistry.hostFrozen]）≈ 单独一位记录
 *    「冻结值 != 当前值」。
 */

/**
 * 选择会话登记表：**被选中的东西有几个**，以及宿主此刻是否被选择态按住。
 *
 * 为什么要有「父表」：[SelectionRegistry.hostFrozen] 要能往上串。
 * 语义是「自己这层被按住，或任何一层祖先被按住」——抽屉里套一个原子块时，
 * 外层列表的滚动同样必须停。当前只用到一层（见调用点）。
 *
 * @param parent 外层登记表；列表级的选择态在最外层，一般是 null。
 */
@Stable
internal class SelectionRegistry(private val parent: SelectionRegistry? = null) {

    /**
     * 正在进行的会话数。
     *
     * 为什么用**计数**而不是布尔：一个会话开始/结束是配对动作，
     * 布尔状态在「选择态没退又选了原子块」这类交错里会漏关一次而永久卡住滚动。
     */
    internal var sessionCount by mutableIntStateOf(0)
        private set

    /** 这一层是不是正把宿主的某个状态按住。 */
    private var frozen by mutableStateOf(false)

    /** 本层或任何祖先层被按住。 */
    internal val hostFrozen: Boolean
        get() = frozen || parent?.hostFrozen == true

    internal fun setHostFrozen(value: Boolean) {
        if (frozen != value) frozen = value
    }

    /** 开一次会话；返回的句柄必须 `close()`（多调无副作用，只减一次）。 */
    internal fun begin(): SelectionSession {
        sessionCount++
        return SelectionSession(this)
    }

    internal fun end() {
        if (sessionCount > 0) sessionCount--
    }
}

/** 一次选择会话的句柄：`close()` 把计数还回去。 */
internal class SelectionSession(private val registry: SelectionRegistry) {
    private var closed = false

    fun close() {
        if (closed) return
        closed = true
        registry.end()
    }
}

/**
 * 原地选择的目标范围：回答正文（含用户气泡）还是思考栏。
 *
 * 只有**展开**的思考栏能作为目标；折叠态长按仍走旧的回答正文口径。
 * 两个目标各自只有一个选择容器、各自有自己的「复制整条」全文：
 *  - [Body]：这条消息的连续正文块（选择态并成 `ChatUnit.Blocks`）或用户气泡；
 *  - [Think]：展开的思考内容（`ThinkingBlock` 里 `ThinkSlotColumn` 那一段，含多段思考文字）。
 * 二者不要求连续跨选：选思考时正文块不进选择容器，选正文时思考块也不进。
 */
internal enum class InPlaceTarget { Body, Think }

/**
 * 长按菜单这一刻的口径：菜单「复制」与「选择文本」按哪一个文本、哪一个目标走。
 *
 * 抽成纯函数是为了单测能直接钉住「展开的思考区走思考内容、折叠态保持回答正文」这条分流，
 * 而不必去驱动整套 Compose 手势。
 */
internal data class PressMenuTarget(
    /** 菜单「复制」写剪贴板的原文，也是「选择文本」进入选择态后的目标全文。 */
    val text: String,
    /** 选择态作用域：回答正文 / 思考栏。 */
    val target: InPlaceTarget,
)

/**
 * 按长按落点所属的单元决定菜单口径。
 *
 * @param answerText 回答正文（流式中取 live 正文，平时取消息正文）——用户气泡与正文块都传它。
 * @param thinkText 思考栏全文；不是思考单元时为 null。
 * @param thinkExpanded 思考栏此刻是否展开（流式中始终展开）。折叠态不可选：保持旧的回答正文口径。
 */
internal fun pressMenuTarget(
    answerText: String,
    thinkText: String?,
    thinkExpanded: Boolean,
): PressMenuTarget =
    if (thinkExpanded && thinkText != null) {
        PressMenuTarget(text = thinkText, target = InPlaceTarget.Think)
    } else {
        PressMenuTarget(text = answerText, target = InPlaceTarget.Body)
    }

/**
 * 一次原地选择：**选的是哪条消息、哪个目标**，以及这个目标的整条原文。
 *
 * 为什么带消息 id 而不是只带文本：原地选择要把「这条消息的**每一块**正文都包进选择容器」，
 * 一块一块渲染的列表里，光有文本判不出「这一块属不属于正在选的那条」。
 *
 * 为什么带整条正文：工具条上的「复制整条」要一次拿到全文。这里存的是**进入选择态那一刻**
 * 的正文快照——流式消息进入选择态后列表已停止跟随（`rememberScrollFreezeState`），
 * 正文不会再涨，所以快照就是用户看到的那一份。
 */
internal data class InPlaceSelection(
    val messageId: String,
    val bodyText: String,
    /**
     * 手指原来按住的是哪一块：正文块用 `ChatUnit.Block.key`（`消息id#b序号`），
     * 用户气泡用 [userSelectableUnitKey]，思考栏用 `消息id#think`。
     *
     * 为什么需要它：一条消息可能由好几块拼成；进入选择态后全部正文块在同一个选择容器里，
     * 该容器要认出「按住点属于我这条消息的哪一块」，才能只由它**补一次**长按（见 [SeedLongPress]）。
     */
    val pressedUnit: String? = null,
    /** 那一次合成长按的账：按在哪、按住多久、还能不能发。null = 这次没有可补的点。 */
    val seed: SeedLongPress? = null,
    /** 选择目标：回答正文（默认）还是展开的思考栏。 */
    val target: InPlaceTarget = InPlaceTarget.Body,
) {
    /**
     * 「复制整条」写进剪贴板的文本：目标全文洗掉 markdown 标记后的纯文本。
     *
     * 为什么要洗：屏幕上看到的是渲染后的字，复制走的东西也该是同一批字。
     * 原文里的 `**`、`###`、围栏、`[citation:3]` 粘贴到别处都是脏数据；
     * 与「全选后复制」拿到的结果一致，所以它是「全选」的等效替代。
     * 思考栏走同一套清洗（思考全文＝`messages.thinking` 的整串原文）。
     */
    val copyAllText: String get() = MarkdownPlainText.of(bodyText)
}

/**
 * 选择态总闸：原地选择与原子选中，二者同时只允许一个。
 *
 * 互斥的理由：两套工具条会同时画在屏幕上，而且「退出」只该退一次。
 */
@Stable
internal class TextSelectionState {

    internal val registry = SelectionRegistry()

    /** 原地选择中的那条消息；null = 没有在选。 */
    var inPlace by mutableStateOf<InPlaceSelection?>(null)
        private set

    /** 原子选中的那块；null = 没有原子选中。 */
    var atomic by mutableStateOf<AtomicPayload?>(null)
        private set

    /** 是否有选择态（列表靠它停跟随、停拖拽滚动）。 */
    val active: Boolean get() = inPlace != null || atomic != null

    /**
     * 工具条此刻的状态（选区矩形、复制回调、显示与否）。
     *
     * 由两处写：系统的选区回调（`TextToolbar.showMenu`）与原地选择的外壳
     * （进入选择态、还没拉出选区时先贴正文）。列表那一层只负责把它画出来。
     */
    internal val toolbar = SelectionToolbarHostState()

    /**
     * 补长按的闸门：原地选择刚进入时先关上，等列表把合并后的列表项与滚动位置摆回原处，
     * 再由列表调 [releaseSeed] 放行。
     *
     * 为什么必须等：合成长按按在进入前算好的根视图坐标上；合并正文块会让列表项结构变化，
     * 位置没补回来就派发，长按会落在别的字或空白上，选区要么选错、要么拉不出来。
     */
    internal var seedReady by mutableStateOf(true)
        private set

    /**
     * 进入原地选择前由列表接上的一次性钩子：记下当时的滚动锚点（首个可见项的 key/下标与顶边）。
     *
     * 放在这里是因为「选择文本」的点击入口在单元视图里，而滚动状态在列表那一层；
     * 状态一变列表项结构就换了，旧锚点必须在改状态之前取。非列表场景（单测）留空即可。
     */
    internal var beforeInPlace: (() -> Unit)? = null

    private var session: SelectionSession? = null

    /** 长按菜单点了「选择文本」：让这条消息**原地**进入选择态。 */
    fun selectInPlace(
        messageId: String,
        bodyText: String,
        pressedUnit: String? = null,
        press: Offset? = null,
        holdMillis: Long = 0,
        /**
         * 兜底重试的点（根视图坐标）：原来按下的点没落在字上时改按这里。
         * null = 这一块算不出可靠的文字点（图片、分割线），那时不重试。
         */
        fallback: Offset? = null,
        /** 选择目标：回答正文（默认）或展开的思考栏。思考栏只能由展开态的菜单进入。 */
        target: InPlaceTarget = InPlaceTarget.Body,
    ) {
        // 先取列表锚点：接下来这次状态变化会让列表项结构跟着变
        beforeInPlace?.invoke()
        val seed = press?.let { SeedLongPress(it, holdMillis, fallback) }
        restart(InPlaceSelection(messageId, bodyText, pressedUnit, seed, target)) { inPlace = it }
        seedReady = false
    }

    /** 列表把合并后的位置摆好了：只放行当前这一次原地选择的合成长按。 */
    internal fun releaseSeed(selection: InPlaceSelection) {
        if (inPlace === selection) seedReady = true
    }

    /** 长按了代码块 / 图片 / 公式：整块选中。 */
    fun selectAtomic(payload: AtomicPayload) {
        restart(payload) { atomic = it }
    }

    /** 退出选择态：原地选择与原子选中一并收掉，会话计数还回去，工具条收起。 */
    fun close() {
        // 还没执行的那次合成长按作废：退出之后不许再往视图里派发事件
        inPlace?.seed?.cancel()
        session?.close()
        session = null
        inPlace = null
        atomic = null
        toolbar.reset()
        seedReady = true
    }

    /**
     * 换一种选择：先收旧的会话再开新的。
     *
     * 必须先关再开：`restart` 里两条路径都可能从原地选择切到原子块（或反过来），
     * 只置状态不换会话会让计数器只增不减。
     */
    private fun <T> restart(value: T, put: (T) -> Unit) {
        // 换选择之前把上一条还没派发的合成长按作废，否则它会按到新消息的正文上
        inPlace?.seed?.cancel()
        session?.close()
        inPlace = null
        atomic = null
        // 上一条消息的选区矩形与复制回调不能留给下一条：工具条会先出现在旧位置、指向旧选区
        toolbar.reset()
        // 换选择时先复位闸门；原地选择随后自己关上，等列表放行
        seedReady = true
        put(value)
        session = registry.begin()
    }
}

/**
 * 列表把选择态挂在这条 CompositionLocal 上，各单元（用户气泡、正文块、原子块）就地读取。
 *
 * 为什么不用回调一层层传：长按点散落在 `ChatUnitViews` 的多个 composable 里，
 * 逐层加参数会把那个正在被并行修改的文件改得面目全非；用 CompositionLocal，
 * `ChatUnitViews` 的每个改动点都只有一行。
 *
 * 默认值给一个**空实现**而不是抛异常：单独预览或单测里渲染某个单元时不该崩，
 * 没有选择态就只是「点了没反应」（与改动前一致）。
 */
internal val LocalTextSelection = staticCompositionLocalOf<TextSelectionState> { TextSelectionState() }

/** 列表顶层建一个仅本屏有效的选择态。 */
@Composable
internal fun rememberTextSelectionState(): TextSelectionState = remember { TextSelectionState() }

/**
 * 用户气泡的「可选中单元」键：正文块用 `ChatUnit.Block.key`（`消息id#b序号`），
 * 用户气泡只有一个单元，另起一个前缀，两者不会撞。
 */
internal fun userSelectableUnitKey(messageId: String): String = "u#$messageId"
