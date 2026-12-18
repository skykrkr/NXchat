package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 元信息快照 metaReminder 的归档往返（设备复验发现的回归：导出→导入后快照 29 → 0）。
 *
 * 归档格式仍是 export_format_version = 3，只在消息上附加可选字段 `meta_reminder`：
 *  - assistant 行有快照就原样写出，经导出→导入后逐字保留、数量一致；
 *  - 提问行一律为 null（导出写 null，导入即使归档里带了也不收）；
 *  - 旧 v3 自产归档与早期导出归档没有该字段 → 照常导入，全部为 null。
 */
class ArchiveMetaReminderTest {

    private val snapshotFirst = "2026-12-17,星期四,测试省示例市,App,中文"
    private val snapshotSecond = "2026-12-18,星期五,,App,中文"

    // ---------- 造样本 ----------

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            for ((name, content) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun import(bytes: ByteArray): PlannedArchive =
        bytes.inputStream().use { ArchiveImporter.read(it, null) }

    private fun exportBytes(planned: PlannedArchive): ByteArray {
        val out = ByteArrayOutputStream()
        ArchiveExporter.write(
            out,
            listOf(ExportSession(planned.sessions.single(), planned.messages, planned.attachments)),
        )
        return out.toByteArray()
    }

    private fun entryText(bytes: ByteArray, name: String): String? {
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == name) return zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        return null
    }

    /** 一条消息的归档 JSON；[snapshot] 非 null 时把扩展字段直接写进原始 JSON（只用于简单文本）。 */
    private fun messageJson(
        id: Long,
        parentId: Long?,
        role: String,
        text: String,
        snapshot: String? = null,
    ): String {
        val snapshotField = if (snapshot == null) "" else ", \"meta_reminder\": \"$snapshot\""
        val fragmentType = if (role == "USER") "REQUEST" else "RESPONSE"
        return """
            {
              "id": $id, "parent_id": ${parentId ?: "null"}, "role": "$role", "status": "FINISHED",
              "thinking_enabled": false, "search_enabled": false,
              "accumulated_token_usage": $id, "inserted_at": "2026-12-17T00:00:0${id}Z"$snapshotField,
              "fragments": [{"type": "$fragmentType", "content": "$text"}]
            }
        """.trimIndent()
    }

    private fun plannedFrom(vararg messages: String, currentMessageId: Long = messages.size.toLong()): PlannedArchive {
        val sessionJson = """
            {
              "id": "s1",
              "title": "快照往返",
              "pinned": false,
              "current_message_id": $currentMessageId,
              "inserted_at": "2026-12-17T00:00:00Z",
              "updated_at": "2026-12-18T00:00:00Z",
              "messages": [${messages.joinToString(",")}]
            }
        """.trimIndent()
        val indexJson = """[{"id":"s1","title":"快照往返","pinned":false,"message_count":${messages.size},
            "inserted_at":"2026-12-17T00:00:00Z","updated_at":"2026-12-18T00:00:00Z"}]"""
        return import(
            zip(
                MANIFEST_PATH to """{"export_format_version":3}""",
                sessionPath("s1") to sessionJson,
                INDEX_PATH to indexJson,
            ),
        )
    }

    private fun withSnapshots(planned: PlannedArchive, byArchiveId: Map<Long, String>): PlannedArchive =
        planned.copy(
            messages = planned.messages.map { message ->
                val archiveId = message.archiveId
                if (archiveId != null && message.role == "assistant") {
                    message.copy(metaReminder = byArchiveId[archiveId])
                } else {
                    message
                }
            },
        )

    // ---------- 往返无损 ----------

    @Test
    fun `两条回答的快照经导出再导入原样保留_数量一致_提问行为null`() {
        val original = plannedFrom(
            messageJson(1, null, "USER", "第一问"),
            messageJson(2, 1, "ASSISTANT", "第一答"),
            messageJson(3, 2, "USER", "第二问"),
            messageJson(4, 3, "ASSISTANT", "第二答"),
        )
        val withSnapshots = withSnapshots(
            original,
            mapOf(2L to snapshotFirst, 4L to snapshotSecond),
        )
        assertEquals(
            listOf("user", "assistant", "user", "assistant"),
            withSnapshots.messages.map { it.role },
        )
        assertEquals(
            listOf(null, snapshotFirst, null, snapshotSecond),
            withSnapshots.messages.map { it.metaReminder },
        )

        val bytes = exportBytes(withSnapshots)

        // 版本不变（仍可被读取端按 v3 导入），字段是消息上的可选扩展
        assertEquals("""{"export_format_version":3}""", entryText(bytes, MANIFEST_PATH))
        val sessionJson = entryText(bytes, sessionPath("s1")).orEmpty()
        val dto = archiveJson.decodeFromString(SessionFileDto.serializer(), sessionJson)
        assertEquals(listOf(null, snapshotFirst, null, snapshotSecond), dto.messages.map { it.metaReminder })
        assertEquals("只有两条 assistant 行写出非空快照", 2, Regex("\"meta_reminder\":\"").findAll(sessionJson).count())
        assertEquals("两条提问行写 null", 2, Regex("\"meta_reminder\":null").findAll(sessionJson).count())

        val back = import(bytes)
        assertEquals(withSnapshots.messages.size, back.messages.size)
        assertEquals(withSnapshots.messages.map { it.metaReminder }, back.messages.map { it.metaReminder })
        assertEquals(listOf(null, snapshotFirst, null, snapshotSecond), back.messages.map { it.metaReminder })
        assertEquals(2, back.messages.count { it.role == "assistant" && it.metaReminder != null })
    }

