package com.namezx.nxchat.ui.settings

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.pm.PackageInfoCompat
import com.namezx.nxchat.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ── 文案常量 ──────────────────────────────────────────────────────────────────────────────
// 界面语言固定中文（与现有设置面板一致）；常量集中在这里，单测可以直接钉住措辞与禁用词。
// 定位：本应用是复刻 DeepSeek 官方 App 体验的第三方客户端，仅支持 DeepSeek、当前仅支持
// deepseek-flash；不得出现「兼容其他 AI / 多种模型 / 多服务商」或任何暗示官方关系的说法。

/** 品牌区定位句（必须紧邻非官方声明：下方紧跟「非官方客户端」徽标与免责声明卡片）。 */
internal const val ABOUT_TAGLINE: String = "复刻 DeepSeek 官方 App 体验的第三方客户端"

/** 模型范围说明。 */
internal const val ABOUT_MODEL_LINE: String = "仅支持 DeepSeek · 当前仅支持 deepseek-flash"

/** 应用名下方的小徽标，紧挨着定位句，避免「复刻官方体验」被误读为官方出品。 */
internal const val ABOUT_NON_OFFICIAL_BADGE: String = "非官方客户端"

/** 免责声明第一段（必须原文展示在关于主页面，不可折叠）。 */
internal const val ABOUT_DISCLAIMER_1: String =
    "本应用为个人开发的非官方客户端，部分实现移植自 DeepSeek 开源项目 chat-demo（MIT 许可）。"

/** 免责声明第二段（必须原文展示在关于主页面，不可折叠）。 */
internal const val ABOUT_DISCLAIMER_2: String =
    "非官方项目，与 DeepSeek 无隶属关系，也未获其背书或支持。"

/** 可选的补充事实。 */
internal const val ABOUT_COMPAT_NOTE: String = "兼容官方导出格式，可导入 chat-demo 导出的 ZIP。"

/** 本项目许可摘要行。 */
internal const val ABOUT_LICENSE_LINE: String = "MIT License · Copyright (c) 2026 namezx"

/** 页脚版权行。 */
internal const val ABOUT_COPYRIGHT_LINE: String = "© 2026 namezx"

/** 本项目 MIT 全文在生成 assets 里的路径（由 Gradle syncLicenseAssets 从仓库根 LICENSE 复制）。 */
internal const val ASSET_LICENSE: String = "licenses/LICENSE"

/** 第三方许可与署名原文在生成 assets 里的路径（来自仓库根 THIRD-PARTY-NOTICES.md）。 */
internal const val ASSET_THIRD_PARTY_NOTICES: String = "licenses/THIRD-PARTY-NOTICES.md"

// ── 导航 ──────────────────────────────────────────────────────────────────────────────────

/** 关于页内的四个页面：主页面 + 三个只读子页。 */
internal enum class AboutRoute { Main, License, NoticesList, NoticesRaw }

/**
 * 返回上一级的目标；返回 null 表示关闭关于页、回到设置弹窗。
 *
 * 系统返回键与顶部返回箭头共用这一条规则：先逐级退回子页，最后才关关于页；
 * 打开第三方许可原文（NoticesRaw）是从列表页点进去的，返回时先回列表页再回关于主页面。
 */
internal fun aboutBackTarget(route: AboutRoute): AboutRoute? = when (route) {
    AboutRoute.Main -> null
    AboutRoute.License -> AboutRoute.Main
    AboutRoute.NoticesList -> AboutRoute.Main
    AboutRoute.NoticesRaw -> AboutRoute.NoticesList
}

// ── 运行时应用标识 ─────────────────────────────────────────────────────────────────────────

/** 运行时读到的版本信息（不写死版本号，不依赖 BuildConfig）。 */
private data class AppVersionInfo(val versionName: String, val versionCode: Long)

/** 版本展示文案：「版本 0.1.0（1）」。 */
internal fun formatVersionLabel(versionName: String, versionCode: Long): String =
    "版本 $versionName（$versionCode）"

/** 包名展示文案：「包名 com.namezx.nxchat」。 */
internal fun formatPackageLabel(packageName: String): String = "包名 $packageName"

