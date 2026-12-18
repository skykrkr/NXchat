package com.namezx.nxchat.ui.chat.selection

import com.namezx.nxchat.markdown.InlineSeg
import com.namezx.nxchat.markdown.InlineSyntax
import com.namezx.nxchat.markdown.MarkdownParser
import com.namezx.nxchat.markdown.MdBlock

/**
 * 消息正文 → **纯文本**（去 markdown 标记），给原地选择的「复制整条」用。
 *
 * 为什么复制整条要先转一遍，而不是直接写原来那串：屏幕上看到的是渲染后的字，
 * 复制走的东西也该是同一批字。原文里的 `**`、`###`、`![]()`、``` ``` 粘到别处都是脏数据；
 * 引用角标 `[citation:3]` 更要抹掉（设计约定）——它与「全选后复制」拿到的一致，
 * 所以「复制整条」是全选的等效替代。
 *
 * 为什么复用 `markdown/` 那两个解析器而不是新写正则：块级切分（段落 / 代码 / 表格 / 公式 /
 * 图片）与行内切分（粗体 / 链接 / 公式 / 图文）已经有唯一一条路径，
 * 这里再写一套正则，两套判定迟早会给出不同结果（比如 `$5` 到底是不是公式）。
 * 本类只做「把切片摊平成文字」，不做语法判断。
 *
 * 这是纯函数，不碰 Compose / Android，单测直接断言（见 `TextSelectionPlainTextTest`）。
 */
internal object MarkdownPlainText {

    /**
     * @return 可直接写进剪贴板的纯文本；块与块之间空一行（读起来分得清段落）。
     *   空块（分隔线、解析出的空段）直接跳过，不留空行。
     */
    fun of(src: String): String {
        // 引用角标不在这里单独做正则：`InlineSyntax.scan` 已经把 `[citation:N]` 收成
        // [InlineSeg.Citation]，下面 [inline] 里整段丢掉即可——语法判定只留一条路径。
        val blocks = MarkdownParser.parse(src)
        val out = ArrayList<String>(blocks.size)
        for (block in blocks) {
            val text = blockText(block)
            if (text.isNotBlank()) out += text
        }
        return out.joinToString("\n\n")
    }

    /** 单个块的纯文本。表格按「列 | 列」摊平；图片给地址（纯文本里只有地址还能用）。 */
    private fun blockText(block: MdBlock): String = when (block) {
        is MdBlock.Heading -> inline(block.text, 0)
        is MdBlock.Paragraph -> inline(block.text, 0)
        is MdBlock.Quote -> inline(block.text, 0)
        // 代码整段原样保留：围栏标记去掉，代码本身一个字符都不许动
        is MdBlock.Code -> block.code.trimEnd('\n')
        is MdBlock.Bullet -> block.items
            .filter { it.isNotBlank() }
            .joinToString("\n") { "• " + inline(it, 0) }
        is MdBlock.Ordered -> block.items
            .filter { it.isNotBlank() }
            .mapIndexed { n, item -> "${n + 1}. " + inline(item, 0) }
            .joinToString("\n")
        is MdBlock.Table -> buildList {
            add(block.header.joinToString(" | ") { inline(it, 0) })
            for (row in block.rows) add(row.joinToString(" | ") { inline(it, 0) })
        }.joinToString("\n")
        // 分隔线在纯文本里没有意义，丢掉（留着会变成一串减号被选中复制走）
        MdBlock.Divider -> ""
        // 公式：保留 latex 本身（去掉 `$$`），用户选中后拿去搜 / 拿去问都是这个
        is MdBlock.Math -> block.latex.trim()
        is MdBlock.Image -> block.url.ifEmpty { block.alt }
    }

    /**
     * 行内片段摊平成文字。
     *
     * @param depth 链接标签里还可能有粗体（`[**粗**](url)`），最多递归三层；
     *   超过就当普通文字，避免畸形输入把栈打穿。
     */
    private fun inline(text: String, depth: Int): String =
        InlineSyntax.scan(text).joinToString("") { seg ->
            when (seg) {
                is InlineSeg.Text -> seg.text
                is InlineSeg.Bold -> seg.text
                is InlineSeg.Italic -> seg.text
                is InlineSeg.Code -> seg.text
                is InlineSeg.Math -> seg.tex
                // 引用角标在纯文本里没有落点：屏幕上是角标，粘出去是「3」没有意义，整颗丢掉
                is InlineSeg.Citation -> ""
                is InlineSeg.Link ->
                    if (seg.label.isEmpty()) seg.url
                    else if (depth >= 3) seg.label
                    else inline(seg.label, depth + 1)
                is InlineSeg.Image -> seg.alt.ifEmpty { seg.url }
            }
        }
}
