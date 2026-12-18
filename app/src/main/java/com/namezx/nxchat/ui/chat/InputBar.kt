package com.namezx.nxchat.ui.chat

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.namezx.nxchat.data.Prefs
import com.namezx.nxchat.net.AudioRecorder
import com.namezx.nxchat.net.SpeechApi
import com.namezx.nxchat.net.TtsReader
import com.namezx.nxchat.net.describeTranscribeError
import com.namezx.nxchat.ui.components.ChatDemoSendIcon
import com.namezx.nxchat.ui.components.MicGlyph
import com.namezx.nxchat.ui.components.PlusCircleGlyph
import com.namezx.nxchat.ui.theme.Palette
import com.namezx.nxchat.ui.theme.Tokens

/** 输入框最多长到 5 行；再多就不增高，改成框内滚动（手感的经验值）。 */
private const val MAX_INPUT_LINES = 5

/** 输入文字行高：取 22sp。 */
private val INPUT_LINE_HEIGHT = 22.sp

/** 语音状态那一行的行高；只在录音/识别时出现。 */
private val VOICE_STATUS_LINE_HEIGHT = 16.sp

/** 上滑超过这个距离就切到「松手取消」（手感阈值，不是固定规范）。 */
private val SWIPE_CANCEL_DISTANCE = 56.dp

/** 录音剩余时间进入这个范围就开始显示倒计时提示。 */
private const val RECORD_REMAINING_HINT_SECONDS = 10

/**
 * 录满这么多秒仍全是静音采样就主动收工。
 *
 * 一秒足够说出一两个字：真说话不可能这么久一个非零采样都没有，
 * 还全都是零就说明设备没送来声音（没接麦克风、系统把输入静音了）。
 */
private const val SILENCE_GIVE_UP_SECONDS = 1

/**
 * 「没听到人说话」统一用这一句。
 *
 * 录音太短、设备没送来声音、服务端认定没人说话——对用户是同一件事，
 * 三种情况共用一句话；分成三句（语音输入中断 / 语音识别失败 / 没有听到声音）
 * 只会让人以为是三个不同的毛病。
 */
private const val NO_VOICE_HINT = "未识别到声音"

/** 语音状态机的日志标签：状态卡住时靠它还原「停在哪个状态、为什么」。 */
private const val VOICE_TAG = "Voice"

/**
 * 麦克风键的无障碍名：按住说话。权限弹窗的说明文字另用一句，不混用。
 */
private const val VOICE_INPUT_LABEL = "按住说话输入"

/** 相册一次最多选几张：与系统的 PickMultipleVisualMedia 上限一致，多选后仍逐个上传。 */
private const val MAX_PICK_IMAGES = 9

// ── 发送键尺寸：蓝圆 29dp、箭头取开源 chat-demo 的 IconSendOutline16 路径（MIT）──────────
/**
 * 发送键的尺寸（设计取值）：
 * - 蓝色圆底直径 29dp（[SEND_CIRCLE_SIZE]），颜色为品牌色；
 * - 箭头图标 16dp（[SEND_ARROW_SIZE]），路径来自开源 chat-demo 的 `IconSendOutline16`
 *   （`src/components/base/icons.tsx`，MIT），箭头粗细与形态由该路径决定。
 */
private val SEND_CIRCLE_SIZE = 29.dp

/** 发送箭头图标尺寸（dp）。 */
private val SEND_ARROW_SIZE = 16.dp

/**
 * 输入条：圆角 26、内边距 12/12/19/13、字号 16/22、芯片行与文字的间距 15。
 *
 * 尺寸（设计取值）：
 * - 文本框最小高度 25dp（单行 22sp 行高留出行距后仍能放下文字）；
 * - 输入框到芯片行 15dp、底内边距 13dp；
 * - 芯片 30dp 高、发送圆 29dp（[SEND_CIRCLE_SIZE]）、停止键 29dp、⊕ 与麦克风 23dp。
 *
 * 为什么整条都留在同一个文件：这些数字彼此咬合（文本框最小高度决定容器总高，
 * 底内边距决定芯片绝对位置），拆开改就容易对不上。
 *
 * 附件与语音的状态机也在这里：两者都要申请权限、都要随页面销毁释放资源，
 * 与它们各自那颗按键是同一个生命周期，拆出去只会多一层回调转发。
 */
