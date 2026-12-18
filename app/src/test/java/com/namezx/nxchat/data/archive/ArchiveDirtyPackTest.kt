package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

/**
 * 可选关卡：**老库导出的废包**进来 → 修 → 出去必须是一份读取端能收的包，且一条消息都不丢。
 *
 * 用哪份包：环境变量指向的任意含脏链的归档（根是 ASSISTANT、时间倒挂等）。
 * 它不属于仓库样本，所以靠环境变量给路径；没设就跳过（`assumeTrue`）：
 *
 * ```
 * $env:NXCHAT_TEST_ARCHIVE_DIRTY_PACK = '<导出的 zip 绝对路径>'
 * gradle testDebugUnitTest --tests '*ArchiveDirtyPackTest*'
 * ```
 *
 * 三道关卡：
 *  1. 导入：不抛错，会话与消息一条不少，并报出修了几个异常根；
 *  2. 导出：写出来的包逐会话自检通过（根是提问、父编号更小、角色交替），被跳过的会话为 0；
 *  3. 再导入：会话数与消息数不变。
 *
 * 另一条更硬的比对（[修复后的脏包与标准包逐会话一致]）：同时设 `NXCHAT_TEST_ARCHIVE_SAMPLE` 时，
 * 把修好的包与标准包比「当前路径的角色 + 时间戳序列」——共有会话必须零差异。
 * 这证明修复规则还原的不是「某种合法形状」，而是当初那条对话。
 */
class ArchiveDirtyPackTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun archiveFrom(env: String): File? {
        val path = System.getenv(env).orEmpty()
        if (path.isEmpty()) return null
        val file = File(path)
        return if (file.isFile) file else null
    }

    private fun importFile(file: File): PlannedArchive = file.inputStream().use { ArchiveImporter.read(it, null) }

    private fun exportTo(planned: PlannedArchive, file: File): ArchiveExportResult {
        val bySession = planned.messages.groupBy { it.sessionId }
        val items = planned.sessions.map { session ->
            ExportSession(session, bySession[session.id].orEmpty(), emptyList())
        }
        return file.outputStream().use { out -> ArchiveExporter.write(out, items) }
    }

    /** 归档文件里每个会话的 DTO（只读 JSON 条目；图片条目跳过）。 */
    private fun sessionsOf(file: File): Map<String, SessionFileDto> {
        val result = LinkedHashMap<String, SessionFileDto>()
        ZipFile(file).use { zip ->
            zip.entries().asSequence()
                .filter { it.name.startsWith("chat_sessions/") && it.name.endsWith(".json") }
                .forEach { entry ->
                    val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    val dto = archiveJson.decodeFromString(SessionFileDto.serializer(), text)
                    result[dto.id] = dto
                }
        }
        return result
    }

    /** 一份归档里所有会话都必须自检通过：根是提问、父编号更小、角色交替。 */
    private fun assertAllSessionsLegal(file: File): Int {
        var checked = 0
        for ((id, dto) in sessionsOf(file)) {
            assertNull("会话 $id 自检未通过：${checkSessionTree(dto)}", checkSessionTree(dto))
            checked++
        }
        return checked
    }

    @Test
    fun 脏包_导入导出再导入_会话与条数一条不丢且包合法() {
        val archive = archiveFrom("NXCHAT_TEST_ARCHIVE_DIRTY_PACK")
        assumeTrue("没有设置 NXCHAT_TEST_ARCHIVE_DIRTY_PACK，跳过脏包往返", archive != null)

        // ① 导入：老库导出的废包以前在这里整份报「根消息必须是 USER」
        val first = importFile(archive!!)
        assertTrue("归档应当含有会话", first.sessions.isNotEmpty())
        assertTrue("消息总数应不少于会话数", first.messages.size >= first.sessions.size)
        assertTrue("应当报出修复的会话数", first.repairedSessionCount > 0)
        println(
            "[脏包] 导入：会话=${first.sessions.size} 消息=${first.messages.size} " +
                "修复会话=${first.repairedSessionCount} 修复异常根=${first.repairedRootCount} " +
                "孤儿会话=${first.orphanSessionCount}",
        )

        // ② 导出：包必须自检通过，一个会话都不许跳过
        val out = temp.newFile("dirty-repaired.zip")
        val result = exportTo(first, out)
        assertEquals("写进包的会话数", first.sessions.size, result.sessionCount)
        assertEquals("写进包的消息数", first.messages.size, result.messageCount)
        assertEquals("修好之后再导出不该再需要修", 0, result.repairedSessionCount)
        assertEquals("一个会话都不该跳过：${result.skippedSessions}", 0, result.skippedSessionCount)
        assertEquals("逐会话自检通过的会话数", first.sessions.size, assertAllSessionsLegal(out))
        println("[脏包] 导出：会话=${result.sessionCount} 消息=${result.messageCount} 字节=${result.byteCount}")

        // ③ 再导入：条数与结构都得还在
        val second = importFile(out)
        assertEquals("再导入的会话数", first.sessions.size, second.sessions.size)
        assertEquals("再导入的消息数", first.messages.size, second.messages.size)
        assertEquals("再导入不该再需要修", 0, second.repairedSessionCount)
        println("[脏包] 再导入：会话=${second.sessions.size} 消息=${second.messages.size}")
    }

    /**
     * 更硬的一条：修好的包与**标准包**逐会话比「当前对话」的角色 + 时间戳序列。
     *
     * 只比两边共有的会话；零差异说明修复还原的是当初那条对话，而不是「随便凑一条合法链」。
     */
    @Test
    fun 修复后的脏包与标准包逐会话一致() {
        val dirty = archiveFrom("NXCHAT_TEST_ARCHIVE_DIRTY_PACK")
        val sample = archiveFrom("NXCHAT_TEST_ARCHIVE_SAMPLE")
        assumeTrue("没有同时设置 NXCHAT_TEST_ARCHIVE_DIRTY_PACK 与 NXCHAT_TEST_ARCHIVE_SAMPLE，跳过比对", dirty != null && sample != null)

        val repaired = temp.newFile("repaired.zip")
        exportTo(importFile(dirty!!), repaired)

        val sampleSessions = sessionsOf(sample!!)
        val repairedSessions = sessionsOf(repaired)
        var compared = 0
        var mismatch = 0
        for ((id, sampleDto) in sampleSessions) {
            val mine = repairedSessions[id] ?: continue
            compared++
            val expected = sampleCurrentPath(sampleDto)
            val actual = mine.messages.map { "${it.role}@${it.insertedAt}" }
            if (expected != actual) {
                mismatch++
                if (mismatch <= 3) {
                    println("[脏包] 差异会话 $id:\n  标准=$expected\n  修复=$actual")
                }
            }
        }
        assertTrue("应当有可比较的共有会话", compared > 0)
        assertEquals("逐会话零差异", 0, mismatch)
        println("[脏包] 与标准包比对：共有会话=$compared 不一致=$mismatch")
    }

    /** 标准包的「当前路径」：从 `current_message_id` 顺着 `parent_id` 回到根，再反转。 */
    private fun sampleCurrentPath(dto: SessionFileDto): List<String> {
        val byId = dto.messages.associateBy { it.id }
        val path = ArrayList<ChatMessageDto>()
        var cursor: ChatMessageDto? = byId[dto.currentMessageId]
        while (cursor != null) {
            path += cursor
            cursor = cursor.parentId?.let { byId[it] }
        }
        path.reverse()
        return path.map { "${it.role}@${it.insertedAt}" }
    }
}
