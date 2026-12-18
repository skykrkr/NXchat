package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.data.db.decodeThinkingParts
import com.namezx.nxchat.data.db.encodeThinkingParts
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 测什么：思考分段在**归档这条进出口**上会不会丢。
 *
 * 为什么值得测：
 *  - 归档里一个 THINK 片段对应界面上的一个分步点，导入时把它 `joinToString` 成整串是最容易
 *    「顺手把边界扔掉」的一处——片段列表就在手上，不在这时算边界，以后只能从整串里猜；
 *  - 导出方向同理：边界存在时按段写回多个 THINK 片段，「导出 → 导入」一来一回分段数量才不变；
 *  - 反向也要成立：**没有**边界的消息导出后仍是**一个** THINK 片段，不能凭空切出多段。
 *
 * 归档格式里没有 content_block 序号，所以导入进来的分段块号一律 -1（渲染层退回按出现顺序排列），
 * 这一点在下面显式断言，免得以后有人以为「块号也保住了」。
 */
class ThinkingPartsArchiveTest {

    @get:Rule
    val temp = TemporaryFolder()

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

    /**
     * 一问一答，回答里**三段思考 + 中间两轮搜索**：
     * THINK → TOOL_SEARCH → THINK → TOOL_OPEN → THINK → RESPONSE。
     * 真实的流式回答就是这个形状（搜一次 → 接着想 → 再读一页 → 再想）。
     */
    private fun multiStepSessionJson(status: String = "FINISHED"): String = """
        {
          "id": "s1",
          "title": "多步思考",
          "pinned": false,
          "current_message_id": 2,
          "inserted_at": "2024-01-01T00:00:00Z",
          "updated_at": "2024-01-02T00:00:00Z",
          "messages": [
            {
              "id": 1, "parent_id": null, "role": "USER", "status": "FINISHED",
              "thinking_enabled": false, "search_enabled": false,
              "accumulated_token_usage": 0, "inserted_at": "2024-01-01T00:00:00Z",
              "fragments": [{"type": "REQUEST", "content": "帮我查一下"}]
            },
            {
              "id": 2, "parent_id": 1, "role": "ASSISTANT", "status": "$status",
              "thinking_enabled": true, "search_enabled": true,
              "accumulated_token_usage": 42, "inserted_at": "2024-01-02T00:00:00Z",
              "fragments": [
                {"type": "THINK", "content": "先查资料", "elapsed_secs": 2.5},
                {"type": "TOOL_SEARCH", "status": "FINISHED", "queries": ["查一下"],
                 "results": [{"url": "https://example.com/a", "title": "A"}]},
                {"type": "THINK", "content": "再核对"},
                {"type": "TOOL_OPEN", "status": "FINISHED", "url": "https://example.com/a", "title": "A"},
                {"type": "THINK", "content": "最后下结论"},
                {"type": "RESPONSE", "content": "结论如下"}
              ]
            }
          ]
        }
        """.trimIndent()

    private fun read(bytes: ByteArray): PlannedArchive =
        bytes.inputStream().use { ArchiveImporter.read(it, null) }

    private fun readMultiStep(status: String = "FINISHED"): PlannedArchive = read(
        zip(
            MANIFEST_PATH to """{"export_format_version":3}""",
            sessionPath("s1") to multiStepSessionJson(status),
            INDEX_PATH to indexJson("s1", "多步思考", 2),
        ),
    )

    private fun assistantOf(planned: PlannedArchive): MessageEntity =
        planned.messages.single { it.role == "assistant" }

    // ---------- 导入 ----------

    @Test
    fun `导入时按THINK片段算出分段边界`() {
        val assistant = assistantOf(readMultiStep())

        // 整串不变：上下文、复制、导出读的还是这一串
        assertEquals("先查资料再核对最后下结论", assistant.thinking)
        val stored = decodeThinkingParts(assistant.thinkingParts, assistant.thinking)
        assertNotNull("三个 THINK 片段必须存下边界，否则历史消息又只剩一段", stored)
        assertEquals(listOf("先查资料", "再核对", "最后下结论"), stored!!.parts)
        // 归档格式没有 content_block 序号：块号一律 -1（渲染层按出现顺序降级排列）
        assertEquals(listOf(-1, -1, -1), stored.blocks)
        // 耗时取第一个非空值，导入的整数位与以前一致（2.5 → 3）
        assertEquals(3, assistant.thinkingSeconds)
    }