@Composable
internal fun InputBar(
    value: String,
    busy: Boolean,
    thinking: Boolean,
    search: Boolean,
    onValueChange: (String) -> Unit,
    onToggleThinking: (Boolean) -> Unit,
    onToggleSearch: (Boolean) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    /** 待发附件（上传中 / 已上传 / 失败三态都在这份列表里）。 */
    attachments: List<PendingAttachment> = emptyList(),
    /** 系统文件管理器选出一个文件。 */
    onAttachmentsPicked: (List<Uri>) -> Unit = {},
    onRemoveAttachment: (String) -> Unit = {},
    onRetryAttachment: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // API Key 的事实来源是 Prefs（ChatViewModel 读的也是同一份）：
    // 语音转写是输入条自己的动作，不该为了拿一个字符串把整条键传进来。
    // 每次转写现读，不缓存值：用户可能刚在设置里换了 Key 回来接着说话。
    val prefs = remember(context) { Prefs(context) }
    val recorder = remember { AudioRecorder() }
    // 页面关了还没停的录音必须释放麦克风，否则下次进页面录音会拿到「设备被占用」
    DisposableEffect(recorder) { onDispose { recorder.cancel() } }

    var voice by remember { mutableStateOf(VoiceState.Idle) }
    var elapsedSeconds by remember { mutableIntStateOf(0) }
    var swipeCancel by remember { mutableStateOf(false) }
    // 转写要等好几秒，期间用户可能继续打字：回填时要用「最新的」输入内容，
    // 不能用点下麦克风那一刻的快照，否则会把这几秒打的字覆盖掉
    val latestValue by rememberUpdatedState(value)
    val latestOnValueChange by rememberUpdatedState(onValueChange)

    fun notify(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    val finishRecording: () -> Unit = {
        if (voice == VoiceState.Recording) {
            voice = VoiceState.Transcribing
            swipeCancel = false
            scope.launch {
                // 无论转写成功、失败还是这次启动被取消，退出时都必须回空闲。
                // 少了这个 finally，只要有任何一条异常路径逃出去（比如协程被取消），
                // 输入条就会永远停在「识别中」，而且没有任何入口能把它救回来。
                try {
                    val wav = runCatching { recorder.stop() }.getOrNull()
                    if (wav == null) {
                        // 语音三档里的「中断」：没采到声音（按一下就松手、或录音设备异常）
                        notify(NO_VOICE_HINT)
                        return@launch
                    }
                    Log.i(VOICE_TAG, "录音结束，采样 ${wav.size} 字节，开始转写")
                    val text = SpeechApi.transcribe(prefs.apiKey, wav)
                    if (text.isNotBlank()) {
                        val current = latestValue
                        // 只填进输入框，不自动发送：发不发由用户决定
                        latestOnValueChange(
                            if (current.isEmpty() || current.endsWith(" ")) current + text else "$current $text",
                        )
                    } else {
                        // 服务端连通但认定没人说话：与「录到的是静音」是同一件事
                        notify(NO_VOICE_HINT)
                    }
                } catch (e: CancellationException) {
                    // 页面离开导致的作用域取消不是识别失败，不该弹提示
                    throw e
                } catch (e: Throwable) {
                    notify(describeTranscribeError(e))
                } finally {
                    voice = VoiceState.Idle
                }
            }
        }
    }

    val cancelRecording: () -> Unit = {
        if (voice == VoiceState.Recording) {
            recorder.cancel()
            voice = VoiceState.Idle
            swipeCancel = false
            elapsedSeconds = 0
        }
    }

    val beginRecording: () -> Unit = {
        if (voice == VoiceState.Idle) {
            try {
                // 说话前先让朗读停掉：麦克风会和喇叭里的朗读互相喂声，识别结果会把刚读的内容再转一遍
                TtsReader.stop()
                recorder.start(scope)
                elapsedSeconds = 0
                swipeCancel = false
                voice = VoiceState.Recording
                Log.i(VOICE_TAG, "录音开始（16kHz 单声道）")
            } catch (e: Exception) {
                // 麦克风不可用 / 参数不被支持 / 权限被撤销：一律给一句人话。
                // 关键是这里**不能把 voice 置成 Recording**——否则界面会停在一个根本没有录音的录音态。
                // 捕获 Exception 而不是 IllegalStateException：AudioRecord 还可能在释放失败时抛运行时异常。
                Log.w(VOICE_TAG, "录音启动失败：${e.message}", e)
                notify(e.message ?: "麦克风不可用")
            }
        }
    }

    val micPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            // 被拒也必须是可恢复的：每次按麦克风都会重新判权限，没授权就再请求一次。
            // 但勾了「不再询问」之后系统不再弹窗，这时只能引导用户去设置里开，
            // 所以两种情况给不同的话——同一句话会让用户一直按一颗没反应的键。
            val activity = context.findActivity()
            val canAskAgain = activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)
            notify(
                if (canAskAgain) {
                    // 可再次询问：给一句权限用途说明
                    "需要麦克风权限才能使用语音输入"
                } else {
                    // 已被永久拒绝：只能引导去系统设置
                    "麦克风权限已被关闭，请在系统设置中开启"
                },
            )
        }
        // 授权通过时不自动开录：手指早就松了，自动开录会录到一段没人说话的音频，
        // 用户再按一次就行（不自动续录）。
    }

    // 手写按住状态的「宿主」：手势块只创建一次（key = Unit），
    // 里面读的必须是每次重组都刷新过的引用，否则会拿到第一次组合时的旧 lambda
    val host = remember { VoiceGestureHost() }
    host.voice = voice
    host.start = beginRecording
    host.finish = finishRecording
    host.cancel = cancelRecording
    host.abort = {
        // 按压被外力掐断（父级拦截、节点被重建、页面销毁）：丢掉这段音频回空闲，
        // 绝不能留在 Recording——那时既没有手指在按，也没有人替它收尾。
        if (voice == VoiceState.Recording) Log.i(VOICE_TAG, "按压被中断，丢弃本次录音并回空闲")
        cancelRecording()
    }
    host.onSwipe = { swipeCancel = it }
    host.hasPermission = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }
    host.requestPermission = { micPermission.launch(Manifest.permission.RECORD_AUDIO) }

    // 录音计时：按真实时钟算秒数，不靠累加定时器——定时器被调度延迟时累加会走慢，
    // 显示的秒数和真正录进去的时长就对不上了。
    LaunchedEffect(voice) {
        if (voice != VoiceState.Recording) return@LaunchedEffect
        val startedAt = SystemClock.elapsedRealtime()
        while (true) {
            delay(200)
            val seconds = ((SystemClock.elapsedRealtime() - startedAt) / 1000).toInt()
            elapsedSeconds = seconds
            // 兜底②：录满 1 秒还是一个非零采样都没有，说明设备根本没送来声音
            // （没接麦克风、系统把输入静音了都是这个表现）。这时让用户继续按着等没有意义，
            // 主动收工并告诉他没听到，比让他按到 120 秒再拿到一次「识别失败」强。
            if (seconds >= SILENCE_GIVE_UP_SECONDS && recorder.silentSoFar()) {
                Log.i(VOICE_TAG, "录满 ${seconds}s 仍全是静音采样，主动收尾")
                cancelRecording()
                notify(NO_VOICE_HINT)
                break
            }
            if (seconds >= AudioRecorder.MAX_RECORD_MILLIS / 1000) {
                // 兜底①：到达服务端受理上限就自己停：再录下去请求会被拒
                finishRecording()
                break
            }
        }
    }

    // 「＋」的三项菜单：拍照 | 相册 | 文件。
    // 三条都落到系统组件，应用自己不留任何相机/相册实现。
    var menuOpen by remember { mutableStateOf(false) }
    // 拍照的目标 Uri 必须在启动相机之前建好：系统相机是往这个地址写图的
    var cameraUri by remember { mutableStateOf<Uri?>(null) }

    val takePicture = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { saved ->
        val uri = cameraUri
        cameraUri = null
        // saved=false 表示用户在相机里取消了：什么都不做，不要弹「上传失败」冤枉相机
        if (saved && uri != null) onAttachmentsPicked(listOf(uri))
    }

    val pickImages = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_PICK_IMAGES),
    ) { uris -> if (uris.isNotEmpty()) onAttachmentsPicked(uris) }

    // 系统文件管理器（SAF）单选：本地、网盘、下载目录都能选，且不需要任何存储权限
    val pickFiles = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let { onAttachmentsPicked(listOf(it)) } }

    fun newCameraUri(): Uri? = runCatching {
        val dir = File(context.cacheDir, "camera")
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, "IMG_${System.currentTimeMillis()}.jpg")
        // authorities 与 AndroidManifest 里 provider 的 ${applicationId}.fileprovider 一致
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull()

    // 托盘里点开的那张图。放在这一层而不是托盘内部：全屏查看器是整个页面级的浮层，
    // 挂在列表项内部会随托盘一起被重组掉。
    var previewFile by remember { mutableStateOf<File?>(null) }

    Surface(
        shape = RoundedCornerShape(26.dp),
        color = Palette.inputContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 6.dp, bottom = 25.dp),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 19.dp, bottom = 13.dp)) {
            if (voice != VoiceState.Idle) {
                VoiceStatusLine(voice, elapsedSeconds, swipeCancel)
                Spacer(Modifier.height(6.dp))
            }
            if (attachments.isNotEmpty()) {
                AttachmentTray(
                    attachments = attachments,
                    onRemove = onRemoveAttachment,
                    onRetry = onRetryAttachment,
                    onPreview = { previewFile = it },
                )
                Spacer(Modifier.height(10.dp))
            }
            // 输入区高度：空态 25dp，最多长到 5 行（每行 22sp），再长就在框内滚动。
            // 用 sp 换算而不是写死 dp：系统字号放大时行高跟着变大，写死 dp 会把文字切掉半行。
            val maxInputHeight = with(LocalDensity.current) { (INPUT_LINE_HEIGHT * MAX_INPUT_LINES).toDp() }
            val inputScroll = rememberScrollState()
            // 换行打字时光标会跑到可视区外；不同步滚到底，用户看到的就是「按回车没反应」，
            // 所以内容一变就把视口跟到最新一行。
            // maxValue 一起当 key：新内容完成布局后最大滚动量才更新，必须等它变了再滚一次才真正到底。
            LaunchedEffect(value, inputScroll.maxValue) {
                if (inputScroll.maxValue > 0) inputScroll.scrollTo(inputScroll.maxValue)
            }
            // 占位文字与输入框都在 Box 顶部对齐，空态两者重叠在同一行，所以切到有字时不跳行
            Box(Modifier.fillMaxWidth().heightIn(min = 25.dp, max = maxInputHeight)) {
                if (value.isEmpty() && voice == VoiceState.Idle) {
                    Text("输入消息，或按住说话", style = TextStyle(fontSize = 16.sp, lineHeight = INPUT_LINE_HEIGHT), color = Palette.textTertiary)
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    textStyle = TextStyle(fontSize = 16.sp, lineHeight = INPUT_LINE_HEIGHT, color = Palette.textPrimary),
                    // 光标颜色必须跟着主题正文色走：BasicTextField 默认取黑色光标，
                    // 深色底上等于看不见。深色→白、浅色→黑，都取自 textPrimary。
                    cursorBrush = SolidColor(Palette.textPrimary),
                    // 显式声明多行 + ImeAction.Default：软键盘的回车键显示成「换行」而不是「发送/完成」。
                    // 不依赖默认值，因为默认 imeAction 会随 keyboardType 变化，改一处别处就可能变成提交。
                    singleLine = false,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                    // 这里刻意不绑 keyboardActions、也不加 onKeyEvent：回车只插入换行，
                    // 任何键盘（软键盘、外接键盘的 Enter）都不可能触发发送，发送只走右下那颗圆键。
                    modifier = Modifier.fillMaxWidth().verticalScroll(inputScroll),
                )
            }
            Spacer(Modifier.height(15.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Chip("深度思考", { AtomGlyph(if (thinking) Palette.chipSelectedText else Palette.textSecondary, size = 16.dp) }, thinking) { onToggleThinking(!thinking) }
                Spacer(Modifier.width(10.dp))
                Chip("智能搜索", { Icon(Icons.Outlined.Language, null, Modifier.size(16.dp), tint = if (search) Palette.chipSelectedText else Palette.textSecondary) }, search) { onToggleSearch(!search) }
                Spacer(Modifier.weight(1f))
                // 附件键 ⊕ 始终在场：三种状态（空输入 / 有字 / 生成中）都是「⊕ + 右侧一颗键」，
                // 右侧那颗按状态换：空输入是麦克风、有字是蓝色发送、生成中是蓝色停止方块。
                Box {
                    Box(
                        Modifier
                            .size(29.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                // 录音中锁住附件入口：换文件会让正在进行的录音语义混乱
                                enabled = voice == VoiceState.Idle,
                            ) { menuOpen = true },
                        contentAlignment = Alignment.Center,
                    ) { PlusCircleGlyph(Modifier.size(26.dp)) }
                    // 菜单锚在 ⊕ 上、向上弹：在屏幕底部，向下弹会被键盘挡住
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        // 顺序：拍照 | 相册 | 文件
                        UploadMenuItem(Icons.Outlined.PhotoCamera, "拍照") {
                            menuOpen = false
                            val uri = newCameraUri()
                            if (uri == null) {
                                notify("无法打开相机")
                            } else {
                                cameraUri = uri
                                takePicture.launch(uri)
                            }
                        }
                        UploadMenuItem(Icons.Outlined.PhotoLibrary, "相册") {
                            menuOpen = false
                            pickImages.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        }
                        UploadMenuItem(Icons.Outlined.InsertDriveFile, "文件") {
                            menuOpen = false
                            // */* ：文档与图片都能从文件管理器选
                            pickFiles.launch(arrayOf("*/*"))
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                // 「有内容可发」= 有文字（纯空白不算）或至少挂着一个附件。
                // 生成中这颗键的形态由它决定，理由见下面的分支注释。
                val hasContent = value.isNotBlank() || attachments.isNotEmpty()
                // 上传没完成时发送键置灰且不发出去：提示「文件上传完成后再发送」。
                // 仍然可点——点了给一句提示，用户才知道为什么发不出去；真按钮禁用会让人以为是卡住了。
                val blocked = attachments.any { it.state is UploadState.Uploading }
                if (busy && hasContent && !blocked) {
                    // 生成中且输入框有内容：这颗键是**发送**，点一下 = 先停当前流、再立刻发出去。
                    //
                    // 规则（设计约定）：生成中且输入框有内容 / 有附件时，按钮取**发送态**；
                    // 只有「生成中且没有内容」才落回停止态。所以「边生成边发」是既有行为，
                    // 不是额外发明。
                    //
                    // 收尾一律复用既有的停止路径 `onStop()`（= `ChatViewModel.stop()`：打 stopped 标 →
                    // 取消协程 → 被取消那条流在 finally 里 `persistFinal` 定稿 WIP），**不另开一条
                    // 取消通道**，否则两条取消路径迟早只修一条。停完立刻 `onSend()`：`stop()` 是同步把
                    // `_busy` 放掉的，所以 `send()` 的 `if (_busy.value) return` 不会把这次发送吞掉；
                    // 旧流的收尾协程因为 `stream` 已被置空，也不会清掉新流的 busy。
                    //
                    // 上传没完成时**不切到发送态**：那时发送必定被拒（`ChatViewModel.send` 直接返回），
                    // 切过去就等于把「停止」这颗键弄丢，用户反而停不掉正在跑的生成。所以退回停止键。
                    SendButton(blocked = false) {
                        TtsReader.stop()
                        onStop()
                        onSend()
                    }
                } else if (busy) {
                    Box(
                        Modifier
                            .size(29.dp)
                            .background(Palette.brand, CircleShape)
                            .clickable { onStop() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("■", color = Color.White, fontSize = 15.sp)
                    }
                } else if (voice == VoiceState.Transcribing) {
                    // 识别中：右侧换成进度圈，按住无效——这时候再录会把刚说的话丢掉
                    Box(Modifier.size(29.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Palette.brand, strokeWidth = 2.dp)
                    }
                } else if (voice == VoiceState.Recording || !hasContent) {
                    // 空闲与录音中必须是**同一个调用点**。分成两个分支的话，
                    // 按下那一刻 voice 由 Idle 变 Recording 就会换到另一个分支，
                    // Compose 会把旧的手势节点连同它的协程一起丢掉：松手事件再也送不到，
                    // 状态就永远停在录音态（这正是「长按后卡住」的根因）。
                    MicButton(recording = voice == VoiceState.Recording, gestureHost = host)
                } else {
                    SendButton(blocked = blocked) {
                        if (blocked) {
                            notify("文件上传完成后再发送")
                        } else {
                            // 发送等于结束上一轮的话题：正在朗读的内容必须当场停
                            // （开源 chat 的 send() 同样先 stopReadAloud() 再发）
                            TtsReader.stop()
                            onSend()
                        }
                    }
                }
            }
        }
    }

    // 托盘里点开的那张图：全屏查看器挂在页面级，关掉时把状态清空
    previewFile?.let { file ->
        ImagePreview(file = file, onDismiss = { previewFile = null })
    }
}

/** 语音的三态。识别中不能再按麦克风，所以它与录音中必须区分开。 */
private enum class VoiceState { Idle, Recording, Transcribing }

/**
 * 右下那颗蓝色发送圆键：直径 [SEND_CIRCLE_SIZE]、箭头取开源 chat-demo 的发送图标。
 *
 * 抽成一个组件是为了让「普通发送」与「生成中打断并发送」共用同一颗键的像素与点击语义：
 * 两处各画一遍，将来调直径或箭头必然只改一处。
 *
 * [blocked] 只改透明度、不禁用点击：真按钮禁用会让人以为是卡住了，
 * 点击时给一句「文件上传完成后再发送」的提示（见调用点）。
 */
@Composable
private fun SendButton(blocked: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(SEND_CIRCLE_SIZE)
            .background(if (blocked) Palette.brand.copy(alpha = 0.38f) else Palette.brand, CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        SendArrowGlyph(Color.White)
    }
}

/**
 * 按住说话手势要用的实时引用。
 *
 * 为什么需要它：pointerInput 的手势块只在 key 变化时重建，而它必须活得比一次组合更久
 * （按下到松手之间可能重组好几次）。块里如果直接捕获当次的 lambda，就会拿到旧的输入内容与旧状态；
 * 这里每次组合把这些引用刷新一遍，手势读到的永远是当前值。
 */
private class VoiceGestureHost {
    var voice: VoiceState = VoiceState.Idle
    var start: () -> Unit = {}
    var finish: () -> Unit = {}
    var cancel: () -> Unit = {}
    /** 按压被外力掐断时的收尾：丢音频、回空闲。 */
    var abort: () -> Unit = {}
    /** 松手那一刻是否处于「上滑取消」位置；由手势循环每帧刷新。 */
    var swiped: Boolean = false
    var onSwipe: (Boolean) -> Unit = {}
    var hasPermission: () -> Boolean = { false }
    var requestPermission: () -> Unit = {}
}

/**
 * 麦克风键：**按住说话、松手结束、上滑取消**（本项目的手势设计）。
 *
 * 不用 clickable：clickable 只在松手时回调一次，拿不到「按下」那一刻，
 * 也没法在手指移动过程中判断是否上滑取消。
 *
 * 两条必须守住的约束（违反任何一条都会重现「松手后卡在录音态」）：
 * 1. 修饰符链只由尺寸与 pointerInput 组成，录音高亮画成子层——往 pointerInput 前面
 *    插一个 background 会改变节点在链上的位置，Compose 会当成新节点重建、重新起手势协程；
 * 2. 手势循环包在 try/finally 里，正常松手与否都要经过 [VoiceGestureGuard.settle]。
 */
@Composable
private fun MicButton(recording: Boolean, gestureHost: VoiceGestureHost) {
    val swipeThreshold = with(LocalDensity.current) { SWIPE_CANCEL_DISTANCE.toPx() }
    Box(
        Modifier
            .size(29.dp)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // 录音中/识别中再按一次不重复开录：一次按压只对应一次录音
                    if (gestureHost.voice != VoiceState.Idle) return@awaitEachGesture
                    if (!gestureHost.hasPermission()) {
                        // 第一次用：先要权限。授予后由用户再按一次（不自动续录）
                        gestureHost.requestPermission()
                        return@awaitEachGesture
                    }
                    gestureHost.start()
                    gestureHost.swiped = false
                    // 只有「看到按下变抬起」才算正常松手；其余结束方式（协程被取消、
                    // 父级拦截、手指事件丢失）都交给 finally 走中断收尾
                    val guard = VoiceGestureGuard { gestureHost.abort() }
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            // 上滑取消：以按下点为基准算纵向位移，回到原位就不再算取消
                            val swipedNow = change.position.y - down.position.y < -swipeThreshold
                            gestureHost.swiped = swipedNow
                            gestureHost.onSwipe(swipedNow)
                            if (!change.pressed) {
                                guard.onReleased()
                                break
                            }
                        }
                    } finally {
                        // 必须包在 finally 里：协程被取消时，循环后面的 finish()/cancel() 一行都不会执行，
                        // 少了它 voice 就永远停在 Recording
                        guard.settle()
                    }
                    // 取消与否只由「松手时手指是否还在上方」决定，与谁消费了事件无关
                    if (gestureHost.swiped) gestureHost.cancel() else gestureHost.finish()
                }
            }
            // 无障碍名：手势节点本身不带任何语义，不补这一句，整颗麦克风在无障碍树里没有节点，
            // 读屏用户只听到「⊕」然后就没了，所以补上无障碍名「按住说话」。
            .semantics { contentDescription = VOICE_INPUT_LABEL },
        contentAlignment = Alignment.Center,
    ) {
        // 高亮是子层而不是自身背景：状态变化只改绘制，不动手势节点
        if (recording) {
            Box(Modifier.matchParentSize().background(Palette.brandSoft, CircleShape))
        }
        // 麦克风与左边的附件 ⊕ 必须是同一个颜色：两者都是「次要入口」，一深一浅会让人以为
        // 麦克风是禁用状态。颜色取 Palette.textPrimary，它正是 ⊕（PlusCircleGlyph 默认色）用的那一档，
        // 只有录音中才高亮（brand 描边 + brandSoft 底），其余状态一律不抢眼。
        MicGlyph(Modifier.size(26.dp), color = if (recording) Palette.brand else Palette.textPrimary)
    }
}

