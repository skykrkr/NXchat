package com.namezx.nxchat.ui.chat

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.namezx.nxchat.data.ChatRepository
import com.namezx.nxchat.data.SessionSearchHit
import com.namezx.nxchat.data.db.SessionEntity
import com.namezx.nxchat.ui.theme.Palette
import com.namezx.nxchat.ui.theme.Tokens
import java.util.Calendar
import kotlin.math.roundToInt

/**
 * 抽屉宽度 311dp：界面固定宽度，改它整屏都会偏，所以固化在这里。
 * 动画位移也由它算出（width * 进度），内容与抽屉同源，不会一边快一边慢。
 */
private val DrawerWidth = 311.dp

/**
 * 左边缘起手宽度 24dp。
 * 为什么不是更宽：顶栏菜单键就在 x≈0–48dp，再宽会把「点菜单开抽屉」也当成滑动起手区。
 */
private val EdgeSwipeWidth = 24.dp

/**
 * 内容压暗强度（黑色 alpha，铺在整个内容层上，随开合进度线性变化）。
 *
 * 取 0.13：0.10 与抽屉板面并排时几乎看不出「内容退到后面」；
 * 再高会明显吃掉次要文字（#9AA0A6 这类灰字）的可读余量。取中段 0.13，
 * 既看得出压暗又不影响阅读。
 *
 * 底色 #0F0F0F 本身就接近纯黑，压暗的主要观感来自气泡、输入条与文字这些较亮的块。
 */
private const val ContentScrimAlpha = 0.13f

/**
 * 会话菜单里「删除」的字色与图标色：与主题 error 同值（0xFFF25555）。
 * 单独取一个常量而不是 Palette.error，是因为 Palette 里目前没有开放这个位；
 * 取值必须与 Colors.kt 的 error 一致，改一处就要跟着改另一处。
 */
private val MenuDanger = Color(0xFFF25555)

/**
 * 侧边栏开合状态：只是一个 0..1 的进度。
 *
 * 为什么用自己的一份状态而不是 DrawerState：抽屉与内容必须共用同一个进度源，
 * 才会同时停、同时到位；两个各自动画的状态（抽屉一个、位移一个）在快速连点时会明显错拍。
 */
@Stable
internal class SidebarState(open: Boolean = false) {
    internal val progress = Animatable(if (open) 1f else 0f)

    suspend fun open() {
        // DurationSlow(300ms)：与官方抽屉观感接近，再快会显得内容被甩过去
        progress.animateTo(1f, tween(durationMillis = Tokens.DurationSlow, easing = FastOutSlowInEasing))
    }

    suspend fun close() {
        progress.animateTo(0f, tween(durationMillis = Tokens.DurationSlow, easing = FastOutSlowInEasing))
    }

    /** 手指拖动中直接贴到手指位置：同一时刻只有一个 Animatable 在写，动画与拖拽不会互相覆盖。 */
    suspend fun dragTo(value: Float) {
        progress.snapTo(value.coerceIn(0f, 1f))
    }

    /**
     * 松手归位。为什么速度优先、位置兜底：快速轻扫（位移很短）时只看落点会弹回去，
     * 手感像没甩动；慢拖过一半则以落点为准，避免手停在半路被速度阈值拽回去。
     */
    suspend fun settle(velocityPxPerSec: Float) {
        val target = when {
            velocityPxPerSec > 900f -> 1f
            velocityPxPerSec < -900f -> 0f
            progress.value >= 0.5f -> 1f
            else -> 0f
        }
        // 归位用不带回弹的弹簧：走的是「继续滑向终点」，不是再起一段补间，接得上手指的余速
        progress.animateTo(
            target,
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        )
    }
}

@Composable
internal fun rememberSidebarState(open: Boolean = false): SidebarState = remember { SidebarState(open) }

/**
 * 侧边栏：推挤式抽屉（内容整体右移 + 轻微压暗），不用 ModalNavigationDrawer。
 *
 * 为什么不用 ModalNavigationDrawer：它是「覆盖叠层」，抽屉浮在内容上、靠遮罩区分前后；
 * 我们要的是抽屉把内容推开，两者并排各占一块，所以自己用 Box 摞两层共用一条进度。
 *
 * 抽屉宽 311dp、底色 #0F0F0F，内容层覆盖一层随开合进度变化的压暗（设计约定）。
 */
