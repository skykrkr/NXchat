package com.namezx.nxchat.data.archive

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.text.Normalizer
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * chat-demo 归档格式（export_format_version 3）的 Kotlin 定义。
 * 字段名保持归档格式的下划线写法：读写都是这一套 JSON，改名只会制造第二套方言。
 * 只有归档与本地之间的映射在 [FragmentMapper] 里做，这里不做业务判断。
 */

/**
 * 当前支持写入的格式版本。chat-demo 导出恒为 3。
 *
 * 本机附加的可选字段（见 [ChatMessageDto.metaReminder]）不改版本号：读取端只按已知键组装消息、
 * manifest 又要求版本恒为 3，保持 3 才能让自产归档继续被 chat-demo 端导入，同时仍能读旧 v3 / 旧导出包。
 */
const val EXPORT_FORMAT_VERSION = 3

const val MANIFEST_PATH = "manifest.json"
const val USER_PATH = "user.json"
const val INDEX_PATH = "chat_session_index.json"

/** manifest.json 必须是 ZIP 的第一个条目（读取端按顺序流式读，位置错了会被判成不认识的文件）。 */
@Serializable
data class ManifestDto(
    @SerialName("export_format_version") val exportFormatVersion: Int = 0,
)

/** chat_session_index.json 的一项。 */
@Serializable
data class SessionIndexEntryDto(
    val id: String,
    val title: String? = null,
    val pinned: Boolean = false,
    @SerialName("message_count") val messageCount: Int = 0,
    @SerialName("inserted_at") val insertedAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
)

/** chat_sessions/{session_id}.json —— 一个会话的完整消息树。 */
@Serializable
data class SessionFileDto(
    val id: String,
    val title: String? = null,
    val pinned: Boolean = false,
    @SerialName("current_message_id") val currentMessageId: Long = 0L,
    @SerialName("inserted_at") val insertedAt: String,
    @SerialName("updated_at") val updatedAt: String,
    val messages: List<ChatMessageDto> = emptyList(),
)

/**
 * 一条归档消息。
 * fragments 故意用 [JsonElement] 承接：单个片段不合法时只丢那一个片段，
 * 不能让整条消息或整个归档失败（读取端同样按片段容错）。
 */
@Serializable
data class ChatMessageDto(
    val id: Long,
    @SerialName("parent_id") val parentId: Long? = null,
    val role: String,
    val status: String,
    @SerialName("thinking_enabled") val thinkingEnabled: Boolean = false,
    @SerialName("search_enabled") val searchEnabled: Boolean = false,
    /**
     * 沿分支累计的上下文 token。
     *
     * 读：可空。chat-demo 读取端把它当**必填**，但别的生产者（含本应用早期版本）导出过省字段的包，
     * 缺字段就落 null，不让整份归档因为一个字段丢掉。
     * 写：永远有值 —— chat-demo / 网页读取端遇到缺字段会整份拒收，兼容优先，未知一律写 0。
     * 因此导出文件里分不出「未知」与「真 0」；本地库仍然用 null 表示未知，不做这种折叠。
     */
    @SerialName("accumulated_token_usage") val accumulatedTokenUsage: Int? = null,
    @SerialName("inserted_at") val insertedAt: String,
    val fragments: List<JsonElement> = emptyList(),
    /**
     * 本机回答的元信息快照（`日期,星期,地点,平台,语言`，见 `MessageEntity.metaReminder`）。
     *
     * 这是本机附加的**可选扩展字段**，不升版本号：归档格式版本仍写 3。
     *  - 读：缺省（旧导出归档、旧版自产归档）→ null；提问行即使带了也按 null 入库，快照只属于回答。
     *  - 写：assistant 行有快照就原样写出；user 行与没有快照的 assistant 行写 null。
     *  - 向后兼容：chat-demo 读取端 `schema.ts` 的 `message` 只按已知键组装新对象，多余键被忽略；
     *    `checkManifest` 要求版本恒为 3（升 4 会被拒收），所以靠可选字段而不是升版本。
     *    本机旧读取端 `ignoreUnknownKeys = true`、版本检查仍是 3，也能照常读新版导出的包。
     */
    @SerialName("meta_reminder") val metaReminder: String? = null,
)

/** 内容片段基类型；JSON 里用 type 字段区分，@SerialName 就是那个取值。 */
@Serializable
sealed interface ArchiveFragment

@Serializable
@SerialName("REQUEST")
data class RequestFragment(val content: String) : ArchiveFragment

@Serializable
@SerialName("RESPONSE")
data class ResponseFragment(val content: String) : ArchiveFragment