/**
 * 录音/识别状态行。
 *
 * 不做成盖住输入条的浮层：这里只要求「三态有提示」，一行字已足够让用户知道现在能不能说话，
 * 又不会改掉输入条的尺寸。
 */
@Composable
private fun VoiceStatusLine(state: VoiceState, seconds: Int, swipeCancel: Boolean) {
    val remaining = (AudioRecorder.MAX_RECORD_MILLIS / 1000).toInt() - seconds
    val text = when {
        state == VoiceState.Transcribing -> "正在识别"
        swipeCancel -> "松开即取消"
        remaining <= RECORD_REMAINING_HINT_SECONDS -> "录音将在 $remaining 秒后结束"
        else -> "松开即发送，上滑可取消"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (state == VoiceState.Recording && !swipeCancel) Palette.brand else Palette.textTertiary),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = TextStyle(fontSize = 12.sp, lineHeight = VOICE_STATUS_LINE_HEIGHT),
            color = if (state == VoiceState.Recording && !swipeCancel) Palette.brand else Palette.textSecondary,
        )
    }
}

/**
 * 待发附件托盘：横向滚动的一排「缩略图 + 状态」。
 *
 * 三态文案：上传中... / 上传完成 / 解析失败（网络类失败换成「上传失败」或
 * 「网络连接异常，请稍后重试」，由 describeUploadError 决定到底哪一句——
 * 用户需要知道该重试还是该换文件）。
 *
 * 已上传的图片可以点开全屏看（[onPreview]）：发出去之前也得能确认选对了哪张，
 * 40dp 的缩略图看不清细节。
 * 已上传的文档不可点：成功态的文档卡片没有点击处理，失败态点卡片才重试上传。
 */
