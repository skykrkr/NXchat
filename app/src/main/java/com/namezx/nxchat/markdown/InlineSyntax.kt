package com.namezx.nxchat.markdown

/**
 * 行内 Markdown 的语法切片：只认语法、只吐纯数据，不碰 Compose。
 *
 * 为什么单独一个文件：行内解析是「哪些字是粗体 / 哪段是链接 / 哪段是公式」的判断，
 * 而样式怎么画是 UI 的事。把它做成纯函数，流式与非流式两条渲染路径共用同一份判断，
 * 也让它能在 JVM 单测里直接断言（不需要跑 Android）。
 *
 * 支持：**粗体**、*斜体*、`代码`、[文字](url)、<自动链接>、![alt](url)、$行内公式$、
 * 以及正文里的引用角标 `[citation:N]`、兼容模型写出的带行号形态 `[citation:N+Lm]` 与
 * `【N+Lm】`（收成 [InlineSeg.Citation]，只取来源序号，不当文字画）。
 */
sealed interface InlineSeg {
    data class Text(val text: String) : InlineSeg
    data class Bold(val text: String) : InlineSeg
    data class Italic(val text: String) : InlineSeg
    data class Code(val text: String) : InlineSeg

    /** 链接：label 是可见文字，url 是目标。url 为空串表示语法没闭合（只画文字、不可点）。 */
    data class Link(val label: String, val url: String) : InlineSeg

    /** 行内图片：alt 是可见文字，url 同上。独占一行的图片不经过这里，走 MdBlock.Image。 */
    data class Image(val alt: String, val url: String) : InlineSeg

    /** 公式：tex 已去掉 `$`，渲染时不再出现美元符。 */
    data class Math(val tex: String) : InlineSeg

    /**
     * 引用角标：[index] 就是来源序号 N（1 基），指向**本条消息**来源表的第 N 条来源。
     *
     * 服务端用结构化 `citations_delta` 下发引用，客户端按当前来源表在正文块末尾写入
     * `[citation:N]`；模型或兜底也可能直接写出带行号的 `【N+Lm】` / `[citation:N+Lm]`，
     * 这里一律只保留来源序号 N（行号不进数据）。
     *
     * 为什么要在语法层认出来：它是写进正文的一个标记，不是给人读的源码，
     * 与链接/公式同级——先把整段收成一个片段，渲染层才知道「这几个字符是一颗角标」，
     * 既不会把 `[citation:3]` 当成 [文字] 那种半截链接，也不会让它进纯文本/复制结果。
     */
    data class Citation(val index: Int) : InlineSeg
}

object InlineSyntax {
    /** 反斜杠转义只对这几个符号生效，其余反斜杠原样保留（路径里常有）。 */
    private const val ESCAPABLE = "\\`*_$[]()<>!~"

    /** `[1]`、`[12]` 这类引用角标按原样显示，不当链接预测，否则流式时角标会先掉括号。 */
    private val CITATION = Regex("^\\d{1,3}$")

    /**
     * 正文里的引用标记：`[citation:N]`，并兼容模型写出的带行号形态 `[citation:N+Lm]`。
     *
     * 正文里的引用标记使用 `[citation:N]` 这个字面形状。N 是来源表里的序号，最多 6 位；
     * 行号只用来标出模型引用的行，角标数据里不保留。
     */
    private val CITATION_MARK = Regex("^citation:(\\d{1,6})(?:\\+L\\d{1,9})?$")

    /**
     * 全角方括号的引用标记：`【N+Lm】`（如 `【3+L14】`）。
     *
     * 服务端不认这种形状，模型自己写出时会原样漏进正文；这里只取来源序号 N（1–6 位），
     * 行号不进数据。形状不符的（如 `【3+14】`）照常当普通文字。
     */
    private val WIDE_CITATION_MARK = Regex("^(\\d{1,6})\\+L\\d{1,9}$")

