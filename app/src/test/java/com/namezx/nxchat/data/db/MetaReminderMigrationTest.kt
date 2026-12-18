package com.namezx.nxchat.data.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * 测什么：schema 7 → 8 的**真实迁移**（[MetaReminderMigration.STATEMENTS]），
 * 以及迁移之后「回答的快照写进 metaReminder、正文流式更新不会把它擦掉」这条往返。
 *
 * 为什么用 JDBC 跑而不是 Room：Room 的 `Migration.migrate` 要 `android.database`，
 * JVM 单测里没有 Robolectric 跑不起来（`ChatRepositoryRoomTest` 里记着同一个理由）。
 * 这里换成 SQLite 官方 JDBC 驱动，把 `ChatDb` 里那批 SQL 字符串**原样**执行一遍；
 * 流式更新用的是 DAO 那条 UPDATE 的同一个常量（[MessageContentUpdate.SQL]）。
 *
 * 没有被这条测试覆盖、只能靠真机升一次库确认的部分：Room 打开库时的 schema 校验
 * （列类型 / 可空性 / 默认值对不上会抛异常；`@Query` 里的列名写错则编译期就失败）。
 *
 * 三道关卡：
 *  1. 迁移只加列：行数不变、旧列逐列逐字不变、新列全是 NULL（老行没有快照，该轮不发 reminder）；
 *  2. 新列的结构：类型 TEXT、可空、无默认值——与 `MessageEntity.metaReminder: String?` 在 Room 里
 *     生成的一致，否则真机打开库会被 schema 校验拒掉；
 *  3. 往返：快照写进新列能原样读回（含空地点槽位的逗号串）；流式更新只改正文/思考等列，不碰快照。
 */
class MetaReminderMigrationTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ---------- v7 的库结构（Room 为 version 7 生成的 DDL：v6 的 23 列 + thinkingParts） ----------

    private val v7SessionsDdl = """
        CREATE TABLE IF NOT EXISTS `sessions` (`id` TEXT NOT NULL, `title` TEXT NOT NULL,
            `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `pinned` INTEGER NOT NULL,
            `source` TEXT NOT NULL, PRIMARY KEY(`id`))
    """.trimIndent()

    private val v7MessagesDdl = """
        CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `sessionId` TEXT NOT NULL,
            `role` TEXT NOT NULL, `text` TEXT NOT NULL, `thinking` TEXT NOT NULL,
            `thinkingSeconds` INTEGER, `createdAt` INTEGER NOT NULL, `error` TEXT, `refsJson` TEXT,
            `searchJson` TEXT, `inputTokens` INTEGER, `outputTokens` INTEGER,
            `cacheCreationTokens` INTEGER, `cacheReadTokens` INTEGER, `status` TEXT NOT NULL,
            `stopReason` TEXT, `thinkingEnabled` INTEGER NOT NULL, `searchEnabled` INTEGER NOT NULL,
            `ordinal` INTEGER NOT NULL, `archiveId` INTEGER, `archiveParentId` INTEGER,
            `parentId` TEXT, `selectedChildId` TEXT, `thinkingParts` TEXT, PRIMARY KEY(`id`))
    """.trimIndent()

    /** v7 里 messages 的全部列（顺序与 [MessageEntity] 声明一致：metaReminder 还没加）。 */
    private val v7Columns = listOf(
        "id", "sessionId", "role", "text", "thinking", "thinkingSeconds", "createdAt", "error",
        "refsJson", "searchJson", "inputTokens", "outputTokens", "cacheCreationTokens",
        "cacheReadTokens", "status", "stopReason", "thinkingEnabled", "searchEnabled", "ordinal",
        "archiveId", "archiveParentId", "parentId", "selectedChildId", "thinkingParts",
    )

    private fun openV7(path: File): Connection {
        Class.forName("org.sqlite.JDBC")
        val connection = DriverManager.getConnection("jdbc:sqlite:${path.absolutePath}")
        connection.createStatement().use { statement ->
            statement.executeUpdate(v7SessionsDdl)
            statement.executeUpdate(v7MessagesDdl)
            statement.executeUpdate("CREATE INDEX IF NOT EXISTS `index_messages_sessionId` ON `messages` (`sessionId`)")
            statement.executeUpdate(
                "CREATE INDEX IF NOT EXISTS `index_messages_sessionId_ordinal` ON `messages` (`sessionId`, `ordinal`)",
            )
            statement.executeUpdate(
                "CREATE INDEX IF NOT EXISTS `index_messages_sessionId_parentId` " +
                    "ON `messages` (`sessionId`, `parentId`)",
            )
        }
        return connection
    }

    private fun insertMessages(connection: Connection, messages: List<MessageEntity>) {
        connection.autoCommit = false
        connection.prepareStatement(
            "INSERT INTO messages (${v7Columns.joinToString(",")}) " +
                "VALUES (${v7Columns.joinToString(",") { "?" }})",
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
                    message.thinkingParts,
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

    private fun applyMigration(connection: Connection) {
        connection.createStatement().use { statement ->
            MetaReminderMigration.STATEMENTS.forEach { statement.executeUpdate(it) }
        }
    }

    /** 整行读成「列名 → 字符串」，比对前后是否逐列一致（NULL 读成 null）。 */
    private fun readRows(connection: Connection): List<Map<String, String?>> {
        val rows = ArrayList<Map<String, String?>>()
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT * FROM messages ORDER BY ${MessageOrder.ASC}").use { cursor ->
                val meta = cursor.metaData
                while (cursor.next()) {
                    val row = LinkedHashMap<String, String?>()
                    for (index in 1..meta.columnCount) row[meta.getColumnName(index)] = cursor.getString(index)
                    rows += row
                }
            }
        }
        return rows
    }

    private fun readColumn(connection: Connection, id: String, column: String): String? {
        connection.prepareStatement("SELECT $column FROM messages WHERE id = ?").use { statement ->
            statement.setString(1, id)
            statement.executeQuery().use { cursor ->
                return if (cursor.next()) cursor.getString(1) else null
            }
        }
    }

    private fun insertSession(connection: Connection) {
        connection.prepareStatement(
            "INSERT INTO sessions (id, title, createdAt, updatedAt, pinned, source) VALUES (?,?,?,?,?,?)",
        ).use { statement ->
            statement.setString(1, sessionId)
            statement.setString(2, "快照测试会话")
            statement.setLong(3, 1_000L)
            statement.setLong(4, 2_000L)
            statement.setInt(5, 0)
            statement.setString(6, SessionSource.LOCAL)
            statement.executeUpdate()
        }
    }

    private val sessionId = "session-1"

    private fun v7Rows(): List<MessageEntity> = listOf(
        MessageEntity(
            id = "m1",
            sessionId = sessionId,
            role = "user",
            text = "今天几号",
            createdAt = 1_000L,
            status = MessageStatus.FINISHED,
            ordinal = 0L,
        ),
        // 老回答：有思考分段边界，但没有元信息快照（升级前写下的就是这种）
        MessageEntity(
            id = "m2",
            sessionId = sessionId,
            role = "assistant",
            text = "今天是 12 月 10 日",
            thinking = "先看日期",
            thinkingSeconds = 1,
            createdAt = 1_001L,
            status = MessageStatus.FINISHED,
            ordinal = 1L,
            parentId = "m1",
            thinkingParts = encodeThinkingParts("先看日期", listOf("先看日期"), listOf(0)),
        ),
        // 失败回答：同样没有快照
        MessageEntity(
            id = "m3",
            sessionId = sessionId,
            role = "assistant",
            text = "",
            createdAt = 1_002L,
            status = MessageStatus.FAILED,
            ordinal = 2L,
            parentId = "m1",
        ),
    )

    // ---------- 关卡 1 + 2：迁移只加列 ----------

    @Test
    fun `迁移7到8只加一列 旧数据一个字节都不动`() {
        val connection = openV7(temp.newFile("v7.db"))
        try {
            insertSession(connection)
            insertMessages(connection, v7Rows())
            val before = readRows(connection)

            applyMigration(connection)

            val after = readRows(connection)
            assertEquals("消息条数必须完全一致", before.size, after.size)
            before.zip(after).forEach { (oldRow, newRow) ->
                // 新列之外逐列相同：迁移不许碰正文、思考、状态、时间、树指针、分段边界里的任何一个
                assertEquals("迁移改动了旧列（${oldRow["id"]}）", oldRow, newRow.filterKeys { it != "metaReminder" })
            }
            // 老行没有快照可回填：一律 NULL，该轮不发 reminder
            after.forEach { row ->
                assertNull("老行的 metaReminder 必须是 NULL（${row["id"]}）", row["metaReminder"])
            }

            // 新列的结构必须与 MessageEntity.metaReminder: String? 在 Room 里生成的一致
            var type = ""
            var notNull = -1
            var defaultValue: String? = "不是 null 的哨兵"
            connection.createStatement().use { statement ->
                statement.executeQuery("PRAGMA table_info(messages)").use { cursor ->
                    while (cursor.next()) {
                        if (cursor.getString("name") == "metaReminder") {
                            type = cursor.getString("type")
                            notNull = cursor.getInt("notnull")
                            defaultValue = cursor.getString("dflt_value")
                        }
                    }
                }
            }
            assertEquals("列类型必须是 TEXT", "TEXT", type)
            assertEquals("列必须可空（老行没有快照）", 0, notNull)
            assertNull("不能带默认值，否则与 Room 的建表语句对不上", defaultValue)
            println("[迁移·7→8] 消息 迁移前=${before.size} 迁移后=${after.size} 新列=metaReminder($type, 可空)")
        } finally {
            connection.close()
        }
    }

    @Test
    fun `重复执行迁移会因为列已存在直接报错`() {
        val connection = openV7(temp.newFile("twice.db"))
        try {
            insertSession(connection)
            insertMessages(connection, v7Rows())
            applyMigration(connection)
            val before = readRows(connection)
            var failed = false
            try {
                applyMigration(connection)
            } catch (e: Exception) {
                failed = true
            }
            assertTrue("第二次 ALTER TABLE 必须报错（列已存在）", failed)
            // 报错归报错，数据一个字节都不许变
            assertEquals(before, readRows(connection))
        } finally {
            connection.close()
        }
    }

    // ---------- 关卡 3：快照写入-读出、流式更新不擦快照 ----------

    @Test
    fun `新回答的快照写进 metaReminder 并原样读回 含空地点槽位`() {
        val connection = openV7(temp.newFile("roundtrip.db"))
        try {
            insertSession(connection)
            insertMessages(connection, v7Rows())
            applyMigration(connection)

            val snapshot = "2026-12-11,星期五,,App,中文"
            connection.prepareStatement("UPDATE messages SET metaReminder = ? WHERE id = ?").use { statement ->
                statement.setString(1, snapshot)
                statement.setString(2, "m2")
                assertEquals("UPDATE 必须命中一行", 1, statement.executeUpdate())
            }
            assertEquals(snapshot, readColumn(connection, "m2", "metaReminder"))
            assertEquals("五段逗号串（空地点保留空槽）", 5, readColumn(connection, "m2", "metaReminder")!!.split(",").size)
            assertNull("没写快照的行保持 NULL", readColumn(connection, "m1", "metaReminder"))
            assertNull("失败回答没写快照保持 NULL", readColumn(connection, "m3", "metaReminder"))
            // 旧列一个都没被这步写入碰动
            assertEquals("今天是 12 月 10 日", readColumn(connection, "m2", "text"))
        } finally {
            connection.close()
        }
    }

    @Test
    fun `流式更新正文与思考不会擦掉回答行上的元信息快照`() {
        val connection = openV7(temp.newFile("stream.db"))
        try {
            insertSession(connection)
            insertMessages(connection, v7Rows())
            applyMigration(connection)

            val snapshot = "2026-12-11,星期五,示例市,App,中文"
            connection.prepareStatement("UPDATE messages SET metaReminder = ? WHERE id = ?").use { statement ->
                statement.setString(1, snapshot)
                statement.setString(2, "m2")
                statement.executeUpdate()
            }

            // 用 DAO 的流式落盘语句（[MessageContentUpdate.SQL]）写正文/思考/分段/耗时/错误
            val names = ArrayList<String>()
            val sql = Regex(":([A-Za-z_][A-Za-z0-9_]*)").replace(MessageContentUpdate.SQL) { match ->
                names += match.groupValues[1]
                "?"
            }
            val values = mapOf<String, Any?>(
                "text" to "今天是 12 月 10 日，星期四",
                "thinking" to "先看日期再看星期",
                "thinkingParts" to encodeThinkingParts("先看日期再看星期", listOf("先看日期", "再看星期"), listOf(0, 1)),
                "seconds" to 2,
                "error" to null,
                "id" to "m2",
            )
            connection.prepareStatement(sql).use { statement ->
                names.forEachIndexed { index, name ->
                    val value = values[name]
                    if (value == null) statement.setNull(index + 1, java.sql.Types.NULL)
                    else statement.setObject(index + 1, value)
                }
                assertEquals("UPDATE 必须命中一行", 1, statement.executeUpdate())
            }

            assertEquals("正文确实被流式更新写进去了", "今天是 12 月 10 日，星期四", readColumn(connection, "m2", "text"))
            assertEquals("元信息快照不能被流式更新擦掉", snapshot, readColumn(connection, "m2", "metaReminder"))
            assertEquals("其它行不受影响", null, readColumn(connection, "m1", "metaReminder"))
        } finally {
            connection.close()
        }
    }
}