@Composable
private fun AttachmentTray(
    attachments: List<PendingAttachment>,
    onRemove: (String) -> Unit,
    onRetry: (String) -> Unit,
    onPreview: (File) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        attachments.forEach { item ->
            AttachmentChip(
                item = item,
                onRemove = { onRemove(item.localId) },
                onRetry = { onRetry(item.localId) },
                onPreview = onPreview,
            )
        }
    }
}

/** 托盘附件整块的可点动作；成功态的文档没有动作。 */
internal enum class AttachmentChipAction { Retry, Preview, None }

/**
 * 决定托盘里一个附件整块能做什么：
 *  - 失败态 → [AttachmentChipAction.Retry]（重试上传，图片与文档都算）；
 *  - 已上传的图片且本地副本还在 → [AttachmentChipAction.Preview]（全屏预览）；
 *  - 其余（已上传的文档、上传中、图片副本缺失）→ [AttachmentChipAction.None]。
 */
internal fun attachmentChipAction(state: UploadState, isImage: Boolean, localFileExists: Boolean): AttachmentChipAction =
    when {
        state is UploadState.Failed -> AttachmentChipAction.Retry
        state is UploadState.Uploaded && isImage && localFileExists -> AttachmentChipAction.Preview
        else -> AttachmentChipAction.None
    }

