package com.namezx.nxchat.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 换主题只换 `Palette` 里的那一套，不重建组合子树（「切深浅色不能把设置面板关掉」）。
 *
 * 为什么这条要单测：原来的 `ChatTheme` 用 `key(dark)` 把整棵子树换掉，颜色确实会跟着变，但
 * `ChatScreen` 里的 `showSettings`、输入草稿这些 `remember` 状态会被一起丢掉——这个坏法在
 * 肉眼看不出来（面板关掉了看起来只是「用户没打开」），只能靠「颜色换得动」+「树没被重建」
 * 两件事分别钉住。本测试钉前半件：`Palette` 是快照状态，install 之后所有读到的值当场就是新的，
 * 不需要重置组合；后半件是结构性的（`ChatTheme` 里已经没有 `key(dark)`），见该函数注释。
 */
class ThemePaletteTest {

    @Test
    fun `换一套配色后所有字段当场生效`() {
        try {
            Palette.install(DarkColors)
            assertEquals(DarkColors.bg, Palette.bg)
            assertEquals(DarkColors.thinkRule, Palette.thinkRule)
            assertTrue(Palette.isDark)

            Palette.install(LightColors)
            assertEquals(LightColors.bg, Palette.bg)
            assertEquals(LightColors.thinkRule, Palette.thinkRule)
            assertTrue(!Palette.isDark)

            // 两套必须逐字段成套：任何字段漏改都会让切换后留下上一套的颜色
            assertNotEquals(DarkColors.bg, LightColors.bg)
            assertNotEquals(DarkColors.textPrimary, LightColors.textPrimary)
            assertNotEquals(DarkColors.thinkRule, LightColors.thinkRule)
        } finally {
            Palette.install(DarkColors)
        }
    }

    @Test
    fun `思考竖线使用主题色值`() {
        // 深色 #474849 / 浅色 #E5E5E5
        assertEquals(Color(0xFF474849), DarkColors.thinkRule)
        assertEquals(Color(0xFFE5E5E5), LightColors.thinkRule)
    }
}
