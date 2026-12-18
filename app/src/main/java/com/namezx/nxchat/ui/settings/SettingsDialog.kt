package com.namezx.nxchat.ui.settings

import android.Manifest
import android.view.View
import android.view.ViewParent
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.namezx.nxchat.data.AppLanguage
import com.namezx.nxchat.data.FontScale
import com.namezx.nxchat.data.LocationOptions
import com.namezx.nxchat.data.Prefs
import com.namezx.nxchat.data.RELEASE_MODELS
import com.namezx.nxchat.data.ThemeMode
import com.namezx.nxchat.net.TtsVoice
import com.namezx.nxchat.ui.chat.ARCHIVE_PICKER_MIME_TYPES
import com.namezx.nxchat.ui.chat.AnchoredDropdownMenu
import com.namezx.nxchat.ui.chat.AnchoredLazyDropdownMenu
import com.namezx.nxchat.ui.chat.ChatViewModel
import com.namezx.nxchat.ui.chat.DATA_MANAGEMENT_NOTE
import com.namezx.nxchat.ui.chat.SettingsData
import com.namezx.nxchat.ui.chat.importProgressText
import com.namezx.nxchat.ui.chat.needsLegacyStoragePermission
import com.namezx.nxchat.ui.theme.Palette

/** 顶部横排分段导航的两页。整数而不是枚举：只有两页，比较一次就够了。 */
private const val SECTION_GENERAL = 0
private const val SECTION_DATA = 1

// ── 尺寸令牌：设置面板的布局规格（单位 dp）──────────
/** 抽屉顶边距屏幕顶 64，抽屉高 = 屏高 − 64（例：788 = 852 − 64）。 */
private val SheetTopGap = 64.dp
/** 面板内边距 19 24 22。 */
private val SheetPaddingTop = 19.dp
private val SheetPaddingSide = 24.dp
private val SheetPaddingBottom = 22.dp
/** 标题行盒 28，标题与导航之间 7。 */
private val HeaderHeight = 28.dp
private val HeaderGap = 7.dp
/** 导航：容器 48（4 上下内边距 + 40 项高），距标题 6，项间距 4。 */
private val NavMarginTop = 6.dp
private val NavHeight = 48.dp
private val NavInnerPadding = 4.dp
private val NavGap = 4.dp
/** 内容区上内边距 24。 */
private val ContentPaddingTop = 24.dp
/** 字段行最小高 60、上下内边距 12。 */
private val FieldRowMinHeight = 60.dp
private val FieldRowPaddingV = 12.dp
/** 输入胶囊 52 高，圆角用 [ControlShape] 的 24 令牌。 */
private val InputPillHeight = 52.dp
/**
 * 选择条目高 56：24 的圆角令牌在 56 高的控件上不会被短边夹取（24 < 56/2），
 * 半径能完整呈现，和面板顶角同一档。
 */
private val SelectRowHeight = 56.dp
/** 次要按钮 44 高、最小宽 72。 */
private val MinorButtonHeight = 44.dp
private val MinorButtonMinWidth = 72.dp
/** 主按钮 52 高 / 圆角 24（[ControlShape] 令牌）/ 左右各留 8（329 = 345 − 16）。 */
private val MajorButtonHeight = 52.dp
private val MajorButtonSideMargin = 8.dp

// ── 控件形状与描边：一套常量管住「选择条目 / 输入 / 按钮」，取值依据写在这一段 ──────────────────
/**
 * 面板里所有选择条目、胶囊、输入框、按钮、多行输入块共用的圆角：24dp。
 *
 * 为什么是 24 而不是「各控件按高度一半」：24 就是面板自身顶角的曲率（[SheetShape] 的
 * `topStart/topEnd = 24`），控件用同一个数才有「同一个面板里圆角是一套」的观感。
 *
 * 不要用 `percent = 50` 的百分比圆角：Compose 的 PercentCornerSize 按 `短边 × 百分比 / 100` 算，
 * 那条路只能得到「满胶囊」，写不出「跟面板同档的 24」，控件圆角一律走 [ControlShapeCornerRadius]。
 *
 * 圆角超过短边一半时由渲染器按比例夹到一半（44 → 22、40 → 20），所以 24 这个数在不同高度的控件上
 * 落地值不同；选择条目做到 56 高就是为了让这 24 原样落地。核对表 [SettingsBaselineGeometry] 里
 * 「令牌」与「渲染值」分开记，避免把夹取当成写错。
 */
internal val ControlShapeCornerRadius = 24.dp

/** 上面那个令牌的形状实例：所有控件都引用它，不各自 `RoundedCornerShape(…)`。 */
private val ControlShape = RoundedCornerShape(ControlShapeCornerRadius)

/** 控件描边宽度：全面板统一 1dp。 */
private val ControlStrokeWidth = 1.dp

// ── 色板：深、浅各一份；面板按当前主题取其中一份（见 settingsPalette()）────────────────────────
/**
 * 设置面板自己的一套配色，字段与规格表的「面板底色 / 输入胶囊底 / 主文字 …」一一对应。
 *
 * 为什么单独一份而不是直接读 [Palette]：规格测试是纯 JVM 单测，比对的是 ARGB 整数，
 * 而 Compose 的 `Color` 在单测里不便于直接取整数值；这里以整数为唯一事实来源，
 * 组合时再转成 `Color`，两边比对的是同一批数字。
 */
internal data class SettingsPalette(
    val scrim: Int,
    val panel: Int,
    val panelStroke: Int,
    val tabSelected: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val textTertiary: Int,
    val placeholder: Int,
    val inputBg: Int,
    val selectBg: Int,
    val brand: Int,
    val controlBorder: Int,
    val danger: Int,
)

/**
 * 深色：面板的深色配色规格（设计约定）；测试按这张表核对，改动需同步更新规格与测试。
 *
 * - 遮罩 rgba(0,0,0,0.6) → alpha 153 = 0x99；面板 #2C2C2E；内描边 rgba(255,255,255,0.06)；
 * - 选中项 #3D3D3E（rgba(255,255,255,0.08) 叠在 #2C2C2E 上）；输入胶囊 #1B1B1C；下拉胶囊 #43454A；
 * - 主按钮 #5686FE；文字 #F9FAFB / #CFD3D6 / #ADB2B8 / 占位 #81858C；控件描边 rgba(255,255,255,0.12)。
 */
internal val SettingsDarkPalette = SettingsPalette(
    scrim = 0x99000000.toInt(),
    panel = 0xFF2C2C2E.toInt(),
    panelStroke = 0x0FFFFFFF,
    tabSelected = 0xFF3D3D3E.toInt(),
    textPrimary = 0xFFF9FAFB.toInt(),
    textSecondary = 0xFFCFD3D6.toInt(),
    textTertiary = 0xFFADB2B8.toInt(),
    placeholder = 0xFF81858C.toInt(),
    inputBg = 0xFF1B1B1C.toInt(),
    selectBg = 0xFF43454A.toInt(),
    brand = 0xFF5686FE.toInt(),
    controlBorder = 0x1FFFFFFF,
    danger = 0xFFF25A5A.toInt(),
)

