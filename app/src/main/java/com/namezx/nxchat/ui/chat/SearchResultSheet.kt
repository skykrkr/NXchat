package com.namezx.nxchat.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.namezx.nxchat.data.archive.ToolHit
import com.namezx.nxchat.data.archive.ToolRead
import com.namezx.nxchat.data.archive.domainOf
import com.namezx.nxchat.ui.theme.Palette

/**
 * 搜索 / 浏览工具行点开的结果抽屉（设计约定，含列表与列表项数值）。
 *
 * 为什么做成抽屉而不是就地展开：官方是把这一轮的结果交给底部抽屉（点搜索行、点浏览行都一样），
 * 行本身只留「找到 N 个网页 / 浏览了 N 个页面」加一颗网址药丸；
 * 就地展开会把思考分组越撑越高，而且展开列表与分组折叠动画会互相打架。
 *
 * 数据来源是 [com.namezx.nxchat.data.archive.ToolRound] 里的 `allHits` / `allPages`
 * （完整列表，不截断）：汇总里的 `hits` / `pages` 只留前几条给行内图标与文案，抽屉要列全。
 *
 * 抽屉的生命周期跟着工具行走（状态在调用方的 remember 里）：整组折叠、行被回收，抽屉一起消失，
 * 不会留下一个「底下的行已经没了、抽屉还开着」的残影。
 */

/**
 * 抽屉列表里的一条：搜索命中，或者一个打开过的页面。
 *
 * [summary] 是列表项里的第三行（次要色小字）：命中有服务端给的摘要就显示摘要，
 * 页面没有摘要，显示地址——两者都不许留空占位，空串时这一行整个不画。
 */
internal data class SearchSheetEntry(
    val title: String,
    val url: String,
    val summary: String,
)

/**
 * 命中 → 抽屉条目。
 *
 * 摘要只取第一行：列表项对摘要做「按换行切、只画第一段」的处理
 * （整篇摘要塞进列表项会把每项撑成一屏）。标题缺省时退回域名，与行文案同一套兜底。
 */
internal fun searchSheetEntries(hits: List<ToolHit>): List<SearchSheetEntry> = hits.map { hit ->
    SearchSheetEntry(
        title = hit.title.ifBlank { domainOf(hit.url) },
        url = hit.url,
        summary = hit.snippet?.substringBefore('\n').orEmpty().trim(),
    )
}

/** 页面 → 抽屉条目。标题由数据层兜过域名（没标题的页面不会是空白行），摘要位放地址。 */
internal fun pageSheetEntries(pages: List<ToolRead>): List<SearchSheetEntry> = pages.map { page ->
    SearchSheetEntry(
        title = page.title?.takeIf { it.isNotBlank() } ?: domainOf(page.url),
        url = page.url,
        summary = page.url,
    )
}

/**
 * 引用来源 → 抽屉条目：与搜索结果同一套映射（标题兜域名、摘要只取第一行）。
 *
 * 为什么直接复用 [SearchSheetEntry] 而不是给引用来源另造一个列表项：两者展示的字段与
 * 序号徽标一致，共用一套列表项视觉。
 *
 * 列表项的序号徽标取**行号**（从 1 起），而来源表就是按序号排的全量列表，
 * 所以徽标上的数字与正文角标里的 N 是同一个号——错开一位的话，用户会以为点错了来源。
 */
internal fun citationSheetEntries(sources: List<CitationSource>): List<SearchSheetEntry> = sources.map { source ->
    SearchSheetEntry(
        title = source.title.ifBlank { domainOf(source.url) },
        url = source.url,
        summary = source.snippet?.substringBefore('\n').orEmpty().trim(),
    )
}

/** 抽屉高度上限：屏幕高的 84%（设计取值，给内容留足滚动空间）。 */
internal const val SHEET_MAX_SCREEN_RATIO = 0.84f

/**
 * 拖拽柄占的高度：M3 默认柄（[BottomSheetDefaults.DragHandle]）本体 4dp + 上下各 22dp 内边距 = 48dp。
 *
 * 为什么要从内容预算里扣：柄画在抽屉内容**上方**、不在本文件的 Composable 里，
 * 内容自己封顶 84% 之后整个抽屉就变成「84% + 48dp」，所以内容上限要扣掉柄高，
 * 抽屉总高才真的落在 84% 以内。
 */
internal const val SHEET_DRAG_HANDLE_DP = 48f

/**
 * 抽屉内容可用高度（dp）＝ 屏幕高 × 84% − 拖拽柄高度，抽屉总高因此落在 84% 以内。
 *
 * 抽成纯函数是为了让 JVM 单测能直接断言这个口径（不用 Compose 运行时）：
 * 例如 851dp 高的屏幕 → 内容 666.84dp，加上柄 48dp = 714.84dp，占屏高 84.0%。
 */
internal fun sheetContentMaxHeightDp(
    screenHeightDp: Int,
    ratio: Float = SHEET_MAX_SCREEN_RATIO,
    reservedDp: Float = SHEET_DRAG_HANDLE_DP,
): Float = (screenHeightDp * ratio - reservedDp).coerceAtLeast(0f)

/** 抽屉顶部圆角 16dp（设计取值；比 M3 默认的 28dp 更紧凑）。 */
private val SheetTopRadius = 16.dp

/** 遮罩：32% 黑（设计约定）。 */
private const val SHEET_SCRIM_ALPHA = 0.32f

/** 列表左右内边距：与「选择文本」抽屉、正文一侧的 20dp 对齐（取界面现有档）。 */
private val SheetSidePadding = 20.dp