    /**
     * 流式时还没闭合的半截标记：`[citation:`、`[citation:12`、`[citation:3+L`。
     *
     * 命中就整段先不画——角标是一颗整体元素，半截源码闪一下再变成数字很难看；
     * 反过来，若把 `[citation:` 当普通文字画出来，那一瞬间正文里就出现源码了。
     */
    private val CITATION_PREFIX = Regex("^citation(?::\\d{0,6}(?:\\+(?:L\\d{0,9})?)?)?$")

    /** 流式时还没闭合的全角方括号半截：`【`、`【3`、`【3+`、`【3+L`、`【3+L1`。 */
    private val WIDE_CITATION_PREFIX = Regex("^\\d{0,6}(?:\\+(?:L\\d*)?)?$")

    /** 自动链接：带协议头的整串，或「看着像域名」的裸串（`<example.com/a>` 这种写法很常见）。 */
    private val AUTOLINK = Regex("^(?:https?://|mailto:|tel:)\\S+$|^[\\w-]+(?:\\.[\\w-]+)*\\.[A-Za-z]{2,}(?:[/?#]\\S*)?$")

    /**
     * 切成片段序列。
     *
     * @param predict 流式尾部预测开关：true 时把**未闭合的**粗体与行内代码提前按已闭合渲染
     *   （只对这两类做预测）；false 时退回字面量，
     *   避免一段普通文字里的孤立反引号把后半段全变成代码。
     *
     * 链接 / 图片 / 公式三类在两种模式下都**不吐源码**：没闭合就只保留人能读的部分
     * （标签文字、公式内容），把 `[`、`](`、半个 URL、`$` 全部丢掉。
     *
     * 引用角标 `[citation:N]`、`[citation:N+Lm]`、`【N+Lm】` 整段收成 [InlineSeg.Citation]；
     * 流式预测（[predict] 为 true）下还没闭合的半截标记先不画（见 [CITATION_PREFIX] 与
     * [WIDE_CITATION_PREFIX]），非预测模式照常保留原文。
     */
    fun scan(text: String, predict: Boolean = false): List<InlineSeg> = scanInternal(text, predict, null)

    /**
     * 正文里会被 [scan] 收成 [InlineSeg.Citation] 的标记在原文中的区间（首尾都含）。
     *
     * 与 [scan] 共用同一套扫描：转义后的 `\[citation:3\]`、行内代码里的同类字面都不算；
     * 供原文复制时只删这些区间、其余字符逐个保留。
     */
    internal fun citationRanges(text: String): List<IntRange> {
        val out = ArrayList<IntRange>(4)
        scanInternal(text, predict = false, citations = out)
        return out
    }

