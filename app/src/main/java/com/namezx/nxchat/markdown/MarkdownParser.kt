package com.namezx.nxchat.markdown

/** 极简 Markdown 分块解析：够聊天场景用，流式半截文本也能解析。 */
sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Code(val lang: String, val code: String) : MdBlock
    data class Bullet(val items: List<String>) : MdBlock
    data class Ordered(val items: List<String>) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Table(val header: List<String>, val rows: List<List<String>>) : MdBlock
    data object Divider : MdBlock

    /** 独立公式 `$$…$$`：latex 已去掉两侧的 `$$`，渲染时不会再出现美元符。 */
    data class Math(val latex: String) : MdBlock

    /** 独占一行的图片 `![alt](url)`：交给 Coil 加载，不折成文字。 */
    data class Image(val alt: String, val url: String) : MdBlock
}

object MarkdownParser {
    /** 独占一行的图片：整行只有一个 `![alt](url)`（允许首尾空白）。 */
    private val IMAGE_LINE = Regex("^!\\[([^\\]]*)\\]\\(([^)\\s]*)\\)$")

    /** 图片行但还没写完：流式期间不画，等 `)` 出现再出图，避免半个地址被当图片去请求。 */
    private val IMAGE_LINE_OPEN = Regex("^!\\[([^\\]]*)\\]\\([^)]*$")

    fun parse(src: String): List<MdBlock> {
        val lines = src.replace("\r\n", "\n").split("\n")
        val out = mutableListOf<MdBlock>()
        var i = 0

        fun flushParagraph(buf: MutableList<String>) {
            if (buf.isEmpty()) return
            val text = buf.joinToString("\n").trim()
            buf.clear()
            if (text.isEmpty()) return
            out += splitInlineImages(text)
        }

        val para = mutableListOf<String>()

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            // 代码块
            if (trimmed.startsWith("```")) {
                flushParagraph(para)
                val lang = trimmed.removePrefix("```").trim()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    code.append(lines[i]).append('\n')
                    i++
                }
                i++ // 跳过结束围栏（流式时可能没有）
                out += MdBlock.Code(lang, code.toString().trimEnd('\n'))
                continue
            }

            // 独立公式：$$ 起头。单行 $$x$$ 与多行 $$ … $$ 都认。
            // 没闭合也照样出块（内容按原文画）：流式时若整段丢掉，公式会「闪现」；
            // 而 $$ 源码一旦落进段落，就会被当成正文原样吐出来，那才是要避免的。
            if (trimmed.startsWith("$$")) {
                flushParagraph(para)
                val after = trimmed.removePrefix("$$")
                val single = after.indexOf("$$")
                if (single >= 0) {
                    out += MdBlock.Math(after.substring(0, single).trim())
                    i++
                    continue
                }
                val body = StringBuilder(after)
                i++
                var closed = false
                while (i < lines.size) {
                    val cur = lines[i]
                    val at = cur.indexOf("$$")
                    if (at >= 0) {
                        if (at > 0) body.append(if (body.isEmpty()) "" else "\n").append(cur.substring(0, at))
                        i++
                        closed = true
                        break
                    }
                    body.append(if (body.isEmpty()) "" else "\n").append(cur)
                    i++
                }
                val latex = body.toString().trim()
                if (latex.isNotEmpty() || closed) out += MdBlock.Math(latex)
                continue
            }

            // 独立一行的图片
            val imageLine = IMAGE_LINE.matchEntire(trimmed)
            if (imageLine != null) {
                flushParagraph(para)
                out += MdBlock.Image(imageLine.groupValues[1].trim(), imageLine.groupValues[2].trim())
                i++
                continue
            }

            // 图片行没写完：整行先不画，等闭合
            if (IMAGE_LINE_OPEN.matches(trimmed)) {
                flushParagraph(para)
                i++
                continue
            }

            // 分隔线
            if (trimmed == "---" || trimmed == "***") {
                flushParagraph(para)
                out += MdBlock.Divider
                i++
                continue
            }

            // 标题
            val heading = Regex("^(#{1,4})\\s+(.*)$").find(trimmed)
            if (heading != null) {
                flushParagraph(para)
                out += MdBlock.Heading(heading.groupValues[1].length, heading.groupValues[2])
                i++
                continue
            }