/** 一条附件：图片走缩略图、文档走「图标 + 文件名 + 大小」，下面一行是状态。 */
@Composable
private fun AttachmentChip(
    item: PendingAttachment,
    onRemove: () -> Unit,
    onRetry: () -> Unit,
    onPreview: (File) -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    val failed = item.state as? UploadState.Failed
    val localFile = File(item.localPath)
    val label = when (item.state) {
        is UploadState.Uploading -> "上传中..."
        is UploadState.Uploaded -> "上传完成"
        is UploadState.Failed -> item.state.message
    }
    // 整块的可点动作按状态分派，只在这一个地方决定：
    //  - 失败：重试上传（不是预览）；
    //  - 已上传的图片（本地副本还在）：全屏预览；
    //  - 已上传的文档：不可点，点了无反应、无提示；
    //  - 上传中：没有可做的动作，保持不可点，避免误触打断上传。
    val onChipClick: (() -> Unit)? = when (attachmentChipAction(item.state, item.isImage, localFile.isFile)) {
        AttachmentChipAction.Retry -> onRetry
        AttachmentChipAction.Preview -> ({ onPreview(localFile) })
        AttachmentChipAction.None -> null
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(if (item.isImage) 56.dp else 156.dp)
            .then(
                if (onChipClick != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onChipClick() }
                } else {
                    Modifier
                },
            ),
    ) {
        Box(Modifier.fillMaxWidth()) {
            if (item.isImage) {
                // 40dp 缩略图：够看清是哪张图，又不会把输入条撑高
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(shape)
                        .background(Palette.brandSoft),
                ) {
                    if (localFile.isFile) {
                        AsyncImage(
                            model = localFile,
                            contentDescription = item.fileName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(40.dp),
                        )
                    } else {
                        Icon(
                            Icons.Outlined.InsertDriveFile,
                            null,
                            Modifier.align(Alignment.Center).size(18.dp),
                            tint = Palette.textSecondary,
                        )
                    }
                }
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(shape)
                        .background(Palette.brandSoft)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.InsertDriveFile, null, Modifier.size(18.dp), tint = Palette.textSecondary)
                    Spacer(Modifier.width(6.dp))
                    Column {
                        Text(
                            item.fileName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
                            color = Palette.textPrimary,
                        )
                        Text(
                            formatFileSize(item.fileSize),
                            maxLines = 1,
                            style = TextStyle(fontSize = 10.sp, lineHeight = 14.sp),
                            color = Palette.textTertiary,
                        )
                    }
                }
            }

            // 上传中：整块压暗 + 转圈，一眼看出「还不能发」
            if (item.state is UploadState.Uploading) {
                Box(
                    Modifier
                        .size(if (item.isImage) 40.dp else 40.dp)
                        .clip(shape)
                        .background(Color.Black.copy(alpha = 0.32f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                }
            }
            if (failed != null) {
                Box(
                    Modifier
                        .size(if (item.isImage) 40.dp else 40.dp)
                        .clip(shape)
                        .background(Color.Black.copy(alpha = 0.42f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.Refresh, "重试", Modifier.size(18.dp), tint = Color.White)
                }
            }

            // 移除键：压在缩略图右上角
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onRemove() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Close, "移除", Modifier.size(11.dp), tint = Color.White)
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontSize = 10.sp, lineHeight = 13.sp),
            color = when (item.state) {
                is UploadState.Failed -> Palette.textSecondary
                is UploadState.Uploaded -> Palette.textTertiary
                is UploadState.Uploading -> Palette.brand
            },
        )
    }
}