@Serializable
@SerialName("TEMPLATE_RESPONSE")
data class TemplateResponseFragment(val content: String) : ArchiveFragment

@Serializable
@SerialName("THINK")
data class ThinkFragment(
    val content: String,
    @SerialName("elapsed_secs") val elapsedSecs: Double? = null,
) : ArchiveFragment

@Serializable
@SerialName("TIP")
data class TipFragment(val content: String, val style: String = "INFO") : ArchiveFragment

@Serializable
@SerialName("CONTENT_RISK")
data class ContentRiskFragment(val content: String, val style: String = "WARNING") : ArchiveFragment

@Serializable
@SerialName("PARTIAL_FILE_READ")
data class PartialFileReadFragment(val ratio: Double = 0.0) : ArchiveFragment

@Serializable
data class SearchResultDto(
    val url: String,
    val title: String = "",
    val snippet: String = "",
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("site_name") val siteName: String? = null,
    @SerialName("site_icon") val siteIcon: String? = null,
)

@Serializable
@SerialName("TOOL_SEARCH")
data class ToolSearchFragment(
    val queries: List<String> = emptyList(),
    val results: List<SearchResultDto> = emptyList(),
    /**
     * 格式定义为可选；这里给默认值而不是可空，是因为 null 会被写成字面量 null，
     * 而读取端对 status 只接受三个枚举值，null 会让整个片段作废。
     */
    val status: String = "FINISHED",
) : ArchiveFragment

@Serializable
@SerialName("TOOL_OPEN")
data class ToolOpenFragment(
    val status: String = "FINISHED",
    val url: String? = null,
    val title: String? = null,
    val snippet: String? = null,
    @SerialName("site_name") val siteName: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
) : ArchiveFragment

@Serializable
@SerialName("TOOL_FIND")
data class ToolFindFragment(
    val status: String = "FINISHED",
    /** 同上：pattern 可选但不可为 null，缺省写空串。 */
    val pattern: String = "",
) : ArchiveFragment

@Serializable
data class ReadLinkResultDto(
    val signature: String = "",
    val url: String = "",
    val title: String? = null,
)

/**
 * 读链接片段。
 *
 * [status] 是本端后加的字段（上游 `toArchive.ts:79-99` 只写成功结果，失败与进行中都不产生片段）：
 * 上游产物永远没有它，缺省按 FINISHED 读——旧归档包、旧库里的 READ_LINK 都是读取成功的那些，
 * 这个默认值正好对上，不需要迁移。
 *
 * 写出去时 chat-demo 读取端会忽略它：`schema.ts` 的 readFragment 对 READ_LINK 只挑 `type` / `results` 两个键，
 * 其余键不参与校验也不报错（同一个函数里 TOOL_OPEN 的 status 是显式挑出来的，这里没有）。
 * 所以带 status 的包仍能被 chat-demo 网页端导入；本端自己的读取端靠 ignoreUnknownKeys 不受影响。
 */
@Serializable
@SerialName("READ_LINK")
data class ReadLinkFragment(
    val results: List<ReadLinkResultDto> = emptyList(),
    val status: String = "FINISHED",
) : ArchiveFragment

/** 图搜结果元数据（`TOOL_IMAGE_SEARCH` 的结果项），字段名对应 `format.ts` 的 ImageSearchResult。 */
@Serializable
data class ImageSearchResultDto(
    val title: String = "",
    @SerialName("source_page_url") val sourcePageUrl: String = "",
    val snippet: String = "",
    @SerialName("site_name") val siteName: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
)

/**
 * 图搜片段。归档格式里有定义（`TOOL_IMAGE_SEARCH` 的结果项），
 * 不支持就会被当成未知片段丢掉，所以按格式定义补齐。
 * `image_indexes` 在格式里定义为可选数组，缺省写作空数组不会让读取端判非法。
 *
 * 工具片段的 `stage_id` / `group_id`（推理轮次与分组编号）故意不建模：
 * 读取端对它们是「存在就必须是非负整数」，而本端 encodeDefaults 会把缺省值写成字面 null，
 * 那份归档反而会被判成片段非法。留成未知键（读取时忽略）比写个 null 出去安全。
 */
@Serializable
@SerialName("TOOL_IMAGE_SEARCH")
data class ToolImageSearchFragment(
    val status: String = "FINISHED",
    @SerialName("image_indexes") val imageIndexes: List<Int> = emptyList(),
    val results: List<ImageSearchResultDto> = emptyList(),
) : ArchiveFragment

