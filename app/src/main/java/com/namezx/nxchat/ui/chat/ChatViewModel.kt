package com.namezx.nxchat.ui.chat

import android.Manifest
import android.app.Application
import android.content.ContentResolver
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.namezx.nxchat.data.BranchRollback
import com.namezx.nxchat.data.ChatRepository
import com.namezx.nxchat.data.MessageTree
import com.namezx.nxchat.data.Prefs
import com.namezx.nxchat.data.archive.ImportProgress
import com.namezx.nxchat.data.archive.ToolSummary
import com.namezx.nxchat.data.archive.ToolTrace
import com.namezx.nxchat.data.db.AttachmentEntity
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.data.db.SessionEntity
import com.namezx.nxchat.data.db.decodeThinkingParts
import com.namezx.nxchat.data.db.encodeThinkingParts
import com.namezx.nxchat.data.db.statusOfReply
import com.namezx.nxchat.net.ApiClient
import com.namezx.nxchat.net.ChatMessage
import com.namezx.nxchat.net.FileBlockParam
import com.namezx.nxchat.net.FilesApi
import com.namezx.nxchat.net.ImageResizer
import com.namezx.nxchat.net.LatestReminder
import com.namezx.nxchat.net.MODEL_FLASH
import com.namezx.nxchat.net.MockStream
import com.namezx.nxchat.net.StreamEvent
import com.namezx.nxchat.net.TokenUsage
import com.namezx.nxchat.net.TtsReader
import com.namezx.nxchat.net.describeUploadError
import com.namezx.nxchat.net.metaLog
import com.namezx.nxchat.net.shouldContinueViaChat
import com.namezx.nxchat.ui.settings.SettingsPrompts
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 模拟模式开关（离线调试用）。
 *
 * 为什么要留它：没有网络、没有可用 Key 时也要能验界面（滚动、逐字淡入、思考块收起），
 * 以前整块实现都绑在模拟流上；现在默认走真实流，模拟流只在这一个常量后面活着。
 * 改这里而不是加一个用户可见的设置项：它不是产品功能，只是一条调试旁路。
 */
private const val USE_MOCK_STREAM = false

/** 界面刷新的一拍：约 60 帧（16ms）。只是把已收到的变化写进 _live 的检查间隔，不限制显示字数。 */
private const val FRAME_MS = 16L

/** 流式中的实时文本：UI 直接读这里，数据库只做定期落盘。 */
data class LiveStream(
    val messageId: String,
    val thinking: String,
    /**
     * 思考的**分段**：每个 SSE 思考内容块一段，界面一段画一个点。
     * [thinking] 是各段按顺序拼起来的整串，落盘与上下文只认那个整串；这个列表只给渲染用。
     * 空列表＝这一帧还拿不到分段（比如模拟流），渲染层按一段降级，见 ChatUnits.thinkSegments。
     */
    val thinkingSegments: List<String> = emptyList(),
    /**
     * 与 [thinkingSegments] 一一对应的 content_block 序号：界面靠它把搜索行 / 浏览行
     * 按块号插到对应思考段落之间（网页端与移动端都是这个次序）。空列表＝没有块号，按出现顺序降级。
     */
    val thinkingBlocks: List<Int> = emptyList(),
    val text: String,
    /**
     * 本轮已经收到的搜索记录（关键词 / 命中条数 / 前几条）。
     * 为什么跟着实时流走而不是等落库：数据库 500ms 才写一次，只读库会让「正在搜索」
     * 迟半秒才出现，点完芯片像没反应。
     */
    val search: ToolSummary? = null,
    /**
     * 正在等首个流内容的占位：true 时新回答处画三个脉冲圆点（无文字），思考开 / 关一律如此。
     *
     * 占位和流式内容共用这一份 [_live]：点击发送 / 重新生成时在 `appendBranch` 之前写入，
     * 请求尚未发出就先有东西可画；[pumpLive] 每帧写 _live 时用 [pendingAfterFrame] 判断——
     * 还没有思考 / 正文 / 工具内容就保持占位，第一份内容写入的**同一次** _live 更新里把它置回 false，
     * 所以占位换内容不会经过空帧。停止 / 切会话 / 失败收尾清 _live 时占位一起消失；
     * 不写库、不进请求体。
     */
    val pending: Boolean = false,
)

/**
 * 界面与朗读当前要显示的正文 = 续写前缀 [baseText] + 本轮已收到的**全部**新增正文 [received]。
 * 不截断、不设每帧字数上限：收到多少显示多少，节奏跟服务端推送。
 *
 * 拼接边界按 [exactContinuation] 分派：Chat 前缀续写返回的是精确新增（自带词尾空格、词中无空格），
 * 走 [appendContinuation] 原样拼接；旧 Anthropic 路径继续走 [joinContinuation] 补回丢掉的前导空格。
 * 显示、朗读、落库三处读的是同一条规则，不会出现「屏上分开、库里粘住」。
 */
internal fun liveReplyText(
    baseText: String,
    received: CharSequence,
    exactContinuation: Boolean = false,
): String = continuationText(baseText, received, exactContinuation)

/** 显示、落库、收尾共用的一处分派：Chat 续写原样拼，旧路径补空格。 */
internal fun continuationText(base: String, addition: CharSequence, exact: Boolean): String =
    if (exact) appendContinuation(base, addition) else joinContinuation(base, addition)

/**
 * Chat 前缀续写（prefix: true）的拼接：把本轮新增 [addition] 原样接到 [base] 后面。
 *
 * 为什么不再补空格：服务端按前缀强制续写，返回的就是紧跟前缀的精确新增——
 * 词尾边界新增自带前导空格（`and` + `' ripe'`），词中边界没有空格（`appl` + `es` → `apples`；
 * 实测 `appl` + `esto` 原样就是 `applesto`，客户端不猜词界），
 * 若仍套 [joinContinuation] 的拉丁字母间补空格，会把服务端给的词中增量拆成 `appl es` / `appl esto`。
 * 新增为空或**只有空白**时返回 [base]：仍然不往正文尾巴补看不见的空白。
 */
internal fun appendContinuation(base: String, addition: CharSequence): String {
    if (addition.isBlank()) return base
    return base + addition
}

/**
 * 继续生成的拼接边界：把本轮新增正文 [addition] 接到续写前的半截回答 [base] 后面。
 *
 * 为什么需要补空格：服务端对 assistant 前缀续写只回新增部分，而响应**首个** text_delta 的
 * 前导空白会被去掉（例如停止稿 `…red apple and` + 续写首 delta `The` → `andThe`；
 * 前缀 `…yellow corn` 之后首个 delta `with`，`delta[1]` 才是单独的空格）。
 * 停止稿末尾没有尾随空白时，裸拼就会把两个英文词粘成一个。
 *
 * 规则（只在两侧都不是空白时判断）：
 *  - 两侧都是「需要词间空格的字符」（拉丁字母 / ASCII 数字）→ 补一个空格；数字与数字之间除外
 *    （数字连写不拆）。`as`+`a simple` → `as a simple`，`and`+`The` → `and The`；
 *    中文、日文等文字不在此列，不会加空格。
 *  - 前缀以英文的 `, ; : ! ?` 或闭括号 `) ]` 结尾、新增以拉丁字母/数字开头 → 补一个空格
 *    （`fiber,`+`Nutritionally` → `fiber, Nutritionally`）。`.` 只在新增以拉丁字母开头时补
 *    （避免把 `3.`+`14` 拆成 `3. 14`）；中文标点（`，。！？；：`）不补。
 *  - 其余情况原样拼接：已有前导 / 尾随空白不重复加、不删；连字符、破折号、引号、斜杠不补。
 *  - 新增为空或**只有空白**时返回 [base]：不往正文尾巴补看不见的空白
 *    （[StreamState.storedBody] 的空白判断并进这里，落库 / 显示 / 朗读口径一致）。
 *
 * 已知限制：服务端续写首段（丢前导空格）与词中续写在文本上无法区分。
 * 停止点落在单词中间时（例如 `appl`+`e for`），模型会续完
 * 这个单词（`apple for`），而规则按「两侧都是字母」补了空格 → `appl e for`。
 * 试过在请求的 assistant 前缀末尾加空格：服务端仍返回 `e`（且照样会重启前文），改不了这个歧义；
 * 试过用英文词表离线消歧，误补只略有下降，收益有限且多一份依赖，故不引入。
 * 同语言里真正需要空格的其它文字（西里尔、希腊等）未纳入本规则。
 */
internal fun joinContinuation(base: String, addition: CharSequence): String {
    if (addition.isEmpty()) return base
    if (addition.isBlank()) return base
    if (base.isEmpty()) return addition.toString()
    val last = base.last()
    val first = addition.first()
    if (last.isWhitespace() || first.isWhitespace()) return base + addition
    return if (continuationNeedsSpace(last, first)) "$base $addition" else base + addition
}

/** [joinContinuation] 的边界判据：只需看 `base` 最后一个字符与新增第一个字符。 */
internal fun continuationNeedsSpace(baseLast: Char, additionFirst: Char): Boolean {
    val nextIsWord = isLatinLetter(additionFirst) || additionFirst in '0'..'9'
    if (!nextIsWord) return false
    if (baseLast in '0'..'9') return additionFirst !in '0'..'9'
    if (isLatinLetter(baseLast)) return true
    return when (baseLast) {
        ',', ';', ':', '!', '?', ')', ']' -> true
        '.' -> isLatinLetter(additionFirst)
        else -> false
    }
}

/** 拉丁字母（含带重音的拉丁扩展字母）；中文、日文等不需要词间空格的文字不算。 */
private fun isLatinLetter(c: Char): Boolean =
    Character.isLetter(c) && Character.UnicodeScript.of(c.code) == Character.UnicodeScript.LATIN

/** 占位期的初始 _live：消息 id 指向还没发请求的新回答，内容全空、只标占位。 */
internal fun pendingLiveStream(assistantId: String): LiveStream =
    LiveStream(
        messageId = assistantId,
        thinking = "",
        text = "",
        pending = true,
    )

/**
 * [pumpLive] 写完一拍后占位还要不要保留：只要这一拍仍没有任何可显示内容就保留，
 * 一有思考、正文或工具记录就清掉（清掉的那一拍同时带着内容，界面不空闪）。
 */
internal fun pendingAfterFrame(
    pending: Boolean,
    thinkingLength: Int,
    textLength: Int,
    toolsVersion: Int,
): Boolean = pending && thinkingLength == 0 && textLength == 0 && toolsVersion == 0

/**
 * 收尾时该不该回滚占位分支，而不是按旧取消语义落成一条 STOPPED / 空正文的版本。
 *
 * 命中条件（全部成立才回滚，纯函数，见 PlaceholderRollbackTest）：
 *  - 本轮是从占位起手的 send / regenerate（[pending]），且记有回滚参数（不是继续生成）；
 *  - 用户取消了（[stopped]），不是服务端正常结束（[finished]），也没有报错（[hasError]）——
 *    错误失败仍按原语义落 FAILED 行，正常空回复仍按原语义落盘；
 *  - 这一轮**一点内容都还没收到**：思考、正文、工具块全为 0。只要首段思考 / 正文 / 工具
 *    任一到达（占位已被替换、内容已经显示过），就不再回滚，由 persistFinal 保留已有内容。
 *
 * [toolsVersion] 与 [pumpLive] 的 [pendingAfterFrame] 是同一个计数：工具块每收一条就 +1。
 */
internal fun shouldRollbackPendingPlaceholder(
    pending: Boolean,
    stopped: Boolean,
    finished: Boolean,
    hasError: Boolean,
    isContinuation: Boolean,
    hasRollback: Boolean,
    thinkingLength: Int,
    textLength: Int,
    toolsVersion: Int,
): Boolean = pending && stopped && !finished && !hasError && !isContinuation && hasRollback &&
    thinkingLength == 0 && textLength == 0 && toolsVersion == 0

/** [shouldRollbackPendingPlaceholder] 的收尾入口：从本轮 [StreamState] 读同一批事实。 */
internal fun shouldRollbackPendingPlaceholder(state: StreamState): Boolean =
    shouldRollbackPendingPlaceholder(
        pending = state.pending,
        stopped = state.stopped,
        finished = state.finished,
        hasError = state.error != null,
        isContinuation = state.resumeFrom != null,
        hasRollback = state.rollback != null,
        thinkingLength = state.thinking.length,
        textLength = state.text.length,
        toolsVersion = state.toolsVersion,
    )

/**
 * 重命名后真正落库的标题：去掉首尾空白，全空就回落为「新对话」。
 *
 * 抽成顶层纯函数是为了能单测：对话框允许留空确认（不逼用户先删干净再取消），
 * 但列表里不能出现一条什么字都没有的会话——那种项点不动名字、也没法再长按找回。
 */
internal fun normalizeSessionTitle(raw: String): String = raw.trim().ifEmpty { "新对话" }

/** 设置页数据区的状态：忙碌、回显文案、本地条数、导入进度。 */
data class SettingsData(
    val busy: Boolean = false,
    /** 正在删除：删除期间连弹窗都不许关，避免「点完删除就退出去」留下半截状态。 */
    val deleting: Boolean = false,
    val status: String? = null,
    val isError: Boolean = false,
    val sessionCount: Int = 0,
    val messageCount: Int = 0,
    /**
     * 导入进度：非 null 表示正在导入，界面据此显示「正在导入 123 / 785 个对话（15%）」。
     *
     * 为什么要这个字段而不是把进度写进 [status]：`status` 是**结果**文案（导入结束才写、可能带
     * 多条计数），两者会互相覆盖；分开之后进程被杀/界面重建也只剩「正在导入」这一件事说得清。
     */
    val importProgress: ImportProgress? = null,
)

