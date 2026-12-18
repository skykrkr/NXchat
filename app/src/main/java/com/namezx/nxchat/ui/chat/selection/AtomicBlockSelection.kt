package com.namezx.nxchat.ui.chat.selection

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.namezx.nxchat.markdown.MdBlock
import com.namezx.nxchat.ui.theme.Palette

/**
 * 原子选中（设计约定）：代码块、图片、公式整块选中。
 *
 * 「原子」的意思是：**代码块、图片、公式这三类内容不是一个字一个字选的**。
 * 它们本来就是不可分的整体（一段代码少一个字就读不通、一张图没有「半个字符」），
 * 所以长按即整块选中，选中后弹同一套工具条，复制的是整块文本（代码正文 / 图片地址 / 公式源码）。
 *
 * 为什么要在列表里做这件事，而不是只靠「选择文本」那条路：
 * 「选择文本」是原地选择——把渲染后的正文交给系统选区逐字选，可它选的是**字**；
 * 代码块被逐字选中后，粘出来会带上折行与省略号；图片在选区里根本没有可复制的字。
 * 原子选中给的是「点一下就要那一块」：代码正文原样、图片给地址、公式给 latex。
 *
 * 分工：
 *  - [atomicPayloadOf]：判断一个块能不能整块选、复制什么；
 *  - [AtomicBlockSelection]：外层接管长按 + 画选中态 + 弹工具条，内层照原样渲染。
 */

/** 原子块的种类：决定工具条上「复制」那一项叫什么。 */
internal enum class AtomicKind(val copyLabel: String) {
    Code("复制代码"),
    Image("复制链接"),
    Math("复制公式"),
}

/**
 * 一次原子选中的内容。
 *
 * @param key 稳定标识（`ChatUnit.Block.key` = `消息id#b序号`）。**不能用块对象本身当标识**：
 *   流式期间列表每帧重建单元，`MdBlock` 实例每帧都是新的，用实例比较会让选中态每帧丢一次。
 * @param kind 种类（决定复制项文案）。
 * @param copyText 复制的正文：代码正文 / 图片地址 / 公式 latex。
 */
internal data class AtomicPayload(
    val key: String,
    val kind: AtomicKind,
    val copyText: String,
)

/**
 * 这个块能不能整块选中；能就给出复制内容，不能返回 null。
 *
 * 只认三类（设计约定）：
 *  - 代码块 → 复制代码正文（**不含**围栏与语言标注）；
 *  - 独占一行的图片 → 复制图片地址（没有地址的图片不参与，复制出去是空串）；
 *  - 独立公式 → 复制 latex（不含 `$$`）；
 *  - 其余（段落 / 标题 / 列表 / 表格 / 引用）都是可逐字选的连续文字，交给原地选择。
 */
internal fun atomicPayloadOf(block: MdBlock, key: String): AtomicPayload? = when (block) {
    is MdBlock.Code -> AtomicPayload(key, AtomicKind.Code, block.code)
    is MdBlock.Image -> block.url.takeIf { it.isNotEmpty() }
        ?.let { AtomicPayload(key, AtomicKind.Image, it) }
    is MdBlock.Math -> block.latex.takeIf { it.isNotBlank() }
        ?.let { AtomicPayload(key, AtomicKind.Math, it) }
    else -> null
}

/**
 * 原子块的外壳：长按整块选中，选中时描边并弹工具条。
 *
 * 手势的去向：这一层拿到长按后，外层 `BlockView` 的长按菜单**不会**再触发
 * （内层先消费）。也就是说代码块/图片/公式上长按 = 选这一块，
 * 而段落上长按 = 整条消息的菜单（含「选择文本」）。这就是本应用的分工。
 *
 * 选中态的视觉：**1.5dp 品牌链接色描边 + 12dp 圆角**（设计约定）。
 * 容器底色取容器绘制的底色，
 * 所以这里只用已有调色板里的链接色画描边，不新造颜色值。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AtomicBlockSelection(
    payload: AtomicPayload,
    content: @Composable () -> Unit,
) {
    val selection = LocalTextSelection.current
    val clipboard = LocalClipboardManager.current
    // 只比 key：块内容在流式时每帧都在变（`copyText` 跟着变），拿整个 payload 比会让
    // 「正在生成的代码块」刚选中就又掉出去。复制时取的仍是**当前**这一份内容（下面的 payload）。
    val selected = selection.atomic?.key == payload.key
    // 工具条要窗口坐标：Popup 的定位就是窗口坐标系，这里记下这一块此刻在窗口里的矩形
    var anchor by remember { mutableStateOf<Rect?>(null) }
    val shape = RoundedCornerShape(12.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coordinates ->
                val topLeft = coordinates.localToWindow(Offset.Zero)
                anchor = Rect(topLeft, Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat()))
            }
            .then(
                // 选中期间把手势让出去：否则拖动工具条/点「复制」会被这层的长按抢走
                if (selected) {
                    Modifier
                } else {
                    Modifier.combinedClickable(
                        onClick = {},
                        onLongClick = { selection.selectAtomic(payload) },
                    )
                },
            )
            .then(if (selected) Modifier.clip(shape).border(1.5.dp, Palette.link, shape) else Modifier),
    ) {
        content()
        if (selected) {
            AtomicSelectionToolbar(
                anchor = anchor,
                onCopy = { clipboard.setText(AnnotatedString(payload.copyText)) },
                onCopyLabel = payload.kind.copyLabel,
                onDone = selection::close,
            )
        }
    }
}
