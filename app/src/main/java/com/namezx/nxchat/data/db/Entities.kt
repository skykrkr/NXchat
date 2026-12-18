package com.namezx.nxchat.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 会话来源。
 * 落盘成字段而不是靠标题前缀推断，是因为导入的会话要能被整体识别出来（覆盖导入、清空导入数据）；
 * 用字符串常量而非枚举，避免 Room 只存序号导致以后新增来源时旧数据含义漂移。
 */
object SessionSource {
    const val LOCAL = "local"
    const val IMPORTED = "imported"
}

/**
 * 消息状态取值与 chat-demo 归档格式（export_format_version 3）的 ChatMessageStatus 完全同名。
 * 同名是为了导入导出两端不需要查表换算，写错字符串就是一眼能看出来的错。
 */
object MessageStatus {
    const val WIP = "WIP"
    const val FINISHED = "FINISHED"
    const val CONTENT_FILTER = "CONTENT_FILTER"
    const val FAILED = "FAILED"
    const val INCOMPLETE = "INCOMPLETE"

    /**
     * 用户点「停止」主动终止的回复。
     * 归档格式（v3）里没有这个取值，导出时会写到 [INCOMPLETE]（同样表示「没生成完」），
     * 但本机必须能区分：用户停止与网络中断，用户看到的提示不同，也不该被当成故障。
     */
    const val STOPPED = "STOPPED"
    const val CONTEXT_LENGTH_EXCEEDED = "CONTEXT_LENGTH_EXCEEDED"
    const val TIMEOUT = "TIMEOUT"
}

/**
 * 会话表。
 * 前四个字段保持原有声明顺序，界面层使用位置参数构造的地方不用改。
 */
@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val pinned: Boolean = false,
    /** 来源，见 [SessionSource]。默认本地，导入时显式改写。 */
    val source: String = SessionSource.LOCAL,
)

/**
 * 消息表。
 *
 * 只读展示需要的正文与思考各占一列（流式写入每次都整段覆盖，分表反而更慢）；
 * 结构化的「工具/搜索结果」与「正文引用」无法归一成列，落成 JSON 字符串：
 *  - [searchJson]：工具与搜索结果片段数组（TOOL_SEARCH / TOOL_OPEN / TOOL_FIND / READ_LINK 等），
 *    原样保存是为了导出能还原成同格式归档，而不是导出时凭正文重新编造；
 *  - [refsJson]：正文引用列表（服务端下发 TextCitation）。归档格式不保存引用，只在本机有用。
 *
 * [ordinal] 是会话内的**权威顺序**（第几条消息），排序键以它为主，见 [MessageOrder]。
 * createdAt 不能当主键：流式场景里同一毫秒可能写入两条，而官方归档里 `inserted_at` 甚至与数组顺序
 * 相反（回答比它回答的提问早几毫秒），按时间排会把回答排到提问前面。
 * 它只在 `ordinal` 相同时兜底，纯为消除重排抖动。
 *
 * [archiveId] / [archiveParentId] 只在导入时写入：归档用数字 id 和 parent_id 表示消息树，
 * 导出时要按原编号重建 parent_id，否则每次导出都变成另一棵树。本地新建的消息为 null。
 *
 * [parentId] / [selectedChildId] 是**本地消息树**的两列（与 [archiveId] 那套原始编号无关）：
 *  - [parentId]：本地父消息 id，根为 null。重新生成产生的多条回答是同一个父下的兄弟，
 *    因而同一条提问可以挂多个回答版本，老回答一条都不删；
 *  - [selectedChildId]：本节点当前选中的那个子节点，null = 没有后续（界面就停在这条）。
 *
 * 为什么用「每个节点记选中的子节点」而不是「会话记一条当前路径」：前者能记住每个分叉点各自的
 * 选择，从某个旧版本切回去时它下面的深层选择会自动恢复（网页端 `services/chat/branches.ts:103-117`
 * 就是这个语义）；后者只记得最后一条路径，切回去会把分支内部的选择丢掉。
 * 因此界面展示的对话 = 从根沿 [selectedChildId] 走到 null 的那条路径，而不是整张消息表。
 */