/** 附件菜单的一行：图标 + 文字，尺寸照 Material 默认项即可。 */
@Composable
private fun UploadMenuItem(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, style = TextStyle(fontSize = 15.sp)) },
        leadingIcon = { Icon(icon, null, Modifier.size(20.dp), tint = Palette.textSecondary) },
        onClick = onClick,
    )
}

@Composable
private fun Chip(
    label: String,
    icon: @Composable () -> Unit,
    selected: Boolean,
    onClick: () -> Unit,
) {
    // 不用 Surface 的点击态：它在胶囊外沿会画出一块矩形状态层（选中时会闪浅色方块）。
    // 这里用「裁剪 + 背景 + 边框 + 无涟漪点击」，任何状态都只显示胶囊形状。
    Row(
        modifier = Modifier
            .height(30.dp)
            .clip(Tokens.RadiusChip)
            .background(if (selected) Palette.brandSoft else Color.Transparent)
            .border(
                1.dp,
                // 0.55f 透明度：描边比文字淡一档，选中时才不至于抢眼
                if (selected) Palette.chipSelectedText.copy(alpha = 0.55f) else Palette.outline,
                Tokens.RadiusChip,
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() }
            // 11dp 水平内边距：左右留白，整宽约 94dp
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        // 5dp 间距：图标与文字之间的留白
        Spacer(Modifier.width(5.dp))
        Text(label, style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp), color = if (selected) Palette.chipSelectedText else Palette.textSecondary)
    }
}

