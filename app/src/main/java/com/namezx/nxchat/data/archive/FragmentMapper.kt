package com.namezx.nxchat.data.archive

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.namezx.nxchat.data.db.AttachmentEntity
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.data.db.decodeThinkingParts
import com.namezx.nxchat.data.db.encodeThinkingParts
import kotlin.math.roundToInt

/**
 * 归档片段与本地消息字段之间的双向映射。
 *
 * 本地消息是线性的两列（正文、思考）+ 一段结构化 JSON，归档是同一条消息里有序的片段数组，
 * 两个方向都不能无损相等。取舍写在这里，别在别处再猜一次：
 *  - REQUEST / RESPONSE 拼成本地正文；
 *  - THINK 拼成思考正文，elapsed_secs 取第一个非空值（一条消息只显示一个耗时）。
 *    **每个 THINK 片段就是一段思考**，所以导入时顺手把分段边界也算出来存进 thinkingParts，
 *    导出时按段还原成多个 THINK 片段——分段一来一回不丢（块号除外，归档格式里没有这个字段）；
 *  - TEMPLATE_RESPONSE 是服务端模板（报错、拒绝提示）：错误类进 error 列，正常类拼在正文末尾；
 *  - 其余片段（TOOL_SEARCH / TOOL_OPEN / TOOL_FIND / READ_LINK / FILE / TIP ...）原样进 searchJson，
 *    导出时整段还原，避免「凭正文重编工具步骤」这种二次加工。
 *
 * 本机 searchJson 有两种形状，读取端都认：
 *  - 裸数组 `[...]`：导入的归档与早期本机数据，没有内容块序号；
 *  - 包装对象 `{"v":1,"fragments":[...],"blocks":[...]}`：本机生成的记录，`blocks` 与 `fragments`
 *    一一对应，是本机界面按内容块序号交错排列思考段与工具行的依据。
 * 导出（[buildFragments]）只取片段本身，写出的归档里没有包装对象与块号，与官方格式一致。
 */

/** 一条归档消息映射后的本地字段（不含 id / 时间等由调用方决定的列）。 */
internal data class MappedMessage(
    val text: String,
    val thinking: String,
    val thinkingSeconds: Int?,
    val error: String?,
    /** 结构化片段（工具与搜索结果）的 JSON；没有则 null。 */
    val toolJson: String?,
    /** 思考分段边界的落盘编码（见 `encodeThinkingParts`）；只有一段或拒绝回复时为 null。 */
    val thinkingParts: String? = null,
    val attachments: List<MappedAttachment> = emptyList(),
)

internal data class MappedAttachment(
    val id: String,
    val fileName: String,
    val fileSize: Long,
    val isImage: Boolean,
    val width: Int?,
    val height: Int?,
    val tokenUsage: Int?,
    val insertedAt: Long,
    val exportPath: String?,
)

/** 逐片段解析：坏片段只丢自己，并计数，便于导入结果里如实报告丢了多少。 */
internal fun decodeFragments(
    elements: List<JsonElement>,
): Pair<List<ArchiveFragment>, Int> {
    val out = ArrayList<ArchiveFragment>(elements.size)
    var skipped = 0
    for (element in elements) {
        try {
            out += archiveJson.decodeFromJsonElement(ArchiveFragment.serializer(), element)
        } catch (e: Exception) {
            // 约定：无法解析的内容片段直接丢弃，不影响同一条消息的其余片段。
            skipped++
        }
    }
    return out to skipped
}

/** 出现错误状态但没有模板片段时补一句本地文案，避免界面出现「空白的失败消息」。 */
private fun noticeFor(status: String): String = when (status) {
    MessageStatus.CONTENT_FILTER -> "回复被内容安全策略拦截"
    MessageStatus.CONTEXT_LENGTH_EXCEEDED -> "上下文超出模型长度上限"
    MessageStatus.TIMEOUT -> "请求超时"
    MessageStatus.FAILED -> "生成失败"
    MessageStatus.INCOMPLETE, MessageStatus.WIP -> "生成为未完成"
    else -> ""
}

private fun isErrorStatus(status: String): Boolean =
    status == MessageStatus.FAILED ||
        status == MessageStatus.CONTEXT_LENGTH_EXCEEDED ||
        status == MessageStatus.TIMEOUT

/** 工具类片段：不进正文也不进思考，整段保留在 JSON 里。 */
private fun isToolFragment(fragment: ArchiveFragment): Boolean =
    fragment !is RequestFragment &&
        fragment !is ResponseFragment &&
        fragment !is TemplateResponseFragment &&
        fragment !is ThinkFragment

/** 本机 searchJson 包装对象的版本号。 */
private const val STORED_TOOLS_VERSION = 1

/**
 * 本机落库的工具片段与对应的内容块序号。
 *
 * [blocks] 为 null 表示这份数据没有可信的块号（旧裸数组、导入的归档、包装损坏），
 * 读取端按 -1 处理并退回出现顺序排列。
 */