@Entity(
    tableName = "messages",
    indices = [
        Index("sessionId"),
        Index(value = ["sessionId", "ordinal"]),
        // 取某节点的兄弟版本要按父节点全表扫，会话上千条消息时这条索引把范围收窄到「一个父的子节点」。
        Index(value = ["sessionId", "parentId"]),
    ],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val role: String,          // user / assistant
    val text: String,
    val thinking: String = "",
    val thinkingSeconds: Int? = null,
    val createdAt: Long,
    val error: String? = null,
    val refsJson: String? = null,
    val searchJson: String? = null,
    /**
     * 用量列全部可空：null =「服务端没给，未知」，0 =「服务端明确给了 0」。
     * 用默认 0 表示未知是这个字段以前的老毛病——导出时未知会被写成真 0，
     * 对账与成本统计都会把它当真实数据算进去，且无法再还原成未知。
     *
     * [cacheCreationTokens] / [cacheReadTokens] 对应 cache_creation_input_tokens /
     * cache_read_input_tokens：协议语义里 [inputTokens] 只算「未命中缓存的输入」，
     * 归档累计 token 是四项之和，漏掉这两列会把命中缓存的会话低估（静默错值）。
     */
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val cacheCreationTokens: Int? = null,
    val cacheReadTokens: Int? = null,
    val status: String = MessageStatus.FINISHED,
    /**
     * 服务端下发的 stop_reason（取值见 [StopReason]），原样落盘。
     *
     * 为什么不只留算出来的 [status]：两者答的不是同一个问题——status 是「这条回答算不算完成」，
     * stopReason 是「服务端为什么停」。只存 status 的话，事后看到一条 INCOMPLETE
     * 分不清是撞了输出上限、被掐了连接、还是用户点的停止，也没法判断改了上限之后还会不会再截断。
     *
     * null = 没有这条信息：导入的归档格式里没有这个字段，或者流没走到 message_delta。
     */
    val stopReason: String? = null,
    val thinkingEnabled: Boolean = false,
    val searchEnabled: Boolean = false,
    val ordinal: Long = 0L,
    val archiveId: Long? = null,
    val archiveParentId: Long? = null,
    /** 本地父消息 id，根为 null。见类注释：与 [archiveParentId] 是两套编号，不要混用。 */
    val parentId: String? = null,
    /** 本节点当前选中的子节点 id，null = 这条就是当前路径的末端。 */
    val selectedChildId: String? = null,
    /**
     * 思考**分段边界**（可空）：只存每段长度与各自的 content_block 序号，不重复存正文。
     * 格式与全部降级规则见 [encodeThinkingParts] / [decodeThinkingParts]。
     *
     * 为什么要这一列：分段早先只活在流式的内存状态里，收尾一落库就只剩整串，
     * 于是「流式期间一段一个分步点、搜索行插在段间」，回答写完再点开只剩一段。
     * null = 没有边界信息（升级前写下的行、导出包导入的行、或本来就只有一段），
     * 渲染层拿到 null 一律降级成「整串一段」，见 ChatUnits 里的 thinkSegments 兜底。
     */
    val thinkingParts: String? = null,
    /**
     * 这条**回答**生成时发给模型的元信息快照：`日期,星期,地点,平台,语言`（[LatestReminder.text] 的结果）。
     *
     * 只有 assistant 行会写它；提问行恒为 null。它是请求组装时重放 `latest_reminder` 角色的唯一依据：
     * 某轮是首轮、或该轮快照与上一次发出的不同，就在该轮提问前插一条同文消息；相同不重复发。
     * 重新生成产生的新回答版本写**当前**快照，旧版本各留各的；继续生成沿用原回答的快照、不新写。
     *
     * null = 没有快照（迁移前写下的老行、官方归档或旧版自产归档导入的行）：该轮不发 reminder；
     * 之后第一条有快照的新回答会作为「前面还没发过快照」在该轮提问前补发一条完整快照。
     * 随自产归档的可选扩展字段 `meta_reminder` 无损导出/导入（归档版本仍为 3）；
     * 旧归档与官方归档没有该字段，导入后为 null。
     */
    val metaReminder: String? = null,
)

/**
 * 附件表（可选表，界面暂不展示，先落盘避免导入归档时丢附件信息）。
 *
 * 不建外键：会话/消息的写入用的是 REPLACE 冲突策略，REPLACE 在 SQLite 里先删后插，
 * 带 CASCADE 的外键会把附件连带删掉。所以级联在 Repository 里显式做，关系只靠索引加速。
 *
 * [exportPath] 是归档里的条目名，[localPath] 是解出来的本地文件绝对路径；两者都可能为空：
 * 导入时条目缺失就没有 localPath，本地新建的附件没有 exportPath。
 */
@Entity(
    tableName = "attachments",
    indices = [Index("messageId"), Index("sessionId")],
)
data class AttachmentEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val messageId: String,
    val fileName: String,
    val fileSize: Long,
    val isImage: Boolean,
    val mimeType: String = "",
    val width: Int? = null,
    val height: Int? = null,
    val tokenUsage: Int? = null,
    val insertedAt: Long = 0L,
    val exportPath: String? = null,
    val localPath: String? = null,
)
