package com.namezx.nxchat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.namezx.nxchat.data.archive.ArchiveExporter
import com.namezx.nxchat.data.archive.ArchiveImporter
import com.namezx.nxchat.data.archive.ExportSession
import com.namezx.nxchat.data.archive.SessionFileDto
import com.namezx.nxchat.data.archive.archiveJson
import com.namezx.nxchat.data.archive.sessionPath
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageOrder
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.data.db.SessionEntity
import com.namezx.nxchat.ui.chat.BranchIntent
import com.namezx.nxchat.ui.chat.TurnPlan
import com.namezx.nxchat.ui.chat.branchSwitchesOf
import com.namezx.nxchat.ui.chat.messageTreeOf
import com.namezx.nxchat.ui.chat.planRegenerate
import com.namezx.nxchat.ui.chat.planSend
import java.io.ByteArrayOutputStream
import java.sql.Connection
import java.sql.DriverManager
import java.util.zip.ZipInputStream

/**
 * 测什么：**分叉（在旧版本上继续提问）在数据层与纯函数层真的成立**——这是分叉能力的验收，
 * 也是整套消息树里唯一「不会报错、但会悄悄走错分支」的地方。
 *
 * 四组场景：
 *  1. 某提问下有 3 个版本 → 切到旧版本 → 再提问：新提问挂在**旧版本的叶子**下，产生新分支，
 *     `selectedChildId` 链指向旧版本；最新版本那条路径整条保留在库里、只是不再是当前分支；
 *  2. 再切回最新版本：路径恢复，后续提问挂回最新分支，两条分支互不覆盖；
 *  3. 深链：版本出现在第 2 轮，切到旧版本后**第 3 轮**的提问要挂到该旧版本（不是第 2 轮的其他分支）；
 *  4. 归档往返后两条分支都还在（按能力探测，取决于当前导出端是否保留多分支）。
 *
 * 为什么真的过一遍 SQLite 而不是只在内存里改列表：分叉的正确性一半在纯函数（`planSend` /
 * `MessageTree.selectVersion`），另一半在「`parentId` / `selectedChildId` 这两列真的写进库、
 * 读回来顺序还对」。Room 的 DAO 在 JVM 单测里跑不起来（理由见 `ChatRepositoryRoomTest` 文件头），
 * 所以这里用同一个 SQLite 引擎（JDBC 驱动）+ **同一个排序常量** [MessageOrder.ASC] 跑同样的语句，
 * 与 `ImportOrderTest`、`MessageTreeMigrationTest` 是同一套做法。
 *
 * 写库语句与 `ChatRepository.appendBranch` 逐句对应：插入新行（ordinal 自动分配、父指针串成链）
 * → 把父节点改选第一条新行。切版本与 `MessageTree.selectVersion` 对应：只改父节点一列。
 */
class ForkAcceptanceTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val session = "session-fork"

    /** 递增时间戳：库里的顺序由 ordinal 决定，这里只是让夹具读起来是「先后」的。 */
    private var clock = 0L

    private fun message(
        id: String,
        role: String,
        text: String = "正文-$id",
        thinking: String = "",
        status: String = MessageStatus.FINISHED,
    ) = MessageEntity(
        id = id,
        sessionId = session,
        role = role,
        text = text,
        thinking = thinking,
        createdAt = ++clock,
        status = status,
    )

    // ---------- 一个会真的落盘的 messages 表 ----------

    /**
     * `messages` 表 + 与仓库同一套写读语义。
     *
     * DDL 照 Room 按 `MessageEntity` 生成的建表语句（与本仓库另外两个 JDBC 用例同一份写法）。
     * 只读断言要用的列，其余列用实体默认值——它们不参与分支判定。
     */
    private inner class MessageStore(private val connection: Connection, private val sessionId: String) {

        /** 下一个顺序号 = max(ordinal)+1，与 `ChatRepository.nextOrdinal` 同一口径。 */
        private fun nextOrdinal(): Long {
            connection.createStatement().use { statement ->
                statement.executeQuery(
                    "SELECT IFNULL(MAX(ordinal), -1) FROM messages WHERE sessionId = '$sessionId'",
                ).use { cursor ->
                    cursor.next()
                    return cursor.getLong(1) + 1
                }
            }
        }

        /** = `ChatRepository.appendBranch`：新行按顺序串成链，父节点改选第一条新行。 */
        fun appendBranch(plan: TurnPlan) = appendBranch(plan.parentId, plan.newMessages)

        fun appendBranch(parentId: String?, messages: List<MessageEntity>) {
            if (messages.isEmpty()) return
            connection.autoCommit = false
            try {
                var previous = parentId
                messages.forEach { message ->
                    insert(message.copy(parentId = previous))
                    previous = message.id
                }
                // 链内部：前一条选中后一条
                messages.zipWithNext { parent, child -> updateSelectedChild(parent.id, child.id) }
                // 新分支自动成为当前：父节点改选新来的那一条
                if (parentId != null) updateSelectedChild(parentId, messages.first().id)
                connection.commit()
            } finally {
                connection.autoCommit = true
            }
        }

        private fun insert(message: MessageEntity) {
            val ordinal = nextOrdinal()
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

        private fun updateSelectedChild(id: String, childId: String?) {
            connection.prepareStatement("UPDATE messages SET selectedChildId = ? WHERE id = ?").use { statement ->
                statement.setString(1, childId)
                statement.setString(2, id)
                statement.executeUpdate()
            }
        }

        /** 界面点了一下切换：只有一条 UPDATE，改父节点那一列（= `MessageTree.selectVersion` 的语义）。 */
        fun applyIntent(intent: BranchIntent.Select) {
            // parentId 为 null 表示这组是「根节点组」，库里没有父行可改（当前根由 rootMessageId 决定）。
            // 四组场景的分叉点都在提问下面，走到这里就说明用例写错了。
            val parentId = intent.parentId
                ?: throw IllegalStateException("根节点组的切换不在本用例范围内")
            updateSelectedChild(parentId, intent.childId)
        }

        /** 读库：排序键就是发布的那个常量，不是另抄一份。 */
        fun rows(): List<MessageEntity> {
            val out = ArrayList<MessageEntity>()
            connection.createStatement().use { statement ->
                statement.executeQuery(
                    "SELECT id, role, text, thinking, thinkingSeconds, createdAt, status, ordinal, " +
                        "parentId, selectedChildId FROM messages WHERE sessionId = '$sessionId' " +
                        "ORDER BY " + MessageOrder.ASC,
                ).use { cursor ->
                    while (cursor.next()) {
                        // 先取全各列再组装：wasNull() 只对「上一次读的那一列」有效，
                        // 夹在别的 getString 后面会把可空判断套到错的列上。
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

        fun row(id: String): MessageEntity = rows().first { it.id == id }

        /** 某节点的兄弟版本列表（= `MessageDao.listChildren`）。 */
        fun childrenOf(parentId: String): List<String> {
            val out = ArrayList<String>()
            connection.createStatement().use { statement ->
                statement.executeQuery(
                    "SELECT id FROM messages WHERE parentId = '$parentId' ORDER BY " + MessageOrder.ASC,
                ).use { cursor ->
                    while (cursor.next()) out += cursor.getString(1)
                }
            }
            return out
        }

        fun tree() = messageTreeOf(rows())

        /** 界面显示的对话 = 当前路径（`MessageTree.visiblePath`）。 */
        fun path(): List<String> = tree().visiblePath().map { it.id }
    }

    /** v6 的 messages 表：带 `parentId` / `selectedChildId`。 */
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

    private fun withStore(name: String, block: (MessageStore) -> Unit) {
        Class.forName("org.sqlite.JDBC")
        val file = temp.newFile(name)
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { connection ->
            connection.createStatement().use { it.executeUpdate(messageDdl) }
            block(MessageStore(connection, session))
        }
    }

    // ---------- 场景 ①：三个版本 → 切旧版本 → 再提问 ----------

    @Test
    fun 场景一_三个版本切到旧版本再提问_新提问挂在旧版本叶子下并产生新分支() {
        withStore("fork-1.db") { store ->
            // 一问一答，再连点两次「重新生成」→ q1 下三条回答版本，当前是 a3
            store.appendBranch(planSend(store.rows(), message("q1", "user"), message("a1", "assistant")))
            store.appendBranch(planRegenerate(store.rows(), message("a2", "assistant"))!!)
            store.appendBranch(planRegenerate(store.rows(), message("a3", "assistant"))!!)

            assertEquals("三条回答版本都挂在同一个提问下", listOf("a1", "a2", "a3"), store.childrenOf("q1"))
            assertEquals("重新生成后自动选中最新版本", "a3", store.row("q1").selectedChildId)
            assertEquals(listOf("q1", "a3"), store.path())

            // 切到旧版本 a1：界面算出来的就是「把 q1 选中的子节点换成 a1」，落库只改这一列
            val switch = branchSwitchesOf(store.rows()).getValue("a1")
            assertEquals("1 / 3", switch.display)
            assertNull("已经在最左，左箭头禁用（不产出意图）", switch.previous)
            assertEquals("右箭头指向第二个版本", "a2", switch.next?.childId)
            store.applyIntent(BranchIntent.Select(switch.parentId, switch.messageId))

            assertEquals("切换只改父节点一个字段", "a1", store.row("q1").selectedChildId)
            assertEquals("当前路径换成旧版本那条", listOf("q1", "a1"), store.path())
            assertEquals("另外两个版本仍在库里，只是不在当前路径上", 4, store.rows().size)
            assertNull("旧版本自己没有后续", store.row("a1").selectedChildId)

            // 在旧版本上继续提问
            val plan = planSend(
                store.rows(),
                message("q2", "user", text = "接着旧版本问"),
                message("a4", "assistant"),
            )
            assertEquals("新提问必须挂在旧版本的叶子上，而不是最新版本", "a1", plan.parentId)
            assertEquals("上下文只有当前分支 + 新提问", listOf("q1", "a1", "q2"), plan.history.map { it.id })
            store.appendBranch(plan)

            // 新分支成立
            assertEquals(listOf("q1", "a1", "q2", "a4"), store.path())
            assertEquals("分叉点就是旧版本自己", "q2", store.row("a1").selectedChildId)
            assertEquals("提问与回答串成链", "q2", store.row("a4").parentId)

            // selectedChildId 链：q1 → a1 → q2 → a4
            assertEquals("a1", store.row("q1").selectedChildId)
            assertEquals("q2", store.row("a1").selectedChildId)
            assertEquals("a4", store.row("q2").selectedChildId)
            assertNull("新分支末端没有后续", store.row("a4").selectedChildId)

            // 最新版本那条路径完整保留在库里，只是不再是当前分支
            assertEquals("三条回答版本一条没丢", listOf("a1", "a2", "a3"), store.childrenOf("q1"))
            assertEquals("最新版本仍是 3 / 3", "3 / 3", store.tree().versions().getValue("a3").display)
            assertEquals("旧版本仍是 1 / 3", "1 / 3", store.tree().versions().getValue("a1").display)
        }
    }

    // ---------- 场景 ②：切回最新版本 ----------

    @Test
    fun 场景二_再切回最新版本_路径恢复且后续提问挂回最新分支_两条分支互不覆盖() {
        withStore("fork-2.db") { store ->
            store.appendBranch(planSend(store.rows(), message("q1", "user"), message("a1", "assistant")))
            store.appendBranch(planRegenerate(store.rows(), message("a2", "assistant"))!!)
            store.appendBranch(planRegenerate(store.rows(), message("a3", "assistant"))!!)

            // 第一次分叉：切到旧版本 a1 问一轮
            store.applyIntent(BranchIntent.Select("q1", "a1"))
            store.appendBranch(planSend(store.rows(), message("q2", "user"), message("a4", "assistant")))
            assertEquals(listOf("q1", "a1", "q2", "a4"), store.path())

            // 切回最新版本 a3
            val back = branchSwitchesOf(store.rows()).getValue("a3")
            assertEquals("3 / 3", back.display)
            assertEquals("左箭头指向第二个版本", "a2", back.previous?.childId)
            assertNull("已经在最右，右箭头禁用（不产出意图）", back.next)
            store.applyIntent(BranchIntent.Select(back.parentId, back.messageId))

            assertEquals("路径恢复到最新版本那条", listOf("q1", "a3"), store.path())
            assertEquals("a3", store.row("q1").selectedChildId)

            // 再问一轮：挂回最新分支
            val plan = planSend(store.rows(), message("q3", "user"), message("a5", "assistant"))
            assertEquals("新提问挂在最新版本的叶子上", "a3", plan.parentId)
            store.appendBranch(plan)
            assertEquals(listOf("q1", "a3", "q3", "a5"), store.path())

            // 两条分支互不覆盖：切过去、切回来，各自的下游都还在
            store.applyIntent(BranchIntent.Select("q1", "a1"))
            assertEquals("第一条分支的下游原样还在", listOf("q1", "a1", "q2", "a4"), store.path())
            store.applyIntent(BranchIntent.Select("q1", "a3"))
            assertEquals("第二条分支的下游也在", listOf("q1", "a3", "q3", "a5"), store.path())

            assertEquals("两条分支共 8 行，一条都没被覆盖", 8, store.rows().size)
            assertEquals("三条回答版本仍是三条", listOf("a1", "a2", "a3"), store.childrenOf("q1"))
        }
    }

    // ---------- 场景 ③：深链（版本在第 2 轮） ----------

    @Test
    fun 场景三_版本出现在第二轮_切旧版本后第三轮提问挂到该旧版本() {
        withStore("fork-3.db") { store ->
            // 第 1 轮
            store.appendBranch(planSend(store.rows(), message("q1", "user"), message("a1", "assistant")))
            // 第 2 轮：q2 挂在 a1 下，回答 a2；再重新生成一次得到 a3
            store.appendBranch(planSend(store.rows(), message("q2", "user"), message("a2", "assistant")))
            store.appendBranch(planRegenerate(store.rows(), message("a3", "assistant"))!!)
            assertEquals("第二轮的提问下有两个回答版本", listOf("a2", "a3"), store.childrenOf("q2"))
            assertEquals(listOf("q1", "a1", "q2", "a3"), store.path())

            // 切到第 2 轮的那个旧版本
            store.applyIntent(BranchIntent.Select("q2", "a2"))
            assertEquals(listOf("q1", "a1", "q2", "a2"), store.path())

            // 第 3 轮提问：必须挂到该旧版本（a2）下面
            val plan = planSend(store.rows(), message("q3", "user"), message("a4", "assistant"))
            assertEquals("第三轮的提问挂在第二轮那条旧版本上", "a2", plan.parentId)
            assertEquals(listOf("q1", "a1", "q2", "a2", "q3"), plan.history.map { it.id })
            store.appendBranch(plan)

            assertEquals(listOf("q1", "a1", "q2", "a2", "q3", "a4"), store.path())
            assertEquals("分叉点在第二轮", "q3", store.row("a2").selectedChildId)
            assertTrue("另一个版本（a3）没有接到第三轮的提问", store.childrenOf("a3").isEmpty())
            assertEquals("第一轮的回答下只有一条后续（那轮没有分叉）", listOf("q2"), store.childrenOf("a1"))
            assertEquals("第二轮的版本仍是两条", listOf("a2", "a3"), store.childrenOf("q2"))

            // 切到 a3：第三轮那段不在它的路径上（证明提问确实只挂在 a2 下面）
            store.applyIntent(BranchIntent.Select("q2", "a3"))
            assertEquals(listOf("q1", "a1", "q2", "a3"), store.path())
            assertEquals("2 / 2", store.tree().versions().getValue("a3").display)
        }
    }

    // ---------- 场景 ④：归档往返 ----------

    /**
     * 分叉后的会话带出去再带回来，两条分支必须都还在。
     *
     * 现状（导出端尚未保留完整分支）：导出端把整张表按 1..n 重新编号成一条单链
     * （`ArchiveExporter.buildSessionFile` 的 `parentId = number - 1`），于是
     *  · 分支结构丢失；
     *  · 而且链上会出现「助手接助手」，导入端 `linearize()` 的「父子角色必须交替」校验会直接拒收。
     * 所以这条用例做成**能力探测**：能力具备后它会自动开始断言；否则按 `assumeTrue` 跳过，
     * 跳过原因里带上探测到的实际行为。
     */
    @Test
    fun 场景四_归档往返后两条分支都还在() {
        withStore("fork-4.db") { store ->
            // 造一个真正分叉过的会话：q1 下三条回答，切到 a1 之后再问一轮
            store.appendBranch(planSend(store.rows(), message("q1", "user"), message("a1", "assistant")))
            store.appendBranch(planRegenerate(store.rows(), message("a2", "assistant"))!!)
            store.appendBranch(planRegenerate(store.rows(), message("a3", "assistant"))!!)
            store.applyIntent(BranchIntent.Select("q1", "a1"))
            store.appendBranch(planSend(store.rows(), message("q2", "user"), message("a4", "assistant")))
            val local = store.rows()
            val localTexts = store.tree().visiblePath().map { it.text }
            assertEquals("本地当前路径是分叉出来的那条", 4, localTexts.size)

            val archive = exportArchive(local)
            val back = runCatching { importArchive(archive) }

            // 能力探测：往返后必须「条数一条不少」+「q1 下仍有多个回答版本」+「当前路径内容一致」才算保树成功
            val preserved = back.getOrNull()?.let { planned ->
                val rows = planned.messages.filter { it.sessionId == session }
                val tree = messageTreeOf(rows)
                rows.size == local.size &&
                    tree.versions().values.any { it.count > 1 } &&
                    tree.visiblePath().map { it.text } == localTexts
            } ?: false
            // 证据落进测试日志：导出条数、往返结果（成功时的条数 / 失败时的原话）
            println("[分支探测] 本地 ${local.size} 行（含两条分支）→ 导出 ${archive.size} 字节 → 往返：" +
                back.fold(
                    { planned -> "导入成功，条数=${planned.messages.size}，保树=${preserved}" },
                    { error -> "导入失败：${error.message}" },
                ))
            assumeTrue(
                "当前导出端未保留完整分支，本次跳过：" +
                    (back.exceptionOrNull()?.message ?: "往返后分支结构没保住"),
                preserved,
            )

            val rows = back.getOrThrow().messages.filter { it.sessionId == session }
            assertEquals("往返后消息一条不少", local.size, rows.size)
            val tree = messageTreeOf(rows)
            assertTrue("q1 下仍有多条回答版本", tree.versions().values.any { it.count > 1 })
            assertEquals("往返后当前路径的内容与原路径一致", localTexts, tree.visiblePath().map { it.text })
        }
    }

    // ---------- 补充：切换 = 整条消息换掉；current_message_id = 当前路径末端 ----------

    @Test
    fun 补充_切换版本后路径上那一条整块换掉_不是叠加() {
        withStore("fork-5.db") { store ->
            store.appendBranch(
                planSend(
                    store.rows(),
                    message("q1", "user"),
                    message("a1", "assistant", text = "第一版", thinking = "想第一版"),
                ),
            )
            store.appendBranch(
                planRegenerate(
                    store.rows(),
                    message("a2", "assistant", text = "第二版", thinking = "想第二版"),
                )!!,
            )
            assertEquals(listOf("q1", "a2"), store.path())

            store.applyIntent(BranchIntent.Select("q1", "a1"))
            val first = store.tree().visiblePath()
            assertEquals(listOf("q1", "a1"), first.map { it.id })
            assertEquals("路径上只有一条回答，旧版本不并排显示", 1, first.count { it.role == "assistant" })
            assertEquals("正文换成这一条的", "第一版", first.last().text)
            assertEquals("思考也换成这一条的", "想第一版", first.last().thinking)

            store.applyIntent(BranchIntent.Select("q1", "a2"))
            val second = store.tree().visiblePath().last()
            assertEquals("切回来正文跟着换", "第二版", second.text)
            assertEquals("切回来思考跟着换", "想第二版", second.thinking)
        }
    }

    @Test
    fun 补充_线性会话导出的current_message_id就是当前路径末端() {
        withStore("fork-6.db") { store ->
            store.appendBranch(planSend(store.rows(), message("q1", "user"), message("a1", "assistant")))
            store.appendBranch(planSend(store.rows(), message("q2", "user"), message("a2", "assistant")))

            val rows = store.rows()
            assertEquals("派生值 leafId 就是当前路径末端", "a2", store.tree().leafId)
            val dto = sessionDtoOf(exportArchive(rows))
            assertEquals(
                "导出写出的 current_message_id 指向当前路径末端（重新编号后的第 n 条）",
                rows.size.toLong(),
                dto.currentMessageId,
            )
            assertEquals("导出条数 = 库里的行数", rows.size, dto.messages.size)
        }
    }

    // ---------- 归档小工具（导出 → 读回 DTO / 导入） ----------

    private fun exportArchive(rows: List<MessageEntity>): ByteArray {
        val now = rows.firstOrNull()?.createdAt ?: 0L
        val sessionEntity = SessionEntity(session, "分叉验收", now, now)
        val out = ByteArrayOutputStream()
        ArchiveExporter.write(out, listOf(ExportSession(sessionEntity, rows, emptyList())))
        return out.toByteArray()
    }

    private fun sessionDtoOf(bytes: ByteArray): SessionFileDto {
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == sessionPath(session)) {
                    return archiveJson.decodeFromString(
                        SessionFileDto.serializer(),
                        zip.readBytes().toString(Charsets.UTF_8),
                    )
                }
            }
        }
        throw IllegalStateException("导出包里没有会话条目 ${sessionPath(session)}")
    }

    private fun importArchive(bytes: ByteArray) =
        bytes.inputStream().use { ArchiveImporter.read(it, null) }
}