internal data class StoredToolFragments(
    val fragments: List<ArchiveFragment>,
    val blocks: List<Int>? = null,
)

/** 纯片段数组（导入归档时写进本机库的形状）；任何片段为空时返回 null。 */
internal fun encodeFragments(fragments: List<ArchiveFragment>): String? =
    if (fragments.isEmpty()) null else archiveJson.encodeToString(fragmentListSerializer, fragments)

/**
 * 本机落库用：片段 + 一一对应的内容块序号。
 *
 * 块号与片段数量对不上时整份块号写成 -1（保留片段，只放弃排序依据），
 * 读取端见到负数同样按 -1 处理。没有任何片段时返回 null。
 */
internal fun encodeStoredTools(fragments: List<ArchiveFragment>, blocks: List<Int>): String? {
    if (fragments.isEmpty()) return null
    val storedBlocks = if (blocks.size == fragments.size) blocks else List(fragments.size) { -1 }
    val wrapper = JsonObject(
        mapOf(
            "v" to JsonPrimitive(STORED_TOOLS_VERSION),
            "fragments" to archiveJson.encodeToJsonElement(fragmentListSerializer, fragments),
            "blocks" to JsonArray(storedBlocks.map { JsonPrimitive(it) }),
        ),
    )
    return archiveJson.encodeToString(JsonObject.serializer(), wrapper)
}

/**
 * 解本机 searchJson：裸数组与包装对象都认。
 *
 * 坏 JSON / 未知版本 / 结构不对 → 空片段 + 无块号；包装里的块号长度不符或不是整数 →
 * 块号整份作废（null，读取端按 -1 降级），片段照常解出；单个负数块号只把那一项当 -1。
 */
internal fun decodeStoredTools(json: String?): StoredToolFragments {
    if (json.isNullOrBlank()) return StoredToolFragments(emptyList())
    return try {
        when (val root = archiveJson.parseToJsonElement(json)) {
            is JsonArray -> StoredToolFragments(archiveJson.decodeFromJsonElement(fragmentListSerializer, root))
            is JsonObject -> decodeWrappedTools(root)
            else -> StoredToolFragments(emptyList())
        }
    } catch (e: Exception) {
        StoredToolFragments(emptyList())
    }
}

