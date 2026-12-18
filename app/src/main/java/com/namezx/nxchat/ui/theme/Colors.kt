package com.namezx.nxchat.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/**
 * 一套完整配色：深、浅各一份实例（[DarkColors] / [LightColors]），字段一一对应。
 *
 * 为什么做成数据类而不是两个 object：字段必须成套切换，缺一个就会在切换后留下上一套的颜色；
 * 一个实例 = 一次 with 赋值，读的地方永远拿到同一套。
 */
data class ChatColors(
    val bg: Color,
    val inputContainer: Color,
    val userBubble: Color,
    val sidebar: Color,
    val searchBg: Color,
    val selected: Color,
    val brand: Color,
    val chipSelectedText: Color,
    val scrim: Color,
    val brandSoft: Color,
    val thinkingBg: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val outline: Color,
    val divider: Color,
    val codeBlock: Color,
    val textTertiary: Color,
    val borderL2: Color,
    val link: Color,
    /** 思考正文左侧那条竖线（深色 #474849 / 浅色 #E5E5E5）。 */
    val thinkRule: Color,
    /**
     * 版本切换器（助手消息页脚的 `‹ 2 / 3 ›`）的图标与计数颜色。
     *
     * 取文字组的第 5 个色（设计约定）：深浅两套同值 #8E9094。
     */
    val branchArrow: Color,
    /**
     * 版本切换器箭头的禁用态（已经在最左 / 最右）。
     *
     * 取文字组第 7 个色（设计约定）：浅色 #D4D4D4、深色 #5E6063。
     * 禁用必须换颜色而不是只让点击失效——否则用户看不出「到头了」还是「没点上」。
     */
    val branchArrowDisabled: Color,
    /** 这一套是不是深色。代码高亮等「没有进 Palette 的调色」靠它判断。 */
    val isDark: Boolean,
)

/**
 * 深色主题色板：按视觉设计校准的固定色值（不随系统动态取色）。
 * 每个字段与 [LightColors] 一一对应。
 */
val DarkColors = ChatColors(
    bg = Color(0xFF0F0F0F),
    inputContainer = Color(0xFF242424),
    userBubble = Color(0xFF3C3C3C),
    sidebar = Color(0xFF0F0F0F),
    searchBg = Color(0xFF292929),
    selected = Color(0xFF323232),
    brand = Color(0xFF507BF2),
    chipSelectedText = Color(0xFF6799FE),
    scrim = Color(0x0FFFFFFF),
    brandSoft = Color(0xFF283142),
    thinkingBg = Color(0xFF242425),
    textPrimary = Color(0xFFE1E2EC),
    textSecondary = Color(0xFF9AA0A6),
    outline = Color(0xFF3A3A3A),
    divider = Color(0xFF2A2A2A),
    codeBlock = Color(0xFF1B1B1C),
    textTertiary = Color(0xFFADB2B8),
    borderL2 = Color(0x1FFFFFFF),
    link = Color(0xFF6799FE),
    thinkRule = Color(0xFF474849),
    // 版本切换箭头（深浅同值 #8E9094）
    branchArrow = Color(0xFF8E9094),
    // 箭头禁用态（深色 #5E6063）
    branchArrowDisabled = Color(0xFF5E6063),
    isDark = true,
)

/**
 * 浅色主题色板：与深色主题成对设计，字段一一对应。
 *
 * - 浅色底色为白系，深色对应底色为 #0F0F0F；
 * - 字段按用途分组：文字、描边、遮罩、表面、品牌、Markdown、气泡/反色。
 *
 * 每条后面的注释是取值说明，值全部为常量。
 */
val LightColors = ChatColors(
    // 背景 / 顶级表面：#FFFFFF
    bg = Color(0xFFFFFFFF),
    // 输入条 / 侧栏选中档：#F5F5F5
    inputContainer = Color(0xFFF5F5F5),
    // 用户气泡：#EDF3FE（品牌蓝压到最浅的一档）
    userBubble = Color(0xFFEDF3FE),
    // 侧栏底色：与页面同档 #FFFFFF
    sidebar = Color(0xFFFFFFFF),
    // 搜索框底：#F5F5F5（深色端 #292929）
    searchBg = Color(0xFFF5F5F5),
    // 侧栏选中项：#F5F5F5
    selected = Color(0xFFF5F5F5),
    // 品牌色：#507BF2（固定值；链接与选中文字使用下方的强调色 #426EFE）
    brand = Color(0xFF507BF2),
    // 芯片选中文字 / 链接：#426EFE
    chipSelectedText = Color(0xFF426EFE),
    // 遮罩：#3D000000（约 24% 黑，深色端另有 6% 白）
    scrim = Color(0x3D000000),
    // 品牌浅底：#DEEAFF（深色 #283142）
    brandSoft = Color(0xFFDEEAFF),
    // 思考块底：#F0F0F0（深色 #242425）
    thinkingBg = Color(0xFFF0F0F0),
    // 正文：#0F0F0F（深色 #E1E2EC；输入文字与气泡正文共用）
    textPrimary = Color(0xFF0F0F0F),
    // 次要文字：#7D7F85（深色 #9AA0A6；Markdown 正文默认色）
    textSecondary = Color(0xFF7D7F85),
    // 描边：#D4D4D4（深色 #3A3A3A）
    outline = Color(0xFFD4D4D4),
    // 分隔线：#D4D4D4（深色 #2A2A2A）
    divider = Color(0xFFD4D4D4),
    // 代码块底：#EDEDED（深色端 #1B1B1C）
    codeBlock = Color(0xFFEDEDED),
    // 三级文字 / 输入占位符：#A2A4A6（深色 #ADB2B8）
    textTertiary = Color(0xFFA2A4A6),
    // 细分隔线：#DCDCDC（深色为 12% 白）
    borderL2 = Color(0xFFDCDCDC),
    // 链接：#426EFE（深色端 #6799FE）
    link = Color(0xFF426EFE),
    // 思考竖线：#E5E5E5（深色 #474849）
    thinkRule = Color(0xFFE5E5E5),
    // 版本切换箭头（深浅同值 #8E9094）
    branchArrow = Color(0xFF8E9094),
    // 箭头禁用态（浅色 #D4D4D4）
    branchArrowDisabled = Color(0xFFD4D4D4),
    isDark = false,
)