/** 走 PackageManager 读 versionName 与 longVersionCode；失败返回 null，界面显示「版本 未知」而不崩。 */
private fun readAppVersion(context: Context): AppVersionInfo? = runCatching {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    AppVersionInfo(
        versionName = info.versionName ?: "未知",
        versionCode = PackageInfoCompat.getLongVersionCode(info),
    )
}.getOrNull()

// ── 关于页覆盖层 ───────────────────────────────────────────────────────────────────────────

/**
 * 关于页：铺满整个设置 Dialog 窗口的不透明覆盖层。
 *
 * 为什么是覆盖层而不是替换设置内容或另开 Dialog：
 *  - 覆盖层是设置 Dialog 内 Box 的最后一个兄弟，设置面板（[Sheet]）始终保持组合，
 *    所以关闭关于页后分区、草稿、滚动位置、开关状态全部原样，无需另存快照；
 *  - 根节点消费空白处点击，避免点到下层面板的遮罩把整个设置弹窗关掉；
 *  - 自己注册 BackHandler：系统返回键先逐级退回子页、最后才关关于页，
 *    不会落到 Dialog 的 onDismissRequest 把设置弹窗一起关掉。
 */
@Composable
internal fun AboutOverlay(
    route: AboutRoute,
    onRouteChange: (AboutRoute) -> Unit,
    onClose: () -> Unit,
) {
    val palette = settingsPalette()
    val goBack: () -> Unit = {
        val target = aboutBackTarget(route)
        if (target == null) onClose() else onRouteChange(target)
    }
    // 系统返回键：先逐级退回子页，最后才关关于页。设置 Dialog 的 onDismissRequest 里有同一套
    // 兜底规则（万一返回事件走的是 Dialog 自身的回调，也只会退子页/关关于页，不会关掉整个设置）。
    BackHandler { goBack() }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(palette.panel))
            // 空白处吞掉点击：下层是设置面板的遮罩（点它会关设置弹窗），不能让点击穿透。
            .pointerInput(Unit) { detectTapGestures { } }
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(Modifier.fillMaxSize()) {
            AboutTopBar(route = route, onBack = goBack, onClose = onClose)
            when (route) {
                AboutRoute.Main -> AboutMainPage(
                    onOpenLicense = { onRouteChange(AboutRoute.License) },
                    onOpenNotices = { onRouteChange(AboutRoute.NoticesList) },
                )
                AboutRoute.License -> AboutLicensePage()
                AboutRoute.NoticesList -> AboutNoticesListPage(
                    onOpenRaw = { onRouteChange(AboutRoute.NoticesRaw) },
                )
                AboutRoute.NoticesRaw -> AboutRawNoticesPage()
            }
        }
    }
}

/** 子页标题；主页面标题固定「关于」。 */
private fun aboutTitle(route: AboutRoute): String = when (route) {
    AboutRoute.Main -> "关于"
    AboutRoute.License -> "本项目许可"
    AboutRoute.NoticesList -> "第三方许可与署名"
    AboutRoute.NoticesRaw -> "第三方许可原文"
}

/**
 * 顶栏：主页面是「关于 + 关闭」；子页是「返回箭头 + 标题 + 关闭」。
 * 返回箭头退回上一级（子页 → 上一级/关于主页面）；关闭按钮总是直接回设置弹窗。
 */
