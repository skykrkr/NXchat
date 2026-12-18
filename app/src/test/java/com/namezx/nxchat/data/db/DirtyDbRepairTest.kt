package com.namezx.nxchat.data.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet

/**
 * 测什么：**老库一次性修复**（`ChatRepository.repairRoots()` 的那套判断）在脏库样本形状上
 * 能不能把「根是回答」的链修成合法链，且**可重复执行、第二次一行都不改**。
 *
 * 为什么用 JDBC 跑而不是 Room：`ChatRepository` 要真实的 `android.content.Context`，
 * JVM 单测里没有 Robolectric 跑不起来（`ChatRepositoryRoomTest` 里记着同一个理由）。
 * 这里换成 SQLite 官方 JDBC 驱动，把 `MessageTreeMigrationTest` 那套 v6 表结构照抄过来，
 * 走的却是**生产代码里同一个** [RootRepairSession.plan] —— 判断逻辑不是另抄一份。
 *
 * 两道关卡：
 *  1. 手写脏链（`A → U → U → A`）：修完后三不变量成立、条数不变、第二次 0 改写；
 *  2. 可选脏库：整库跑一遍，报出改写了多少行，第二次必须 0 改写。库文件不进仓库，靠环境变量给路径：
 *
 * ```
 * $env:NXCHAT_TEST_DIRTY_DB = '<脏库文件路径>'
 * gradle testDebugUnitTest --tests '*DirtyDbRepairTest*'
 * ```
 */
class DirtyDbRepairTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ---------- v6 表结构（与 Room 为 MessageEntity 生成的列名一致，只多不少） ----------

    private val sessionsDdl = """
        CREATE TABLE IF NOT EXISTS `sessions` (`id` TEXT NOT NULL, `title` TEXT NOT NULL,
            `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `pinned` INTEGER NOT NULL,
            `source` TEXT NOT NULL, PRIMARY KEY(`id`))
    """.trimIndent()

    private val messagesDdl = """
        CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `sessionId` TEXT NOT NULL,
            `role` TEXT NOT NULL, `text` TEXT NOT NULL, `thinking` TEXT NOT NULL,
            `thinkingSeconds` INTEGER, `createdAt` INTEGER NOT NULL, `error` TEXT, `refsJson` TEXT,
            `searchJson` TEXT, `inputTokens` INTEGER, `outputTokens` INTEGER,
            `cacheCreationTokens` INTEGER, `cacheReadTokens` INTEGER, `status` TEXT NOT NULL,
            `stopReason` TEXT, `thinkingEnabled` INTEGER NOT NULL, `searchEnabled` INTEGER NOT NULL,
            `ordinal` INTEGER NOT NULL, `archiveId` INTEGER, `archiveParentId` INTEGER,
            `parentId` TEXT, `selectedChildId` TEXT, PRIMARY KEY(`id`))
    """.trimIndent()

    private val columns = listOf(
        "id", "sessionId", "role", "text", "thinking", "thinkingSeconds", "createdAt", "error",
        "refsJson", "searchJson", "inputTokens", "outputTokens", "cacheCreationTokens",
        "cacheReadTokens", "status", "stopReason", "thinkingEnabled", "searchEnabled", "ordinal",
        "archiveId", "archiveParentId", "parentId", "selectedChildId",
    )

    private fun openDb(path: File): Connection {
        Class.forName("org.sqlite.JDBC")
        val connection = DriverManager.getConnection("jdbc:sqlite:${path.absolutePath}")
        connection.createStatement().use { statement ->
            statement.executeUpdate(sessionsDdl)
            statement.executeUpdate(messagesDdl)
        }
        return connection
    }

    private fun insert(connection: Connection, sessions: List<SessionEntity>, messages: List<MessageEntity>) {
        connection.autoCommit = false
        connection.prepareStatement(
            "INSERT OR REPLACE INTO sessions (id, title, createdAt, updatedAt, pinned, source) VALUES (?,?,?,?,?,?)",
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
        connection.prepareStatement(
            "INSERT OR REPLACE INTO messages (${columns.joinToString(",")}) VALUES (${columns.joinToString(",") { "?" }})",
        ).use { statement ->
            for (message in messages) {
                val values = listOf<Any?>(
                    message.id, message.sessionId, message.role, message.text, message.thinking,
                    message.thinkingSeconds, message.createdAt, message.error, message.refsJson,
                    message.searchJson, message.inputTokens, message.outputTokens,
                    message.cacheCreationTokens, message.cacheReadTokens, message.status,
                    message.stopReason, if (message.thinkingEnabled) 1 else 0,
                    if (message.searchEnabled) 1 else 0, message.ordinal, message.archiveId,
                    message.archiveParentId, message.parentId, message.selectedChildId,
                )
                values.forEachIndexed { index, value ->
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

    /** 按生产读库的那把排序键取回一个会话（[MessageOrder.ASC]），组合成实体。 */
    private fun rowsOf(connection: Connection, sessionId: String): List<MessageEntity> {
        val rows = ArrayList<MessageEntity>()
        connection.prepareStatement(
            "SELECT ${columns.joinToString(",")} FROM messages WHERE sessionId = ? ORDER BY ${MessageOrder.ASC}",
        ).use { statement ->
            statement.setString(1, sessionId)
            statement.executeQuery().use { cursor ->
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
                        parentId = cursor.getString("parentId"),
                        selectedChildId = cursor.getString("selectedChildId"),
                    )
                }
            }
        }
        return rows
    }

    private fun sessionIds(connection: Connection): List<String> {
        val ids = ArrayList<String>()
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT id FROM sessions ORDER BY id").use { cursor ->
                while (cursor.next()) ids += cursor.getString("id")
            }
        }
        return ids
    }

    private fun messageCount(connection: Connection): Int {
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT COUNT(*) FROM messages").use { cursor ->
                cursor.next()
                return cursor.getInt(1)
            }
        }
    }

    /** 「修复一趟」：与 `ChatRepository.repairRoots()` 同一套判断，写库换成 JDBC 的 UPDATE。 */
    private fun repairOnce(connection: Connection): RepairOutcome {
        var repairedSessions = 0
        var abnormalRoots = 0
        var changedRows = 0
        connection.autoCommit = false
        connection.prepareStatement("UPDATE messages SET parentId = ? WHERE id = ?").use { parentUpdate ->
            connection.prepareStatement("UPDATE messages SET selectedChildId = ? WHERE id = ?").use { childUpdate ->
                for (sessionId in sessionIds(connection)) {
                    val rows = rowsOf(connection, sessionId)
                    val planned = RootRepairSession.plan(sessionId, rows) ?: continue
                    for (change in planned.changes) {
                        if (change.parentChanged) {
                            parentUpdate.setString(1, change.parentId)
                            parentUpdate.setString(2, change.messageId)
                            parentUpdate.addBatch()
                        }
                        if (change.selectedChildChanged) {
                            childUpdate.setString(1, change.selectedChildId)
                            childUpdate.setString(2, change.messageId)
                            childUpdate.addBatch()
                        }
                        changedRows++
                    }
                    repairedSessions++
                    abnormalRoots += planned.plan.abnormalRootCount
                }
                parentUpdate.executeBatch()
                childUpdate.executeBatch()
            }
        }
        connection.commit()
        connection.autoCommit = true
        return RepairOutcome(repairedSessions, abnormalRoots, changedRows)
    }

    private class RepairOutcome(
        val repairedSessions: Int,
        val abnormalRoots: Int,
        val changedRows: Int,
    )

    /** 修复后的树必须合法：根是提问、角色交替、顺父指针走得到根且不成环。 */
    private fun assertLegal(connection: Connection, sessionIds: List<String>) {
        var illegal = ArrayList<String>()
        for (sessionId in sessionIds) {
            val rows = rowsOf(connection, sessionId)
            if (rows.size < 2) continue
            val roles = rows.map { if (it.role == "user") MessageTreeRepair.USER else MessageTreeRepair.ASSISTANT }
            val indexById = rows.mapIndexed { index, row -> row.id to index }.toMap()
            val parents = rows.map { row -> row.parentId?.let { indexById[it] } }
            if (!MessageTreeRepair.isLegal(roles, parents)) illegal += sessionId
        }
        assertEquals("修复后不该还有非法树：$illegal", 0, illegal.size)
    }

    private fun ResultSet.nullableInt(column: String): Int? = getObject(column)?.let { (it as Number).toInt() }

    private fun ResultSet.nullableLong(column: String): Long? = getObject(column)?.let { (it as Number).toLong() }

    // ---------- 关卡 1：手写脏链 ----------

    @Test
    fun 手写脏库_根是回答_修复一趟后合法且第二趟零改写() {
        val dbFile = temp.newFile("dirty.db")
        val connection = openDb(dbFile)
        try {
            val sessionId = "s-dirty"
            // 手写脏链：A(.000) → U(.007) → U(下一轮) → A(下一轮回答)
            val dirty = listOf(
                row("a1", sessionId, "assistant", 1_000L, 0L, parentId = null, selectedChildId = "u1"),
                row("u1", sessionId, "user", 1_007L, 1L, parentId = "a1", selectedChildId = "u2"),
                row("u2", sessionId, "user", 2_000L, 2L, parentId = "u1", selectedChildId = "a2"),
                row("a2", sessionId, "assistant", 3_000L, 3L, parentId = "u2"),
            )
            insert(connection, listOf(SessionEntity(sessionId, "脏会话", 1_000L, 3_000L)), dirty)
            val before = messageCount(connection)

            val first = repairOnce(connection)
            assertEquals("修好的会话数", 1, first.repairedSessions)
            assertEquals("异常根 1 个", 1, first.abnormalRoots)
            assertEquals("改写的行数（a1、u1、u2 三条重挂，a2 本来就对）", 3, first.changedRows)
            assertEquals("条数不许变", before, messageCount(connection))
            assertLegal(connection, listOf(sessionId))

            // 根：u1（提问），a1 挂在它下面
            val fixed = rowsOf(connection, sessionId).associateBy { it.id }
            assertEquals(null, fixed.getValue("u1").parentId)
            assertEquals("u1", fixed.getValue("a1").parentId)
            assertEquals("a1", fixed.getValue("u2").parentId)
            assertEquals("u2", fixed.getValue("a2").parentId)
            // 当前路径 = 提问 → 回答 → 下一个提问 → 回答（选中子节点连起来）
            assertEquals("a1", fixed.getValue("u1").selectedChildId)
            assertEquals("u2", fixed.getValue("a1").selectedChildId)
            assertEquals("a2", fixed.getValue("u2").selectedChildId)

            val second = repairOnce(connection)
            assertEquals("第二趟不许再改任何会话", 0, second.repairedSessions)
            assertEquals("第二趟改写行数必须为 0", 0, second.changedRows)
            println("[脏库·手写] 第一趟 会话=${first.repairedSessions} 异常根=${first.abnormalRoots} 改写=${first.changedRows}；第二趟 改写=${second.changedRows}")
        } finally {
            connection.close()
        }
    }

    private fun row(
        id: String,
        sessionId: String,
        role: String,
        createdAt: Long,
        ordinal: Long,
        parentId: String? = null,
        selectedChildId: String? = null,
    ) = MessageEntity(
        id = id,
        sessionId = sessionId,
        role = role,
        text = "$id 的正文",
        createdAt = createdAt,
        status = MessageStatus.FINISHED,
        ordinal = ordinal,
        parentId = parentId,
        selectedChildId = selectedChildId,
    )

    // ---------- 关卡 2：可选脏库 ----------

    @Test
    fun 可选脏库_整库修复一趟_第二趟零改写() {
        val source = System.getenv("NXCHAT_TEST_DIRTY_DB").orEmpty()
        assumeTrue("没有设置 NXCHAT_TEST_DIRTY_DB，跳过可选脏库", source.isNotEmpty() && File(source).isFile())
        // 改的是副本：原文件不动
        val copy = File(temp.root, "dirty-copy.db")
        File(source).copyTo(copy, overwrite = true)
        val connection = openDb(copy)
        try {
            val beforeSessions = sessionIds(connection)
            val beforeMessages = messageCount(connection)
            assertTrue("脏库里应当有消息", beforeMessages > 0)

            val first = repairOnce(connection)
            assertTrue("第一趟必须真的修了东西", first.changedRows > 0)
            assertEquals("消息条数一条不许变", beforeMessages, messageCount(connection))
            assertLegal(connection, beforeSessions)

            val second = repairOnce(connection)
            assertEquals("第二趟不许再改任何会话", 0, second.repairedSessions)
            assertEquals("第二趟改写行数必须为 0（幂等）", 0, second.changedRows)
            assertEquals("第二趟依旧不许动条数", beforeMessages, messageCount(connection))
            println(
                "[脏库·可选] 会话=${beforeSessions.size} 消息=$beforeMessages " +
                    "第一趟 修复会话=${first.repairedSessions} 异常根=${first.abnormalRoots} 改写=${first.changedRows}；" +
                    "第二趟 改写=${second.changedRows}",
            )
        } finally {
            connection.close()
        }
    }
}