    @Test
    fun `重新生成的多版本回答各自快照经导出导入仍各留各的`() {
        // 同一条提问下两个回答版本（当前停在 id=3 的新回答）：旧版本的快照不能丢、也不能被新快照覆盖
        val original = plannedFrom(
            messageJson(1, null, "USER", "问题"),
            messageJson(2, 1, "ASSISTANT", "旧回答"),
            messageJson(3, 1, "ASSISTANT", "新回答"),
            currentMessageId = 3,
        )
        val withSnapshots = withSnapshots(
            original,
            mapOf(2L to snapshotFirst, 3L to snapshotSecond),
        )
        assertEquals(listOf(null, snapshotFirst, snapshotSecond), withSnapshots.messages.map { it.metaReminder })

        val back = import(exportBytes(withSnapshots))
        assertEquals(3, back.messages.size)
        assertEquals(listOf(null, snapshotFirst, snapshotSecond), back.messages.map { it.metaReminder })
        assertEquals(2, back.messages.mapNotNull { it.metaReminder }.distinct().size)
    }

    @Test
    fun `旧v3归档没有meta_reminder字段_照常导入且全部为null`() {
        val old = plannedFrom(
            messageJson(1, null, "USER", "第一问"),
            messageJson(2, 1, "ASSISTANT", "第一答"),
            messageJson(3, 2, "USER", "第二问"),
            messageJson(4, 3, "ASSISTANT", "第二答"),
        )
        assertEquals(4, old.messages.size)
        assertTrue("旧包没有该字段，全部为 null", old.messages.all { it.metaReminder == null })

        val bytes = exportBytes(old)
        val sessionJson = entryText(bytes, sessionPath("s1")).orEmpty()
        assertTrue("没有快照时写 null：$sessionJson", sessionJson.contains("\"meta_reminder\":null"))
        assertTrue("没有快照时不许凭空造出非空值", !sessionJson.contains("\"meta_reminder\":\""))

        val back = import(bytes)
        assertEquals(4, back.messages.size)
        assertTrue(back.messages.all { it.metaReminder == null })
    }

    @Test
    fun `提问行即使归档里带了meta_reminder也不收_导出一律写null`() {
        val parsed = plannedFrom(
            messageJson(1, null, "USER", "问", snapshot = snapshotFirst),
            messageJson(2, 1, "ASSISTANT", "答", snapshot = snapshotSecond),
        )
        assertNull("提问行不收快照", parsed.messages[0].metaReminder)
        assertEquals(snapshotSecond, parsed.messages[1].metaReminder)

        val bytes = exportBytes(parsed)
        val dto = archiveJson.decodeFromString(
            SessionFileDto.serializer(),
            entryText(bytes, sessionPath("s1")).orEmpty(),
        )
        assertEquals(listOf(null, snapshotSecond), dto.messages.map { it.metaReminder })

        val back = import(bytes)
        assertEquals(listOf(null, snapshotSecond), back.messages.map { it.metaReminder })
    }

    @Test
    fun `快照里的引号反斜杠与换行经导出导入逐字不变`() {
        val weird = "2026-12-17,星期四,\"示例市\"\\路径,App,中文\n第二行"
        val original = plannedFrom(
            messageJson(1, null, "USER", "问"),
            messageJson(2, 1, "ASSISTANT", "答"),
        )
        val withSnapshot = withSnapshots(original, mapOf(2L to weird))
        assertEquals(weird, withSnapshot.messages[1].metaReminder)

        val back = import(exportBytes(withSnapshot))
        assertEquals(weird, back.messages.first { it.role == "assistant" }.metaReminder)
        assertNull(back.messages.first { it.role == "user" }.metaReminder)
    }
}
