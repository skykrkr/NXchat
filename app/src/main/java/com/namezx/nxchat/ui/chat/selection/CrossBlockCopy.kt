package com.namezx.nxchat.ui.chat.selection

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.namezx.nxchat.markdown.MdBlock
import com.namezx.nxchat.ui.chat.CitationSource
import com.namezx.nxchat.ui.chat.ThinkSlot
import com.namezx.nxchat.ui.chat.foldCodeHead
import com.namezx.nxchat.ui.chat.shouldFoldCode
import com.namezx.nxchat.ui.chat.thinkTextLive
import com.namezx.nxchat.ui.components.mdInline
import com.namezx.nxchat.ui.components.mdRuns

/**
 * 跨段选择复制：把系统选择容器拼出来的选区文字按「块边界 / 行边界」补回换行与分隔。
 *
 * 为什么要补：同一个 `SelectionContainer` 里有多个 `Text` 节点时，Compose 把各节点被选中的
 * 子串**直接首尾相接**，节点之间什么都没有——两段话一起选会粘成「第一段第二段」，列表几项一起选
 * 会粘成「•甲•乙」，表格格子也会粘成一串。这里在剪贴板入口接住系统写出来的整段选区文字，
 * 对照这一组正文块实际提供的可选文字，按「选区真正跨过的边界」补回换行（以及表格格间的制表符）；
 * 单个文本节点内部的换行（代码块、多行段落）原样保留。
 *
 * 纯文本重建规则与渲染同源：段落 / 标题 / 引用 / 列表 / 表格用 `mdInline`（流式段落用同一套
 * `mdRuns(predict = true)`），代码块用画出来的那一份（折叠态只算可见的前几行，由渲染侧报来），
 * 公式取 latex，图片与分割线不提供可选文字（渲染侧已把它们排除在选择登记之外）。
 */

/**
 * 一段可选文字，以及紧在它前面该补的分隔（只在这一段真的被选区跨到时才用）。
 *
 * 节点本身渲染时节点之间没有这个字符——它只是复制出来时用来还原排版的分隔。
 * @param breakBefore 同一块内紧挨在前一段之后时要补的分隔：`""` 不补，`"\n"` 换行，
 *   `"\t"` 表格同行两格之间。
 */
internal data class CopyPiece(val text: String, val breakBefore: String = "")

/** 系统选择容器实际写进剪贴板的文字 → 补好块间换行与行内分隔的文字。 */
internal class CrossBlockCopyFixer {

    /**
     * 这一组里每个块提供的可选文字片段（按画面上的先后顺序）。整组被替换时由列表侧整体换掉，
     * 读与写都在主线程；复制发生在同一线程的下一次点击里。
     */
    var blocks: List<List<CopyPiece>> = emptyList()

    fun fix(selected: String): String = crossBlockSelectionText(blocks, selected)
}

/**
 * 按块边界 / 块内行边界给 [selected] 补分隔。
 *
 * @param blockPieces 每个块的可选文字片段；片段在块内按顺序拼接（不带分隔）就是系统拼出来的原文。
 * @param selected 系统拼好的选区文字：它是这一组全部可选文字直接拼接串的一个连续子串。
 * @return 补好分隔的文字；[selected] 为空或在这组可选文字里找不到时原样返回（宁可不补，
 *   也不猜着改别处的内容）。
 */
internal fun crossBlockSelectionText(
    blockPieces: List<List<CopyPiece>>,
    selected: String,
): String {
    if (selected.isEmpty() || blockPieces.isEmpty()) return selected
    val raw = StringBuilder()
    // 边界用「原文拼接串里的偏移 → 该补的分隔」记；同一偏移上以后出现的非空分隔为准
    // （空单元格 / 空块会让相邻几个边界的偏移相同，补出来的仍只该有一处）
    val breaks = LinkedHashMap<Int, String>()
    var seenText = false
    blockPieces.forEach { pieces ->
        pieces.forEachIndexed { index, piece ->
            val separator = if (index == 0) {
                // 块与块之间：前面已有可选文字才需要补换行
                if (seenText) "\n" else ""
            } else {
                piece.breakBefore
            }
            if (separator.isNotEmpty()) breaks[raw.length] = separator
            raw.append(piece.text)
            if (piece.text.isNotEmpty()) seenText = true
        }
    }
    val full = raw.toString()
    val at = full.indexOf(selected)
    if (at < 0) return selected
    val end = at + selected.length
    val out = StringBuilder(selected.length + 8)
    var cursor = 0
    for ((boundary, separator) in breaks) {
        // 只补真正跨过的边界：选区停在上一段末尾、或从下一段开头选起，都不算跨过
        if (boundary <= at || boundary >= end) continue
        val relative = boundary - at
        if (relative > cursor) out.append(selected, cursor, relative)
        out.append(separator)
        cursor = relative
    }
    if (cursor < selected.length) out.append(selected, cursor, selected.length)
    return out.toString()
}

/**
 * 一个正文块在画面上的可选文字片段，顺序与渲染顺序一致。
 *
 * @param codeText 代码块当前画出来的那一份（折叠时为前几行、展开后为全文），由代码块渲染时回报；
 *   null = 取默认值（可折叠的块按折叠态算）。
 */
