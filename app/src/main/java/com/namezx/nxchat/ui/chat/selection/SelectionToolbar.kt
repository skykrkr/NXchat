package com.namezx.nxchat.ui.chat.selection

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Subject
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.namezx.nxchat.ui.theme.Palette

/**
 * 自定义选择工具条（设计约定）：卡片 [SelectionCard]、项目 [SelectionCardItem]、
 * 弹层 [SelectionCardPopup] 三件套。
 *
 * **不用系统工具条**是这套体验的核心差别：系统的浮动菜单（复制/全选 + 三点的系统面板）在深色底上
 * 是一块浅色 Material 卡片，和这个 App 的观感不搭；这里直接换成自己的圆角卡片。
 *
 * 换掉系统的入口是 Compose 自己的接缝，不是黑魔法：
 *  - `SelectionContainer` 在**选区变化时**会去取 `LocalTextToolbar` 里那个对象，
 *    调它的 `showMenu(rect, onCopy, onPaste, onCut, onSelectAll)` 要工具条；
 *  - 所以我们 provide 一个 [SelectionTextToolbar]，把「要显示」这件事变成状态，
 *    再用 [Popup] 把自己的卡片画在同一个坐标上。系统那张卡片根本不会被创建。
 *
 * 卡片上有两个消费者：
 *  - [SelectionCardPopup]：原地选择（跟着选区走，两项——复制 / 复制整条）；
 *  - [AtomicSelectionToolbar]：代码块 / 图片 / 公式整块选中（两项——复制整块 / 完成）。
 *
 * 尺寸与颜色（设计约定）：
 *  - 卡片：圆角 **16dp**、内边距 16/8/16 + 6、项目间距 **4dp**、投影抬升 16dp、黑色 12%；
 *  - 卡片底色：深色 **#3C3C3D**、浅色 **#FFFFFF**（这一档还没进 `ChatColors`，
 *    所以按深浅两套常量放在本文件里，值没有调过）；
 *  - 项目：圆角 **12dp**、最小 58×100 的点击区（这里取最小 58 宽、44 高，100 是纵向的宽松上界、
 *    我们这张卡是单行所以用不到）、内边距 4/6、图标 **20dp**、图标与文字之间 **3dp**、
 *    文字 **10.5sp / 行高 15sp**、字色取正文色。
 */

/** 工具条里的一个项目：图标 + 文字 + 点击。 */
internal data class SelectionToolbarAction(
    val icon: ImageVector,
    val label: String,
    val onClick: () -> Unit,
)

/**
 * 工具条此刻要显示什么——由框架的回调与原地选择的外壳写进来，由组合读出去。
 *
 * 为什么不把状态塞进 [SelectionTextToolbar]：`TextToolbar` 的 `showMenu` 是非组合回调，
 * 它不能直接改组合状态里的局部变量；把状态放成一个快照状态对象，回调只负责写，
 * 卡片那边读，两条线通过快照对齐。
 */
@Stable
internal class SelectionToolbarHostState {

    /** 选区在**窗口坐标**里的矩形：`TextToolbar.showMenu` 给的就是窗口坐标，Popup 要的也是。 */
    var anchor by mutableStateOf<Rect?>(null)
        private set

    /** 框架给的「复制」；为 null 表示这次没有可复制的内容（还没拉出选区）。 */
    var onCopy by mutableStateOf<(() -> Unit)?>(null)
        private set

    var visible by mutableStateOf(false)
        private set

    /**
     * 框架给了选区：按选区矩形显示，并把「复制」接上。
     *
     * @param copy 框架为这段选区提供的复制动作；为 null 时卡片上只剩「复制整条」。
     */
    internal fun show(rect: Rect, copy: (() -> Unit)?) {
        anchor = rect
        onCopy = copy
        visible = true
    }

    /**
     * 还没有选区（刚进选择态）：工具条先贴在这段正文上方，只给「复制整条」。
     *
     * 为什么要有这一步：只靠框架回调的话，用户进选择态后屏幕上一片空白，得先自己
     * 长按拉一次选区才看得见工具条——「复制整条」就永远点不到，全选这条路等于没了。
     */
    internal fun showAt(rect: Rect) {
        show(rect, copy = null)
    }

