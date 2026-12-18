package com.namezx.nxchat.markdown

/**
 * 原文复制用的清洗：只删引用标记源码，其余字符（含 Markdown 符号、换行、空白）逐个保留。
 *
 * 菜单「复制」与页脚复制图标按口径复制**原文**——`**`、`###`、列表符号、链接语法都留着，
 * 与「复制整条」（[com.namezx.nxchat.ui.chat.selection.MarkdownPlainText]）洗成纯文本不同。
 * 唯一要去掉的是引用角标源码：`[citation:N]`、`[citation:N+Lm]`、`【N+Lm】`。
 *
 * 引用判定只走 [InlineSyntax] 这一条路径，不另写正则：
 *  - 行内代码里的同类字面、转义写法 `\[citation:3\]`、普通 `[文字]` / `【3+14】` 都不算引用；
 *  - 围栏代码块整段不参与行内扫描（区间来自 [MarkdownParser.fencedCodeRanges]），逐字保留。
 *
 * 纯函数，不碰 Compose / Android。
 */
object CopyText {

    /**
     * @return 删掉引用标记后的原文；没有可删标记时与入参逐字符相同。
     */
    fun withoutCitations(src: String): String {
        val codeRanges = MarkdownParser.fencedCodeRanges(src)
        if (codeRanges.isEmpty()) return stripInline(src)
        val out = StringBuilder(src.length)
        var pos = 0
        for (range in codeRanges) {
            if (pos < range.first) out.append(stripInline(src.substring(pos, range.first)))
            out.append(src, range.first, range.last + 1)
            pos = range.last + 1
        }
        if (pos < src.length) out.append(stripInline(src.substring(pos)))
        return out.toString()
    }

    /** 对一段不含围栏代码的文本按 [InlineSyntax.citationRanges] 删区间。 */
    private fun stripInline(text: String): String {
        val ranges = InlineSyntax.citationRanges(text)
        if (ranges.isEmpty()) return text
        val out = StringBuilder(text.length)
        var pos = 0
        for (range in ranges) {
            out.append(text, pos, range.first)
            pos = range.last + 1
        }
        out.append(text, pos, text.length)
        return out.toString()
    }
}