internal fun selectablePiecesOf(
    block: MdBlock,
    citations: List<CitationSource> = emptyList(),
    live: Boolean = false,
    codeText: String? = null,
): List<CopyPiece> = when (block) {
    is MdBlock.Heading -> listOf(CopyPiece(mdInline(block.text, citations).text))
    is MdBlock.Paragraph -> listOf(
        CopyPiece(
            if (live) {
                // 与 mdLiveParagraph 同一条管线：预测模式下行内解析的文字可能与稳定模式不同
                mdRuns(block.text, predict = true, citations = citations).joinToString("") { it.text }
            } else {
                mdInline(block.text, citations).text
            },
        ),
    )
    is MdBlock.Quote -> listOf(CopyPiece(mdInline(block.text, citations).text))
    // 列表的符号 / 序号与每一项正文各是一个可选文本节点；项与项之间换行，
    // 符号与正文之间补一个空格（与「复制整条」的 `"• " + 正文` 旧口径一致）
    is MdBlock.Bullet -> buildList {
        block.items.forEachIndexed { index, item ->
            add(CopyPiece("•", breakBefore = if (index == 0) "" else "\n"))
            add(CopyPiece(mdInline(item, citations).text, breakBefore = " "))
        }
    }
    is MdBlock.Ordered -> buildList {
        block.items.forEachIndexed { index, item ->
            add(CopyPiece("${index + 1}.", breakBefore = if (index == 0) "" else "\n"))
            add(CopyPiece(mdInline(item, citations).text, breakBefore = " "))
        }
    }
    // 表格按表头行、数据行的格子顺序排；同行两格之间制表符，换行另起一行
    is MdBlock.Table -> buildList {
        block.header.forEachIndexed { index, cell ->
            add(CopyPiece(mdInline(cell, citations).text, breakBefore = if (index == 0) "" else "\t"))
        }
        block.rows.forEach { row ->
            row.forEachIndexed { index, cell ->
                add(CopyPiece(mdInline(cell, citations).text, breakBefore = if (index == 0) "\n" else "\t"))
            }
        }
    }
    is MdBlock.Code -> listOf(
        CopyPiece(codeText ?: if (shouldFoldCode(block.code)) foldCodeHead(block.code) else block.code),
    )
    is MdBlock.Math -> listOf(CopyPiece(block.latex))
    // 图片不产生可选文字（失败占位的提示文字在选择态不登记）；分割线没有字
    is MdBlock.Image, is MdBlock.Divider -> emptyList()
}

/**
 * 展开的思考栏在选择态里提供的可选文字片段：一个思考段落一个块，搜索/浏览行不提供可选文字
 * （渲染侧用 `DisableSelection` 把它们排除在选择登记之外）。
 *
 * 为什么和正文一样按「块」喂给修补器：`SelectionContainer` 里多个 `Text` 节点被一起选中时
 * 系统直接把各段文字首尾相接，不在节点之间补换行。思考段落在界面上一段一行（14dp 间距），
 * 两段一起选必须补回换行，所以每段作为一个块，块间由 [crossBlockSelectionText] 补 `\n`；
 * 段落内部的换行原样保留。
 *
 * 文字与渲染同源：最后一段在流式期间走 `mdRuns(predict = true)`（[thinkTextLive] 同一条判据），
 * 其余走 `mdInline`；思考不带引用角标（渲染侧 `mdInline` 不传 citations）。
 */
internal fun thinkSelectablePieces(slots: List<ThinkSlot>, streaming: Boolean): List<List<CopyPiece>> {
    val textTotal = slots.count { it is ThinkSlot.Text }
    var textAt = -1
    val out = ArrayList<List<CopyPiece>>()
    slots.forEach { slot ->
        if (slot is ThinkSlot.Text) {
            textAt++
            val text = if (thinkTextLive(streaming, textAt, textTotal)) {
                mdRuns(slot.segment.text, predict = true).joinToString("") { it.text }
            } else {
                mdInline(slot.segment.text).text
            }
            out += listOf(CopyPiece(text))
        }
    }
    return out
}

/**
 * 代码块当前画出来的文字，按块 key 报告给跨段复制的重建逻辑（折叠/展开始终以画面为准）。
 * null = 不在原地选择的合并组里（不在选择态时不收集）。
 */
internal val LocalCodeDisplayTexts = staticCompositionLocalOf<MutableMap<String, String>?> { null }

/**
 * 原来的剪贴板入口（没被 [CrossBlockClipboard] 包住的那一个）。
 *
 * 块内自己的「复制代码」这类按钮不属于选区复制，写剪贴板时不走补分隔的修整；
 * 块渲染从这取原始入口。
 */
internal val LocalBaseClipboard = staticCompositionLocalOf<ClipboardManager?> { null }

/** 包住系统剪贴板的写入口：只有「系统选择容器复制选区」写进来的文字会被补分隔。 */
internal class CrossBlockClipboard(
    private val base: ClipboardManager,
    private val fixer: CrossBlockCopyFixer,
) : ClipboardManager {
    override fun getText(): AnnotatedString? = base.getText()

    override fun setText(annotatedString: AnnotatedString) {
        base.setText(AnnotatedString(fixer.fix(annotatedString.text)))
    }
}
