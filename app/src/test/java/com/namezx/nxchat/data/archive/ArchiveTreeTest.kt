package com.namezx.nxchat.data.archive

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.SessionEntity
import com.namezx.nxchat.data.db.SessionSource
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 测什么：**归档的导入导出要保住消息树**（多版本 / 被放弃的分支），不再线性化。
 *
 * 为什么必须单独钉住：上一版的做法是「导入只留 `current_message_id` 那条链、导出按顺序写成一条直链」，
 * 这样的往返是自洽的——自己读自己永远对——但带分支的归档会掉东西：被放弃分支上的消息在导入那一步就被删掉了。
 *
 * 所以这里不看「能不能读回来」，只看三件事：
 *  1. 一个提问下的多个回答版本，导入后**一条都不少**，父子关系与归档的 `parent_id` 一致；
 *  2. 当前路径（`current_message_id` 回溯到根）= 每个父节点 `selectedChildId` 连起来的那条链；
 *  3. 导出产物满足读取端不变量：**数组按 id 升序**、`parent_id < id`、`current_message_id` 指向当前路径末端。
 *
 * 编号说明：归档用整数编号、本地用字符串主键，导出时重新编号（[archiveIdOf] / [localMessageId] 是两边的
 * 反解规则）。所以「结构一致」一律按**与编号无关的路径签名**比较，不能直接比 id。
 */
class ArchiveTreeTest {

    private val sessionId = "s-branch"
    private val title = "分支会话"

    // ---------- 造样本 ----------

    private fun message(
        id: Long,
        parentId: Long?,
        role: String,
        content: String,
        status: String = "FINISHED",
    ): String = """
        {"id": $id, "parent_id": ${parentId ?: "null"}, "role": "$role", "status": "$status",
         "thinking_enabled": false, "search_enabled": false, "accumulated_token_usage": $id,
         "inserted_at": "2024-01-0${id}T00:00:00Z",
         "fragments": [{"type": "${if (role == "USER") "REQUEST" else "RESPONSE"}", "content": "$content"}]}
    """.trimIndent()

    private fun sessionJson(
        id: String = sessionId,
        currentMessageId: Long,
        messages: List<String>,
    ): String = """
        {"id": "$id", "title": "$title", "pinned": false, "current_message_id": $currentMessageId,
         "inserted_at": "2024-01-01T00:00:00Z", "updated_at": "2024-01-09T00:00:00Z",
         "messages": [${messages.joinToString(",")}]}
    """.trimIndent()

    private fun archive(sessionJson: String, id: String = sessionId, messageCount: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            fun put(name: String, content: String) {
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
            put(MANIFEST_PATH, """{"export_format_version":3}""")
            put(sessionPath(id), sessionJson)
            put(
                INDEX_PATH,
                """[{"id":"$id","title":"$title","pinned":false,"message_count":$messageCount,
                    "inserted_at":"2024-01-01T00:00:00Z","updated_at":"2024-01-09T00:00:00Z"}]""",
            )
        }
        return bytes.toByteArray()
    }

    /**
     * 一棵真实形状的树：1(问) → 2(答) → 3(问) → {4(答，被放弃), 5(答，被放弃), 6(答，当前)}。
     * 「重新生成两次」在数据上就是这个样子：同一个父下挂三个兄弟回答。
     */
    private val branchingMessages = listOf(
        message(1, null, "USER", "问题一"),
        message(2, 1, "ASSISTANT", "回答一"),
        message(3, 2, "USER", "问题二"),
        message(4, 3, "ASSISTANT", "回答二的第一版", status = "INCOMPLETE"),
        message(5, 3, "ASSISTANT", "回答二的第二版", status = "INCOMPLETE"),
        message(6, 3, "ASSISTANT", "回答二的第三版"),
    )

    /** 缺 `parent_id` 的老包：整份都没有父指针，只有数组顺序。 */
    private val legacyMessages = listOf(
        message(1, null, "USER", "老问题一"),
        message(2, null, "ASSISTANT", "老回答一"),
        message(3, null, "USER", "老问题二"),
        message(4, null, "ASSISTANT", "老回答二"),
    )

