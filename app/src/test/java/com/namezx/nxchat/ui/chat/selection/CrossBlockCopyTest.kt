package com.namezx.nxchat.ui.chat.selection

import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.archive.ToolRound
import com.namezx.nxchat.markdown.MdBlock
import com.namezx.nxchat.ui.chat.ThinkSegment
import com.namezx.nxchat.ui.chat.ThinkSlot

/**
 * 跨段选择复制的文字修补与「每个块提供哪些可选文字片段」。
 *
 * 为什么单独测：同一个选择容器里的多个 Text 被系统拼出来的选区文字节点之间什么都没有，
 * 两段一起选会粘成一段、列表几项会粘成一串；修补是纯文字规则（比对整组可选文字、只在选区
 * 真正跨过的边界补分隔），用纯函数钉住就不会因为某个块的渲染顺序改了就悄悄把字插错地方。
 */
class CrossBlockCopyTest {

    private fun textPieces(vararg blocks: List<String>): List<List<CopyPiece>> =
        blocks.map { block -> block.map { CopyPiece(it) } }

    private fun piece(text: String, breakBefore: String = "") = CopyPiece(text, breakBefore)

    private class FakeClipboard : ClipboardManager {
        var clip: AnnotatedString? = null
        override fun getText(): AnnotatedString? = clip
        override fun setText(annotatedString: AnnotatedString) {
            clip = annotatedString
        }
    }

    // ---- 块边界补换行 ----

    @Test
    fun `从第一段中间选到第二段中间时在块边界补换行`() {
        val pieces = textPieces(listOf("第一段"), listOf("第二段"))
        assertEquals("一段\n第二", crossBlockSelectionText(pieces, "一段第二"))
    }

    @Test
    fun `只选一个块内部不补换行`() {
        val pieces = textPieces(listOf("第一段"), listOf("第二段"))
        assertEquals("第一", crossBlockSelectionText(pieces, "第一"))
        assertEquals("第二段", crossBlockSelectionText(pieces, "第二段"))
    }

    @Test
    fun `选到块尾但没选下一块不补换行`() {
        val pieces = textPieces(listOf("第一段"), listOf("第二段"))
        assertEquals("第一段", crossBlockSelectionText(pieces, "第一段"))
    }

    @Test
    fun `从下一块开头选起不补换行`() {
        val pieces = textPieces(listOf("第一段"), listOf("第二段"))
        assertEquals("第二段", crossBlockSelectionText(pieces, "第二段"))
    }

    @Test
    fun `连续三块每处边界各补一个换行`() {
        val pieces = textPieces(listOf("一"), listOf("二"), listOf("三"))
        assertEquals("一\n二\n三", crossBlockSelectionText(pieces, "一二三"))
    }

    @Test
    fun `没有可选文字的块不重复补换行`() {
        val pieces = textPieces(listOf("一"), emptyList(), listOf("二"))
        assertEquals("一\n二", crossBlockSelectionText(pieces, "一二"))
    }

    @Test
    fun `跨列表项与块边界都补换行_以及列表符号后的空格`() {
        // 列表块：项与项之间换行、符号与正文之间补空格；与下一段之间仍是换行
        val pieces = listOf(
            listOf(piece("•"), piece("甲", " "), piece("•", breakBefore = "\n"), piece("乙", " ")),
            listOf(piece("丙")),
        )
        // 从第一项的正文一直选到下一段：既跨过列表项边界，也跨过块边界
        assertEquals("甲\n• 乙\n丙", crossBlockSelectionText(pieces, "甲•乙丙"))
        assertEquals("• 甲\n• 乙\n丙", crossBlockSelectionText(pieces, "•甲•乙丙"))
    }

