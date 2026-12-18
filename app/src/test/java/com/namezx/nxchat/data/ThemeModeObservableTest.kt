package com.namezx.nxchat.data

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「设置里选固定浅色 / 固定深色，界面当帧换色」靠的是三段连起来：
 * ① `Prefs.themeMode` 背后是快照状态（[ThemeModeState]）；② 组合读过它就订阅；③ 写它让读过的组合失效。
 *
 * 为什么这三条要单测：整条链路没有一行会在编译期拦住人。把它退回「每次读 SharedPreferences」，
 * 代码照样编译、照样能跑——只是设置页写完界面不动，要等系统深浅色变化（LocalConfiguration）
 * 才碰巧重组，表现就是「只有跟随系统生效」。这种坏法只能用「写完后读过它的观察者必须被通知」
 * 钉住，而它正是组合决定要不要重组的同一套机制（快照读观察者 + 应用观察者）。
 */
class ThemeModeObservableTest {

    @Test
    fun `读主题模式会订阅_写它让读取方当场失效`() {
        ThemeModeState.mode = ThemeMode.FOLLOW_SYSTEM
        var invalidations = 0
        val observer = SnapshotStateObserver { commit -> commit() }
        observer.start()
        val scope = Any()
        try {
            // 模拟组合读 prefs.themeMode：读一次就把这条状态登记成依赖
            observer.observeReads(scope, { invalidations++ }) { ThemeModeState.mode }
            assertEquals(ThemeMode.FOLLOW_SYSTEM, ThemeModeState.mode)
            assertEquals(0, invalidations)

            // 模拟设置页写入（Prefs.themeMode 的 setter 就这一步 + 落盘）
            ThemeModeState.mode = ThemeMode.DARK
            Snapshot.sendApplyNotifications()

            // 读到过它的组合被标记失效：下一帧重组 → MainActivity 重算 dark → Palette 换套
            assertEquals(1, invalidations)
            assertEquals(ThemeMode.DARK, ThemeModeState.mode)
        } finally {
            observer.clear(scope)
            observer.stop()
        }
    }

    @Test
    fun `固定浅色与固定深色都能被读回`() {
        try {
            ThemeModeState.mode = ThemeMode.LIGHT
            assertEquals(ThemeMode.LIGHT, ThemeModeState.mode)
            ThemeModeState.mode = ThemeMode.DARK
            assertEquals(ThemeMode.DARK, ThemeModeState.mode)
        } finally {
            ThemeModeState.mode = ThemeMode.FOLLOW_SYSTEM
        }
    }

    @Test
    fun `落盘值只认枚举字面量_其余回落跟随系统`() {
        assertEquals(ThemeMode.LIGHT, ThemeModeState.decode("light"))
        assertEquals(ThemeMode.DARK, ThemeModeState.decode("dark"))
        assertEquals(ThemeMode.FOLLOW_SYSTEM, ThemeModeState.decode("system"))
        // 历史脏数据 / 别人写进去的字符串 / 没存过：一律回落，不抛异常也不留空
        assertEquals(ThemeMode.FOLLOW_SYSTEM, ThemeModeState.decode(null))
        assertEquals(ThemeMode.FOLLOW_SYSTEM, ThemeModeState.decode(""))
        assertEquals(ThemeMode.FOLLOW_SYSTEM, ThemeModeState.decode("DARK"))
    }

    @Test
    fun `普通值不参与快照_写它不会让界面失效`() {
        // 反证：如果 themeMode 退回成普通值，写完之后读过它的组合**收不到任何通知**，
        // 界面只能等别的因素（系统深浅色变化）顺手带着重组——就是「跟随系统碰巧生效」那种现象。
        var plain: String = ThemeMode.FOLLOW_SYSTEM.key
        var invalidations = 0
        val observer = SnapshotStateObserver { commit -> commit() }
        observer.start()
        try {
            observer.observeReads(Any(), { invalidations++ }) { plain }
            plain = ThemeMode.DARK.key
            Snapshot.sendApplyNotifications()
            assertEquals(0, invalidations)
        } finally {
            observer.stop()
        }
    }
}