/**
 * 浅色：每一项都是「深色那一项在浅色里的同一个角色」，取值与 [Palette] 的浅色主题同族。
 *
 * 逐条依据：
 *  - 面板：深色下面板比页面亮一档（#0F0F0F → #2C2C2E）。浅色页面已是纯白，反向取「比页面暗一档」
 *    = #F5F5F5（与输入条、侧栏选中同一个颜色档）；
 *  - 内描边：深色是 6% 白，浅色镜像成 6% 黑；
 *  - 选中项：深色是 8% 白叠在面板上，浅色取 8% 黑叠在 #F5F5F5 上 = #E1E1E1；
 *  - 输入底：深色比面板更暗（凹），浅色取纯白；
 *  - 下拉胶囊：深色 #43454A 是比面板亮一档的块；浅色取 #E5E5E5（同一「一档」关系）；
 *  - 文字：主 #0F0F0F、次 #7D7F85、三级与占位 #A2A4A6；
 *  - 遮罩：#3D000000（约 24% 黑）；
 *  - 品牌色与错误红：与深色端同族，不随深浅变。
 */
internal val SettingsLightPalette = SettingsPalette(
    scrim = 0x3D000000,
    panel = 0xFFF5F5F5.toInt(),
    panelStroke = 0x0F000000,
    tabSelected = 0xFFE1E1E1.toInt(),
    textPrimary = 0xFF0F0F0F.toInt(),
    textSecondary = 0xFF7D7F85.toInt(),
    textTertiary = 0xFFA2A4A6.toInt(),
    placeholder = 0xFFA2A4A6.toInt(),
    inputBg = 0xFFFFFFFF.toInt(),
    selectBg = 0xFFE5E5E5.toInt(),
    brand = 0xFF5686FE.toInt(),
    controlBorder = 0x1F000000,
    danger = 0xFFF25A5A.toInt(),
)

/**
 * 当前生效的面板配色：跟着 `Palette` 走。
 *
 * 为什么读 `Palette.isDark` 而不是再传一层参数：`ChatTheme` 用 `key(dark)` 强制整棵子树重建，
 * 换主题时这个函数必然被重新执行一次，读到的就是新主题；多传一层参数只会让每个子组件都多一个入参。
 */
internal fun settingsPalette(): SettingsPalette =
    if (Palette.isDark) SettingsDarkPalette else SettingsLightPalette

/** 抽屉顶两角的曲率，也是面板里所有控件圆角的基准（24）。 */
internal val SheetCornerRadius = 24.dp

/** 底部抽屉只圆上面两角：24 24 0 0。 */
private val SheetShape = RoundedCornerShape(topStart = SheetCornerRadius, topEnd = SheetCornerRadius)

/**
 * 尺寸/颜色令牌与设计规格表的对应关系，单独列出来给单元测试核对（`SettingsMetricsTest`）。
 *
 * 为什么要有这张表：像素这类东西最容易在后续改动里悄悄漂走（把 24dp 顺手写成 20dp 没人看得出来）。
 * 表里左值全部取自本文件真正用于布局的常量，右值是设计规格值；
 * 任何一边改了，`testDebugUnitTest` 会直接红。
 */
internal data class BaselineCheck(
    val item: String,
    /** 界面实际用的值（dp 或 CSS px 等价量）。 */
    val actual: Float,
    /** 设计规格值（dp）。 */
    val baseline: Float,
    /** 允许偏差（CSS px）：抗锯齿与取整只吃掉不到半格。 */
    val tolerance: Float = 0.5f,
)

/**
 * 规格核对表：几何项（单位 dp）。
 *
 * 圆角一律取 [ControlShapeCornerRadius] = 24，落地值由短边夹取决定：
 *  - 选择条目 56 高、输入胶囊与主按钮 52 高：24 不触发夹取，落地就是 24；
 *  - 次要按钮 44 高：24 超过短边一半，渲染器夹到 22；
 *  - 导航项 40 高：同样走 24 令牌，夹到 20——它是面板里唯一「不算选择条目/输入/按钮但也长成胶囊」
 *    的控件，跟着令牌走，面板里只留一套圆角口径。
 */
private fun renderedCorner(height: Dp): Float = minOf(ControlShapeCornerRadius.value, height.value / 2f)

internal val SettingsBaselineGeometry: List<BaselineCheck> = listOf(
    BaselineCheck("抽屉顶边距", SheetTopGap.value, 64f),
    BaselineCheck("抽屉内容内边距（左右）", SheetPaddingSide.value, 24f),
    BaselineCheck("抽屉内容内边距（上）", SheetPaddingTop.value, 19f),
    BaselineCheck("抽屉内容内边距（下）", SheetPaddingBottom.value, 22f),
    BaselineCheck("顶圆角", SheetCornerRadius.value, 24f),
    BaselineCheck("标题行盒高", HeaderHeight.value, 28f),
    BaselineCheck("标题与导航间距", HeaderGap.value, 7f),
    BaselineCheck("导航容器高", NavHeight.value, 48f),
    BaselineCheck("导航项高", NavHeight.value - NavInnerPadding.value * 2, 40f),
    BaselineCheck("导航项间距", NavGap.value, 4f),
    BaselineCheck("导航项渲染圆角（40 高被夹到半高）", renderedCorner(NavHeight - NavInnerPadding * 2), 20f),
    BaselineCheck("导航项宽（345−4 后对半）", (345f - NavGap.value) / 2f, 170.5f),
    BaselineCheck("内容区上内边距", ContentPaddingTop.value, 24f),
    BaselineCheck("字段行最小高", FieldRowMinHeight.value, 60f),
    BaselineCheck("字段行纵向内边距", FieldRowPaddingV.value, 12f),
    BaselineCheck("控件圆角令牌（条目/输入/按钮共用）", ControlShapeCornerRadius.value, 24f),
    BaselineCheck("输入胶囊高", InputPillHeight.value, 52f),
    BaselineCheck("输入胶囊渲染圆角（52 高，24 令牌不夹取）", renderedCorner(InputPillHeight), 24f),
    BaselineCheck("选择条目高", SelectRowHeight.value, 56f),
    BaselineCheck("选择条目渲染圆角（56 高，24 令牌不夹取）", renderedCorner(SelectRowHeight), 24f),
    BaselineCheck("次要按钮高", MinorButtonHeight.value, 44f),
    BaselineCheck("次要按钮渲染圆角（44 高被夹到半高）", renderedCorner(MinorButtonHeight), 22f),
    BaselineCheck("次要按钮最小宽", MinorButtonMinWidth.value, 72f),
    BaselineCheck("主按钮高", MajorButtonHeight.value, 52f),
    BaselineCheck("主按钮宽（345−8×2）", 345f - MajorButtonSideMargin.value * 2, 329f),
    BaselineCheck("主按钮渲染圆角（52 高，24 令牌不夹取）", renderedCorner(MajorButtonHeight), 24f),
)

/**
 * 基线核对表：颜色与遮罩不透明度。
 *
 * 左值取自**深色**色板，右值是设计规格值；
 * 浅色的一整套依据写在 [SettingsLightPalette] 的注释里，不在这张表里。
 */
internal val SettingsBaselineColors: List<Triple<String, Int, Int>> = listOf(
    Triple("面板底色", SettingsDarkPalette.panel and 0xFFFFFF, 0x2C2C2E),
    Triple("选中项底色", SettingsDarkPalette.tabSelected and 0xFFFFFF, 0x3D3D3E),
    Triple("输入胶囊底", SettingsDarkPalette.inputBg and 0xFFFFFF, 0x1B1B1C),
    Triple("下拉胶囊底", SettingsDarkPalette.selectBg and 0xFFFFFF, 0x43454A),
    Triple("主按钮底色", SettingsDarkPalette.brand and 0xFFFFFF, 0x5686FE),
    Triple("主文字", SettingsDarkPalette.textPrimary and 0xFFFFFF, 0xF9FAFB),
    Triple("次要文字", SettingsDarkPalette.textSecondary and 0xFFFFFF, 0xCFD3D6),
    Triple("三级文字", SettingsDarkPalette.textTertiary and 0xFFFFFF, 0xADB2B8),
    Triple("占位文字", SettingsDarkPalette.placeholder and 0xFFFFFF, 0x81858C),
    Triple("错误红", SettingsDarkPalette.danger and 0xFFFFFF, 0xF25A5A),
    // 遮罩 rgba(0,0,0,0.6)：alpha 0.6×255 = 153 = 0x99
    Triple("遮罩不透明度", SettingsDarkPalette.scrim ushr 24 and 0xFF, 153),
)