private fun decodeWrappedTools(root: JsonObject): StoredToolFragments {
    val version = (root["v"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
    if (version != STORED_TOOLS_VERSION) return StoredToolFragments(emptyList())
    val elements = root["fragments"] as? JsonArray ?: return StoredToolFragments(emptyList())
    val (fragments, skipped) = decodeFragments(elements)
    if (fragments.isEmpty()) return StoredToolFragments(emptyList())
    // 有片段被丢弃时下标已经对不上块号，整份块号作废，不猜
    val blocks = if (skipped == 0) decodeBlocks(root["blocks"], fragments.size) else null
    return StoredToolFragments(fragments, blocks)
}

private fun decodeBlocks(element: JsonElement?, count: Int): List<Int>? {
    val array = element as? JsonArray ?: return null
    if (array.size != count) return null
    val out = ArrayList<Int>(count)
    for (item in array) {
        val primitive = item as? JsonPrimitive ?: return null
        if (primitive.isString) return null
        val value = primitive.content.toIntOrNull() ?: return null
        out += if (value < 0) -1 else value
    }
    return out
}

/** 反序列化本地存的工具片段（裸数组或包装对象都认）；损坏时当作没有，不让一条脏 JSON 拖垮整个会话的导出。 */
internal fun decodeStoredFragments(json: String?): List<ArchiveFragment> =
    decodeStoredTools(json).fragments

/** 用户消息：正文取所有 REQUEST 片段拼接；附件来自 FILE 片段。 */
internal fun mapUser(
    dto: ChatMessageDto,
    fragments: List<ArchiveFragment>,
): MappedMessage {
    val text = fragments.filterIsInstance<RequestFragment>().joinToString("") { it.content }
    val files = fragments.filterIsInstance<FileFragment>().flatMap { it.files }
    val attachments = files.map { entry ->
        MappedAttachment(
            id = entry.id,
            fileName = entry.fileName,
            fileSize = entry.fileSize,
            isImage = entry.isImage,
            width = entry.width,
            height = entry.height,
            tokenUsage = entry.tokenUsage,
            // 条目自带时间；缺失或坏格式时退回消息时间，附件时间只用于展示排序，退回不会错位到别的会话。
            insertedAt = runCatching { parseTimestamp(entry.insertedAt) }.getOrNull()
                ?: parseTimestamp(dto.insertedAt),
            exportPath = entry.exportPath,
        )
    }
    return MappedMessage(
        text = text,
        thinking = "",
        thinkingSeconds = null,
        error = null,
        toolJson = null,
        attachments = attachments,
    )
}

/** 助手消息：正文/思考/模板三分，拒绝回复只留模板、丢弃正文与思考。 */
internal fun mapAssistant(
    dto: ChatMessageDto,
    fragments: List<ArchiveFragment>,
): MappedMessage {
    val thinkFragments = fragments.filterIsInstance<ThinkFragment>()
    val thinkTexts = thinkFragments.map { it.content }
    val thinking = thinkTexts.joinToString("")
    val thinkingSeconds = thinkFragments.mapNotNull { it.elapsedSecs }.firstOrNull()?.roundToInt()

    val normal = fragments.filterIsInstance<ResponseFragment>().joinToString("") { it.content }
    val template = fragments.filterIsInstance<TemplateResponseFragment>().joinToString("") { it.content }
    val tools = fragments.filter(::isToolFragment)

    val refused = dto.status == MessageStatus.CONTENT_FILTER
    val text: String
    val error: String?
    when {
        // 拒绝：正文与思考都不可信，只保留模板提示（官方拒绝回复同样的处理）。
        refused -> {
            text = template
            error = null
        }
        isErrorStatus(dto.status) -> {
            text = normal
            error = template.ifBlank { noticeFor(dto.status) }
        }
        else -> {
            // 正常回复：模板（提示条）没有独立展示位，接在正文后面，比丢掉更容易发现问题。
            text = listOf(normal, template).filter { it.isNotBlank() }.joinToString("\n\n")
            error = null
        }
    }
    return MappedMessage(
        text = text,
        thinking = if (refused) "" else thinking,
        thinkingSeconds = if (refused) null else thinkingSeconds,
        error = error,
        toolJson = encodeFragments(tools),
        // 分段边界：一个 THINK 片段对应界面上的一个分步点（设计约定）。
        // 片段列表就在手上，不必再从整串里猜边界；块号一律 -1——归档格式没有 content_block 序号，
        // 读取端的 thinkSlots 见到负数会退回「思考在前、工具行按到达顺序在后」的降级排列。
        // 拒绝回复把思考整段丢掉，边界自然也不存（thinking 已经写成空串）。
        thinkingParts = if (refused) {
            null
        } else {
            encodeThinkingParts(thinking, thinkTexts, List(thinkTexts.size) { -1 })
        },
    )
}

/**
 * 导出方向：把本地一条消息还原成有序片段。
 * 顺序按「思考 → 工具步骤 → 正文 → 模板」固定排列：本地没有片段间顺序信息，
 * 固定顺序至少保证同一份数据每次导出字节一致（便于比对）。
 *
 * 思考有分段边界时按段写成多个 THINK 片段（一段一个），导入端会把它们再拼回来并重新算出边界，
 * 于是「导出→导入」一遍之后历史消息里的分步点数量不变。`elapsed_secs` 只挂在第一段：
 * 导入端取的是「第一个非空耗时」，写多份只会让不同片段带着互相矛盾的数字。
 */
internal fun buildFragments(
    message: MessageEntity,
    attachments: List<AttachmentEntity>,
    exportImagePath: (AttachmentEntity) -> String?,
): List<ArchiveFragment> {
    if (message.role == "user") {
        val files = attachments.map { item ->
            FileEntryDto(
                id = item.id,
                fileName = item.fileName,
                fileSize = item.fileSize,
                tokenUsage = item.tokenUsage,
                insertedAt = formatTimestamp(if (item.insertedAt > 0) item.insertedAt else message.createdAt),
                exportPath = exportImagePath(item),
                isImage = item.isImage,
                width = item.width,
                height = item.height,
            )
        }
        return buildList {
            if (files.isNotEmpty()) add(FileFragment(files))
            add(RequestFragment(message.text))
        }
    }

    val out = ArrayList<ArchiveFragment>()
    if (message.thinking.isNotEmpty()) {
        val stored = decodeThinkingParts(message.thinkingParts, message.thinking)
        if (stored != null) {
            stored.parts.forEachIndexed { index, part ->
                out += ThinkFragment(part, if (index == 0) message.thinkingSeconds?.toDouble() else null)
            }
        } else {
            // 没有边界 / 边界不可信：照旧整串写成一段（读数端降级成一段，语义一致）
            out += ThinkFragment(message.thinking, message.thinkingSeconds?.toDouble())
        }
    }
    out += decodeStoredFragments(message.searchJson)
    val refused = message.status == MessageStatus.CONTENT_FILTER
    if (refused) {
        // 拒绝回复：正文列里存的就是模板，重新写出成 TEMPLATE_RESPONSE。
        out += TemplateResponseFragment(message.text)
    } else {
        if (message.text.isNotEmpty()) out += ResponseFragment(message.text)
        // 错误文案导出成模板，导入端会再按状态归到 error 列，来回一趟不丢提示。
        val error = message.error
        if (!error.isNullOrBlank()) out += TemplateResponseFragment(error)
    }
    return out
}
