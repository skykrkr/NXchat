package com.namezx.nxchat.data

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import com.namezx.nxchat.data.archive.ArchiveExportResult
import com.namezx.nxchat.data.archive.ArchiveExporter
import com.namezx.nxchat.data.archive.ArchiveImporter
import com.namezx.nxchat.data.archive.ExportSession
import com.namezx.nxchat.data.archive.ImportProgress
import com.namezx.nxchat.data.archive.PlannedArchive
import com.namezx.nxchat.data.db.AttachmentEntity
import com.namezx.nxchat.data.db.ChatDb
import com.namezx.nxchat.data.db.MESSAGE_TREE_MIGRATION_5_6
import com.namezx.nxchat.data.db.META_REMINDER_MIGRATION_7_8
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.data.db.RootRepairSession
import com.namezx.nxchat.data.db.SessionEntity
import com.namezx.nxchat.data.db.SessionSource
import com.namezx.nxchat.data.db.THINKING_PARTS_MIGRATION_6_7
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID

/** 导入结果：界面据此提示「导入了几个会话、丢了多少片段」。 */
data class ArchiveImportResult(
    val formatVersion: Int,
    val sessionCount: Int,
    val messageCount: Int,
    val attachmentCount: Int,
    /** 归档里无法解析、被丢弃的内容片段数（约定：坏片段只丢自己）。 */
    val skippedFragmentCount: Int,
    val writtenImageCount: Int,
    /** 越界（如 `../../evil.png`）被拒绝的图片条目数：外部归档不可信，这类条目一律不落盘。 */
    val rejectedEntryCount: Int = 0,
    /** 是否在导入前清空了本地数据。 */
    val replacedAll: Boolean,
    /**
     * 导入时被重新挂成合法树的会话数：包里的根是 ASSISTANT（老版本导出的废包），
     * 这里按「倒挂的提问-回答对换回来」修好，而不是整份拒收。消息条数一条不少。
     */
    val repairedSessionCount: Int = 0,
    /** 修掉了几个「根不是提问」的根（报告口径：修复了 N 个异常根）。 */
    val repairedRootCount: Int = 0,
    /** 修不出合法树、按孤儿根保留（消息可见、一条不丢）的会话数。 */
    val orphanSessionCount: Int = 0,
    /**
     * 附件被引用、但归档里确实找不到对应图片条目的个数。
     * 以前这类条目被静默跳过（导入照样报成功、图没了），现在计数并写进结果文案。
     */
    val missingAttachmentCount: Int = 0,
    /** 落地了但文件头认不出类型的图片数：MIME 留空、扩展名原样，结果文案报「未知类型」。 */
    val unknownImageTypeCount: Int = 0,
)

/**
 * 占位期取消（尚未收到任何思考 / 正文 / 工具内容）时要撤掉的本轮分支。
 *
 * 记录的是 [appendBranch] 之前那一瞬间的事实：新挂上去的行 id、父节点与它当时选中的子节点，
 * 以及这个会话是不是本轮刚新建的。回滚只认这些 id 与这一个父节点，
 * 不按「会话里最新的行」去猜，所以切会话后马上发下一条时不会误删新消息。
 */
data class BranchRollback(
    val sessionId: String,
    /** 新行挂在谁底下；null = 这次追加的是新的根，库里没有父节点的选中状态要恢复。 */
    val parentId: String?,
    /** 追加前父节点的 selectedChildId；回滚时恢复成它（旧版本 / 旧提问分支）。 */
    val previousSelectedChildId: String?,
    /** 本轮 appendBranch 新写入的消息 id（send/edit 是 [提问, 占位回答]，regenerate 是 [占位回答]）。 */
    val newMessageIds: List<String>,
    /** 本轮 send 是否新建了会话：为 true 且回滚后会话一条消息都不剩时，连空会话一起删掉。 */
    val deleteSessionIfEmpty: Boolean = false,
)

/** 老库坏链修复的结果：条数进日志，也让调用方能在测试/诊断里读到。 */
data class RootRepairReport(
    /** 被修好的会话数。 */
    val repairedSessionCount: Int,
    /** 修掉了几个「根不是提问」的根。 */
    val repairedRootCount: Int,
    /** 改写的消息行数（父指针 / 选中子节点任一变化就算一行）。 */
    val changedMessageCount: Int,
    /** 扫过的会话数（诊断用）。 */
    val scannedSessionCount: Int,
) {
    /** 这一趟什么都没改：幂等的判据。 */
    val changed: Boolean get() = changedMessageCount > 0
}