/**
 * 待发附件的一次上传任务。
 *
 * 为什么附件一选就传、而不是等到按发送才传：上游网页前端就是这么做的
 * （`src/services/attachments.ts` 的 `uploadAttachment`：选中即开始上传，全部成功后才带着
 * serverId 发送），用户打完字时上传多半已经完成，按发送不必再等一次。
 */
sealed interface UploadState {
    data object Uploading : UploadState
    data class Uploaded(val fileId: String) : UploadState
    data class Failed(val message: String) : UploadState
}

/**
 * 输入条里挂着的一个附件。
 *
 * [localPath] 是复制进应用私有目录的本地副本的绝对路径：`content://` 授权只在本次会话内有效，
 * 进程重启后原 Uri 可能读不出来，而历史消息里的缩略图和「补传」都要靠这份副本
 * （开源 chat-demo 也是「发送前按本地原件补传」，见 `attachments.ts` 的注释）。
 */
data class PendingAttachment(
    val localId: String,
    val fileName: String,
    val fileSize: Long,
    val mimeType: String,
    val isImage: Boolean,
    val localPath: String,
    val state: UploadState,
)


/**
 * 思考内容的累积：**按内容块分段**。
 *
 * 为什么要分段而不是一个 StringBuilder：「分步点」是**每个思考片段一个点**，
 * 片段边界来自 SSE 的 `content_block_start/stop`（`StreamEvent.Thinking.block` 带的就是那个块序号）。
 * 若把所有片段 append 进同一个 StringBuilder，边界在这一步就丢了，渲染层只剩一串字，只能画一个点。
 *
 * 整串仍然是各段的顺序拼接（[whole]），所以落库、上下文、复制这些读整串的地方一个字都没变；
 * 分段只多记一份 [parts] 给渲染用。
 *
 * 同一块序号的增量会并进同一段：服务端一块之内会推很多条 delta，这是正常情况。
 */
internal class ThinkingBlocks(
    /**
     * 续写时预先灌进来的旧分段（顺序＝库里那几段的顺序）：旧段原样保留，新段接在后面。
     * 空列表＝全新一条回复，行为与以前完全一致。
     */
    seedParts: List<String> = emptyList(),
    /** 与 [seedParts] 一一对应的旧块号；null = 库里没存边界，按 0,1,2… 顺序占位。 */
    seedBlocks: List<Int>? = null,
) {
    /** 键是块序号，值是这一段的正文；LinkedHashMap 保证按到达顺序（＝块序号递增）拼接。 */
    private val blocks = LinkedHashMap<Int, StringBuilder>()

    init {
        var next = 0
        seedParts.forEachIndexed { index, part ->
            if (part.isNotEmpty()) {
                // 块号被旧段占了就往后找空位：宁可少一个点，也不要两段挤进同一个键互相覆盖
                var key = seedBlocks?.getOrNull(index) ?: -1
                if (key < 0) key = next
                while (blocks.containsKey(key)) key++
                blocks[key] = StringBuilder(part)
                if (key >= next) next = key + 1
            }
        }
    }

    fun accept(block: Int, text: String) {
        blocks.getOrPut(block) { StringBuilder() }.append(text)
    }

    /** 拼接后的整串：落盘、上下文、复制、朗读都读它。 */
    val whole: String get() = blocks.values.joinToString("")

    /** 已收到的字数，界面刷新协程靠它判断「思考内容变了」。 */
    val length: Int get() = blocks.values.sumOf { it.length }

    /** 各段正文，空段不出现（没有字就没有点可画）。 */
    val parts: List<String> get() = blocks.values.map { it.toString() }.filter { it.isNotEmpty() }

    /**
     * 与 [parts] 一一对应的块序号（空段两边一起跳过，否则界面拿到的块号会整体错一位）。
     * 只读：外部只需要比对块号大小，不允许改内容。
     */
    val blockIndexes: List<Int>
        get() = blocks.entries.filter { it.value.isNotEmpty() }.map { it.key }

    /**
     * 已占用块号的最大值（没有段时为 -1）。
     * 续写请求的块号要从它之后接：服务端的 content_block 每轮从 0 数起，
     * 不偏移就会并进旧段，界面上看起来像前半段被改写。
     */
    val maxBlock: Int get() = blocks.keys.maxOrNull() ?: -1

    /**
     * 分段边界的**落盘编码**（格式与降级规则见 `encodeThinkingParts`）：null = 不值得存。
     *
     * 为什么不把 [parts] 直接塞进库：正文已经在 `thinking` 列里，再存一遍等于同一份内容
     * 写两处，导出对账时两边还可能不一致。这一列只留「按几位切、切出来是哪一块」。
     */
    val storedParts: String?
        get() = encodeThinkingParts(whole, parts, blockIndexes)
}

/**
 * 把服务端每轮从 0 数起的 content_block 序号搬到「这条消息」坐标系的块号。
 *
 * 偏移量在一条回复开始时就定下来：全新回复从 0 开始；续写接在已有段的最大块号之后。
 * 回复进行中偏移量不变，所以同一 index 的增量永远归到同一块，不同 index 才是不同的一步。
 * 没有块号的来源（模拟流、部分历史）是负数，原样保留。
 */
internal class BlockIndexMap(private val offset: Int) {
    fun at(index: Int): Int = if (index < 0) index else offset + index

    companion object {
        /** 按已有段定偏移：没有旧段时 [ThinkingBlocks.maxBlock] 为 -1，偏移即 0。 */
        fun after(existing: ThinkingBlocks): BlockIndexMap = BlockIndexMap(existing.maxBlock + 1)
    }
}

/**
 * 一次流式回复的可变状态。
 *
 * 为什么要一个对象：用户点「停止」或切会话时协程会被取消，收尾只能靠「取消前已经累积了什么」；
 * send / regenerate / continue 三条路径共用同一套收尾逻辑，状态集中在这里才不容易漏项。
 *
 * [baseText] / [baseParts] / [baseBlocks] 只在「继续生成」时非空（见 [ContinuePlan]）：
 * 这一轮收到的增量接在它们后面，最终写回**同一条消息**——正文接在正文后面，
 * 思考接在同一个思考分组的最后一段后面（旧的几步一个点都不丢）。
 */
internal class StreamState(
    val assistantId: String,
    /** 续写前这条消息已有的正文；这一轮新增的正文接在它后面。 */
    val baseText: String = "",
    /** 续写前已有的思考分段（与 `thinking` 列切出来的段一致），新段接在后面。 */
    val baseParts: List<String> = emptyList(),
    /** 续写前各段的 content_block 序号；null = 库里没存（新段按顺序接）。 */
    val baseBlocks: List<Int>? = null,
    /** 续写前记下的思考用时：这一组思考的用时首轮已经记过，不再重算。 */
    seedSeconds: Int? = null,
    /**
     * 续写这一轮要写回的那条消息**原来长什么样**（[ChatViewModel.continueGenerating] 传进来的库里那一行）。
     * null ＝ 不是续写（全新回复 / 重新生成）。
     *
     * 为什么留着整行而不是只留一个状态串：续写有可能一个字都没回来（见 [continueGainedNothing]），
     * 那时要把状态与结束原因原样还原，否则这条被停止的回答会被标成「正常说完」，
     * 「继续生成」按钮也跟着消失——用户想再点一次都没入口了。
     */
    val resumeFrom: MessageEntity? = null,
    /**
     * 本轮续写是否走 Chat 前缀续写（Chat Completions beta + `prefix: true`）。
     * true 时拼接用 [appendContinuation] 原样接新增；false 时沿用 [joinContinuation] 的补空格规则。
     * 显示、落库、收尾三处读取同一个标记，避免屏上 / 库里 / 朗读三份正文不一致。
     */
    val exactContinuation: Boolean = false,
    /**
     * 本轮是从占位起手的（send / regenerate）：true 时「还没收到任何内容就被取消」才允许回滚。
     * continue 不新建行、也不占位，这里恒为 false。
     */
    val pending: Boolean = false,
    /**
     * 本轮 appendBranch 之前记下的回滚参数（占位期取消时删本轮新行、恢复父选中）。
     * null = 不参与占位回滚（继续生成，或还没走到挂行那一步）。
     */
    val rollback: PendingRollback? = null,
) {
    val text = StringBuilder()
    val thinking = ThinkingBlocks(baseParts, baseBlocks)
    val startedAt = System.currentTimeMillis()
    var seconds: Int? = seedSeconds

    /**
     * 续写请求的块号接在已有段之后：服务端的 content_block 序号每轮都从 0 数起，
     * 不偏移就会把新段并进旧段（同一条消息、同一个思考分组，看起来像前半段被改写）。
     * 偏移量在这里定一次，回复进行中不再随已收段数增长。
     */
    private val blockIndex = BlockIndexMap.after(thinking)

    /**
     * 把服务端下发的块号搬到「这条消息」的坐标系里；思考段与工具块共用这一份映射。
     * 没有块号的来源（模拟流、部分历史）是负数，原样保留——累积层靠它决定按出现顺序降级排列。
     */
    fun blockAt(index: Int): Int = blockIndex.at(index)

    /**
     * 收一条结构化引用（citations_delta）：按本条消息**当前**来源表把 [url] 折成 `[citation:N]`
     * 追加到正文末尾。事件在服务端 text 块末尾下发，追加位置就是该块末尾；
     * 来源表里找不到这个地址（或 [url] 为空）就跳过，不编号、不追加。
     */
    fun acceptCitation(url: String?): Boolean {
        val index = citationIndexOf(citationSourcesOf(tools.summary()), url) ?: return false
        text.append("[citation:$index]")
        return true
    }

    /** 工具块的版本号：让界面刷新协程知道"搜索记录变了"，不必每拍重算 summary。 */
    var toolsVersion = 0

    /**
     * 本轮收到的服务端工具块（搜索 / 阅读链接）。
     * 收尾时折成 searchJson 落库，导出与重新打开会话都靠它，界面也靠它画「搜索」块。
     */
    val tools = ToolTrace()

    /** 服务端下发的用量；null 表示没下发，收尾时不会往库里写 0。 */
    var usage: TokenUsage? = null
    var error: String? = null

    /** 收到 message_stop：服务端明确说完了。 */
    var finished = false

    /**
     * 服务端下发的 stop_reason（end_turn / max_tokens / tool_use / refusal）。
     * 只有它能区分「正常说完」与「撞到输出上限被截断」，null 表示服务端没给。
     */
    var stopReason: String? = null

    /** 用户主动点了「停止」（或切走了会话）；取消本身分不清原因，必须提前打标。 */
    var stopped = false

    /**
     * 这一轮要写进库的完整正文＝续写前已有的部分 + 本轮新增（按 [exactContinuation] 分派：
     * Chat 续写原样拼，旧路径补词间空格；只有空白的新增不往尾巴上添东西）。
     * 落库、收尾、朗读都读它，不能只写 [text]——那只含新增部分，会把前半截覆盖掉。
     */
    fun fullText(): String = continuationText(baseText, text, exactContinuation)

    /**
     * 落库时真正写下去的正文。
     *
     * 本轮新增为空或**只有空白**时退回 [baseText]（[appendContinuation] / [joinContinuation] 都含这条规则）：
     * 续写可能只回几个换行（服务端对已经写到结论的回答就这么干），把它们拼进正文等于
     * 在库里给那条消息尾巴补一段看不见的空白——不显示、却会被导出、被当上下文发回去。
     * 新增有字时与 [fullText] 同源，按同一个 [exactContinuation] 分派。
     * 中途每 500ms 的落盘与收尾落盘都读这一个函数。
     */
    fun storedBody(): String = continuationText(baseText, text, exactContinuation)
}

/**
 * 在当前来源表里按 URL 找引用序号（[CitationSource.index]，1 基，与 `[citation:N]` 的 N 相同）。
 *
 * 先按原串精确比较；找不到再各自去掉 `#…` 片段比较（同一网页的不同锚点算同一来源）。
 * 地址缺失、空白或表里没有时返回 null——调用方跳过这颗角标，不编号、不画。
 */
internal fun citationIndexOf(sources: List<CitationSource>, url: String?): Int? {
    if (url.isNullOrBlank()) return null
    sources.firstOrNull { it.url == url }?.let { return it.index }
    val bare = url.substringBefore('#')
    return sources.firstOrNull { it.url.substringBefore('#') == bare }?.index
}

/** 准备阶段发现「没有可重发的消息」时用它跳出，属正常分支，不当异常上报。 */
private class NothingToSend : Exception()

/**
 * 起一次回复前的准备结果：写哪条消息、发什么上下文，以及（续写时）那条消息已有的内容。
 *
 * 把「已有内容」带在这里而不是让 [ChatViewModel] 事后去库里再读一遍：续写命中同一条行、
 * 中间没有别处会改它，读一次就够；散落两处读容易一半新一半旧。
 */
private data class ReplyPlan(
    val assistantId: String,
    val history: List<ChatMessage>,
    /**
     * 准备阶段选定的模型，随计划一起交给请求层。
     * 为什么不在收集事件时再读一次 Prefs：准备与收集之间用户可能切了模型，
     * 两次读到的值不一致就会让「路径选择」和「实际请求 / 写库口径」对不上。
     */
    val model: String = MODEL_FLASH,
    /** 仅续写可能为 true：本轮走 Chat Completions beta + prefix: true（原样拼接）。 */
    val continueViaChat: Boolean = false,
    /** 续写前已有的正文（新正文接在它后面）；空串＝全新一条回复。 */
    val baseText: String = "",
    /** 续写前已有的思考分段与块号（新段接在后面）；空＝没有可承接下来的思考。 */
    val baseParts: List<String> = emptyList(),
    val baseBlocks: List<Int>? = null,
    /** 续写前记下的思考用时；null＝这一轮自己算。 */
    val seconds: Int? = null,
    /**
     * 续写要写回的那条消息原来那一行；null＝不是续写。
     * 收尾时「什么都没新增」要用它把状态与结束原因还原（见 [continueGainedNothing]）。
     */
    val resumeFrom: MessageEntity? = null,
    /**
     * 这次回复在首个流内容到达前是否占位（三个脉冲点）；false＝不占位（继续生成沿用半截回答，不新增占位）。
     * pumpLive 只认它来保持 / 清掉 `_live.pending`。
     */
    val pending: Boolean = false,
    /**
     * 占位期取消时要回滚的本轮分支（[ChatUnits.planBranchRollback] 在 appendBranch 前算好）；
     * null = 不参与回滚（继续生成）。
     */
    val rollback: PendingRollback? = null,
)