    /** 收起：退出选择态、换一条消息时都必须调，旧矩形与旧回调不能留给下一次。 */
    internal fun reset() {
        anchor = null
        onCopy = null
        visible = false
    }

    internal fun hide() {
        if (visible) visible = false
    }
}

/**
 * 挂进 `LocalTextToolbar` 的那个对象：把系统工具条的几个请求翻译成「显示 / 隐藏自己的卡片」。
 *
 * `status` 必须跟着维护：框架在「工具条是否已经显示」这件事上会读它
 * （选区管理那一侧拿它决定要不要重复请求显示）。
 *
 * 粘贴 / 剪切 / 全选三个回调一律忽略：这套工具条上只有「复制」与「复制整条」两项，
 * 而 `SelectionContainer` 本来就只送复制过来。
 */
private class SelectionTextToolbar(
    private val host: SelectionToolbarHostState,
) : TextToolbar {

    override var status: TextToolbarStatus = TextToolbarStatus.Hidden
        private set

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        status = TextToolbarStatus.Shown
        // 选区落地的直接证据：框架只会在真有选区时把复制回调递过来（调试时可看这条日志）
        Log.d(
            SELECTION_LOG_TAG,
            if (onCopyRequested != null) "工具条：有选区（复制回调已到）" else "工具条：没有选区（只剩复制整条）",
        )
        host.show(rect, onCopyRequested)
    }

    override fun hide() {
        status = TextToolbarStatus.Hidden
        host.hide()
    }
}

/** 把「系统工具条」换成 [SelectionTextToolbar]：包住要选的那段内容即可。 */
@Composable
internal fun ProvideSelectionTextToolbar(
    host: SelectionToolbarHostState,
    content: @Composable () -> Unit,
) {
    val toolbar = remember(host) { SelectionTextToolbar(host) }
    CompositionLocalProvider(LocalTextToolbar provides toolbar, content = content)
}

/**
 * 原地选择的工具条：位置跟着选区走（浮在选区上方）。
 *
 * 两项，就两项：
 *  - 「复制」——框架给的 `onCopyRequested`，复制**当前选区**里的字。还没拉出选区时
 *    框架不会给这个回调，卡片上就只剩下一项（不给一个点了没反应的灰键）；
 *  - 「复制整条」——直接拿整条消息的正文并退出选择态。系统的 `SelectionContainer` 只把
 *    「复制」回调开放给工具条，没有公开手段把选区设成整段，所以「全选」做不出来；
 *    「复制整条」效果一样（一次拿到全文），名字也诚实。
 *
 * 没有「完成」项：退出交给「点空白处 / 返回键 / 复制之后」三条路（见 `ChatMessageList`），
 * 所以两项点下去都会退出——复制完还让选区亮着，用户会以为没复制成功。
 *
 * @param onExit 退出选择态（收选区、清状态）。
 * @param onCopyAll 复制整条正文；调用方在里面自己写剪贴板并退出。
 */
@Composable
internal fun SelectionCardPopup(
    host: SelectionToolbarHostState,
    onExit: () -> Unit,
    onCopyAll: () -> Unit,
) {
    if (!host.visible) return
    val actions = buildList {
        host.onCopy?.let { copy ->
            add(
                SelectionToolbarAction(Icons.Outlined.ContentCopy, "复制") {
                    copy()
                    onExit()
                },
            )
        }
        add(SelectionToolbarAction(Icons.Outlined.Subject, "复制整条", onCopyAll))
    }
    // 上方优先：选区下方通常就是手指和内容，工具条盖上去更挡事；贴到屏幕顶才翻到下方
    AnchorPopup(host.anchor, preferAbove = true) { SelectionCard(actions) }
}

/**
 * 原子选中用的工具条：位置跟着那一块走，动作由调用方给（复制整块 + 完成）。
 *
 * 与原地选择共用 [SelectionCard]（同一套工具条），差别只在动作表：
 * 整块被选中时没有可再选的字符范围，所以「复制整条」在这一侧没有意义；
 * 而原地选择那一侧不需要「完成」（点空白处 / 返回键就退出）。
 */