/**
 * 一条本地搜索命中。
 *
 * 为什么命中结果要自己带片段与下标，而不是把整条消息交给界面：
 * 一条回答可能有几千字，把整段塞进 LazyColumn 的每一行，滚动时会连带把排版与 markdown
 * 解析全跑一遍。片段在这里切好（[SNIPPET_BEFORE] / [SNIPPET_AFTER]），界面只负责画一行字。
 *
 * [messageId] 为空表示命中的是**会话标题**：点它只跳会话，不需要定位到某条消息。
 */
data class SessionSearchHit(
    val sessionId: String,
    val sessionTitle: String,
    /** 会话的更新时间，用来给结果分组排序（新的在前，与侧边栏列表同一个口径）。 */
    val updatedAt: Long,
    val messageId: String?,
    /** `user` / `assistant`；标题命中时为 null。 */
    val role: String?,
    val snippet: String,
    /** 片段内第一处命中的起始下标，界面据此画高亮。 */
    val matchStart: Int,
    val matchLength: Int,
) {
    val isTitleHit: Boolean get() = messageId == null
}

/** 命中词之前的上下文（照开源 chat `services/chat/search.ts:19` 的 24 字）。 */
private const val SNIPPET_BEFORE = 24

/** 命中词之后的上下文（同文件 72 字：够看出这句话在说什么，又不至于占满整行）。 */
private const val SNIPPET_AFTER = 72

/** 单个会话最多贡献几条命中（同文件 22）：避免一个长会话把整屏结果刷满。 */
private const val HITS_PER_SESSION = 3

/** 一次搜索最多返回多少条命中（同文件 23 的 SEARCH_LIMIT）。 */
const val SEARCH_HIT_LIMIT = 200

/** 片段：切好的正文 + 片段内命中位置（下标以 [text] 为基准）。 */
internal data class SnippetText(val text: String, val matchStart: Int, val matchLength: Int)

/**
 * 把 LIKE 模式串里的通配符转义掉。
 *
 * 为什么必须转义：用户搜「100%」时，`%` 在 LIKE 里是通配符，不转义就等于搜「100 后面任意」，
 * 结果里会混进一堆不含「100%」的会话。转义符与 DAO 里的 `ESCAPE '\'` 必须成对。
 */
internal fun escapeLike(raw: String): String {
    val out = StringBuilder(raw.length + 8)
    raw.forEach { c ->
        if (c == '\\' || c == '%' || c == '_') out.append('\\')
        out.append(c)
    }
    return out.toString()
}

/**
 * 从一条消息正文里切出命中片段。
 *
 * 空白归一化只把换行/制表换成空格、**不压缩长度**：合成一个空格会让后面所有的下标平移，
 * 高亮就必须按归一化后的串重新找一次命中，等于把「到底命中在哪」交给第二次猜测。
 * 两端多余的空白是唯一的裁剪，裁掉多少就同步扣掉多少下标，高亮范围才不会漂。
 */
internal fun buildSnippet(text: String, index: Int, length: Int): SnippetText {
    val start = (index - SNIPPET_BEFORE).coerceAtLeast(0)
    val end = (index + length + SNIPPET_AFTER).coerceAtMost(text.length)
    val window = CharArray(end - start) { offset ->
        val c = text[start + offset]
        if (c == '\n' || c == '\r' || c == '\t') ' ' else c
    }
    var head = 0
    while (head < window.size && window[head] == ' ') head++
    var tail = window.size
    while (tail > head && window[tail - 1] == ' ') tail--
    val body = String(window, head, tail - head)
    val prefix = if (start > 0) "…" else ""
    val suffix = if (end < text.length) "…" else ""
    val matchStart = (prefix.length + (index - start - head)).coerceIn(0, body.length)
    return SnippetText(
        text = prefix + body + suffix,
        matchStart = matchStart,
        matchLength = length.coerceIn(0, (body.length - matchStart).coerceAtLeast(0)),
    )
}

/**
 * 数据层唯一对外入口。
 *
 * 界面层（ui 目录下）只认这个类的方法；旧方法签名一律保留，新能力用新方法加，
 * 这样界面侧改动不跟数据库结构耦合。
 *
 * 数据库版本 8：版本 2 新增会话来源、消息状态/用量/结构化 JSON/归档编号、附件表；
 * 版本 3 把用量两列改成可空，区分「未知」与「真 0」；
 * 版本 4 新增缓存用量两列（cache_creation / cache_read），官方累计 token 是四项之和；
 * 版本 5 新增 stopReason，用来区分「正常说完」与「被输出上限截断」。
 * 版本 6 给 messages 补 parentId / selectedChildId 两列（消息树），老数据回填成一条链。
 * 版本 7 新增 thinkingParts，存思考分段边界（只存段长与块号，正文仍在 thinking 列）。
 * 版本 8 新增 metaReminder，存每条回答生成时的元信息快照（`日期,星期,地点,平台,语言`）。
 *
 * 5 → 6、6 → 7、7 → 8 都是**真迁移**（[MESSAGE_TREE_MIGRATION_5_6] / [THINKING_PARTS_MIGRATION_6_7] /
 * [META_REMINDER_MIGRATION_7_8]）：老库升级时历史消息一条不丢。
 * 比 5 更老的库没有迁移代码（那几版没发布过），直接报错打不开——宁可以明确失败，也不静默重建用户的历史。
 */