    @Test
    fun `表格同行格子补制表符_换行补换行`() {
        val pieces = listOf(
            listOf(
                piece("A"),
                piece("B", breakBefore = "\t"),
                piece("1", breakBefore = "\n"),
                piece("2", breakBefore = "\t"),
            ),
        )
        assertEquals("A\tB\n1\t2", crossBlockSelectionText(pieces, "AB12"))
        assertEquals("B\n1", crossBlockSelectionText(pieces, "B1"))
        assertEquals("A", crossBlockSelectionText(pieces, "A"))
    }

    @Test
    fun `列表块内选全部项时项间换行且符号后补空格`() {
        val pieces = listOf(
            listOf(
                piece("•"), piece("甲", " "),
                piece("•", breakBefore = "\n"), piece("乙", " "),
            ),
        )
        assertEquals("• 甲\n• 乙", crossBlockSelectionText(pieces, "•甲•乙"))
        assertEquals("甲", crossBlockSelectionText(pieces, "甲"))
        // 只从正文开头选：不补前导空格
        assertEquals("甲\n• 乙", crossBlockSelectionText(pieces, "甲•乙"))
    }

    @Test
    fun `块内部本来的换行保留不动`() {
        val pieces = textPieces(listOf("第一行\n第二行"), listOf("第三行"))
        assertEquals("第二行\n第三行", crossBlockSelectionText(pieces, "第二行第三行"))
    }

    @Test
    fun `找不到选区文字时原样返回不猜`() {
        val pieces = textPieces(listOf("第一段"), listOf("第二段"))
        assertEquals("不在里面的字", crossBlockSelectionText(pieces, "不在里面的字"))
        assertEquals("", crossBlockSelectionText(pieces, ""))
    }

    // ---- 每个块实际提供的可选文字片段 ----

    @Test
    fun `段落与标题按渲染后的行内文字算`() {
        assertEquals(
            listOf(piece("看 重点 和 code")),
            selectablePiecesOf(MdBlock.Paragraph("看 **重点** 和 `code`")),
        )
        assertEquals(listOf(piece("标题")), selectablePiecesOf(MdBlock.Heading(2, "标题")))
        assertEquals(listOf(piece("引用")), selectablePiecesOf(MdBlock.Quote("引用")))
    }

    @Test
    fun `列表的符号序号与每项正文各成一个片段_项间换行_符号与正文间空格`() {
        assertEquals(
            listOf(piece("•"), piece("甲", " "), piece("•", "\n"), piece("乙", " ")),
            selectablePiecesOf(MdBlock.Bullet(listOf("甲", "乙"))),
        )
        assertEquals(
            listOf(piece("1."), piece("甲", " "), piece("2.", "\n"), piece("乙", " ")),
            selectablePiecesOf(MdBlock.Ordered(listOf("甲", "乙"))),
        )
    }

    @Test
    fun `表格按表头行数据行的格子顺序排片段_同行制表符换行换行`() {
        val pieces = selectablePiecesOf(
            MdBlock.Table(header = listOf("A", "B"), rows = listOf(listOf("1", "2"), listOf("3", "4"))),
        )
        assertEquals(
            listOf(
                piece("A"),
                piece("B", "\t"),
                piece("1", "\n"),
                piece("2", "\t"),
                piece("3", "\n"),
                piece("4", "\t"),
            ),
            pieces,
        )
    }

    @Test
    fun `代码块用画面上的那一份_折叠时只算前几行`() {
        val code = (1..20).joinToString("\n") { "line$it" }
        val defaultPieces = selectablePiecesOf(MdBlock.Code("kotlin", code))
        assertEquals(15, defaultPieces.single().text.lines().size)
        val expanded = selectablePiecesOf(MdBlock.Code("kotlin", code), codeText = code)
        assertEquals(listOf(piece(code)), expanded)
    }

    @Test
    fun `公式取 latex_图片与分割线不提供可选文字`() {
        assertEquals(listOf(piece("x^2")), selectablePiecesOf(MdBlock.Math("x^2")))
        assertEquals(emptyList<CopyPiece>(), selectablePiecesOf(MdBlock.Image("图", "https://example.com/a.png")))
        assertEquals(emptyList<CopyPiece>(), selectablePiecesOf(MdBlock.Divider))
    }