@Serializable
data class FileEntryDto(
    val id: String = "",
    @SerialName("file_name") val fileName: String = "",
    @SerialName("file_size") val fileSize: Long = 0L,
    @SerialName("token_usage") val tokenUsage: Int? = null,
    @SerialName("inserted_at") val insertedAt: String = "",
    @SerialName("export_path") val exportPath: String? = null,
    @SerialName("is_image") val isImage: Boolean = false,
    val width: Int? = null,
    val height: Int? = null,
)

@Serializable
@SerialName("FILE")
data class FileFragment(val files: List<FileEntryDto> = emptyList()) : ArchiveFragment

/**
 * 归档 JSON 编解码配置。
 *
 * - classDiscriminator = "type"：归档格式用 type 字段区分片段类型；
 * - ignoreUnknownKeys：格式以后加字段时本端还能读（版本号已经挡住了格式大改）；
 * - encodeDefaults：可选字段必须显式写出，否则读取端拿不到 undefined 会直接判非法；
 *   格式校验里「可空字段必须显式为 null」也是同一原因。
 */
val archiveJson: Json = Json {
    classDiscriminator = "type"
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = true
}

/**
 * 裸片段数组的序列化器：导入归档写入本机 searchJson 时用它；
 * 本机生成的记录用带内容块序号的包装对象（见 FragmentMapper 的 encodeStoredTools）。
 */
val fragmentListSerializer = ListSerializer(ArchiveFragment.serializer())

/**
 * 片段列表转成 JSON 元素列表。
 * [ChatMessageDto.fragments] 用 JsonElement 承接是为了导入时能逐片段容错；
 * 导出时再按真实类型编码一次，两边共用同一套 @SerialName 判别值。
 */
fun fragmentJsonElements(fragments: List<ArchiveFragment>): List<JsonElement> =
    fragments.map { archiveJson.encodeToJsonElement(ArchiveFragment.serializer(), it) }

/** 归档内容本身不合法（不是 ZIP、版本不符、结构损坏）——与网络/磁盘错误区分开，调用方据此提示用户。 */
class ArchiveException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 归档里允许出现的消息状态：读端拒收格式外的取值，写端也要按这一份来。 */
val KNOWN_MESSAGE_STATUS: Set<String> = setOf(
    "WIP",
    "FINISHED",
    "CONTENT_FILTER",
    "FAILED",
    "INCOMPLETE",
    "CONTEXT_LENGTH_EXCEEDED",
    "TIMEOUT",
)

/**
 * 一个会话文件的结构检查：合法返回 null，不合法返回一句人话原因。
 *
 * 判据就是读取端那几条硬不变量：
 *  1. 消息编号不重复，`role` / `status` 只取已知值；
 *  2. 根（`parent_id` 为 null）必须是提问（USER）——回答当根时整棵树没法按轮次成对展示；
 *  3. `parent_id` 必须指向本会话里已存在的消息，且**小于**自己（读取端按编号升序流式建树）；
 *  4. 每条边两端角色交替（提问下面是回答，回答下面是下一个提问）。
 *
 * 导出端写完自检、导入端判定要不要修，共用这一个函数：两边口径不一致，
 * 就会出现「自己导出的包自己读不进去」——这次要修的就是那个偏差。
 */
fun checkSessionTree(file: SessionFileDto): String? {
    val messages = file.messages
    if (messages.isEmpty()) return null
    val byId = HashMap<Long, ChatMessageDto>(messages.size * 2)
    for (message in messages) {
        if (byId.put(message.id, message) != null) {
            return "会话 ${file.id} 内消息编号重复：${message.id}"
        }
        if (message.role != "USER" && message.role != "ASSISTANT") {
            return "会话 ${file.id} 消息 ${message.id} 角色不合法：${message.role}"
        }
        if (message.status !in KNOWN_MESSAGE_STATUS) {
            return "会话 ${file.id} 消息 ${message.id} 状态不合法：${message.status}"
        }
    }
    val treeMode = messages.any { it.parentId != null }
    if (!treeMode) {
        // 老包：一条 parent_id 都没有，读取端按数组顺序串成单链。等价于「父 = 数组里前一条」，
        // 所以判据也按这条链来：首条必须是提问，相邻两条角色必须交替。
        if (messages.first().role != "USER") {
            return "会话 ${file.id} 的根消息必须是 USER（消息 ${messages.first().id} 是 ${messages.first().role}）"
        }
        messages.forEachIndexed { index, message ->
            if (index > 0 && messages[index - 1].role == message.role) {
                return "会话 ${file.id} 父子消息角色必须交替：${message.id}"
            }
        }
        return null
    }
    for (message in messages) {
        val parentId = message.parentId
        if (parentId == null) {
            if (message.role != "USER") {
                return "会话 ${file.id} 的根消息必须是 USER（消息 ${message.id} 是 ${message.role}）"
            }
        } else {
            if (parentId >= message.id) {
                return "会话 ${file.id} 父消息编号必须小于子消息：${message.id} → $parentId"
            }
            val parent = byId[parentId]
                ?: return "会话 ${file.id} 消息 ${message.id} 的父消息缺失：$parentId"
            if (parent.role == message.role) {
                return "会话 ${file.id} 父子消息角色必须交替：${message.id} → $parentId"
            }
        }
    }
    return null
}

