package com.namezx.nxchat.ui.chat

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import com.namezx.nxchat.ui.components.MenuGlyph
import com.namezx.nxchat.ui.components.PlusCircleGlyph
import com.namezx.nxchat.ui.settings.SettingsDialog
import com.namezx.nxchat.ui.theme.Palette

/**
 * 聊天页入口：只负责状态编排与骨架布局。
 *
 * 为什么把内容都挪走：这个文件原来是整屏唯一入口，改输入条也要在同一份 800 多行的文件里
 * 滚动，冲突不断。现在它只留「谁持有哪个状态、按什么顺序摞起来」：
 *  - 输入框内容、抽屉开合、设置页开关、思考/搜索芯片 —— 都在这里持有，
 *    因为它们跨「列表 / 输入条 / 抽屉」三个区域共享；
 *  - 列表怎么滚、抽屉长什么样、输入条长什么样 —— 分别交给各自文件。
 */
@Composable
fun ChatScreen(vm: ChatViewModel = viewModel()) {
    val sessions by vm.sessions.collectAsState()
    // 路径与版本表来自**同一份状态**（vm.conversation）：首帧只要画得出消息，就一定带着
    // 同一棵树算出来的版本表，页脚不会出现「有消息、没 n/m」的中间态。
    val conversation by vm.conversation.collectAsState()
    val messages = conversation.messages
    val branchSwitches = conversation.branches
    val busy by vm.busy.collectAsState()
    val live by vm.live.collectAsState()
    val currentId by vm.currentId.collectAsState()
    val pendingAttachments by vm.attachments.collectAsState()
    val context = LocalContext.current

    var input by remember { mutableStateOf("") }
    // 点发送 / 改提问后马上停止（还没出任何内容）时，ViewModel 把本轮新提问回滚掉，
    // 并把被清空的文字还回来；这里只负责填回输入框，用户已经又打了字就不覆盖。
    val restoredDraft by vm.restoredDraft.collectAsState()
    LaunchedEffect(restoredDraft) {
        val draft = restoredDraft
        if (draft != null) {
            if (input.isEmpty()) input = draft
            vm.consumeRestoredDraft()
        }
    }
    // 没配 API Key 时直接弹出设置（并落在「数据管理」页）：否则首屏发不出消息，用户找不到原因
    var showSettings by remember { mutableStateOf(vm.apiKey.isBlank()) }
    var thinking by remember { mutableStateOf(vm.thinkingEnabled) }
    // 芯片状态的事实来源是 Prefs（vm.searchEnabled）：请求体在 ViewModel 里拼，
    // 这里只负责显示与回写，两处不会各走各的
    var searchOn by remember { mutableStateOf(vm.searchEnabled) }
    // 模型的事实来源是 Prefs（vm.model）；这里的 remember 只为在组合内跟随选中态重组，
    // 每次改动都写回 vm.model，请求体读的也是 Prefs，两处不会各自漂移
    var model by remember { mutableStateOf(vm.model) }
    // 自动朗读开关：事实来源是 Prefs（vm.readAloudEnabled，顶栏喇叭写它、TtsReader 读它），
    // 这里的 remember 只为在组合内跟随开关态重组；关掉那一刻由 vm 直接掐掉正在播的声音
    var autoRead by remember { mutableStateOf(vm.readAloudEnabled) }
    // 搜索结果的「定位」是一次性请求：从侧栏点了一条命中，就把那条消息 id 挂在这里，
    // 列表滚到它之后回调清空。做成状态而不是事件流，是因为列表可能还没加载完（切会话是异步的），
    // 请求必须一直挂着直到真的找到那一条。
    var focusMessageId by remember { mutableStateOf<String?>(null) }
    // 「编辑并新建分支」的目标：点了之后这条提问的正文回填输入框，提交时带上它的 id，
    // ViewModel 据此把新提问挂到**它的父节点**下。
    // 不设它＝普通发送（接在当前路径末端）。
    var editTargetId by remember { mutableStateOf<String?>(null) }
    // 切会话/新对话就把编辑目标清掉：留着它会把下一句错误地挂到上一个会话的某个节点下
    LaunchedEffect(currentId) { editTargetId = null }

    // 抽屉开合是「一个 0..1 的进度」，内容位移与压暗都从它派生，两处不会各走各的
    val drawer = rememberSidebarState()
    val scope = rememberCoroutineScope()
    val currentTitle = sessions.firstOrNull { it.id == currentId }?.title ?: "新对话"

    ChatDrawer(
        state = drawer,
        sessions = sessions,
        currentId = currentId,
        onNew = { vm.newSession(); scope.launch { drawer.close() } },
        onOpen = { vm.openSession(it); scope.launch { drawer.close() } },
        // 搜索结果里点中一条消息：先记下要定位的消息 id，再切会话并关抽屉。
        // 顺序不能反：先切会话会让列表先滚到底（messages.size 变化），再滚到命中位置会闪一下。
        onOpenAt = { sessionId, messageId ->
            focusMessageId = messageId
            vm.openSession(sessionId)
            scope.launch { drawer.close() }
        },
        // 会话管理（长按菜单）：三个操作都直接交给 ViewModel，界面不碰仓库，
        // 也不在本地改列表——重排由 Room Flow 推回来，重新打开会话不会看到两套顺序
        onRename = { id, title -> vm.renameSession(id, title) },
        onTogglePin = { id, pinned -> vm.setSessionPinned(id, pinned) },
        onDelete = { id -> vm.deleteSession(id) },
        onSettings = { showSettings = true; scope.launch { drawer.close() } },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Palette.bg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            TopBar(
                title = currentTitle,
                autoRead = autoRead,
                onMenu = { scope.launch { drawer.open() } },
                // 顶栏喇叭是自动朗读的唯一开关：写 Prefs 持久化，关掉时立刻停声（见 TtsReader）
                onToggleAutoRead = { on -> autoRead = on; vm.setAutoReadEnabled(on) },
                onNew = { vm.newSession() },
            )

            // 权重 1：列表吃掉顶栏与输入条之间的全部剩余高度，
            // 空态与列表共用同一块区域，切换时输入条不会上下跳
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (messages.isEmpty()) {
                    EmptyState()
                } else {
                    ChatMessageList(
                        messages = messages,
                        live = live,
                        busy = busy,
                        // 重新生成按点击的那条回答走：界面把消息 id 传下去，ViewModel 在那条的提问下长新版本
                        onRegenerate = { messageId -> vm.regenerate(targetId = messageId) },
                        focusMessageId = focusMessageId,
                        onFocusConsumed = { focusMessageId = null },
                        // 版本切换器：与上面那张消息表**同一份快照**里的全量版本表
                        // （当前路径上每条都只有自己一条版本，拿路径算就一条切换器都没有）
                        branchSwitches = branchSwitches,
                        onBranchSelect = { vm.selectBranch(it) },
                        // 根切换器：多根会话第一条提问下方那一行（根列表 + 当前根下标在同一份快照里）。
                        // 点箭头只改 ViewModel 里的内存覆盖，不写库；退出会话再进回到最新根。
                        rootSwitch = conversation.rootSwitch,
                        onRootSelect = { vm.selectRoot(it) },
                        // 「编辑并新建分支」：把这条提问回填输入框。
                        // 最早那条提问同样可改：提交后新提问成为新的根，旧根保留，由根切换器切回。
                        onEdit = { m ->
                            editTargetId = m.id
                            input = m.text
                        },
                        // 「继续生成」：续写那条被停止/被截断的回答
                        onContinue = { messageId -> vm.continueGenerating(messageId) },
                    )
                }
            }

            // 修改态提示条：官方没有这一条，是我们自己加的——输入框已经填着旧提问，
            // 用户得看出「现在按发送是建分支，不是接着聊」，也要有路退出去
            if (editTargetId != null) {
                EditHintBar(
                    onCancel = {
                        editTargetId = null
                        input = ""
                    },
                )
            }

            InputBar(
                value = input,
                busy = busy,
                thinking = thinking,
                search = searchOn,
                onValueChange = { input = it },
                onToggleThinking = { thinking = it; vm.thinkingEnabled = it },
                onToggleSearch = { searchOn = it; vm.searchEnabled = it },
                onSend = {
                    // 上传没完成就不许发：提示「文件上传完成后再发送」。
                    // 判断放在清空输入框之前，否则会把用户刚打的字丢掉。
                    if (vm.uploadingAttachments) {
                        Toast.makeText(context, "文件上传完成后再发送", Toast.LENGTH_SHORT).show()
                    } else {
                        val t = input
                        input = ""
                        // editOf 非空＝「编辑并新建分支」：旧分支原样留着，新提问成为它的兄弟
                        vm.send(t, editTargetId)
                        editTargetId = null
                    }
                },
                onStop = { vm.stop() },
                attachments = pendingAttachments,
                onAttachmentsPicked = { uris -> vm.addAttachments(uris) },
                onRemoveAttachment = { id -> vm.removeAttachment(id) },
                onRetryAttachment = { id -> vm.retryAttachment(id) },
            )
        }
    }

    // 非状态类提示（读文件失败、超出大小限制、续写什么都没回来）走一次性事件流：
    // 说一次就消失，不该像状态那样常驻在界面上
    LaunchedEffect(Unit) {
        UiNotices.events.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }

    if (showSettings) {
        SettingsDialog(
            vm = vm,
            apiKey = vm.apiKey,
            model = model,
            onModelChange = { model = it; vm.model = it },
            // 「深度思考」开关不在这里：它和输入条上的思考芯片是同一个状态，
            // 设置页再放一次会让两处各写一半
            onDismiss = { showSettings = false },
        )
    }
}

