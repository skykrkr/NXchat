package com.namezx.nxchat.data.archive

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.namezx.nxchat.data.db.AttachmentEntity
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageTreeRepair
import com.namezx.nxchat.data.db.SessionEntity
import com.namezx.nxchat.data.db.SessionSource
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 解析结果：一次性交给 Repository 写库。
 * 只装纯数据、不装 DAO —— 解析层不碰数据库，事务边界留给调用方。
 */
data class PlannedArchive(
    val formatVersion: Int,
    val sessions: List<SessionEntity>,
    val messages: List<MessageEntity>,
    val attachments: List<AttachmentEntity>,
    val skippedFragmentCount: Int,
    val writtenImageCount: Int,
    /**
     * 被拒绝的图片条目数：条目名规范化后落在了图片根目录之外（如 `../../evil.png`），
     * 一律不落盘、不写附件本地路径，只计数。归档来源不可信，越界条目按攻击处理，不按损坏处理。
     */
    val rejectedEntryCount: Int = 0,
    /**
     * 导入时被纠正的会话数：包里的树不合法（根是 ASSISTANT / 父子角色不交替，历史坏版本导出的包），
     * 这里按「倒挂对换回来」重挂成合法树，而不是把整份归档拒掉。上面三条消息集合一条都不会少。
     */
    val repairedSessionCount: Int = 0,
    /** 被纠正掉的「根不是提问」的根数（导入结果里报告用）。 */
    val repairedRootCount: Int = 0,
    /** 修不出合法树、按孤儿根保留（消息可见、一条不丢）的会话数。 */
    val orphanSessionCount: Int = 0,
    /**
     * 被 `FILE` 片段引用、但归档里**确实找不到**对应图片条目的附件数。
     *
     * 这个数以前是隐形的：条目顺序一变（第三方重打包）或文件名被改写，图片就悄悄不落地，
     * 导入结果仍然报「成功」。现在一律计数并写进结果文案（「缺附件 N 个」），
     * 用户至少知道有几张图没进来。
     */
    val missingAttachmentCount: Int = 0,
    /** 落地了、但文件头认不出真实类型的图片数：MIME 保持空、扩展名原样，并计入「未知类型 N 个」。 */
    val unknownImageTypeCount: Int = 0,
)

/**
 * 读 `deepseek_data-*.zip`（manifest.json + 会话 JSON + 索引 + 图片），开源 chat-demo 与官方 App 导出是同一套格式。
 *
 * **为什么按中央目录读（[ZipFile]）而不是顺序流（ZipInputStream）**：
 * 导出包里的 JSON 条目是 DEFLATE，而图片条目可能是 **STORED + 数据描述符**（通用标志位 3）。
 * JDK 的 `ZipInputStream` 明确拒绝这种组合（`ZipException: only DEFLATED entries can have EXT descriptor`），
 * 顺序读到第一张图就整份导入失败——这正是「只能读部分样本、读不了完整导出包」的根因。
 * [ZipFile] 从中央目录拿大小与 CRC，两种压缩方式都读得动，内存占用不变（逐条目流式拷贝）。
 *
 * 严格与宽松的分界：容器、元数据、消息树非法 → 整份归档报错（宁可拒绝，也不要导入半份错数据）；
 * 单个内容片段非法 → 丢那一个片段并计数。
 *
 * **两条入口都接受进度回调**：导出包可能有一千多个条目、上百 MB，界面拿不到任何比例时用户会当成卡死
 * （我们的导入是覆盖式的，中途退出等于白跑一趟）。进度按**会话**报，见 [ImportProgress]。
 *
 * **附件按会话取、不依赖条目顺序**：解析前先把中央目录扫一遍建成 [AttachmentIndex]，
 * 每读完一个会话就当场把它的图片取出来落盘并回填 MIME/扩展名。这样标准布局与第三方重打包的
 * 目录/命名写法都能取到图；真取不到就计数（见 [PlannedArchive.missingAttachmentCount]），
 * 不许再出现「导入成功但图没了」。
 */
object ArchiveImporter {

