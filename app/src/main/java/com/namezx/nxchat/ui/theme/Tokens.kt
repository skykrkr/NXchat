package com.namezx.nxchat.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 直接照搬开源 chat-demo v0.1.2 `src/app/theme.css` 的令牌。
 * `theme.css` 在 v0.1.2 与 v0.1.4 内容相同，数值不受影响。
 * CSS 的 px 在 1:1 密度下等价于 Compose 的 dp；字号 px 等价于 sp。
 * 令牌命名与取值口径与这份 CSS 变量一一对应。
 */
object Tokens {
    // --ds-control-height-*
    val ControlXL = 44.dp
    val ControlL = 40.dp
    val ControlM = 36.dp
    val ControlS = 32.dp
    val ControlXS = 28.dp

    // --ds-font-size-m
    val FontSizeM = 14.sp

    // --ds-transition-duration / -slow
    const val Duration = 200
    const val DurationSlow = 300

    // 常用圆角（来自各组件 CSS：输入容器 12、气泡 16、菜单 12、芯片 999）
    val RadiusChip = RoundedCornerShape(999.dp)
    val RadiusInput = RoundedCornerShape(12.dp)
    val RadiusBubble = RoundedCornerShape(16.dp)
    val RadiusMenu = RoundedCornerShape(12.dp)
}