/**
 * 本轮分支的回滚计划：数据层要删什么 / 恢复什么，加界面层收尾要还原什么。
 *
 * 数据部分 [branch] 只记库内事实（见 [BranchRollback]）；其余字段决定占位期取消后
 * 界面能否回到取消前：切根覆盖、输入框草稿、待发附件、新建的空会话指针。
 */
internal data class PendingRollback(
    val branch: BranchRollback,
    /**
     * 本轮发起时的会话代次（[ChatViewModel] 的 sessionEpoch）。
     * 取消后又切走 / 新建了会话时代次已变：库内残留照旧回滚，但不把旧会话的切根覆盖、
     * 当前会话指针写回新界面（草稿 / 附件属于共享的输入内容，仍按不丢还回）。
     */
    val sessionEpoch: Int,
    /** 本轮回复任务的序号；收尾时已有更新的任务在跑（用户停止后马上又发了一条），就不抢输入框。 */
    val runSeq: Long = 0L,
    /** 普通发送被回滚时还回输入框的文本；修改提问 / 重新生成 / 未改文本为 null。 */
    val restoreDraft: String? = null,
    /** 普通发送被回滚时还回待发区的附件（只用于新建会话 / 已有会话的普通发送）。 */
    val restoreAttachments: List<PendingAttachment> = emptyList(),
    /** 修改了「当前根的第一条提问」（新增了根），并且已把切根覆盖清成 null。 */
    val editNewRoot: Boolean = false,
    /** 修改提问新增根之前的切根覆盖；回滚时恢复它，界面才回到取消前那条根。 */
    val previousRootOverride: String? = null,
)

/**
 * 一轮回复任务自己的可变上下文：创建于 launchReply，prepare 在里面记下回滚计划。
 *
 * 为什么不放 ViewModel 字段：stop 后马上发下一条时，上一轮的收尾可能还没跑完；
 * 每轮一份，旧任务只读自己的回滚信息，不会读到新任务写进去的 ids。
 */
private class ReplyRun(val sessionEpoch: Int, val runSeq: Long) {
    var rollback: PendingRollback? = null
}

class ChatViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)
    private val repo = ChatRepository(app)

    val sessions: StateFlow<List<SessionEntity>> = repo.sessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _currentId = MutableStateFlow<String?>(null)
    val currentId: StateFlow<String?> = _currentId.asStateFlow()

    /**
     * 当前会话的消息树。库里读出来的是**整张表**（含不在当前分支上的旧版本），
     * 树在这里建一次，路径与版本都从它派生（见 [messageTreeOf]）。
     */
    private val tree: StateFlow<MessageTree> = _currentId
        .flatMapLatest { id ->
            if (id == null) flowOf(MessageTree(emptyList(), null)) else repo.messages(id).map { messageTreeOf(it) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MessageTree(emptyList(), null))

    /**
     * 多根会话的「当前根」覆盖：**只存内存**（官方切根同样不落库——退出会话再进、force-stop 重开
     * 都回到最新根）。null = 没有覆盖，路径按现有规则（叶子链 / 规则 R，见 [MessageTree.fromMessages]）。
     *
     * 为什么不做成 `sessions` 一列 / Prefs：官方行为就是「切根 = 换一条显示链」，落库反而要回答
     * 「库里那条链的新叶子怎么跟它对齐」；本仓库也没有 `current_message_id` 列，见 `MessageTree` 的注释。
     * 清空时机：切会话、新建会话（[openSession] / [newSession]）；进程重建自然归零。
     */
    private val _rootOverride = MutableStateFlow<String?>(null)

    /**
     * 界面要的那一份状态：**当前分支 + 版本表，同一棵树算一次、一起发布**（见 [chatSnapshotOf]）。
     *
     * 为什么不是两条流（一条 `visiblePath()`、一条 `branchSwitchesOf(全表)`）：两条各自 `stateIn`
     * 时，「路径已经到了、版本表还没到」这一帧在类型上是合法的——页脚拿到 `branches[id] == null`，
     * 就只剩复制 / 朗读 / 重新生成，看起来像「这条消息本来就没有版本」。打开会话恰好是这个窗口
     * 最容易踩到的地方（首帧要读库、建树、排版，中间隔着好几次重组）。
     *
     * 所以这里只发**一个不可变对象**：能画出消息的那一帧，一定带着同一棵树算出来的版本表；
     * 要么两个都在，要么一条消息都没有。也不存在「先按当前路径算成 1 / 1 再纠正」——
     * 版本表只从全表算，路径从不参与。
     *
     * 渲染的仍然只是当前分支（[MessageTree.visiblePath]）、不是整张表：重新生成之后同一个提问下
     * 挂着好几条回答，整张表会把它们按时间顺序排成一段，看起来像「同一句话答了好几遍」。
     * 切版本（界面左右箭头）改的只是父节点的 `selectedChildId`，这份快照随之换一条路径；
     * 切根（多根会话）换的是 [_rootOverride]，这份快照随之换成另一条根的单链。
     */
    // internal 而不是 public：ChatSnapshot 是界面内部的状态形状，只有 ChatScreen 消费。
    // （Kotlin 不许公开成员暴露 internal 类型；做成 public 就得把这个内部约定也对外开放。）
    internal val conversation: StateFlow<ChatSnapshot> = combine(tree, _rootOverride) { messages, root ->
        chatSnapshotOf(messages, root)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatSnapshot())

    /**
     * 会话的「当前消息」= 当前路径末端（上游 `current_message_id` 的取值，见 `toArchive.ts:258-264`）。
     *
     * 特意不建 `sessions` 列：单一指针只记得一条路径，切回旧版本会把那条分支内部的选择丢掉；
     * 每个节点记 `selectedChildId` 能记住每个分叉点各自的选择，叶子随时可以现算。
     * 每轮回复写库时新行就是这个新叶子（`appendBranch` 让父节点选中它），这里只是把它读出来。
     */
    val currentLeafId: StateFlow<String?> = conversation
        .map { it.leafId }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 版本切换：把 `parentId` 的选中子节点改成 `childId`（上游 `branches.ts:104-117` 的语义）。 */
    internal fun selectBranch(intent: BranchIntent.Select) {
        val sessionId = _currentId.value ?: return
        viewModelScope.launch {
            // 流式期间不允许切换：界面已经 disabled，这里再兜一层，避免切到一半上下文错乱
            if (_busy.value) return@launch
            // parentId 为空 = 这条消息本身是根（用户提问），根不参与版本切换
            val parentId = intent.parentId ?: return@launch
            repo.setSelectedChild(parentId, intent.childId)
            Log.d(TAG, "切换版本：父 $parentId → 子 ${intent.childId}（会话 $sessionId）")
        }
    }

    /**
     * 切根（多根会话第一条提问下方那行 `‹ n / m ›`）：只改内存覆盖，一行都不写库。
     *
     * 选中当前默认根时把覆盖**清掉**（而不是记成「等于默认根」）：路径立即回到默认口径
     * （叶子链 / 规则 R），不会出现「覆盖与默认各算一条链」。
     * 流的判据与 [selectBranch] 同一条：流式中途换根会让正在写的那条落进另一条链。
     */
    internal fun selectRoot(rootId: String) {
        if (_busy.value) return
        val tree = tree.value
        // 不是根 / 表里没有（比如快照还停在上一个会话）时忽略：不许把路径换成空
        if (tree.messages.none { it.id == rootId && it.parentId == null }) return
        _rootOverride.value = if (tree.rootMessageId == rootId) null else rootId
        Log.d(TAG, "切换根：→ $rootId（会话 ${_currentId.value}）")
    }

    private val _busy = MutableStateFlow(false)

    private val _live = MutableStateFlow<LiveStream?>(null)
    val live: StateFlow<LiveStream?> = _live.asStateFlow()

    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /**
     * 占位期被取消后要还回输入框的草稿（普通发送）。界面消费后调 [consumeRestoredDraft] 清空。
     * 用状态流而不是回调：回滚发生在被取消协程的 NonCancellable 收尾里，界面层只订阅状态。
     */
    private val _restoredDraft = MutableStateFlow<String?>(null)
    val restoredDraft: StateFlow<String?> = _restoredDraft.asStateFlow()

    fun consumeRestoredDraft() {
        _restoredDraft.value = null
    }

    /**
     * 会话代次：每次切会话 / 新建会话 / 删除当前会话（都走 [cancelStream]）加一。
     * 占位期取消的回滚拿它判断「用户是否已经离开发起时那个会话上下文」：
     * 代次没变才还原切根覆盖与新建的空会话指针；变了就不碰这两项会话级状态
     * （草稿 / 待发附件跨会话共享，仍按不丢还回）。
     */
    private var sessionEpoch = 0

    /** 回复任务序号：launchReply 每起一轮加一；旧任务的回滚据此判断是否已有更新的任务接手。 */
    private var runSeq = 0L

    private val _verifying = MutableStateFlow(false)
    val verifying: StateFlow<Boolean> = _verifying.asStateFlow()

    private val _verifyMessage = MutableStateFlow<String?>(null)
    val verifyMessage: StateFlow<String?> = _verifyMessage.asStateFlow()

    /**
     * 当前流式任务：持有的是「整条协程」（含建会话、写库阶段）。
     * 之前只持有内层 collect 的 job，取消不到准备阶段，切会话时就会出现幽灵流。
     */
    private var streamJob: Job? = null

    /**
     * 最近一次回复任务的协程（stop / cancelStream 清 [streamJob] 时也不清它）。
     * 下一轮 launchReply 先 join 它：等上一轮被取消后的收尾（落盘或占位回滚）真正跑完再读树。
     */
    private var lastRunJob: Job? = null

    /** 正在跑的那条回复；停止 / 取消时用它打 stopped 标记。 */
    private var stream: StreamState? = null

    /**
     * 当前这一轮流式任务的身份令牌：收尾（finally）只清自己那一轮留下的界面状态。
     * 用令牌而不是「stream 是非空」判断：准备阶段就被停止或切会话时 stream 还是 null，
     * 此时如果紧接着发了下一条，旧任务的收尾不能把新任务的 _live（含占位）/ busy 清掉。
     */
    private var streamOwner: Any? = null

    var apiKey: String
        get() = prefs.apiKey
        set(value) { prefs.apiKey = value }

    // ---------- 附件（Files API） ----------
    // 链路：系统文件管理器选出 content:// → 复制进应用私有目录 → 立刻上传拿 file_id →
    // 按发送时把 file_id 拼成内容块（net/Api.kt 的 encodeChatRequestJson）。

    private val _attachments = MutableStateFlow<List<PendingAttachment>>(emptyList())

    /** 输入条上挂着的待发附件；界面按它的状态画缩略图、进度与失败标记。 */
    val attachments: StateFlow<List<PendingAttachment>> = _attachments.asStateFlow()

    /** 本地副本路径 → 服务端 file_id。补传时先查这里，避免同一份文件每轮重新上传。 */
    private val fileIds = mutableMapOf<String, String>()

    init {
        // 历史消息的附件预览：由 Room 的 attachments 表推给渲染层（ChatUnitViews 只拿到 MessageEntity，
        // 拿不到仓库，所以用 AttachmentPreviews 这层索引把两边接上）
        viewModelScope.launch {
            _currentId
                .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repo.observeAttachments(id) }
                .collect { rows ->
                    AttachmentPreviews.set(rows.groupBy({ it.messageId }, { it.toPreview() }))
                }
        }
    }

    /**
     * 接收系统组件选出的 Uri（拍照 / 相册多选 / 文件管理器）：逐个复制本地副本、按官方 purpose 规则上传。
     *
     * 用循环而不是并发：相册一次最多 9 张，并发上传在弱网下只会互相拖慢，
     * 而且附件条是按顺序展示的，顺序上传的顺序就是用户看到的顺序。
     */
    fun addAttachments(uris: List<Uri>) {
        uris.forEach { addAttachment(it) }
    }

    private fun addAttachment(uri: Uri) {
        val resolver = getApplication<Application>().contentResolver
        viewModelScope.launch {
            val picked = withContext(Dispatchers.IO) {
                runCatching { readPickedFile(resolver, uri) }
            }
            picked.onFailure { error ->
                // 读不出来（授权失效、云端文件还没下载）时给一句提示
                UiNotices.post(if (error is AttachmentTooLarge) error.message.orEmpty() else "上传未完成，请重试")
            }
            picked.onSuccess { pickedFile ->
                // 上传前先缩图（上游 chat-demo v0.1.3 的 resizeUploadImage）：长边超过 4096 的图不缩，
                // 上传本身能过，但带这个 file_id 发消息会被服务端拒掉，用户看到的是整轮失败；
                // 缩图失败时这里会原样退回，绝不因为缩图把上传弄成传不上去。
                val prepared = withContext(Dispatchers.IO) {
                    ImageResizer.prepare(
                        bytes = pickedFile.bytes,
                        fileName = pickedFile.fileName,
                        mimeType = pickedFile.mimeType,
                        isImage = pickedFile.isImage,
                    )
                }
                // HEIC/HEIF/AVIF 太新、本机解不开时不要拿原图去撞服务端：直接告诉用户换图
                if (prepared.conversionFailed) {
                    UiNotices.post("这张图片的格式暂不支持转换，请换一张 JPG 或 PNG 图片")
                    return@onSuccess
                }
                // 大小上限按**缩图后**的字节算：原图可能超限、缩完又能传，卡在原图上等于白拒一张好图
                val sizeBytes = prepared.bytes.size.toLong()
                val limit = FilesApi.maxBytesFor(prepared.fileName, pickedFile.isImage)
                if (sizeBytes > limit) {
                    UiNotices.post(
                        "单个文件大小超过限制（${limit / 1024 / 1024}MB），请调整后重试",
                    )
                    return@onSuccess
                }
                if (_attachments.value.size >= FilesApi.MAX_COUNT) {
                    UiNotices.post("上传文件数达到上限，每个对话可上传 ${FilesApi.MAX_COUNT} 个文件")
                    return@onSuccess
                }
                val localId = UUID.randomUUID().toString()
                val localFile = withContext(Dispatchers.IO) {
                    val dir = File(getApplication<Application>().filesDir, "attachments")
                    if (!dir.exists()) dir.mkdirs()
                    // 本地副本存缩图后的字节：补传、重试、缩略图都用它，不必每次再缩一遍
                    val target = File(dir, localId + extensionSuffix(prepared.fileName))
                    target.writeBytes(prepared.bytes)
                    target
                }
                val pending = PendingAttachment(
                    localId = localId,
                    fileName = prepared.fileName,
                    fileSize = localFile.length(),
                    mimeType = prepared.mimeType,
                    isImage = pickedFile.isImage,
                    localPath = localFile.absolutePath,
                    state = UploadState.Uploading,
                )
                _attachments.value = _attachments.value + pending
                upload(pending)
            }
        }
    }

    /** 上传失败后手动重试（点附件上的失败标记）。 */
    fun retryAttachment(localId: String) {
        val target = _attachments.value.firstOrNull { it.localId == localId } ?: return
        if (target.state is UploadState.Uploading) return
        _attachments.value = _attachments.value.map {
            if (it.localId == localId) it.copy(state = UploadState.Uploading) else it
        }
        upload(target)
    }

    /** 移出待发列表，并删掉本地副本（不留孤儿文件）。 */
    fun removeAttachment(localId: String) {
        val target = _attachments.value.firstOrNull { it.localId == localId } ?: return
        _attachments.value = _attachments.value.filterNot { it.localId == localId }
        fileIds.remove(target.localPath)
        runCatching { File(target.localPath).delete() }
    }

    /**
     * 真正上传：purpose 按官方规则选（图片不发该字段）。
     * 成功把 file_id 记进内存表，「file_id 不落库」的原因见 AttachmentEntity 注释。
     */
    private fun upload(item: PendingAttachment) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(item.localPath)
                    FilesApi.upload(
                        apiKey = prefs.apiKey,
                        bytes = file.readBytes(),
                        fileName = item.fileName,
                        mimeType = item.mimeType.ifBlank { "application/octet-stream" },
                        purpose = FilesApi.purposeFor(item.fileName, item.isImage),
                    )
                }
            }
            result.onSuccess { uploaded ->
                fileIds[item.localPath] = uploaded.id
                updateState(item.localId, UploadState.Uploaded(uploaded.id))
            }
            result.onFailure { error ->
                val message = describeUploadError(error)
                updateState(item.localId, UploadState.Failed(message))
                // 附件条上已经写了状态，这里再弹一次是因为「上传失败」需要用户当场知道，
                // 不能指望他去看缩略图下面那行小字
                UiNotices.post(message)
            }
        }
    }

    private fun updateState(localId: String, state: UploadState) {
        _attachments.value = _attachments.value.map {
            if (it.localId == localId) it.copy(state = state) else it
        }
    }

    /** 还有附件在上传：这时不允许发送（提示：文件上传完成后再发送）。 */
    val uploadingAttachments: Boolean
        get() = _attachments.value.any { it.state is UploadState.Uploading }

    /** 待发附件里已经能用的那部分（按 UI 顺序）。 */
    private fun readyAttachments(): List<PendingAttachment> =
        _attachments.value.filter { it.state is UploadState.Uploaded }

    /**
     * 把附件里的 file_id 变成消息内容块。
     * 历史消息的附件与本地副本还在的，按本地原件补传一次（官方同款行为）。
     */
    private suspend fun fileBlockOf(attachment: AttachmentEntity): FileBlockParam? {
        val path = attachment.localPath ?: return null
        fileIds[path]?.let { return FileBlockParam.of(it, attachment.isImage) }
        val file = File(path)
        if (!file.isFile) return null
        return runCatching {
            withContext(Dispatchers.IO) {
                // 历史附件也要缩：本地副本可能是导入进来的旧图、或是升级前存下的原图，
                // 它不缩，这张图每次重发都还是失败（上游同样在补传这条路上缩）
                val prepared = ImageResizer.prepare(
                    bytes = file.readBytes(),
                    fileName = attachment.fileName,
                    mimeType = attachment.mimeType,
                    isImage = attachment.isImage,
                )
                // 转码失败的历史图片同样不补传，返回 null 让本轮跳过该附件
                if (prepared.conversionFailed) return@withContext null
                FilesApi.upload(
                    apiKey = prefs.apiKey,
                    bytes = prepared.bytes,
                    fileName = prepared.fileName,
                    mimeType = prepared.mimeType.ifBlank { "application/octet-stream" },
                    purpose = FilesApi.purposeFor(prepared.fileName, attachment.isImage),
                )
            }
        }.onSuccess { uploaded -> uploaded?.let { fileIds[path] = it.id } }
            .map { uploaded -> uploaded?.let { FileBlockParam.of(it.id, attachment.isImage) } }
            // 补传失败不拖垮整轮对话：这条附件不进请求，用户还能继续问（同样跳过 null 的附件）
            .getOrNull()
    }

    var thinkingEnabled: Boolean
        get() = prefs.thinking
        set(value) { prefs.thinking = value }

    /**
     * 「智能搜索」芯片。请求体照它决定带不带 tools（见 ApiClient.stream 的 search 参数），
     * 存 Prefs 而不是只放内存：芯片是界面状态、工具声明是请求状态，两处必须读同一个值。
     */
    var searchEnabled: Boolean
        get() = prefs.search
        set(value) { prefs.search = value }

    /**
     * 选中的模型。读写都落在 Prefs：请求体要用它，重启后还得记得住；
     * 只放内存的话进程一重建就悄悄回到默认值，用户会以为「选了 pro 没用」。
     */
    var model: String
        get() = prefs.model
        set(value) { prefs.model = value }

    /**
     * 切到某个会话。
     * 先掐掉正在跑的流：否则旧流继续往 _live / _busy 里写，新会话的发送会被守卫挡住，
     * 表现出来就是「切会话之后发不出消息」。
     */
    fun openSession(id: String?) {
        cancelStream()
        // 切会话先清「当前根」覆盖：不清的话，上一个会话的根 id 会带到新会话上
        // （快照会忽略它，但下一次切回来仍会显示旧根，与官方「重进回到最新根」不符）
        _rootOverride.value = null
        _currentId.value = id
    }

    fun newSession() {
        cancelStream()
        _rootOverride.value = null
        _currentId.value = null
    }

    // ---------- 会话管理（侧边栏长按菜单：重命名 / 置顶 / 删除） ----------
    // 三个操作都走本类的同一个 repo：Room 的变更通知按实例走，另开一个仓库写完库，
    // 侧边栏那条会话流不会重发，界面就停在旧列表上（与设置页数据操同一个坑）。
    // 列表重排全部交给 Room Flow（sessions ORDER BY pinned DESC, updatedAt DESC），
    // 这里绝不手工改 sessions 里的某一项——手工改会和下一次查询结果打架。

    /** 重命名：空白标题回落为「新对话」，回落规则在 [normalizeSessionTitle] 里（有单测）。 */
    fun renameSession(id: String, title: String) {
        val finalTitle = normalizeSessionTitle(title)
        viewModelScope.launch { repo.rename(id, finalTitle) }
    }

    /** 置顶 / 取消置顶。传目标值而不是「取反」：调用方手上就有那一项的真实状态。 */
    fun setSessionPinned(id: String, pinned: Boolean) {
        viewModelScope.launch { repo.setPinned(id, pinned) }
    }

    /**
     * 删除会话（连同它的消息与附件，一个事务）。
     *
     * 删的是当前会话就切到新对话：指针留着一条已删除的 id，下一句会发进一个查不到的会话，
     * 界面上看像「发出去了但没记录」。先停流再删，否则在写的协程收尾会把消息写回这个已删会话。
     */
    fun deleteSession(id: String) {
        viewModelScope.launch {
            val wasCurrent = _currentId.value == id
            if (wasCurrent) cancelStream()
            repo.deleteSession(id)
            if (wasCurrent) newSession()
        }
    }

    /**
     * 取消当前流并立刻放掉界面上的忙碌状态。
     * 落盘不在这里做：被取消的协程会在自己的 finally 里把已收到的内容写完（见 launchReply）。
     */
    private fun cancelStream() {
        // 切会话/新建/删当前会话：代次先加一，旧任务收尾时据此知道用户已经换到别的界面上下文
        sessionEpoch++
        // 切会话/停流时把朗读也停掉：声音属于屏幕上那条消息，切走了还在读就是串戏
        TtsReader.stop()
        stream?.stopped = true
        streamOwner = null
        streamJob?.cancel()
        streamJob = null
        stream = null
        // 占位与流式内容同在 _live：切会话 / 新建会话 / 切根前清掉，占位不会串到别的会话
        _live.value = null
        _busy.value = false
    }

    /**
     * 发一条提问。[editOf] 非空表示这是「修改提问」：把原来那条提问改成一条新的兄弟分支
     * （见 [planEdit]），旧分支一个字都不动。
     */
    fun send(prompt: String, editOf: String? = null) {
        val text = prompt.trim()
        // 只有图片、没有文字也能发（官方允许内容里只有文件块），所以判空要看两边
        if (_busy.value) return
        if (text.isEmpty() && readyAttachments().isEmpty()) return
        // 上传没完成时按发送：由这里兜底拒绝并提示「文件上传完成后再发送」，
        // 界面顺手给出提示（ChatScreen 里先判一次，避免把输入框清空）
        if (uploadingAttachments) return

        val pending = readyAttachments()
        // 普通发送被占位期取消时还原用户这次打的内容；修改提问回填的是旧提问文本，不算新草稿
        val restoreDraft = if (editOf == null) prompt.takeIf { it.isNotBlank() } else null
        // 附件是用户这次为发送选的（修改提问也可能挂附件），回滚后都还回待发区，避免白选
        val restoreAttachments = pending
        launchReply { run ->
            // 一开始就先记下能还原的界面状态：哪怕还没建会话就被取消，用户打的字也不会因为
            // 界面在点发送时清空输入框而丢掉。库内部分随后随确保会话 / 挂行逐步补齐。
            run.rollback = PendingRollback(
                branch = BranchRollback("", null, null, emptyList(), deleteSessionIfEmpty = false),
                sessionEpoch = run.sessionEpoch,
                runSeq = run.runSeq,
                restoreDraft = restoreDraft,
                restoreAttachments = restoreAttachments,
            )
            val previousSessionId = _currentId.value
            val createdSession = previousSessionId == null
            val sessionId = repo.ensureSession(previousSessionId, text.ifEmpty { pending.firstOrNull()?.fileName ?: "新对话" }.take(16))
            _currentId.value = sessionId
            // 会话已落库但还没挂消息：此刻被取消也要能把它认出来（空会话由回滚一并删掉）
            run.rollback = PendingRollback(
                branch = BranchRollback(
                    sessionId = sessionId,
                    parentId = null,
                    previousSelectedChildId = null,
                    newMessageIds = emptyList(),
                    deleteSessionIfEmpty = createdSession,
                ),
                sessionEpoch = run.sessionEpoch,
                runSeq = run.runSeq,
                restoreDraft = restoreDraft,
                restoreAttachments = restoreAttachments,
            )
            // 老会话（S3 之前写下的行没有任何父指针）先串成一条链并落盘：不补这一步，
            // 新挂上去的分支会和一堆空父节点混在一起，路径再也算不出来（见 normalizeTree）
            repo.normalizeTree(sessionId)

            val now = System.currentTimeMillis()
            // 本轮回答的元信息快照：算一次，既写进回答行（之后重放只读它），也用于本轮请求的当前快照。
            val reminder = currentMetaReminder()
            val userMessage = MessageEntity(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                role = "user",
                text = text,
                createdAt = now,
            )
            val assistant = MessageEntity(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                role = "assistant",
                text = "",
                createdAt = now + 1,
                // 建行时就写 WIP：中途被杀也看得出来「这条没生成完」，
                // 默认的 FINISHED 会让导出与历史都把半截回答当成完成品
                status = MessageStatus.WIP,
                // 记下本轮声明过搜索工具：归档的 search_enabled 字段靠它
                searchEnabled = prefs.search,
                // 元信息快照挂在回答行上；之后重放历史只认这一份，不按当前时间/地点重算
                metaReminder = reminder,
            )
            // 父 = 当前路径末端，两条新行串成链挂上去；父的 selectedChildId 由 appendBranch 指向新提问。
            // 当前树带切根覆盖：路径是**一条链**（多根会话也只有一条，按当前根算，见 MessageTree.visiblePath；
            // 界面上切过根就以那个根为起点续写），历史只从这里取，
            // 绝不直接读整张表——那会把另一条根上的对话也发给模型。
            // 计划是纯函数（见 ChatUnits.planSend），父子关系与上下文都在那里定死，单测直接断言。
            // 直接把树交给计划，不把一条筛过的路径再当整张表重推（重推只看 selectedChildId，
            // 与切根兜底 / 当前显示的版本可能不一致）。
            val previousRootOverride = _rootOverride.value
            val tree = repo.messageTree(sessionId).withRoot(previousRootOverride)
            val plan = if (editOf == null) {
                planSend(tree, userMessage, assistant)
            } else {
                // 修改提问＝建立分支：新提问挂在**被改那条的父节点**
                // 底下，成为它的兄弟；被改的是当前根的第一条提问时父节点为 null，新提问成为新的根，
                // 旧根整棵保留（见 planEdit）。
                planEdit(tree, editOf, userMessage, assistant) ?: throw NothingToSend()
            }
            val editNewRoot = editOf != null && plan.parentId == null
            // 改最早那条提问会新增一个根：先清掉内存里的切根覆盖，让界面按默认规则（规则 R）
            // 落到刚写入的新根；否则用户之前切到旧根的覆盖还生效，会停在旧根上。
            if (editNewRoot) _rootOverride.value = null
            // 回滚参数必须在 appendBranch 之前、用追加前读到的 tree 算：父节点旧选中与切根覆盖
            // 都只在这一刻还看得到（追加后 selectedChildId 已指向新行）。
            val rollback = PendingRollback(
                branch = planBranchRollback(sessionId, tree, plan, createdSession),
                sessionEpoch = run.sessionEpoch,
                runSeq = run.runSeq,
                restoreDraft = restoreDraft,
                restoreAttachments = restoreAttachments,
                editNewRoot = editNewRoot,
                previousRootOverride = previousRootOverride,
            )
            run.rollback = rollback
            // 点击即占位：新回答行挂进分支之前就把三点占位写进 _live（思考开 / 关一律如此），
            // 请求还没发出就先有东西可画（普通发送与编辑提问同路）。
            _live.value = pendingLiveStream(assistant.id)
            repo.appendBranch(plan.parentId, plan.newMessages)
            if (pending.isNotEmpty()) {
                // 附件行与用户消息同一个事务语义顺序写入：先有消息 id 才有 messageId 可挂
                repo.addAttachments(
                    pending.map { item ->
                        AttachmentEntity(
                            id = UUID.randomUUID().toString(),
                            sessionId = sessionId,
                            messageId = userMessage.id,
                            fileName = item.fileName,
                            fileSize = item.fileSize,
                            isImage = item.isImage,
                            mimeType = item.mimeType,
                            insertedAt = now,
                            localPath = item.localPath,
                        )
                    },
                )
                // 已经发出去的附件从待发区清空；本地副本留着（历史缩略图与补传都要用）。
                // 按 localId 移除而不是按对象相等：等待期间状态可能被重试改过，用对象比较会漏删
                val sentIds = pending.map { it.localId }.toSet()
                _attachments.value = _attachments.value.filterNot { it.localId in sentIds }
            }
            // 本轮请求的历史由库里已有回答的快照重放；当前提问用刚算好、已随回答行落库的这份快照。
            ReplyPlan(
                assistantId = assistant.id,
                history = historyOf(sessionId, plan.history, currentReminder = reminder),
                model = prefs.model,
                pending = true,
                rollback = rollback,
            )
        }
    }

    /**
     * 重新生成：同一个提问下**再挂一条兄弟回答**，老回答一个字都不动。
     *
     * 与 send 的差别只有「不新增提问」，所以复用 launchReply：收尾逻辑（落盘、状态判定）
     * 只有一份，两处各写一遍迟早改不齐。
     *
     * 上游语义（开源 chat-demo `store.ts` 的 `regenerateReply`）：
     *  - 老回答留在库里，切回去还能看到；连点 n 次就是这个提问下 n+1 条回答；
     *  - 新回答自动成为当前（父的 `selectedChildId` 指向它）；
     *  - 失败 / 被中断的回答同样占一个版本位，**不删**（官方连点 17 次就有 17 条，16 条 TIMEOUT）；
     *  - 流式进行中再点会被上面的 _busy 挡住，不会产生第二条流。
     *
     * 起流前不再清空旧行：`appendBranch` 写的是新 id 的一行，流式收尾按 `assistant.id` 更新自己那一行，
     * 与老版本互不相干。
     *
     * 页脚刷新按钮单击直接重新生成：请求历史 = 当前路径截到该回答的提问为止（本轮提问原样重发，
     * 不追加任何风格指令）；是否声明搜索工具照当前智能搜索芯片、思考开关照当前设置。
     * 新回答行的 `searchEnabled` 记录本轮实际是否带 tools。
     *
     * [targetId] 是用户点的那条回答的消息 id：重发**那一条**，新回答作为它的兄弟挂在同一个提问下，
     * 旧回答和它后面的轮次原样留在另一条分支里。传 null（页脚默认路径）时取当前分支最后一条回答。
     */
    fun regenerate(targetId: String? = null) {
        if (_busy.value) return
        // searchOverride 留空：本轮 tools 声明照当前搜索芯片。
        launchReply { run ->
            val sessionId = _currentId.value ?: throw NothingToSend()
            // 老线性会话先补链：否则新回答挂上去之后旧回答会和新回答一起画出来
            repo.normalizeTree(sessionId)

            // 重新生成的新版本用**当前**元信息快照（日期/地点/语言以这次点击时为准），独立落库；
            // 旧版本各留各的快照，切回旧版本时请求体按旧版本自己的快照重放。
            val reminder = currentMetaReminder()
            val assistant = MessageEntity(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                role = "assistant",
                text = "",
                createdAt = System.currentTimeMillis(),
                status = MessageStatus.WIP,
                // 新行记录本轮实际是否带搜索工具（照当前芯片），归档里才看得出来。
                searchEnabled = prefs.search,
                metaReminder = reminder,
            )
            // 目标 = 点的那条回答（targetId）；页脚默认路径不带 id，取当前分支上最后一条回答。
            // 目标不在当前可见路径上（看不见的分支、另一条根）或不是助手消息时返回 null，静默结束。
            // 上下文只走当前这条路径（多根会话不会把另一条根带进来），截到该回答的提问为止。
            val tree = repo.messageTree(sessionId).withRoot(_rootOverride.value)
            val plan = planRegenerate(tree, assistant, targetId) ?: throw NothingToSend()
            // 回滚参数在 appendBranch 之前用追加前的 tree 算：父提问的旧 selectedChildId（用户点之前
            // 选中的那个版本）只在这一刻还在，追加后就被改成新版本了。
            val rollback = PendingRollback(
                branch = planBranchRollback(sessionId, tree, plan, createdSession = false),
                sessionEpoch = run.sessionEpoch,
                runSeq = run.runSeq,
            )
            run.rollback = rollback
            // 点击即占位：统一三个脉冲点（思考开关不影响占位形态）。
            _live.value = pendingLiveStream(assistant.id)
            repo.appendBranch(plan.parentId, plan.newMessages)
            // 历史轮次按各自回答行的快照重放；本轮提问前用新版本的快照（首轮或与上次不同才插）。
            // 本轮提问原样重发，不加任何风格指令。
            ReplyPlan(
                assistantId = assistant.id,
                history = historyOf(sessionId, plan.history, currentReminder = reminder),
                model = prefs.model,
                pending = true,
                rollback = rollback,
            )
        }
    }

    /**
     * 继续生成：把一条**被停止 / 被截断**的回答当 assistant 前缀，让模型接着写。
     *
     * 接口口径：消息列表以这条未完成的 `assistant` 消息结尾，**服务端只回新增的部分**，
     * 客户端把它接在同一条消息后面即可。Chat Completions beta 用最后一条 assistant 的
     * `prefix: true` 强制从半截处续写；Anthropic Messages 没有该字段，只靠「以未完成 assistant 结尾」。
     * 所以 flash 走 Chat beta（带图片/文档附件时把附件映射成 Chat 的 `file` 块，仍返回精确新增，
     * 用 [appendContinuation] 原样拼接），v4-pro 回退 Anthropic 旧路径（保留 [joinContinuation] 的补空格规则）。
     * 界面上是同一行继续长，所以这里：
     *  - 不新建消息行、不挂新版本——写回 [ContinuePlan.target] 那一行；
     *  - 正文接在已有正文后面，思考接在同一个思考分组的最后一段后面（旧的分步点一个不丢）；
     *  - 思考用时沿用首轮那份（这一组思考的用时已经记过，不拿续写这一轮重算）；
     *  - 这一轮**不声明联网工具**（`searchOverride = false`），理由是「不再搜」：续写只是接着写半句话，
     *    半句话中间再插一轮搜索没有意义。**不是因为会被服务端拒绝**——实测带多条引用来源、
     *    上下文里还留着上一轮搜索记录的回答，照样续写成功。
     *    所以「用过联网搜索的回答会被拒续」这条经验在本服务端不成立，别再拿它做设计前提；
     *    真要放开 tools，缺的只是「续写轮为什么需要再搜一次」这个产品理由。
     *  - 这一轮**关掉思考**：Anthropic 协议族里「带思考 + assistant 前缀」是互斥的
     *    （公开文档：you can't pre-fill responses when thinking is enabled），继续生成的
     *    示例也没带 thinking。失败时其余路径照旧：错误行 + 状态 FAILED，界面上看得见。
     *  - 收尾时如果**一个字都没回来**（服务端照样 `end_turn`），不拼空内容、状态还原成续写前那个，
     *    并弹一句提示「这条消息无法继续生成」——见 [continueGainedNothing] 与 [persistFinal]。
     */
    fun continueGenerating(messageId: String) {
        if (_busy.value) return
        launchReply(searchOverride = false, thinkingOverride = false) { _ ->
            val sessionId = _currentId.value ?: throw NothingToSend()
            // 与重新生成同一套前置：先让老线性数据成链，路径才读得出来
            repo.normalizeTree(sessionId)
            val plan = planContinue(repo.currentPath(sessionId, _rootOverride.value), messageId)
                ?: throw NothingToSend()
            val target = plan.target
            // 旧思考的边界按库里的那份还原；还原不出来（老数据）就整串当一段——
            // 关键是**一个字都不能丢**，落盘时整串必须仍是 旧 + 新。
            val stored = decodeThinkingParts(target.thinkingParts, target.thinking)
            val baseParts = stored?.parts
                ?: listOf(target.thinking).filter { it.isNotEmpty() }
            // 状态先回 WIP：续写这一轮也是「正在生成」，中途被杀同样看得出来没写完
            repo.updateMessageStatus(target.id, MessageStatus.WIP, null, null)
            val history = continueHistory(sessionId, plan)
            val model = prefs.model
            // 路径在这里一次选定：flash（带不带附件都一样）→ Chat Completions beta + prefix:true，
            // 历史 user 附件映射为 Chat 的 file 块；v4-pro 回退 Anthropic Messages 旧路径，拼接规则也随之不同。
            val viaChat = shouldContinueViaChat(model, history)
            // 调试时可看 logcat：只打路径、模型、角色序列与元信息（不含用户正文与 Key）
            Log.d(
                TAG,
                "继续生成：路径=${if (viaChat) "ChatCompletionsBeta" else "AnthropicMessages"}；" +
                    "model=$model；messages=${history.map { it.role }}；元信息=${metaLog(history)}",
            )
            ReplyPlan(
                assistantId = target.id,
                history = history,
                model = model,
                continueViaChat = viaChat,
                baseText = target.text,
                baseParts = baseParts,
                baseBlocks = stored?.blocks,
                seconds = target.thinkingSeconds,
                // 什么都没新增时要还原这条消息原来的状态与结束原因（见 persistFinal）
                resumeFrom = target,
            )
        }
    }

    /**
     * 续写要发的上下文：前面几轮照旧（[historyOf] 的过滤、附件还原与快照重放），
     * **最后一位是被续写的那条半截回答本身**——不带它，服务端就当成一次全新提问。
     *
     * 续写**沿用被续写回答原有的元信息快照**（不新建快照、不按当前时间重算）：
     * 把 `plan.target.metaReminder` 作为本轮提问的当前快照传进去，与生成这条回答时的请求一致。
     * 老回答没有快照时本轮提问前也不放 reminder。
     *
     * 这里不做 `contextMessages` 的状态过滤：那条规则会把「没正常结束」的助手消息剔掉，
     * 而续写要的正好就是那条。
     */
    private suspend fun continueHistory(sessionId: String, plan: ContinuePlan): List<ChatMessage> {
        val rows = historyOf(sessionId, plan.prior, currentReminder = plan.target.metaReminder).toMutableList()
        val target = plan.target
        rows += ChatMessage(
            role = target.role,
            content = target.text,
            files = repo.attachmentsOf(sessionId)
                .filter { it.messageId == target.id }
                .mapNotNull { fileBlockOf(it) },
        )
        return rows
    }

    /**
     * 起一次回复。[prepare] 负责建会话/建消息，并返回（助手消息 ID、回传历史、续写时要接的旧内容）。
     *
     * [searchOverride] 非空时本次请求的 tools 声明按它来（false = 不带搜索工具，
     * 用于「继续生成」）；null = 照用户当前的搜索芯片。
     *
     * [thinkingOverride] 同理，管本轮是否开启思考（继续生成必须关，见 [continueGenerating]）。
     *
     * 收尾统一放在 finally：正常结束、服务端报错、用户停止、被系统取消，
     * 四种情况都要把已收到的内容落盘，否则界面显示过的内容重开就少一截。
     *
     * 唯一的例外是**占位期就被取消**（[shouldRollbackPendingPlaceholder]）：本轮还没收到任何
     * 思考 / 正文 / 工具内容，用户停止或切会话时不再把占位落成 STOPPED 空版本，而是在
     * NonCancellable 里回滚本轮 appendBranch（删本轮新行、恢复父节点选中、必要时删空会话）。
     * 准备阶段就被取消 / 失败（[state] 仍为 null）时同样按 [ReplyRun.rollback] 回滚已挂的行。
     *
     * 界面上的占位与流式内容都在 `_live` 里：点击时由 send / regenerate 在 appendBranch 之前写入，
     * 这里把 [ReplyPlan.pending] 交给 pumpLive，由它在第一份内容写入时清掉；
     * finally / stop / cancelStream 清 `_live` 时占位一并消失。
     */
    private fun launchReply(
        searchOverride: Boolean? = null,
        thinkingOverride: Boolean? = null,
        prepare: suspend (ReplyRun) -> ReplyPlan,
    ) {
        _busy.value = true
        val owner = Any()
        streamOwner = owner
        val run = ReplyRun(sessionEpoch, ++runSeq)
        val previous = lastRunJob
        val job = viewModelScope.launch {
            var state: StreamState? = null
            try {
                // 上一轮被停止 / 切走后的收尾（落盘或占位回滚）先做完再读树：
                // 用户点停止后马上再发下一条时，新的一轮既不能把旧占位行当成历史，
                // 也不能把新提问挂在一条马上要被回滚删掉的占位回答下面。
                previous?.join()
                val plan = prepare(run)
                val current = StreamState(
                    assistantId = plan.assistantId,
                    baseText = plan.baseText,
                    baseParts = plan.baseParts,
                    baseBlocks = plan.baseBlocks,
                    seedSeconds = plan.seconds,
                    resumeFrom = plan.resumeFrom,
                    exactContinuation = plan.continueViaChat,
                    pending = plan.pending,
                    rollback = plan.rollback,
                )
                state = current
                stream = current
                collectInto(current, plan, searchOverride, thinkingOverride)
            } catch (e: CancellationException) {
                // 取消也要走 finally 收尾，但绝不能把取消异常吞掉
                throw e
            } catch (_: NothingToSend) {
                // 没有可重发的消息：静默结束，库里什么都不用改
            } catch (e: Throwable) {
                // 准备阶段（写库等）就失败：留一条失败记录，界面上才有话可说，
                // 否则会留下一个永远「生成中」的空气泡
                state?.let { it.error = "本地保存失败：${e.javaClass.simpleName}" }
            } finally {
                val current = state
                // 取消之后普通挂起调用会立刻再抛取消，落盘 / 回滚必须放在 NonCancellable 里
                withContext(NonCancellable) {
                    when {
                        current != null && shouldRollbackPendingPlaceholder(current) -> {
                            current.rollback?.let { rollbackPending(it) }
                        }
                        current != null -> persistFinal(current)
                        // 准备阶段就被取消或失败：可能已经建了空会话、挂了一半行，
                        // 按本轮记下的回滚信息撤掉（没记过就什么都不做；NothingToSend 走这里也是空）
                        else -> run.rollback?.let { rollbackPending(it) }
                    }
                }
                // 只有「当前这条」才动界面状态：切会话后马上发下一条时，
                // 旧流的收尾不能把新流的 live（含占位）/ busy 清掉
                if (streamOwner === owner) {
                    streamOwner = null
                    stream = null
                    _live.value = null
                    _busy.value = false
                }
            }
        }
        streamJob = job
        lastRunJob = job
    }

    /**
     * 占位期取消的收尾：先在一个事务里把本轮挂上去的行 / 附件删掉、恢复父节点旧选中
     * （[ChatRepository.rollbackAppendedBranch]），再按会话代次决定要不要还原界面状态。
     *
     * 代次变了（取消后已切会话 / 新建 / 删除当前会话）时库内残留照删，但不恢复会话级状态：
     * 旧会话的切根覆盖、当前会话指针都不许写回新界面。同一轮内的恢复顺序：
     *  - 修改提问新增的根：恢复之前的切根覆盖，界面回到取消前那条根；
     *  - 普通发送新建的空会话已删：把当前会话指针放回「新对话」；
     *  - 待发附件与草稿还回输入条（跨会话共享的输入内容，不因切会话丢失；
     *    若用户已经又发了下一条，则不抢输入框，见 [runSeq]）。
     */
    private suspend fun rollbackPending(rollback: PendingRollback) {
        if (rollback.branch.sessionId.isNotEmpty()) {
            repo.rollbackAppendedBranch(rollback.branch)
        }
        // 会话级状态只在没换过会话上下文时还原：切走 / 新建 / 删当前会话后不能把旧会话的
        // 切根覆盖或当前会话指针写回新界面。
        if (rollback.sessionEpoch == sessionEpoch) {
            if (rollback.editNewRoot) _rootOverride.value = rollback.previousRootOverride
            if (rollback.branch.deleteSessionIfEmpty && _currentId.value == rollback.branch.sessionId) {
                _currentId.value = null
            }
        }
        // 用户已经紧接着发了下一条（新任务在等这一轮收尾完成）：不要再往输入框塞旧草稿 / 附件
        if (rollback.runSeq != runSeq) return
        // 草稿与待发附件是跨会话共享的输入条状态，按「内容不丢」还回去：
        // 即使取消是因为切会话，打过的字与选过的附件也回到输入条；界面只在输入框为空时回填。
        if (rollback.restoreAttachments.isNotEmpty()) {
            val present = _attachments.value.map { it.localId }.toSet()
            val back = rollback.restoreAttachments.filterNot { it.localId in present }
            if (back.isNotEmpty()) _attachments.value = back + _attachments.value
        }
        rollback.restoreDraft?.let { _restoredDraft.value = it }
    }

    /**
     * 收事件、累积、节流落盘；正文与思考不做客户端按字限速。
     * 模拟模式与真实流只在「事件从哪来」这一点不同，后面的累积、节流与界面发布完全共用。
     *
     * 显示节奏跟服务端推送走：每收到一段正文就追加进 [StreamState.text]，[pumpLive] 下一拍
     * 把**已收到的全文**写进 `_live`（不设每帧字数上限，也不再按 2–3 字/帧排队）。
     * 服务端一次推一大段，屏上就一次显示一大段；服务端分簇推，屏上就跟着分簇出现。
     */
    private suspend fun collectInto(
        state: StreamState,
        plan: ReplyPlan,
        searchOverride: Boolean? = null,
        thinkingOverride: Boolean? = null,
    ) =
        coroutineScope {
        val history = plan.history
        val pending = plan.pending
        val events: Flow<StreamEvent> = if (USE_MOCK_STREAM) {
            MockStream.events()
        } else if (plan.continueViaChat) {
            // 续写专用路径：Chat Completions beta + prefix:true。模型用准备阶段选定的那个；
            // 系统提示词照旧现读（下一句生效），安全审核按当前设置带 high 或整项省略。
            ApiClient.continueChat(
                messages = history,
                apiKey = prefs.apiKey,
                model = plan.model,
                system = systemForRequest(),
                safetyCheck = !prefs.disableSafetyCheck,
            )
        } else {
            ApiClient.stream(
                messages = history,
                apiKey = prefs.apiKey,
                // 模型在准备阶段已选定（见 ReplyPlan.model），避免准备与发送两次读 Prefs 不一致
                model = plan.model,
                thinking = thinkingOverride ?: prefs.thinking,
                // 系统提示词与人格提示词同样现读：用户改完下一句就生效。
                // 清空系统提示词只是不发他填的那段；隐藏的系统使用说明始终附带（见 systemForRequest）。
                system = systemForRequest(),
                // 安全审核默认照官方带 high；用户关掉时才省去整个字段
                safetyCheck = !prefs.disableSafetyCheck,
                // 智能搜索芯片：打开才声明 deepseek_web_search / deepseek_read_url。
                // [searchOverride] 只给「继续生成」等特定路径单独覆盖；重新生成不覆盖，照当前芯片。
                search = searchOverride ?: prefs.search,
            )
        }

        var lastFlush = 0L
        // 界面刷新单独一条协程：每拍检查思考/正文/工具有没有变化，有变化就把**已收到的全部内容**写进 _live。
        // 不再按字数放行——客户端放行只会比服务端更慢；显示节奏完全由事件到达决定。
        val emitter = launch { pumpLive(state, pendingReply = pending) }
        try {
            events.collect { event ->
                when (event) {
                    // 思考增量带块序号：同一块并进同一段，不同块就是不同的「一步」。
                    // 续写时块号整体后移（state.blockAt 的固定偏移）：服务端每轮从 0 数起，不偏移会并进旧段。
                    is StreamEvent.Thinking ->
                        state.thinking.accept(state.blockAt(event.block), event.text)
                    is StreamEvent.Text -> {
                        // 思考用时 = 从发起到第一个正文增量的时长，只算一次
                        if (state.seconds == null) {
                            state.seconds = ((System.currentTimeMillis() - state.startedAt) / 1000)
                                .toInt().coerceAtLeast(1)
                        }
                        // 朗读的"正文开始渲染"信号：只在这一轮第一个正文增量时发一次，
                        // 朗读侧自己决定怎么分段送 TTS，这里只负责"该开始了"。
                        if (state.text.isEmpty()) _speechStart.tryEmit(state.assistantId)
                        state.text.append(event.text)
                    }
                    // 工具块：累积成归档片段（搜索词 / 命中结果 / 阅读记录），界面与 searchJson 都从它来。
                    // 块号同样整体后移：它和思考段共用一套 content_block 序号，界面上按序交错。
                    is StreamEvent.Tool -> {
                        state.tools.accept(event.block, state.blockAt(event.index))
                        state.toolsVersion++
                    }
                    // 结构化引用：服务端在 text 块末尾下发 citations_delta，按当前来源表折成
                    // 正文里的 `[citation:N]`，位置即块末；渲染、复制去标记、落库、续写沿用既有链路。
                    // 来源表里找不到对应地址就跳过（不编号、不画）。
                    is StreamEvent.Citation -> state.acceptCitation(event.url)
                    is StreamEvent.Finished -> {
                        state.finished = true
                        // 结束原因要留住：只记「收到过 message_stop」分不清正常说完与被截断
                        state.stopReason = event.stopReason
                        // 服务端没给用量时保持 null，界面和库里都不补 0
                        state.usage = event.usage
                    }
                    is StreamEvent.Failed -> state.error =
                        streamErrorText(event.kind, event.status, event.message)
                }

                val now = System.currentTimeMillis()
                if (now - lastFlush > 500L) {
                    lastFlush = now
                    // 中途只写正文/思考，不写状态：状态在收尾时一次定稿，避免半路把 WIP 改成别的。
                    // 写的是**已收到的全文**：进程被杀后重开要看到完整回答。
                    // 分段边界跟着一起落：这样中途断流（进程被杀、切走）的消息也保得住思考分段，
                    // 不必等收尾——收尾那条路径在崩溃时根本走不到。
                    repo.updateMessage(
                        state.assistantId,
                        // 写完整正文（续写前那段 + 本轮新增）：只写新增会把前半截覆盖掉。
                        // storedBody 再挡一道：新增的只有空白时不往库里补空白（见它的说明）。
                        state.storedBody(),
                        state.thinking.whole,
                        state.seconds,
                        null,
                        state.thinking.storedParts,
                    )
                    // 搜索记录同步中途落盘：这一刻断流，重新打开会话仍能看到搜过什么
                    state.tools.searchJson()?.let {
                        repo.updateMessageStructured(state.assistantId, null, it)
                    }
                }
            }
        } finally {
            // 正常结束：等最后一拍把已收到的内容写进 _live，再让 finally 落盘、清 live。
            // 被取消（用户点停止/切会话）时这里立刻返回，不陪跑。
            if (!state.stopped && state.error == null) emitter.join() else emitter.cancel()
        }
    }

    /**
     * 把已收到的思考 / 正文 / 工具写进 _live：正文不设上限，收到多少显示多少。
     *
     * 每拍（[FRAME_MS]）检查一次变化；有变化就写一次 `_live`：
     *  - 正文 = `baseText + 已收到的全部新增正文`（续写时接在半截回答后面；边界空格见 [joinContinuation]）；
     *  - 思考同样写已收到的整串与分段，不额外排队；
     *  - 没有变化就不写，朗读也只在正文字数变长时推一次（跟屏幕显示的是同一份全文）。
     * 所以服务端一次推完一整段，下一拍屏上就是整段；首份正文到达时占位直接换成整段正文，
     * 不再按 2 字/帧慢慢起头。首字前的等待来自事件到达本身，客户端不再额外加延迟。
     *
     * 占位（[pendingReply] 为 true，来自点击时写入的 [ReplyPlan.pending]）：
     * 第一拍若还没有任何思考 / 正文 / 工具内容，就把占位原样留在 [LiveStream.pending] 里；
     * 第一份内容出现的那次写入把占位清成 false 并同时带上内容——同一拍切换，不经过空白。
     * 占位形态统一是三个脉冲点，与思考开关无关；思考开时「正在思考」仍要等首段思考正文到达
     * （think 非空后由 chat units 产出 Think，本函数只负责清占位）。
     */
    private suspend fun pumpLive(state: StreamState, pendingReply: Boolean = false) {
        var lastThink = -1
        var lastText = -1
        var lastTools = -1
        var lastSpoken = 0
        var currentPending = pendingReply
        while (true) {
            if (state.thinking.length != lastThink ||
                state.text.length != lastText ||
                state.toolsVersion != lastTools
            ) {
                lastThink = state.thinking.length
                lastText = state.text.length
                lastTools = state.toolsVersion
                currentPending = pendingAfterFrame(
                    pending = currentPending,
                    thinkingLength = state.thinking.length,
                    textLength = state.text.length,
                    toolsVersion = state.toolsVersion,
                )
                _live.value = LiveStream(
                    messageId = state.assistantId,
                    thinking = state.thinking.whole,
                    // 分段跟着实时流一起下去：界面靠它一段画一个点（整串仍是落盘/上下文用的那份）
                    thinkingSegments = state.thinking.parts,
                    // 段对应的块号：界面靠它与工具行的块号比大小，按块序交错排列
                    thinkingBlocks = state.thinking.blockIndexes,
                    // 续写时要把已有正文接在前面：屏幕上这条消息是从半句话接着往下长的
                    // （拼接规则与落库同源：Chat 续写原样拼，旧路径补空格）
                    text = liveReplyText(state.baseText, state.text, state.exactContinuation),
                    search = state.tools.summary(),
                    pending = currentPending,
                )
            }
            // 朗读跟随屏幕上的正文（已收到的全文）：TtsReader 自己判开关（默认关）并按句切分，
            // 正文没变长时它是空转。
            if (state.text.length != lastSpoken) {
                lastSpoken = state.text.length
                TtsReader.publishBody(
                    getApplication(),
                    state.assistantId,
                    liveReplyText(state.baseText, state.text, state.exactContinuation),
                )
            }
            // 服务端已发 message_stop，且最后一次变化已在本拍写进 _live：这条协程的活干完了
            if (state.finished) return
            delay(FRAME_MS)
        }
    }

    /**
     * 这一轮请求要带上的 system。
     *
     * 三种状态必须走三条路，不能合并：
     *  - 用户在设置里填了 → 用他的（[Prefs.systemPrompt] 非空）；
     *  - 从没设置过 → 上游那句（新 Prefs 已经直接返回它，这里是给「旧 Prefs 返回空串」兜底：
     *    键不存在＝没设置过，键存在且为空＝用户主动清空，两者在存储层本来就分得开）；
     *  - 用户把输入框清空 → 他填的那段不发，但末尾那段隐藏的系统使用说明照样发（见 [SettingsPrompts.compose]）。
     *
     * system 里**只有恒定文本**：日期、星期、地点、平台、搜索开关都不进来——它们每轮都可能变，
     * 塞进 system 就等于把提示词缓存的最长前缀打断。当前元信息由 latest_reminder 消息承载，
     * 按每条回答的快照随提问走（见 [replayRequestMessages]）；「如何使用元信息」的说明恒定留在 system 末尾。
     */
    private fun systemForRequest(): String? =
        SettingsPrompts.compose(
            systemPrompt = resolvedSystemPrompt(),
            personaPrompt = prefs.personaPrompt,
            languageKey = prefs.language.key,
        ).ifBlank { null }

    /** 用户填的（或官方默认的）系统提示词主体；空串＝用户明确清空过。 */
    private fun resolvedSystemPrompt(): String {
        val stored = prefs.systemPrompt.trim()
        return when {
            stored.isNotEmpty() -> stored
            promptKeyExists() -> "" // 用户清空过：就是不发
            else -> SettingsPrompts.OFFICIAL_SYSTEM_PROMPT
        }
    }

    /** 存储里有没有 systemPrompt 这个键（区分「没设置过」与「清空成空串」）。 */
    private fun promptKeyExists(): Boolean = getApplication<Application>()
        .getSharedPreferences("chatdemo", android.content.Context.MODE_PRIVATE)
        .contains("systemPrompt")

    /**
     * 这一轮回答的元信息快照：`日期,星期,地点,App,语言`（[LatestReminder]）。
     *
     * 每次现读 Prefs 与设备时区，不缓存：用户改了位置或语言、过了零点或换了时区，
     * 下一句就按新的来。地点用 [Prefs.locationLabel]（市 → 省 → 国家，没设置就是空串，
     * 保留逗号槽位）；日期不带时刻（服务端只认 `YYYY-MM-DD`）。
     * 只有发送（含编辑提问）与重新生成会调用它：算出的快照写进新回答行，并在本轮提问前
     * 按「首轮或与上次不同才发」的规则使用；继续生成沿用原回答的快照，不调用这里。
     */
    private fun currentMetaReminder(): String {
        val line = LatestReminder.text(
            now = Instant.now(),
            zone = ZoneId.systemDefault(),
            languageKey = prefs.language.key,
            locationLabel = prefs.locationLabel,
        )
        // 调试时可看 logcat：这里打出来的只有元信息（日期／星期／地点／平台／语言），用户正文一个字不打
        Log.d(TAG, "元信息快照：$line")
        return line
    }

    /**
     * 收尾落盘：正文 + 状态 + 结束原因 +（拿到才写的）用量。
     *
     * 状态不能再由「有没有收到 message_stop」单独决定：被服务端按输出上限截断的回复同样会收到
     * message_stop，只是 stop_reason 是 max_tokens。判定表在 ReplyOutcome.kt 里，是可单测的纯函数。
     *
     * 为什么不用 updateMessageContent 一把梭：它的参数默认值会把「什么都没拿到」写成 FINISHED，
     * 也会把用量写成 null 覆盖掉已经落盘的值；这里分开写，拿不到就一个字节都不动。
     */
    private suspend fun persistFinal(state: StreamState) {
        // 工具片段先定稿，再落库：仍在 WIP（正在搜索 / 正在浏览网页）的片段在这里落成终态。
        // 这是唯一知道「这一轮被中断」的地方——三种收尾（stop 点停止、cancelStream 切会话、报错/正常结束）
        // 都汇到这里，而收尾之后没有任何人会再回来改这条消息。漏了它，WIP 会原样写进库，
        // 重开会话那一行就永远停在「正在…」（搜索那条的问题即出自此）。
        val searchJson = state.tools.finalizeForStore()
        // 续写一个字都没回来：服务端照样正常结束（end_turn），界面上不能什么都不变。
        // 判定是纯函数（ChatUnits.kt 的 continueGainedNothing，有单测），这里只按它的结论分两条路走：
        //  - 正文：不把那几个空白/换行拼进去，库里保持续写前那一份；
        //  - 状态：还原成续写前那个（STOPPED / INCOMPLETE），「继续生成」按钮仍在，还能再点一次。
        val resume = state.resumeFrom
        val gainedNothing = resume != null && continueGainedNothing(
            added = state.text.toString(),
            finished = state.finished,
            hasError = state.error != null,
            stopped = state.stopped,
        )
        val status = if (gainedNothing) {
            resume!!.status
        } else {
            statusOfReply(
                stopReason = state.stopReason,
                sawMessageStop = state.finished,
                stopped = state.stopped,
                hasError = state.error != null,
            )
        }
        repo.updateMessage(
            state.assistantId,
            // 续写：整条正文 = 已有部分 + 本轮新增，一次写全；什么都没新增时写回原样
            if (gainedNothing) resume!!.text else state.storedBody(),
            state.thinking.whole,
            state.seconds,
            state.error,
            // 收尾这次是用户真正会再打开的那份：分段边界在这里定稿，
            // 历史消息才能一段一个分步点、搜索行留在正确的两段之间。
            state.thinking.storedParts,
        )
        repo.updateMessageStatus(
            state.assistantId,
            status,
            state.error,
            // 结束原因同样还原：被输出上限截断的那条续不动时，别把 max_tokens 抹成 null
            if (gainedNothing) resume!!.stopReason else state.stopReason,
        )
        // 工具块不管这条回复是怎么结束的都要落库：停在与失败之前的搜索记录同样有意义。
        // 写的是上面定稿过的那份（没有 WIP），重开会话看到的是终态。
        // 本轮一个工具块都没有（继续生成本轮不声明工具）时**一个字节都不写**：
        // updateStructured 是整列覆盖，传 null 会把上一条回复留下的搜索/阅读记录擦掉。
        if (searchJson != null) {
            repo.updateMessageStructured(state.assistantId, null, searchJson)
        }

        // 朗读收尾：把没标点的最后半句读完。放在落盘之后，内容已经在库里有据可查。
        TtsReader.finishMessage(state.assistantId)

        // 「续写了但什么都没回来」必须说出来：否则界面上与点之前一模一样，用户只会以为按钮没反应。
        // 放在落盘之后：这时库里已经是「还原成续写前」的样子，再点一次立刻接得上。
        // 文案是上游那句（见 CONTINUE_EMPTY_HINT）。
        if (gainedNothing) {
            UiNotices.post(CONTINUE_EMPTY_HINT)
        }

        // 用量四项一起落：input 只是「未命中缓存的输入」，累计 token 还要加两项缓存用量。
        // 缓存两项拿不到就传 null（未知），不能补 0——补 0 会让导出把命中缓存的会话静默低估。
        val usage = state.usage
        if (usage != null && usage.inputTokens != null && usage.outputTokens != null) {
            repo.updateMessageUsage(
                state.assistantId,
                usage.inputTokens,
                usage.outputTokens,
                usage.cacheCreation,
                usage.cacheRead,
            )
        }
    }

    /**
     * 停止当前回复。
     * 先打标再取消：协程取消后 finally 只看得见状态，分不清是「用户停的」还是「系统回收的」。
     */
    fun stop() {
        TtsReader.stop()
        stream?.stopped = true
        streamOwner = null
        streamJob?.cancel()
        streamJob = null
        stream = null
        // 立刻放掉界面：点了停止就不该再显示「生成中」，占位（同在 _live）也一起消失；
        // 落盘交给被取消协程的 finally（它看到 owner 已清空，不会再动界面状态）
        _live.value = null
        _busy.value = false
    }

    /**
     * 设置页的「校验」：真的打一次网络请求（GET /models，不产生费用）。
     *
     * Key 先落盘再校验：失败后用户改完可以直接重试，不必先点一次保存。
     * 全程不打印 Key、不写日志，界面只回一句话。
     */
    fun verifyKey(raw: String) {
        val key = raw.trim()
        prefs.apiKey = key
        _verifyMessage.value = null
        if (key.isEmpty()) {
            _verifyMessage.value = "请先填入 API Key"
            return
        }
        if (_verifying.value) return

        _verifying.value = true
        viewModelScope.launch {
            try {
                ApiClient.verifyKey(key)
                _verifyMessage.value = "校验通过：Key 可用"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _verifyMessage.value = "校验失败：${verifyErrorText(e)}"
            } finally {
                _verifying.value = false
            }
        }
    }

    // ---------- 设置页：提示词与安全审核 ----------
    // 为什么放在这个 ViewModel：请求体在 collectInto 里读 Prefs，设置页也读写同一处。
    // 各存一份迟早对不上——改完没生效、或者重启后静默回到旧值。

    var personaPrompt: String
        get() = prefs.personaPrompt
        set(value) { prefs.personaPrompt = value }

    var systemPrompt: String
        get() = prefs.systemPrompt
        set(value) { prefs.systemPrompt = value }

    /** 界面语义是「安全审核开/关」；存储语义是「关掉没有」，取反只在这里做一次。 */
    var safetyCheckEnabled: Boolean
        get() = !prefs.disableSafetyCheck
        set(value) { prefs.disableSafetyCheck = !value }

    // ---------- 朗读（只做"什么时候开始"这一半，朗读实现不在本类） ----------

    /**
     * 「正文开始渲染」信号：一轮回复里第一个正文增量到达时发一次，携带这条助手消息的 id。
     *
     * **当前没有消费者**：朗读实现（net/TtsReader）走的是 [pumpLive] 里每帧的
     * `publishBody(已显示正文)`，它自己按"正文有没有变长"判据决定说不说话，不需要这条信号。
     * 保留它是因为设计要求"暴露正文开始渲染的信号"，别的消费者（字幕、
     * 强制朗读入口等）以后可以直接订阅；没有订阅者时 tryEmit 直接丢弃，不产生任何开销。
     */
    private val _speechStart = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val speechStart: SharedFlow<String> = _speechStart.asSharedFlow()

    /**
     * 自动朗读开关，默认关。事实来源是 Prefs 的 `ttsEnabled`（顶栏喇叭键写、TtsReader 也读它），
     * 这里只做只读转发，界面上要显示"朗读已开/关"时读这一处，别另找键。
     */
    val readAloudEnabled: Boolean
        get() = prefs.ttsEnabled

    /**
     * 顶栏喇叭的开关动作：写 Prefs 持久化；关掉的瞬间把正在播的朗读停掉。
     *
     * 为什么停止的动作放在 TtsReader 而不是这里：停止要碰播放器（pause+flush），
     * 那是播放器的内部状态，界面层只该说一声「关掉」。
     */
    fun setAutoReadEnabled(enabled: Boolean) {
        TtsReader.setAutoReadEnabled(getApplication(), enabled)
    }

    // ---------- 设置页：数据管理（导出 / 导入 / 删除） ----------
    // 必须用这里同一个 repo 实例：Room 的变更通知是按实例走的，另开一个 ChatRepository 写完库，
    // 聊天页那条会话流不会重发，界面就停在旧列表上（实测：从另一个实例清空后，侧边栏仍然
    // 列着已经删掉的 9 个会话）。所以设置页的数据操作全部走本类，不复用界面层自建实例。

    private val _settingsData = MutableStateFlow(SettingsData())
    val settingsData: StateFlow<SettingsData> = _settingsData.asStateFlow()

    /**
     * 归档目录：应用的外部私有目录（Android/data/<包名>/files），只用来存放导入进来的 zip 副本。
     *
     * 导出不再写这里：导出的 zip 直接落到手机公共「下载」目录，由系统分享面板带出去。
     * 导入时系统文件选择器选中的单个 zip 先复制到这里，导入成功后只保留这一份（旧 zip 清掉）。
     * 外部私有目录只有本应用可读写，卸载即清空；没有外部存储时退回内部目录。
     */
    val archiveDir: File
        get() = getApplication<Application>().getExternalFilesDir(null)
            ?: getApplication<Application>().filesDir

    /** 重新统计本地条数。界面上的数字就是这一刻的真实值，导入/删除后靠它证明数据真的变了。 */
    fun refreshDataCounts() {
        viewModelScope.launch {
            val sessions = repo.sessionsOnce()
            // 没有「全表消息数」的现成接口，逐个会话数一次；会话量在百级以内，够快
            val messages = sessions.sumOf { repo.messageCountOnce(it.id) }
            _settingsData.value = _settingsData.value.copy(
                sessionCount = sessions.size,
                messageCount = messages,
            )
        }
    }

    /**
     * 导出全部会话到手机公共「下载」目录，成功后立刻拉起系统分享面板。
     *
     * 文件名沿用网页版前缀 deepseek_data-，再补时分秒；同一秒里重复导出由下载目录的占用名探测
     * 依次追加 -2、-3，不依赖 MediaStore 的同名自动重命名。状态区只报条数与「已导出到手机下载目录」，
     * 不回显任何绝对路径。导出不写归档目录（那里只放导入副本）。
     */
    fun exportArchive() {
        if (_settingsData.value.busy) return
        val app = getApplication<Application>()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            app.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            _settingsData.value = _settingsData.value.copy(
                isError = true,
                status = "导出失败：未授予存储权限，无法写入手机「下载」目录",
            )
            return
        }
        _settingsData.value = _settingsData.value.copy(busy = true, status = null, isError = false)
        viewModelScope.launch {
            try {
                val stamp = ARCHIVE_STAMP.format(Date())
                val saved = withContext(Dispatchers.IO) {
                    saveExportToDownloads(app, stamp) { out -> repo.exportArchiveStream(out) }
                }
                refreshDataCounts()
                // 文案在 [exportSavedText]：条数 + 跳过 + 修复 + 落点说明，便于单测钉住
                val sizeText = formatSize(saved.result.byteCount)
                // 用户取消分享不算失败：startActivity 正常返回；只有面板拉不起来才提示
                val shareError = runCatching { shareExportedArchive(app, saved) }.exceptionOrNull()
                if (shareError != null) {
                    Log.w(TAG, "导出文件已保存，但系统分享面板没有打开", shareError)
                    _settingsData.value = _settingsData.value.copy(
                        busy = false,
                        isError = true,
                        status = exportShareFailedText(saved.result, sizeText, reasonOf(shareError)),
                    )
                } else {
                    _settingsData.value = _settingsData.value.copy(
                        busy = false,
                        isError = false,
                        status = exportSavedText(saved.result, sizeText),
                    )
                }
            } catch (e: Throwable) {
                _settingsData.value = _settingsData.value.copy(
                    busy = false,
                    isError = true,
                    status = "导出失败：${reasonOf(e)}",
                )
            }
        }
    }

    /**
     * 导入系统文件选择器选中的归档（覆盖本地数据）。
     *
     * 流程：读显示名 → 复制进归档目录（同名覆盖，先写临时文件再改名）→ 按现有 replaceAll 语义导入 →
     * 成功后才清理归档目录里其它旧 zip（只保留本次这一份）。复制或导入失败时只给错误状态：
     * 解析失败在写库前就停住，本地数据不会被改坏；复制阶段失败不留副本，解析/写库失败则删掉本次刚复制
     * 的那一个文件（其它旧 zip 保留）；旧 zip 清理只在成功后做。
     * 覆盖而不是追加：这是网页版的导入语义；混着写会出现同名会话两份、消息翻倍。
     */
    fun importArchiveFromUri(uri: Uri) {
        if (_settingsData.value.busy) return
        _settingsData.value = _settingsData.value.copy(
            busy = true,
            status = null,
            isError = false,
            // 0 / 0 先占位：解析要先把中央目录扫一遍才知道总数，界面这期间显示「正在导入…」
            importProgress = ImportProgress(),
        )
        val resolver = getApplication<Application>().contentResolver
        viewModelScope.launch {
            // 1) 复制进归档目录（只在复制这一步读选择器给的 Uri，之后导入只认副本文件）
            val file = try {
                withContext(Dispatchers.IO) {
                    val displayName = readArchiveDisplayName(resolver, uri)
                    val input = resolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
                    copyArchiveInto(input, archiveDir, archiveImportFileName(displayName))
                }
            } catch (e: Throwable) {
                _settingsData.value = _settingsData.value.copy(
                    busy = false,
                    isError = true,
                    importProgress = null,
                    status = "文件导入失败：${reasonOf(e)}",
                )
                return@launch
            }
            // 2) 导入副本；只有在导入成功后才清掉旧的 zip
            try {
                val result = withContext(Dispatchers.IO) {
                    repo.importArchive(file, replaceAll = true) { progress ->
                        // 回调在 IO 线程上：一次导入几百个会话，逐条刷界面会让重组跑几百次，
                        // 所以只在「百分比变了」或「走完了」时才写状态（最多 101 次）。
                        val current = _settingsData.value.importProgress
                        val changed = current == null ||
                            current.total != progress.total ||
                            current.percent != progress.percent ||
                            progress.finished
                        if (changed) {
                            _settingsData.value = _settingsData.value.copy(importProgress = progress)
                        }
                    }
                }
                withContext(Dispatchers.IO) {
                    runCatching { removeOtherArchiveZips(archiveDir, file) }
                        .onFailure { Log.w(TAG, "导入成功，但清理旧归档失败", it) }
                }
                // 换掉当前会话指针：导入前的会话已经不在库里，留着只会让下一句发进一个空会话
                _currentId.value = null
                refreshDataCounts()
                _settingsData.value = _settingsData.value.copy(
                    busy = false,
                    isError = false,
                    importProgress = null,
                    // 文案在 [importResultText]：条数 + 跳过片段 + 修复 + 孤儿 + 缺附件 + 未知类型
                    status = importResultText(result, file.name),
                )
            } catch (e: Throwable) {
                // 解析/写库失败：只删本次刚复制进归档目录的副本，旧 zip 与其他文件原样保留
                // （成功路径才清其它旧 zip；这里用 NonCancellable 保证即使协程被取消也把副本删掉）
                val discarded = withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { discardFailedImportCopy(file) }
                        .onFailure { Log.w(TAG, "导入失败，但清理本次副本时出错", it) }
                        .getOrDefault(false)
                }
                if (!discarded) Log.w(TAG, "导入失败后未能删掉本次副本：${file.name}")
                _settingsData.value = _settingsData.value.copy(
                    busy = false,
                    isError = true,
                    importProgress = null,
                    status = "文件导入失败：${reasonOf(e)}（${file.name}）",
                )
            }
        }
    }

    /** 读选择器给的显示名；提供方不给这一列时退回 Uri 末段，再不行由文件名清洗回落 import.zip。 */
    private fun readArchiveDisplayName(resolver: ContentResolver, uri: Uri): String? {
        var name: String? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0 && !cursor.isNull(index)) name = cursor.getString(index)
                }
            }
        }
        return name ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    /** 删除全部本地会话、消息与附件。二次确认在界面上做，这里只负责执行。 */
    fun deleteAllSessions() {
        if (_settingsData.value.busy) return
        _settingsData.value = _settingsData.value.copy(
            busy = true,
            deleting = true,
            status = null,
            isError = false,
        )
        viewModelScope.launch {
            try {
                // 先停流：删除时若还有一条回复在写库，收尾会把消息写回已清空的会话
                cancelStream()
                withContext(Dispatchers.IO) { repo.clearAll() }
                _currentId.value = null
                refreshDataCounts()
                _settingsData.value = _settingsData.value.copy(
                    busy = false,
                    deleting = false,
                    isError = false,
                    status = "删除成功",
                )
            } catch (e: Throwable) {
                _settingsData.value = _settingsData.value.copy(
                    busy = false,
                    deleting = false,
                    isError = true,
                    status = "删除失败，请重试：${reasonOf(e)}",
                )
            }
        }
    }

    /** 异常文案：有 message 就用它，空 message 退回类名，避免界面上只显示一个冒号。 */
    private fun reasonOf(e: Throwable): String =
        e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
        bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes 字节"
    }

    /**
     * 组装回传历史：只认**当前分支**、且截到本轮提问为止的那一段（[TurnPlan.history]），
     * 再按「能不能进上下文」过滤（[contextMessages]），最后交给 [replayRequestMessages] 重放成请求消息。
     *
     * 为什么必须是当前分支而不是整张消息表：重新生成之后同一个提问下挂着多条回答，
     * 整张表会把别的版本一起发给模型——模型会看见自己上一版的答案，回答跟着跑偏，
     * 服务端还会按整段重新计费。空正文与「没正常结束」的助手消息同样不进去，
     * 半截或被中断的回答留在上下文里会让下一轮跟着错下去。
     *
     * 带附件的用户消息要还原成内容块：官方把 file_id 放在 content 的块数组里，
     * 只回传文字会让服务端看不到上一轮的图片，用户会觉得「它忘了我发过图」。
     *
     * 元信息按每条回答行的 `metaReminder` 快照重放（[replayRequestMessages]）：
     * 首轮或与上一次发出的快照不同时，在该轮提问正前方放一条 `latest_reminder` 消息；
     * 用户与回答的正文保持原文，不带任何前缀。本轮提问前的当前快照由 [currentReminder] 给出
     * （发送/编辑提问＝本轮新回答的快照，重新生成＝新版本的快照，继续生成＝被续写回答原有的快照）。
     * 历史只由库里的快照与当前路径决定：切版本、切会话、重启 App 都重放出同一份消息，不重算旧行。
     */
    private suspend fun historyOf(
        sessionId: String,
        rows: List<MessageEntity>,
        currentReminder: String?,
    ): List<ChatMessage> {
        val byMessage = repo.attachmentsOf(sessionId).groupBy { it.messageId }
        // 文件块解析要读本地文件（挂起），先在协程里按消息算好；重放纯函数只查表。
        val filesByMessage: Map<String, List<FileBlockParam>> = byMessage.mapValues { (_, items) ->
            items.mapNotNull { fileBlockOf(it) }
        }
        return replayRequestMessages(
            rows = rows,
            attachedIds = byMessage.keys,
            currentSnapshot = currentReminder,
            filesOf = { message -> filesByMessage[message.id].orEmpty() },
        )
    }

    private companion object {
        /** logcat 标签：元信息快照与切版本/切根日志都打在它下面（见 currentMetaReminder）。 */
        const val TAG = "ChatViewModel"

        /** 归档文件名里的时间戳；只在导出时用一次，不跨线程共享。 */
        val ARCHIVE_STAMP = SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US)
    }
}