    /**
     * 从磁盘上的归档文件解析。界面导入走这条（不必先把上百 MB 的包复制一遍）。
     *
     * @param file 归档 ZIP
     * @param objectsDir 图片原件落地根目录；null 表示只解析元数据、不落盘
     *   （此时不判定附件缺失：没有落盘这个动作，就谈不上「取不到」）
     * @param onProgress 进度回调，在调用线程（导入方的 IO 线程）上按会话触发；null 表示不要进度
     */
    fun read(
        file: File,
        objectsDir: File?,
        onProgress: ((ImportProgress) -> Unit)? = null,
    ): PlannedArchive {
        // 不是 ZIP（或 ZIP 中央目录损坏）时给用户一句人话，不要把 ZipException 直接抛到界面
        val zip = try {
            ZipFile(file)
        } catch (e: IOException) {
            throw ArchiveException("这不是有效的归档 ZIP：${file.name}", e)
        }
        return zip.use { readEntries(it, objectsDir, onProgress) }
    }

    /**
     * 从字节流解析：先落到临时文件再按上面那条路径读。
     *
     * 落盘这一步是为了让「流」与「文件」两条入口共用同一套解析逻辑——
     * 如果为了省这次复制而用 ZipInputStream，导出包的 STORED 图片条目就读不了（见类注释）。
     *
     * @param input 归档字节流（调用方负责关闭）
     */
    fun read(
        input: InputStream,
        objectsDir: File?,
        onProgress: ((ImportProgress) -> Unit)? = null,
    ): PlannedArchive {
        val temp = File.createTempFile("chatdemo-archive", ".zip")
        try {
            input.use { source -> temp.outputStream().use { target -> source.copyTo(target) } }
            return read(temp, objectsDir, onProgress)
        } finally {
            temp.delete()
        }
    }

