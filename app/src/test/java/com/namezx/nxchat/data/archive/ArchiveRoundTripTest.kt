package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 测什么：归档的往返（导入 → 导出 → 再导入），也就是「导入的数据能不能原样带出去再带回来」。
 *
 * 为什么这么测：
 *  - 单看导入或单看导出都会漏掉一类错误：某一侧把字段名、时间格式、状态取值写成了另一种方言，
 *    自己读自己永远正确，只有往返一次才会暴露（例如思考秒数在导出时被写成 0，
 *    或者用户消息的状态被改掉、正文被重新排序）；
 *  - 往返链路里没有数据库：ArchiveImporter.read 出的是纯数据，ArchiveExporter.write 只吃这些纯数据，
 *    因此可以在 JVM 单测里完整跑通，不需要真机、不需要网络；
 *  - 同时盯住格式版本：导出的产物必须仍是官方 export_format_version = 3，否则用户拿去向官方导入会失败。
 */
class ArchiveRoundTripTest {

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

    private fun indexJson(id: String, title: String, messageCount: Int): String =
        """[{"id":"$id","title":"$title","pinned":false,"message_count":$messageCount,
            "inserted_at":"2024-01-01T00:00:00Z","updated_at":"2024-01-02T00:00:00Z"}]"""

    /** 一问一答：USER 带正文，ASSISTANT 带思考（2.5 秒）与正文。 */
    private fun sampleSession(title: String? = "往返测试会话", messages: String = twoMessages): String {
        val titleField = if (title == null) "null" else "\"$title\""
        return """
        {
          "id": "s1",
          "title": $titleField,
          "pinned": false,
          "current_message_id": 2,
          "inserted_at": "2024-01-01T00:00:00Z",
          "updated_at": "2024-01-02T00:00:00Z",
          "messages": [ $messages ]
        }
        """.trimIndent()
    }

    private val twoMessages = """
        {
          "id": 1, "parent_id": null, "role": "USER", "status": "FINISHED",
          "thinking_enabled": false, "search_enabled": false,
          "accumulated_token_usage": 0, "inserted_at": "2024-01-01T00:00:00Z",
          "fragments": [{"type": "REQUEST", "content": "你好"}]
        },
        {
          "id": 2, "parent_id": 1, "role": "ASSISTANT", "status": "FINISHED",
          "thinking_enabled": true, "search_enabled": false,
          "accumulated_token_usage": 42, "inserted_at": "2024-01-02T00:00:00Z",
          "fragments": [
            {"type": "THINK", "content": "先想一想再答", "elapsed_secs": 2.5},
            {"type": "RESPONSE", "content": "你好呀"}
          ]
        }
    """.trimIndent()

    private fun import(bytes: ByteArray): PlannedArchive = bytes.inputStream().use { ArchiveImporter.read(it, null) }

    /** 把导入结果原样导出成新归档，再读回来。 */
    private fun roundTrip(planned: PlannedArchive): PlannedArchive {
        val out = ByteArrayOutputStream()
        ArchiveExporter.write(
            out,
            listOf(ExportSession(planned.sessions.single(), planned.messages, planned.attachments)),
        )
        return import(out.toByteArray())
    }

    private fun samplePlanned(): PlannedArchive = import(
        zip(
            MANIFEST_PATH to """{"export_format_version":3}""",
            sessionPath("s1") to sampleSession(),
            INDEX_PATH to indexJson("s1", "往返测试会话", 2),
        ),
    )