/** 列表头：14sp / 行高 20、单行省略、高 20dp，与列表隔 10dp（设计约定）。 */
private val SheetHeaderHeight = 20.dp
private val SheetHeaderGap = 10.dp

/** 列表项：头部行（序号徽标 + 站点图标）→ 12dp → 标题 → 8dp → 摘要（设计约定）。 */
private val SheetItemTopGap = 12.dp
private val SheetSnipGap = 8.dp

/** 列表项之间的空隙：取 14dp，与思考分组内的行距同档。 */
private val SheetItemPadding = 14.dp

/** 序号徽标：高 18dp、圆角 11dp（18dp 高配 11dp 圆角＝药丸形）、12sp·18 等宽数字、0.5dp 描边。 */
private val SheetBadgeHeight = 18.dp
private val SheetBadgeRadius = 11.dp

/** 徽标与站点图标之间 6dp（按「两个 18~20dp 元素之间留一指宽」取）。 */
private val SheetBadgeGap = 6.dp

/**
 * 列表项里的站点图标：**可见直径 ≥20dp**，这里画 21dp。
 *
 * 为什么不是 20dp：圆形裁切会在边缘吃掉约 1px 抗锯齿，画 20dp 时可见圆会略小于 20dp；
 * 画 21dp 之后可见圆仍 ≥20dp。图标本身没有内边距、没有描边，
 * 占位块与真图共用同一个 21dp 方框。
 */
private val SheetSiteIconSize = 21.dp

/**
 * 结果抽屉本体：拖拽柄 + 列表头 + 可滚动的结果列表。
 *
 * @param title 列表头文案：搜索抽屉是「搜索结果」，浏览抽屉是「已阅读 N 个页面」。
 * @param entries 要列的条目，**完整列表**，不在这一层截断。
 * @param onDismiss 抽屉关掉（下拉、点遮罩、系统返回）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchResultSheet(
    title: String,
    entries: List<SearchSheetEntry>,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val onOpenLink = localLinkOpener()
    // 内容上限已经扣掉拖拽柄的高度，抽屉总高（柄 + 内容）才真的 ≤ 84% 屏高
    val maxHeight = sheetContentMaxHeightDp(LocalConfiguration.current.screenHeightDp).dp

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Palette.bg,
        contentColor = Palette.textPrimary,
        scrimColor = Color.Black.copy(alpha = SHEET_SCRIM_ALPHA),
        shape = RoundedCornerShape(topStart = SheetTopRadius, topEnd = SheetTopRadius),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Palette.outline) },
    ) {
        // 高度上限是**硬约束**，不靠内容自然撑：条目再多也停在 maxHeight，
        // 剩下的部分在 LazyColumn 里滚动（头一行「搜索结果」跟着列表一起滚，整页观感一致）。
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .navigationBarsPadding()
                .padding(horizontal = SheetSidePadding),
        ) {
            item {
                Text(
                    text = title,
                    style = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
                    color = Palette.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(SheetHeaderHeight),
                )
                Spacer(Modifier.height(SheetHeaderGap))
            }
            itemsIndexed(entries) { index, entry ->
                SheetItem(index + 1, entry, onOpenLink)
            }
        }
    }
}

/**
 * 一条结果：点一下用浏览器打开。
 *
 * 层级与数值按设计约定：头部行（序号徽标 + 站点图标）→ 12dp → 标题 17sp/25 主色 →
 * 8dp → 摘要 15sp/22 次要色；摘要为空时连那 8dp 一起省掉，不留半个空档。
 */
@Composable
private fun SheetItem(index: Int, entry: SearchSheetEntry, onOpenLink: (String) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable { onOpenLink(entry.url) }
            .padding(vertical = SheetItemPadding),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SheetIndexBadge(index)
            Spacer(Modifier.width(SheetBadgeGap))
            // 取不到 favicon 时必须留占位：官方图标随消息一起下发，必然有；
            // 我们是临时去站点抓 favicon.ico，抓不到是常态，留空会让条目看起来缺一块。
            SiteIcon(domain = domainOf(entry.url), size = SheetSiteIconSize, placeholder = true)
        }
        Spacer(Modifier.height(SheetItemTopGap))
        Text(
            text = entry.title,
            style = TextStyle(fontSize = 17.sp, lineHeight = 25.sp),
            color = Palette.textPrimary,
        )
        if (entry.summary.isNotEmpty()) {
            Spacer(Modifier.height(SheetSnipGap))
            Text(
                text = entry.summary,
                style = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
                color = Palette.textSecondary,
            )
        }
    }
}

/**
 * 序号徽标：1 起的结果序号，18dp 高、圆角 11dp、12sp·18 等宽数字、0.5dp 描边。
 *
 * 等宽（[FontFamily.Monospace]）是为了两位数时两枚徽标宽度不跳：
 * 结果列表里徽标上下紧邻，字形宽度一变就会看起来左边参差。
 */
@Composable
private fun SheetIndexBadge(index: Int) {
    val shape = RoundedCornerShape(SheetBadgeRadius)
    Box(
        modifier = Modifier
            .height(SheetBadgeHeight)
            .widthIn(min = SheetBadgeHeight)
            .background(Palette.bg, shape)
            .border(0.5.dp, Palette.outline, shape)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = index.toString(),
            style = TextStyle(
                fontSize = 12.sp,
                lineHeight = 18.sp,
                fontFamily = FontFamily.Monospace,
            ),
            color = Palette.textSecondary,
            maxLines = 1,
        )
    }
}