@Composable
internal fun ChatDrawer(
    state: SidebarState,
    sessions: List<SessionEntity>,
    currentId: String?,
    onNew: () -> Unit,
    onOpen: (String) -> Unit,
    /**
     * 搜索结果里点中一条**消息**：打开会话并定位到那条消息。
     *
     * 为什么不复用 [onOpen] 再加个可空 messageId：普通打开会话根本不需要「定位」，
     * 合成一个参数后每个调用点都得传个 null，读代码时看不出两个动作的差别。
     * 标题命中不经过这里（没有消息可定位），直接走 [onOpen]。
     */
    onOpenAt: (sessionId: String, messageId: String) -> Unit,
    onRename: (String, String) -> Unit,
    onTogglePin: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onSettings: () -> Unit,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val widthPx = with(LocalDensity.current) { DrawerWidth.toPx() }
    val edgePx = with(LocalDensity.current) { EdgeSwipeWidth.toPx() }
    val scrimInteraction = remember { MutableInteractionSource() }
    // 在这里读一次进度：progress 是 State，组合里读它才会逐帧重组（位移与压暗都靠它）
    val p = state.progress.value

    // 「正在重命名 / 正在确认删除」的会话。挂在抽屉这一层而不是列表项里：
    // 列表项会随分组变化、置顶后重排、删除后消失，写在外层才可以保证状态只有一个来源，
    // 也不会出现「重排后弹窗自己没了」或者关掉一个另一个还亮着。
    var renaming by remember { mutableStateOf<SessionEntity?>(null) }
    var deleting by remember { mutableStateOf<SessionEntity?>(null) }

    // 返回键关抽屉：只在抽屉开着时接管，关着时把返回键还给系统，否则整页退不出去
    BackHandler(enabled = p > 0.01f) { scope.launch { state.close() } }

    Box(
        Modifier
            .fillMaxSize()
            // 底色与抽屉一致：内容推开后左侧露出的就是抽屉自己的板面，接缝看不出来
            .background(Palette.sidebar)
            .pointerInput(widthPx, edgePx) {
                var mine = false
                var lastTime = 0L
                var vxPerMs = 0f
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        lastTime = 0L
                        vxPerMs = 0f
                        // 关着时只有从左边缘起手才算拉开（拇指要从屏边往里带），
                        // 开着时内容区任意位置横向拖动都能合上，符合「往回推」的直觉
                        mine = if (state.progress.value > 0.02f) true else offset.x <= edgePx
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        if (mine) {
                            change.consume()
                            // 速度自己算：onDragEnd 不带速度，没有它快速轻扫会被落点判回去
                            val t = change.uptimeMillis
                            if (lastTime != 0L && t > lastTime) vxPerMs = dragAmount / (t - lastTime).toFloat()
                            lastTime = t
                            scope.launch { state.dragTo(state.progress.value + dragAmount / widthPx) }
                        }
                    },
                    onDragEnd = {
                        if (mine) {
                            // 抬手前停住超过 80ms 就把余速当 0：否则「拖到一半停手再松开」
                            // 会带着上一次移动的旧速度继续滑，手感像抽屉自己跑了
                            val stale = lastTime != 0L && SystemClock.uptimeMillis() - lastTime > 80
                            val v = if (lastTime != 0L && !stale) vxPerMs * 1000f else 0f
                            scope.launch { state.settle(v) }
                        }
                    },
                    onDragCancel = {
                        if (mine) scope.launch { state.settle(0f) }
                    },
                )
            },
    ) {
        // 内容层：整块右移，位移量 = 抽屉宽度 × 进度，与抽屉同一份进度源
        Box(
            Modifier
                .fillMaxSize()
                .offset { IntOffset((widthPx * p).roundToInt(), 0) },
        ) {
            content()

            // 压暗层：只盖内容、不盖抽屉，alpha 随进度线性变化。
            // 它在打开时同时充当「点内容区关闭」的命中区；关着时整层不存在，
            // 内容才点得动（否则一片透明遮罩会把所有点击吃掉）。
            if (p > 0.001f) {
                Box(
                    Modifier
                        .matchParentSize()
                        .background(Color.Black.copy(alpha = ContentScrimAlpha * p))
                        // 不要涟漪：这是遮罩不是按钮，出现水波会抢视线
                        .clickable(interactionSource = scrimInteraction, indication = null) {
                            scope.launch { state.close() }
                        },
                )
            }
        }

        // 抽屉层：从左侧推出，与内容同一条进度曲线；关着时整块在屏幕外，不用额外拦事件
        Box(
            Modifier
                .width(DrawerWidth)
                .fillMaxHeight()
                .offset { IntOffset((-widthPx * (1f - p)).roundToInt(), 0) }
                .background(Palette.sidebar),
        ) {
            // 状态栏/导航栏内边距：与原来 ModalDrawerSheet 的 windowInsets 对齐，
            // 不补的话搜索框会顶到状态栏底下、底部设置入口会压到导航条上
            Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Sidebar(
                    sessions = sessions,
                    currentId = currentId,
                    onNew = onNew,
                    onOpen = onOpen,
                    onOpenAt = onOpenAt,
                    onRequestRename = { renaming = it },
                    onTogglePin = { onTogglePin(it.id, !it.pinned) },
                    onRequestDelete = { deleting = it },
                    onSettings = onSettings,
                )
            }
        }

        // 会话操作弹窗。挂在最外层 Box 下：Dialog 是独立窗口，位置不受抽屉位移影响，
        // 抽屉关着（或刚好滑到一半）也能正常显示；状态仍在上面那两个 remember 里，只有一处来源。
        renaming?.let { target ->
            RenameSessionDialog(
                initialTitle = target.title,
                onDismiss = { renaming = null },
                onConfirm = { title ->
                    renaming = null
                    onRename(target.id, title)
                },
            )
        }
        deleting?.let { target ->
            DeleteSessionDialog(
                title = target.title,
                onDismiss = { deleting = null },
                onConfirm = {
                    deleting = null
                    onDelete(target.id)
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Sidebar(
    sessions: List<SessionEntity>,
    currentId: String?,
    onNew: () -> Unit,
    onOpen: (String) -> Unit,
    onOpenAt: (String, String) -> Unit,
    onRequestRename: (SessionEntity) -> Unit,
    onTogglePin: (SessionEntity) -> Unit,
    onRequestDelete: (SessionEntity) -> Unit,
    onSettings: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    // 哪一个会话项的菜单开着；null 表示都没开。只存 id 不存整个实体：
    // 置顶/重命名之后列表会重排，实体变了，而「菜单属于哪一项」只跟 id 有关。
    var menuFor by remember { mutableStateOf<String?>(null) }

    // ── 搜索态 ──────────────────────────────────────────────────────────────
    // 搜索框是否展开、关键词、结果、进行中、失败，五份状态都放在这一层：
    // 退出搜索时它们要一起清干净，分散到子组件里就会出现「输入框关了、结果还挂着」的半截状态。
    var searchActive by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<SessionSearchHit>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchFailed by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    // 搜索是只读的一次性查询、不订阅 Flow，所以这里自己开一个仓库实例是安全的：
    // Room 的「跨实例不推变更」只影响写完刷新列表，搜索不需要那条通知。
    // 写操作仍然全部走 ViewModel 里那个仓库，不复用这一份。
    val context = LocalContext.current
    val searchRepo = remember(context) { ChatRepository(context.applicationContext) }

    fun exitSearch() {
        searchActive = false
        query = ""
        hits = emptyList()
        searching = false
        searchFailed = false
        keyboard?.hide()
    }

    LaunchedEffect(query) {
        val q = query.trim()
        if (q.isEmpty()) {
            hits = emptyList()
            searching = false
            searchFailed = false
            return@LaunchedEffect
        }
        searching = true
        searchFailed = false
        // 220ms 防抖：照开源 chat `components/sider/SessionSearch.tsx:58-72` 的定时器。
        // 每敲一个字就查一次库，在万级消息的库上输入会明显发涩。
        // 协程随关键词变化被取消，所以「上一轮还没回来的结果」不会盖掉这一轮。
        delay(220)
        val result = runCatching { searchRepo.searchSessions(q) }
        searching = false
        result.onSuccess { hits = it }
            .onFailure {
                searchFailed = true
                hits = emptyList()
            }
    }

    // 搜索态下返回键先退出搜索：否则在搜索里按一次返回会把整个侧边栏关掉，
    // 而用户的本意只是「不搜了」。
    BackHandler(enabled = searchActive) { exitSearch() }

    Column(Modifier.fillMaxSize().fillMaxWidth(0.82f).padding(start = 12.dp, end = 12.dp, top = 6.dp)) {
        SidebarSearchBar(
            active = searchActive,
            query = query,
            onQueryChange = { query = it },
            onActivate = { searchActive = true },
            onCancel = { exitSearch() },
        )
        Spacer(Modifier.height(12.dp))

        if (searchActive) {
            SearchResultList(
                query = query,
                searching = searching,
                failed = searchFailed,
                hits = hits,
                modifier = Modifier.weight(1f),
                onPick = { hit ->
                    // 标题命中没有具体消息可定位，只跳会话；消息命中才带上 messageId
                    val messageId = hit.messageId
                    if (messageId != null) onOpenAt(hit.sessionId, messageId) else onOpen(hit.sessionId)
                    exitSearch()
                },
            )
        } else {
            NewSessionRow(onNew)

            // 分组顺序即优先级：置顶 → 今天 → 昨天 → 7 天内 → 更早
            val groups = groupSessions(sessions)
            LazyColumn(Modifier.weight(1f)) {
                groups.forEach { (label, list) ->
                    item {
                        Text(
                            label,
                            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                            color = Palette.textTertiary,
                            modifier = Modifier.padding(start = 12.dp, top = 16.dp, bottom = 6.dp),
                        )
                    }
                    items(list, key = { it.id }) { s ->
                        // 会话项（移动端）：高 44、内边距 11/6/11/12、圆角 16、字号 16/24
                        Box(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .height(44.dp)
                                    .background(if (s.id == currentId) Palette.selected else Color.Transparent, Tokens.RadiusMenu)
                                    // 长按弹菜单，点击仍然是「打开这个会话」：两个动作分属不同手势，不会互相挡。
                                    // 换掉原来的 clickable 而不是叠一层 pointerInput：叠层会各收一份事件，
                                    // 松手时点击与长按都可能被判成命中。
                                    .combinedClickable(
                                        onClick = { onOpen(s.id) },
                                        onLongClick = {
                                            // 触感反馈不是装饰：长按没有视觉预览，不给一下震动用户不知道已经按住
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            menuFor = s.id
                                        },
                                    )
                                    .padding(start = 12.dp, end = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    s.title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
                                    color = Palette.textPrimary,
                                    // 占满标题剩下的宽度：不给 weight 的话长标题会把「…」挤出屏幕
                                    modifier = Modifier.weight(1f),
                                )
                                // 行内「…」：与长按**同一个菜单、同一份代码**（都只是把 menuFor 置成这一项的 id，
                                // 下面那个浮层是唯一的一份）。长按照旧保留。
                                //
                                // 会话项右侧固定一颗 20dp 的「…」按钮，无障碍文案「打开菜单」（设计约定）。
                                // 长按之外再给一颗可见按钮，是因为长按没有任何视觉提示，新用户根本不知道有菜单。
                                //
                                // 会话菜单的锚点就是包住「…」按钮的这个 Box：浮层右边缘与按钮右边缘对齐、
                                // 向下展开。之前菜单挂在整行 Box 上，Material3 会把浮层左边缘贴到整行左边缘，
                                // 于是从列表左边冒出来盖住标题。
                                Box {
                                    SessionMenuButton { menuFor = s.id }
                                    AnchoredDropdownMenu(
                                        expanded = menuFor == s.id,
                                        onDismissRequest = { menuFor = null },
                                        alignEnd = true,
                                        shape = Tokens.RadiusMenu,
                                        containerColor = Palette.inputContainer,
                                        tonalElevation = 0.dp,
                                        shadowElevation = 8.dp,
                                    ) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    "重命名",
                                                    style = TextStyle(fontSize = 15.sp),
                                                    color = Palette.textPrimary,
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Outlined.Edit,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp),
                                                    tint = Palette.textSecondary,
                                                )
                                            },
                                            onClick = {
                                                menuFor = null
                                                onRequestRename(s)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    if (s.pinned) "取消置顶" else "置顶",
                                                    style = TextStyle(fontSize = 15.sp),
                                                    color = Palette.textPrimary,
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    // 已置顶用实心图钉、未置顶用空心：菜单文字已经说清楚了，
                                                    // 图标只做一眼可辨的补充，不额外加开关样式
                                                    if (s.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp),
                                                    tint = Palette.textSecondary,
                                                )
                                            },
                                            onClick = {
                                                menuFor = null
                                                // 立即生效由 Room Flow 驱动：写库后侧边栏那条流重发，这一项自己回到「置顶」组
                                                onTogglePin(s)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    "删除",
                                                    style = TextStyle(fontSize = 15.sp),
                                                    color = MenuDanger,
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Outlined.Delete,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp),
                                                    tint = MenuDanger,
                                                )
                                            },
                                            onClick = {
                                                menuFor = null
                                                // 只弹二次确认，真正删除在确认之后
                                                onRequestDelete(s)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().height(48.dp).clickable { onSettings() }.padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp), tint = Palette.textSecondary)
            Spacer(Modifier.width(10.dp))
            Text("设置", style = TextStyle(fontSize = 15.sp), color = Palette.textPrimary)
        }
    }
}

/**
 * 会话行右侧的「…」：只是把「哪一项的菜单要开」这件事抛出去。
 *
 * 尺寸（设计约定）：图标 20dp、无障碍文案「打开菜单」。
 * 触控区给到 32dp——20dp 的图标直接当点击区太小。
 *
 * 不复用 [IconButton]：它在会话行里会带一圈默认的涟漪与内边距，把行高 44 顶得不平衡。
 */
@Composable
private fun SessionMenuButton(onClick: () -> Unit) {
    Box(
        Modifier
            .size(32.dp)
            .clip(CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Filled.MoreHoriz,
            contentDescription = "打开菜单",
            modifier = Modifier.size(20.dp),
            tint = Palette.textSecondary,
        )
    }
}

/** 新建对话：高 40、圆角 100、字号 14/500。（搜索态下不显示，结果区独占那一块） */
@Composable
private fun NewSessionRow(onNew: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(Tokens.ControlL)
            .background(Palette.selected, CircleShape)
            .clickable { onNew() }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(16.dp), tint = Palette.textPrimary)
        Spacer(Modifier.width(8.dp))
        Text("开启新对话", style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium), color = Palette.textPrimary)
    }
}