/**
 * 发送键的箭头：取自开源 chat-demo 的 `IconSendOutline16`（MIT），在 29dp 蓝色圆底内居中显示。
 */
@Composable
private fun SendArrowGlyph(tint: Color) {
    Icon(
        imageVector = ChatDemoSendIcon,
        contentDescription = null,
        tint = tint,
        modifier = Modifier.size(SEND_ARROW_SIZE),
    )
}

/** 「深度思考」图标：两个交叉椭圆 + 中心点（原子形），用 Canvas 画，避免用错系统图标。 */
@Composable
internal fun AtomGlyph(tint: Color, size: Dp = 15.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w / 2f
        val cy = h / 2f
        // 比例全部按画布宽度取，换尺寸时形状不变
        val rx = w * 0.46f
        val ry = h * 0.24f
        val stroke = Stroke(width = w * 0.09f)
        drawContext.canvas.save()
        for (angle in listOf(-42f, 42f)) {
            rotate(angle, Offset(cx, cy)) {
                drawOval(
                    color = tint,
                    topLeft = Offset(cx - rx, cy - ry),
                    size = Size(rx * 2, ry * 2),
                    style = stroke,
                )
            }
        }
        drawContext.canvas.restore()
        drawCircle(color = tint, radius = w * 0.09f, center = Offset(cx, cy))
    }
}

/**
 * 从 Compose 的 Context 里找 Activity。
 *
 * LocalContext 常常是 ContextWrapper 套了一层，直接 `as? Activity` 会返回 null；
 * 判断「是否永久拒绝」必须拿到真正的 Activity，所以这里顺着 baseContext 往上剥。
 */
private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