@Composable
private fun AboutTopBar(route: AboutRoute, onBack: () -> Unit, onClose: () -> Unit) {
    val palette = settingsPalette()
    Row(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (route == AboutRoute.Main) {
            Text(
                text = "关于",
                style = TextStyle(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium),
                color = Color(palette.textPrimary),
                modifier = Modifier.weight(1f).padding(start = 12.dp),
            )
        } else {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable { onBack() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "返回上一级",
                    tint = Color(palette.textPrimary),
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = aboutTitle(route),
                style = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
                color = Color(palette.textPrimary),
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
        }
        Box(
            Modifier
                .size(44.dp)
                .clip(CircleShape)
                .clickable { onClose() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.Close,
                contentDescription = "关闭关于页",
                tint = Color(palette.textPrimary),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// ── 视觉令牌（与设置面板的圆角/描边/色板口径对齐）─────────────────────────────────────────

private val AboutCardShape = RoundedCornerShape(16.dp)
private val AboutButtonShape = RoundedCornerShape(24.dp)
private val AboutStrokeWidth = 1.dp

// ── 关于主页面 ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun AboutMainPage(onOpenLicense: () -> Unit, onOpenNotices: () -> Unit) {
    val palette = settingsPalette()
    val context = LocalContext.current
    val version = remember(context) { readAppVersion(context) }
    // 副标题里的项目数从同一份 assets 原文解析得出，不写死数字；读取中/失败时给不带数字的过渡文案。
    val noticesState by rememberAssetText(ASSET_THIRD_PARTY_NOTICES)
    val noticeCount = remember(noticesState) {
        (noticesState as? AssetText.Loaded)?.let { AboutNotices.parse(it.text)?.entryCount }
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 品牌区：项目自绘星星图标（ic_brand_star = #1a1a1a 圆角方块 + #f5d47a 星）+ 应用名。
        Image(
            painter = painterResource(R.drawable.ic_brand_star),
            contentDescription = "应用图标",
            modifier = Modifier.size(64.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.app_name),
            style = TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
            color = Color(palette.textPrimary),
        )
        Spacer(Modifier.height(6.dp))
        // 「复刻官方 App 体验」的定位句上方紧贴「非官方客户端」徽标、下方紧接免责声明卡片，
        // 两处都在首屏，避免被误读为官方出品。
        Text(
            text = ABOUT_NON_OFFICIAL_BADGE,
            style = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
            color = Color(palette.brand),
            modifier = Modifier
                .background(Color(palette.brand).copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = ABOUT_TAGLINE,
            style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
            color = Color(palette.textSecondary),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = ABOUT_MODEL_LINE,
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = Color(palette.textTertiary),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))

        // 免责声明：两段原文常驻主页面，不做折叠/截断，也不藏在二级页。
        DisclaimerCard()

        Spacer(Modifier.height(14.dp))
        // 应用标识：版本走 PackageManager 运行时读取，包名走 context.packageName。
        Column(
            Modifier
                .fillMaxWidth()
                .clip(AboutCardShape)
                .background(Color(palette.inputBg))
                .border(AboutStrokeWidth, Color(palette.controlBorder), AboutCardShape)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                text = version?.let { formatVersionLabel(it.versionName, it.versionCode) } ?: "版本 未知",
                style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp),
                color = Color(palette.textSecondary),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = formatPackageLabel(context.packageName),
                style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp),
                color = Color(palette.textSecondary),
            )
        }

        Spacer(Modifier.height(24.dp))
        SectionTitle("开源许可")
        Spacer(Modifier.height(8.dp))
        LinkCard(
            title = "本项目许可",
            subtitle = ABOUT_LICENSE_LINE,
            onClick = onOpenLicense,
        )
        Spacer(Modifier.height(10.dp))
        LinkCard(
            title = "第三方许可与署名",
            subtitle = if (noticeCount != null) {
                "DeepSeek chat-demo 等 $noticeCount 项"
            } else {
                "DeepSeek chat-demo 等第三方组件"
            },
            onClick = onOpenNotices,
        )

        Spacer(Modifier.height(28.dp))
        Text(
            text = ABOUT_COPYRIGHT_LINE,
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = Color(palette.textTertiary),
            textAlign = TextAlign.Center,
        )
    }
}

/** 免责声明卡片：显眼（独立卡片 + 标题 + 品牌色图标）、两段原文完整展示。 */
@Composable
private fun DisclaimerCard() {
    val palette = settingsPalette()
    Column(
        Modifier
            .fillMaxWidth()
            .clip(AboutCardShape)
            .background(Color(palette.inputBg))
            .border(AboutStrokeWidth, Color(palette.controlBorder), AboutCardShape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Info,
                contentDescription = null,
                tint = Color(palette.brand),
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "免责声明",
                style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
                color = Color(palette.textPrimary),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = ABOUT_DISCLAIMER_1,
            style = TextStyle(fontSize = 13.sp, lineHeight = 21.sp),
            color = Color(palette.textPrimary),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = ABOUT_DISCLAIMER_2,
            style = TextStyle(fontSize = 13.sp, lineHeight = 21.sp),
            color = Color(palette.textPrimary),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = ABOUT_COMPAT_NOTE,
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = Color(palette.textTertiary),
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    val palette = settingsPalette()
    Text(
        text = text,
        style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
        color = Color(palette.textTertiary),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** 可点的入口卡片：左标题 + 副标题，右箭头。 */
@Composable
private fun LinkCard(title: String, subtitle: String, onClick: () -> Unit) {
    val palette = settingsPalette()
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(AboutCardShape)
            .background(Color(palette.inputBg))
            .border(AboutStrokeWidth, Color(palette.controlBorder), AboutCardShape)
            .clickable { onClick() }
            .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
                color = Color(palette.textPrimary),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                color = Color(palette.textTertiary),
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = Color(palette.textTertiary),
            modifier = Modifier.size(18.dp),
        )
    }
}

// ── 二级页：本项目许可全文 ──────────────────────────────────────────────────────────────────

@Composable
private fun AboutLicensePage() {
    val palette = settingsPalette()
    val state by rememberAssetText(ASSET_LICENSE)
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 28.dp),
    ) {
        Text(
            text = "本项目以 MIT 许可发布",
            style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
            color = Color(palette.textPrimary),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "许可全文读取自安装包内置的 LICENSE（与仓库根文件逐字一致）。",
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = Color(palette.textTertiary),
        )
        Spacer(Modifier.height(12.dp))
        when (val s = state) {
            AssetText.Loading -> StateHint("正在读取许可全文…")
            is AssetText.Failed -> StateHint("未能读取许可全文，请返回后重试或重新安装应用。")
            is AssetText.Loaded -> PlainTextCard(s.text)
        }
    }
}

// ── 二级页：第三方许可与署名列表 ────────────────────────────────────────────────────────────

@Composable
private fun AboutNoticesListPage(onOpenRaw: () -> Unit) {
    val palette = settingsPalette()
    val state by rememberAssetText(ASSET_THIRD_PARTY_NOTICES)
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 28.dp),
    ) {
        when (val s = state) {
            AssetText.Loading -> StateHint("正在读取第三方许可与署名…")
            is AssetText.Failed -> {
                StateHint("未能读取第三方许可与署名文本，可返回后重试。")
                Spacer(Modifier.height(12.dp))
                RawEntryButton(onOpenRaw)
            }
            is AssetText.Loaded -> {
                val parsed = remember(s.text) { AboutNotices.parse(s.text) }
                if (parsed == null) {
                    // 解析失败（文件结构变了）：降级到完整原文，列表不崩、不显示半截结果。
                    StateHint("许可列表解析失败，请查看完整原文（THIRD-PARTY-NOTICES.md）。")
                    Spacer(Modifier.height(12.dp))
                    RawEntryButton(onOpenRaw)
                } else {
                    Text(
                        text = "以下条目来自 THIRD-PARTY-NOTICES.md，按文件顺序列出，只读展示。",
                        style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                        color = Color(palette.textTertiary),
                    )
                    Spacer(Modifier.height(10.dp))
                    RawEntryButton(onOpenRaw)
                    Spacer(Modifier.height(20.dp))

                    SectionTitle("开源项目（1）")
                    Spacer(Modifier.height(8.dp))
                    NoticeEntryCard(
                        title = parsed.chatDemo.name,
                        licenseLine = "${parsed.chatDemo.license} · ${parsed.chatDemo.copyright}",
                        usage = AboutNotices.CHAT_DEMO_USAGE,
                    )

                    Spacer(Modifier.height(20.dp))
                    SectionTitle("第三方依赖（${parsed.dependencies.size}）")
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        parsed.dependencies.forEach { dep ->
                            NoticeEntryCard(
                                title = dep.coordinate,
                                licenseLine = if (dep.isTestOnly) {
                                    "${dep.license} · 仅单元测试，不进入 APK"
                                } else {
                                    dep.license
                                },
                                usage = dep.usage,
                            )
                        }
                    }

                    Spacer(Modifier.height(20.dp))
                    SectionTitle("随附 NOTICE（${parsed.bundledNotices.size}）")
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        parsed.bundledNotices.forEach { notice ->
                            NoticeEntryCard(
                                title = notice.source,
                                licenseLine = notice.license,
                                usage = notice.content,
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    RawEntryButton(onOpenRaw)
                }
            }
        }
    }
}

