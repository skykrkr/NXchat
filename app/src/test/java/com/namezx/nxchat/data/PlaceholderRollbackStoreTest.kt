package com.namezx.nxchat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageOrder
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.ui.chat.chatSnapshotOf
import com.namezx.nxchat.ui.chat.messageTreeOf
import com.namezx.nxchat.ui.chat.planBranchRollback
import com.namezx.nxchat.ui.chat.planEdit
import com.namezx.nxchat.ui.chat.planRegenerate
import com.namezx.nxchat.ui.chat.planSend
import java.sql.Connection
import java.sql.DriverManager

/**
 * 测什么：占位期取消后，数据层「回滚本轮 appendBranch」真的把库恢复成取消前的样子
 * （覆盖重新生成 / 修改提问 / 普通发送三个场景以及竞态兜底）。
 *
 * 为什么用 JDBC SQLite 而不是 Room：`ChatRepository` 在构造函数里用 Room 建库，JVM 单测起不了
 * （理由与恢复条件见 `ChatRepositoryRoomTest` 文件头；本仓库没有 Robolectric 依赖）。
 * 这里沿用 `ForkAcceptanceTest` 的做法：同一个 SQLite 引擎、同一套表结构与写读语义，
 * 逐句对应 `ChatRepository.appendBranch` / `rollbackAppendedBranch`：
 *  1. 追加：写新行（ordinal 自动分配、父指针串成链）→ 链内选中 → 父节点改选新首条；
 *  2. 回滚（一个事务）：删本轮新行的附件与消息 → 父节点当前选中的仍是本轮首行时恢复旧选中
 *     → `deleteSessionIfEmpty` 且会话已无消息时删附件与会话；
 *  3. 读回：用生产同一份 `messageTreeOf` / `chatSnapshotOf` 判可见路径与版本。
 * Room DAO 的接线由编译期检查与设备验证兜底。
 */
class PlaceholderRollbackStoreTest {

    private val session = "session-rollback"

    private var clock = 0L

    private fun message(
        id: String,
        role: String,
        text: String = "正文-$id",
        status: String = MessageStatus.FINISHED,
        session: String = this.session,
    ) = MessageEntity(
        id = id,
        sessionId = session,
        role = role,
        text = text,
        createdAt = ++clock,
        ordinal = clock,
        status = status,
    )

