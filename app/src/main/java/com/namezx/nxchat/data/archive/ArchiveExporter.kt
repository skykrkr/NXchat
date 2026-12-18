package com.namezx.nxchat.data.archive

import com.namezx.nxchat.data.db.AttachmentEntity
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.data.db.MessageTreeRepair
import com.namezx.nxchat.data.db.SessionEntity
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 一次导出里一个会话的全部数据。 */
data class ExportSession(
    val session: SessionEntity,
    val messages: List<MessageEntity>,
    val attachments: List<AttachmentEntity>,
)

/**
 * 因为结构修不好而被跳过的会话。
 *
 * **不写进归档**是刻意的：宁可少一个会话并在这里写明原因，也不产出一份「自己都拒收」的包
 * ——导入端会拒收结构自检不通过的归档，那种包的代价是整份备份作废。
 */
data class SkippedExportSession(
    val id: String,
    val title: String,
    val messageCount: Int,
    /** 一句人话原因，直接拼进导出结果给用户看。 */
    val reason: String,
)

data class ArchiveExportResult(
    /** 真正写进归档的会话数（被跳过的不算）。 */
    val sessionCount: Int,
    val messageCount: Int,
    val attachmentCount: Int,
    val byteCount: Long,
    /** 导出时被自动纠正过结构的会话数（根不是提问 / 角色不交替的历史脏数据）。 */
    val repairedSessionCount: Int = 0,
    /** 被纠正掉的「根不是提问」的根数，导出结果里报告用。 */
    val repairedRootCount: Int = 0,
    /**
     * 修不好、被跳过的会话（条数与原因都在里面）：报告用「跳过 N 个会话：原因」。
     * 空列表 = 全部写进归档了。
     */
    val skippedSessions: List<SkippedExportSession> = emptyList(),
) {
    val skippedSessionCount: Int get() = skippedSessions.size
}

/**
 * 生成 chat-demo 同格式 ZIP：manifest.json → 全部会话 JSON → 会话索引 → 图片原件。
 * 条目顺序不能变：读取端要求 manifest 是第一个条目，索引在全部会话之后。
 *
 * 写的是 DEFLATE（java 默认），读取端同时支持 STORE 与 DEFLATE，压缩比更划算；
 * 不用 ZipFile 之外的东西，也不引第三方库。
 *
 * **写之前先自检、能修就修**（[ExportTree]）：根必须是提问、`parent_id` 必须指向已存在且更小的编号、
 * 父子角色必须交替。历史脏数据（老版本按时间戳落库，回答被当成了根）在这里被重挂成「提问根」；
 * 真修不了的会话跳过并进 [ArchiveExportResult.skippedSessions]，绝不产出一份读取端会拒收的包。
 */
object ArchiveExporter {