    private fun readEntries(
        zip: ZipFile,
        objectsDir: File?,
        onProgress: ((ImportProgress) -> Unit)?,
    ): PlannedArchive {
        // 第一遍只读中央目录：拿到条目清单与「会话总数」。
        // 进度需要分母，而会话总数只有扫完目录才知道；不读内容，代价可以忽略。
        val entries = ArrayList<ZipEntry>()
        val sessionIds = LinkedHashSet<String>()
        val all = zip.entries()
        while (all.hasMoreElements()) {
            val entry = all.nextElement()
            if (entry.isDirectory) continue
            entries += entry
            parseSessionPath(entry.name)?.let { sessionIds += it }
        }
        if (entries.isEmpty()) throw ArchiveException("归档缺少 $MANIFEST_PATH")
        if (entries.first().name != MANIFEST_PATH) {
            throw ArchiveException("归档第一个条目必须是 $MANIFEST_PATH，实际是 ${entries.first().name}")
        }
        // 附件索引：官方布局与第三方重打包布局一起认，且与条目物理顺序无关
        val attachmentIndex = AttachmentIndex.build(entries.map { it.name }, sessionIds)
        onProgress?.invoke(ImportProgress(0, sessionIds.size))

        val sessions = ArrayList<SessionEntity>()
        val messages = ArrayList<MessageEntity>()
        val attachments = ArrayList<AttachmentEntity>()
        val importedIds = HashSet<String>()
        /** 已落地的条目名 → 落盘结果：同一张图被多个附件引用时只写一次。 */
        val landedFiles = HashMap<String, LandedFile>()
        var skippedFragments = 0
        var writtenImages = 0
        var rejectedEntries = 0
        var missingAttachments = 0
        var unknownImageTypes = 0
        var repairedSessions = 0
        var repairedRoots = 0
        var orphanSessions = 0
        var formatVersion = 0
        var manifestSeen = false
        var index: List<SessionIndexEntryDto>? = null
        var processedSessions = 0

        var first = true
        for (entry in entries) {
            val path = entry.name

            if (first) {
                formatVersion = checkManifest(readText(zip, entry, path))
                manifestSeen = true
                first = false
                continue
            }

            val sessionId = parseSessionPath(path)
            when {
                path == USER_PATH -> Unit // 账号信息不导入，读到即忽略

                sessionId != null -> {
                    // 会话 JSON 与索引的先后不再卡：重打包会把索引写到中间甚至最前，
                    // 完整性由循环末尾的「索引集合 == 实际会话集合」保证，那一关比顺序更硬。
                    requireSafeSessionId(sessionId)
                    if (!importedIds.add(sessionId)) throw ArchiveException("归档内会话重复：$sessionId")
                    val file = readSessionFile(zip, entry, path)
                    if (file.id != sessionId) throw ArchiveException("会话 ID 与条目名不一致：$path")
                    val tree = sessionTree(file)
                    val built = buildMessages(sessionId, tree)
                    messages += built.messages
                    skippedFragments += built.skippedFragments
                    if (tree.repaired) {
                        repairedSessions++
                        repairedRoots += tree.repairedRootCount
                    }
                    if (tree.orphan) orphanSessions++
                    // 附件在读完这个会话的 JSON 后立刻取：与图片条目排在前面还是后面无关
                    val rows = built.attachments.toMutableList()
                    if (objectsDir != null) {
                        val landed = landSessionImages(
                            zip = zip,
                            sessionId = sessionId,
                            items = rows,
                            index = attachmentIndex,
                            objectsDir = objectsDir,
                            landedFiles = landedFiles,
                        )
                        writtenImages += landed.written
                        rejectedEntries += landed.rejected
                        missingAttachments += landed.missing
                        unknownImageTypes += landed.unknownType
                    }
                    attachments += rows
                    val createdAt = parseTimestamp(file.insertedAt)
                    val updatedAt = parseTimestamp(file.updatedAt)
                    // 「最后一条消息」的时间取全部消息里最晚的那条：导入进来的已经不是一条链，
                    // 数组末尾不再等于最新的那条。
                    val lastMessageAt = built.messages.maxOfOrNull { it.createdAt } ?: 0L
                    sessions += SessionEntity(
                        id = sessionId,
                        // 归档用 null 表示「没有标题的会话」，本地用空串，由界面显示「新对话」。
                        title = file.title.orEmpty(),
                        createdAt = createdAt,
                        // 归档的 updated_at 若早于最后一条消息，取后者：否则列表排序会把新会话排到很后面。
                        updatedAt = maxOf(updatedAt, lastMessageAt, createdAt),
                        // 归档格式把 pinned 恒定为 false，置顶状态本来就不在导出范围内。
                        pinned = false,
                        source = SessionSource.IMPORTED,
                    )
                    processedSessions++
                    onProgress?.invoke(ImportProgress(processedSessions, sessionIds.size))
                }

                path == INDEX_PATH -> {
                    if (index != null) throw ArchiveException("归档内出现多份会话索引")
                    index = readIndex(zip, entry, path)
                }

                // 附件条目：字节在所属会话读完时就按会话取走了，走到这里只是「顺序上后到一步」，跳过即可
                attachmentIndex.sessionOf(path) != null -> Unit

                else -> throw ArchiveException("归档里出现未预期的条目：$path")
            }
        }

        if (!manifestSeen) throw ArchiveException("归档缺少 $MANIFEST_PATH")

        // 索引必须与会话一一对应：缺索引说明导出没走完，静默接受会少一半数据。
        // 三条都要卡（与官方 schema 的校验一致）：索引本身不能重复登记同一会话，
        // 且索引集合必须与实际会话集合完全相等。少了 duplicates 这一条，
        // 索引里重复写两次 s1、实际只有 s1 的坏归档会被判成正常。
        val indexEntries = index ?: throw ArchiveException("归档缺少 $INDEX_PATH")
        val listed = indexEntries.map { it.id }.toSet()
        if (listed.size != indexEntries.size) {
            throw ArchiveException("会话索引内有重复会话：${indexEntries.size} 条记录只有 ${listed.size} 个不同会话")
        }
        if (listed.size != importedIds.size || !listed.containsAll(importedIds)) {
            throw ArchiveException("会话索引与实际会话不一致：索引 ${listed.size} 个，实际 ${importedIds.size} 个")
        }

        return PlannedArchive(
            formatVersion = formatVersion,
            sessions = sessions,
            messages = messages,
            attachments = attachments,
            skippedFragmentCount = skippedFragments,
            writtenImageCount = writtenImages,
            rejectedEntryCount = rejectedEntries,
            repairedSessionCount = repairedSessions,
            repairedRootCount = repairedRoots,
            orphanSessionCount = orphanSessions,
            missingAttachmentCount = missingAttachments,
            unknownImageTypeCount = unknownImageTypes,
        )
    }

    // ---------- 内部 ----------

