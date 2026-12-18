package com.namezx.nxchat.data.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.namezx.nxchat.ui.chat.thinkSegments
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * 测什么：schema 6 → 7 的**真实迁移**（[ThinkingPartsMigration.STATEMENTS]），
 * 以及迁移之后「分段边界写进库、再从库读回来」这条往返。
 *
 * 为什么用 JDBC 跑而不是 Room：Room 的 `Migration.migrate` 要 `android.database`，
 * JVM 单测里没有 Robolectric 就跑不起来（`ChatRepositoryRoomTest` 里记着同一个理由）。
 * 这里换成 SQLite 官方 JDBC 驱动，把 `ChatDb` 里那批 SQL 字符串**原样**执行一遍；
 * 写回库用的是 DAO 那条 UPDATE 的同一个常量（[MessageContentUpdate.SQL]），
 * 把 `:名字` 换成 JDBC 的 `?` 并按出现顺序绑定——所以列序写错也会被测出来。
 *
 * 没有被这条测试覆盖、只能靠真机升一次库确认的部分：Room 打开库时的 schema 校验
 * （列类型 / 可空性 / 默认值对不上会抛异常；`@Query` 里的列名写错则编译期就失败）。
 *
 * 三道关卡：
 *  1. 迁移只加列：行数不变、旧列逐列逐字不变、新列全是 NULL（老行没有边界，读取端降级成一段）；
 *  2. 新列的结构：类型 TEXT、可空、无默认值——与 `MessageEntity.thinkingParts: String?` 在 Room 里
 *     生成的一致，否则真机打开库会被 schema 校验拒掉；
 *  3. 往返：用 DAO 那句 UPDATE 写入边界 → 读回 → 解析出原来的三段 → 渲染层画三个点；
 *     没写过边界的老行仍然是「整串一段」。
 */
class ThinkingPartsMigrationTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ---------- v6 的库结构（Room 为 version 6 生成的 DDL：v5 的 21 列 + 消息树两列） ----------

    private val v6SessionsDdl = """
        CREATE TABLE IF NOT EXISTS `sessions` (`id` TEXT NOT NULL, `title` TEXT NOT NULL,
            `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `pinned` INTEGER NOT NULL,
            `source` TEXT NOT NULL, PRIMARY KEY(`id`))
    """.trimIndent()

    private val v6MessagesDdl = """
        CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `sessionId` TEXT NOT NULL,
            `role` TEXT NOT NULL, `text` TEXT NOT NULL, `thinking` TEXT NOT NULL,
            `thinkingSeconds` INTEGER, `createdAt` INTEGER NOT NULL, `error` TEXT, `refsJson` TEXT,
            `searchJson` TEXT, `inputTokens` INTEGER, `outputTokens` INTEGER,
            `cacheCreationTokens` INTEGER, `cacheReadTokens` INTEGER, `status` TEXT NOT NULL,
            `stopReason` TEXT, `thinkingEnabled` INTEGER NOT NULL, `searchEnabled` INTEGER NOT NULL,
            `ordinal` INTEGER NOT NULL, `archiveId` INTEGER, `archiveParentId` INTEGER,
            `parentId` TEXT, `selectedChildId` TEXT, PRIMARY KEY(`id`))
    """.trimIndent()

    /** v6 里 messages 的全部列（顺序与 [MessageEntity] 声明一致：thinkingParts 还没加）。 */
    private val v6Columns = listOf(
        "id", "sessionId", "role", "text", "thinking", "thinkingSeconds", "createdAt", "error",
        "refsJson", "searchJson", "inputTokens", "outputTokens", "cacheCreationTokens",
        "cacheReadTokens", "status", "stopReason", "thinkingEnabled", "searchEnabled", "ordinal",
        "archiveId", "archiveParentId", "parentId", "selectedChildId",
    )

    private fun openV6(path: File): Connection {
        Class.forName("org.sqlite.JDBC")
        val connection = DriverManager.getConnection("jdbc:sqlite:${path.absolutePath}")
        connection.createStatement().use { statement ->
            statement.executeUpdate(v6SessionsDdl)
            statement.executeUpdate(v6MessagesDdl)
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
            "INSERT INTO messages (${v6Columns.joinToString(",")}) " +
                "VALUES (${v6Columns.joinToString(",") { "?" }})",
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

    private fun applyMigration(connection: Connection) {
        connection.createStatement().use { statement ->
            ThinkingPartsMigration.STATEMENTS.forEach { statement.executeUpdate(it) }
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

    // ---------- 数据 ----------

    private val sessionId = "session-1"

    private fun insertSession(connection: Connection) {
        connection.prepareStatement(
            "INSERT INTO sessions (id, title, createdAt, updatedAt, pinned, source) VALUES (?,?,?,?,?,?)",
        ).use { statement ->
            statement.setString(1, sessionId)
            statement.setString(2, "分段测试会话")
            statement.setLong(3, 1_000L)
            statement.setLong(4, 2_000L)
            statement.setInt(5, 0)
            statement.setString(6, SessionSource.LOCAL)
            statement.executeUpdate()
        }
    }

    private fun v6Rows(): List<MessageEntity> = listOf(
        MessageEntity(
            id = "m1",
            sessionId = sessionId,
            role = "user",
            text = "多步思考的问题",
            createdAt = 1_000L,
            status = MessageStatus.FINISHED,
            ordinal = 0L,
        ),
        // 老行：只有整串思考，没有边界（升级前写下的就是这种）
        MessageEntity(
            id = "m2",
            sessionId = sessionId,
            role = "assistant",
            text = "回答",
            thinking = "先查资料再核对最后下结论",
            thinkingSeconds = 4,
            createdAt = 1_001L,
            status = MessageStatus.FINISHED,
            ordinal = 1L,
            parentId = "m1",
        ),
        // 边界数据：思考里带表情符号（UTF-16 代理对），用来确认「按字符长度切」与写入的正文是同一份
        MessageEntity(
            id = "m3",
            sessionId = sessionId,
            role = "assistant",
            text = "",
            thinking = "先想🙂再想",
            thinkingSeconds = 2,
            createdAt = 1_002L,
            status = MessageStatus.STOPPED,
            ordinal = 2L,
            parentId = "m1",
        ),
    )

    // ---------- 关卡 1 + 2：迁移只加列 ----------

    @Test
    fun `迁移6到7只加一列_旧数据一个字节都不动`() {
        val connection = openV6(temp.newFile("v6.db"))
        try {
            insertSession(connection)
            insertMessages(connection, v6Rows())
            val before = readRows(connection)

            applyMigration(connection)

            val after = readRows(connection)
            assertEquals("消息条数必须完全一致", before.size, after.size)
            before.zip(after).forEach { (oldRow, newRow) ->
                // 新列之外逐列相同：迁移不许碰正文、思考、状态、时间、树指针里的任何一个
                assertEquals("迁移改动了旧列（${oldRow["id"]}）", oldRow, newRow.filterKeys { it != "thinkingParts" })
            }
            // 老行没有边界可回填：一律 NULL，读取端降级成「整串一段」，与升级前的画法一致
            after.forEach { row ->
                assertNull("老行的 thinkingParts 必须是 NULL（${row["id"]}）", row["thinkingParts"])
            }

            // 新列的结构必须与 MessageEntity.thinkingParts: String? 在 Room 里生成的一致
            var type = ""
            var notNull = -1
            var defaultValue: String? = "不是 null 的哨兵"
            connection.createStatement().use { statement ->
                statement.executeQuery("PRAGMA table_info(messages)").use { cursor ->
                    while (cursor.next()) {
                        if (cursor.getString("name") == "thinkingParts") {
                            type = cursor.getString("type")
                            notNull = cursor.getInt("notnull")
                            defaultValue = cursor.getString("dflt_value")
                        }
                    }
                }
            }
            assertEquals("列类型必须是 TEXT", "TEXT", type)
            assertEquals("列必须可空（老行没有边界）", 0, notNull)
            assertNull("不能带默认值，否则与 Room 的建表语句对不上", defaultValue)
            println("[迁移·6→7] 消息 迁移前=${before.size} 迁移后=${after.size} 新列=thinkingParts($type, 可空)")
        } finally {
            connection.close()
        }
    }

    /** 迁移必须可重复执行在已经迁移过的库上吗？不能——但重跑会失败得明明白白，而不是悄悄改数据。 */
    @Test
    fun `重复执行迁移会因为列已存在直接报错`() {
        val connection = openV6(temp.newFile("twice.db"))
        try {
            insertSession(connection)
            insertMessages(connection, v6Rows())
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

    // ---------- 关卡 3：写入-读出往返 ----------

    /** 把 DAO 那条 UPDATE 的 `:名字` 换成 JDBC 的 `?`，并给出参数的绑定顺序。 */
    private fun jdbcUpdate(): Pair<String, List<String>> {
        val names = ArrayList<String>()
        val sql = Regex(":([A-Za-z_][A-Za-z0-9_]*)").replace(MessageContentUpdate.SQL) { match ->
            names += match.groupValues[1]
            "?"
        }
        return sql to names
    }

    private fun updateContent(
        connection: Connection,
        id: String,
        values: Map<String, Any?>,
    ) {
        val (sql, names) = jdbcUpdate()
        connection.prepareStatement(sql).use { statement ->
            names.forEachIndexed { index, name ->
                val value = values[name]
                if (value == null) {
                    statement.setNull(index + 1, java.sql.Types.NULL)
                } else {
                    statement.setObject(index + 1, value)
                }
            }
            assertEquals("UPDATE 必须命中一行", 1, statement.executeUpdate())
        }
    }

    @Test
    fun `落盘的边界能从库里读回来并还原成三段`() {
        val connection = openV6(temp.newFile("roundtrip.db"))
        try {
            insertSession(connection)
            insertMessages(connection, v6Rows())
            applyMigration(connection)

            val parts = listOf("先查资料", "再核对", "最后下结论")
            val blocks = listOf(0, 2, 4)
            val whole = parts.joinToString("")
            val stored = encodeThinkingParts(whole, parts, blocks)
            updateContent(
                connection,
                "m2",
                mapOf(
                    "text" to "回答",
                    "thinking" to whole,
                    "thinkingParts" to stored,
                    "seconds" to 4,
                    "error" to null,
                    "id" to "m2",
                ),
            )

            // ① 正文、边界、耗时分别落到了自己的列上（列序错了这里就会对不上）
            assertEquals(whole, readColumn(connection, "m2", "thinking"))
            assertEquals(stored, readColumn(connection, "m2", "thinkingParts"))
            assertEquals("4", readColumn(connection, "m2", "thinkingSeconds"))
            // 其他行一个字都没被这条 UPDATE 碰到
            assertEquals("回答", readColumn(connection, "m2", "text"))
            assertNull(readColumn(connection, "m3", "thinkingParts"))

            // ② 读回来解析 → 渲染层画三个点，段首与流式期间算出来的完全一致
            val back = decodeThinkingParts(readColumn(connection, "m2", "thinkingParts"), whole)
            assertEquals(parts, back?.parts)
            assertEquals(blocks, back?.blocks)
            val segments = thinkSegments(whole, back?.parts, back?.blocks)
            assertEquals(listOf(0, 4, 7), segments.map { it.start })
            assertEquals(parts, segments.map { it.text })
            assertEquals(blocks, segments.map { it.block })

            // ③ 没写过边界的老行（m3）仍然降级成整串一段
            val legacyWhole = readColumn(connection, "m3", "thinking")!!
            val legacy = decodeThinkingParts(readColumn(connection, "m3", "thinkingParts"), legacyWhole)
            assertNull(legacy)
            assertEquals(1, thinkSegments(legacyWhole, legacy?.parts, legacy?.blocks).size)
            println("[往返·6→7] 编码=$stored 段数=${segments.size} 段首=${segments.map { it.start }}")
        } finally {
            connection.close()
        }
    }

    /**
     * 边界与正文不是同一份时，读取端必须降级（而不是切在字中间画出半句话）。
     * 现场怎么来：正文被别的路径改过、或边界是别的版本写的，两列就会对不上。
     */
    @Test
    fun `正文被改过之后旧的边界自动降级成一段`() {
        val connection = openV6(temp.newFile("stale.db"))
        try {
            insertSession(connection)
            insertMessages(connection, v6Rows())
            applyMigration(connection)

            val whole = "先查资料再核对最后下结论"
            updateContent(
                connection,
                "m2",
                mapOf(
                    "text" to "回答",
                    "thinking" to whole,
                    // 边界按「更长的正文」写的：正文后来变短了
                    "thinkingParts" to encodeThinkingParts("$whole 后来又补了一句", listOf("先查资料", "再核对", "最后下结论 后来又补了一句"), listOf(0, 2, 4)),
                    "seconds" to 4,
                    "error" to null,
                    "id" to "m2",
                ),
            )

            val readWhole = readColumn(connection, "m2", "thinking")!!
            val back = decodeThinkingParts(readColumn(connection, "m2", "thinkingParts"), readWhole)
            assertNull("长度对不上就必须降级", back)
            assertEquals(1, thinkSegments(readWhole, back?.parts, back?.blocks).size)
        } finally {
            connection.close()
        }
    }
}