/** 从系统文件管理器读出来的一份文件。 */
internal data class PickedFile(
    val fileName: String,
    val size: Long,
    val mimeType: String,
    val isImage: Boolean,
    val bytes: ByteArray,
)

/** 读出来的字节数明显超过声明大小：不能整块塞进内存。 */
internal class AttachmentTooLarge(message: String) : Exception(message)

/**
 * 读一个 `content://` Uri 的名字、大小、类型与全部字节。
 *
 * 为什么用 SAF 的 OpenDocument 而不是相册/相机：要的是官方网页在手机上的行为——
 * 系统文件管理器列出全部来源（本地、网盘、下载目录）都能选，图片也一样走它，
 * 不路由到相册或相机。所以这里只跟 `ContentResolver` 打交道，不需要任何存储权限。
 *
 * 名字与大小优先取 [OpenableColumns]；某些提供方不给这两列，退回 Uri 末段与真实字节数。
 */
internal fun readPickedFile(resolver: ContentResolver, uri: Uri): PickedFile {
    var name: String? = null
    var declaredSize: Long? = null
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) declaredSize = cursor.getLong(sizeIndex)
                }
            }
    }

    val fileName = name?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: "附件"
    // 单个文件上限里最大的一档是 64MB，超过它两倍就没必要读进内存了：
    // 读完再判等于先让应用吃掉几十 MB 堆内存，弱机型会直接被系统杀掉
    val hardLimit = FilesApi.MAX_SIZE_MB.toLong() * 2 * 1024 * 1024
    if (declaredSize != null && declaredSize!! > hardLimit) {
        throw AttachmentTooLarge("文件太大（${declaredSize!! / 1024 / 1024}MB），请换小一点的文件")
    }
    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
        ?: throw AttachmentTooLarge("无法读取该文件，请换一个再试")
    val mimeType = resolver.getType(uri).orEmpty()
    return PickedFile(
        fileName = fileName,
        size = declaredSize?.takeIf { it > 0 } ?: bytes.size.toLong(),
        mimeType = mimeType,
        isImage = mimeType.startsWith("image/") || FilesApi.extensionOf(fileName) in IMAGE_EXTS,
        bytes = bytes,
    )
}