/**
 * 修改态提示条：一次「编辑并新建分支」正在进行时显示在输入条上方。
 *
 * 为什么加这一条（官方没有）：点了「修改」之后输入框里是旧提问，用户分不清这一下按发送
 * 是「接着聊」还是「建分支」，也没有办法退出这次修改。这一条只做两件事：说明后果、给一条退路。
 */
@Composable
private fun EditHintBar(onCancel: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "正在修改这条提问：发送后会建立新分支，原来的对话保留",
            style = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
            color = Palette.textTertiary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "取消",
            style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
            color = Palette.chipSelectedText,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { onCancel() }
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/**
 * 顶栏：按官方与开源 MobileHeader（高 48dp、标题 16sp 中等）。
 *
 * 右侧喇叭是**自动朗读的开关**（不是「朗读整屏」的一次性动作）：
 * 开启＝之后每条回答一开始生成就跟着读；再点一下关掉，并且**立刻停止**正在播的声音。
 * 激活态用填充图标 + 品牌色 + 淡底：不靠颜色单独表达状态，深色/浅色主题下都能看出「按下去过」。
 */
@Composable
private fun TopBar(
    title: String,
    autoRead: Boolean,
    onMenu: () -> Unit,
    onToggleAutoRead: (Boolean) -> Unit,
    onNew: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onMenu) { MenuGlyph() }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = Palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // 权重 1：标题独占中间，两侧按钮固定宽度，长标题才截断
            modifier = Modifier.weight(1f),
        )
        // 朗读开关：位置照官方保留（标题右侧第一颗），但点了必须有反应
        IconButton(
            onClick = { onToggleAutoRead(!autoRead) },
            modifier = if (autoRead) {
                Modifier.background(Palette.brandSoft, CircleShape)
            } else {
                Modifier
            },
        ) {
            Icon(
                imageVector = if (autoRead) Icons.Filled.VolumeUp else Icons.Outlined.VolumeUp,
                contentDescription = if (autoRead) "关闭自动朗读" else "开启自动朗读",
                tint = if (autoRead) Palette.brand else Palette.textPrimary,
            )
        }
        IconButton(onClick = onNew) { PlusCircleGlyph() }
    }
}

/** 空态：按 Welcome.module.css（移动端 20/28、500，容器内边距 16、底部 64）。 */
@Composable
private fun EmptyState() {
    Box(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 16.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "今天有什么可以帮到你？",
                style = TextStyle(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.Medium),
                color = Palette.textPrimary,
            )
            // 21dp：两行文字之间的视觉间距（不是行高的一半）
            Spacer(Modifier.height(21.dp))
            Text(
                text = "内容由 AI 生成，请仔细甄别",
                style = TextStyle(fontSize = 11.sp, lineHeight = 16.sp),
                color = Palette.textTertiary,
            )
        }
    }
}
