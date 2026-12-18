package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageOrder
import com.namezx.nxchat.data.db.MessageTreeMigration
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 测什么：**导出包里时间倒挂的会话，导入后必须仍是「提问 → 回答」**。
 *
 * 背景：导出包里可能出现 `inserted_at` 与消息数组顺序相反的情况——每条回答的时间戳比它回答的
 * 那条提问早几毫秒（服务端先给回答打了时间戳）。原来读库的排序键是 `createdAt ASC, ordinal ASC, id ASC`，
 * 于是这些会话导入后，界面上每条回答都排在它回答的提问**前面**。
 *
 * 结论与口径：数组顺序（= 父链顺序，id 升序）才是权威，导入时它被写进 `ordinal`；
 * 所以排序键改为 ordinal 为主（[MessageOrder.ASC]），时间戳只在 ordinal 相同时兜底。
 *
 * 样本：`app/src/test/resources/official-inverted/`，三个**合成的**倒挂会话：
 * 时间戳倒挂关系、消息编号关系、父子关系、`current_message_id`、数组顺序按原结构构造（见该目录 README）：
 *
 * | 会话 | 消息数组 / 当前分支 | 归档 current_message_id | 提问→回答对数 | 时间上倒挂的对数 |
 * |---|---|---|---|---|
 * | `a6a622a6-91b5-5206-b3c4-30d31564e73b` | 2 / 2 | 2 | 1 | 1 |
 * | `b637f0a4-8a8d-527b-bcd1-be68d861e993` | 6 / 4（放弃两条回答分支） | 6 | 2 | 1 |
 * | `669b75ff-52cc-5e79-8055-03fd0be875f8` | 8 / 4（同上） | 8 | 2 | 2 |
 *
 * 为什么用 JDBC SQLite 而不是 Room：Room 的 `@Query` 要跑起来得有 `android.database`，
 * JVM 单测里跑不了（`ChatRepositoryRoomTest` 里记着同一个理由）。这里把 [MessageOrder.ASC]
 * 这**同一个常量**原样塞进 SQL 执行——测的是要发布的那把排序键，不是另外抄一份逻辑的复印件。
 */
class ImportOrderTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ---------- 样本 ----------

    /** 三个合成倒挂会话，以及样本里的 `current_message_id`。 */
    private val invertedSessions = mapOf(
        "a6a622a6-91b5-5206-b3c4-30d31564e73b" to 2L,
        "b637f0a4-8a8d-527b-bcd1-be68d861e993" to 6L,
        "669b75ff-52cc-5e79-8055-03fd0be875f8" to 8L,
    )

    private fun resource(path: String): ByteArray =
        javaClass.getResourceAsStream(path)?.use { it.readBytes() }
            ?: throw IllegalStateException("缺少测试样本：$path")

    /** 按归档格式的条目顺序拼：manifest → 全部会话 JSON → 索引。 */
    private fun sampleArchive(): File {
        val file = temp.newFile("official-inverted.zip")
        file.outputStream().use { raw ->
            ZipOutputStream(raw).use { out ->
                fun put(name: String, content: ByteArray) {
                    out.putNextEntry(ZipEntry(name))
                    out.write(content)
                    out.closeEntry()
                }
                put(MANIFEST_PATH, resource("/official-inverted/manifest.json"))
                invertedSessions.keys.forEach { id ->
                    put(sessionPath(id), resource("/official-inverted/chat_sessions/$id.json"))
                }
                put(INDEX_PATH, resource("/official-inverted/chat_session_index.json"))
            }
        }
        return file
    }

    private fun importSample(): PlannedArchive = ArchiveImporter.read(sampleArchive(), null)

    // ---------- 库：只建 messages 表，够跑排序与回填 ----------

    private val messageDdl = """
        CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `sessionId` TEXT NOT NULL,
            `role` TEXT NOT NULL, `text` TEXT NOT NULL, `thinking` TEXT NOT NULL,
            `thinkingSeconds` INTEGER, `createdAt` INTEGER NOT NULL, `error` TEXT, `refsJson` TEXT,
            `searchJson` TEXT, `inputTokens` INTEGER, `outputTokens` INTEGER,
            `cacheCreationTokens` INTEGER, `cacheReadTokens` INTEGER, `status` TEXT NOT NULL,
            `stopReason` TEXT, `thinkingEnabled` INTEGER NOT NULL, `searchEnabled` INTEGER NOT NULL,
            `ordinal` INTEGER NOT NULL, `archiveId` INTEGER, `archiveParentId` INTEGER,
            `parentId` TEXT, `selectedChildId` TEXT, PRIMARY KEY(`id`))
    """.trimIndent()

    /** v5 的 messages 表：回填测试要在「还没有父子指针」的库上跑真实的迁移语句。 */
    private val messageDdlV5 = messageDdl
        .replace("`parentId` TEXT, `selectedChildId` TEXT, ", "")

    private fun openDatabase(name: String, ddl: String): Connection {
        Class.forName("org.sqlite.JDBC")
        val connection = DriverManager.getConnection("jdbc:sqlite:${temp.newFile(name).absolutePath}")
        connection.createStatement().use { statement ->
            statement.executeUpdate(ddl)
            statement.executeUpdate(
                "CREATE INDEX IF NOT EXISTS `index_messages_sessionId` ON `messages` (`sessionId`)",
            )
            statement.executeUpdate(
                "CREATE INDEX IF NOT EXISTS `index_messages_sessionId_ordinal` ON `messages` (`sessionId`, `ordinal`)",
            )
        }
        return connection
    }

    private fun insertMessages(connection: Connection, messages: List<MessageEntity>) {
        connection.autoCommit = false
        connection.prepareStatement(
            "INSERT INTO messages (id, sessionId, role, text, thinking, createdAt, status, " +
                "thinkingEnabled, searchEnabled, ordinal, archiveId, archiveParentId) " +
                "VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
        ).use { statement ->
            for (message in messages) {
                statement.setString(1, message.id)
                statement.setString(2, message.sessionId)
                statement.setString(3, message.role)
                statement.setString(4, message.text)
                statement.setString(5, message.thinking)
                statement.setLong(6, message.createdAt)
                statement.setString(7, message.status)
                statement.setInt(8, if (message.thinkingEnabled) 1 else 0)
                statement.setInt(9, if (message.searchEnabled) 1 else 0)
                statement.setLong(10, message.ordinal)
                statement.setObject(11, message.archiveId)
                statement.setObject(12, message.archiveParentId)
                statement.addBatch()
            }
            statement.executeBatch()
        }
        connection.commit()
        connection.autoCommit = true
    }

    /** 库里的一行，只取断言要用的那几列。 */
    private data class Row(
        val id: String,
        val role: String,
        val createdAt: Long,
        val ordinal: Long,
        val parentId: String?,
        val selectedChildId: String?,
    )

    /**
     * 按给定排序键取一个会话的消息。
     * 传 [MessageOrder.ASC] 就是发布出去的查询；传 [legacyOrder] 只为证明样本真的会倒挂。
     */
    private fun rowsOf(connection: Connection, sessionId: String, orderBy: String): List<Row> {
        val rows = ArrayList<Row>()
        connection.createStatement().use { statement ->
            statement.executeQuery(
                "SELECT id, role, createdAt, ordinal, parentId, selectedChildId " +
                    "FROM messages WHERE sessionId = '$sessionId' ORDER BY $orderBy",
            ).use { cursor ->
                while (cursor.next()) {
                    rows += Row(
                        id = cursor.getString("id"),
                        role = cursor.getString("role"),
                        createdAt = cursor.getLong("createdAt"),
                        ordinal = cursor.getLong("ordinal"),
                        parentId = cursor.getString("parentId"),
                        selectedChildId = cursor.getString("selectedChildId"),
                    )
                }
            }
        }
        return rows
    }

    /** 改之前的排序键（时间为主）。只用来证明样本确实会倒挂，**不许**再被任何查询使用。 */
    private val legacyOrder = "createdAt ASC, ordinal ASC, id ASC"

    // ---------- 1. 导入后顺序：提问在它的回答之前 ----------

    @Test
    fun 倒挂会话_导入后每条提问都排在它的回答之前() {
        val planned = importSample()
        assertEquals("样本三个会话", 3, planned.sessions.size)
        // 整棵树都导入：2 + 6 + 8 = 16 条（以前只留当前分支，是 10 条）。
        assertEquals("整棵树的条数", 16, planned.messages.size)

        // ① 归档里的 current_message_id 指的就是当前路径的末端（导入不许换当前消息）
        for ((sessionId, currentMessageId) in invertedSessions) {
            val messages = planned.messages.filter { it.sessionId == sessionId }
            val byId = messages.associateBy { it.id }
            val current = messages.single { it.archiveId == currentMessageId }
            // 沿当前路径（根 → 末端）走一遍：末端必须就是 current_message_id 指的那条
            assertEquals(
                "会话 $sessionId 的当前消息被换掉了",
                current.id,
                walkCurrentPath(messages).id,
            )
            assertEquals("当前消息的角色", "assistant", current.role)
            assertTrue("父指针必须建好", current.parentId?.let { byId.containsKey(it) } == true)
        }

        val connection = openDatabase("inverted.db", messageDdl)
        try {
            insertMessages(connection, planned.messages)

            var pairs = 0
            for ((sessionId, currentMessageId) in invertedSessions) {
                val rows = rowsOf(connection, sessionId, MessageOrder.ASC)
                val legacy = rowsOf(connection, sessionId, legacyOrder)

                // ② ordinal 必须是 0..n-1（导入写的是整棵树的前序下标）
                assertEquals(
                    "会话 $sessionId 的 ordinal 应当是 0..${rows.size - 1}",
                    rows.indices.map { it.toLong() },
                    rows.map { it.ordinal },
                )
                // ③ 当前路径上「提问 → 回答」仍然交替：界面上看到的就是这条链
                val path = walkCurrentPath(planned.messages.filter { it.sessionId == sessionId })
                val pathRoles = pathRolesOf(planned.messages, path.id)
                pathRoles.forEachIndexed { index, role ->
                    assertEquals(
                        "会话 $sessionId 当前路径第 ${index + 1} 条角色不对",
                        if (index % 2 == 0) "user" else "assistant",
                        role,
                    )
                }
                assertEquals(
                    "会话 $sessionId 当前路径末端必须是 current_message_id",
                    currentMessageId,
                    path.archiveId,
                )
                // ④ 样本必须真的复现 bug：旧口径（时间为主）下第一条是回答。这条不成立，回归测试就没意义。
                assertTrue(
                    "会话 $sessionId 在旧口径（时间为主）下没有倒挂，样本没复现 bug",
                    legacy.first().role == "assistant",
                )
                pairs += pathRoles.zipWithNext().count { (question, answer) ->
                    question == "user" && answer == "assistant"
                }

                // ⑤ 证据：(归档编号, ordinal, role)，并标出哪些在当前路径上
                val byLocalId = planned.messages.associateBy { it.id }
                val onPath = pathIds(planned.messages, path.id)
                println("[导入顺序] 会话 $sessionId（整棵树 ${rows.size} 条，当前路径 ${pathRoles.size} 条）")
                rows.forEach { row ->
                    println(
                        "   ordinal=${row.ordinal}  归档编号=${byLocalId[row.id]?.archiveId}  " +
                            "role=${row.role.padEnd(9)}  ${if (row.id in onPath) "当前路径" else "被放弃的分支"}",
                    )
                }
                println(
                    "   旧口径（createdAt 为主）的第一条是 " +
                        "${legacy.first().role}：与归档顺序${if (legacy.map { it.id } == rows.map { it.id }) "一致" else "相反"}",
                )
            }

            assertEquals("三个会话当前路径上「提问→回答」相邻对数", 5, pairs)
            println("[导入顺序] 汇总：3 个倒挂样本会话 / 16 条消息全留；当前路径按 ordinal 与父指针排对")
        } finally {
            connection.close()
        }
    }

    /**
     * 当前路径：从根沿 `selectedChildId` 走到 null 的那条。多根时取「唯一被选中过子节点的根」。
     * 与导出端 `current_message_id` 的口径一致，这里用它把「界面看到的那条链」拎出来断言。
     */
    private fun walkCurrentPath(messages: List<MessageEntity>): MessageEntity {
        val byId = messages.associateBy { it.id }
        val roots = messages.filter { it.parentId == null }
        var current = when {
            roots.size == 1 -> roots.first()
            else -> roots.firstOrNull { it.selectedChildId != null } ?: roots.first()
        }
        val visited = HashSet<String>()
        while (visited.add(current.id)) {
            current = current.selectedChildId?.let { byId[it] } ?: break
        }
        return current
    }

    /** 从 [leafId] 沿父指针走到根，返回「根在前」的角色序列。 */
    private fun pathRolesOf(messages: List<MessageEntity>, leafId: String): List<String> {
        val byId = messages.associateBy { it.id }
        var current: MessageEntity? = byId.getValue(leafId)
        val roles = ArrayList<String>()
        while (current != null) {
            roles += current.role
            current = current.parentId?.let { byId[it] }
        }
        return roles.reversed()
    }

    /** 从 [leafId] 沿父指针走到根，返回这条链上的本地 id 集合。 */
    private fun pathIds(messages: List<MessageEntity>, leafId: String): Set<String> {
        val byId = messages.associateBy { it.id }
        var current: MessageEntity? = byId.getValue(leafId)
        val ids = HashSet<String>()
        while (current != null) {
            ids += current.id
            current = current.parentId?.let { byId[it] }
        }
        return ids
    }

    /**
     * 拿任意标准导出包全量再算一遍倒挂会话数（可选，靠环境变量触发）：
     *
     * ```
     * $env:NXCHAT_TEST_ARCHIVE_SAMPLE = '<导出的 zip 绝对路径>'
     * gradlew testDebugUnitTest --tests '*ImportOrderTest*'
     * ```
     */
    @Test
    fun 可选导出包_按ordinal排序后没有倒挂会话() {
        val path = System.getenv("NXCHAT_TEST_ARCHIVE_SAMPLE").orEmpty()
        val file = File(path)
        assumeTrue("没有设置 NXCHAT_TEST_ARCHIVE_SAMPLE，跳过可选导出包", path.isNotEmpty() && file.isFile)
        val planned = ArchiveImporter.read(file, null)
        assertTrue("归档应当含有会话", planned.sessions.isNotEmpty())
        assertTrue("整棵树的消息数应多于会话数", planned.messages.size > planned.sessions.size)

        val bySession = planned.messages.groupBy { it.sessionId }
        val connection = openDatabase("official-order.db", messageDdl)
        try {
            insertMessages(connection, planned.messages)
            var sessions = 0
            var legacyBroken = 0
            var pathMessages = 0
            for (session in planned.sessions) {
                val rows = rowsOf(connection, session.id, MessageOrder.ASC)
                if (rows.isEmpty()) continue
                sessions++
                // 界面显示的当前路径必须仍是「提问 → 回答」交替且以提问开头：
                // 整棵树按 ordinal 平铺之后，兄弟回答会连着排，交替只在当前路径上成立。
                val messages = bySession.getValue(session.id)
                val roles = pathRolesOf(messages, walkCurrentPath(messages).id)
                pathMessages += roles.size
                roles.forEachIndexed { index, role ->
                    assertEquals(
                        "会话 ${session.id} 当前路径第 ${index + 1} 条角色不是交替的提问/回答",
                        if (index % 2 == 0) "user" else "assistant",
                        role,
                    )
                }
                if (rowsOf(connection, session.id, legacyOrder).first().role == "assistant") {
                    legacyBroken++
                }
            }
            // 当前路径上的消息数应为正，且不超过整棵树（含被放弃的分支）
            assertTrue("当前路径上的消息数应为正", pathMessages > 0)
            assertTrue("当前路径消息数不应超过整棵树", pathMessages <= planned.messages.size)
            println(
                "[导入顺序·可选包] 有消息的会话=$sessions 当前路径上=$pathMessages 条 " +
                    "旧口径下首条是回答的会话=$legacyBroken",
            )
            assertTrue("旧口径下应当有会话倒挂，实际 $legacyBroken", legacyBroken > 0)
        } finally {
            connection.close()
        }
    }

    // ---------- 2. 往返：导入 → 导出 → 再导入，条数与 current_message_id 不变 ----------

    @Test
    fun 往返导入导出_条数与current_message_id不变() {
        val planned = importSample()
        val connection = openDatabase("roundtrip.db", messageDdl)
        try {
            insertMessages(connection, planned.messages)

            // 导出顺序 = 数据库按发布口径查出来的顺序（ordinal 为主）；正文等内容用导入结果里的实体
            val byId = planned.messages.associateBy { it.id }
            val items = planned.sessions.sortedBy { it.id }.map { session ->
                val ordered = rowsOf(connection, session.id, MessageOrder.ASC).map { byId.getValue(it.id) }
                ExportSession(session, ordered, emptyList())
            }
            val exported = temp.newFile("roundtrip-out.zip")
            val result = exported.outputStream().use { out -> ArchiveExporter.write(out, items) }
            assertEquals("导出消息数（整棵树）", planned.messages.size, result.messageCount)
            assertEquals("导出会话数", planned.sessions.size, result.sessionCount)

            // 导出包里每会话写出的 current_message_id 必须是当前路径末端（重新编号后的新编号）
            val written = snapshotOfZip(exported)
            for ((sessionId, messages) in planned.messages.groupBy { it.sessionId }) {
                val snapshot = written.getValue(sessionId)
                assertEquals("会话 $sessionId 导出条数", messages.size, snapshot.messageCount)
                assertEquals(
                    "会话 $sessionId 写出的 current_message_id 不在当前路径末端",
                    expectedCurrentRoles(messages, invertedSessions.getValue(sessionId)),
                    snapshot.currentRoles,
                )
            }

            // 再导入一次：条数、当前路径、以及每条的父子关系必须一模一样
            val again = ArchiveImporter.read(exported, null)
            assertEquals("往返后消息总数", planned.messages.size, again.messages.size)
            assertEquals("往返后每会话的树结构", treeSignatureOfPlan(planned), treeSignatureOfPlan(again))

            // 再导入的结果里，ordinal 仍是从 0 开始的连续下标（前序）
            again.messages.groupBy { it.sessionId }.forEach { (sessionId, messages) ->
                val ordered = messages.sortedBy { it.ordinal }
                assertEquals(
                    "会话 $sessionId 往返后 ordinal 应当是 0..n-1",
                    ordered.indices.map { it.toLong() },
                    ordered.map { it.ordinal },
                )
            }
            println(
                "[往返] 会话=${result.sessionCount} 消息=${result.messageCount} " +
                    "current_message_id（导出写出）= " +
                    written.entries.joinToString { "${it.key.take(8)}=${it.value.currentMessageId}" },
            )
        } finally {
            connection.close()
        }
    }

    private data class SessionSnapshot(
        val currentMessageId: Long,
        val messageCount: Int,
        /** 从写出的 `current_message_id` 沿 `parent_id` 走到根的角色序列（根在前）。 */
        val currentRoles: List<String>,
    )

    /** 一个归档 ZIP 里每会话的 `current_message_id / 条数 / 当前路径角色`。 */
    private fun snapshotOfZip(file: File): Map<String, SessionSnapshot> {
        val snapshots = sortedMapOf<String, SessionSnapshot>()
        ZipFile(file).use { zip ->
            zip.entries().asSequence()
                .filter { it.name.startsWith("chat_sessions/") && it.name.endsWith(".json") }
                .forEach { entry ->
                    val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    val dto = archiveJson.decodeFromString(SessionFileDto.serializer(), text)
                    val byId = dto.messages.associateBy { it.id }
                    val roles = ArrayList<String>()
                    var current: ChatMessageDto? = byId[dto.currentMessageId]
                    while (current != null) {
                        roles += current.role
                        current = current.parentId?.let { byId[it] }
                    }
                    snapshots[dto.id] = SessionSnapshot(
                        currentMessageId = dto.currentMessageId,
                        messageCount = dto.messages.size,
                        currentRoles = roles.reversed(),
                    )
                }
        }
        return snapshots
    }

    /** 归档里 `current_message_id` 那条在当前路径上的角色序列（根在前），大小写按归档写法。 */
    private fun expectedCurrentRoles(messages: List<MessageEntity>, archiveCurrentId: Long): List<String> {
        val leaf = messages.single { it.archiveId == archiveCurrentId }
        return pathRolesOf(messages, leaf.id).map { it.uppercase() }
    }

    /**
     * 与编号无关的树结构签名：每条消息「从根下来第几个孩子」的路径 + 角色。
     *
     * 为什么不能用 id 比：导出会重新编号（父必须小于子、数组必须升序），编号必然变；
     * 要比的是「形状」——同一棵树、同样的角色，路径序列就必须完全相同。
     */
    private fun treeSignatureOfPlan(planned: PlannedArchive): Map<String, List<String>> =
        planned.messages.groupBy { it.sessionId }.mapValues { (_, messages) -> treeSignature(messages) }

    private fun treeSignature(messages: List<MessageEntity>): List<String> {
        val byId = messages.associateBy { it.id }
        val children = messages.filter { it.parentId != null && byId.containsKey(it.parentId) }
            .groupBy { it.parentId }
        fun pathOf(id: String): String {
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
        return messages.map { "${pathOf(it.id)}:${it.role}" }.sorted()
    }

    // ---------- 3. 5 → 6 迁移的回填也必须按 ordinal 串链 ----------

    /**
     * 老库里按导出包导入过的会话，`createdAt` 与数组顺序是反的。迁移 5 → 6 要给它们建父子链，
     * 若按时间回填，回答会被串成提问的父节点——升级完这条会话的顺序就整体倒过来。
     * 这里在 v5 表上跑真实的迁移语句，断言链就是 ordinal 顺序。
     */
    @Test
    fun 迁移回填按ordinal串链_倒挂的老数据升级后顺序不倒() {
        val planned = importSample()
        val connection = openDatabase("v5-inverted.db", messageDdlV5)
        try {
            insertMessages(connection, planned.messages)
            connection.createStatement().use { statement ->
                MessageTreeMigration.STATEMENTS.forEach { statement.executeUpdate(it) }
            }

            for (sessionId in invertedSessions.keys) {
                val rows = rowsOf(connection, sessionId, MessageOrder.ASC)
                val expectedIds = rows.map { it.id }
                rows.forEachIndexed { index, row ->
                    assertEquals(
                        "会话 $sessionId 第 ${index + 1} 条的父节点应当是上一条",
                        if (index == 0) null else expectedIds[index - 1],
                        row.parentId,
                    )
                    assertEquals(
                        "会话 $sessionId 第 ${index + 1} 条选中的子节点应当是下一条",
                        expectedIds.getOrNull(index + 1),
                        row.selectedChildId,
                    )
                }
                assertEquals("会话 $sessionId 串链后第一条必须是提问", "user", rows.first().role)
                assertNull("链首的父节点必须为空", rows.first().parentId)
                println(
                    "[迁移回填] 会话 $sessionId 链（归档编号）：" +
                        rows.map { it.id.substringAfterLast('-') }.joinToString(" → "),
                )
            }
        } finally {
            connection.close()
        }
    }

    // ---------- 4. 同会话里 ordinal 重复时（脏数据）兜底顺序稳定 ----------

    /**
     * 同一个会话里出现重复 ordinal，是「导入过两次」「手工改库」这类脏数据才有的情况，
     * 归档本身不会产生（导入写的是当前分支下标，0..n-1 唯一）。
     * 这种情况下没有正确答案，要求只有一个：**顺序确定、可重复**（时间兜底，再 id），别在界面上抖。
     */
    @Test
    fun 同会话ordinal重复时_按时间与id兜底且顺序稳定() {
        val sessionId = "dup-session"
        fun row(id: String, createdAt: Long, ordinal: Long) = MessageEntity(
            id = id,
            sessionId = sessionId,
            role = "user",
            text = id,
            createdAt = createdAt,
            ordinal = ordinal,
        )
        val connection = openDatabase("dup.db", messageDdl)
        try {
            insertMessages(
                connection,
                listOf(row("r3", 3_000L, 0L), row("r1", 1_000L, 0L), row("r2", 2_000L, 0L)),
            )
            val rows = rowsOf(connection, sessionId, MessageOrder.ASC)
            assertEquals(listOf("r1", "r2", "r3"), rows.map { it.id })
            // 同样的查询跑两次，顺序必须一样
            assertEquals(rows, rowsOf(connection, sessionId, MessageOrder.ASC))
            println("[兜底顺序] 同 ordinal 三条 → " + rows.joinToString(", ") { "${it.id}@${it.createdAt}" })
        } finally {
            connection.close()
        }
    }
}