    /** 单个条目整份读进内存：会话 JSON 与索引都不大，流式 JSON 解析要多引一层依赖，不值得。 */
    private fun readText(zip: ZipFile, entry: ZipEntry, path: String): String {
        val text = zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8)
        if (text.isBlank()) throw ArchiveException("归档条目为空：$path")
        return text
    }

    /** 版本校验：高于当前支持版本要明确让用户升级，其余不等则说明不是本格式。 */
    private fun checkManifest(text: String): Int {
        val version = try {
            archiveJson.parseToJsonElement(text).jsonObject["export_format_version"]
                ?.jsonPrimitive?.content?.toIntOrNull()
        } catch (e: Exception) {
            null
        } ?: throw ArchiveException("manifest.json 缺少合法的 export_format_version")
        return when {
            version > EXPORT_FORMAT_VERSION ->
                throw ArchiveException("归档格式版本 $version 高于当前支持的 $EXPORT_FORMAT_VERSION，请升级应用后再导入")
            version != EXPORT_FORMAT_VERSION ->
                throw ArchiveException("归档格式版本 $version 与当前支持的 $EXPORT_FORMAT_VERSION 不符")
            else -> version
        }
    }

    private fun readSessionFile(zip: ZipFile, entry: ZipEntry, path: String): SessionFileDto = try {
        archiveJson.decodeFromString(SessionFileDto.serializer(), readText(zip, entry, path))
    } catch (e: ArchiveException) {
        throw e
    } catch (e: Exception) {
        throw ArchiveException("会话 JSON 结构不合法：$path", e)
    }

    private fun readIndex(zip: ZipFile, entry: ZipEntry, path: String): List<SessionIndexEntryDto> = try {
        archiveJson.decodeFromString(ListSerializer(SessionIndexEntryDto.serializer()), readText(zip, entry, path))
    } catch (e: ArchiveException) {
        throw e
    } catch (e: Exception) {
        throw ArchiveException("会话索引结构不合法：$path", e)
    }

    /** 一条会话解析出来的消息树：权威顺序 + 父指针 + 当前路径。 */
    private class SessionTree(
        /** 按「父一定在前」的前序排好的全部消息，下标就是要写进本地的 `ordinal`。 */
        val ordered: List<ChatMessageDto>,
        /** 归档编号 → 父编号（根为 null），键覆盖 [ordered] 里的每一条。 */
        val parentOf: Map<Long, Long?>,
        /** 当前路径（根 → `current_message_id`），决定沿途每个父节点选中哪个子节点。 */
        val currentPath: List<Long>,
        /** 树被重挂过（包里有非提问根 / 父子角色不交替，修成了合法链）。 */
        val repaired: Boolean = false,
        /** 重挂掉了几个非提问根（导入结果里报告用）。 */
        val repairedRootCount: Int = 0,
        /** 修不出合法链，非提问根原样保留（消息一条不丢、界面仍可见）。 */
        val orphan: Boolean = false,
    )

    /**
     * 校验消息树，排出权威顺序，并算出当前路径。**整棵树都留下，不再按当前分支丢数据。**
     *
     * 为什么不再线性化：归档里可能存在挂在被放弃分支上的消息。按 `current_message_id`
     * 只留一条链，等于导入一次就把「重新生成出的多个版本」永久删掉。
     * 「界面只显示当前分支」是展示层的事（`MessageTree.visiblePath`），不是导入时丢数据的理由。
     *
     * 顺序（= 写进 `ordinal` 的次序）用**前序**：根按数组顺序、子节点按数组顺序。
     *  - 归档数组通常本来就是「父先」的前序，所以对这类包这条规则等价于「照抄数组顺序」；
     *  - 前序保证父节点一定排在子节点前面，因此按 ordinal 排序时「提问在它的回答之前」仍然成立
     *    （不能退回按时间戳排序导致的时间倒挂）；
     *  - 同一个分支的节点在数组里连续，导出再导入时顺序稳定。
     *
     * 缺 `parent_id` 的老包（一份包里全是 null）按数组顺序串成一条直链，形状与 `MessageTree.normalize`
     * 完全一致，所以老包导入后看到的对话与以前一样，只是从「读库时补链」变成「导入时就写明」。
     *
     * **结构不合法不再整份拒收**：老版本导出的包里可能有会话的根是 ASSISTANT
     * （当时按时间戳落库，回答被当成了根），直接导入会被整份拒掉。
     * 现在交给 [MessageTreeRepair] 把倒挂的「回答, 提问」对换回来、重挂成提问根，
     * 消息一条不丢；真修不出来的会话按孤儿根保留（[SessionTree.orphan]），仍然不整份拒收。
     * 只有「同一个编号出现两次 / 角色取值不认识 / 状态取值不认识」这类没法猜的才继续整份报错。
     */
    private fun sessionTree(file: SessionFileDto): SessionTree {
        val messages = file.messages
        if (messages.isEmpty()) return SessionTree(emptyList(), emptyMap(), emptyList())

        val byId = HashMap<Long, ChatMessageDto>(messages.size * 2)
        for (message in messages) {
            if (byId.put(message.id, message) != null) {
                throw ArchiveException("会话 ${file.id} 内消息编号重复：${message.id}")
            }
            if (message.role != "USER" && message.role != "ASSISTANT") {
                throw ArchiveException("会话 ${file.id} 消息 ${message.id} 角色不合法：${message.role}")
            }
            if (message.status !in KNOWN_MESSAGE_STATUS) {
                throw ArchiveException("会话 ${file.id} 消息 ${message.id} 状态不合法：${message.status}")
            }
        }

        val indexById = HashMap<Long, Int>(messages.size * 2)
        messages.forEachIndexed { index, message -> indexById[message.id] = index }
        val treeMode = messages.any { it.parentId != null }
        // 老包兜底：一条 parent_id 都没有，按数组顺序串链（与 MessageTree.normalize 同形）
        val declared = messages.mapIndexed { index, message ->
            if (treeMode) message.parentId?.let { indexById[it] } else if (index == 0) null else index - 1
        }
        val declaredCurrent = file.currentMessageId
        val declaredIndex = indexById[declaredCurrent]
        // 老包常常根本没写 current_message_id（落成 0）：整份都没有父指针时，链的末端就是「当前」，
        // 按数组最后一条兜底，比把整份归档拒掉更合适。
        val leafHint = declaredIndex ?: if (!treeMode) messages.lastIndex else null

        val roles = messages.map { if (it.role == "USER") MessageTreeRepair.USER else MessageTreeRepair.ASSISTANT }
        // 时间只用来判断「相邻的一对是不是回答排在提问前面」，解析失败仍按原样整份报错（时间戳错了排不顺）
        val times = messages.map { parseTimestamp(it.insertedAt) }
        val structural = MessageTreeRepair.isLegal(roles, declared)
        val plan = if (structural) {
            null
        } else {
            MessageTreeRepair.plan(
                roles = roles,
                times = times,
                parents = declared,
                archiveParents = null,
                currentLeaf = leafHint,
            )
        }
        val parents: List<Int?> = when {
            plan != null -> plan.parents()
            structural -> declared
            // 修不出来：断掉悬空 / 成环的父指针，非提问根原样留着（消息一条不丢、界面看得见）
            else -> MessageTreeRepair.tolerantLinks(roles, declared)
        }
        val orphan = plan == null && !structural

        // 子节点表：按数组顺序挂，前序遍历才稳定
        val childrenOf = HashMap<Int, MutableList<Int>>(messages.size * 2)
        val roots = ArrayList<Int>()
        for (index in messages.indices) {
            val parent = parents[index]
            if (parent == null) roots += index else childrenOf.getOrPut(parent) { ArrayList(2) } += index
        }
        val ordered = ArrayList<ChatMessageDto>(messages.size)
        val visited = HashSet<Int>(messages.size * 2)
        fun visit(index: Int) {
            if (!visited.add(index)) return
            ordered += messages[index]
            childrenOf[index]?.forEach { visit(it) }
        }
        roots.forEach { visit(it) }
        // 兜底：脏数据（指不到根的环）按数组顺序补进来，一个节点都不丢
        messages.indices.forEach { visit(it) }

        val current = when {
            plan != null -> plan.currentPath.lastOrNull() ?: messages.lastIndex
            declaredIndex != null -> declaredIndex
            // 老包（没有 parent_id）且没写 current_message_id：链的末端就是「当前」，按数组最后一条兜底
            !treeMode -> messages.lastIndex
            else -> throw ArchiveException("会话 ${file.id} 的 current_message_id 指向不存在的消息：$declaredCurrent")
        }
        val parentOf = HashMap<Long, Long?>(messages.size * 2)
        val chain = ArrayList<Long>()
        val seen = HashSet<Int>()
        var cursor: Int? = current
        while (cursor != null) {
            if (!seen.add(cursor)) throw ArchiveException("会话 ${file.id} 消息树成环")
            chain += messages[cursor].id
            parentOf[messages[cursor].id] = parents[cursor]?.let { messages[it].id }
            cursor = parents[cursor]
        }
        // 当前路径上是「根 → 叶子」，上面的走法是从叶子往上，翻过来
        chain.reverse()
        // 不在当前路径上的节点（被放弃的分支）也要有父指针
        messages.forEachIndexed { index, message ->
            if (!parentOf.containsKey(message.id)) {
                parentOf[message.id] = parents[index]?.let { messages[it].id }
            }
        }
        return SessionTree(
            ordered = ordered,
            parentOf = parentOf,
            currentPath = chain,
            repaired = plan != null,
            repairedRootCount = plan?.abnormalRootCount ?: 0,
            orphan = orphan,
        )
    }

    private class BuiltMessages(
        val messages: List<MessageEntity>,
        val attachments: List<AttachmentEntity>,
        val skippedFragments: Int,
    )

    /** 树里的消息转本地实体；同时登记图片条目，供后续条目落地时对照。 */
    private fun buildMessages(
        sessionId: String,
        tree: SessionTree,
    ): BuiltMessages {
        val messages = ArrayList<MessageEntity>(tree.ordered.size)
        val attachments = ArrayList<AttachmentEntity>()
        // 当前路径上「父 → 选中的那个子」：只有这条链上的父子关系算「当前选择」，
        // 别的分支只保留父指针，界面切版本时再从兄弟列表里选（与上游 `selectVersion` 同一套语义）。
        val selectedChild = HashMap<Long, Long>(tree.currentPath.size)
        tree.currentPath.zipWithNext { parent, child -> selectedChild[parent] = child }
        var skipped = 0
        tree.ordered.forEachIndexed { index, dto ->
            val (fragments, dropped) = decodeFragments(dto.fragments)
            skipped += dropped
            val mapped = if (dto.role == "USER") {
                mapUser(dto, fragments)
            } else {
                mapAssistant(dto, fragments)
            }
            // 本地 ID 里带归档编号（见 `localMessageId`）：本地主键是字符串、归档是整数，
            // 编进去才有稳定的对应关系；`archiveIdOf` 是同一套规则的反解，导出与排查都用得上。
            val messageId = localMessageId(sessionId, dto.id)
            for (item in mapped.attachments) {
                val attachmentId = "${item.id}@$sessionId"
                attachments += AttachmentEntity(
                    id = attachmentId,
                    sessionId = sessionId,
                    messageId = messageId,
                    fileName = item.fileName,
                    fileSize = item.fileSize,
                    isImage = item.isImage,
                    mimeType = "",
                    width = item.width,
                    height = item.height,
                    tokenUsage = item.tokenUsage,
                    insertedAt = item.insertedAt,
                    exportPath = item.exportPath,
                    localPath = null,
                )
            }
            messages += MessageEntity(
                id = messageId,
                sessionId = sessionId,
                role = if (dto.role == "USER") "user" else "assistant",
                text = mapped.text,
                thinking = mapped.thinking,
                thinkingSeconds = mapped.thinkingSeconds,
                // 分段边界在 mapAssistant 里由 THINK 片段列表算出（一段一个片段），
                // 这里原样落库：导入的会话重新打开后，思考一样是一段一个分步点。
                thinkingParts = mapped.thinkingParts,
                // 时间照抄归档，不做修正：导出包里的 `inserted_at` 可能与数组顺序相反
                // （回答比提问早几毫秒），但那是原始数据，改了就没法对账；排不排得对由 ordinal 负责。
                createdAt = parseTimestamp(dto.insertedAt),
                error = mapped.error,
                // 归档不保存正文引用，导入的引用一律为空（导出端也无法还原）。
                refsJson = null,
                searchJson = mapped.toolJson,
                // 归档只有「沿分支累计的上下文 token」，没有输入/输出拆分：
                // 输入列是真的不知道，落 null 而不是补 0；输出列留近似值，字段缺失（未知）也落 null。
                inputTokens = null,
                outputTokens = dto.accumulatedTokenUsage,
                status = dto.status,
                thinkingEnabled = dto.thinkingEnabled,
                searchEnabled = dto.searchEnabled,
                // 元信息快照只落在 assistant 行（提问行即使归档里带了也不收）；旧包没有该字段则为 null
                metaReminder = if (dto.role == "USER") null else dto.metaReminder,
                // ordinal 取「前序里的第几条」，这是会话内唯一的权威顺序：
                // 归档的消息数组顺序才可信，`inserted_at` 不可信，
                // 所以读库时的排序键以 ordinal 为主（见 `MessageOrder`）。这里写错，整份导入就散了。
                ordinal = index.toLong(),
                archiveId = dto.id,
                archiveParentId = dto.parentId,
                // 本地消息树：父指针照归档的 parent_id 建，当前路径沿途的父节点选中链上的下一个。
                // 这两列以前留空、靠读库时 normalize 补链，那样分支一进库就丢了。
                parentId = tree.parentOf[dto.id]?.let { localMessageId(sessionId, it) },
                selectedChildId = selectedChild[dto.id]?.let { localMessageId(sessionId, it) },
            )
        }
        return BuiltMessages(messages, attachments, skipped)
    }

    /** 一个条目落地后的结果：本地绝对路径 + 嗅探到的真实类型（认不出就是 null）。 */
    private class LandedFile(val path: String, val type: ImageType?)

    /** 一个会话的图片落地汇总：写了几张、几个越界、几个缺失、几个类型未知。 */
    private class LandResult(
        val written: Int = 0,
        val rejected: Int = 0,
        val missing: Int = 0,
        val unknownType: Int = 0,
    )

    /**
     * 把**一个会话**被引用的图片取出来落地，并回填 `localPath` / `mimeType`。
     *
     * 三步判定，顺序不能换：
     *  1. 先按 [AttachmentIndex] 在这个会话名下找条目 → 找不到就是「缺附件」，计数后继续，
     *     绝不静默（这正是以前第三方重打包丢图不报的根因）；
     *  2. 安全：归档是外部文件，条目名可以被伪造成 `../../evil.png`。目标路径先 canonical
     *     规范化、再确认落在该会话自己的图片目录之内，越界条目拒绝并计数（不中止整份导入，
     *     一个坏条目不该让别人给的好数据也导不进来）；
     *  3. 类型：读前 16 字节按文件头嗅探（[ImageTypeSniffer]），回填 MIME 与落盘扩展名。
     *     认不出来就保持原样并把 MIME 留空，计入「未知类型」。
     *
     * 同一个条目被多个附件引用时只写一次字节（[landedFiles]），后到的直接复用落盘结果。
     */
    private fun landSessionImages(
        zip: ZipFile,
        sessionId: String,
        items: MutableList<AttachmentEntity>,
        index: AttachmentIndex,
        objectsDir: File,
        landedFiles: MutableMap<String, LandedFile>,
    ): LandResult {
        var written = 0
        var rejected = 0
        var missing = 0
        var unknownType = 0
        for (position in items.indices) {
            val item = items[position]
            if (!item.isImage) continue
            // 附件 ID 形如 "{归档文件ID}@{会话ID}"，前半段就是归档里的 file_id
            val fileId = item.id.substringBefore('@')
            val entry = index.resolve(sessionId, item.exportPath, fileId, item.fileName)
            if (entry == null) {
                missing++
                continue
            }
            val known = landedFiles[entry.path]
            if (known != null) {
                items[position] = item.copy(localPath = known.path, mimeType = known.type?.mimeType.orEmpty())
                if (known.type == null) unknownType++
                continue
            }
            val zipEntry = zip.getEntry(entry.path)
            if (zipEntry == null) {
                missing++
                continue
            }
            when (val result = writeImage(zip, zipEntry, objectsDir, sessionId, entry.repacked)) {
                is ImageWrite.Rejected -> rejected++
                is ImageWrite.Ok -> {
                    written++
                    landedFiles[entry.path] = LandedFile(result.path, result.type)
                    items[position] = item.copy(
                        localPath = result.path,
                        mimeType = result.type?.mimeType.orEmpty(),
                    )
                    if (result.type == null) unknownType++
                }
            }
        }
        return LandResult(written, rejected, missing, unknownType)
    }

    /** 单个图片条目写盘的结果：要么落成（带真实类型），要么因越界被拒。 */
    private sealed interface ImageWrite {
        class Ok(val path: String, val type: ImageType?) : ImageWrite

        data object Rejected : ImageWrite
    }

    /**
     * 写一个图片条目：读头部 → 嗅探类型 → 按类型回填扩展名 → 整条流式拷贝。
     *
     * 全程流式（图片可能有几十 MB），头部字节先攒着、落盘时和剩余字节拼在一起，不用整张读进内存。
     */
    private fun writeImage(
        zip: ZipFile,
        entry: ZipEntry,
        objectsDir: File,
        sessionId: String,
        repacked: Boolean,
    ): ImageWrite {
        val head = ByteArray(ImageTypeSniffer.HEAD_BYTES)
        zip.getInputStream(entry).use { source ->
            val headSize = readHead(source, head)
            val type = ImageTypeSniffer.sniff(head, headSize)
            val localName = ImageTypeSniffer.fileNameWithSniffedExtension(
                AttachmentIndex.baseName(entry.name),
                type,
            )
            val target = resolveImageTarget(objectsDir, sessionId, entry.name, localName, repacked)
                ?: return ImageWrite.Rejected
            val parent = target.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw ArchiveException("无法创建图片目录：${parent.absolutePath}")
            }
            target.outputStream().use { out ->
                out.write(head, 0, headSize)
                source.copyTo(out)
            }
            return ImageWrite.Ok(target.absolutePath, type)
        }
    }

    /** 头部尽量读满 [buffer]；条目比 buffer 短就返回实际读到的长度（可能是 0）。 */
    private fun readHead(source: InputStream, buffer: ByteArray): Int {
        var filled = 0
        while (filled < buffer.size) {
            val read = source.read(buffer, filled, buffer.size - filled)
            if (read <= 0) break
            filled += read
        }
        return filled
    }

    /**
     * 归档条目 → 允许写出的绝对文件；越界返回 null（由调用方计入被拒绝条目）。
     *
     * 允许范围是该会话自己的图片目录 `<图片根>/chat_sessions/<会话ID>_files/`，不是整个图片根：
     * 条目名里的 `..`（如 `chat_sessions/s1_files/../../evil.png`）能把写入位置顶到根外，
     * 或者顶进别的会话目录，覆盖别人的图。只做字符串前缀判断也挡不住 `a/../../b`，
     * 所以这里用 canonicalFile 真正解析 `..` 与符号链接，再要求目标落在会话目录之内，
     * 避免 `<...>_files-evil` 这类同前缀目录误判。
     *
     * 两种来源分开处理：
     *  - **官方布局**（[repacked] 为 false）：条目名本身带 `chat_sessions/…` 目录，按它的目录解析，
     *    这样 `..` 越界能被判出来（沿用原来的口径）；
     *  - **第三方重打包**：它的目录不可信也不固定，一律拍平进本会话目录，只保留文件名
     *    （[localName] 已由「最后一截 + 回填扩展名」得来，仍要挡掉 `..` 这类文件名）。
     */
    private fun resolveImageTarget(
        objectsDir: File,
        sessionId: String,
        entryName: String,
        localName: String,
        repacked: Boolean,
    ): File? {
        // 会话 ID 本身也可能被伪造成 `..` 或带分隔符，先挡掉
        val safeId = sessionId.isNotEmpty() && sessionId != "." && sessionId != ".." &&
            !sessionId.contains('/') && !sessionId.contains('\\')
        if (!safeId) return null
        val safeName = localName.isNotEmpty() && localName != "." && localName != ".." &&
            !localName.contains('/') && !localName.contains('\\')
        if (!safeName) return null

        val root = objectsDir.canonicalFile
        val sessionDir = File(root, "chat_sessions/${sessionId}_files").canonicalFile
        val target = if (repacked) {
            File(sessionDir, localName).canonicalFile
        } else {
            val directory = entryName.substringBeforeLast('/', missingDelimiterValue = "")
            if (directory.isEmpty()) {
                File(root, localName).canonicalFile
            } else {
                File(root, "$directory/$localName".replace('/', File.separatorChar)).canonicalFile
            }
        }
        val inside = target != sessionDir && target.path.startsWith(sessionDir.path + File.separator)
        return if (inside) target else null
    }
}