/**
 * 设置面板：开源 chat 在手机上的真实形态——**底部抽屉 + 顶部横排分段导航**。
 *
 * 为什么是 Dialog 而不是整页：设置浮在对话之上，关掉就回到原对话；
 * 做成整页会打断上下文（用户常是聊到一半去改提示词），也让侧边栏多一次页面切换。
 *
 * 为什么用 DialogProperties(decorFitsSystemWindows = false)：抽屉顶边要落在离屏幕顶 64 的位置，
 * 这个 64 是从屏幕物理顶边算起的，默认的 fit-system-windows 会
 * 把抽屉顶部压到状态栏以下。关掉之后自己铺满整屏、自己画遮罩，遮罩色才可控（见 Scrim）。
 *
 * 配色跟着主题走：面板内所有颜色都从 [settingsPalette] 取，浅色下就是浅底深字。
 * 遮罩也一样——深色 rgba(0,0,0,0.6)、浅色 rgba(0,0,0,0.24)。
 *
 * 关掉的方式三种都留：右上角 ×、点遮罩、返回键。
 */
@Composable
internal fun SettingsDialog(
    /** 聊天页那个 ViewModel：数据操作必须走它，才和会话列表共用同一个仓库实例。 */
    vm: ChatViewModel,
    apiKey: String,
    model: String,
    onModelChange: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    // 首次启动没有 Key 时直接落在「数据管理」：Key 输入在那页，省得用户自己猜在哪
    var section by rememberSaveable {
        mutableStateOf(if (apiKey.isBlank()) SECTION_DATA else SECTION_GENERAL)
    }
    // 草稿态：输入过程中不写盘，点「校验」时才把明文抛出去
    var draftKey by rememberSaveable { mutableStateOf(apiKey) }
    // 三个字段用本地草稿 + 立即写 Prefs：输入框的值由草稿驱动，避免「写盘→再读回来」的抖动
    var persona by remember { mutableStateOf(vm.personaPrompt) }
    var systemPrompt by remember { mutableStateOf(vm.systemPrompt) }
    var safetyEnabled by remember { mutableStateOf(vm.safetyCheckEnabled) }
    // 主题模式：直接读写 Prefs。它是进程内共享的 Compose 状态，所以这里一改，聊天页当场换色
    // （MainActivity 在每次组合时读同一个值，读到就重组），不需要重建 Activity。
    val context = LocalContext.current
    val prefs = remember(context) { Prefs(context) }
    val themeMode = prefs.themeMode
    // 语言 / 朗读音色 / 位置：这三项没有「立即生效」的副作用，仍需一份本地状态让下拉当场换字，
    // 同时每次改动都落 Prefs —— 下一句话、下一次朗读读到的是新值。
    var language by remember { mutableStateOf(prefs.language) }
    var ttsVoice by remember { mutableStateOf(prefs.ttsVoice) }
    // 字号档位：与主题同一套机制——写 Prefs 的进程内快照状态，消息区读到就当场重排
    var fontScale by remember { mutableStateOf(prefs.fontScale) }
    // 位置三级各存一份草稿：上一级一改，下一级立刻清空（界面上就是「下一级重新选」）
    var locationRegion by remember { mutableStateOf(prefs.locationRegion) }
    var locationProvince by remember { mutableStateOf(prefs.locationProvince) }
    var locationCity by remember { mutableStateOf(prefs.locationCity) }

    val data by vm.settingsData.collectAsState()
    val verifying by vm.verifying.collectAsState()
    val verifyMessage by vm.verifyMessage.collectAsState()

    // 打开时现查一次条数：否则显示的是上次关弹窗时的旧数字
    LaunchedEffect(Unit) { vm.refreshDataCounts() }

    var confirmDelete by remember { mutableStateOf(false) }
    // 关于页：null＝关闭；否则是当前所在的关于页（主页面或哪个子页）。作为设置 Dialog 内的全屏
    // 覆盖层打开，设置面板保持组合，关闭后分区/草稿/滚动位置都不动。状态提在这里是为了让
    // Dialog 的 onDismissRequest（系统返回键的兜底路径）也能按同一规则逐级返回，而不是关掉整个设置。
    var aboutRoute by rememberSaveable { mutableStateOf<AboutRoute?>(null) }
    val focusManager = LocalFocusManager.current

    // 导入：系统文件选择器单选一个 zip；用户取消（uri 为 null）当没点过，不改任何状态
    val pickArchive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importArchiveFromUri(uri)
    }
    // 导出：接口 29+ 写公共下载目录不需要权限；接口 26–28 先申请存储权限，拒绝后由 ViewModel 给出错误文案
    val requestLegacyStorage = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { vm.exportArchive() }
    fun exportArchive() {
        if (needsLegacyStoragePermission(context)) {
            requestLegacyStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            vm.exportArchive()
        }
    }

    val palette = settingsPalette()
    val parentPanel = Color(palette.panel)
    val parentPrimary = Color(palette.textPrimary)
    val parentSecondary = Color(palette.textSecondary)

    Dialog(
        // 系统返回键：关于页打开时先按 aboutBackTarget 逐级退回子页/关关于页，绝不把设置弹窗一起关掉；
        // 关于页关闭时才走原来的关闭逻辑（删除进行中不许点遮罩/返回关掉：事务还没结束就退出，界面看不到结果）。
        onDismissRequest = {
            val route = aboutRoute
            if (route != null) {
                aboutRoute = aboutBackTarget(route)
            } else if (!data.deleting) {
                onDismiss()
            }
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        // Dialog 自己的窗口默认只在状态栏以下，且带 0.6 的黑底。这里把它改成真正铺满整屏、
        // 关掉平台遮罩，遮罩与抽屉位置才由我们自己算（顶边 64 从屏幕物理顶边起算）。
        FullWindowDialog()
        Box(Modifier.fillMaxSize()) {
            // 遮罩：整屏一层（深色 60% 黑 / 浅色 24% 黑），点它关窗。Dialog 是独立窗口，
            // 拿不到下面的聊天页做 blur(2px)，只保留遮罩色（合成色按实测值取）。
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(palette.scrim))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { if (!data.deleting) onDismiss() },
            )
            val sheetTopGap = rememberSheetTopGap()
            Column(Modifier.fillMaxSize().padding(top = sheetTopGap)) {
                Sheet(
                    section = section,
                    onSelect = { section = it },
                    onClose = { if (!data.deleting) onDismiss() },
                    model = model,
                    onModelChange = onModelChange,
                    persona = persona,
                    // 改动立刻写 Prefs；下一句话就按新提示词发，不需要「保存」按钮
                    onPersonaChange = { persona = it; vm.personaPrompt = it },
                    systemPrompt = systemPrompt,
                    onSystemPromptChange = { systemPrompt = it; vm.systemPrompt = it },
                    safetyEnabled = safetyEnabled,
                    onSafetyChange = { safetyEnabled = it; vm.safetyCheckEnabled = it },
                    themeMode = themeMode,
                    onThemeModeChange = { prefs.themeMode = it },
                    language = language,
                    onLanguageChange = { language = it; prefs.language = it },
                    fontScale = fontScale,
                    onFontScaleChange = { fontScale = it; prefs.fontScale = it },
                    ttsVoice = ttsVoice,
                    onTtsVoiceChange = { ttsVoice = it; prefs.ttsVoice = it },
                    locationRegion = locationRegion,
                    locationProvince = locationProvince,
                    locationCity = locationCity,
                    // 三级一起落盘：region/province/city 是同一个字段族，分开写会出现「省已换、市还在」的中间态
                    onLocationChange = { region, province, city ->
                        locationRegion = region
                        locationProvince = province
                        locationCity = city
                        prefs.locationRegion = region
                        prefs.locationProvince = province
                        prefs.locationCity = city
                    },
                    draftKey = draftKey,
                    onKeyChange = { draftKey = it },
                    verifying = verifying,
                    verifyMessage = verifyMessage,
                    // 校验交给 ViewModel：它持有 viewModelScope 与 Prefs，界面只递明文
                    onVerify = { vm.verifyKey(draftKey) },
                    data = data,
                    onImport = { pickArchive.launch(ARCHIVE_PICKER_MIME_TYPES) },
                    onExport = { exportArchive() },
                    onDelete = { confirmDelete = true },
                    onAbout = {
                        // 先收起输入法（例如正在改提示词时点「关于」），关于页不显示键盘遮挡
                        focusManager.clearFocus()
                        aboutRoute = AboutRoute.Main
                    },
                )
            }
            // 关于页覆盖层：同一 Dialog 窗口内铺满全屏，盖在设置面板之上；设置面板仍在组合里，
            // 关闭关于页即原样露出，不改任何设置项状态。
            aboutRoute?.let { route ->
                AboutOverlay(
                    route = route,
                    onRouteChange = { aboutRoute = it },
                    onClose = { aboutRoute = null },
                )
            }
        }
    }

    // 删除不可恢复：确认框叠在设置面板之上，点外部不误关
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除所有对话") },
            text = { Text("删除后，所有对话都将被清空且无法找回。本地保存的附件及未发送的草稿也将被删除。") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.deleteAllSessions() }) {
                    Text("删除所有对话", color = Color(palette.danger))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消", color = parentSecondary) }
            },
            containerColor = parentPanel,
            titleContentColor = parentPrimary,
            textContentColor = parentSecondary,
        )
    }
}

