package com.namezx.nxchat.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.namezx.nxchat.data.FontScaleState

/**
 * 照搬开源 `--dsw-font-markdown-*` 令牌：
 * 正文 16/28、小字 14/24、表格 15/25、代码 14/22、代码块 13/22、
 * H1 24/34、H2 22/32、H3 20/30、H4 16/28、小标签 13/20。
 */
private val Mono = FontFamily.Monospace

val ChatTypography = Typography(
    // 标题（本 App 顶栏）
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    // 正文
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 28.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 24.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 20.sp),
    // 控件文字
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 13.sp, lineHeight = 20.sp),
    labelSmall = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
)

/**
 * 消息区字号缩放：把 [style] 的字号与行高一起乘上当前档位系数，其余字段（字重、字族、特性）原样保留。
 *
 * 为什么行高也要乘：只放大字号的话，「大」档的 17sp 会挤进 27sp 的行高里，两行字叠在一起；
 * 行高跟着等比放大，行距与字号的视觉比例才和「标准」档一致。
 *
 * 为什么不是把整个 `MdStyles` 换成 MaterialTheme 的 typography：MaterialTheme 是整屏共用的
 * （输入条、设置页也读它），放进去就变成整屏放大，不是本应用要的「只放大消息区」。
 *
 * 缩放系数读的是快照状态 [FontScaleState]，在组合里读一次就订阅：设置页一改，消息区当帧重排。
 */
private fun TextStyle.scaledForMessage(): TextStyle {
    val factor = FontScaleState.scale.factor
    if (factor == 1f) return this
    return copy(
        // 只缩放 sp 量值的字段：TextUnit.Unspecified / Em 之类不该被当成字号乘
        fontSize = if (fontSize.isSp) fontSize * factor else fontSize,
        lineHeight = if (lineHeight.isSp) lineHeight * factor else lineHeight,
    )
}

/**
 * Markdown 用的样式（M5 渲染时使用）。
 *
 * 取值全部是「标准」档的原始值；对外暴露成 getter 而不是 val，是为了让 [scaledForMessage]
 * 每次读取时都按当前档位现算——写成 `val xxx = base.scaledForMessage()` 会在对象初始化那一次
 * 就把系数烤死，之后改档位消息区一动不动。
 *
 * 只用于消息区（`ChatUnitViews.kt` 的正文块 / 思考段、`components/MarkdownBlocks.kt`），
 * 所以整体缩放是安全的：这两个地方之外没有任何控件读它。
 */
object MdStyles {
    // 消息区字号规格：标题 26/39、23/34、21/30、19/28；正文 16.5/27（强调 17/27）；小号 15/24；代码 13/22
    private val h1Raw = TextStyle(fontSize = 26.sp, lineHeight = 39.sp, fontWeight = FontWeight.Bold)
    private val h2Raw = TextStyle(fontSize = 23.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
    private val h3Raw = TextStyle(fontSize = 21.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
    private val h4Raw = TextStyle(fontSize = 19.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
    private val baseRaw = TextStyle(fontSize = 16.5.sp, lineHeight = 27.sp)
    private val baseStrongRaw = TextStyle(fontSize = 17.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold)
    private val tableRaw = TextStyle(fontSize = 15.sp, lineHeight = 25.sp)
    private val tableHeadRaw = TextStyle(fontSize = 15.sp, lineHeight = 25.sp, fontWeight = FontWeight.Medium)
    private val smallRaw = TextStyle(fontSize = 15.sp, lineHeight = 24.sp)
    private val codeInlineRaw = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, fontFamily = Mono)
    private val codeBlockRaw = TextStyle(fontSize = 13.sp, lineHeight = 22.sp, fontFamily = Mono)

    val h1: TextStyle get() = h1Raw.scaledForMessage()
    val h2: TextStyle get() = h2Raw.scaledForMessage()
    val h3: TextStyle get() = h3Raw.scaledForMessage()
    val h4: TextStyle get() = h4Raw.scaledForMessage()
    val base: TextStyle get() = baseRaw.scaledForMessage()
    val baseStrong: TextStyle get() = baseStrongRaw.scaledForMessage()
    val table: TextStyle get() = tableRaw.scaledForMessage()
    val tableHead: TextStyle get() = tableHeadRaw.scaledForMessage()
    val small: TextStyle get() = smallRaw.scaledForMessage()
    val codeInline: TextStyle get() = codeInlineRaw.scaledForMessage()
    val codeBlock: TextStyle get() = codeBlockRaw.scaledForMessage()
}