    /**
     * @param items 会话按界面顺序传入即可，导出顺序不影响可读性
     * @param out 归档输出流（调用方负责关闭）
     */
    fun write(out: OutputStream, items: List<ExportSession>): ArchiveExportResult {
        val counting = CountingOutputStream(out)
        var messageCount = 0
        var attachmentCount = 0
        var repairedSessions = 0
        var repairedRoots = 0
        val skipped = ArrayList<SkippedExportSession>()
        val written = ArrayList<ExportSession>(items.size)
        val usedImageNames = HashSet<String>()

        ZipOutputStream(counting).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST_PATH))
            zip.write(archiveJson.encodeToString(ManifestDto.serializer(), ManifestDto(EXPORT_FORMAT_VERSION)).toByteArray())
            zip.closeEntry()

            val index = ArrayList<SessionIndexEntryDto>(items.size)

            for (item in items) {
                val built = buildSessionFile(item)
                when (built) {
                    is SessionBuild.Skipped -> skipped += SkippedExportSession(
                        id = item.session.id,
                        title = item.session.title,
                        messageCount = item.messages.size,
                        reason = built.reason,
                    )

                    is SessionBuild.Ok -> {
                        val file = built.file
                        zip.putNextEntry(ZipEntry(sessionPath(item.session.id)))
                        zip.write(archiveJson.encodeToString(SessionFileDto.serializer(), file).toByteArray())
                        zip.closeEntry()
                        messageCount += file.messages.size
                        written += item
                        if (built.repair != null) {
                            repairedSessions++
                            repairedRoots += built.repair.abnormalRootCount
                        }
                    }
                }
                if (built is SessionBuild.Ok) {
                    index += SessionIndexEntryDto(
                        id = built.file.id,
                        title = built.file.title,
                        pinned = false,
                        messageCount = built.file.messages.size,
                        insertedAt = built.file.insertedAt,
                        updatedAt = built.file.updatedAt,
                    )
                }
            }

            zip.putNextEntry(ZipEntry(INDEX_PATH))
            zip.write(archiveJson.encodeToString(kotlinx.serialization.builtins.ListSerializer(SessionIndexEntryDto.serializer()), index).toByteArray())
            zip.closeEntry()

            // 图片放在最后写：读取端按前缀判断，顺序上与官方产物一致。
            // 只写真正进了归档的会话的图片：被跳过会话的图片写进去只会变成没人引用的垃圾条目。
            for (item in written) {
                for (attachment in item.attachments) {
                    val path = imageEntryPath(item.session.id, attachment) ?: continue
                    if (!usedImageNames.add(path)) continue
                    val local = attachment.localPath ?: continue
                    val file = File(local)
                    if (!file.isFile) continue
                    zip.putNextEntry(ZipEntry(path))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    attachmentCount++
                }
            }
        }

        return ArchiveExportResult(
            sessionCount = written.size,
            messageCount = messageCount,
            attachmentCount = attachmentCount,
            byteCount = counting.count,
            repairedSessionCount = repairedSessions,
            repairedRootCount = repairedRoots,
            skippedSessions = skipped,
        )
    }

    /** 图片在归档里的条目名；非图片或没有原件时返回 null（只有元数据，本来就没有字节可写）。 */
    private fun imageEntryPath(sessionId: String, attachment: AttachmentEntity): String? {
        if (!attachment.isImage) return null
        // 附件 ID 形如 "{fileId}@{sessionId}"，归档里的 ID 只取前半段，保持与官方一致。
        val fileId = attachment.id.substringBefore('@')
        return imagePath(sessionId, fileId, attachment.fileName)
    }

    /** 一个会话的构建结果：要么写出，要么带着原因跳过。 */
    private sealed interface SessionBuild {
        class Ok(val file: SessionFileDto, val repair: MessageTreeRepair.Plan?) : SessionBuild

        class Skipped(val reason: String) : SessionBuild
    }

    /**
     * 本地会话 → 一个归档会话文件。
     *
     * 两件事必须同时成立：
     *  1. **保树**：`parent_id` 按本地消息树重建（重新编号后），被放弃的分支照样写出去；
     *     `current_message_id` = 当前路径末端（从根沿 `selectedChildId` 走到 null 的那条）。
     *  2. **保序**：读取端不变量是「数组按 id 升序」且 `parent_id < id`，所以编号按「父一定排在子前面」
     *     的顺序（前序）重新分配，而不是照抄传入顺序。
     *
     * 写之前先让 [ExportTree] 判一次：历史脏链（根是 ASSISTANT）在那里被重挂成「提问根」；
     * 重挂完还是拼不出合法树就跳过这个会话（[SessionBuild.Skipped]），并把原因带回导出结果。
     *
     * 为什么重新编号、不沿用 `archiveId`：本地主键是字符串、归档是整数；导入后放弃分支的消息与
     * 本地新建的消息混在一张表里，沿用旧编号会漏号，也会出现「父编号大于子编号」——读取端直接判非法。
     * 旧编号仍留在 `archiveId` / `archiveParentId` 两列（对账用），这里只在它们**是唯一父指针来源**时反解。
     *
     * **顺序不许在这里另立一套**：调用方（`ChatRepository.collectExportSessions`）给的是
     * `MessageOrder.ASC`（ordinal 为主）读出来的行，`inserted_at` 原样写回。
     * 若在这里按时间重排，那种「回答比提问早几毫秒」的会话往返一次就被写成倒序的链。
     */
    private fun buildSessionFile(item: ExportSession): SessionBuild {
        val tree = ExportTree.of(item.messages)
            ?: return SessionBuild.Skipped(
                "根不是 USER，且沿父链 / 归档编号都拼不出合法的「提问-回答」链" +
                    "（${item.messages.size} 条消息）",
            )
        val messages = ArrayList<ChatMessageDto>(tree.order.size)
        for (message in tree.order) {
            val number = tree.numberOf.getValue(message.id)
            val isUser = message.role == "user"
            val attachments = item.attachments.filter { it.messageId == message.id }
            val fragments = buildFragments(message, attachments) { attachment ->
                imageEntryPath(item.session.id, attachment)?.takeIf { it.isNotEmpty() }
            }
            messages += ChatMessageDto(
                id = number,
                parentId = tree.parentNumberOf[message.id],
                role = if (isUser) "USER" else "ASSISTANT",
                // 提问在归档数据里恒为 FINISHED；助手沿用本地状态。
                // STOPPED 是本机自有的取值（归档格式没有），导出时并到 INCOMPLETE：
                // 否则归档里出现格式外的状态，读取端与本机导入端都会判成「状态不合法」直接拒收。
                status = if (isUser) {
                    MessageStatus.FINISHED
                } else if (message.status == MessageStatus.STOPPED) {
                    MessageStatus.INCOMPLETE
                } else {
                    message.status
                },
                thinkingEnabled = message.thinkingEnabled || message.thinking.isNotEmpty(),
                searchEnabled = message.searchEnabled || message.searchJson != null,
                accumulatedTokenUsage = accumulatedUsage(
                    input = message.inputTokens,
                    cacheCreation = message.cacheCreationTokens,
                    cacheRead = message.cacheReadTokens,
                    output = message.outputTokens,
                ),
                insertedAt = formatTimestamp(message.createdAt),
                fragments = fragmentJsonElements(fragments),
                // 元信息快照只属于回答行：user 行恒写 null；assistant 原样带出（null 就写 null）
                metaReminder = if (isUser) null else message.metaReminder,
            )
        }
        val file = SessionFileDto(
            id = item.session.id,
            // 官方约定：空标题写 null，导入时再还原成空串。
            title = item.session.title.ifBlank { null },
            // 归档不保存置顶，恒写 false。
            pinned = false,
            // 空会话没有当前消息可指，官方约定写 0。
            currentMessageId = tree.currentMessageId,
            insertedAt = formatTimestamp(item.session.createdAt),
            updatedAt = formatTimestamp(item.session.updatedAt),
            messages = messages,
        )
        // 写完再按读取端的判据自检一遍（编号、根角色、父子交替、父编号更小）。
        // 这一步防的是「重挂逻辑自己写错」：真出现时跳过这个会话，也不写出废包。
        val problem = checkSessionTree(file)
        if (problem != null) {
            return SessionBuild.Skipped("自检未通过：$problem")
        }
        return SessionBuild.Ok(file, tree.repair)
    }

    /**
     * 导出前的重编号：把本地父子关系翻译成归档编号。
     *
     * 父指针来源按优先级取：
     *  1. 本地 `parentId`：新导入的行与本机新建的行都有；
     *  2. 归档编号 `archiveParentId`：本次改动之前导入的行只有这一列（本地父指针为空），
     *     靠它还能把树捡回来，不用重新导入一次；
     *  3. 传进来的顺序：更老的线性数据（两列都没有），按顺序串链，与以前的行为一致。
     *
     * 取到的链先交给 [MessageTreeRepair]：合法就原样用；不合法（老库的历史脏链）按
     * 「归档编号复原 → 顺序 + 倒挂对交换」修好再用；两种都修不出来时返回 null，调用方跳过该会话。
     */
    private class ExportTree(
        /** 写进归档的顺序：父一定排在子之前，所以编号天然满足 `parent_id < id`。 */
        val order: List<MessageEntity>,
        /** 本地 id → 归档编号（1 基）。 */
        val numberOf: Map<String, Long>,
        /** 本地 id → 父的归档编号；根、以及「父编号不小于自己」的脏边一律为 null。 */
        val parentNumberOf: Map<String, Long?>,
        /** 写进 `current_message_id` 的值：空会话为 0。 */
        val currentMessageId: Long,
        /** 非 null 表示这个会话被修过（根不是 USER / 角色不交替），导出结果据此报数。 */
        val repair: MessageTreeRepair.Plan?,
    ) {
        companion object {

            fun of(rows: List<MessageEntity>): ExportTree? {
                if (rows.isEmpty()) {
                    return ExportTree(emptyList(), emptyMap(), emptyMap(), 0L, null)
                }
                val indexById = HashMap<String, Int>(rows.size * 2)
                rows.forEachIndexed { index, row -> indexById[row.id] = index }
                val rawParents = parentLinks(rows, indexById)
                val roles = rows.map { if (it.role == "user") MessageTreeRepair.USER else MessageTreeRepair.ASSISTANT }
                val times = rows.map { it.createdAt }
                val repair = MessageTreeRepair.plan(
                    roles = roles,
                    times = times,
                    parents = rawParents,
                    archiveParents = archiveParentLinks(rows, indexById),
                    currentLeaf = currentLeafIndex(rows, rawParents, indexById),
                )
                if (repair == null && !MessageTreeRepair.isLegal(roles, rawParents)) {
                    // 理论上到不了：plan 对不合法输入只会返回修好的结果或 null（修不了）。
                    return null
                }
                val parents = repair?.parents() ?: rawParents

                // 子节点按传入顺序（ordinal 为主）挂上：兄弟版本的先后就是这个顺序
                val children = HashMap<Int, MutableList<Int>>(rows.size * 2)
                val roots = ArrayList<Int>()
                for (index in rows.indices) {
                    val parent = parents[index]
                    if (parent == null) roots += index else children.getOrPut(parent) { ArrayList(2) } += index
                }

                val order = ArrayList<MessageEntity>(rows.size)
                val visited = HashSet<Int>(rows.size * 2)
                fun visit(index: Int) {
                    if (!visited.add(index)) return
                    order += rows[index]
                    children[index]?.forEach { visit(it) }
                }
                roots.forEach { visit(it) }
                // 兜底：指不到根的脏数据（环、悬空父指针）按传入顺序补进来，一条都不丢
                rows.indices.forEach { visit(it) }

                val numberOf = LinkedHashMap<String, Long>(order.size)
                order.forEachIndexed { position, row -> numberOf[row.id] = position + 1L }
                val parentNumberOf = HashMap<String, Long?>(order.size * 2)
                for (row in order) {
                    val mine = numberOf.getValue(row.id)
                    // 只有「编号比自己小」的父才写得出去：读取端要求 parent_id < id，
                    // 脏数据里万一有环，宁可在产物里把它当成根，也不产出一份读不了的包。
                    parentNumberOf[row.id] = parents[indexById.getValue(row.id)]
                        ?.let { numberOf[rows[it].id] }
                        ?.takeIf { it < mine }
                }
                val currentIndex = when {
                    repair != null -> repair.currentPath.lastOrNull()
                    else -> currentLeafIndex(rows, parents, indexById)
                }
                return ExportTree(
                    order = order,
                    numberOf = numberOf,
                    parentNumberOf = parentNumberOf,
                    currentMessageId = currentIndex?.let { numberOf[rows[it].id] } ?: 0L,
                    repair = repair,
                )
            }

            /** 父指针来源，见 [ExportTree] 的类注释。父不在本次导出的行里时按根处理，不写悬空指针。 */
            private fun parentLinks(
                rows: List<MessageEntity>,
                indexById: Map<String, Int>,
            ): List<Int?> {
                // 归档编号 → 下标。旧导入的行只有 `archiveParentId`，按编号查回本地行，
                // 比从 id 字符串反解更稳（本地 id 的形状改了也不会失效）。
                val byArchiveId = HashMap<Long, Int>(rows.size * 2)
                rows.forEachIndexed { index, row -> row.archiveId?.let { byArchiveId[it] = index } }
                return when {
                    rows.any { it.parentId != null } -> rows.map { row ->
                        row.parentId?.let { indexById[it] }
                    }

                    rows.any { it.archiveParentId != null } -> rows.map { row ->
                        row.archiveParentId?.let { byArchiveId[it] }
                    }

                    else -> rows.indices.map { if (it == 0) null else it - 1 }
                }
            }

            /**
             * 归档编号给出的父指针（`archiveParentId` → 同会话里 `archiveId` 相等的那条行）。
             *
             * 整份会话都带归档编号时才可用（本机新建的行没有编号，硬用会把它挂失）；
             * 不可用时返回 null，让修复规则退到「顺序」那条路。
             */
            private fun archiveParentLinks(
                rows: List<MessageEntity>,
                indexById: Map<String, Int>,
            ): List<Int?>? {
                if (rows.any { it.archiveId == null }) return null
                val byArchiveId = HashMap<Long, Int>(rows.size * 2)
                rows.forEachIndexed { index, row -> byArchiveId[row.archiveId!!] = index }
                return rows.map { row ->
                    row.archiveParentId?.let { parent ->
                        byArchiveId[parent]?.takeIf { it != indexById.getValue(row.id) }
                    }
                }
            }

            /**
             * 现在这条路径的末端下标（根沿 `selectedChildId` 到 null 的那一条）。
             * 只给修复规则当偏好用：修完还要尽量保留用户当初选中的那条分支。
             */
            private fun currentLeafIndex(
                rows: List<MessageEntity>,
                parents: List<Int?>,
                indexById: Map<String, Int>,
            ): Int? {
                if (rows.isEmpty()) return null
                val selected = rows.map { row -> row.selectedChildId?.let { indexById[it] } }
                // 根的选择规则、走子节点的顺序与老库修复、导入端共用一份（`MessageTreeRepair`）
                return MessageTreeRepair.currentLeafIndex(selected, parents)
            }
        }
    }

    /**
     * 四列用量合成归档里的「累计 token」，**永远返回一个值**（未知按 0）。
     *
     * 为什么不再返回 null：chat-demo 读取端把 `accumulated_token_usage` 当必填，
     * 缺这个字段整份归档会被拒收——也就是说「未知就不写」会把我们自己的导出包变成对方读不了的包。
     * 约定：**优先兼容，未知也写 0**。代价是导出文件里分不出「未知」与「真 0」，
     * 这个代价只落在文件上：本地库里的用量列仍用 null 表示未知，统计与对账看库不看文件。
     *
     * 求和口径照上游（services/chat/history/toArchive.ts:200-207）：
     * `input_tokens + cache_creation_input_tokens + cache_read_input_tokens + output_tokens`，
     * 其中 input_tokens 只是「未命中缓存的输入」（services/api/types.ts:194），
     * 少算缓存两项会把命中缓存的会话严重低估。拿得到的字段相加，拿不到的按 0 计。
     */
    private fun accumulatedUsage(input: Int?, cacheCreation: Int?, cacheRead: Int?, output: Int?): Int =
        listOfNotNull(input, cacheCreation, cacheRead, output).sum()

    /** write() 的字节计数包装：导出结果要报产物大小，另开一次文件统计没必要。 */
    private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        var count: Long = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }
    }
}