/** 把 Dialog 的窗口改成真正的全屏窗口：铺满屏幕（含状态栏区域）+ 平台遮罩关到 0。
 *
 * 为什么需要这一步：DialogProperties(decorFitsSystemWindows = false) 只让内容不再被
 * 系统栏挤压，窗口本身仍然落在状态栏以下，并且默认带 0.6 的黑色背景。结果是抽屉顶边
 * 比规格的 64dp 多出一个状态栏高度（约 24dp），遮罩还会被叠两层。
 * 这两个都由这里一次性改掉，之后遮罩色就完全由色板的 scrim 决定。
 */
@Composable
private fun FullWindowDialog() {
    val view = LocalView.current
    LaunchedEffect(view) {
        val window = view.dialogWindow() ?: return@LaunchedEffect
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        )
        window.setDimAmount(0f)
        window.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
        )
    }
}

/**
 * 抽屉顶边要落在「屏幕物理顶边往下 64」（规格 64dp）。
 * 窗口从哪一行开始由平台决定（窗口压在状态栏下时内容坐标系就整体下移），
 * 所以这里量一次内容视图在屏幕里的 y，把差额从 64dp 里扣掉——顶边就恒等于目标位置，
 * 换设备或换系统栏策略都不用再改常量。
 */
@Composable
private fun rememberSheetTopGap(): Dp {
    val view = LocalView.current
    var windowTopDp by remember { mutableStateOf(0.dp) }
    LaunchedEffect(view) {
        view.post {
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            val density = view.resources.displayMetrics.density
            if (density > 0f) windowTopDp = (loc[1] / density).dp
        }
    }
    return (SheetTopGap - windowTopDp).coerceAtLeast(0.dp)
}

/** 顺着父链找 Dialog 的窗口：Compose 的 DialogLayout 实现了 DialogWindowProvider。 */
private fun View.dialogWindow(): Window? {
    var parent: ViewParent? = this.parent
    while (parent != null && parent !is DialogWindowProvider) {
        parent = (parent as? View)?.parent
    }
    return (parent as? DialogWindowProvider)?.window
}

/** 抽屉本体：面板底色 + 内描边 + 标题 / 导航 / 内容三段。 */
@Composable
private fun Sheet(
    section: Int,
    onSelect: (Int) -> Unit,
    onClose: () -> Unit,
    model: String,
    onModelChange: (String) -> Unit,
    persona: String,
    onPersonaChange: (String) -> Unit,
    systemPrompt: String,
    onSystemPromptChange: (String) -> Unit,
    safetyEnabled: Boolean,
    onSafetyChange: (Boolean) -> Unit,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    language: AppLanguage,
    onLanguageChange: (AppLanguage) -> Unit,
    fontScale: FontScale,
    onFontScaleChange: (FontScale) -> Unit,
    ttsVoice: String,
    onTtsVoiceChange: (String) -> Unit,
    locationRegion: String,
    locationProvince: String,
    locationCity: String,
    onLocationChange: (String, String, String) -> Unit,
    draftKey: String,
    onKeyChange: (String) -> Unit,
    verifying: Boolean,
    verifyMessage: String?,
    onVerify: () -> Unit,
    data: SettingsData,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onAbout: () -> Unit,
) {
    val palette = settingsPalette()
    Column(
        Modifier
            .fillMaxSize()
            .background(Color(palette.panel), SheetShape)
            // 内描边：border 画在形状内侧，等效于 1dp 内描边
            .border(ControlStrokeWidth, Color(palette.panelStroke), SheetShape)
            .padding(
                start = SheetPaddingSide,
                end = SheetPaddingSide,
                top = SheetPaddingTop,
                bottom = SheetPaddingBottom,
            ),
    ) {
        SheetHeader(onClose = onClose)
        Spacer(Modifier.height(HeaderGap))
        SheetNav(section = section, onSelect = onSelect)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (section == SECTION_GENERAL) {
                GeneralPage(
                    model = model,
                    onModelChange = onModelChange,
                    systemPrompt = systemPrompt,
                    onSystemPromptChange = onSystemPromptChange,
                    persona = persona,
                    onPersonaChange = onPersonaChange,
                    themeMode = themeMode,
                    onThemeModeChange = onThemeModeChange,
                    language = language,
                    onLanguageChange = onLanguageChange,
                    fontScale = fontScale,
                    onFontScaleChange = onFontScaleChange,
                    ttsVoice = ttsVoice,
                    onTtsVoiceChange = onTtsVoiceChange,
                    locationRegion = locationRegion,
                    locationProvince = locationProvince,
                    locationCity = locationCity,
                    onLocationChange = onLocationChange,
                    safetyEnabled = safetyEnabled,
                    onSafetyChange = onSafetyChange,
                )
            } else {
                DataPage(
                    draftKey = draftKey,
                    onKeyChange = onKeyChange,
                    verifying = verifying,
                    verifyMessage = verifyMessage,
                    onVerify = onVerify,
                    data = data,
                    onImport = onImport,
                    onExport = onExport,
                    onDelete = onDelete,
                )
            }
        }
        // 底部固定一行「关于」：通用/数据两个分区都看得到，不随内容滚走
        SheetFooterAbout(onAbout = onAbout)
    }
}