    private inner class Store(private val connection: Connection) {

        fun createSession(id: String, title: String = "会话") {
            connection.prepareStatement(
                "INSERT INTO sessions (id, title, createdAt, updatedAt, pinned, source) VALUES (?,?,?,?,0,'local')",
            ).use { statement ->
                statement.setString(1, id)
                statement.setString(2, title)
                statement.setLong(3, ++clock)
                statement.setLong(4, clock)
                statement.executeUpdate()
            }
        }

        /** 下一个顺序号 = max(ordinal)+1，与 `ChatRepository.nextOrdinal` 同一口径。 */
        private fun nextOrdinal(sessionId: String): Long {
            connection.createStatement().use { statement ->
                statement.executeQuery(
                    "SELECT IFNULL(MAX(ordinal), -1) FROM messages WHERE sessionId = ?",
                ).use { cursor ->
                    cursor.next()
                    return cursor.getLong(1) + 1
                }
            }
        }

        /** = `ChatRepository.appendBranch`：新行串成链，父节点改选新首条，会话 touch。 */
        fun appendBranch(parentId: String?, messages: List<MessageEntity>) {
            if (messages.isEmpty()) return
            connection.autoCommit = false
            try {
                val sessionId = messages.first().sessionId
                var previous = parentId
                messages.forEach { raw ->
                    insert(raw.copy(parentId = previous))
                    previous = raw.id
                }
                messages.zipWithNext { parent, child -> updateSelectedChild(parent.id, child.id) }
                if (parentId != null) updateSelectedChild(parentId, messages.first().id)
                touchSession(sessionId)
                connection.commit()
            } finally {
                connection.autoCommit = true
            }
        }

        private fun insert(message: MessageEntity) {
            val ordinal = nextOrdinal(message.sessionId)
            connection.prepareStatement(
                "INSERT OR REPLACE INTO messages (id, sessionId, role, text, thinking, thinkingSeconds, " +
                    "createdAt, status, thinkingEnabled, searchEnabled, ordinal, parentId, selectedChildId) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
            ).use { statement ->
                statement.setString(1, message.id)
                statement.setString(2, message.sessionId)
                statement.setString(3, message.role)
                statement.setString(4, message.text)
                statement.setString(5, message.thinking)
                statement.setObject(6, message.thinkingSeconds)
                statement.setLong(7, message.createdAt)
                statement.setString(8, message.status)
                statement.setInt(9, if (message.thinkingEnabled) 1 else 0)
                statement.setInt(10, if (message.searchEnabled) 1 else 0)
                statement.setLong(11, ordinal)
                statement.setString(12, message.parentId)
                statement.setString(13, message.selectedChildId)
                statement.executeUpdate()
            }
        }

        private fun touchSession(sessionId: String) {
            connection.prepareStatement("UPDATE sessions SET updatedAt = ? WHERE id = ?").use { statement ->
                statement.setLong(1, ++clock)
                statement.setString(2, sessionId)
                statement.executeUpdate()
            }
        }

        fun updateSelectedChild(id: String, childId: String?) {
            connection.prepareStatement("UPDATE messages SET selectedChildId = ? WHERE id = ?").use { statement ->
                statement.setString(1, childId)
                statement.setString(2, id)
                statement.executeUpdate()
            }
        }

        fun addAttachment(id: String, messageId: String) {
            connection.prepareStatement(
                "INSERT INTO attachments (id, sessionId, messageId, fileName, fileSize, isImage, mimeType, insertedAt) " +
                    "VALUES (?,?,?,?,?,0,'image/png',?)",
            ).use { statement ->
                statement.setString(1, id)
                statement.setString(2, session)
                statement.setString(3, messageId)
                statement.setString(4, "$id.png")
                statement.setLong(5, 12L)
                statement.setLong(6, ++clock)
                statement.executeUpdate()
            }
        }

        fun attachmentIds(): List<String> {
            val out = ArrayList<String>()
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT id FROM attachments ORDER BY id").use { cursor ->
                    while (cursor.next()) out += cursor.getString(1)
                }
            }
            return out
        }

        fun sessionExists(id: String): Boolean {
            connection.prepareStatement("SELECT COUNT(*) FROM sessions WHERE id = ?").use { statement ->
                statement.setString(1, id)
                statement.executeQuery().use { cursor ->
                    cursor.next()
                    return cursor.getInt(1) > 0
                }
            }
        }

        fun sessionIds(): List<String> {
            val out = ArrayList<String>()
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT id FROM sessions ORDER BY id").use { cursor ->
                    while (cursor.next()) out += cursor.getString(1)
                }
            }
            return out
        }

        /** = `ChatRepository.rollbackAppendedBranch`：一个事务里删行删附件、条件恢复父选中、必要时删空会话。 */
        fun rollbackBranch(rollback: BranchRollback) {
            if (rollback.newMessageIds.isEmpty() && !rollback.deleteSessionIfEmpty) return
            connection.autoCommit = false
            try {
                rollback.newMessageIds.forEach { id ->
                    connection.prepareStatement("DELETE FROM attachments WHERE messageId = ?").use { statement ->
                        statement.setString(1, id)
                        statement.executeUpdate()
                    }
                    connection.prepareStatement("DELETE FROM messages WHERE id = ?").use { statement ->
                        statement.setString(1, id)
                        statement.executeUpdate()
                    }
                }
                val firstNew = rollback.newMessageIds.firstOrNull()
                if (rollback.parentId != null && firstNew != null) {
                    connection.prepareStatement("SELECT selectedChildId FROM messages WHERE id = ?").use { statement ->
                        statement.setString(1, rollback.parentId)
                        statement.executeQuery().use { cursor ->
                            if (cursor.next()) {
                                val current = cursor.getString(1)
                                if (current == firstNew) {
                                    updateSelectedChild(rollback.parentId, rollback.previousSelectedChildId)
                                }
                            }
                        }
                    }
                }
                if (rollback.deleteSessionIfEmpty && rollback.sessionId.isNotEmpty()) {
                    val count = connection.prepareStatement(
                        "SELECT COUNT(*) FROM messages WHERE sessionId = ?",
                    ).use { statement ->
                        statement.setString(1, rollback.sessionId)
                        statement.executeQuery().use { cursor ->
                            cursor.next()
                            cursor.getInt(1)
                        }
                    }
                    if (count == 0) {
                        connection.prepareStatement("DELETE FROM attachments WHERE sessionId = ?").use { statement ->
                            statement.setString(1, rollback.sessionId)
                            statement.executeUpdate()
                        }
                        connection.prepareStatement("DELETE FROM sessions WHERE id = ?").use { statement ->
                            statement.setString(1, rollback.sessionId)
                            statement.executeUpdate()
                        }
                    }
                }
                connection.commit()
            } finally {
                connection.autoCommit = true
            }
        }

        fun rows(sessionId: String = this@PlaceholderRollbackStoreTest.session): List<MessageEntity> {
            val out = ArrayList<MessageEntity>()
            connection.prepareStatement(
                "SELECT id, role, text, thinking, thinkingSeconds, createdAt, status, ordinal, parentId, selectedChildId " +
                    "FROM messages WHERE sessionId = ? ORDER BY " + MessageOrder.ASC,
            ).use { statement ->
                statement.setString(1, sessionId)
                statement.executeQuery().use { cursor ->
                    while (cursor.next()) {
                        val id = cursor.getString("id")
                        val role = cursor.getString("role")
                        val text = cursor.getString("text")
                        val thinking = cursor.getString("thinking")
                        val seconds = cursor.getInt("thinkingSeconds")
                        val thinkingSeconds = if (cursor.wasNull()) null else seconds
                        val createdAt = cursor.getLong("createdAt")
                        val status = cursor.getString("status")
                        val ordinal = cursor.getLong("ordinal")
                        val parentId = cursor.getString("parentId")
                        val selectedChildId = cursor.getString("selectedChildId")
                        out += MessageEntity(
                            id = id,
                            sessionId = sessionId,
                            role = role,
                            text = text,
                            thinking = thinking,
                            thinkingSeconds = thinkingSeconds,
                            createdAt = createdAt,
                            status = status,
                            ordinal = ordinal,
                            parentId = parentId,
                            selectedChildId = selectedChildId,
                        )
                    }
                }
            }
            return out
        }

        fun row(id: String, sessionId: String = this@PlaceholderRollbackStoreTest.session): MessageEntity =
            rows(sessionId).first { it.id == id }

        fun tree(sessionId: String = this@PlaceholderRollbackStoreTest.session) = messageTreeOf(rows(sessionId))

        fun path(sessionId: String = this@PlaceholderRollbackStoreTest.session): List<String> =
            tree(sessionId).visiblePath().map { it.id }
    }

    private fun withStore(block: (Store) -> Unit) {
        Class.forName("org.sqlite.JDBC")
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(messageDdl)
                statement.executeUpdate(attachmentDdl)
                statement.executeUpdate(sessionDdl)
            }
            block(Store(connection))
        }
    }

    private val messageDdl = """
        CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `sessionId` TEXT NOT NULL,
            `role` TEXT NOT NULL, `text` TEXT NOT NULL, `thinking` TEXT NOT NULL,
            `thinkingSeconds` INTEGER, `createdAt` INTEGER NOT NULL, `error` TEXT, `refsJson` TEXT,
            `searchJson` TEXT, `inputTokens` INTEGER, `outputTokens` INTEGER,
            `cacheCreationTokens` INTEGER, `cacheReadTokens` INTEGER, `status` TEXT NOT NULL,
            `stopReason` TEXT, `thinkingEnabled` INTEGER NOT NULL, `searchEnabled` INTEGER NOT NULL,
            `ordinal` INTEGER NOT NULL, `archiveId` INTEGER, `archiveParentId` INTEGER,
            `parentId` TEXT, `selectedChildId` TEXT, `thinkingParts` TEXT, `metaReminder` TEXT,
            PRIMARY KEY(`id`))
    """.trimIndent()

    private val attachmentDdl = """
        CREATE TABLE IF NOT EXISTS `attachments` (`id` TEXT NOT NULL, `sessionId` TEXT NOT NULL,
            `messageId` TEXT NOT NULL, `fileName` TEXT NOT NULL, `fileSize` INTEGER NOT NULL,
            `isImage` INTEGER NOT NULL, `mimeType` TEXT NOT NULL, `width` INTEGER, `height` INTEGER,
            `tokenUsage` INTEGER, `insertedAt` INTEGER NOT NULL, `exportPath` TEXT, `localPath` TEXT,
            PRIMARY KEY(`id`))
    """.trimIndent()

    private val sessionDdl = """
        CREATE TABLE IF NOT EXISTS `sessions` (`id` TEXT NOT NULL, `title` TEXT NOT NULL,
            `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `pinned` INTEGER NOT NULL,
            `source` TEXT NOT NULL, PRIMARY KEY(`id`))
    """.trimIndent()

    private fun startConversation(store: Store) {
        store.createSession(session)
        store.appendBranch(
            null,
            listOf(
                message("q1", "user", text = "第一问"),
                message("a1", "assistant", text = "第一答"),
            ),
        )
    }

    // ---------- 场景 1：重新生成 ----------

    @Test
    fun 重新生成占位期取消_删新版本_父选中恢复旧版本_旧版本与附件原样() {
        withStore { store ->
            startConversation(store)
            store.appendBranch(
                "q1",
                listOf(message("a2", "assistant", text = "第二版", status = MessageStatus.STOPPED)),
            )
            val before = store.rows()

            val tree = store.tree()
            val newAssistant = message("a3", "assistant", text = "")
            val plan = planRegenerate(tree, newAssistant, targetId = "a2")!!
            val rollback = planBranchRollback(session, tree, plan)
            store.appendBranch(plan.parentId, plan.newMessages)
            assertEquals("追加后父选中新占位版本", "a3", store.row("q1").selectedChildId)
            assertEquals(listOf("q1", "a3"), store.path())

            store.rollbackBranch(rollback)

            assertEquals("本轮占位回答已删除，旧版本一条不少", listOf("q1", "a1", "a2"), store.rows().map { it.id })
            assertEquals("父提问恢复为点击前选中的 a2", "a2", store.row("q1").selectedChildId)
            assertEquals("界面回到取消前视图", listOf("q1", "a2"), store.path())
            assertEquals("版本切换器不新增空版本", 2, store.tree().versions()["a2"]!!.count)
            assertEquals("旧版本行（内容/状态/时间/顺序/选中）原样", before, store.rows())
        }
    }

    // ---------- 场景 2：修改提问 ----------

    @Test
    fun 修改提问占位期取消_删新提问与占位回答及附件_恢复父旧选中() {
        withStore { store ->
            startConversation(store)
            store.appendBranch(
                "a1",
                listOf(
                    message("q2", "user", text = "第二问"),
                    message("a2", "assistant", text = "第二答"),
                ),
            )
            val before = store.rows()
            val tree = store.tree()
            val plan = planEdit(
                tree,
                "q2",
                message("q2b", "user", text = "改过的第二问"),
                message("a2b", "assistant", text = ""),
            )!!
            val rollback = planBranchRollback(session, tree, plan)
            store.appendBranch(plan.parentId, plan.newMessages)
            store.addAttachment("att-q2b", "q2b")
            assertEquals("追加后新提问分支成为当前", listOf("q1", "a1", "q2b", "a2b"), store.path())

            store.rollbackBranch(rollback)

            assertEquals("新提问 + 占位回答删除，旧分支原样", before, store.rows())
            assertEquals("旧提问分支恢复选中", "q2", store.row("a1").selectedChildId)
            assertEquals(listOf("q1", "a1", "q2", "a2"), store.path())
            assertTrue("新提问的附件行一并删除", store.attachmentIds().isEmpty())
        }
    }

    @Test
    fun 修改第一条提问占位期取消_删除新根_旧根恢复默认视图() {
        withStore { store ->
            startConversation(store)
            val before = store.rows()
            val tree = store.tree()
            val plan = planEdit(
                tree,
                "q1",
                message("q1b", "user", text = "改过的问题"),
                message("a1b", "assistant", text = ""),
            )!!
            val rollback = planBranchRollback(session, tree, plan)
            store.appendBranch(plan.parentId, plan.newMessages)
            assertEquals(listOf("q1", "q1b"), chatSnapshotOf(store.tree()).roots)
            assertEquals(listOf("q1b", "a1b"), store.path())

            store.rollbackBranch(rollback)

            assertEquals("旧根整棵原样，新根已删", before, store.rows())
            assertEquals("只剩旧根", listOf("q1"), chatSnapshotOf(store.tree()).roots)
            assertEquals("界面回到旧根视图", listOf("q1", "a1"), store.path())
        }
    }

    // ---------- 场景 3：普通发送 ----------

    @Test
    fun 普通发送占位期取消_删新提问与占位回答及附件_不留悬挂提问() {
        withStore { store ->
            startConversation(store)
            val before = store.rows()
            val tree = store.tree()
            val plan = planSend(
                tree,
                message("q2", "user", text = "新问题"),
                message("a2", "assistant", text = ""),
            )
            val rollback = planBranchRollback(session, tree, plan)
            store.appendBranch(plan.parentId, plan.newMessages)
            store.addAttachment("att-q2", "q2")
            assertEquals(listOf("q1", "a1", "q2", "a2"), store.path())
            assertFalse("已有会话不能标记为删会话", rollback.deleteSessionIfEmpty)

            store.rollbackBranch(rollback)

            assertEquals("新提问 + 占位回答整体回滚", before, store.rows())
            assertNull("父回答恢复叶子（选中为空）", store.row("a1").selectedChildId)
            assertEquals(listOf("q1", "a1"), store.path())
            assertTrue("新提问附件行已删除", store.attachmentIds().isEmpty())
            assertTrue("已有会话保留", store.sessionExists(session))
        }
    }

    @Test
    fun 普通发送新建会话占位期取消_连空会话与附件一起删掉() {
        withStore { store ->
            val newSession = "session-new"
            store.createSession(newSession, title = "新问题")
            val tree = messageTreeOf(emptyList())
            val plan = planSend(
                tree,
                message("nq1", "user", text = "新会话第一问", session = newSession),
                message("na1", "assistant", text = "", session = newSession),
            )
            val rollback = planBranchRollback(newSession, tree, plan, createdSession = true)
            assertTrue(rollback.deleteSessionIfEmpty)
            store.appendBranch(plan.parentId, plan.newMessages)
            store.addAttachment("att-nq1", "nq1")
            assertEquals(listOf("nq1", "na1"), store.rows(newSession).map { it.id })

            store.rollbackBranch(rollback)

            assertTrue("新会话里的提问与占位回答已删", store.rows(newSession).isEmpty())
            assertTrue("新提问附件行已删", store.attachmentIds().isEmpty())
            assertFalse("本轮新建且已无消息的空会话一并删除", store.sessionExists(newSession))
            assertTrue("会话表里不留标题为提问的空会话", store.sessionIds().isEmpty())
        }
    }

    @Test
    fun 准备阶段取消_尚未挂行只建了空会话_回滚删掉该空会话() {
        withStore { store ->
            val newSession = "session-empty"
            store.createSession(newSession, title = "刚建就停")
            val rollback = BranchRollback(
                sessionId = newSession,
                parentId = null,
                previousSelectedChildId = null,
                newMessageIds = emptyList(),
                deleteSessionIfEmpty = true,
            )
            store.rollbackBranch(rollback)
            assertFalse("空会话已删", store.sessionExists(newSession))
        }
    }

    // ---------- 竞态兜底 ----------

    @Test
    fun 回滚前父选中已被改走_保留新选中且只删本轮行() {
        withStore { store ->
            startConversation(store)
            store.appendBranch("q1", listOf(message("a2", "assistant", text = "第二版")))
            store.updateSelectedChild("q1", "a1")
            val before = store.rows()
            val tree = store.tree()
            val plan = planRegenerate(tree, message("a3", "assistant", text = ""), targetId = "a1")!!
            val rollback = planBranchRollback(session, tree, plan)
            assertEquals("a1", rollback.previousSelectedChildId)
            store.appendBranch(plan.parentId, plan.newMessages)
            assertEquals("a3", store.row("q1").selectedChildId)

            // 竞态：本轮收尾前父节点已被改选回 a2（例如用户切了版本）
            store.updateSelectedChild("q1", "a2")

            store.rollbackBranch(rollback)

            assertEquals("占位行 a3 删除，旧版本一条不少", listOf("q1", "a1", "a2"), store.rows().map { it.id })
            assertEquals("父节点当前选中的不是 a3，保留 a2 不覆盖成 a1", "a2", store.row("q1").selectedChildId)
            assertEquals("界面按新选中显示 a2", listOf("q1", "a2"), store.path())
            assertEquals(
                "除父选中按竞态后的 a2 外，旧行原样",
                before.map { if (it.id == "q1") it.copy(selectedChildId = "a2") else it },
                store.rows(),
            )
        }
    }

    @Test
    fun 切会话后马上发下一条_旧回滚只删旧会话本轮行_不动新会话与新消息() {
        withStore { store ->
            // 旧会话 A：一问一答；占位期点停止 / 切走（本轮新挂 qa、aa）
            store.createSession("session-a")
            store.appendBranch(
                null,
                listOf(message("qa1", "user", text = "旧会话问", session = "session-a"), message("aa1", "assistant", text = "旧会话答", session = "session-a")),
            )
            val oldTree = messageTreeOf(store.rows("session-a"))
            val oldPlan = planSend(oldTree, message("qa2", "user", text = "旧会话新问", session = "session-a"), message("aa2", "assistant", text = "", session = "session-a"))
            val oldRollback = planBranchRollback("session-a", oldTree, oldPlan)
            store.appendBranch(oldPlan.parentId, oldPlan.newMessages)

            // 用户切到新会话 B 并马上发了下一条（B 的 qb1/ab1、qb2/ab2 都在）
            store.createSession("session-b")
            store.appendBranch(
                null,
                listOf(message("qb1", "user", text = "新会话问", session = "session-b"), message("ab1", "assistant", text = "新会话答", session = "session-b")),
            )
            store.appendBranch(
                "ab1",
                listOf(message("qb2", "user", text = "新会话再问", session = "session-b"), message("ab2", "assistant", text = "", session = "session-b")),
            )
            val newSessionBefore = store.rows("session-b")

            store.rollbackBranch(oldRollback)

            assertEquals("旧会话只剩取消前的一问一答", listOf("qa1", "aa1"), store.rows("session-a").map { it.id })
            assertEquals("旧会话父节点 aa1 的选中恢复为空（回到叶子）", null, store.row("aa1", "session-a").selectedChildId)
            assertEquals("旧会话链内原有选中 qa1 → aa1 不变", "aa1", store.row("qa1", "session-a").selectedChildId)
            assertEquals("新会话 B 与它的新消息一条不少", newSessionBefore, store.rows("session-b"))
            assertTrue("新会话 B 仍存在", store.sessionExists("session-b"))
            assertTrue("旧会话 A 仍存在", store.sessionExists("session-a"))
            assertEquals(listOf("qa1", "aa1"), store.path("session-a"))
        }
    }

    @Test
    fun 重复回滚幂等_第二次不再改动任何行() {
        withStore { store ->
            startConversation(store)
            store.appendBranch("q1", listOf(message("a2", "assistant", text = "第二版")))
            val tree = store.tree()
            val plan = planRegenerate(tree, message("a3", "assistant", text = ""), targetId = "a2")!!
            val rollback = planBranchRollback(session, tree, plan)
            store.appendBranch(plan.parentId, plan.newMessages)
            store.rollbackBranch(rollback)
            val once = store.rows()
            store.rollbackBranch(rollback)
            assertEquals("第二次回滚不改变任何行", once, store.rows())
            assertEquals("a2", store.row("q1").selectedChildId)
        }
    }
}