    /** 读出 ZIP 的条目名（按写入顺序）与指定条目内容，用来断言产物结构。 */
    private fun entries(bytes: ByteArray): List<String> {
        val names = ArrayList<String>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                names += entry.name
            }
        }
        return names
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

    // ---------- 往返一致性 ----------

    @Test
    fun 往返_会话数与消息数不变() {
        val first = samplePlanned()
        val second = roundTrip(first)
        assertEquals(1, second.sessions.size)
        assertEquals(first.messages.size, second.messages.size)
        assertEquals(2, second.messages.size)
    }

    @Test
    fun 往返_标题与时间不变() {
        val first = samplePlanned()
        val second = roundTrip(first)
        assertEquals(first.sessions.single().title, second.sessions.single().title)
        assertEquals("往返测试会话", second.sessions.single().title)
        assertEquals(first.sessions.single().createdAt, second.sessions.single().createdAt)
        assertEquals(first.sessions.single().updatedAt, second.sessions.single().updatedAt)
    }

    @Test
    fun 往返_正文与角色顺序不变() {
        val first = samplePlanned()
        val second = roundTrip(first)
        assertEquals(listOf("user", "assistant"), second.messages.map { it.role })
        assertEquals(first.messages.map { it.text }, second.messages.map { it.text })
        assertEquals(listOf("你好", "你好呀"), second.messages.map { it.text })
    }

    @Test
    fun 往返_思考内容与秒数不变() {
        val first = samplePlanned()
        val second = roundTrip(first)
        val assistantFirst = first.messages[1]
        val assistantSecond = second.messages[1]
        assertEquals("先想一想再答", assistantSecond.thinking)
        assertEquals(assistantFirst.thinking, assistantSecond.thinking)
        // 秒数在归档里是小数、本地是整数，往返一趟必须仍落在同一秒上
        assertEquals(assistantFirst.thinkingSeconds, assistantSecond.thinkingSeconds)
        assertEquals(3, assistantSecond.thinkingSeconds)
    }

    @Test
    fun 往返_状态与累计token不变() {
        val first = samplePlanned()
        val second = roundTrip(first)
        assertEquals(first.messages.map { it.status }, second.messages.map { it.status })
        assertEquals(first.messages.map { it.outputTokens }, second.messages.map { it.outputTokens })
        assertEquals(42, second.messages[1].outputTokens)
        // 归档只有「累计 token」，输入列本来就没有，必须保持「未知」而不是被补成 0
        assertNull(second.messages[1].inputTokens)
        assertNull(second.messages[1].error)
    }

    // ---------- 未知用量 vs 真 0（两列可空后的核心约定） ----------

    /** 把两列用量一起改掉（null = 未知，0 = 服务端真的给了 0），其余字段保持样本原样。 */
    private fun withUsage(planned: PlannedArchive, input: Int?, output: Int?): PlannedArchive =
        planned.copy(messages = planned.messages.map { it.copy(inputTokens = input, outputTokens = output) })

    private fun exportOf(planned: PlannedArchive): ByteArray {
        val out = ByteArrayOutputStream()
        ArchiveExporter.write(
            out,
            listOf(ExportSession(planned.sessions.single(), planned.messages, planned.attachments)),
        )
        return out.toByteArray()
    }

    @Test
    fun 往返_未知用量导出写0_再导入是0() {
        // 未知 → 导出写 0 → 导入 0。取舍见 accumulatedUsage 的注释：
        // 读取端把该字段当必填，缺了整份拒收，所以未知也写 0；代价是文件里分不出未知与真 0，
        // 但本地库仍用 null 表示未知，不受影响。
        val unknown = withUsage(samplePlanned(), input = null, output = null)

        val bytes = exportOf(unknown)
        val sessionJson = entryText(bytes, sessionPath("s1")).orEmpty()
        assertTrue(
            "字段必须永远存在且未知写 0（缺字段会被读取端整份拒收）：$sessionJson",
            sessionJson.contains("\"accumulated_token_usage\":0"),
        )
        // 「永远写」的最小证据：条目数 = 消息数，且没有一条写成 null
        val fieldCount = Regex("\"accumulated_token_usage\"").findAll(sessionJson).count()
        assertEquals("每条消息都必须带该字段（读取端要求必填）", 2, fieldCount)
        assertFalse("不许写成 null：$sessionJson", sessionJson.contains("\"accumulated_token_usage\":null"))

        // 用我们自己的导入器读回来：不报错、条数不变、数值是 0
        val back = import(bytes)
        assertEquals(2, back.messages.size)
        back.messages.forEach { message ->
            assertEquals("未知折叠成 0 后只能读出 0（已知代价）", 0, message.outputTokens)
            assertNull("输入列归档里没有拆分，导入仍落 null", message.inputTokens)
        }
    }

    @Test
    fun 往返_真0用量导出写0_再导入仍是0() {
        // 真 0 → 导出 0 → 导入 0。与「未知」在文件里已经不可区分了，
        // 这条只剩一个作用：保证真 0 不会被写成别的值（比如被当成未知而省略）。
        val zeros = withUsage(samplePlanned(), input = 0, output = 0)

        val bytes = exportOf(zeros)
        val sessionJson = entryText(bytes, sessionPath("s1")).orEmpty()
        assertTrue(
            "真 0 必须写出来：$sessionJson",
            sessionJson.contains("\"accumulated_token_usage\":0"),
        )

        val back = import(bytes)
        assertEquals(0, back.messages[1].outputTokens)
        assertNull(back.messages[1].inputTokens)
    }

    // ---------- 命中缓存：累计 token 必须按官方四项之和 ----------

    /**
     * 口径（services/chat/history/toArchive.ts:200-207）：
     * `input_tokens + cache_creation_input_tokens + cache_read_input_tokens + output_tokens`。
     * 这里构造一条命中缓存的助手消息：未命中输入 13、缓存写入 7、缓存读取 4000、输出 42，
     * 期望 4062。只写 input+output 会得到 55——那正是本次要修的静默低估。
     */
    @Test
    fun 命中缓存时_导出累计token是四项之和() {
        val planned = samplePlanned()
        val cached = planned.copy(
            messages = planned.messages.map {
                it.copy(
                    inputTokens = 13,
                    cacheCreationTokens = 7,
                    cacheReadTokens = 4000,
                    outputTokens = 42,
                )
            },
        )

        val bytes = exportOf(cached)
        val sessionJson = entryText(bytes, sessionPath("s1")).orEmpty()
        assertTrue(
            "缓存两项必须计入累计 token（13+7+4000+42=4062）：$sessionJson",
            sessionJson.contains("\"accumulated_token_usage\":4062"),
        )

        // 导入侧只有一列「累计值」，落在输出列；4062 说明导出没把缓存漏掉
        val back = import(bytes)
        assertEquals(4062, back.messages[1].outputTokens)
    }

    /**
     * 缓存两项未知、输入输出已知时：只把拿得到的字段相加（下界），
     * 既不能整段丢掉已知数据，也不能把未知当 0 假装精确。
     */
    @Test
    fun 缓存未知时_累计token只把已知字段相加() {
        val partial = samplePlanned().copy(
            messages = samplePlanned().messages.map {
                it.copy(inputTokens = 13, cacheCreationTokens = null, cacheReadTokens = null, outputTokens = 42)
            },
        )
        val sessionJson = entryText(exportOf(partial), sessionPath("s1")).orEmpty()
        assertTrue(
            "未知的缓存两项不参与求和，已知部分照加（13+42=55）：$sessionJson",
            sessionJson.contains("\"accumulated_token_usage\":55"),
        )
    }

    @Test
    fun 往返_顺序号仍从0连续() {
        val second = roundTrip(samplePlanned())
        assertEquals(listOf(0L, 1L), second.messages.map { it.ordinal })
    }

    @Test
    fun 往返_空标题会话导出后再导入仍是空串() {
        val first = import(
            zip(
                MANIFEST_PATH to """{"export_format_version":3}""",
                sessionPath("s1") to sampleSession(title = null),
                INDEX_PATH to indexJson("s1", "x", 2),
            ),
        )
        assertEquals("", first.sessions.single().title)
        assertEquals("", roundTrip(first).sessions.single().title)
    }

    @Test
    fun 往返_空会话也能导出再导入() {
        // 界面上「新建了但没发消息」的会话必须能带出去，导出端要写 current_message_id = 0
        val empty = """
        {
          "id": "s1", "title": "空会话", "pinned": false, "current_message_id": 0,
          "inserted_at": "2024-01-01T00:00:00Z", "updated_at": "2024-01-01T00:00:00Z",
          "messages": []
        }
        """.trimIndent()
        val first = import(
            zip(
                MANIFEST_PATH to """{"export_format_version":3}""",
                sessionPath("s1") to empty,
                INDEX_PATH to indexJson("s1", "空会话", 0),
            ),
        )
        assertEquals(0, first.messages.size)
        val second = roundTrip(first)
        assertEquals(1, second.sessions.size)
        assertEquals(0, second.messages.size)
        assertEquals("空会话", second.sessions.single().title)
    }

    // ---------- 导出产物的结构（读取端会校验这些） ----------

    @Test
    fun 产物_必须仍是格式版本3且manifest是第一个条目() {
        val out = ByteArrayOutputStream()
        val planned = samplePlanned()
        ArchiveExporter.write(
            out,
            listOf(ExportSession(planned.sessions.single(), planned.messages, planned.attachments)),
        )
        val bytes = out.toByteArray()

        val names = entries(bytes)
        assertEquals("manifest.json 必须是第一个条目", MANIFEST_PATH, names.first())
        assertEquals(listOf(MANIFEST_PATH, sessionPath("s1"), INDEX_PATH), names)
        assertEquals(
            """{"export_format_version":3}""",
            entryText(bytes, MANIFEST_PATH),
        )
    }

    @Test
    fun 产物_会话文件里的时间必须是UTC的ISO8601带Z() {
        val out = ByteArrayOutputStream()
        val planned = samplePlanned()
        ArchiveExporter.write(
            out,
            listOf(ExportSession(planned.sessions.single(), planned.messages, planned.attachments)),
        )
        val sessionJson = entryText(out.toByteArray(), sessionPath("s1")).orEmpty()
        assertTrue("导出时间必须能被 Instant.parse 解析：$sessionJson", sessionJson.contains("2024-01-01T00:00:00Z"))
        assertTrue(sessionJson.contains("\"role\":\"USER\""))
        assertTrue(sessionJson.contains("\"role\":\"ASSISTANT\""))
    }

    @Test
    fun 产物_导出结果统计与实际条数一致() {
        val out = ByteArrayOutputStream()
        val planned = samplePlanned()
        val result = ArchiveExporter.write(
            out,
            listOf(ExportSession(planned.sessions.single(), planned.messages, planned.attachments)),
        )
        assertEquals(1, result.sessionCount)
        assertEquals(2, result.messageCount)
        assertEquals(0, result.attachmentCount)
        assertTrue("产物应当有实际字节数", result.byteCount > 0)
        assertEquals(result.byteCount, out.size().toLong())
    }
}