/**
 * 侧栏搜索框：收起时是一枚胶囊（高 44），点一下变成输入态。
 *
 * 为什么高 44 不照独立搜索页的 48：独立浮层的搜索页首行字段高 48，而这一枚跟「新建对话 40」
 * 并排、压在会话列表上方，高度直接决定整列会不会往下推——44 是侧栏这条规格定下的值，
 * 改它等于重排侧栏（设计约定）。
 *
 * 为什么搜索态要给文字「取消」而不是「再点一次输入框退出」：搜到一半想放弃时，
 * 用户手上还压着软键盘，右侧一个显式退出更直接（退出按钮占位 49，设计约定）。
 */
@Composable
private fun SidebarSearchBar(
    active: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onActivate: () -> Unit,
    onCancel: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // 进入搜索态才抢焦点：收起状态下抢焦点会让侧栏一打开就弹键盘
    LaunchedEffect(active) {
        if (active) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }
    Surface(
        shape = CircleShape,
        color = Palette.searchBg,
        modifier = Modifier.fillMaxWidth().height(Tokens.ControlXL),
    ) {
        Row(
            Modifier
                .padding(horizontal = 14.dp)
                .clickable(enabled = !active) { onActivate() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(18.dp), tint = Palette.textSecondary)
            Spacer(Modifier.width(8.dp))
            if (active) {
                Box(Modifier.weight(1f)) {
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 15.sp, color = Palette.textPrimary),
                        cursorBrush = SolidColor(Palette.brand),
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                        decorationBox = { inner ->
                            // 占位文案：搜索聊天记录
                            if (query.isEmpty()) {
                                Text("搜索聊天记录...", style = TextStyle(fontSize = 15.sp), color = Palette.textSecondary)
                            }
                            inner()
                        },
                    )
                }
                if (query.isNotEmpty()) {
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription = "清空",
                        tint = Palette.textSecondary,
                        modifier = Modifier.size(16.dp).clickable { onQueryChange("") },
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    "取消",
                    style = TextStyle(fontSize = 15.sp),
                    color = Palette.textPrimary,
                    modifier = Modifier.clickable { onCancel() },
                )
            } else {
                Text(
                    // 未展开时也是同一句提示
                    "搜索聊天记录...",
                    style = TextStyle(fontSize = 15.sp),
                    color = Palette.textSecondary,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * 搜索结果区：按会话分组，组内是命中片段。
 *
 * 结构：一个会话一行标题，标题下是该会话的命中片段；组头右侧的日期写「今天 / 昨天 / M月D日」
 * （设计约定）。
 *
 * 三种空态都给话：没输入、正在搜、搜不到。原先是「什么都不显示」，
 * 用户会分不清「没搜到」还是「功能没反应」。
 */
@Composable
private fun SearchResultList(
    query: String,
    searching: Boolean,
    failed: Boolean,
    hits: List<SessionSearchHit>,
    modifier: Modifier = Modifier,
    onPick: (SessionSearchHit) -> Unit,
) {
    // 保序分组（groupBy 返回 LinkedHashMap）：顺序已经由数据层按会话更新时间排好
    val groups = remember(hits) { hits.groupBy { it.sessionId }.values.toList() }
    LazyColumn(modifier.fillMaxWidth()) {
        when {
            query.isBlank() -> item { SearchHint("输入关键词，搜索全部对话的标题与内容") }
            searching -> item { SearchHint("搜索中…") }
            failed -> item { SearchHint("搜索失败，请重试") }
            hits.isEmpty() -> item { SearchHint("没有找到相关结果") }
            else -> groups.forEach { group ->
                item(key = "g:${group.first().sessionId}") {
                    SearchGroupTitle(group.first().sessionTitle, group.first().updatedAt)
                }
                items(group, key = { "${it.sessionId}#${it.messageId ?: "title"}" }) { hit ->
                    SearchHitRow(hit, onClick = { onPick(hit) })
                }
            }
        }
    }
}

/** 空态/提示行：12/18 三级文字，左内边距与列表对齐。 */
@Composable
private fun SearchHint(text: String) {
    Text(
        text = text,
        style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp),
        color = Palette.textTertiary,
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 16.dp),
    )
}

/** 组头：会话标题 + 日期（今天 / 昨天 / M月D日）。 */
@Composable
private fun SearchGroupTitle(title: String, updatedAt: Long) {
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 16.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title.ifBlank { "新对话" },
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = Palette.textTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = hitDateLabel(updatedAt),
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = Palette.textTertiary,
        )
    }
}