            // 引用
            if (trimmed.startsWith(">")) {
                flushParagraph(para)
                val q = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    q += lines[i].trim().removePrefix(">").trim()
                    i++
                }
                out += MdBlock.Quote(q.joinToString("\n"))
                continue
            }

            // 表格：当前行含 |，且下一行是分隔行
            if (trimmed.contains("|") && i + 1 < lines.size && Regex("^\\|?[\\s:-]+\\|[\\s:|-]+$").containsMatchIn(lines[i + 1].trim())) {
                flushParagraph(para)
                val header = splitRow(trimmed)
                i += 2
                val rows = mutableListOf<List<String>>()
                while (i < lines.size && lines[i].trim().contains("|")) {
                    rows += splitRow(lines[i].trim())
                    i++
                }
                out += MdBlock.Table(header, rows)
                continue
            }

            // 无序列表
            if (Regex("^[-*+]\\s+").containsMatchIn(trimmed)) {
                flushParagraph(para)
                val items = mutableListOf<String>()
                while (i < lines.size && Regex("^[-*+]\\s+").containsMatchIn(lines[i].trim())) {
                    items += lines[i].trim().replaceFirst(Regex("^[-*+]\\s+"), "")
                    i++
                }
                out += MdBlock.Bullet(items)
                continue
            }

            // 有序列表
            if (Regex("^\\d+[.)]\\s+").containsMatchIn(trimmed)) {
                flushParagraph(para)
                val items = mutableListOf<String>()
                while (i < lines.size && Regex("^\\d+[.)]\\s+").containsMatchIn(lines[i].trim())) {
                    items += lines[i].trim().replaceFirst(Regex("^\\d+[.)]\\s+"), "")
                    i++
                }
                out += MdBlock.Ordered(items)
                continue
            }

            if (trimmed.isEmpty()) {
                flushParagraph(para)
                i++
                continue
            }

            para += line
            i++
        }
        flushParagraph(para)
        return out
    }

    /**
     * 围栏代码块在原文里的字符区间（首尾都含）：从开围栏所在行首到闭围栏行尾（含换行），
     * 没闭合时延续到文本末尾。
     *
     * 判定与 [parse] 一致：一行去掉首尾空白后以三个反引号开头即围栏。
     * 给需要逐字符保留原文的调用方用（[parse] 会裁掉首尾空白，无法还原原始换行与缩进）。
     */
    fun fencedCodeRanges(src: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        var pos = 0
        var open = -1
        while (pos <= src.length) {
            val nl = src.indexOf('\n', pos)
            val lineEnd = if (nl < 0) src.length else nl
            val line = src.substring(pos, lineEnd)
            if (line.trim().startsWith("```")) {
                if (open < 0) {
                    open = pos
                } else {
                    out += open until (if (nl < 0) src.length else nl + 1)
                    open = -1
                }
            }
            if (nl < 0) break
            pos = nl + 1
        }
        if (open >= 0) out += open until src.length
        return out
    }

    /**
     * 段落里夹着图片时按图片切开：前面是文字段、中间是图片块、后面接着文字段。
     *
     * 为什么在块层切而不是在行内画：行内渲染只能往 AnnotatedString 里塞字符串，
     * 图片需要自己的布局位（填满宽度、按比例定高、圆角裁切），塞进文字里就只能退化成链接。
     */
    private fun splitInlineImages(text: String): List<MdBlock> {
        val out = mutableListOf<MdBlock>()
        var last = 0
        for (m in IMAGE_INLINE.findAll(text)) {
            val before = text.substring(last, m.range.first).trim()
            if (before.isNotEmpty()) out += MdBlock.Paragraph(before)
            val alt = m.groupValues[1].trim()
            val url = m.groupValues[2].trim()
            if (url.isNotEmpty()) {
                out += MdBlock.Image(alt, url)
            } else if (alt.isNotEmpty()) {
                // `![]( )` 这种空地址：留着 alt 当普通文字，别丢内容
                out += MdBlock.Paragraph(alt)
            }
            last = m.range.last + 1
        }
        val tail = text.substring(last).trim()
        if (tail.isNotEmpty()) out += MdBlock.Paragraph(tail)
        if (out.isEmpty()) out += MdBlock.Paragraph(text)
        return out
    }

    private val IMAGE_INLINE = Regex("!\\[([^\\]]*)\\]\\(([^)\\s]+)\\)")

    private fun splitRow(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }
}