    private fun import(bytes: ByteArray): PlannedArchive = bytes.inputStream().use { ArchiveImporter.read(it, null) }

    private fun export(planned: PlannedArchive): ByteArray {
        val out = ByteArrayOutputStream()
        ArchiveExporter.write(
            out,
            planned.sessions.map { session ->
                ExportSession(
                    session = session,
                    messages = planned.messages.filter { it.sessionId == session.id },
                    attachments = planned.attachments.filter { it.sessionId == session.id },
                )
            },
        )
        return out.toByteArray()
    }

    private fun sessionDtoOf(bytes: ByteArray): SessionFileDto {
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == sessionPath(sessionId)) {
                    val text = zip.readBytes().toString(Charsets.UTF_8)
                    return archiveJson.decodeFromString(SessionFileDto.serializer(), text)
                }
            }
        }
        throw IllegalStateException("导出包里没有会话条目")
    }

    /** 归档消息的正文（REQUEST / RESPONSE 片段）；DTO 没有单独的 text 字段。 */
    private fun textOf(message: ChatMessageDto): String =
        message.fragments.firstNotNullOfOrNull { element ->
            val obj = element as? JsonObject
            val type = obj?.get("type")?.jsonPrimitive?.content
            if (type == "REQUEST" || type == "RESPONSE") obj["content"]?.jsonPrimitive?.content else null
        }.orEmpty()

    // ---------- 与编号无关的结构签名 ----------

    /** 本地行：路径（从根下来第几个孩子）+ 角色 + 正文；兄弟顺序按 ordinal（= 权威顺序）。 */
    private fun signatureOf(messages: List<MessageEntity>): List<String> {
        val ordered = messages.sortedBy { it.ordinal }
        val byId = ordered.associateBy { it.id }
        val children = ordered.filter { it.parentId != null }.groupBy { it.parentId }
        return ordered.map { "${pathOf(byId, children, it.id)}:${it.role}:${it.text}" }.sorted()
    }

    /** 本地行的「路径 + 角色」签名，用来与归档 DTO 的签名直接比。 */
    private fun rowSignature(messages: List<MessageEntity>): List<String> {
        val ordered = messages.sortedBy { it.ordinal }
        val byId = ordered.associateBy { it.id }
        val children = ordered.filter { it.parentId != null }.groupBy { it.parentId }
        return ordered.map {
            "${pathOf(byId, children, it.id)}:${if (it.role == "user") "USER" else "ASSISTANT"}"
        }.sorted()
    }

    /** 归档 DTO：同一套路径签名，兄弟顺序按数组顺序（官方数组就是「父先的前序」）。 */
    private fun signatureOf(dto: SessionFileDto): List<String> {
        val byId = dto.messages.associateBy { it.id }
        val children = dto.messages.filter { it.parentId != null }.groupBy { it.parentId }
        return dto.messages.map { "${pathOfDto(byId, children, it.id)}:${it.role}" }.sorted()
    }

    private fun pathOf(
        byId: Map<String, MessageEntity>,
        children: Map<String?, List<MessageEntity>>,
        id: String,
    ): String {
        var current = byId.getValue(id)
        val parts = ArrayList<String>()
        while (true) {
            val parentId = current.parentId ?: break
            val siblings = children[parentId] ?: emptyList()
            parts += siblings.indexOfFirst { it.id == current.id }.toString()
            current = byId.getValue(parentId)
        }
        return parts.reversed().joinToString("/")
    }

    private fun pathOfDto(
        byId: Map<Long, ChatMessageDto>,
        children: Map<Long?, List<ChatMessageDto>>,
        id: Long,
    ): String {
        var current = byId.getValue(id)
        val parts = ArrayList<String>()
        while (true) {
            val parentId = current.parentId ?: break
            val siblings = children[parentId] ?: emptyList()
            parts += siblings.indexOfFirst { it.id == current.id }.toString()
            current = byId.getValue(parentId)
        }
        return parts.reversed().joinToString("/")
    }

    // ---------- 1. 导入：多版本一条都不少 ----------

    @Test
    fun 导入_一个提问下三个回答版本全部保留() {
        val planned = import(archive(sessionJson(currentMessageId = 6, messages = branchingMessages), messageCount = 6))

        assertEquals("整棵树 6 条，一个都不许丢", 6, planned.messages.size)
        val byId = planned.messages.associateBy { it.id }
        fun localId(archiveId: Long) = localMessageId(sessionId, archiveId)

        // 父子关系照归档的 parent_id 建
        assertNull(byId.getValue(localId(1)).parentId)
        assertEquals(localId(1), byId.getValue(localId(2)).parentId)
        assertEquals(localId(2), byId.getValue(localId(3)).parentId)
        listOf(4L, 5L, 6L).forEach { version ->
            assertEquals("第 $version 号回答必须挂在同一个父提问下", localId(3), byId.getValue(localId(version)).parentId)
        }

        // 当前路径 1→2→3→6：沿途父节点选中链上的下一个；被放弃的 4、5 自己不往下选
        assertEquals(localId(2), byId.getValue(localId(1)).selectedChildId)
        assertEquals(localId(3), byId.getValue(localId(2)).selectedChildId)
        assertEquals("父提问选中的是 current_message_id 那条", localId(6), byId.getValue(localId(3)).selectedChildId)
        assertNull(byId.getValue(localId(4)).selectedChildId)
        assertNull(byId.getValue(localId(5)).selectedChildId)
        assertNull("当前末端没有后续", byId.getValue(localId(6)).selectedChildId)

        // ordinal = 前序下标（父在前），兄弟顺序按归档数组顺序
        assertEquals(listOf(0L, 1L, 2L, 3L, 4L, 5L), planned.messages.map { it.ordinal })
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), planned.messages.map { it.archiveId })
    }

    // ---------- 2. 导出：保树 + 读取端不变量 ----------

    @Test
    fun 导出_数组按id升序且父编号小于子编号() {
        val planned = import(archive(sessionJson(currentMessageId = 6, messages = branchingMessages), messageCount = 6))
        val dto = sessionDtoOf(export(planned))

        assertEquals("条数不变", 6, dto.messages.size)
        assertEquals("读取端不变量：数组按 id 升序", listOf(1L, 2L, 3L, 4L, 5L, 6L), dto.messages.map { it.id })
        dto.messages.forEach { message ->
            val parentId = message.parentId
            if (parentId != null) {
                assertTrue("读取端不变量：parent_id 必须小于 id（${message.id}）", parentId < message.id)
            }
        }
        // 三个回答版本仍在同一个父下：被放弃的两个分支没有被压掉
        val versions = dto.messages.filter { it.parentId == 3L }
        assertEquals("一个提问下应当有三个回答版本", 3, versions.size)
        assertEquals("三个版本 id 与归档数组顺序一致", listOf(4L, 5L, 6L), versions.map { it.id })
    }

    @Test
    fun 导出_current_message_id是当前路径末端() {
        val planned = import(archive(sessionJson(currentMessageId = 6, messages = branchingMessages), messageCount = 6))
        val dto = sessionDtoOf(export(planned))

        val byId = dto.messages.associateBy { it.id }
        val leaf = byId.getValue(dto.currentMessageId)
        assertEquals("当前末端是第三个回答版本", "回答二的第三版", textOf(leaf))

        // 从 current_message_id 回溯到根：必须正好是 1→2→3→6 的角色序列
        val roles = ArrayList<String>()
        var current: ChatMessageDto? = leaf
        while (current != null) {
            roles += current.role
            current = current.parentId?.let { byId[it] }
        }
        assertEquals(listOf("USER", "ASSISTANT", "USER", "ASSISTANT"), roles.reversed())
        assertEquals("回溯到根刚好 4 条（不是 6 条整棵树）", 4, roles.size)
    }

    // ---------- 3. 往返：结构、条数、当前消息一致 ----------

    @Test
    fun 往返_导入导出再导入_结构条数与当前路径一致() {
        val first = import(archive(sessionJson(currentMessageId = 6, messages = branchingMessages), messageCount = 6))
        val exported = export(first)
        val second = import(exported)

        assertEquals("消息总数", first.messages.size, second.messages.size)
        assertEquals("每条的路径与角色必须一模一样", signatureOf(first.messages), signatureOf(second.messages))
        // 导出包里的结构（按 DTO 看）也要与第一次导入的树一致
        assertEquals("导出产物的树结构", signatureOf(sessionDtoOf(exported)), rowSignature(first.messages))
        // 当前路径末端仍是第三个回答版本
        val leafOfSecond = currentLeaf(second.messages)
        assertEquals("回答二的第三版", leafOfSecond.text)
        println("[保树往返] 消息 ${first.messages.size} → ${second.messages.size}，结构签名一致，当前末端=${leafOfSecond.text}")
    }

    // ---------- 4. 缺 parent_id 的老包：按数组顺序串链 ----------

    @Test
    fun 缺parent_id的老包_按数组顺序串成一条链() {
        val planned = import(archive(sessionJson(currentMessageId = 4, messages = legacyMessages), messageCount = 4))

        assertEquals(4, planned.messages.size)
        val byId = planned.messages.associateBy { it.id }
        fun localId(archiveId: Long) = localMessageId(sessionId, archiveId)
        // 链的形状与 MessageTree.normalize 一致：前一条是父、后一条选中的子
        assertEquals(listOf(null, localId(1), localId(2), localId(3)), planned.messages.map { it.parentId })
        assertEquals(
            listOf(localId(2), localId(3), localId(4), null),
            planned.messages.map { it.selectedChildId },
        )
        assertEquals("第一个回答挂在第一个提问下", localId(1), byId.getValue(localId(2)).parentId)
        assertEquals("当前末端还是归档指的那条", localId(4), byId.getValue(localId(3)).selectedChildId)
    }

    @Test
    fun 缺parent_id的老包_导出再导入仍是同一条链() {
        val first = import(archive(sessionJson(currentMessageId = 4, messages = legacyMessages), messageCount = 4))
        val exported = export(first)
        val dto = sessionDtoOf(exported)

        assertEquals(listOf(1L, 2L, 3L, 4L), dto.messages.map { it.id })
        assertEquals("链式 parent_id", listOf(null, 1L, 2L, 3L), dto.messages.map { it.parentId })
        assertEquals("当前末端是第 4 条", 4L, dto.currentMessageId)

        val second = import(exported)
        assertEquals(first.messages.size, second.messages.size)
        assertEquals(signatureOf(first.messages), signatureOf(second.messages))
    }

    @Test
    fun 缺parent_id且没写current_message_id的老包_按最后一条兜底() {
        // 老包常常连 current_message_id 都没有（落成 0）：整份没有父指针时，链的末端就是「当前」
        val planned = import(archive(sessionJson(currentMessageId = 0, messages = legacyMessages), messageCount = 4))

        assertEquals(4, planned.messages.size)
        assertEquals("当前末端兜底成数组最后一条", localMessageId(sessionId, 4), currentLeaf(planned.messages).id)
    }

    // ---------- 5. 本机旧数据：只有 archiveParentId 也要能保树 ----------

    /**
     * 本次改动**之前**导入的行：`parentId` / `selectedChildId` 全是空（当时靠读库时 normalize 补链），
     * 只有 `archiveId` / `archiveParentId` 两列。这种行导出时不能压成直链，否则用户不用重新导入
     * 就先把分支丢了一次。
     */
    @Test
    fun 旧导入数据只有archiveParentId时_导出仍按树写() {
        val rows = listOf(
            oldRow(1, null, "user", "问题一", 0),
            oldRow(2, 1, "assistant", "回答一", 1),
            oldRow(3, 2, "user", "问题二", 2),
            oldRow(4, 3, "assistant", "回答二的第一版", 3),
            oldRow(6, 3, "assistant", "回答二的第二版", 4),
        )
        val out = ByteArrayOutputStream()
        ArchiveExporter.write(out, listOf(ExportSession(session(), rows, emptyList())))
        val dto = sessionDtoOf(out.toByteArray())

        assertEquals("一条都不许丢", 5, dto.messages.size)
        assertEquals("同一个父下仍有两个回答版本", 2, dto.messages.count { it.parentId == 3L })
        assertTrue(
            "父编号必须小于子编号",
            dto.messages.filter { it.parentId != null }.all { (it.parentId ?: 0L) < it.id },
        )
        // 没有 selectedChildId 记录时按「最后一个子节点」算当前末端，仍是最后一个回答
        assertEquals("回答二的第二版", textOf(dto.messages.single { it.id == dto.currentMessageId }))
    }

    // ---------- 6. 编号映射 ----------

    @Test
    fun 编号映射_本地id与归档编号互相反解() {
        assertEquals("arc-s-7", localMessageId("s", 7))
        assertEquals(7L, archiveIdOf("s", "arc-s-7"))
        // 会话 id 里本身带横线也要能反解（官方会话 id 是 UUID）
        val uuid = "11111111-1111-4111-8111-111111111111"
        assertEquals(42L, archiveIdOf(uuid, localMessageId(uuid, 42)))
        // 本机新建的行不是这个形状，反解不出来就是 null
        assertNull(archiveIdOf("s", "local-uuid-1234"))
    }

    @Test
    fun 编号映射_导出编号从1连续且与本地id可反解() {
        val planned = import(archive(sessionJson(currentMessageId = 6, messages = branchingMessages), messageCount = 6))
        val dto = sessionDtoOf(export(planned))

        assertEquals("编号必须从 1 连续到 n（官方是自增整数）", (1L..6L).toList(), dto.messages.map { it.id })
        // 导出端的编号与本地 id 不是同一个数，但本地 id 一定反解得出导入时的归档编号
        planned.messages.forEach { row ->
            assertEquals("本地 id 必须能反解回归档编号：${row.id}", row.archiveId, archiveIdOf(sessionId, row.id))
        }
    }

    // ---------- 7. 多根会话：导出要挑对当前根 ----------

    @Test
    fun 多根会话_导出把选中过子节点的根当作当前() {
        // 两个根（编辑/重发提问产生的分支），当前路径走第二个根：2 → 3
        val messages = listOf(
            message(1, null, "USER", "问题甲"),
            message(2, null, "USER", "问题乙"),
            message(3, 2, "ASSISTANT", "答乙"),
        )
        val planned = import(archive(sessionJson(currentMessageId = 3, messages = messages), messageCount = 3))
        assertEquals("两个根都留下", 2, planned.messages.count { it.parentId == null })

        val dto = sessionDtoOf(export(planned))
        val byId = dto.messages.associateBy { it.id }
        val leaf = byId.getValue(dto.currentMessageId)
        assertEquals("当前末端必须是答乙", "答乙", textOf(leaf))
        val parent = byId.getValue(leaf.parentId!!)
        assertEquals("它的父是问题乙", "问题乙", textOf(parent))
        assertNull("问题乙的父为空（是根）", parent.parentId)
    }

    // ---------- 辅助 ----------

    /** 旧导入器留下的行：只有归档编号，没有本地父子指针。 */
    private fun oldRow(
        archiveId: Long,
        archiveParentId: Long?,
        role: String,
        text: String,
        ordinal: Long,
    ) = MessageEntity(
        id = localMessageId(sessionId, archiveId),
        sessionId = sessionId,
        role = role,
        text = text,
        createdAt = 1_700_000_000_000L + ordinal,
        ordinal = ordinal,
        archiveId = archiveId,
        archiveParentId = archiveParentId,
    )

    private fun session() = SessionEntity(
        id = sessionId,
        title = title,
        createdAt = 1_700_000_000_000L,
        updatedAt = 1_700_000_001_000L,
        source = SessionSource.IMPORTED,
    )

    /** 当前路径末端：唯一根 / 多根时取选中过子节点的那个根，然后沿 selectedChildId 走到 null。 */
    private fun currentLeaf(messages: List<MessageEntity>): MessageEntity {
        val byId = messages.associateBy { it.id }
        val ordered = messages.sortedBy { it.ordinal }
        val roots = ordered.filter { it.parentId == null }
        var current = if (roots.size == 1) {
            roots.first()
        } else {
            roots.firstOrNull { it.selectedChildId != null } ?: roots.first()
        }
        val visited = HashSet<String>()
        while (visited.add(current.id)) {
            current = current.selectedChildId?.let { byId[it] } ?: break
        }
        return current
    }
}