/**
 * 解析归档时间戳：UTC、Z 结尾、小数秒位数不固定。
 * 解析失败直接报错而不是回退到 0：时间戳错了会让整个会话的排序散架，静默兜底比报错更难查。
 */
fun parseTimestamp(value: String): Long {
    val text = value.trim()
    if (text.isEmpty()) throw ArchiveException("归档时间戳为空")
    return try {
        Instant.parse(text).toEpochMilli()
    } catch (e: DateTimeParseException) {
        throw ArchiveException("归档时间戳格式不合法：$text", e)
    }
}

/** 导出用：毫秒转 UTC ISO8601，与官方 new Date(ms).toISOString() 等价。 */
fun formatTimestamp(millis: Long): String = Instant.ofEpochMilli(millis).toString()

/**
 * 本地消息 id ← 归档编号。
 *
 * 归档用「会话内递增整数」编消息（`parent_id` 指向另一个整数），本地主键是字符串、自增规则不同，
 * 两套编号必须能互相对上：导入时把归档编号编进本地 id，导出时再按同一套规则反解出来，
 * 归档里的 `parent_id` 就不会在往返一趟之后变成另一棵树。
 */
fun localMessageId(sessionId: String, archiveId: Long): String = "arc-$sessionId-$archiveId"

/** 本地消息 id → 归档编号；不是归档导入的行（本机新建）返回 null。 */
fun archiveIdOf(sessionId: String, localId: String): Long? {
    val prefix = "arc-$sessionId-"
    if (!localId.startsWith(prefix)) return null
    return localId.substring(prefix.length).toLongOrNull()
}

/** 会话 ID 会拼进 ZIP 条目名，含分隔符就会写到别的目录里去。 */
fun requireSafeSessionId(id: String): String {
    val ok = id.isNotEmpty() && id != "." && id != ".." && !id.contains('/') && !id.contains('\\')
    if (!ok) throw ArchiveException("归档会话 ID 不合法：$id")
    return id
}

fun sessionPath(sessionId: String): String = "chat_sessions/${requireSafeSessionId(sessionId)}.json"

/** 会话图片目录，带结尾斜杠（与官方一致，判断前缀时用）。 */
fun sessionFilesDir(sessionId: String): String = "chat_sessions/${requireSafeSessionId(sessionId)}_files/"

/** 路径分隔符换成下划线；空、. 与 .. 换成 unnamed。官方同名规则，导出成品必须能被再次导入。 */
fun safeName(name: String): String {
    val replaced = name.replace('\\', '_').replace('/', '_')
    return if (replaced.isEmpty() || replaced == "." || replaced == "..") "unnamed" else replaced
}

/**
 * 条目名比较前统一成 Unicode NFC。
 *
 * 上游导出端写图片条目名时就做 NFC（paths.ts: imagePath 末尾 `.normalize('NFC')`），
 * 但归档可能被 macOS 等工具重新打包成 NFD：同一个文件名两种字节序列，
 * 只做字符串相等会「引用对不上条目」，结果是图片静默不落地、不报错。
 * 因此写条目名与比对引用两侧都先归一化。
 */
fun normalizePath(path: String): String = Normalizer.normalize(path, Normalizer.Form.NFC)

fun imagePath(sessionId: String, fileId: String, fileName: String): String =
    normalizePath("${sessionFilesDir(sessionId)}${safeName(fileId)}_${safeName(fileName)}")

/** 会话 JSON 条目对应的会话 ID；不是会话条目时返回 null。 */
fun parseSessionPath(path: String): String? {
    val match = Regex("^chat_sessions/([^/]+)\\.json$").find(path) ?: return null
    return match.groupValues[1]
}

/** 会话图片条目所属的会话 ID；不是图片条目时返回 null。 */
fun parseSessionFilesPath(path: String): Pair<String, String>? {
    val match = Regex("^chat_sessions/([^/]+)_files/(.+)$").find(path) ?: return null
    return match.groupValues[1] to path
}