class ChatRepository(context: Context) {
    private val appContext = context.applicationContext

    private val db: ChatDb = Room.databaseBuilder(appContext, ChatDb::class.java, "chatdemo.db")
        // WAL：写事务不再挡住读取流，流式落盘时界面列表不会顿住。
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        // 见类注释：每一版都走真迁移，不再有 fallbackToDestructiveMigration。
        .addMigrations(MESSAGE_TREE_MIGRATION_5_6, THINKING_PARTS_MIGRATION_6_7, META_REMINDER_MIGRATION_7_8)
        .build()

    private val sessionDao = db.sessionDao()
    private val messageDao = db.messageDao()
    private val attachmentDao = db.attachmentDao()

    /** 导入的图片原件落地目录；放 filesDir 下，卸载应用即清理。 */
    private val objectsDir: File get() = File(appContext.filesDir, "archive-images")

    init {
        // 启动时修一次老库里的坏链（根是 ASSISTANT 的历史数据）：幂等，没有坏链时 0 次写。
        // 只在本进程第一次建仓库时扫一遍：扫描是几百个会话量级的本地查询，重复扫没必要。
        if (!startupRepairStarted) {
            startupRepairStarted = true
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                runCatching { repairRoots() }
                    .onFailure { Log.w(TAG, "[修树] 启动修复没跑完（不影响使用，导出端仍会自检纠正）", it) }
            }
        }
    }

    // ---------- 会话 ----------

    fun sessions(): Flow<List<SessionEntity>> = sessionDao.observeAll()

    fun session(id: String): Flow<SessionEntity?> = sessionDao.observe(id)

    suspend fun sessionsOnce(): List<SessionEntity> = sessionDao.listAll()

    /**
     * 保证会话存在并返回其 ID（保留原签名，界面发送消息前调用）。
     * 传入的 id 存在就直接用，否则新建：界面首次发送时还不知道会话 ID，靠这里补。
     */
    suspend fun ensureSession(id: String?, titleFallback: String): String {
        if (id != null && sessionDao.find(id) != null) return id
        val newId = id ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        sessionDao.upsert(SessionEntity(newId, titleFallback, now, now))
        return newId
    }

    /** 新建会话并返回 ID；来源默认本地。 */
    suspend fun createSession(title: String = "", source: String = SessionSource.LOCAL): String =
        createSessionEntity(title, source).id

    private suspend fun createSessionEntity(title: String, source: String): SessionEntity {
        val now = System.currentTimeMillis()
        val entity = SessionEntity(UUID.randomUUID().toString(), title, now, now, false, source)
        sessionDao.upsert(entity)
        return entity
    }

    suspend fun rename(id: String, title: String) = sessionDao.rename(id, title, System.currentTimeMillis())

    /** 只推进更新时间，不整行写回，避免与标题修改互相覆盖。 */
    suspend fun touch(id: String) = sessionDao.touch(id, System.currentTimeMillis())

    suspend fun setPinned(id: String, pinned: Boolean) = sessionDao.setPinned(id, pinned)

    /** 删除会话连同它的消息与附件；一个事务里做完，中途失败不会剩半个会话。 */
    suspend fun deleteSession(id: String) {
        db.withTransaction {
            attachmentDao.deleteBySession(id)
            messageDao.deleteBySession(id)
            sessionDao.delete(id)
        }
    }

    /** 清空全部本地数据（导入前覆盖、或用户主动清库时用）。 */
    suspend fun clearAll() {
        db.withTransaction {
            attachmentDao.deleteAll()
            messageDao.deleteAll()
            sessionDao.deleteAll()
        }
    }

    // ---------- 消息 ----------

    fun messages(sessionId: String): Flow<List<MessageEntity>> = messageDao.observeBySession(sessionId)

    fun messageCount(sessionId: String): Flow<Int> = messageDao.observeCount(sessionId)

    suspend fun messagesOnce(sessionId: String): List<MessageEntity> = messageDao.listBySession(sessionId)

    suspend fun messageCountOnce(sessionId: String): Int = messageDao.count(sessionId)

    suspend fun message(id: String): MessageEntity? = messageDao.find(id)

    /**
     * 追加一条消息（保留原签名）。
     * 顺序号在这里统一分配：调用方不该关心会话内次序，否则每处都要先查一次 max。
     * 已存在的同 ID 消息保留原顺序号，重新 upsert 不会把它顶到末尾。
     */
    suspend fun addMessage(message: MessageEntity) {
        db.withTransaction {
            val existing = messageDao.find(message.id)
            val ordinal = existing?.ordinal ?: nextOrdinal(message.sessionId)
            messageDao.upsert(message.copy(ordinal = ordinal))
            sessionDao.touch(message.sessionId, System.currentTimeMillis())
        }
    }

    /** 批量追加（导入归档时用），顺序号沿用实体里的值。 */
    suspend fun appendMessages(messages: List<MessageEntity>) {
        if (messages.isEmpty()) return
        db.withTransaction {
            messageDao.upsertAll(messages)
            messages.map { it.sessionId }.distinct().forEach {
                sessionDao.touch(it, System.currentTimeMillis())
            }
        }
    }

    /**
     * 流式更新正文/思考（保留原签名）。
     * 直接走单行 UPDATE：调用方自己做节流（界面现为 500ms），这里不再缓冲。
     * 需要每帧都能提交的场景（不节流的流式实现）用 [streamWriter]。
     *
     * [thinkingParts] 是思考分段边界的落盘编码（[encodeThinkingParts]），
     * 与 [thinking] 同一条 UPDATE 写下去；null = 这次拿不到分段，库里保持「无边界」。
     */
    suspend fun updateMessage(
        id: String,
        text: String,
        thinking: String,
        seconds: Int?,
        error: String?,
        thinkingParts: String? = null,
    ) = messageDao.updateContent(id, text, thinking, thinkingParts, seconds, error)

    /**
     * 一次写全消息的可变部分（正文、思考、耗时、错误、状态、结构化 JSON、用量）。
     * 用量默认 null：调用方没说就是「未知」，不该被这个方法的默认值改写成 0。
     * 缓存两项单独可空：官方累计 token 是四项之和，缺这两项会漏算命中缓存的上下文。
     * [thinkingParts] 同 [updateMessage]：分段边界，null = 没有边界信息。
     */
    suspend fun updateMessageContent(
        id: String,
        text: String,
        thinking: String,
        seconds: Int?,
        error: String?,
        status: String = MessageStatus.FINISHED,
        stopReason: String? = null,
        refsJson: String? = null,
        searchJson: String? = null,
        inputTokens: Int? = null,
        outputTokens: Int? = null,
        cacheCreationTokens: Int? = null,
        cacheReadTokens: Int? = null,
        thinkingParts: String? = null,
    ) = db.withTransaction {
        messageDao.updateContent(id, text, thinking, thinkingParts, seconds, error)
        messageDao.updateStatus(id, status, error, stopReason)
        messageDao.updateStructured(id, refsJson, searchJson)
        messageDao.updateUsage(id, inputTokens, outputTokens, cacheCreationTokens, cacheReadTokens)
    }

    /**
     * 只写状态与结束原因。
     * [stopReason] 默认 null 是「清空」而不是「保留」：重新生成时旧的原因必须被抹掉，
     * 否则新一轮还在跑，库里已经挂着一个上一轮的 max_tokens。
     */
    suspend fun updateMessageStatus(
        id: String,
        status: String,
        error: String?,
        stopReason: String? = null,
    ) = messageDao.updateStatus(id, status, error, stopReason)

    /**
     * 只写用量。缓存两项带默认值，是为了旧调用点（只传输入输出）不用改也能编译，
     * 只是那样缓存两列会落 null（未知），导出时按「已知部分求和」处理。
     */
    suspend fun updateMessageUsage(
        id: String,
        inputTokens: Int?,
        outputTokens: Int?,
        cacheCreationTokens: Int? = null,
        cacheReadTokens: Int? = null,
    ) = messageDao.updateUsage(id, inputTokens, outputTokens, cacheCreationTokens, cacheReadTokens)

    /** 保存正文引用与工具/搜索结果（JSON 字符串），展示层按需解析。 */
    suspend fun updateMessageStructured(id: String, refsJson: String?, searchJson: String?) =
        messageDao.updateStructured(id, refsJson, searchJson)

    suspend fun deleteMessage(id: String) {
        db.withTransaction {
            attachmentDao.deleteByMessage(id)
            messageDao.delete(id)
        }
    }

    /** 为一条消息开一个流式落盘器；用完必须调用 [MessageStreamWriter.close]。 */
    fun streamWriter(id: String, coalesceMs: Long = 60L): MessageStreamWriter =
        MessageStreamWriter(messageDao, id, coalesceMs)

    // ---------- 消息树（多版本 / 分支） ----------

    /**
     * 某节点的子节点，也就是它的**兄弟版本列表**（重新生成出来的 n 个回答）。
     * 排序键与 [messagesOnce] 一致：界面的「n / m」序号就是这个列表里的位置。
     */
    suspend fun childrenOf(parentId: String): List<MessageEntity> = messageDao.listChildren(parentId)

    /** 会话的根节点。导入的数据可能有多根，正常会话只有一条。 */
    suspend fun rootsOf(sessionId: String): List<MessageEntity> = messageDao.listRoots(sessionId)

    /**
     * 记下「这个节点当前选中哪个子节点」。切换版本只写这一列：
     * 不刷 updatedAt、不整行回写（整行回写会把同一时刻流式写入的正文覆盖回旧值）。
     */
    suspend fun setSelectedChild(id: String, childId: String?) =
        messageDao.updateSelectedChild(id, childId)

    suspend fun setParent(id: String, parentId: String?) = messageDao.updateParent(id, parentId)

    /** 把一个会话的全部消息装成消息树（纯函数层 [MessageTree] 的输入）。 */
    suspend fun messageTree(sessionId: String): MessageTree =
        MessageTree.fromMessages(messagesOnce(sessionId))

    /**
     * 当前路径：界面展示的对话、以及作为请求上下文的历史，都从这里取。
     * 不要再用 [messages] / [messagesOnce] 直接渲染——那会把不在当前分支上的旧版本一起画出来。
     *
     * 返回的**永远是一条链**（[MessageTree.visiblePath] 的约定）：多根会话也只给当前根那条链，
     * 不会把两条根并排返回。发送 / 重新生成读同一个 `messageTree(sessionId).withRoot(...)` 的当前树
     * （`ChatViewModel.send` / `regenerate`），直接取它的可见路径；所以这里一旦退化，
     * 就会把两段对话一起发给模型。
     *
     * [rootOverride] 是多根会话「切根」的**内存**覆盖（不落库，与官方一致）：
     * 非空且真的是根时，路径改为从该根沿 `selectedChildId` 向下的一条单链；
     * 不是根 / 不存在时被忽略，仍按默认规则算（见 [MessageTree.withRoot]）。
     */
    suspend fun currentPath(
        sessionId: String,
        rootOverride: String? = null,
    ): List<MessageEntity> = messageTree(sessionId).withRoot(rootOverride).visiblePath()

    /**
     * 把一批新消息挂到 [parentId] 下，并让父节点选中它们的第一条（= 网页端 `appendBranch`）。
     *
     * 与 [addMessage] 的分工：[addMessage] 只写行，不看父子关系；这个方法把
     * 「写新行 + 把父的 selectedChildId 指过去」做在一个事务里，避免出现
     * 「消息已经入库、界面却看不到它」的中间态（重新生成/发送/编辑提问三处都会用到）。
     *
     * [parentId] 为 null 表示这批消息是新的根（空会话的第一条提问）。
     * 一批多条时按顺序串成链：第一条挂 [parentId]，其余各挂前一条。
     */
    suspend fun appendBranch(parentId: String?, messages: List<MessageEntity>) {
        if (messages.isEmpty()) return
        db.withTransaction {
            val sessionId = messages.first().sessionId
            var previous = parentId
            messages.forEach { message ->
                val existing = messageDao.find(message.id)
                val ordinal = existing?.ordinal ?: nextOrdinal(sessionId)
                messageDao.upsert(message.copy(ordinal = ordinal, parentId = previous))
                previous = message.id
            }
            // 链表内部的父子选择：前一条选中后一条（第一次运行时这些行刚插入，selectedChildId 都是 null）
            messages.zipWithNext { parent, child -> messageDao.updateSelectedChild(parent.id, child.id) }
            // 新分支自动成为当前：父节点改选新来的那一条
            if (parentId != null) messageDao.updateSelectedChild(parentId, messages.first().id)
            sessionDao.touch(sessionId, System.currentTimeMillis())
        }
    }

    /** 单条消息的 [appendBranch]。 */
    suspend fun appendBranch(parentId: String?, message: MessageEntity) =
        appendBranch(parentId, listOf(message))

    /**
     * 回滚一次 [appendBranch]：删掉本轮新挂上去的行与它们的附件、恢复父节点追加前选中的子节点，
     * 本轮新建且已无消息的会话一并删除。全部在一个事务里做完，中途失败不会留下半截状态。
     *
     * 只按 [BranchRollback.newMessageIds] 删，不按「会话里最新」删：切会话后马上发下一条时，
     * 新消息有新的 id，不会被误伤。恢复父节点前先确认它当前选中的仍是本轮新行：
     * 若用户在这之后已经切到别的版本（或新消息已经改了选中），保留用户的新选择，不覆盖回去。
     * 幂等：同一份回滚重复调用时行已不在、父节点也不再选中新行，不会有第二次改动。
     */
    suspend fun rollbackAppendedBranch(rollback: BranchRollback) {
        if (rollback.newMessageIds.isEmpty() && !rollback.deleteSessionIfEmpty) return
        db.withTransaction {
            rollback.newMessageIds.forEach { id ->
                attachmentDao.deleteByMessage(id)
                messageDao.delete(id)
            }
            val firstNew = rollback.newMessageIds.firstOrNull()
            if (rollback.parentId != null && firstNew != null) {
                val parent = messageDao.find(rollback.parentId)
                if (parent != null && parent.selectedChildId == firstNew) {
                    messageDao.updateSelectedChild(parent.id, rollback.previousSelectedChildId)
                }
            }
            if (rollback.deleteSessionIfEmpty && rollback.sessionId.isNotEmpty() &&
                messageDao.count(rollback.sessionId) == 0
            ) {
                attachmentDao.deleteBySession(rollback.sessionId)
                sessionDao.delete(rollback.sessionId)
            }
        }
    }

    /**
     * 把「还没有父子信息的老数据」补成一条直链并落盘（幂等：已经是树就什么都不写）。
     *
     * 为什么必须落盘而不是只在内存里补：老数据的父指针全是 null，挂上新分支之后就变成
     * 「一半有父、一半没父」，那些空父指针的行在树上全都像「根」，路径与上下文会把旧轮次拆散；
     * 补一次链，这之后每一步都走正常的树。
     *
     * 触发条件与 [MessageTree.normalize] 的契约一致：`rootMessageId` 为 null（一条根都算不出来）。
     * 但只认**全是空父指针**的线性数据；真正的多根会话（部分行已有父指针）由
     * [MessageTree.fromMessages] 按规则 R 选一条链，不需要也不该在这里改库。
     *
     * 现在的导入不再产生这种数据：归档里的 `parent_id` 直接写进 `parentId` / `selectedChildId`
     * （被放弃的分支也留着）。这里留着是给早期版本导入的老库兜底。
     */
    suspend fun normalizeTree(sessionId: String) {
        db.withTransaction {
            val rows = messageDao.listBySession(sessionId)
            if (rows.isEmpty()) return@withTransaction
            if (MessageTree.fromMessages(rows).rootMessageId != null) return@withTransaction
            if (rows.any { it.parentId != null || it.selectedChildId != null }) return@withTransaction
            MessageTree(rows, null).normalize().messages.forEach { message ->
                messageDao.updateParent(message.id, message.parentId)
                messageDao.updateSelectedChild(message.id, message.selectedChildId)
            }
        }
    }

    // ---------- 历史坏链的一次性修复 ----------

    /**
     * 修老库里「根不是提问」的坏链：把倒挂的「回答, 提问」对换回来、重新串成合法树。
     *
     * 为什么需要它：早期版本导入的库按 `inserted_at` 落库 / 回填父子链，
     * 而导出数据里可能出现「回答」时间戳比它回答的提问早几毫秒的倒挂，于是根成了 ASSISTANT。
     * 这种树上导出会产出「自己都拒收」的包（那是备份唯一的价值所在），所以启动时修一次。
     *
     * 修法见 [MessageTreeRepair]：能按 `archiveParentId` 复原就精确复原（连被放弃的分支一起），
     * 没有归档编号就按顺序 + 倒挂对交换重串。会话内容一个字不动，只改 `parentId` / `selectedChildId`。
     *
     * **幂等**：修完的树再进来 `plan` 返回 null，一行都不写（[RootRepairReport.changed] 为 false）。
     * 每次调用都把条数写进日志，方便核对「第一次修了多少、之后是不是 0」。
     */
    suspend fun repairRoots(): RootRepairReport {
        var sessions = 0
        var roots = 0
        var changedRows = 0
        var scanned = 0
        db.withTransaction {
            for (session in sessionDao.listAll()) {
                val rows = messageDao.listBySession(session.id)
                if (rows.size < 2) continue
                scanned++
                // 「要改成什么」由 RootRepairSession 决定（与导出端、单测共用同一套规则），
                // 这里只负责把变化写下去。
                val planned = RootRepairSession.plan(session.id, rows) ?: continue
                for (change in planned.changes) {
                    if (change.parentChanged) messageDao.updateParent(change.messageId, change.parentId)
                    if (change.selectedChildChanged) {
                        messageDao.updateSelectedChild(change.messageId, change.selectedChildId)
                    }
                }
                sessions++
                roots += planned.plan.abnormalRootCount
                changedRows += planned.changes.size
            }
        }
        val report = RootRepairReport(
            repairedSessionCount = sessions,
            repairedRootCount = roots,
            changedMessageCount = changedRows,
            scannedSessionCount = scanned,
        )
        Log.i(
            TAG,
            "[修树] 扫过 $scanned 个会话，修好 ${report.repairedSessionCount} 个（异常根 ${report.repairedRootCount} 个），" +
                "改写 ${report.changedMessageCount} 行；没有坏链时这一趟应为 0",
        )
        return report
    }

    // ---------- 本地全文检索（侧边栏搜索） ----------

    /**
     * 在本地库里搜「会话标题 + 消息正文」，结果按会话分组（组内标题命中在前，其次是消息命中）。
     *
     * 为什么标题也搜：上游全文搜索会把会话标题算进结果（开源版 `services/chat/search.ts:50-64`
     * 同样先查标题），用户记得名字、不记得内容时这是唯一能查到的路径。
     *
     * 为什么在数据层切片段而不是返回整条消息：一条回答几千字，界面要为每一行重复排版与
     * markdown 解析；片段（默认前 24 / 后 72 字）在这里切好，界面只剩「画一行字 + 上色」。
     *
     * 上限 [limit] 同时约束两件事：单次搜索的结果条数、以及 DAO 的 LIMIT。
     * 大库（万级消息）不做上限的话，一次搜索就要把几万行读进内存再排序。
     */
    suspend fun searchSessions(rawQuery: String, limit: Int = SEARCH_HIT_LIMIT): List<SessionSearchHit> {
        val query = rawQuery.trim()
        if (query.isEmpty()) return emptyList()
        val pattern = "%" + escapeLike(query) + "%"
        // 会话表在百级，一次读全再按 id 取标题：比「每条命中回查一次会话」少 N 次往返
        val byId = sessionDao.listAll().associateBy { it.id }
        val titleRows = sessionDao.searchByTitle(pattern, limit)
        val messageRows = messageDao.searchByText(pattern, limit)

        val grouped = LinkedHashMap<String, MutableList<SessionSearchHit>>()
        titleRows.forEach { session ->
            val index = session.title.indexOf(query, ignoreCase = true)
            if (index < 0) return@forEach
            val snippet = buildSnippet(session.title, index, query.length)
            grouped.getOrPut(session.id) { mutableListOf() } += SessionSearchHit(
                sessionId = session.id,
                sessionTitle = session.title,
                updatedAt = session.updatedAt,
                messageId = null,
                role = null,
                snippet = snippet.text,
                matchStart = snippet.matchStart,
                matchLength = snippet.matchLength,
            )
        }

        // 每个会话最多几条：按 DAO 的「新的在前」顺序取前 N 条，长会话不会把结果刷满
        val perSession = HashMap<String, Int>()
        messageRows.forEach { message ->
            val session = byId[message.sessionId] ?: return@forEach
            val count = perSession[message.sessionId] ?: 0
            if (count >= HITS_PER_SESSION) return@forEach
            // LIKE 命中但 indexOf 找不到（大小写规则差异）时不硬造高亮：高亮错位的片段比没有更糟
            val index = message.text.indexOf(query, ignoreCase = true)
            if (index < 0) return@forEach
            perSession[message.sessionId] = count + 1
            val snippet = buildSnippet(message.text, index, query.length)
            grouped.getOrPut(session.id) { mutableListOf() } += SessionSearchHit(
                sessionId = session.id,
                sessionTitle = session.title,
                updatedAt = session.updatedAt,
                messageId = message.id,
                role = message.role,
                snippet = snippet.text,
                matchStart = snippet.matchStart,
                matchLength = snippet.matchLength,
            )
        }

        // 组间按会话更新时间倒序（与侧边栏列表同一口径），组内保持「标题命中 → 消息命中」的顺序
        return grouped.values
            .sortedByDescending { hits -> hits.first().updatedAt }
            .flatten()
            .take(limit)
    }

    // ---------- 附件 ----------

    fun observeAttachments(sessionId: String): Flow<List<AttachmentEntity>> =
        attachmentDao.observeBySession(sessionId)

    suspend fun attachmentsOf(sessionId: String): List<AttachmentEntity> =
        attachmentDao.listBySession(sessionId)

    suspend fun attachments(messageId: String): List<AttachmentEntity> =
        attachmentDao.listByMessage(messageId)

    suspend fun addAttachments(items: List<AttachmentEntity>) {
        if (items.isNotEmpty()) attachmentDao.upsertAll(items)
    }

    // ---------- 归档导入导出 ----------

    /**
     * 导入 chat-demo 导出的 ZIP。
     *
     * 先解析、后写库：解析失败时本地数据一个字节都没动（这是「失败不破坏现场」的底线）。
     * 图片原件在解析阶段就落到 filesDir/archive-images，所以事务失败会留下孤立图片文件，
     * 但那只是占空间，不会污染数据库视图。
     *
     * @param onProgress 解析阶段的进度回调（按会话），在调用方的 IO 线程上触发。
     *   归档包可能上百 MB、一千多个条目，界面没有比例时用户会当成卡死。
     */
    suspend fun importArchive(
        file: File,
        replaceAll: Boolean = true,
        onProgress: ((ImportProgress) -> Unit)? = null,
    ): ArchiveImportResult =
        // 直接把 File 交给解析层：官方导出包里的图片是 STORED + 数据描述符，
        // 必须按中央目录读（ZipFile），走字节流会被 JDK 的 ZipInputStream 拒掉；
        // 走 File 还能省掉「把上百 MB 的包再复制一份到临时文件」。
        importArchiveStream0(ArchiveImporter.read(file, objectsDir, onProgress), replaceAll)

    suspend fun importArchiveStream(
        input: InputStream,
        replaceAll: Boolean = true,
        onProgress: ((ImportProgress) -> Unit)? = null,
    ): ArchiveImportResult =
        importArchiveStream0(ArchiveImporter.read(input, objectsDir, onProgress), replaceAll)

    private suspend fun importArchiveStream0(
        planned: PlannedArchive,
        replaceAll: Boolean,
    ): ArchiveImportResult {
        db.withTransaction {
            if (replaceAll) {
                attachmentDao.deleteAll()
                messageDao.deleteAll()
                sessionDao.deleteAll()
            }
            sessionDao.upsertAll(planned.sessions)
            messageDao.upsertAll(planned.messages)
            if (planned.attachments.isNotEmpty()) attachmentDao.upsertAll(planned.attachments)
        }
        return ArchiveImportResult(
            formatVersion = planned.formatVersion,
            sessionCount = planned.sessions.size,
            messageCount = planned.messages.size,
            attachmentCount = planned.attachments.size,
            skippedFragmentCount = planned.skippedFragmentCount,
            writtenImageCount = planned.writtenImageCount,
            rejectedEntryCount = planned.rejectedEntryCount,
            replacedAll = replaceAll,
            repairedSessionCount = planned.repairedSessionCount,
            repairedRootCount = planned.repairedRootCount,
            orphanSessionCount = planned.orphanSessionCount,
            missingAttachmentCount = planned.missingAttachmentCount,
            unknownImageTypeCount = planned.unknownImageTypeCount,
        )
    }

    /** 导出成 chat-demo 同格式 ZIP 文件。 */
    suspend fun exportArchive(file: File): ArchiveExportResult =
        file.outputStream().use { exportArchiveStream(it) }

    suspend fun exportArchiveStream(out: java.io.OutputStream): ArchiveExportResult =
        ArchiveExporter.write(out, collectExportSessions())

    /** 导出到内存（分享/上传时用，大归档注意内存）。 */
    suspend fun exportArchiveBytes(): Pair<ByteArray, ArchiveExportResult> {
        val buffer = ByteArrayOutputStream()
        val result = exportArchiveStream(buffer)
        return buffer.toByteArray() to result
    }

    /** 导出所需的完整快照：会话、消息、附件各读一次，避免导出过程中数据被改造成半新半旧。 */
    private suspend fun collectExportSessions(): List<ExportSession> =
        db.withTransaction {
            sessionDao.listAll().map { session ->
                ExportSession(
                    session = session,
                    messages = messageDao.listBySession(session.id),
                    attachments = attachmentDao.listBySession(session.id),
                )
            }
        }

    private suspend fun nextOrdinal(sessionId: String): Long =
        (messageDao.maxOrdinal(sessionId) ?: -1L) + 1L

    private companion object {
        /** 日志标签：老库修树的条数都打在这条下面，`adb logcat -s ChatRepository` 可取。 */
        const val TAG = "ChatRepository"

        /** 启动修复在本进程里只跑一次（界面重建会再建 repository，重复扫库没必要）。 */
        @Volatile
        var startupRepairStarted = false
    }
}