/**
 * 一条命中片段：命中词用主文字色、其余用次要文字色（设计约定）。
 *
 * 高亮只是「换颜色」而不是画一个底色块：底色块会让整行看起来像被选中。
 */
@Composable
private fun SearchHitRow(hit: SessionSearchHit, onClick: () -> Unit) {
    val highlighted = remember(hit.snippet, hit.matchStart, hit.matchLength) { highlightSnippet(hit) }
    Text(
        text = highlighted,
        style = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Transparent, Tokens.RadiusMenu)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

/** 片段 + 命中范围 → 带高亮的富文本。越界的下标一律夹回片段内，不抛异常。 */
private fun highlightSnippet(hit: SessionSearchHit): AnnotatedString {
    val text = hit.snippet
    val start = hit.matchStart.coerceIn(0, text.length)
    val end = (start + hit.matchLength).coerceIn(start, text.length)
    return buildAnnotatedString {
        withStyle(SpanStyle(color = Palette.textSecondary)) {
            append(text.substring(0, start))
            withStyle(SpanStyle(color = Palette.textPrimary)) { append(text.substring(start, end)) }
            append(text.substring(end))
        }
    }
}

/** 结果里的日期：今天 / 昨天 / M月D日（开源版 `SessionSearch.tsx` 的 dateLabel）。 */
private fun hitDateLabel(updatedAt: Long): String {
    val dayStart = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val target = Calendar.getInstance().apply { timeInMillis = updatedAt }
    val targetStart = target.apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return when {
        targetStart >= dayStart -> "今天"
        targetStart >= dayStart - 86_400_000L -> "昨天"
        else -> "${target.get(Calendar.MONTH) + 1}月${target.get(Calendar.DAY_OF_MONTH)}日"
    }
}

/**
 * 重命名弹窗：输入框预填当前标题，确认后交给调用方落库。
 *
 * 为什么输入框状态写在这个函数里的 remember：这个 Composable 只在「有会话在重命名」时才进入组合，
 * 关掉（renaming = null）就整块离开，remember 随之丢弃 —— 下次打开另一个会话自然是它的标题，
 * 不会残留上一次没确认的输入。反过来若把它提到外层，就得手动在每次打开时重置，漏一次就是串标题。
 */
@Composable
private fun RenameSessionDialog(
    initialTitle: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    // 以 initialTitle 为键：万一同一个弹窗被复用到另一个会话上，输入框也会跟着换成那条的标题，
    // 不会把上一条的名字带过来（键不变时打字内容照常保留，不会每敲一个字就被重置）
    var text by remember(initialTitle) { mutableStateOf(initialTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名会话", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium), color = Palette.textPrimary) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                // 空标题不拦着确认：回落成「新对话」比逼用户先想个名字更省事，
                // 回落规则在 ChatViewModel.normalizeSessionTitle 一处，界面不再重复判断
                placeholder = { Text("新对话", style = TextStyle(fontSize = 16.sp), color = Palette.textSecondary) },
                textStyle = TextStyle(fontSize = 16.sp),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }) {
                Text("确定", style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium), color = Palette.brand)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", style = TextStyle(fontSize = 15.sp), color = Palette.textSecondary)
            }
        },
    )
}