/**
 * 设置弹窗底部一行「关于」：在内容区下方固定显示，点开全屏关于页（[AboutOverlay]）。
 * 行高 56 与选择条目同档，左侧信息图标 + 「关于」+ 右侧箭头；上下用分隔线与设置项隔开。
 */
@Composable
private fun SheetFooterAbout(onAbout: () -> Unit) {
    val palette = settingsPalette()
    RowDivider()
    Row(
        Modifier
            .fillMaxWidth()
            .height(SelectRowHeight)
            .clip(ControlShape)
            .clickable { onAbout() }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.Info,
            contentDescription = null,
            tint = Color(palette.textSecondary),
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = "关于",
            style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
            color = Color(palette.textPrimary),
            modifier = Modifier.weight(1f),
        )
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = Color(palette.textTertiary),
            modifier = Modifier.size(18.dp),
        )
    }
}

/** 标题栏：左「设置」16/24 字重 500，右关闭 28×28（图标 14）。 */
@Composable
private fun SheetHeader(onClose: () -> Unit) {
    val palette = settingsPalette()
    Row(
        Modifier.fillMaxWidth().height(HeaderHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "设置",
            style = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
            color = Color(palette.textPrimary),
            modifier = Modifier.weight(1f),
        )
        Box(
            Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable { onClose() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.Close,
                contentDescription = "关闭",
                tint = Color(palette.textPrimary),
                // 图标盒 14dp；叉号墨迹约占盒子的 73%（约 10.2dp）。
                // Material 的叉号只占视口 55%，14dp 的墨迹只有 7.6 CSS px，肉眼明显偏小；
                // 取 18dp 后墨迹 9.8 CSS px，与参考图的叉号大小对齐。
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** 顶部横排分段导航：容器 48 高、项 40 高（各占一半）、圆角 12、图标 16。 */
@Composable
private fun SheetNav(section: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = NavMarginTop)
            .height(NavHeight)
            .padding(vertical = NavInnerPadding),
        horizontalArrangement = Arrangement.spacedBy(NavGap),
    ) {
        NavItem(
            label = "通用设置",
            icon = Icons.Outlined.Settings,
            selected = section == SECTION_GENERAL,
            modifier = Modifier.weight(1f),
            onClick = { onSelect(SECTION_GENERAL) },
        )
        NavItem(
            label = "数据管理",
            icon = Icons.Outlined.Storage,
            selected = section == SECTION_DATA,
            modifier = Modifier.weight(1f),
            onClick = { onSelect(SECTION_DATA) },
        )
    }
}

@Composable
private fun NavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = settingsPalette()
    Row(
        modifier
            .fillMaxHeight()
            // 圆角填充块表示选中：和侧边栏会话选中态用同一套「填充而非描边」的表达。
            // 圆角跟着面板的 24 令牌走（40 高会被夹到 20），面板里只留一套圆角口径
            .background(
                if (selected) Color(palette.tabSelected) else Color.Transparent,
                ControlShape,
            )
            .clickable { onClick() }
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Color(palette.textPrimary), modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            // 未选中也是主文字色：两项文字色都是 #F9FAFB，靠底色区分选中
            style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
            color = Color(palette.textPrimary),
            // 分类名不折行：宁可截断也不要变成两行
            maxLines = 1,
        )
    }
}

/**
 * 通用页。行序参照开源 chat-demo 设置页的相对顺序（`SettingsDialog.tsx:101-110`）并按项目需要调整：
 * 模型 → 系统提示词 → 人格提示词 → 主题 → 语言 → 朗读音色 → 位置信息 → 安全审核。
 *  - 模型放在最前；
 *  - 系统提示词紧接模型：改完就能在下一句回答里看到效果；
 *  - 人格提示词紧跟系统提示词：它俩是「一起发出去的一段话」（人格接在系统后面，见
 *    [SettingsPrompts.compose]）；中间隔着别的行，改完就看不出是同一回事；
 *  - 开关类行不在这里：深度思考只由输入条上的思考芯片控，自动朗读只由对话页顶栏的喇叭按钮控
 *    （写 `Prefs.ttsEnabled`），设置里再放一个就是两处状态、两处打架。
 */
