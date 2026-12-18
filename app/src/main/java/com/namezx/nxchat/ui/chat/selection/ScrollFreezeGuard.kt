package com.namezx.nxchat.ui.chat.selection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/**
 * 选择态下「宿主」（消息列表的滚动）与手势的互斥闸门（设计约定）：
 * [rememberScrollFreezeState]。
 *
 * 做法：
 * ```
 * val remembered = remember { mutableStateOf(enabled) }
 * val out = if (selectionState.count > 0) remembered.value else enabled
 * SideEffect { remembered.value = out; selectionState.frozen = (out != enabled) }
 * ```
 * 也就是说：**进入选择态那一刻，宿主的那个状态被冻在原值上**，流式更新再怎么变都推不动它；
 * 选择态一结束，立刻回到「按当前参数算」的实时值。同时把「冻住的值 ≠ 当前该有的值」
 * 记进选择态（`frozen`）——那一位的含义就是「此刻确实有一条更新被选择态压住了」。
 *
 * 为什么非要「冻结」而不是「选择时一律关掉」：两处调用点（抽屉、通话页）
 * 都拿这个返回值去驱动可移动宿主（设计约定）。一律关掉会在
 * 「进选择态之前跟随本来就该是关的」这种情形下多改一次状态，退出时又要再改回来，
 * 屏幕会抖一下（列表回跳）。冻结的语义是「手离开方向盘，但车不会自己刹一脚」。
 *
 * @param enabled 宿主此刻本想取的状态（本项目里是「正在流式、该跟随到底」）。
 * @param selection 选择态总闸。
 * @return 宿主这一刻**实际**该用的状态：选择态期间是进入前那份，退出后是 [enabled]。
 */
@Composable
internal fun rememberScrollFreezeState(
    enabled: Boolean,
    selection: TextSelectionState,
): Boolean {
    val registry = selection.registry
    val remembered = remember { mutableStateOf(enabled) }
    // sessionCount > 0 = 有人在选
    val holding = registry.sessionCount > 0
    val effective = if (holding) remembered.value else enabled
    SideEffect {
        remembered.value = effective
        registry.setHostFrozen(effective != enabled)
    }
    return effective
}