    @Test
    fun `流式段落的文字与预测模式行内解析一致`() {
        val pieces = selectablePiecesOf(MdBlock.Paragraph("看 **重点"), live = true)
        assertEquals(1, pieces.size)
        assertTrue(pieces.single().text.contains("看"))
    }

    // ---- 思考栏（展开时可选的思考段落）----

    @Test
    fun `思考栏可选文字只取思考段落_搜索浏览行不提供片段`() {
        val slots = listOf(
            ThinkSlot.Text(ThinkSegment(0, "第一段 **粗**"), first = true),
            ThinkSlot.Search(ToolRound(queries = listOf("q"), hitCount = 2, searchBlock = 1)),
            ThinkSlot.Browse(ToolRound(pageCount = 1, browseBlock = 2)),
            ThinkSlot.Text(ThinkSegment(9, "第二段"), first = false),
        )
        val pieces = thinkSelectablePieces(slots, streaming = false)
        // 两段思考各一块；夹在中间的搜索 / 浏览行不产生可选文字
        assertEquals(2, pieces.size)
        assertEquals(listOf(piece("第一段 粗")), pieces[0])
        assertEquals(listOf(piece("第二段")), pieces[1])
    }

    @Test
    fun `多段思考之间连续选时在段边界补换行_段内不补`() {
        val slots = listOf(
            ThinkSlot.Text(ThinkSegment(0, "第一段"), first = true),
            ThinkSlot.Search(ToolRound(queries = listOf("q"), hitCount = 1, searchBlock = 1)),
            ThinkSlot.Text(ThinkSegment(3, "第二段"), first = false),
            ThinkSlot.Text(ThinkSegment(6, "第三行"), first = false),
        )
        val pieces = thinkSelectablePieces(slots, streaming = false)
        // 跨段连续选：每处段边界各补一个换行（与正文跨块口径一致）
        assertEquals("第一段\n第二段", crossBlockSelectionText(pieces, "第一段第二段"))
        assertEquals("段\n第二段\n第", crossBlockSelectionText(pieces, "段第二段第"))
        // 只在一段内部选：不补
        assertEquals("第一段", crossBlockSelectionText(pieces, "第一段"))
        assertEquals("二段", crossBlockSelectionText(pieces, "二段"))
        // 段内本来就有换行时原样保留
        val multiline = thinkSelectablePieces(
            listOf(
                ThinkSlot.Text(ThinkSegment(0, "第一行\n第二行"), first = true),
                ThinkSlot.Text(ThinkSegment(8, "下一段"), first = false),
            ),
            streaming = false,
        )
        assertEquals("第二行\n下一段", crossBlockSelectionText(multiline, "第二行下一段"))
    }

    @Test
    fun `思考栏流式最后一段与渲染同一条预测解析`() {
        val slots = listOf(
            ThinkSlot.Text(ThinkSegment(0, "已完成 **一段**"), first = true),
            ThinkSlot.Text(ThinkSegment(9, "还在写 **未闭合"), first = false),
        )
        val pieces = thinkSelectablePieces(slots, streaming = true)
        assertEquals(listOf(piece("已完成 一段")), pieces[0])
        assertEquals(1, pieces[1].size)
        assertTrue(pieces[1].single().text.startsWith("还在写 "))
        assertTrue(pieces[1].single().text.contains("未闭合"))
    }

    // ---- 剪贴板入口 ----

    @Test
    fun `跨块剪贴板按块边界补换行_其余读写透传`() {
        val base = FakeClipboard()
        val fixer = CrossBlockCopyFixer().apply {
            blocks = textPieces(listOf("第一段"), listOf("第二段"))
        }
        val clipboard = CrossBlockClipboard(base, fixer)
        clipboard.setText(AnnotatedString("一段第二"))
        assertEquals("一段\n第二", base.clip?.text)
        assertEquals(base.clip, clipboard.getText())
    }
}