/**
 * 全局配色入口。所有调用点都写 `Palette.bg` 这种形式，由 [ChatTheme] 决定当前是深还是浅。
 *
 * 为什么是一个「可被覆盖的当前实例」而不是 CompositionLocal：`Palette` 有近百处调用点，
 * 其中 `markdown/CodeHighlight.kt` 与 `ui/settings/SettingsDialog.kt` 在**普通函数/属性**里读
 * `Palette.isDark`；做成 `@Composable` 取值要连带把这些文件全改一遍（不在本文件的作用域内）。
 *
 * 为什么用快照状态（`mutableStateOf`）而不是 `key(dark)` 重建子树：快照状态**读一次就订阅**，
 * 换配色时读过哪个值就只重组哪个组件，组合树本身不重建——`ChatScreen` 里的
 * `showSettings`、输入草稿等 `remember` 状态因此不会被连带丢掉（切深浅色不能把面板关掉）。
 * `key(dark)` 会换掉整棵子树的组合身份，界面颜色是对了，但设置面板会被强制关掉。
 *
 * 代价：`remember` 里缓存过颜色的地方要把 `Palette.current` 一起放进 key（否则缓存下来的
 * `AnnotatedString` 会留着旧主题的链接色），见 `ChatUnitViews.BlockContent`。
 */
object Palette {
    private var installed by mutableStateOf(DarkColors)

    /** 当前生效的一整套配色（代码高亮这类「不进 Palette」的调色靠它判断深浅）。 */
    val current: ChatColors get() = installed

    val isDark: Boolean get() = installed.isDark

    internal fun install(colors: ChatColors) {
        installed = colors
    }

    val bg: Color get() = installed.bg
    val inputContainer: Color get() = installed.inputContainer
    val userBubble: Color get() = installed.userBubble
    val sidebar: Color get() = installed.sidebar
    val searchBg: Color get() = installed.searchBg
    val selected: Color get() = installed.selected
    val brand: Color get() = installed.brand
    val chipSelectedText: Color get() = installed.chipSelectedText
    val scrim: Color get() = installed.scrim
    val brandSoft: Color get() = installed.brandSoft
    val thinkingBg: Color get() = installed.thinkingBg
    val textPrimary: Color get() = installed.textPrimary
    val textSecondary: Color get() = installed.textSecondary
    val outline: Color get() = installed.outline
    val divider: Color get() = installed.divider
    val codeBlock: Color get() = installed.codeBlock
    val textTertiary: Color get() = installed.textTertiary
    val borderL2: Color get() = installed.borderL2
    val link: Color get() = installed.link
    val thinkRule: Color get() = installed.thinkRule
    val branchArrow: Color get() = installed.branchArrow
    val branchArrowDisabled: Color get() = installed.branchArrowDisabled
}

private val DarkMaterialColors = darkColorScheme(
    primary = DarkColors.brand,
    onPrimary = Color.White,
    background = DarkColors.bg,
    onBackground = DarkColors.textPrimary,
    surface = DarkColors.bg,
    onSurface = DarkColors.textPrimary,
    surfaceVariant = DarkColors.inputContainer,
    onSurfaceVariant = DarkColors.textSecondary,
    surfaceContainer = DarkColors.inputContainer,
    outline = DarkColors.outline,
    error = Color(0xFFF25555),
)

private val LightMaterialColors = lightColorScheme(
    primary = LightColors.brand,
    onPrimary = Color.White,
    background = LightColors.bg,
    onBackground = LightColors.textPrimary,
    surface = LightColors.bg,
    onSurface = LightColors.textPrimary,
    surfaceVariant = LightColors.inputContainer,
    onSurfaceVariant = LightColors.textSecondary,
    surfaceContainer = LightColors.inputContainer,
    outline = LightColors.outline,
    error = Color(0xFFF25555),
)

/**
 * 主题入口。[dark] 由调用方决定（跟随系统 / 固定浅色 / 固定深色见 `MainActivity`）。
 *
 * 这里**不再有 `key(dark)`**：换主题只是把 [Palette] 里那个快照状态换成另一套实例，
 * 读过 `Palette.xxx` 的组件各自失效重组，整棵子树的组合身份不变，所以
 * `ChatScreen` 的 `showSettings` / 输入草稿这些 `remember` 状态在切深浅色时原样保留。
 *
 * 写入发生在子内容之前（同一个组合过程里先 install 再 content），本轮子内容读到的就是新的一套；
 * 两套实例是 data class，值没变时不会触发多余重组。
 */
@Composable
fun ChatTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    Palette.install(if (dark) DarkColors else LightColors)
    MaterialTheme(
        colorScheme = if (dark) DarkMaterialColors else LightMaterialColors,
        typography = ChatTypography,
        content = content,
    )
}