@Composable
internal fun AtomicSelectionToolbar(
    anchor: Rect?,
    onCopy: () -> Unit,
    onCopyLabel: String,
    onDone: () -> Unit,
) {
    val actions = listOf(
        SelectionToolbarAction(Icons.Outlined.ContentCopy, onCopyLabel, onCopy),
        SelectionToolbarAction(Icons.Outlined.Check, "完成", onDone),
    )
    AnchorPopup(anchor) { SelectionCard(actions) }
}

/**
 * 卡片本体：一条底、一排项目。
 *
 * @param actions 从左到右的项目；空列表时调用方不该画（见两个 Popup 调用点）。
 */
@Composable
private fun SelectionCard(actions: List<SelectionToolbarAction>) {
    if (actions.isEmpty()) return
    val shape = RoundedCornerShape(16.dp)
    val shadowColor = Color.Black.copy(alpha = 0.12f)
    Row(
        modifier = Modifier
            .shadow(elevation = 16.dp, shape = shape, ambientColor = shadowColor, spotColor = shadowColor)
            .clip(shape)
            .background(toolbarBackground())
            .padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        actions.forEach { SelectionCardItem(it) }
    }
}

/** 单个项目：圆角 12、最小 58 宽、图标 20 + 3dp + 10.5sp 文字（取值见文件头）。 */
@Composable
private fun SelectionCardItem(action: SelectionToolbarAction) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .widthIn(min = 58.dp)
            .heightIn(min = 44.dp)
            .clip(shape)
            .clickable { action.onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = action.icon,
            contentDescription = null,
            tint = Palette.textPrimary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(3.dp))
        Text(
            text = action.label,
            style = TextStyle(fontSize = 10.5.sp, lineHeight = 15.sp, letterSpacing = 0.5.sp),
            color = Palette.textPrimary,
        )
    }
}

/** 卡片底色：深色 #3C3C3D / 浅色 #FFFFFF（设计取值）。 */
private fun toolbarBackground(): Color =
    if (Palette.isDark) Color(0xFF3C3C3D) else Color(0xFFFFFFFF)

/**
 * 在窗口坐标 [anchor] 处画一个浮层（不抢焦点）。
 *
 * 为什么能直接用窗口坐标：[TextToolbar.showMenu] 给的 `rect` 是窗口坐标，
 * 而 Android 上 `Popup` 的定位结果就是窗口坐标（`PopupLayout` 把它直接写进窗口的 x/y）。
 * 两边同一个坐标系，不需要再换算父布局偏移。
 *
 * 不抢焦点是必须的：抢了焦点，用户点一下正文里别处就会先关掉工具条、而不是移动光标；
 * 关工具条的时机交给框架（选区清空时它自己调 `hide()`）。
 *
 * @param preferAbove true = 先放上方、放不下翻到下方（原地选择：贴着手指示意更强）；
 *   false = 先放下方、放不下翻到上方（原子块：整块选中后下方通常还有空间）。
 */
@Composable
private fun AnchorPopup(
    anchor: Rect?,
    preferAbove: Boolean = false,
    content: @Composable () -> Unit,
) {
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    val provider = remember(anchor, gap, preferAbove) { AnchorPositionProvider(anchor, gap, preferAbove) }
    Popup(
        popupPositionProvider = provider,
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
        onDismissRequest = {},
        content = content,
    )
}

/**
 * 把卡片贴在 [anchor] 旁边；优先的那一侧放不下就翻到另一侧，左右夹在窗口内。
 */
private class AnchorPositionProvider(
    private val anchor: Rect?,
    private val gap: Int,
    private val preferAbove: Boolean,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val rect = anchor ?: return IntOffset(anchorBounds.left, anchorBounds.top)
        val centered = (rect.left + rect.width / 2f).toInt() - popupContentSize.width / 2
        val x = centered.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val below = rect.bottom.toInt() + gap
        val above = rect.top.toInt() - gap - popupContentSize.height
        val y = if (preferAbove) {
            if (above >= 0) {
                above
            } else {
                below.coerceAtMost((windowSize.height - popupContentSize.height).coerceAtLeast(0))
            }
        } else {
            if (below + popupContentSize.height <= windowSize.height) {
                below
            } else {
                above.coerceAtLeast(0)
            }
        }
        return IntOffset(x, y)
    }
}