/** 列表条目卡片：名称/坐标 + 许可证行 + 用途简述。 */
@Composable
private fun NoticeEntryCard(title: String, licenseLine: String, usage: String) {
    val palette = settingsPalette()
    Column(
        Modifier
            .fillMaxWidth()
            .clip(AboutCardShape)
            .background(Color(palette.inputBg))
            .border(AboutStrokeWidth, Color(palette.controlBorder), AboutCardShape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            text = title,
            style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
            color = Color(palette.textPrimary),
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = licenseLine,
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
            color = Color(palette.textSecondary),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = usage,
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = Color(palette.textTertiary),
        )
    }
}

/** 「查看完整原文（THIRD-PARTY-NOTICES.md）」按钮：整宽描边按钮，点开原文只读页。 */
@Composable
private fun RawEntryButton(onClick: () -> Unit) {
    val palette = settingsPalette()
    Box(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(AboutButtonShape)
            .border(AboutStrokeWidth, Color(palette.controlBorder), AboutButtonShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "查看完整原文（THIRD-PARTY-NOTICES.md）",
            style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
            color = Color(palette.brand),
            maxLines = 1,
        )
    }
}

// ── 二级页：第三方许可原文（完整纯文本）────────────────────────────────────────────────────

@Composable
private fun AboutRawNoticesPage() {
    val palette = settingsPalette()
    val state by rememberAssetText(ASSET_THIRD_PARTY_NOTICES)
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 28.dp),
    ) {
        Text(
            text = "THIRD-PARTY-NOTICES.md 完整原文（只读）",
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = Color(palette.textTertiary),
        )
        Spacer(Modifier.height(12.dp))
        when (val s = state) {
            AssetText.Loading -> StateHint("正在读取完整原文…")
            is AssetText.Failed -> StateHint("未能读取完整原文，请返回后重试。")
            is AssetText.Loaded -> PlainTextCard(s.text)
        }
    }
}

