package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.data.db.SessionEntity
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 测什么：**历史脏数据（根是回答）在导出/导入两端都不再产出、也不再拒收废包**。
 *
 * 背景：早期版本按 `inserted_at` 落库，而导出包里可能出现「回答」时间戳比它回答的「提问」早几毫秒，
 * 于是父链被串成「回答, 提问, 回答…」，根成了回答。导出端当时照实输出，导入端又要求「根必须是提问」，
 * 结果「导出→立刻导入」整份被拒，备份等于没有。
 *
 * 这里钉四条：
 *  1. 脏库导出：写出来的包必须自检通过（根是提问、`parent_id < id`、角色交替），并在结果里报出修了几个；
 *  2. 真修不了的会话（一条提问都没有）：**跳过**并报原因，绝不写出会让读取端整份拒收的包；
 *  3. 脏包导入：根是回答的老包不再整份抛错，重挂成提问根，消息条数一条不少，并报出修复条数；
 *  4. 混合包：好会话 1 个 + 脏会话 1 个 + 修不了 1 个，导出的包里只有前两个，且两个都合法。
 */
class ArchiveDirtyTreeTest {

    private val sessionId = "s-dirty"

    // ---------- 造样本 ----------

    private fun row(
        id: String,
        role: String,
        createdAt: Long,
        ordinal: Long,
        parentId: String? = null,
        selectedChildId: String? = null,
        archiveId: Long? = null,
        archiveParentId: Long? = null,
        session: String = sessionId,
        text: String = "$id 的正文",
    ) = MessageEntity(
        id = id,
        sessionId = session,
        role = role,
        text = text,
        createdAt = createdAt,
        status = MessageStatus.FINISHED,
        ordinal = ordinal,
        archiveId = archiveId,
        archiveParentId = archiveParentId,
        parentId = parentId,
        selectedChildId = selectedChildId,
    )

    private fun session(id: String = sessionId, title: String = "脏会话") =
        SessionEntity(id, title, 1_000L, 9_999L)

    /**
     * 脏库样本的形状（某会话 4 条）：父链是 `A → U → U → A`。
     * 时间说明问题：第 1 条回答（1000ms）比它回答的提问（1007ms）早 7 毫秒。
     */
    private fun dirtyChain(session: String = sessionId) = listOf(
        row("a1", "assistant", 1_000L, 0L, parentId = null, selectedChildId = "u1", session = session, text = "回答一"),
        row("u1", "user", 1_007L, 1L, parentId = "a1", selectedChildId = "u2", session = session, text = "问题一"),
        row("u2", "user", 2_000L, 2L, parentId = "u1", selectedChildId = "a2", session = session, text = "问题二"),
        row("a2", "assistant", 3_000L, 3L, parentId = "u2", session = session, text = "回答二"),
    )

    /** 合法会话（官方形状）：一问一答，`selectedChildId` 连成当前路径。 */
    private fun cleanChain(session: String) = listOf(
        row("q", "user", 1_000L, 0L, selectedChildId = "r", session = session, text = "干净问题"),
        row("r", "assistant", 1_100L, 1L, parentId = "q", session = session, text = "干净回答"),
    )

    /** 修不了：只有一个回答、一条提问都没有。 */
    private fun orphanOnly(session: String) = listOf(
        row("lonely", "assistant", 1_000L, 0L, session = session, text = "孤立回答"),
    )

    private fun export(sessions: List<SessionEntity>, messages: List<MessageEntity>): Pair<ByteArray, ArchiveExportResult> {
        val bySession = messages.groupBy { it.sessionId }
        val out = ByteArrayOutputStream()
        val result = ArchiveExporter.write(
            out,
            sessions.map { ExportSession(it, bySession[it.id].orEmpty(), emptyList()) },
        )
        return out.toByteArray() to result
    }

    private fun import(bytes: ByteArray): PlannedArchive = bytes.inputStream().use { ArchiveImporter.read(it, null) }