    private fun scanInternal(
        text: String,
        predict: Boolean,
        citations: MutableList<IntRange>?,
    ): List<InlineSeg> {
        val out = ArrayList<InlineSeg>(8)
        val buf = StringBuilder()
        fun flush() {
            if (buf.isNotEmpty()) {
                out += InlineSeg.Text(buf.toString())
                buf.setLength(0)
            }
        }
        fun lineEndFrom(from: Int): Int {
            val nl = text.indexOf('\n', from)
            return if (nl < 0) text.length else nl
        }

        val n = text.length
        var i = 0
        while (i < n) {
            val c = text[i]
            val lineEnd = lineEndFrom(i)

            // 转义：\$ 就是钱，不是公式
            if (c == '\\' && i + 1 < n && ESCAPABLE.indexOf(text[i + 1]) >= 0) {
                buf.append(text[i + 1])
                i += 2
                continue
            }

            // 图片 ![alt](url)
            if (c == '!' && i + 1 < n && text[i + 1] == '[') {
                val close = indexIn(text, i + 2, ']', lineEnd)
                if (close >= 0 && close + 1 < n && text[close + 1] == '(') {
                    val alt = text.substring(i + 2, close)
                    val rp = indexIn(text, close + 2, ')', lineEnd)
                    if (rp >= 0) {
                        flush()
                        out += InlineSeg.Image(alt, text.substring(close + 2, rp).trim())
                        i = rp + 1
                    } else {
                        // 没闭合：只留 alt，丢掉半个 URL
                        flush()
                        out += InlineSeg.Image(alt, "")
                        i = lineEnd
                    }
                    continue
                }
                buf.append(c)
                i++
                continue
            }

            // 链接 [文字](url)
            if (c == '[') {
                val close = indexIn(text, i + 1, ']', lineEnd)
                // 引用角标 [citation:N]：整段收成一个片段，先于链接判断——
                // 它既不是链接（没有后面的 `(url)`），也不该按普通文字原样画出来。
                if (close >= 0) {
                    val cited = CITATION_MARK.matchEntire(text.substring(i + 1, close))
                    if (cited != null) {
                        flush()
                        citations?.add(i..close)
                        out += InlineSeg.Citation(cited.groupValues[1].toInt())
                        i = close + 1
                        continue
                    }
                } else if (predict && CITATION_PREFIX.matches(text.substring(i + 1, lineEnd))) {
                    // 流式时还没等到 `]`：这半截源码先不画，等闭合再变成角标（见 CITATION_PREFIX）
                    i = lineEnd
                    continue
                }
                if (close >= 0 && close + 1 < n && text[close + 1] == '(') {
                    val label = text.substring(i + 1, close)
                    val rp = indexIn(text, close + 2, ')', lineEnd)
                    if (rp >= 0) {
                        flush()
                        out += InlineSeg.Link(label, text.substring(close + 2, rp).trim())
                        i = rp + 1
                    } else {
                        flush()
                        out += InlineSeg.Link(label, "")
                        i = lineEnd
                    }
                    continue
                }
                if (close >= 0) {
                    val label = text.substring(i + 1, close)
                    // 流式时 `[文字]` 还可能是链接的前半截；引用角标除外
                    if (predict && label.isNotEmpty() && !CITATION.matches(label)) {
                        flush()
                        out += InlineSeg.Link(label, "")
                    } else {
                        buf.append('[').append(label).append(']')
                    }
                    i = close + 1
                    continue
                }
                // 还没等到 `]`：预测模式下先不画这个左括号
                if (!predict) buf.append(c)
                i++
                continue
            }

            // 全角方括号引用标记 【N+Lm】：模型写出的行号式引用，只取来源序号
            if (c == '【') {
                val close = indexIn(text, i + 1, '】', lineEnd)
                if (close >= 0) {
                    val cited = WIDE_CITATION_MARK.matchEntire(text.substring(i + 1, close))
                    if (cited != null) {
                        flush()
                        citations?.add(i..close)
                        out += InlineSeg.Citation(cited.groupValues[1].toInt())
                        i = close + 1
                        continue
                    }
                } else if (predict && WIDE_CITATION_PREFIX.matches(text.substring(i + 1, lineEnd))) {
                    // 流式时还没等到 `】`：这半截先不画，等闭合再变成角标
                    i = lineEnd
                    continue
                }
                buf.append(c)
                i++
                continue
            }

            // 自动链接 <https://…>
            if (c == '<') {
                val gt = indexIn(text, i + 1, '>', lineEnd)
                if (gt > i + 1) {
                    val inner = text.substring(i + 1, gt)
                    if (AUTOLINK.matches(inner)) {
                        flush()
                        out += InlineSeg.Link(inner, inner)
                        i = gt + 1
                        continue
                    }
                }
                buf.append(c)
                i++
                continue
            }

            // 公式 $$…$$（行内出现时也认）与 $…$
            if (c == '$') {
                if (i + 1 < n && text[i + 1] == '$') {
                    val body = i + 2
                    val end = text.indexOf("$$", body)
                    if (end >= 0) {
                        flush()
                        out += InlineSeg.Math(text.substring(body, end).trim())
                        i = end + 2
                    } else {
                        flush()
                        out += InlineSeg.Math(text.substring(body, lineEndFrom(body)).trim())
                        i = lineEndFrom(body)
                    }
                    continue
                }
                val next = if (i + 1 < n) text[i + 1] else ' '
                // 开括号后不能是空白，也不能是数字：`$5` 是价钱不是公式
                if (!next.isWhitespace() && !next.isDigit()) {
                    val close = closingDollar(text, i + 1, lineEnd)
                    if (close > i + 1) {
                        flush()
                        out += InlineSeg.Math(text.substring(i + 1, close))
                        i = close + 1
                    } else {
                        // 未闭合：本行剩下的内容仍按公式画，但绝不出现 `$`
                        flush()
                        out += InlineSeg.Math(text.substring(i + 1, lineEnd))
                        i = lineEnd
                    }
                    continue
                }
                buf.append(c)
                i++
                continue
            }

            // 粗体 **…**
            if (c == '*' && i + 1 < n && text[i + 1] == '*') {
                val end = text.indexOf("**", i + 2)
                if (end > i + 1) {
                    flush()
                    out += InlineSeg.Bold(text.substring(i + 2, end))
                    i = end + 2
                    continue
                }
                if (predict) {
                    flush()
                    out += InlineSeg.Bold(text.substring(i + 2, lineEnd))
                    i = lineEnd
                    continue
                }
                buf.append("**")
                i += 2
                continue
            }

            // 行内代码 `…`
            if (c == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i && end <= lineEnd) {
                    flush()
                    out += InlineSeg.Code(text.substring(i + 1, end))
                    i = end + 1
                    continue
                }
                if (predict) {
                    flush()
                    out += InlineSeg.Code(text.substring(i + 1, lineEnd))
                    i = lineEnd
                    continue
                }
                buf.append(c)
                i++
                continue
            }

            // 斜体 *…*
            if (c == '*') {
                val end = text.indexOf('*', i + 1)
                if (end > i && end <= lineEnd) {
                    flush()
                    out += InlineSeg.Italic(text.substring(i + 1, end))
                    i = end + 1
                    continue
                }
                buf.append(c)
                i++
                continue
            }

            buf.append(c)
            i++
        }
        flush()
        return out
    }

    /** 限定在本行内找字符，避免跨行把下一段吞掉。 */
    private fun indexIn(text: String, from: Int, ch: Char, lineEnd: Int): Int {
        if (from > lineEnd) return -1
        val p = text.indexOf(ch, from)
        return if (p in 0..lineEnd) p else -1
    }

    /**
     * 找公式的收尾 `$`：前一个字符不能是空白（`$a $` 不算），后面紧跟数字也不算
     * （`$x$5` 更像「公式后面接了个数」而不是「$5 是金额」——这里宁可保守）。
     */
    private fun closingDollar(text: String, from: Int, lineEnd: Int): Int {
        var j = from
        while (j < lineEnd) {
            if (text[j] == '$') {
                val prevSpace = j == from || text[j - 1].isWhitespace()
                val nextDigit = j + 1 < text.length && text[j + 1].isDigit()
                if (!prevSpace && !nextDigit) return j
            }
            j++
        }
        return -1
    }

    /** 链接目标是否值得交给浏览器打开（其余一律不响应，避免 intent 炸掉）。 */
    fun isOpenable(url: String): Boolean {
        if (url.isEmpty()) return false
        val lower = url.lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("mailto:") || lower.startsWith("tel:")
    }

    /** 缺协议头的链接补成 https：模型常写 `[官网](example.com)`。 */
    fun normalizeUrl(url: String): String {
        val u = url.trim()
        if (u.isEmpty()) return u
        val lower = u.lowercase()
        return when {
            lower.startsWith("http://") || lower.startsWith("https://") ||
                lower.startsWith("mailto:") || lower.startsWith("tel:") -> u
            // 站内锚点原样返回，交给上层忽略
            u.startsWith("#") -> u
            u.startsWith("//") -> "https:$u"
            else -> "https://$u"
        }
    }
}
