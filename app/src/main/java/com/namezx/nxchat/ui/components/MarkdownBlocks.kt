package com.namezx.nxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.namezx.nxchat.ui.theme.MdStyles
import com.namezx.nxchat.ui.theme.Palette

/**
 * 块级「媒体」的两种形态：独占一行的图片与独占一段的公式。
 *
 * 为什么不用 MarkdownText 那套整段渲染：这两类要么是异步资源（图片），要么需要自己的盒子
 * （公式），塞进 AnnotatedString 只能退化成一串字符；块级渲染在 BlockView 里逐块进行，
 * 天然就能给它们一个独立布局位。
 */

/** 图片圆角：官方图片节点是 8dp 圆角卡片。 */
private val IMAGE_SHAPE = RoundedCornerShape(8.dp)

/**
 * 独占一行的图片：宽度填满可用宽度、按原图比例定高、圆角 8dp。
 *
 * 加载失败（断网、地址 404、非图片内容）时不留白：画一个占位块并把 alt 文案写进去，
 * 否则界面上会出现一条看不出所以然的空隙。
 */
@Composable
internal fun MdImageBlock(alt: String, url: String, modifier: Modifier = Modifier) {
    var failed by remember(url) { mutableStateOf(url.isEmpty()) }
    if (failed) {
        Column(
            modifier
                .fillMaxWidth()
                .background(Palette.codeBlock, IMAGE_SHAPE)
                .defaultMinSize(minHeight = 96.dp)
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Outlined.BrokenImage,
                contentDescription = "图片加载出错",
                tint = Palette.textSecondary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = alt.ifEmpty { "图片加载出错" },
                style = MdStyles.small,
                color = Palette.textSecondary,
                textAlign = TextAlign.Center,
            )
            if (alt.isNotEmpty()) {
                Text(
                    text = url,
                    style = MdStyles.small,
                    color = Palette.textTertiary,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    } else {
        AsyncImage(
            model = url,
            contentDescription = alt.ifEmpty { "图片" },
            contentScale = ContentScale.FillWidth,
            onError = { failed = true },
            modifier = modifier
                .fillMaxWidth()
                .clip(IMAGE_SHAPE)
                .background(Palette.codeBlock, IMAGE_SHAPE),
        )
    }
}

/**
 * 独立公式（`$$…$$`）：等宽 + 底色块 + 居中，内容就是公式原文（不含 `$$`）。
 *
 * 为什么不上 KaTeX：WebView + KaTeX 要带约 300KB 脚本与一次 JS 桥，渲染还是异步的，
 * 在一条消息里嵌一个 WebView 的代价与滚动/选区的复杂度都远超收益。
 * 这里直接显示公式原文（与部分渲染器解析失败时的兜底形态一致）。
 */
@Composable
internal fun MdMathBlock(latex: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .background(Palette.codeBlock, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = latex,
            style = MdStyles.codeBlock,
            color = Palette.textPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
