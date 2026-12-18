package com.namezx.nxchat.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.namezx.nxchat.ui.theme.Palette

/** 顶栏菜单图标：两条横杠、上长下短（路径来自开源 chat-demo `IconMenuOutline20`，MIT）。 */
@Composable
fun MenuGlyph(modifier: Modifier = Modifier, color: Color = Palette.textPrimary) {
    Icon(ChatDemoMenuIcon, contentDescription = null, modifier = modifier, tint = color)
}

/** 圆形「＋」附件入口（Material Icons `AddCircleOutline`）。 */
@Composable
fun PlusCircleGlyph(modifier: Modifier = Modifier, color: Color = Palette.textPrimary) {
    Icon(Icons.Outlined.AddCircleOutline, contentDescription = null, modifier = modifier, tint = color)
}

/** 麦克风（路径来自开源 chat-demo `IconMicOutline16`，MIT）。 */
@Composable
fun MicGlyph(modifier: Modifier = Modifier, color: Color = Palette.textPrimary) {
    Icon(ChatDemoMicIcon, contentDescription = null, modifier = modifier, tint = color)
}