@Composable
private fun GeneralPage(
    model: String,
    onModelChange: (String) -> Unit,
    systemPrompt: String,
    onSystemPromptChange: (String) -> Unit,
    persona: String,
    onPersonaChange: (String) -> Unit,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    language: AppLanguage,
    onLanguageChange: (AppLanguage) -> Unit,
    fontScale: FontScale,
    onFontScaleChange: (FontScale) -> Unit,
    ttsVoice: String,
    onTtsVoiceChange: (String) -> Unit,
    locationRegion: String,
    locationProvince: String,
    locationCity: String,
    onLocationChange: (String, String, String) -> Unit,
    safetyEnabled: Boolean,
    onSafetyChange: (Boolean) -> Unit,
) {
    // 一级地区清单由进程启动时预热；还没好就放到后台线程取，主线程只读现成的值。
    val regionOptions by produceState(initialValue = LocationOptions.cachedRegionOptions()) {
        if (value == null) {
            value = withContext(Dispatchers.Default) { LocationOptions.regionOptions }
        }
    }
    val countryOptions = remember(regionOptions) {
        regionOptions?.let { listOf("" to "不设置") + it }
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = ContentPaddingTop, bottom = 8.dp),
    ) {
        // 模型：当前分发型只提供 flash（v4-pro 因服务端 latest_reminder 限制暂下架）。
        // 行保留用于展示当前实际使用的模型；列表来自数据层 RELEASE_MODELS，只给模型名，不带「快 / 更强」这类评价。
        SelectField(
            title = "模型",
            value = model,
            options = RELEASE_MODELS.map { it to it },
            onSelect = onModelChange,
            description = "当前回答用的模型",
        )
        RowDivider()
        // 系统提示词：默认预填开源 chat-demo 的系统提示词；删空＝不发用户填的那段，隐藏的系统使用说明照常附带
        PromptField(
            label = "系统提示词",
            value = systemPrompt,
            placeholder = "留空＝不发送你填写的系统提示词",
            actionLabel = if (systemPrompt.isNotEmpty()) "清空" else null,
            onAction = { onSystemPromptChange("") },
            onValueChange = onSystemPromptChange,
            // 说清「清空 vs 隐藏说明」两件事：清空只是不再发这一栏的内容，
            // 「如何使用对话中的 latest_reminder」那段说明始终由请求侧附带，不在这一栏、也不可编辑
            description = "清空后不再发送你填写的系统提示词；系统使用说明始终自动附带。改完下一句话生效。",
        )
        RowDivider()
        // 人格提示词紧跟系统提示词：两者拼成同一个 system 字段（中间空两行），
        // 放在一起才看得出「先写身份、再写语气」的顺序
        PromptField(
            label = "人格提示词",
            value = persona,
            placeholder = "例如：说话简洁直接，不用敬语，先给结论。留空则不追加。",
            actionLabel = if (persona.isNotEmpty()) "清空" else null,
            onAction = { onPersonaChange("") },
            onValueChange = onPersonaChange,
            description = "会接在系统提示词后面一起发送，只对这台设备生效；系统提示词栏的默认身份句只是默认值，可改可清空。",
        )
        RowDivider()
        // 主题：默认跟随系统；另两项是显式覆盖（系统深色但想用浅色，反之亦然）
        SelectField(
            title = "主题",
            value = THEME_LABELS[themeMode.key] ?: themeMode.key,
            options = THEME_OPTIONS,
            onSelect = { key -> ThemeMode.values().firstOrNull { it.key == key }?.let(onThemeModeChange) },
            description = "默认跟随系统深浅色",
        )
        RowDivider()
        // 字号：只作用于消息区（正文 + 思考正文）；不整屏换 density，
        // 这里刻意不照抄——输入条与设置页跟着放大只会让可点区域错位，见 ui/theme/Typography.kt
        SelectField(
            title = "字号",
            value = FONT_SCALE_LABELS[fontScale.key] ?: fontScale.key,
            options = FONT_SCALE_OPTIONS,
            onSelect = { key ->
                FontScale.values().firstOrNull { it.key == key }?.let(onFontScaleChange)
            },
            description = "只影响消息区的正文与思考正文，输入条与设置页不变。",
        )
        RowDivider()
        SelectField(
            title = "语言",
            value = LANGUAGE_LABELS[language.key] ?: language.key,
            options = LANGUAGE_OPTIONS,
            onSelect = { key ->
                AppLanguage.values().firstOrNull { it.key == key }?.let(onLanguageChange)
            },
            // 这一项只决定注入给模型的元信息里的语言项（以及隐藏说明用中文还是英文），界面文案仍固定中文
            description = "只影响注入给模型的元信息与系统使用说明，界面暂固定中文",
        )
        RowDivider()
        // 朗读音色：值域只有一处（net/TtsVoice），连条目文案都挂在它身上；
        // 存的是原值字符串，读回来先过 fromId 校正，历史脏数据不会让条目留空
        SelectField(
            title = "朗读音色",
            value = TtsVoice.fromId(ttsVoice).label,
            options = TtsVoice.entries.map { it.id to it.label },
            onSelect = onTtsVoiceChange,
            description = "朗读正文时用的音色",
        )
        RowDivider()
        // 位置信息：开源 chat 是手选地区，用途是把城市注入「最新提醒」，不是定位权限。
        // 三级逐层展开：选完国家/地区才出现省，选完省才出现市（开源 SettingsDialog.tsx:331-393 同构）
        BlockRow(
            title = "位置信息",
            description = "只在本机保存，用来让模型知道当地日期与所在城市；逐级选择，不选则不注入。",
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // 一级：国家 / 地区。250 项不一次全组合，用惰性列表只组合视口内的几行；
                // 后台预热还没完成时先不可点，清单到了才可展开（避免打开一个只有「不设置」的残缺菜单）
                SelectRow(
                    title = "国家 / 地区",
                    value = if (locationRegion.isEmpty()) "" else LocationOptions.regionLabel(locationRegion),
                    options = countryOptions.orEmpty(),
                    enabled = countryOptions != null,
                    lazyMenu = true,
                    onSelect = { region ->
                        // 换国家时把省、市一起清掉：别的地区没有这两级，留着就是一条没法解释的脏值
                        onLocationChange(region, "", "")
                    },
                    placeholder = "不设置",
                )
                // 二级：省 / 直辖市。只有中国大陆有这一级（开源 location.ts:39-41：非中国只记 region）
                if (locationRegion == "CN") {
                    SelectRow(
                        title = "省份",
                        value = if (locationProvince.isEmpty()) "" else LocationOptions.provinceLabel(locationProvince),
                        options = listOf("" to "不限省份") + LocationOptions.provinces,
                        onSelect = { province ->
                            // 换省时清市：市必须属于省，不清就会留下「京籍沪市」这种脏组合
                            onLocationChange(locationRegion, province, "")
                        },
                        placeholder = "不限省份",
                    )
                    // 三级：市 / 地区。选了省才出现；香港、澳门在开源清单里没有市，不出现这一级
                    if (locationProvince.isNotEmpty()) {
                        val cities = LocationOptions.citiesOf(locationProvince)
                        if (cities.isNotEmpty()) {
                            SelectRow(
                                title = "城市",
                                value = if (locationCity.isEmpty()) "" else LocationOptions.cityLabel(locationCity),
                                options = listOf("" to "不限城市") + cities,
                                onSelect = { city -> onLocationChange(locationRegion, locationProvince, city) },
                                placeholder = "不限城市",
                            )
                        }
                    }
                }
                // 只到国家时给一句状态说明：省/市是本应用的级联语义，不是控件缺了。
                // 少了这句，用户看到只剩一个条目会以为界面坏了。
                if (locationRegion.isNotEmpty() && locationRegion != "CN") {
                    Text(
                        text = "已选 ${LocationOptions.regionLabel(locationRegion)}；省份与城市仅中国大陆可选。",
                        style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                        color = Color(settingsPalette().textTertiary),
                    )
                }
            }
        }
        RowDivider()
        FieldRow(title = "安全审核", description = "关闭后请求不携带 safety_check") {
            Switch(checked = safetyEnabled, onCheckedChange = onSafetyChange)
        }
    }
}

