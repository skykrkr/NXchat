package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.namezx.nxchat.data.db.MessageEntity
import java.io.File
import java.util.zip.ZipFile

/**
 * 可选关卡：**大导出包**导入 → 导出 → 再导入，消息树一条不丢、当前消息不换。
 *
 * 用哪份包：环境变量指向的任意标准导出包（含被放弃的分支时检验价值最大）。
 * 它不属于仓库样本，所以靠环境变量触发；没设就跳过（`assumeTrue`）：
 *
 * ```
 * $env:NXCHAT_TEST_ARCHIVE_SAMPLE = '<导出的 zip 绝对路径>'
 * gradle testDebugUnitTest --tests '*ArchiveTreeLargePackTest*'
 * ```
 *
 * 比的是「与编号无关的结构」：导出包的编号与我们的编号必然不同（导出会重新编号），
 * 所以签名 = 每条消息「从根下来第几个孩子」的路径 + 角色；当前消息 = `current_message_id` 那条的路径。
 *
 * 三道断言，任何一道挂了都说明往返里有东西被线性化了：
 *  1. 第一次导入：消息总数 = 归档的全部消息数（含被放弃分支上的）；
 *  2. 导出产物：数组按 id 升序、`parent_id < id`（读取端的不变量）；
 *  3. 再导入：每会话条数、结构签名、当前路径签名与第一遍完全一致。
 */
class ArchiveTreeLargePackTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun optionalArchive(): File? {
        val path = System.getenv("NXCHAT_TEST_ARCHIVE_SAMPLE").orEmpty()
        if (path.isEmpty()) return null
        val file = File(path)
        return if (file.isFile) file else null
    }

    /** 一个会话「与编号无关」的真值。 */
    private data class SessionTruth(
        val messageCount: Int,
        /** 每条消息的「路径:角色」。 */
        val signature: List<String>,
        /** `current_message_id` 那条消息的路径。 */
        val currentPath: String,
        /** 当前路径上的消息数。 */
        val currentPathLength: Int,
        /** 根的数量。 */
        val rootCount: Int,
    )

    private fun truthOf(dto: SessionFileDto): SessionTruth {
        val byId = dto.messages.associateBy { it.id }
        // 兄弟顺序取数组顺序：导出数组是「父先的前序」，导出端同样按前序写，两边同一套口径。
        val children = dto.messages.filter { it.parentId != null }.groupBy { it.parentId }
        fun pathOf(id: Long): String {
            var current = byId.getValue(id)
            val parts = ArrayList<String>()
            while (true) {
                val parentId = current.parentId ?: break
                val siblings = children[parentId].orEmpty()
                parts += siblings.indexOfFirst { it.id == current.id }.toString()
                current = byId.getValue(parentId)
            }
            return parts.reversed().joinToString("/")
        }
        val currentPath = if (dto.messages.isEmpty()) "" else pathOf(dto.currentMessageId)
        // 当前路径上的消息数 = 到根的跳数 + 自己（路径串只记「第几个孩子」，不含叶子自己）
        var depth = 0
        run {
            var current = byId.getValue(dto.currentMessageId)
            while (true) {
                val parentId = current.parentId ?: break
                depth++
                current = byId.getValue(parentId)
            }
        }
        return SessionTruth(
            messageCount = dto.messages.size,
            signature = dto.messages.map { "${pathOf(it.id)}:${it.role}" }.sorted(),
            currentPath = currentPath,
            currentPathLength = if (dto.messages.isEmpty()) 0 else depth + 1,
            rootCount = dto.messages.count { it.parentId == null },
        )
    }

    private fun truthOf(file: File): Map<String, SessionTruth> {
        val result = sortedMapOf<String, SessionTruth>()
        ZipFile(file).use { zip ->
            zip.entries().asSequence()
                .filter { it.name.startsWith("chat_sessions/") && it.name.endsWith(".json") }
                .forEach { entry ->
                    val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    val dto = archiveJson.decodeFromString(SessionFileDto.serializer(), text)
                    result[dto.id] = truthOf(dto)
                }
        }
        return result
    }

    private fun export(planned: PlannedArchive, file: File): ArchiveExportResult {
        val bySession = planned.messages.groupBy { it.sessionId }
        val items = planned.sessions.map { session ->
            ExportSession(
                session = session,
                messages = bySession[session.id].orEmpty().sortedBy { it.ordinal },
                attachments = planned.attachments.filter { it.sessionId == session.id },
            )
        }
        return file.outputStream().use { out -> ArchiveExporter.write(out, items) }
    }

    @Test
    fun 可选导出包_导入导出再导入_树与当前消息完全一致() {
        val archive = optionalArchive()
        assumeTrue("没有设置 NXCHAT_TEST_ARCHIVE_SAMPLE，跳过可选导出包往返", archive != null)

        // ① 归档真值（直接读 DTO：不经导入器，避免「自己验自己」）
        val original = truthOf(archive!!)

        // ② 第一次导入（不落图片：这关只看消息树，写图片会白占磁盘）
        val first = archive.inputStream().use { ArchiveImporter.read(it, null) }
        val originalTotal = original.values.sumOf { it.messageCount }
        val originalOnPath = original.values.sumOf { it.currentPathLength }
        assertEquals("会话数", original.size, first.sessions.size)
        assertEquals("消息总数（整棵树，含被放弃的分支）", originalTotal, first.messages.size)
        println(
            "[保树·可选包] 归档：会话=${original.size} 消息=$originalTotal " +
                "当前路径上=$originalOnPath 被放弃分支上=${originalTotal - originalOnPath} " +
                "多根会话=${original.values.count { it.rootCount > 1 }}",
        )
        // 被放弃分支上的消息必须真的存在：否则「保树」这个说法没有意义
        assertTrue("导出包里应当有被放弃分支上的消息", originalTotal > originalOnPath)

        // ③ 第一次导入的树 vs 归档真值：每会话条数、结构签名、当前消息路径
        val firstBySession = first.messages.groupBy { it.sessionId }
        for ((sessionId, truth) in original) {
            val rows = firstBySession[sessionId].orEmpty()
            assertEquals("会话 $sessionId 消息数", truth.messageCount, rows.size)
            assertEquals("会话 $sessionId 结构签名", truth.signature, rowSignature(rows))
            assertEquals("会话 $sessionId 当前消息", truth.currentPath, currentPathOf(rows))
        }

        // ④ 导出
        val out = temp.newFile("roundtrip-out.zip")
        val result = export(first, out)
        assertEquals("导出消息数", first.messages.size, result.messageCount)
        assertEquals("导出会话数", first.sessions.size, result.sessionCount)

        // ⑤ 导出产物必须满足读取端不变量：数组按 id 升序、parent_id < id
        var outOfOrder = 0
        var parentTooBig = 0
        val exported = truthOf(out)
        ZipFile(out).use { zip ->
            zip.entries().asSequence()
                .filter { it.name.startsWith("chat_sessions/") && it.name.endsWith(".json") }
                .forEach { entry ->
                    val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    val dto = archiveJson.decodeFromString(SessionFileDto.serializer(), text)
                    val ids = dto.messages.map { it.id }
                    if (ids != ids.sorted()) outOfOrder++
                    dto.messages.forEach { message ->
                        val parentId = message.parentId
                        if (parentId != null && parentId >= message.id) parentTooBig++
                    }
                }
        }
        assertEquals("数组必须按 id 升序的会话数", 0, outOfOrder)
        assertEquals("parent_id 必须小于 id 的条数", 0, parentTooBig)

        // ⑥ 导出包 vs 原包：条数、结构、当前消息全部一致
        assertEquals("会话集合", original.keys, exported.keys)
        for ((sessionId, truth) in original) {
            val after = exported.getValue(sessionId)
            assertEquals("会话 $sessionId 导出条数", truth.messageCount, after.messageCount)
            assertEquals("会话 $sessionId 导出后的结构签名", truth.signature, after.signature)
            assertEquals(
                "会话 $sessionId 导出后的 current_message_id 换了地方",
                truth.currentPath,
                after.currentPath,
            )
        }

        // ⑦ 再导入一次：条数与树必须仍然一致
        val second = out.inputStream().use { ArchiveImporter.read(it, null) }
        assertEquals("再导入的消息总数", first.messages.size, second.messages.size)
        val secondBySession = second.messages.groupBy { it.sessionId }
        for ((sessionId, truth) in original) {
            val rows = secondBySession[sessionId].orEmpty()
            assertEquals("会话 $sessionId 再导入后的条数", truth.messageCount, rows.size)
            assertEquals("会话 $sessionId 再导入后的结构签名", truth.signature, rowSignature(rows))
            assertEquals("会话 $sessionId 再导入后的当前消息", truth.currentPath, currentPathOf(rows))
        }

        println(
            "[保树·可选包] 往返：会话=${result.sessionCount} 消息=${result.messageCount} " +
                "条数一致=${result.messageCount == first.messages.size} " +
                "结构签名一致=${exported.keys.all { original.getValue(it).signature == exported.getValue(it).signature }} " +
                "当前消息一致=${exported.keys.all { original.getValue(it).currentPath == exported.getValue(it).currentPath }} " +
                "产物字节=${result.byteCount}",
        )
    }

    // ---------- 与编号无关的签名（对比本地行） ----------

    /** 本地行：每条消息「从根下来第几个孩子」的路径 + 角色。兄弟顺序按 ordinal（权威顺序）。 */
    private fun rowSignature(messages: List<MessageEntity>): List<String> {
        val ordered = messages.sortedBy { it.ordinal }
        val byId = ordered.associateBy { it.id }
        val children = ordered.filter { it.parentId != null }.groupBy { it.parentId }
        fun pathOf(id: String): String {
            var current = byId.getValue(id)
            val parts = ArrayList<String>()
            while (true) {
                val parentId = current.parentId ?: break
                val siblings = children[parentId].orEmpty()
                parts += siblings.indexOfFirst { it.id == current.id }.toString()
                current = byId.getValue(parentId)
            }
            return parts.reversed().joinToString("/")
        }
        return ordered.map { "${pathOf(it.id)}:${if (it.role == "user") "USER" else "ASSISTANT"}" }.sorted()
    }

    /** 本地行的当前路径（根沿 `selectedChildId` 到末端）的路径签名。 */
    private fun currentPathOf(messages: List<MessageEntity>): String {
        if (messages.isEmpty()) return ""
        val ordered = messages.sortedBy { it.ordinal }
        val byId = ordered.associateBy { it.id }
        val children = ordered.filter { it.parentId != null }.groupBy { it.parentId }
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
        // 末端 → 根 → 反过来，与 DTO 侧的路径算法同一套口算方式
        val parts = ArrayList<String>()
        var node = byId.getValue(current.id)
        while (true) {
            val parentId = node.parentId ?: break
            val siblings = children[parentId].orEmpty()
            parts += siblings.indexOfFirst { it.id == node.id }.toString()
            node = byId.getValue(parentId)
        }
        return parts.reversed().joinToString("/")
    }
}