    @Test
    fun `只有一个THINK片段的回答不存边界`() {
        val planned = read(
            zip(
                MANIFEST_PATH to """{"export_format_version":3}""",
                sessionPath("s1") to """
                    {
                      "id": "s1", "title": "单步", "pinned": false, "current_message_id": 2,
                      "inserted_at": "2024-01-01T00:00:00Z", "updated_at": "2024-01-02T00:00:00Z",
                      "messages": [
                        {"id": 1, "parent_id": null, "role": "USER", "status": "FINISHED",
                         "thinking_enabled": false, "search_enabled": false,
                         "accumulated_token_usage": 0, "inserted_at": "2024-01-01T00:00:00Z",
                         "fragments": [{"type": "REQUEST", "content": "你好"}]},
                        {"id": 2, "parent_id": 1, "role": "ASSISTANT", "status": "FINISHED",
                         "thinking_enabled": true, "search_enabled": false,
                         "accumulated_token_usage": 10, "inserted_at": "2024-01-02T00:00:00Z",
                         "fragments": [
                           {"type": "THINK", "content": "只想了一步"},
                           {"type": "RESPONSE", "content": "你好"}
                         ]}
                      ]
                    }
                """.trimIndent(),
                INDEX_PATH to indexJson("s1", "单步", 2),
            ),
        )
        val assistant = assistantOf(planned)
        assertEquals("只想了一步", assistant.thinking)
        // 一段不存：一段与「没有边界」在界面上完全等价，存了只是多一列噪音
        assertNull(assistant.thinkingParts)
    }

    @Test
    fun `拒绝回复丢掉思考也丢掉边界`() {
        val assistant = assistantOf(readMultiStep(status = "CONTENT_FILTER"))
        assertEquals("", assistant.thinking)
        assertNull(assistant.thinkingParts)
        // 拒绝回复的正文只留模板；这条用例本身没有模板片段，所以正文是空串
        assertNull(assistant.error)
    }

    // ---------- 导出 → 导入往返 ----------

    @Test
    fun `导出一来一回分段数量与内容都不变`() {
        val planned = readMultiStep()
        val assistant = assistantOf(planned)
        val original = decodeThinkingParts(assistant.thinkingParts, assistant.thinking)!!

        val zipBytes = ByteArrayOutputStream().also { out ->
            ArchiveExporter.write(out, listOf(ExportSession(planned.sessions.single(), planned.messages, emptyList())))
        }.toByteArray()

        val reimported = assistantOf(read(zipBytes))
        assertEquals("整串思考必须逐字一致", assistant.thinking, reimported.thinking)
        assertEquals(assistant.thinkingSeconds, reimported.thinkingSeconds)

        val again = decodeThinkingParts(reimported.thinkingParts, reimported.thinking)
        assertNotNull("导出必须按段写回多个 THINK 片段", again)
        assertEquals(original.parts, again!!.parts)
        // 块号本来就只是 -1，往返之后仍是 -1：归档格式没有这个字段
        assertEquals(original.blocks, again.blocks)

        // 出口那一步确实写成了三个 THINK 片段（不是靠导入端再切一次猜出来的）
        val fragments = buildFragments(reimported, emptyList()) { null }
        assertEquals(3, fragments.filterIsInstance<ThinkFragment>().size)
        // 耗时只挂在第一段：导入端取「第一个非空耗时」，写多份只会互相矛盾
        assertEquals(
            listOf(3.0, null, null),
            fragments.filterIsInstance<ThinkFragment>().map { it.elapsedSecs },
        )
    }

    @Test
    fun `没有边界的消息导出后仍然只有一个THINK片段`() {
        val message = MessageEntity(
            id = "a1",
            sessionId = "s1",
            role = "assistant",
            text = "回答",
            thinking = "这一整串没有边界信息",
            thinkingSeconds = 5,
            createdAt = 1_000L,
            status = MessageStatus.FINISHED,
        )
        val fragments = buildFragments(message, emptyList()) { null }
        val thinks = fragments.filterIsInstance<ThinkFragment>()
        assertEquals(1, thinks.size)
        assertEquals("这一整串没有边界信息", thinks.single().content)
        assertEquals(5.0, thinks.single().elapsedSecs)
    }

    /** 边界不可信（正文和边界对不上）时，导出必须退回整串一段，而不是按坏边界切出半句话。 */
    @Test
    fun `边界与正文对不上时导出退回整串一段`() {
        val message = MessageEntity(
            id = "a1",
            sessionId = "s1",
            role = "assistant",
            text = "回答",
            thinking = "短正文",
            // 按更长的正文写的边界
            thinkingParts = encodeThinkingParts("更长的正文一对不上的", listOf("更长的", "正文一对不上的"), listOf(0, 2)),
            createdAt = 1_000L,
            status = MessageStatus.FINISHED,
        )
        val thinks = buildFragments(message, emptyList()) { null }.filterIsInstance<ThinkFragment>()
        assertEquals(1, thinks.size)
        assertEquals("短正文", thinks.single().content)
    }
}