/** 数据页：API Key、导入、导出、删除（+ 本地条数与底部说明）。 */
@Composable
private fun DataPage(
    draftKey: String,
    onKeyChange: (String) -> Unit,
    verifying: Boolean,
    verifyMessage: String?,
    onVerify: () -> Unit,
    data: SettingsData,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = settingsPalette()
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = ContentPaddingTop, bottom = 8.dp),
    ) {
        // API Key 块：字段总高 106 = 12 上 / 22 标题 / 8 间距 / 52 输入 / 12 下
        Column(Modifier.fillMaxWidth().padding(vertical = FieldRowPaddingV)) {
            Text(
                text = "输入 API Key 开始使用",
                style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
                color = Color(palette.textPrimary),
            )
            Spacer(Modifier.height(8.dp))
            KeyInputPill(value = draftKey, onValueChange = onKeyChange)
            if (verifyMessage != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = verifyMessage,
                    style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                    color = Color(palette.textTertiary),
                )
            }
        }
        RowDivider()
        ActionFieldRow(
            title = "导入历史对话",
            description = "从系统文件选择器选择一个 ZIP，导入会覆盖全部本地对话和附件。",
            actionLabel = "导入",
            enabled = !data.busy,
            onClick = onImport,
        )
        RowDivider()
        ActionFieldRow(
            title = "导出所有历史对话",
            description = "包含所有历史对话及本地图片原件；其他附件仅保留文件信息，不包含 API Key。",
            actionLabel = "导出",
            enabled = !data.busy,
            onClick = onExport,
        )
        RowDivider()
        ActionFieldRow(
            title = "删除所有对话",
            description = null,
            actionLabel = if (data.deleting) "删除中…" else "删除",
            enabled = !data.busy,
            danger = true,
            onClick = onDelete,
        )

        // 主按钮照开源的手机版：有 Key 可校验时出现，329×52、圆角 24（套统一令牌）、#5686FE
        if (draftKey.isNotBlank()) {
            MajorButton(
                label = if (verifying) "校验中…" else "校验",
                enabled = !verifying,
                onClick = onVerify,
            )
        }

        // 现查的条数：导入或删除后这里会立刻变，是「数据真的动了」的第一现场观察点
        Text(
            text = "本地现有 ${data.sessionCount} 个对话、${data.messageCount} 条消息",
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = Color(palette.textTertiary),
            modifier = Modifier.padding(top = 12.dp),
        )
        // 导入进度：大包要跑几十秒到几分钟，没有这一行用户会当成卡死
        // （导入是覆盖式的，中途被杀就等于白跑一趟）。位置固定在结果文案上方，
        // 导入结束这一行消失、结果文案出现，两者不会同时挤在这里。
        val progress = data.importProgress
        if (progress != null) {
            Text(
                text = importProgressText(progress),
                style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                color = Color(palette.brand),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (data.status != null) {
            Text(
                text = data.status!!,
                style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                color = if (data.isError) Color(palette.danger) else Color(palette.textSecondary),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        // 底部说明：导出落到哪、会不会自动弹分享；导入从哪选、复制到归档目录、覆盖且不保留旧归档
        Text(
            text = DATA_MANAGEMENT_NOTE,
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = Color(palette.textTertiary),
            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
        )
    }
}

/**
 * 一行字段：左标题（14/22）+ 说明（12/18），右控件。最小高 60、上下内边距 12。
 * 整行不响应点击：设置项里只有右侧控件本身可点（下拉/开关），点标题不该误触。
 */
@Composable
private fun FieldRow(
    title: String,
    description: String?,
    control: @Composable () -> Unit,
) {
    val palette = settingsPalette()
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = FieldRowMinHeight)
            .padding(vertical = FieldRowPaddingV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
                color = Color(palette.textPrimary),
            )
            if (description != null) {
                Text(
                    text = description,
                    style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                    color = Color(palette.textTertiary),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        control()
    }
}

/**
 * 整行块：标题 + 说明在上、控件占满下一行（位置信息要放两个下拉，右侧控件位放不下）。
 * 纵向节奏与 [FieldRow] 一致（上下 12），所以交错出现时行距不会忽大忽小。
 */
@Composable
private fun BlockRow(
    title: String,
    description: String?,
    control: @Composable () -> Unit,
) {
    val palette = settingsPalette()
    Column(Modifier.fillMaxWidth().padding(vertical = FieldRowPaddingV)) {
        Text(
            text = title,
            style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
            color = Color(palette.textPrimary),
        )
        if (description != null) {
            Text(
                text = description,
                style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                color = Color(palette.textTertiary),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        control()
    }
}

/** 行间分隔线：规格为 1dp 内描边 rgba(255,255,255,0.06)，渲染色 ≈ #38383A。 */
@Composable
private fun RowDivider() {
    val palette = settingsPalette()
    Box(Modifier.fillMaxWidth().height(1.dp).background(Color(palette.panelStroke)))
}

/**
 * 选择条目：整行 56 高、圆角 [ControlShape]（24，不触发夹取）、1dp 描边；
 * 左条目名，右当前值 + 14 的箭头，点开弹出选择器。
 *
 * 为什么不用矮胶囊：24 的圆角在 36 高的胶囊上会被短边夹到 18，看着比面板顶角扁一档；
 * 控件加高到 56 之后令牌原样落地，面板里所有圆角是同一档。
 * 描边与输入胶囊、按钮共用色板 `controlBorder`：四类控件同一种「浅底块 + 细描边」的边界表达。
 *
 * [lazyMenu] 只给条目很多的下拉用（国家/地区 250 项）：展开时只组合视口里的行，
 * 锚点、对齐与关闭行为仍由 [AnchoredLazyDropdownMenu] 按同一套规则处理。
 * [enabled] 为 false 时整行不可点，用于条目还在后台准备的短暂间隙。
 */
@Composable
private fun SelectRow(
    title: String,
    value: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
    placeholder: String = "未选择",
    enabled: Boolean = true,
    lazyMenu: Boolean = false,
) {
    val palette = settingsPalette()
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(SelectRowHeight)
                .clip(ControlShape)
                .background(Color(palette.selectBg))
                .border(ControlStrokeWidth, Color(palette.controlBorder), ControlShape)
                .padding(start = 16.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 标题只是这一行的名字，不可点：点它不该弹下拉（避免点标题误触）
            Text(
                text = title,
                style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
                color = Color(palette.textPrimary),
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            // 可点的只有右侧这块「当前值 + 箭头」：它才是下拉控件本身。
            // 左边 12dp 是原来标题与值之间的间距，并进点击区——间距空着也点不出东西，太小反而难点中。
            //
            // 这个 Box 同时是下拉浮层的锚点：浮层右边缘与控件右边缘对齐、向下展开。
            // 以前菜单挂在整行的 Box 上，Material3 把浮层左边缘贴到整行左边缘，于是盖住左边的标题。
            Box(Modifier.fillMaxHeight()) {
                Row(
                    Modifier
                        .fillMaxHeight()
                        .clickable(enabled = enabled) { expanded = true }
                        .padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = value.ifEmpty { placeholder },
                        style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
                        color = if (value.isEmpty()) Color(palette.textTertiary) else Color(palette.textSecondary),
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = Color(palette.textSecondary),
                        modifier = Modifier.size(14.dp),
                    )
                }
                if (lazyMenu) {
                    // LazyColumn 不会按子项自适应宽度：菜单里的中文名由汉字与全角括号组成、字宽一致，
                    // 最长的一条就是最宽的；只量这一条再加 DropdownMenuItem 的水平内边距，
                    // 不在界面线程把 250 条文字全量排版一遍；宽度夹到 DropdownMenuItem 自身的
                    // 最小/最大宽（112 / 280 dp）。
                    val textMeasurer = rememberTextMeasurer()
                    val density = LocalDensity.current
                    val layoutDirection = LocalLayoutDirection.current
                    val menuWidth = remember(options, textMeasurer, density, layoutDirection) {
                        val style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp)
                        val longest = options.maxByOrNull { it.second.length }?.second.orEmpty()
                        val widestText = if (longest.isEmpty()) {
                            0
                        } else {
                            textMeasurer.measure(longest, style, softWrap = false, maxLines = 1).size.width
                        }
                        val padding = MenuDefaults.DropdownMenuItemContentPadding
                        val widest = with(density) {
                            val paddingPx = (padding.calculateStartPadding(layoutDirection) +
                                padding.calculateEndPadding(layoutDirection)).roundToPx()
                            (widestText + paddingPx + 1).toDp()
                        }
                        widest.coerceIn(112.dp, 280.dp)
                    }
                    AnchoredLazyDropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        alignEnd = true,
                        width = menuWidth,
                        containerColor = Color(palette.panel),
                    ) {
                        items(options, key = { it.first }) { (id, text) ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text,
                                        style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
                                        color = Color(palette.textPrimary),
                                    )
                                },
                                onClick = { expanded = false; onSelect(id) },
                            )
                        }
                    }
                } else {
                    AnchoredDropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        alignEnd = true,
                        containerColor = Color(palette.panel),
                    ) {
                        options.forEach { (id, text) ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text,
                                        style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
                                        color = Color(palette.textPrimary),
                                    )
                                },
                                onClick = { expanded = false; onSelect(id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 带说明的选择条目：控件行（[SelectRow]）+ 下方一行说明，纵向节奏与 [FieldRow] 一致（上下 12）。
 */
@Composable
private fun SelectField(
    title: String,
    value: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
    description: String? = null,
    placeholder: String = "未选择",
) {
    val palette = settingsPalette()
    Column(Modifier.fillMaxWidth().padding(vertical = FieldRowPaddingV)) {
        SelectRow(title, value, options, onSelect, placeholder)
        if (description != null) {
            Text(
                text = description,
                style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                color = Color(palette.textTertiary),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/** 多行提示词：标题行（右侧可带一个小动作）+ 描边输入块（min-height 88、圆角 24 = ControlShape）。 */
@Composable
private fun PromptField(
    label: String,
    value: String,
    placeholder: String,
    actionLabel: String?,
    onAction: () -> Unit,
    onValueChange: (String) -> Unit,
    description: String,
) {
    val palette = settingsPalette()
    Column(Modifier.fillMaxWidth().padding(vertical = FieldRowPaddingV)) {
        Row(Modifier.fillMaxWidth().height(22.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
                color = Color(palette.textPrimary),
                modifier = Modifier.weight(1f),
            )
            // 有内容才给清空/恢复：空的时候这个按钮没有意义，只会占位置
            if (actionLabel != null) {
                Text(
                    text = actionLabel,
                    style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                    color = Color(palette.brand),
                    modifier = Modifier.clickable { onAction() }.padding(horizontal = 4.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 88.dp)
                .border(ControlStrokeWidth, Color(palette.controlBorder), ControlShape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, color = Color(palette.textPrimary)),
                cursorBrush = SolidColor(Color(palette.brand)),
                modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp),
                decorationBox = { inner ->
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
                            color = Color(palette.placeholder),
                        )
                    }
                    inner()
                },
            )
        }
        Text(
            text = description,
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = Color(palette.textTertiary),
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/**
 * API Key 输入胶囊：52 高、圆角 24、输入底、1dp 描边（常态 `controlBorder`、聚焦品牌色）、默认打码。
 *
 * 与下拉、按钮共用 [ControlShape] 与同一条描边：设置面板里四类控件是同一套边界语言。
 * 常态也要画描边（不只是聚焦时）：浅色主题下白色输入底压在 #F5F5F5 面板上，
 * 没有描边连边界都看不出来。
 */
@Composable
private fun KeyInputPill(value: String, onValueChange: (String) -> Unit) {
    val palette = settingsPalette()
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .height(InputPillHeight)
            .background(Color(palette.inputBg), ControlShape)
            .border(
                ControlStrokeWidth,
                if (focused) Color(palette.brand) else Color(palette.controlBorder),
                ControlShape,
            )
            .padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            // 默认打码：设置页常被旁人看到，明文没必要一直亮着；校验成功后 Key 已存进 Prefs
            visualTransformation = PasswordVisualTransformation(),
            textStyle = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, color = Color(palette.textPrimary)),
            cursorBrush = SolidColor(Color(palette.brand)),
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { focused = it.isFocused },
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    Text(
                        text = "请输入 API Key",
                        style = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
                        color = Color(palette.placeholder),
                    )
                }
                inner()
            },
        )
    }
}

/** 数据页的一行操作：左标题+说明，右 72×44 描边胶囊按钮。 */
@Composable
private fun ActionFieldRow(
    title: String,
    description: String?,
    actionLabel: String,
    enabled: Boolean,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = settingsPalette()
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = FieldRowMinHeight)
            .padding(vertical = FieldRowPaddingV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
                color = Color(palette.textPrimary),
            )
            if (description != null) {
                Text(
                    text = description,
                    style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                    color = Color(palette.textTertiary),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        MinorButton(
            label = actionLabel,
            enabled = enabled,
            danger = danger,
            onClick = onClick,
        )
    }
}

/** 次要按钮：72×44、圆角 24（44 高会被夹到 22）、1dp 描边（与下拉/输入同一条 controlBorder）、底透明；危险态换成错误红。 */
@Composable
private fun MinorButton(label: String, enabled: Boolean, danger: Boolean, onClick: () -> Unit) {
    val palette = settingsPalette()
    val stroke = if (danger) Color(palette.danger) else Color(palette.controlBorder)
    val tint = if (danger) Color(palette.danger) else Color(palette.textPrimary)
    Box(
        Modifier
            .widthIn(min = MinorButtonMinWidth)
            .height(MinorButtonHeight)
            // 禁用态整块降到 [MinorButtonDisabledAlpha]：导入这类长任务期间三个按钮一起不可点，
            // 只换文字色视觉上看不出「正忙」。
            // 用 alpha 而不是灰底：它只走绘制层，尺寸、内边距、圆角、文案一个像素都不动，启用即恢复。
            .alpha(minorButtonAlpha(enabled))
            .clip(ControlShape)
            .border(ControlStrokeWidth, stroke, ControlShape)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
            color = tint,
            maxLines = 1,
        )
    }
}

/**
 * 次要按钮的不透明度：启用 1，禁用 [MinorButtonDisabledAlpha]。
 *
 * 抽成函数是为了能单测（[SettingsMetricsTest] 钉住「禁用必须明显更淡」），
 * 组合代码只调它，不在两处各写一个字面量。
 */
internal fun minorButtonAlpha(enabled: Boolean): Float = if (enabled) 1f else MinorButtonDisabledAlpha

/**
 * 禁用态的不透明度：38%（Material 的禁用档）。深色面板上白字落到中灰，一眼看得出「正忙、点不动」，
 * 字仍读得清。它只影响绘制，不改布局与尺寸，所以布局规格一条都不用动。
 */
internal const val MinorButtonDisabledAlpha = 0.38f

/** 主按钮：329×52、圆角 24、品牌色底、字 17/24 字重 500、白字。 */
@Composable
private fun MajorButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = settingsPalette()
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = MajorButtonSideMargin, vertical = 16.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(MajorButtonHeight)
                .background(
                    if (enabled) Color(palette.brand) else Color(palette.brand).copy(alpha = 0.5f),
                    ControlShape,
                )
                .clickable(enabled = enabled) { onClick() },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
                color = Color.White,
            )
        }
    }
}

