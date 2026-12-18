package com.namezx.nxchat.data.db

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.namezx.nxchat.data.MessageTree
import com.namezx.nxchat.data.archive.ArchiveExportResult
import com.namezx.nxchat.data.archive.ArchiveExporter
import com.namezx.nxchat.data.archive.ArchiveImporter
import com.namezx.nxchat.data.archive.ExportSession
import com.namezx.nxchat.data.archive.PlannedArchive
import com.namezx.nxchat.data.archive.SessionFileDto
import com.namezx.nxchat.data.archive.archiveJson
import com.namezx.nxchat.data.archive.parseTimestamp
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.util.zip.ZipFile

/**
 * 测什么：schema 5 → 6 的**真实迁移**（[MessageTreeMigration.STATEMENTS]）会不会丢消息、会不会把顺序串错。
 *
 * 为什么用 JDBC 跑而不是 Room：Room 的 `Migration.migrate` 要 `android.database`，
 * JVM 单测里没有 Robolectric 就跑不起来（`ChatRepositoryRoomTest` 里记着同一个理由）。
 * 这里换成 SQLite 官方 JDBC 驱动，把 `ChatDb` 里那批 SQL 字符串**原样**执行一遍——
 * 验证的是要发布的 SQL 与它作用在样本数据上的结果，不是另外抄一份逻辑。
 * 没有被这条测试覆盖的部分：Room 打开库时的 schema 校验（列类型/索引名对不上会抛异常），
 * 那一条只能靠设备升级一次库来确认。
 *
 * 三道关卡：
 *  1. 手写边界数据（同毫秒、同 ordinal、ordinal 有空洞、跨会话时间交错、导入的原始编号）迁移后条数不变、
 *     链覆盖全部消息；
 *  2. **迁移前后各导一份归档**，逐会话比对消息条数、`current_message_id`、每条消息的正文片段——必须完全一致；
 *  3. 可选导出包导入成 v5 库再迁移，条数不变。
 *     靠环境变量触发，没设就跳过（与 `OfficialSampleSmokeTest` 同一套约定）：
 *
 * ```
 * $env:NXCHAT_TEST_ARCHIVE_SAMPLE = '<导出的 zip 绝对路径>'
 * gradle testDebugUnitTest --tests '*MessageTreeMigrationTest*'
 * ```
 */
class MessageTreeMigrationTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ---------- v5 的库结构（Room 为 version 5 生成的 DDL，逐列照抄：加父指针之前的那 21 列） ----------

    private val v5SessionsDdl = """
        CREATE TABLE IF NOT EXISTS `sessions` (`id` TEXT NOT NULL, `title` TEXT NOT NULL,
            `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `pinned` INTEGER NOT NULL,
            `source` TEXT NOT NULL, PRIMARY KEY(`id`))
    """.trimIndent()

    private val v5MessagesDdl = """
        CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `sessionId` TEXT NOT NULL,
            `role` TEXT NOT NULL, `text` TEXT NOT NULL, `thinking` TEXT NOT NULL,
            `thinkingSeconds` INTEGER, `createdAt` INTEGER NOT NULL, `error` TEXT, `refsJson` TEXT,
            `searchJson` TEXT, `inputTokens` INTEGER, `outputTokens` INTEGER,
            `cacheCreationTokens` INTEGER, `cacheReadTokens` INTEGER, `status` TEXT NOT NULL,
            `stopReason` TEXT, `thinkingEnabled` INTEGER NOT NULL, `searchEnabled` INTEGER NOT NULL,
            `ordinal` INTEGER NOT NULL, `archiveId` INTEGER, `archiveParentId` INTEGER,
            PRIMARY KEY(`id`))
    """.trimIndent()

    /** v5 里 messages 的全部列（顺序与 [MessageEntity] 声明一致）。 */
    private val v5Columns = listOf(
        "id", "sessionId", "role", "text", "thinking", "thinkingSeconds", "createdAt", "error",
        "refsJson", "searchJson", "inputTokens", "outputTokens", "cacheCreationTokens",
        "cacheReadTokens", "status", "stopReason", "thinkingEnabled", "searchEnabled", "ordinal",
        "archiveId", "archiveParentId",
    )

    // ---------- 库操作 ----------

    private fun openV5(path: File): Connection {
        Class.forName("org.sqlite.JDBC")
        val connection = DriverManager.getConnection("jdbc:sqlite:${path.absolutePath}")
        connection.createStatement().use { statement ->
            statement.executeUpdate(v5SessionsDdl)
            statement.executeUpdate(v5MessagesDdl)
            statement.executeUpdate("CREATE INDEX IF NOT EXISTS `index_messages_sessionId` ON `messages` (`sessionId`)")
            statement.executeUpdate(
                "CREATE INDEX IF NOT EXISTS `index_messages_sessionId_ordinal` ON `messages` (`sessionId`, `ordinal`)",
            )
        }
        return connection
    }

    private fun insertSessions(connection: Connection, sessions: List<SessionEntity>) {
        connection.autoCommit = false
        connection.prepareStatement(
            "INSERT INTO sessions (id, title, createdAt, updatedAt, pinned, source) VALUES (?,?,?,?,?,?)",
        ).use { statement ->
            for (session in sessions) {
                statement.setString(1, session.id)
                statement.setString(2, session.title)
                statement.setLong(3, session.createdAt)
                statement.setLong(4, session.updatedAt)
                statement.setInt(5, if (session.pinned) 1 else 0)
                statement.setString(6, session.source)
                statement.addBatch()
            }
            statement.executeBatch()
        }
        connection.commit()
        connection.autoCommit = true
    }

    private fun insertMessages(connection: Connection, messages: List<MessageEntity>) {
        connection.autoCommit = false
        connection.prepareStatement(
            "INSERT INTO messages (${v5Columns.joinToString(",")}) " +
                "VALUES (${v5Columns.joinToString(",") { "?" }})",
        ).use { statement ->
            for (message in messages) {
                val values = listOf<Any?>(
                    message.id, message.sessionId, message.role, message.text, message.thinking,
                    message.thinkingSeconds, message.createdAt, message.error, message.refsJson,
                    message.searchJson, message.inputTokens, message.outputTokens,
                    message.cacheCreationTokens, message.cacheReadTokens, message.status,
                    message.stopReason, if (message.thinkingEnabled) 1 else 0,
                    if (message.searchEnabled) 1 else 0, message.ordinal, message.archiveId,
                    message.archiveParentId,
                )
                values.forEachIndexed { index, value ->
                    // xerial 驱动对 setObject(i, null) 的类型推断不稳，NULL 显式写成 setNull
                    if (value == null) {
                        statement.setNull(index + 1, java.sql.Types.NULL)
                    } else {
                        statement.setObject(index + 1, value)
                    }
                }
                statement.addBatch()
            }
            statement.executeBatch()
        }
        connection.commit()
        connection.autoCommit = true
    }

    /** 按数据库读消息的那把排序键取回（[MessageOrder.ASC]，与 `MessageDao` 同一个字符串）。 */
    private fun readMessages(connection: Connection, withTreeColumns: Boolean): List<MessageEntity> {
        val columns = v5Columns + if (withTreeColumns) listOf("parentId", "selectedChildId") else emptyList()
        val rows = ArrayList<MessageEntity>()
        connection.createStatement().use { statement ->
            statement.executeQuery(
                "SELECT ${columns.joinToString(",")} FROM messages ORDER BY ${MessageOrder.ASC}",
            ).use { cursor ->
                while (cursor.next()) {
                    rows += MessageEntity(
                        id = cursor.getString("id"),
                        sessionId = cursor.getString("sessionId"),
                        role = cursor.getString("role"),
                        text = cursor.getString("text"),
                        thinking = cursor.getString("thinking"),
                        thinkingSeconds = cursor.nullableInt("thinkingSeconds"),
                        createdAt = cursor.getLong("createdAt"),
                        error = cursor.getString("error"),
                        refsJson = cursor.getString("refsJson"),
                        searchJson = cursor.getString("searchJson"),
                        inputTokens = cursor.nullableInt("inputTokens"),
                        outputTokens = cursor.nullableInt("outputTokens"),
                        cacheCreationTokens = cursor.nullableInt("cacheCreationTokens"),
                        cacheReadTokens = cursor.nullableInt("cacheReadTokens"),
                        status = cursor.getString("status"),
                        stopReason = cursor.getString("stopReason"),
                        thinkingEnabled = cursor.getInt("thinkingEnabled") != 0,
                        searchEnabled = cursor.getInt("searchEnabled") != 0,
                        ordinal = cursor.getLong("ordinal"),
                        archiveId = cursor.nullableLong("archiveId"),
                        archiveParentId = cursor.nullableLong("archiveParentId"),
                        parentId = if (withTreeColumns) cursor.getString("parentId") else null,
                        selectedChildId = if (withTreeColumns) cursor.getString("selectedChildId") else null,
                    )
                }
            }
        }
        return rows
    }

    private fun readSessions(connection: Connection): List<SessionEntity> {
        val rows = ArrayList<SessionEntity>()
        connection.createStatement().use { statement ->
            statement.executeQuery(
                "SELECT id, title, createdAt, updatedAt, pinned, source FROM sessions ORDER BY id",
            ).use { cursor ->
                while (cursor.next()) {
                    rows += SessionEntity(
                        id = cursor.getString("id"),
                        title = cursor.getString("title"),
                        createdAt = cursor.getLong("createdAt"),
                        updatedAt = cursor.getLong("updatedAt"),
                        pinned = cursor.getInt("pinned") != 0,
                        source = cursor.getString("source"),
                    )
                }
            }
        }
        return rows
    }

    /** 原样执行 5 → 6 的那批语句（`ChatDb.MESSAGE_TREE_MIGRATION_5_6` 里用的就是这一批）。 */
    private fun applyMigration(connection: Connection) {
        connection.createStatement().use { statement ->
            MessageTreeMigration.STATEMENTS.forEach { statement.executeUpdate(it) }
        }
    }

    private fun ResultSet.nullableInt(column: String): Int? = getObject(column)?.let { (it as Number).toInt() }

    private fun ResultSet.nullableLong(column: String): Long? = getObject(column)?.let { (it as Number).toLong() }

    // ---------- 归档 ----------

    private fun exportArchive(
        sessions: List<SessionEntity>,
        messages: List<MessageEntity>,
        file: File,
    ): ArchiveExportResult {
        val bySession = messages.groupBy { it.sessionId }
        val items = sessions.map { session ->
            ExportSession(session, bySession[session.id].orEmpty(), emptyList())
        }
        var result: ArchiveExportResult? = null
        file.outputStream().use { out -> result = ArchiveExporter.write(out, items) }
        return result ?: error("导出没有返回结果")
    }

    /**
     * 从导出的归档里读到「要比对的那几个数」：每会话的 `current_message_id`、消息条数、
     * 以及每条消息的 `role / status / 片段`（正文与思考都在片段里）。
     */
    private data class SessionSnapshot(
        val currentMessageId: Long,
        val messageCount: Int,
        val messages: List<String>,
    )

    private data class ArchiveSnapshot(val messageCount: Int, val sessions: Map<String, SessionSnapshot>)

    private fun snapshot(file: File): ArchiveSnapshot {
        val sessions = sortedMapOf<String, SessionSnapshot>()
        ZipFile(file).use { zip ->
            zip.entries().asSequence()
                .filter { it.name.startsWith("chat_sessions/") && it.name.endsWith(".json") }
                .forEach { entry ->
                    val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    val dto = archiveJson.decodeFromString(SessionFileDto.serializer(), text)
                    sessions[dto.id] = SessionSnapshot(
                        currentMessageId = dto.currentMessageId,
                        messageCount = dto.messages.size,
                        messages = dto.messages.map { message ->
                            "${message.id}|${message.parentId}|${message.role}|${message.status}|${message.fragments}"
                        },
                    )
                }
        }
        return ArchiveSnapshot(sessions.values.sumOf { it.messageCount }, sessions)
    }

    /**
     * 旧导入器落库的形状：每个会话只有当前路径（从根沿 `selectedChildId` 走到末端的那条），
     * 被放弃的分支在导入那一步就已经没了——v5 老库里真实存在的就是这种形状。
     *
     * 现在的导入会保留整棵树，所以这颗「迁移」关卡显式把集合收窄回旧形状；
     * 否则测的就不是「迁移会不会丢数据」，而是「两种导入策略的产物一样不一样」。
     */
    private fun legacyShapedMessages(planned: PlannedArchive): List<MessageEntity> {
        val result = ArrayList<MessageEntity>(planned.messages.size)
        for ((_, messages) in planned.messages.groupBy { it.sessionId }) {
            val byId = messages.associateBy { it.id }
            val roots = messages.filter { it.parentId == null }
            if (roots.isEmpty()) continue
            var current = roots.singleOrNull()
                ?: roots.firstOrNull { it.selectedChildId != null }
                ?: roots.first()
            val visited = HashSet<String>()
            while (visited.add(current.id)) {
                result += current
                current = current.selectedChildId?.let { byId[it] } ?: break
            }
        }
        return result
    }

    // ---------- 公共断言 ----------

    /**
     * 一条会话的链必须成立：`parentId` 指向前一条、`selectedChildId` 指向后一条、末条为 null。
     * 这等价于「从根沿选中子节点走一遍，正好覆盖这条会话原本的全部消息」。
     */
    private fun assertChain(rows: List<MessageEntity>) {
        rows.forEachIndexed { index, row ->
            assertEquals(
                "第 ${index + 1} 条的父节点应当是上一条（${row.sessionId} / ${row.id}）",
                if (index == 0) null else rows[index - 1].id,
                row.parentId,
            )
            assertEquals(
                "第 ${index + 1} 条选中的子节点应当是下一条（${row.sessionId} / ${row.id}）",
                rows.getOrNull(index + 1)?.id,
                row.selectedChildId,
            )
        }
        // 顺着选中子节点走一遍：必须一条不少、一条不重
        val tree = MessageTree(rows, rootMessageId = rows.firstOrNull()?.id)
        assertEquals("从根走出来的路径必须覆盖全部消息", rows.map { it.id }, tree.visiblePath().map { it.id })
    }

    /** 迁移不该动这 21 列里的任何一个值：除了新加的两列，整行必须与迁移前一模一样。 */
    private fun assertRowsUntouched(before: List<MessageEntity>, after: List<MessageEntity>) {
        assertEquals("消息条数必须完全一致", before.size, after.size)
        before.zip(after).forEach { (old, new) ->
            assertEquals(old.id, new.id)
            assertEquals(
                "内容与状态不许被迁移改动（${old.id}）",
                old,
                new.copy(parentId = null, selectedChildId = null),
            )
        }
    }

    // ---------- 关卡 1 + 2：手写边界数据 ----------

    private val sessionA = "session-a"
    private val sessionB = "session-b"
    private val sessionC = "session-c"

    /** 特意构造的边界数据：同毫秒、同 ordinal、ordinal 有空洞、两会话时间交错。 */
    private fun edgeCaseMessages(): List<MessageEntity> {
        fun row(
            id: String,
            sessionId: String,
            role: String,
            createdAt: Long,
            ordinal: Long,
            text: String,
            archiveId: Long? = null,
        ) = MessageEntity(
            id = id,
            sessionId = sessionId,
            role = role,
            text = text,
            createdAt = createdAt,
            ordinal = ordinal,
            status = MessageStatus.FINISHED,
            inputTokens = 0,
            outputTokens = 3,
            archiveId = archiveId,
            archiveParentId = archiveId?.minus(1),
        )
        return listOf(
            // a1..a4：a2 与 a3 的 createdAt 与 ordinal 完全相同，只能靠 id 定序
            row("a1", sessionA, "user", 1_000L, 0L, "问题一", archiveId = 1),
            row("a2", sessionA, "assistant", 1_000L, 1L, "回答一", archiveId = 2),
            row("a3", sessionA, "assistant", 1_000L, 1L, "回答一的重发", archiveId = 3),
            // ordinal 有空洞（1 → 4：官方的消息编号在放弃分支后不连续）。ordinal 从 0 重新开始那种
            // 「一个会话里出现重复 ordinal」的脏数据不在这里造：重复 ordinal 本身没有正确答案，
            // 兜底顺序（时间再 id）由 `ImportOrderTest` 单独钉住。
            row("a4", sessionA, "user", 2_000L, 4L, "ordinal 有空洞（1 → 4）", archiveId = 4),
            // b1..b3：时间戳与 A 交错，用来证明父指针不会跨会话
            row("b1", sessionB, "user", 1_500L, 0L, "B 的问题"),
            row("b2", sessionB, "assistant", 1_500L, 5L, "B 的回答（ordinal 有空洞）"),
            row("b3", sessionB, "user", 1_500L, 9L, "B 的第二个问题"),
            // C：只有一条消息
            row("c1", sessionC, "user", 3_000L, 0L, "孤立的一条"),
        )
    }

    private fun edgeCaseSessions(): List<SessionEntity> = listOf(
        SessionEntity(sessionA, "边界会话 A", 1_000L, 2_000L),
        SessionEntity(sessionB, "边界会话 B", 1_500L, 1_500L),
        SessionEntity(sessionC, "只有一条消息", 3_000L, 3_000L),
    )

    @Test
    fun 迁移前后归档完全一致_边界数据() {
        val dbFile = temp.newFile("synthetic.db")
        val connection = openV5(dbFile)
        try {
            insertSessions(connection, edgeCaseSessions())
            insertMessages(connection, edgeCaseMessages())

            val beforeRows = readMessages(connection, withTreeColumns = false)
            val beforeArchive = temp.newFile("before.zip")
            val beforeResult = exportArchive(edgeCaseSessions(), beforeRows, beforeArchive)
            val beforeSnapshot = snapshot(beforeArchive)

            applyMigration(connection)

            val afterRows = readMessages(connection, withTreeColumns = true)
            val afterArchive = temp.newFile("after.zip")
            val afterResult = exportArchive(edgeCaseSessions(), afterRows, afterArchive)
            val afterSnapshot = snapshot(afterArchive)

            // ① 条数不变
            assertEquals(8, beforeRows.size)
            assertRowsUntouched(beforeRows, afterRows)
            assertEquals(beforeRows.size, beforeResult.messageCount)
            assertEquals(afterRows.size, afterResult.messageCount)

            // ② 两个归档完全一致：每会话 current_message_id、消息条数、每条消息的正文片段
            assertEquals(beforeSnapshot, afterSnapshot)
            assertEquals(8, beforeSnapshot.messageCount)
            assertEquals(4L, beforeSnapshot.sessions.getValue(sessionA).currentMessageId)
            assertEquals(3L, beforeSnapshot.sessions.getValue(sessionB).currentMessageId)
            assertEquals(1L, beforeSnapshot.sessions.getValue(sessionC).currentMessageId)
            println(
                "[迁移·边界数据] 会话=${beforeSnapshot.sessions.size} " +
                    "消息 迁移前=${beforeRows.size} 迁移后=${afterRows.size} " +
                    "current_message_id 合计=${beforeSnapshot.sessions.values.sumOf { it.currentMessageId }} " +
                    "归档字节=${beforeResult.byteCount}/${afterResult.byteCount}",
            )

            // ③ 链成立：一个会话一条链，覆盖它的全部消息，且不跨会话
            afterRows.groupBy { it.sessionId }.forEach { (sessionId, rows) ->
                assertEquals(
                    "会话 $sessionId 的消息被串成了多条链",
                    1,
                    rows.count { it.parentId == null },
                )
                assertChain(rows)
            }
            assertEquals(listOf("a1", "a2", "a3", "a4"), afterRows.filter { it.sessionId == sessionA }.map { it.id })
            assertEquals(listOf("b1", "b2", "b3"), afterRows.filter { it.sessionId == sessionB }.map { it.id })

            // ④ 新加的索引必须真的建出来了
            val indices = ArrayList<String>()
            connection.createStatement().use { statement ->
                statement.executeQuery("PRAGMA index_list(messages)").use { cursor ->
                    while (cursor.next()) indices += cursor.getString("name")
                }
            }
            assertTrue(
                "缺 (sessionId, parentId) 索引会让取兄弟版本变成全表扫：$indices",
                indices.contains("index_messages_sessionId_parentId"),
            )
        } finally {
            connection.close()
        }
    }

    /** 迁移必须可以重复执行在已经迁移过的库上吗？不能——但重复执行也不该把链改坏（幂等性提醒）。 */
    @Test
    fun 迁移语句再跑一遍不会改坏已有的链() {
        val dbFile = temp.newFile("idempotent.db")
        val connection = openV5(dbFile)
        try {
            insertSessions(connection, edgeCaseSessions())
            insertMessages(connection, edgeCaseMessages())
            applyMigration(connection)
            val once = readMessages(connection, withTreeColumns = true)

            // 只重跑回填语句（Room 不会这么做，但手工修库时容易发生）
            connection.createStatement().use { statement ->
                statement.executeUpdate(MessageTreeMigration.BACKFILL_PARENT_ID)
                statement.executeUpdate(MessageTreeMigration.BACKFILL_SELECTED_CHILD_ID)
            }
            val twice = readMessages(connection, withTreeColumns = true)

            assertEquals(once, twice)
            // 读回来的是跨会话的全局顺序，链的断言要按会话切开
            twice.groupBy { it.sessionId }.forEach { (_, rows) -> assertChain(rows) }
        } finally {
            connection.close()
        }
    }

    // ---------- 关卡 3：可选导出包 ----------

    private fun optionalArchive(): File? {
        val path = System.getenv("NXCHAT_TEST_ARCHIVE_SAMPLE").orEmpty()
        if (path.isEmpty()) return null
        val file = File(path)
        return if (file.isFile) file else null
    }

    /**
     * 可选导出包走**本机现在的导入路径**（`ArchiveImporter`）进 v5 库，再跑迁移。
     *
     * 现在的导入把**整棵树**都留下（含被放弃分支上的消息）。但这个关卡模拟的是 **v5 老库**——
     * 那时的导入只留当前分支，所以这里用 [legacyShapedMessages] 把集合收窄回老形状，再验证迁移一条不丢。
     */
    @Test
    fun 可选导出包_导入后迁移条数与归档不变() {
        val archive = optionalArchive()
        assumeTrue("没有设置 NXCHAT_TEST_ARCHIVE_SAMPLE，跳过可选导出包", archive != null)
        val objectsDir = temp.newFolder("objects")
        val planned = archive!!.inputStream().use { ArchiveImporter.read(it, objectsDir) }
        assertTrue("归档应当含有会话", planned.sessions.isNotEmpty())
        val legacyRows = legacyShapedMessages(planned)
        assertTrue("旧形状（只含当前分支）的条数应为正且不超过整棵树", legacyRows.isNotEmpty() && legacyRows.size <= planned.messages.size)

        val dbFile = temp.newFile("official.db")
        val connection = openV5(dbFile)
        try {
            insertSessions(connection, planned.sessions)
            insertMessages(connection, legacyRows)

            val beforeRows = readMessages(connection, withTreeColumns = false)
            val beforeArchive = temp.newFile("official-before.zip")
            val beforeResult = exportArchive(planned.sessions, beforeRows, beforeArchive)
            val beforeSnapshot = snapshot(beforeArchive)

            assertEquals("导入进库的消息数", legacyRows.size, beforeRows.size)
            assertEquals(legacyRows.size, beforeResult.messageCount)

            applyMigration(connection)

            val afterRows = readMessages(connection, withTreeColumns = true)
            val afterArchive = temp.newFile("official-after.zip")
            val afterResult = exportArchive(planned.sessions, afterRows, afterArchive)
            val afterSnapshot = snapshot(afterArchive)

            // 迁移前后：条数、每会话 current_message_id、每条消息正文全部一致
            assertRowsUntouched(beforeRows, afterRows)
            assertEquals(legacyRows.size, afterResult.messageCount)
            assertEquals(beforeSnapshot, afterSnapshot)
            assertEquals("会话数", planned.sessions.size, afterSnapshot.sessions.size)

            // 每个会话一条链，覆盖它的全部消息
            var chains = 0
            afterRows.groupBy { it.sessionId }.forEach { (sessionId, rows) ->
                assertEquals("会话 $sessionId 被串成了多条链", 1, rows.count { it.parentId == null })
                assertChain(rows)
                chains++
            }
            assertEquals("有消息的会话数", afterSnapshot.sessions.size, chains)
            println(
                "[迁移·可选导出包] 会话=${afterSnapshot.sessions.size} " +
                    "消息 迁移前=${beforeRows.size} 迁移后=${afterRows.size} " +
                    "current_message_id 合计=${beforeSnapshot.sessions.values.sumOf { it.currentMessageId }}" +
                    "/${afterSnapshot.sessions.values.sumOf { it.currentMessageId }} " +
                    "归档字节=${beforeResult.byteCount}/${afterResult.byteCount}",
            )
        } finally {
            connection.close()
        }
    }

    /**
     * 第二道可选关卡：把导出包里的**全部消息**（含被放弃分支上的）直接建成 v5 行，
     * 再跑迁移。这一条与导入策略无关，专门用来回答「全量消息会不会被迁移吃掉」。
     *
     * 行的顺序按归档数组顺序（父先的 DFS 前序）写进 ordinal，`createdAt` 用 `inserted_at`，
     * 与导入器落库的口径一致；迁移之后链应当严格等于 `MessageOrder.ASC`（ordinal 为主）排出来的顺序。
     */
    @Test
    fun 可选导出包_全量迁移后一条不少() {
        val archive = optionalArchive()
        assumeTrue("没有设置 NXCHAT_TEST_ARCHIVE_SAMPLE，跳过可选导出包", archive != null)

        val sessions = ArrayList<SessionEntity>()
        val messages = ArrayList<MessageEntity>()
        ZipFile(archive!!).use { zip ->
            zip.entries().asSequence()
                .filter { it.name.startsWith("chat_sessions/") && it.name.endsWith(".json") }
                .forEach { entry ->
                    val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    val session = archiveJson.parseToJsonElement(text).jsonObject
                    val sessionId = session.getValue("id").jsonPrimitive.content
                    val messageArray: JsonArray = session.getValue("messages").jsonArray
                    sessions += SessionEntity(
                        id = sessionId,
                        title = session.getValue("title").let { if (it is JsonNull) "" else it.jsonPrimitive.content },
                        createdAt = parseTimestamp(session.getValue("inserted_at").jsonPrimitive.content),
                        updatedAt = parseTimestamp(session.getValue("updated_at").jsonPrimitive.content),
                        source = SessionSource.IMPORTED,
                    )
                    messageArray.forEachIndexed { index, element ->
                        val message: JsonObject = element.jsonObject
                        val archiveId = message.getValue("id").jsonPrimitive.content.toLong()
                        val parentId = message.getValue("parent_id")
                        val fragments = message.getValue("fragments").jsonArray
                        val body = fragments.firstOrNull { fragment ->
                            val type = fragment.jsonObject["type"]?.jsonPrimitive?.content
                            type == "REQUEST" || type == "RESPONSE" || type == "TEMPLATE_RESPONSE"
                        }?.jsonObject?.get("content")?.jsonPrimitive?.content.orEmpty()
                        messages += MessageEntity(
                            id = "arc-$sessionId-$archiveId",
                            sessionId = sessionId,
                            role = if (message.getValue("role").jsonPrimitive.content == "USER") "user" else "assistant",
                            text = body,
                            createdAt = parseTimestamp(message.getValue("inserted_at").jsonPrimitive.content),
                            status = MessageStatus.FINISHED,
                            ordinal = index.toLong(),
                            archiveId = archiveId,
                            archiveParentId = if (parentId is JsonNull) {
                                null
                            } else {
                                parentId.jsonPrimitive.content.toLong()
                            },
                        )
                    }
                }
        }

        assertTrue("导出包应当含有会话", sessions.isNotEmpty())
        assertTrue("导出包应当含有消息", messages.isNotEmpty())

        val dbFile = temp.newFile("official-full.db")
        val connection = openV5(dbFile)
        try {
            insertSessions(connection, sessions)
            insertMessages(connection, messages)
            applyMigration(connection)

            val afterRows = readMessages(connection, withTreeColumns = true)
            assertEquals("迁移不许吃掉任何一条消息", messages.size, afterRows.size)

            var sessionsWithMessages = 0
            afterRows.groupBy { it.sessionId }.forEach { (sessionId, rows) ->
                assertEquals("会话 $sessionId 被串成了多条链", 1, rows.count { it.parentId == null })
                assertChain(rows)
                sessionsWithMessages++
            }
            assertEquals("有消息的会话数", sessions.size, sessionsWithMessages)
            // 迁移只按排序键串链，原始归档编号必须原样留着
            assertNotNull(afterRows.first { it.archiveId != null }.archiveId)
            println("[迁移·全量树] 会话=${sessions.size} 消息 迁移前=${messages.size} 迁移后=${afterRows.size} 链数=$sessionsWithMessages")
        } finally {
            connection.close()
        }
    }
}
