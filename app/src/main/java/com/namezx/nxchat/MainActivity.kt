package com.namezx.nxchat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import com.namezx.nxchat.data.Prefs
import com.namezx.nxchat.data.ThemeMode
import com.namezx.nxchat.ui.chat.ChatScreen
import com.namezx.nxchat.ui.theme.ChatTheme
import com.namezx.nxchat.ui.theme.Palette

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 内容自己按 Compose 的 insets padding 避开系统栏与软键盘：窗口不替内容让位、
        // 也不在键盘弹出时平移窗口（Manifest 里配 adjustResize），避免与 imePadding 叠加。
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val prefs = Prefs(applicationContext)
        setContent {
            // 主题模式读的是 Prefs 里的快照状态（`ThemeModeState`）：这里读一次就订阅，
            // 设置页写入的那一刻本段组合失效并重组，当帧就按新模式装好 Palette 换色，
            // 不重启 Activity、也不重建子树（`ChatTheme` 里没有 key(dark)）。
            // 跟随时再叠一层 isSystemInDarkTheme()：它读 LocalConfiguration，系统切深浅色同样让这里重组；
            // manifest 已声明 uiMode 由本 Activity 自己处理，所以系统切换也不重建 Activity。
            val dark = when (prefs.themeMode) {
                ThemeMode.FOLLOW_SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            ChatTheme(dark = dark) {
                Surface(modifier = Modifier.fillMaxSize().background(Palette.bg)) {
                    ChatScreen()
                }
            }
        }
    }
}