/**
 * 删除二次确认。
 *
 * 为什么会话要单独确认而不像网页版那样「撤销」：删除是事务删除（会话 + 消息 + 附件），
 * 没有回收站，误删不可恢复，所以拦在操作之前而不是事后再给一次机会。
 */
@Composable
private fun DeleteSessionDialog(
    title: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除对话", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium), color = Palette.textPrimary) },
        text = {
            Text(
                "「${title.ifBlank { "新对话" }}」及其全部消息将被删除，无法恢复。",
                style = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
                color = Palette.textSecondary,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("删除", style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium), color = MenuDanger)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", style = TextStyle(fontSize = 15.sp), color = Palette.textSecondary)
            }
        },
    )
}

/**
 * 按更新时间分组。
 *
 * 为什么自己算而不是用现成分组：分组边界是「本地自然日 0 点」，不是 24 小时窗口，
 * 这里把今天的 0 点取出来再往前推整数天，跨时区/夏令时也仍然落在同一天边界上。
 */
private fun groupSessions(all: List<SessionEntity>): List<Pair<String, List<SessionEntity>>> {
    val pinned = all.filter { it.pinned }
    val rest = all.filterNot { it.pinned }
    val c = Calendar.getInstance()
    c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
    val todayStart = c.timeInMillis
    val yesterdayStart = todayStart - 86_400_000L
    val weekStart = todayStart - 7 * 86_400_000L

    val out = mutableListOf<Pair<String, List<SessionEntity>>>()
    if (pinned.isNotEmpty()) out += "置顶" to pinned
    rest.filter { it.updatedAt >= todayStart }.takeIf { it.isNotEmpty() }?.let { out += "今天" to it }
    rest.filter { it.updatedAt in yesterdayStart until todayStart }.takeIf { it.isNotEmpty() }?.let { out += "昨天" to it }
    rest.filter { it.updatedAt in weekStart until yesterdayStart }.takeIf { it.isNotEmpty() }?.let { out += "7 天内" to it }
    rest.filter { it.updatedAt < weekStart }.takeIf { it.isNotEmpty() }?.let { out += "更早" to it }
    return out
}