    private fun sessionsOf(bytes: ByteArray): Map<String, SessionFileDto> {
        val result = LinkedHashMap<String, SessionFileDto>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val id = parseSessionPath(entry.name) ?: continue
                result[id] = archiveJson.decodeFromString(SessionFileDto.serializer(), zip.readBytes().toString(Charsets.UTF_8))
            }
        }
        return result
    }

    /** 三条硬不变量：根是提问、角色交替、父编号存在且更小（外加数组按编号升序）。 */
    private fun assertPackLegal(bytes: ByteArray) {
        val sessions = sessionsOf(bytes)
        assertTrue("导出包里必须有会话", sessions.isNotEmpty())
        for ((id, dto) in sessions) {
            assertNull("会话 $id 自检未通过：${checkSessionTree(dto)}", checkSessionTree(dto))
            val ids = dto.messages.map { it.id }
            assertEquals("会话 $id 的数组必须按编号升序", ids.sorted(), ids)
            val byId = dto.messages.associateBy { it.id }
            dto.messages.forEach { message ->
                val parentId = message.parentId
                if (parentId == null) {
                    assertEquals("会话 $id 根消息必须是 USER", "USER", message.role)
                } else {
                    assertTrue("会话 $id 父编号必须更小：${message.id} → $parentId", parentId < message.id)
                    val parent = requireNotNull(byId[parentId]) { "会话 $id 父消息缺失：$parentId" }
                    assertTrue("会话 $id 父子角色必须交替", parent.role != message.role)
                }
            }
        }
    }

    /** 本地库里的三不变量（导入后要成立）：根是提问、角色交替、没有环。 */
    private fun assertLocalTreeLegal(messages: List<MessageEntity>) {
        val byId = messages.associateBy { it.id }
        messages.forEach { message ->
            val parentId = message.parentId
            if (parentId == null) {
                assertEquals("根必须是提问（${message.id}）", "user", message.role)
            } else {
                val parent = requireNotNull(byId[parentId]) { "父消息缺失：$parentId" }
                assertTrue("父子角色必须交替（${message.id}）", parent.role != message.role)
            }
        }
        // 顺父指针走一遍：必须走到根，不许成环
        messages.forEach { message ->
            val seen = HashSet<String>(messages.size)
            var cursor: String? = message.id
            while (cursor != null) {
                assertTrue("父指针成环（${message.id}）", seen.add(cursor))
                cursor = byId[cursor]?.parentId
            }
        }
    }

    // ---------- 1. 脏库导出：重挂成提问根，包合法 ----------

    @Test
    fun 根是回答的脏会话_导出时重挂成提问根且包合法() {
        val (bytes, result) = export(listOf(session()), dirtyChain())

        assertEquals("会话数", 1, result.sessionCount)
        assertEquals("消息条数一条不少", 4, result.messageCount)
        assertEquals("被纠正的会话数", 1, result.repairedSessionCount)
        assertEquals("被纠正的异常根", 1, result.repairedRootCount)
        assertTrue("不该跳过任何会话：${result.skippedSessions}", result.skippedSessions.isEmpty())

        assertPackLegal(bytes)

        // 修完的形状：提问当根 → 它的回答 → 下一轮提问 → 回答
        val dto = sessionsOf(bytes).getValue(sessionId)
        assertEquals(listOf(1L, 2L, 3L, 4L), dto.messages.map { it.id })
        assertEquals(listOf("USER", "ASSISTANT", "USER", "ASSISTANT"), dto.messages.map { it.role })
        assertEquals(listOf(null, 1L, 2L, 3L), dto.messages.map { it.parentId })
        assertEquals("当前消息指向链尾", 4L, dto.currentMessageId)
    }

    // ---------- 2. 真修不了：跳过并报原因 ----------

    @Test
    fun 没有提问可当根_跳过该会话并在结果里报原因() {
        val (bytes, result) = export(listOf(session("s-orphan")), orphanOnly("s-orphan"))

        assertEquals("跳过的会话不该写进包", 0, result.sessionCount)
        assertEquals("跳过的消息也不该进包", 0, result.messageCount)
        assertEquals(1, result.skippedSessionCount)
        val skipped = result.skippedSessions.single()
        assertEquals("s-orphan", skipped.id)
        assertEquals(1, skipped.messageCount)
        assertTrue("原因要说清是根角色问题：${skipped.reason}", skipped.reason.contains("根不是 USER"))
        // 跳过一个会话后包仍然可读（不是废包）：只是少了那个会话
        assertTrue(sessionsOf(bytes).isEmpty())
        assertEquals(EXPORT_FORMAT_VERSION, import(bytes).formatVersion)
    }

    // ---------- 3. 脏包导入：不再整份拒收 ----------

    @Test
    fun 根是回答的老包_导入不抛错且消息条数不丢() {
        val bytes = dirtyPack(sessionId)

        val planned = import(bytes)
        assertEquals("会话数", 1, planned.sessions.size)
        assertEquals("消息条数一条不少", 4, planned.messages.size)
        assertEquals("修复的会话数", 1, planned.repairedSessionCount)
        assertEquals("修复的异常根", 1, planned.repairedRootCount)
        assertEquals("没有走孤儿路线", 0, planned.orphanSessionCount)

        assertLocalTreeLegal(planned.messages)
        // 根是「问题一」，不是那条回答
        val root = planned.messages.single { it.parentId == null }
        assertEquals("user", root.role)
        assertEquals("问题一", root.text)
        // 文本一条不丢
        assertEquals(
            listOf("问题一", "回答一", "问题二", "回答二").sorted(),
            planned.messages.map { it.text }.sorted(),
        )
    }

    // ---------- 4. 混合包：好的不修、脏的修好、修不了的跳过 ----------

    @Test
    fun 混合包_好的不修_脏的修好_修不了的跳过() {
        val sessions = listOf(session("s-clean"), session("s-dirty"), session("s-orphan"))
        val messages = cleanChain("s-clean") + dirtyChain("s-dirty") + orphanOnly("s-orphan")
        val (bytes, result) = export(sessions, messages)

        assertEquals("写进包的会话数", 2, result.sessionCount)
        assertEquals("写进包的消息数", 6, result.messageCount)
        assertEquals("只有脏会话被修", 1, result.repairedSessionCount)
        assertEquals(1, result.repairedRootCount)
        assertEquals(1, result.skippedSessionCount)
        assertEquals("s-orphan", result.skippedSessions.single().id)

        assertPackLegal(bytes)
        val ids = sessionsOf(bytes).keys
        assertTrue("干净的会话照原样写出", ids.contains("s-clean"))
        assertTrue("脏的会话修好后写出", ids.contains("s-dirty"))
        assertTrue("修不了的会话不写", !ids.contains("s-orphan"))
        // 干净会话的内容不许被顺手改掉
        val clean = sessionsOf(bytes).getValue("s-clean")
        assertEquals(listOf("USER", "ASSISTANT"), clean.messages.map { it.role })
    }

    /** 手工拼一份「根是回答」的包：与历史废包同一形状（A, U, U, A）。 */
    private fun dirtyPack(id: String): ByteArray {
        fun message(messageId: Long, parentId: Long?, role: String, content: String, at: String): String =
            """
            {"id": $messageId, "parent_id": ${parentId ?: "null"}, "role": "$role", "status": "FINISHED",
             "thinking_enabled": false, "search_enabled": false, "accumulated_token_usage": $messageId,
             "inserted_at": "$at",
             "fragments": [{"type": "${if (role == "USER") "REQUEST" else "RESPONSE"}", "content": "$content"}]}
            """.trimIndent()

        val messages = listOf(
            message(1, null, "ASSISTANT", "回答一", "2024-01-01T00:00:01.000Z"),
            message(2, 1, "USER", "问题一", "2024-01-01T00:00:01.007Z"),
            message(3, 2, "USER", "问题二", "2024-01-01T00:00:02.000Z"),
            message(4, 3, "ASSISTANT", "回答二", "2024-01-01T00:00:03.000Z"),
        )
        val sessionJson = """
            {"id": "$id", "title": "脏包会话", "pinned": false, "current_message_id": 4,
             "inserted_at": "2024-01-01T00:00:00Z", "updated_at": "2024-01-01T00:00:09Z",
             "messages": [${messages.joinToString(",")}]}
        """.trimIndent()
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
                """[{"id":"$id","title":"脏包会话","pinned":false,"message_count":4,
                    "inserted_at":"2024-01-01T00:00:00Z","updated_at":"2024-01-01T00:00:09Z"}]""",
            )
        }
        return bytes.toByteArray()
    }
}