// ── 公共小件 ───────────────────────────────────────────────────────────────────────────────

@Composable
private fun StateHint(text: String) {
    val palette = settingsPalette()
    Text(
        text = text,
        style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
        color = Color(palette.textTertiary),
        modifier = Modifier.padding(vertical = 6.dp),
    )
}

/** 纯文本全文卡片：可滚动页面里的等宽文本，支持选中复制；不解析 Markdown、不收外链。 */
@Composable
private fun PlainTextCard(text: String) {
    val palette = settingsPalette()
    SelectionContainer {
        Text(
            text = text,
            style = TextStyle(fontSize = 12.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace),
            color = Color(palette.textSecondary),
            modifier = Modifier
                .fillMaxWidth()
                .clip(AboutCardShape)
                .background(Color(palette.inputBg))
                .border(AboutStrokeWidth, Color(palette.controlBorder), AboutCardShape)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
    }
}

// ── assets 读取（纯本地，无网络）─────────────────────────────────────────────────────────────

private sealed interface AssetText {
    data object Loading : AssetText
    data class Loaded(val text: String) : AssetText
    data class Failed(val message: String) : AssetText
}

/** 从 APK 内置 assets 读取一份 UTF-8 文本；只读本地文件，不发任何网络请求。 */
@Composable
private fun rememberAssetText(path: String): State<AssetText> {
    val context = LocalContext.current
    return produceState<AssetText>(initialValue = AssetText.Loading, key1 = context, key2 = path) {
        value = withContext(Dispatchers.IO) {
            try {
                val text = context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
                AssetText.Loaded(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AssetText.Failed(e.message ?: "读取失败")
            }
        }
    }
}
