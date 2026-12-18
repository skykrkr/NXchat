package com.namezx.nxchat.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import com.namezx.nxchat.ui.theme.Palette

/**
 * 轻量代码高亮：深、浅各一套 token 色，跟着当前主题走。
 *
 * 深色（One Dark 系配色，设计取值）：
 *   关键字 #C678DD、字符串 #98C379、类型/类名 #E5C07B、数字 #D19A66、内置/函数 #61AFEF、注释 #5C6370。
 *
 * 浅色：按「同一批色相压暗」取值，底为代码块底色 #EDEDED，
 * 每个 token 对底色的对比度都 ≥ 4.5:1（见各行注释）。
 *
 * 只做「够用」的切分：注释、字符串、数字、关键字、类型名。不做语法分析，也不追求 100% 精确。
 */
object CodeHighlight {
    private val DarkKeyword = Color(0xFFC678DD)
    private val DarkString = Color(0xFF98C379)
    private val DarkType = Color(0xFFE5C07B)
    private val DarkNumber = Color(0xFFD19A66)
    private val DarkFunction = Color(0xFF61AFEF)
    private val DarkComment = Color(0xFF5C6370)
    private val DarkPlain = Color(0xFFABB2BF)

    /** 浅色：色相不动、明度压到深色系，对 #EDEDED 的对比度见括号。 */
    private val LightKeyword = Color(0xFF7B2FBE) // 5.99
    private val LightString = Color(0xFF2A7030) // 5.19
    private val LightType = Color(0xFF7A5600) // 5.68
    private val LightNumber = Color(0xFF9C4A10) // 5.27
    private val LightFunction = Color(0xFF2259A0) // 5.97
    private val LightComment = Color(0xFF61666C) // 4.95
    private val LightPlain = Color(0xFF1F1F1F) // 14.08

    val keyword: Color get() = if (Palette.isDark) DarkKeyword else LightKeyword
    val string: Color get() = if (Palette.isDark) DarkString else LightString
    val type: Color get() = if (Palette.isDark) DarkType else LightType
    val number: Color get() = if (Palette.isDark) DarkNumber else LightNumber
    val function: Color get() = if (Palette.isDark) DarkFunction else LightFunction
    val comment: Color get() = if (Palette.isDark) DarkComment else LightComment
    val plain: Color get() = if (Palette.isDark) DarkPlain else LightPlain

    private val KEYWORDS = setOf(
        // 通用 / Python
        "def", "class", "return", "if", "elif", "else", "for", "while", "in", "not", "and", "or",
        "import", "from", "as", "try", "except", "finally", "with", "lambda", "yield", "pass", "break",
        "continue", "raise", "global", "nonlocal", "assert", "del", "is", "None", "True", "False",
        "async", "await", "print",
        // Kotlin / Java / JS/TS
        "fun", "val", "var", "when", "object", "interface", "data", "sealed", "override", "private",
        "public", "internal", "protected", "package", "companion", "init", "null", "true", "false",
        "this", "super", "const", "let", "new", "typeof", "function", "export", "default", "extends",
        "implements", "abstract", "static", "void", "int", "long", "float", "double", "boolean",
        "char", "String", "throws", "throw", "catch", "switch", "case", "do", "instanceof",
    )

    private val TYPE_HINT = Regex("^[A-Z][A-Za-z0-9_]*$")

    /** 按语言给整段代码上色；无法识别的行当普通文本。 */
    fun highlight(code: String, lang: String): AnnotatedString = buildAnnotatedString {
        val hashComment = lang.lowercase() in setOf("python", "py", "sh", "bash", "yaml", "yml", "toml", "rb", "r")
        var i = 0
        val n = code.length
        val buf = StringBuilder()

        fun flush(color: Color? = null, bold: Boolean = false) {
            if (buf.isEmpty()) return
            val text = buf.toString()
            buf.clear()
            if (color == null) {
                append(text)
            } else {
                withStyle(SpanStyle(color = color, fontWeight = if (bold) FontWeight.Medium else FontWeight.Normal)) {
                    append(text)
                }
            }
        }

        while (i < n) {
            val c = code[i]

            // 行注释
            val isLineComment = (c == '#' && hashComment) || (c == '/' && i + 1 < n && code[i + 1] == '/')
            if (isLineComment) {
                flush()
                val end = code.indexOf('\n', i).let { if (it == -1) n else it }
                withStyle(SpanStyle(color = comment)) { append(code.substring(i, end)) }
                i = end
                continue
            }

            // 块注释
            if (c == '/' && i + 1 < n && code[i + 1] == '*') {
                flush()
                val end = code.indexOf("*/", i + 2).let { if (it == -1) n else it + 2 }
                withStyle(SpanStyle(color = comment)) { append(code.substring(i, end)) }
                i = end
                continue
            }

            // 字符串（三种引号都按普通字符串处理）
            if (c == '"' || c == '\'') {
                flush()
                val quote = c
                var j = i + 1
                while (j < n) {
                    if (code[j] == '\\') {
                        j += 2
                        continue
                    }
                    if (code[j] == quote) {
                        j++
                        break
                    }
                    if (code[j] == '\n') break
                    j++
                }
                withStyle(SpanStyle(color = string)) { append(code.substring(i, minOf(j, n))) }
                i = minOf(j, n)
                continue
            }

            // 数字
            if (c.isDigit()) {
                flush()
                var j = i
                while (j < n && (code[j].isLetterOrDigit() || code[j] == '.' || code[j] == '_')) j++
                withStyle(SpanStyle(color = number)) { append(code.substring(i, j)) }
                i = j
                continue
            }

            // 标识符 / 关键字
            if (c.isLetter() || c == '_') {
                flush()
                var j = i
                while (j < n && (code[j].isLetterOrDigit() || code[j] == '_')) j++
                val word = code.substring(i, j)
                when {
                    word in KEYWORDS -> withStyle(SpanStyle(color = keyword)) { append(word) }
                    TYPE_HINT.matches(word) -> withStyle(SpanStyle(color = type)) { append(word) }
                    else -> append(word)
                }
                i = j
                continue
            }

            buf.append(c)
            i++
        }
        flush()
    }
}
