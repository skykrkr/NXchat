package com.namezx.nxchat.ui.chat.selection

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect

/**
 * 兜底重试该往哪儿按：**块内文字区**的一个固定点。
 *
 * 为什么需要另算一个点：菜单点「选择文本」时，手指按住的地方可能不在任何字上——标题与正文之间、
 * 两段之间、表格行下方的留白都算。那一块的手势区包含块自身的内边距（16dp 段距、32dp 标题上方留白、
 * 表格每格 10dp 上下留白），按在留白里派发长按，系统在这一块里量不到字符，选区只能是空的。
 * 所以重试时改按「块内文字区左上方往右下偏一点」的位置。
 *
 * 为什么是算出来的常量而不是量出来的坐标：这里拿不到文字自己的 `TextLayoutResult`
 * （正文在 `SelectionContainer` 里，布局结果不外露），能拿到的只有整块的 `LayoutCoordinates`。
 * 各块的文字起点在内边距上是写死的（见 `ChatUnitViews.kt` 的 `BlockContentInner`：
 * 段距 16dp、标题上方 32dp、表格格内 16dp/10dp、代码块头部 + 12dp），所以按同一批常量反推，
 * 再夹到块自身的范围内，就能保证点落在文字行框里。
 *
 * 纵坐标只要求落在**某一行**的行框内（长按取词是按「纵向落在哪一行」算的，行框上下铺满整块文字区），
 * 所以取「文字区上沿往下 0.55 行」——单行时是这一行的中间，多行时落在第一行。
 */
internal data class SeedTextMetrics(
    /** 文字区左沿相对块左沿的偏移（dp）；[alignCenter] 为真时不用它。 */
    val insetLeftDp: Float,
    /** 文字区上沿相对块上沿的偏移（dp）：块自己的上内边距 + 单元格内边距。 */
    val insetTopDp: Float,
    /** 第一行行高（sp，取 `MdStyles` 里的**已按消息字号缩放**的值）。 */
    val lineHeightSp: Float,
    /** 文字在块内居中排（独立公式）：横向取块中线，否则取左沿 + [SEED_TEXT_INSET_DP]。 */
    val alignCenter: Boolean = false,
)

/** 落点再往右偏一点，避免正好压在行首的空隙或第一个字的最左边缘上。 */
internal const val SEED_TEXT_INSET_DP = 4f

/** 取行框的哪个高度：0.55 行，单行时是这一行的中间偏下，多行时落在第一行。 */
internal const val SEED_LINE_FRACTION = 0.55f

/** 落点离块边缘至少留这么多（dp）：压在边界上时命中测试会落到相邻节点上。 */
internal const val SEED_EDGE_MARGIN_DP = 2f

/** 块比这个还小（dp）就别重试了：算不出可信的文字位置。 */
internal const val SEED_MIN_BLOCK_DP = 8f

/**
 * 把「块矩形」换算成「块内文字点」。
 *
 * @param rect 块在**根视图坐标**里的矩形（`LayoutCoordinates.localToRoot` 换算得来，
 *   与合成长按用的是同一个坐标系）。
 * @param metrics 这一块文字区的位置；null = 这类块算不出可靠点位（图片、分割线、空公式）。
 * @param density dp → px 的倍率（`Density.density`）。
 * @param fontScale sp → px 的字体倍率（`Density.fontScale`）。
 * @return 落点；null 表示不该重试。
 */
internal fun seedFallbackPoint(
    rect: Rect,
    metrics: SeedTextMetrics?,
    density: Float,
    fontScale: Float,
): Offset? {
    if (metrics == null) return null
    if (density <= 0f || fontScale <= 0f) return null
    val minSide = SEED_MIN_BLOCK_DP * density
    if (rect.width < minSide || rect.height < minSide) return null

    val margin = SEED_EDGE_MARGIN_DP * density
    val minX = rect.left + margin
    val maxX = rect.right - margin
    if (maxX < minX) return null
    val textLeft = rect.left + metrics.insetLeftDp * density + SEED_TEXT_INSET_DP * density
    val desiredX = if (metrics.alignCenter) rect.left + rect.width / 2f else textLeft
    // 右边夹：文字区左沿都超过块的右边界时（块比内边距还窄），按下去只会压在留白上，不重试
    if (!metrics.alignCenter && desiredX > maxX) return null
    val px = desiredX.coerceIn(minX, maxX)

    val linePx = metrics.lineHeightSp * density * fontScale
    val textTop = rect.top + metrics.insetTopDp * density
    val minY = textTop + margin
    val maxY = rect.bottom - margin
    // 空块或极端排版下上下夹取区间会反过来，coerceIn 会抛异常，所以先挡掉
    if (maxY < minY) return null
    val py = (textTop + linePx * SEED_LINE_FRACTION).coerceIn(minY, maxY)

    return Offset(px, py)
}
