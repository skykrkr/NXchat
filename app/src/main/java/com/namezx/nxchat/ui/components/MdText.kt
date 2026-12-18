package com.namezx.nxchat.ui.components

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow

/**
 * 带可点链接的文本。
 *
 * 「哪几个字是链接、指向哪」只记在文本里的 [LINK_URL_TAG] 字符串注解里，**不带** `LinkAnnotation`。
 * 带注解的话 `Text` 会自己接管点击，在**抬手那一下**直接打开链接——长按链接 1～2.5 秒再松手也照开
 * （消息菜单那时已经先弹出来，看起来就是「菜单弹了、浏览器也开了」），外层手势拦不住。
 *
 * 所以这里只把注解当「命中区地图」用：点一下 → 坐标换算成字符偏移 → 查这个偏移上有没有链接
 * → 有就交给上层（BlockView 的 localLinkOpener）去开浏览器。点在线外的空白处（右侧拖长的行尾）不算点中。
 *
 * 长按**必须**不打开链接：只给 `onTap` 时 `detectTapGestures` 没有时间上的区分，
 * 按住多久都算一次点击，于是「长按链接 → 抬手」也会开浏览器。给上 `onLongPress`、里面什么都不做，
 * 长按成立后抬手就不会退化成点击。菜单那边不受影响——它是在**初始传递（Initial）** 层只观察不消费实现的
 * （见 `ChatUnitViews.kt` 的 `menuOnLongPress`），而这里的手势在**主传递（Main）** 层，
 * 父节点在初始传递里先看到按下，抢不走。
 *
 * 附带一条框架行为：`detectTapGestures` 一旦带上长按分支，长按成立之后到抬手之间的事件会被它
 * 消费掉（`consumeUntilUp`）。这是「长按不再退化成点击」的代价；菜单在初始传递层，不受影响。
 */
@Composable
internal fun LinkText(
    text: AnnotatedString,
    onOpenLink: (String) -> Unit,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyle.Default,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = text,
        modifier = modifier.pointerInput(text) {
            val gestures = linkGestures(
                urlAt = { position -> linkUrlAt(text, layout, position) },
                onOpenLink = onOpenLink,
            )
            detectTapGestures(
                onLongPress = { gestures.onLongPress() },
                onTap = { position -> gestures.onTap(position) },
            )
        },
        color = color,
        style = style,
        maxLines = maxLines,
        overflow = overflow,
        onTextLayout = { layout = it },
    )
}

/**
 * 一次点击/长按分别该做什么。
 *
 * @param onLongPress 长按的动作：**故意是空的**——长按正文（含链接）归消息菜单与选择态管，
 *   链接在这里不开浏览器。
 * @param onTap 点击：落在链接的字上才打开。
 */
internal class LinkGestures(
    val onLongPress: () -> Unit,
    val onTap: (Offset) -> Unit,
)

/**
 * 把「按下之后怎么处置」收成两个回调，供 [LinkText] 直接交给 `detectTapGestures`。
 *
 * 抽出来是为了能单测「长按不打开链接」这条约束：手势本身要跑在真实的 View 与事件流里，
 * 这台机器上跑不了 Compose 的界面测试，而「长按分支存在且不动手」是纯回调层面的约定。
 */
internal fun linkGestures(
    urlAt: (Offset) -> String?,
    onOpenLink: (String) -> Unit,
): LinkGestures = LinkGestures(
    onLongPress = { },
    onTap = { position -> urlAt(position)?.let(onOpenLink) },
)

/**
 * 这个落点上有链接吗；没有就返回 null。
 *
 * 三条限制都来自「不要误开」：没量出布局、正文为空、落点不在字的行框里（右侧拖长的行尾）
 * 一律不算点中。
 */
internal fun linkUrlAt(
    text: AnnotatedString,
    layout: TextLayoutResult?,
    position: Offset,
): String? {
    if (layout == null || text.isEmpty()) return null
    val offset = layout.getOffsetForPosition(position).coerceIn(0, text.length - 1)
    if (!layout.getBoundingBox(offset).contains(position)) return null
    return linkUrlAtOffset(text, offset)
}

/** 这个字符偏移上有链接吗：链接区间由 `mdInline` 写成 [LINK_URL_TAG] 字符串注解（纯数据，不是链接注解）。 */
internal fun linkUrlAtOffset(text: AnnotatedString, offset: Int): String? =
    text.getStringAnnotations(LINK_URL_TAG, offset, offset + 1).firstOrNull()?.item