// 模型选项统一由数据层 `RELEASE_MODELS` 给出（id 就是请求体里的模型名，避免界面再映射一次）：
// 当前分发型只分发 deepseek-flash，v4-pro 因服务端 latest_reminder 限制暂下架，
// 恢复时把模型名加回数据层清单即可。选项**不带任何评价词**：「快 / 更强」是产品文案，不是型号的一部分。

/** 主题选项：id 用 `ThemeMode.key`，与 Prefs 里存的值同一套字面量。 */
private val THEME_OPTIONS = listOf(
    ThemeMode.FOLLOW_SYSTEM.key to "跟随系统",
    ThemeMode.LIGHT.key to "浅色",
    ThemeMode.DARK.key to "深色",
)

private val THEME_LABELS = THEME_OPTIONS.toMap()

/** 语言选项：id 用 `AppLanguage.key`（开源 chat 的 `zh-CN` / `en-US`），文案照它的 i18n。 */
private val LANGUAGE_OPTIONS = listOf(
    AppLanguage.ZH_CN.key to "简体中文",
    AppLanguage.EN_US.key to "English",
)

private val LANGUAGE_LABELS = LANGUAGE_OPTIONS.toMap()

/**
 * 字号档位：id 用 `FontScale.key`，文案用「小 / 标准 / 大」。
 *
 * 不带百分数（「85%」之类）：用户不关心系数，只关心「大一点/小一点」；
 * 系数是给 `ui/theme/Typography.kt` 算的，不是给界面上看的。
 */
private val FONT_SCALE_OPTIONS = listOf(
    FontScale.SMALL.key to "小",
    FontScale.STANDARD.key to "标准",
    FontScale.LARGE.key to "大",
)

private val FONT_SCALE_LABELS = FONT_SCALE_OPTIONS.toMap()