/** 没有 MIME 时按扩展名判图片；只用于「显示缩略图 vs 文件卡」，不影响上传。 */
private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif", "avif")

/** 传 null 表示没有扩展名，本地副本就用纯 id 当文件名。 */
private fun extensionSuffix(fileName: String): String {
    val ext = FilesApi.extensionOf(fileName)
    return if (ext.isEmpty()) "" else ".$ext"
}

/** 附件行 → 渲染层要的预览。 */
private fun AttachmentEntity.toPreview(): AttachmentPreview = AttachmentPreview(
    fileName = fileName,
    fileSize = fileSize,
    isImage = isImage,
    localPath = localPath,
)

/**
 * 一次性提示通道：ViewModel 里出的事（读文件失败、超限、续写什么都没回来）要在界面上说一句。
 *
 * 为什么用事件流而不是状态：这类提示说一次就该消失，做成 StateFlow 会常驻在界面上，
 * 用户关不掉也看不懂它为什么一直在。没有订阅者时 tryEmit 会丢弃，这也正是想要的语义——
 * 页面都不在了，提示没意义。
 */
internal object UiNotices {
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events: SharedFlow<String> = _events.asSharedFlow()

    fun post(message: String) {
        if (message.isNotBlank()) _events.tryEmit(message)
    }
}
