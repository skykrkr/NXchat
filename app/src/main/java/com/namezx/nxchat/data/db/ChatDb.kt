package com.namezx.nxchat.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    /** 会话列表流：置顶优先、最近更新在前。界面侧只订阅这一条流。 */
    @Query("SELECT * FROM sessions ORDER BY pinned DESC, updatedAt DESC")
    fun observeAll(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions ORDER BY pinned DESC, updatedAt DESC")
    suspend fun listAll(): List<SessionEntity>

    @Query("SELECT * FROM sessions WHERE id = :id")
    fun observe(id: String): Flow<SessionEntity?>

    @Query("SELECT * FROM sessions WHERE id = :id")
    suspend fun find(id: String): SessionEntity?

    /**
     * 按标题检索会话（侧边栏搜索用）。
     *
     * 为什么用 LIKE 而不是 FTS4/FTS5：FTS 要新建虚表 + 抬数据库版本 + 写迁移，
     * 而本应用会话量在百级、消息在万级，LIKE 全表扫一遍是毫秒级；
     * 为这点数据引入一个需要维护的索引结构只会带来 schema 迁移风险。
     *
     * `ESCAPE '\'`：模式串里的 `%` / `_` / `\` 已经在 Repository 里转义过，
     * 这里声明转义符，用户搜「100%」才不会被当成通配符。
     */
    @Query(
        "SELECT * FROM sessions WHERE title LIKE :pattern ESCAPE '\\' " +
            "ORDER BY updatedAt DESC LIMIT :limit",
    )
    suspend fun searchByTitle(pattern: String, limit: Int): List<SessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: SessionEntity)

    /** 整批写入：导入归档时一条语句一个事务比逐条 upsert 少上千次往返。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(sessions: List<SessionEntity>)

    @Query("UPDATE sessions SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun rename(id: String, title: String, updatedAt: Long)

    @Query("UPDATE sessions SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean)

    /**
     * 只改 updatedAt，不做「读出来再整行写回」。
     * 流式会话每 500ms touch 一次，整行写回会和同一时刻的标题修改互相覆盖。
     */
    @Query("UPDATE sessions SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touch(id: String, updatedAt: Long)

    @Query("DELETE FROM sessions WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM sessions")
    suspend fun deleteAll()
}

/**
 * 会话内消息的稳定顺序：**ordinal 为主**，createdAt 与 id 只做兜底。
 *
 * 为什么不是「时间为主」：归档里的 `inserted_at` 不可靠——导出数据里可能出现时间戳与消息数组
 * 顺序相反的情况，每条回答只比它回答的那条提问早几毫秒（服务端先给回答打了时间戳）。
 * 按时间排，这些会话导入后就是「回答排在提问前面」。
 * 数组顺序（= 父链顺序，id 升序）才是权威：`ordinal` 在导入时就按它写死（见 `ArchiveImporter`），
 * 本地新建的消息也只会单调递增地分配，所以 ordinal 才是「这条消息在会话里第几个」。
 *
 * 这个键只在这里定义一次，DAO 查询、5→6 迁移的回填语句、导出顺序、请求上下文
 * （`historyOf` 读的是 `listBySession`）全部引用它，否则同一个会话在不同界面里顺序会不一致。
 * JVM 单测跑的是同一批字符串（`ImportOrderTest`），改这里就是改被测的 SQL。
 */
object MessageOrder {
    /** 正序：会话里从前到后。 */
    const val ASC = "ordinal ASC, createdAt ASC, id ASC"
}

/**
 * 流式落盘那条 UPDATE 的**唯一出处**：DAO 的 @Query 与 JVM 单测的 SQLite 往返测试都用它。
 *
 * 抽成常量的理由与 [MessageOrder] 一样：同一句 SQL 被两处引用，改列名/改顺序时单测会一起变，
 * 不会出现「测的是另一句 SQL」这种假验证。单测把 `:名字` 换成 JDBC 的 `?` 并**按出现顺序**绑定参数，
 * 所以列序写错也会被测出来（列序错了，正文和分段会写到彼此的列上）。
 *
 * 参数顺序（= 出现顺序）：text, thinking, thinkingParts, seconds, error, id。
 */
object MessageContentUpdate {
    const val SQL =
        "UPDATE messages SET text = :text, thinking = :thinking, thinkingParts = :thinkingParts, " +
            "thinkingSeconds = :seconds, error = :error WHERE id = :id"
}

@Dao
interface MessageDao {
    /**
     * 按会话取消息流。排序键见 [MessageOrder]：ordinal 定序，时间戳与 id 只做兜底，
     * 这样导出包里时间倒挂的会话不会出现「回答在提问前面」。
     */
    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY " + MessageOrder.ASC)
    fun observeBySession(sessionId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY " + MessageOrder.ASC)
    suspend fun listBySession(sessionId: String): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun find(id: String): MessageEntity?

    /**
     * 某节点的全部子节点（= 兄弟版本列表，按稳定顺序排好）。
     *
     * 排序键与 [listBySession] 一致（[MessageOrder]）：同一父下的多个回答靠 ordinal 定序，
     * 界面的「n / m」序号就是这个列表里的位置，排序一变序号就跟着变，所以两处必须同一个键。
     */
    @Query(
        "SELECT * FROM messages WHERE parentId = :parentId " +
            "ORDER BY " + MessageOrder.ASC,
    )
    suspend fun listChildren(parentId: String): List<MessageEntity>

    /** 会话内所有根节点（`parentId IS NULL`）。导入的数据可能有多根，正常会话只有一条。 */
    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND parentId IS NULL " +
            "ORDER BY " + MessageOrder.ASC,
    )
    suspend fun listRoots(sessionId: String): List<MessageEntity>

    /**
     * 改「本节点选中哪个子节点」。
     *
     * 只写一列是刻意的：切换版本是纯本地动作，不能顺手刷新 updatedAt 或整行回写，
     * 否则同一次切换里并发的流式写入会被这一行的旧值覆盖。
     */
    @Query("UPDATE messages SET selectedChildId = :childId WHERE id = :id")
    suspend fun updateSelectedChild(id: String, childId: String?)

    @Query("UPDATE messages SET parentId = :parentId WHERE id = :id")
    suspend fun updateParent(id: String, parentId: String?)

    /**
     * 按正文检索消息（侧边栏搜索用），新的在前。
     *
     * 只搜 `text`，不搜 `thinking`：思考内容在界面上默认是收起的，搜出来一条
     * 点进去还看不到命中的那句话，属于「搜得到但看不见」的坏体验。
     *
     * 这一条**故意不用 [MessageOrder]**：搜索结果是跨会话的，而 ordinal 只在会话内有意义
     * （每个会话都从 0 开始），拿它当第一排序键会把上千条命中按「第几条消息」而不是按时间排。
     * 时间为主、ordinal 与 id 只用来避免同一毫秒的命中来回抖。
     */
    @Query(
        "SELECT * FROM messages WHERE text LIKE :pattern ESCAPE '\\' " +
            "ORDER BY createdAt DESC, ordinal DESC, id DESC LIMIT :limit",
    )
    suspend fun searchByText(pattern: String, limit: Int): List<MessageEntity>

    @Query("SELECT COUNT(*) FROM messages WHERE sessionId = :sessionId")
    fun observeCount(sessionId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM messages WHERE sessionId = :sessionId")
    suspend fun count(sessionId: String): Int

    @Query("SELECT MAX(ordinal) FROM messages WHERE sessionId = :sessionId")
    suspend fun maxOrdinal(sessionId: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: MessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(messages: List<MessageEntity>)

    /**
     * 流式更新的落盘语句：单行 UPDATE，不读整行、不碰索引以外的列。
     * 只更新这五列是刻意的——流式期间同一个事务里还有别的写手，
     * 整行 REPLACE 会把并发写入的用量、状态、引用一起写回旧值。
     *
     * [thinkingParts] 与 [thinking] 必须在**同一条**语句里写：分段边界是按整串长度切的，
     * 两次分开写就会有一段窗口期「正文是新的、边界是旧的」，那时重开会话会切错段。
     */
    @Query(MessageContentUpdate.SQL)
    suspend fun updateContent(
        id: String,
        text: String,
        thinking: String,
        thinkingParts: String?,
        seconds: Int?,
        error: String?,
    )

    /**
     * 状态与结束原因一起写：这两列是同一件事的两面，分两条 UPDATE 写会出现
     * 「status 已经是 INCOMPLETE、stopReason 还是上一轮的值」这种只在崩溃中途才看得见的错配。
     */
    @Query("UPDATE messages SET status = :status, error = :error, stopReason = :stopReason WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, error: String?, stopReason: String?)

    /** 各列可空：调用方拿不到 usage 就传 null，把「未知」如实落库，不要补 0。 */
    @Query(
        "UPDATE messages SET inputTokens = :inputTokens, outputTokens = :outputTokens, " +
            "cacheCreationTokens = :cacheCreationTokens, cacheReadTokens = :cacheReadTokens WHERE id = :id",
    )
    suspend fun updateUsage(
        id: String,
        inputTokens: Int?,
        outputTokens: Int?,
        cacheCreationTokens: Int?,
        cacheReadTokens: Int?,
    )

    @Query("UPDATE messages SET refsJson = :refsJson, searchJson = :searchJson WHERE id = :id")
    suspend fun updateStructured(id: String, refsJson: String?, searchJson: String?)

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM messages WHERE sessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)

    @Query("DELETE FROM messages")
    suspend fun deleteAll()
}

@Dao
interface AttachmentDao {
    @Query("SELECT * FROM attachments WHERE sessionId = :sessionId ORDER BY insertedAt ASC")
    fun observeBySession(sessionId: String): Flow<List<AttachmentEntity>>

    @Query("SELECT * FROM attachments WHERE sessionId = :sessionId ORDER BY insertedAt ASC")
    suspend fun listBySession(sessionId: String): List<AttachmentEntity>

    @Query("SELECT * FROM attachments WHERE messageId = :messageId ORDER BY insertedAt ASC")
    suspend fun listByMessage(messageId: String): List<AttachmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<AttachmentEntity>)

    @Query("DELETE FROM attachments WHERE sessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)

    @Query("DELETE FROM attachments WHERE messageId = :messageId")
    suspend fun deleteByMessage(messageId: String)

    @Query("DELETE FROM attachments")
    suspend fun deleteAll()
}

/**
 * 5 → 6 的建树语句：给 messages 补两列父子指针，并把原有线性数据回填成一条链。
 *
 * 语句单独抽成常量而不是散在 [MESSAGE_TREE_MIGRATION_5_6] 里，是为了让 JVM 单测能用同一个
 * SQLite 引擎（JDBC 驱动）跑**同一批字符串**，验证「迁移前后消息条数、current_message_id 不变」。
 * 单测跑不到 Room 的 [Migration.migrate] 本身（那需要 android.database），但跑的确实是这里发的每条语句。
 *
 * 回填规则（老库是线性数据，一条会话只有一条直线，所以链 = 按稳定顺序串起来）：
 *  1. `parentId` = 同会话内按 [MessageOrder] **严格小于**本行、且最接近本行的那一条；首条为 null。
 *     用 `严格小于` 而不是 `ordinal - 1`：ordinal 在旧数据里未必从 0 连续，跨会话也可能重复。
 *  2. `selectedChildId` = 同会话内按同一个键**严格大于**本行、且最接近本行的那一条；末条为 null。
 *  3. `sessions` 表不动：它本来就没有「当前消息」列，导出时写出的 `current_message_id`
 *     由当前路径算出来（路径末端 = 最后一条），所以只要链覆盖全部消息且顺序不变，这个值就不变。
 *
 * 键必须与查询一致（ordinal 为主）：老库里若有按导出包导入过的会话，`createdAt` 与数组顺序相反，
 * 时间为主的回填会把「回答」串成「提问」的父节点，升级后整条会话顺序倒过来。
 * 两条 UPDATE 都只读 `ordinal / createdAt / id`、只写自己那两列之一，互不依赖，顺序无关。
 */
object MessageTreeMigration {
    const val ADD_PARENT_ID = "ALTER TABLE messages ADD COLUMN parentId TEXT"
    const val ADD_SELECTED_CHILD_ID = "ALTER TABLE messages ADD COLUMN selectedChildId TEXT"

    /** 索引名必须与 Room 按 [MessageEntity] 的 `Index` 注解生成的完全一致，否则打开库时校验不过。 */
    const val CREATE_CHILD_INDEX =
        "CREATE INDEX IF NOT EXISTS index_messages_sessionId_parentId ON messages (sessionId, parentId)"

    val BACKFILL_PARENT_ID = """
        UPDATE messages SET parentId = (
            SELECT predecessor.id FROM messages predecessor
            WHERE predecessor.sessionId = messages.sessionId
              AND (
                predecessor.ordinal < messages.ordinal
                OR (predecessor.ordinal = messages.ordinal AND predecessor.createdAt < messages.createdAt)
                OR (predecessor.ordinal = messages.ordinal AND predecessor.createdAt = messages.createdAt
                    AND predecessor.id < messages.id)
              )
            ORDER BY predecessor.ordinal DESC, predecessor.createdAt DESC, predecessor.id DESC
            LIMIT 1
        )
    """.trimIndent()

    val BACKFILL_SELECTED_CHILD_ID = """
        UPDATE messages SET selectedChildId = (
            SELECT successor.id FROM messages successor
            WHERE successor.sessionId = messages.sessionId
              AND (
                successor.ordinal > messages.ordinal
                OR (successor.ordinal = messages.ordinal AND successor.createdAt > messages.createdAt)
                OR (successor.ordinal = messages.ordinal AND successor.createdAt = messages.createdAt
                    AND successor.id > messages.id)
              )
            ORDER BY successor.ordinal ASC, successor.createdAt ASC, successor.id ASC
            LIMIT 1
        )
    """.trimIndent()

    /** 按执行顺序排好的全部语句：加列 → 回填 → 补索引。 */
    val STATEMENTS: List<String> = listOf(
        ADD_PARENT_ID,
        ADD_SELECTED_CHILD_ID,
        BACKFILL_PARENT_ID,
        BACKFILL_SELECTED_CHILD_ID,
        CREATE_CHILD_INDEX,
    )
}

/** 真实的 5 → 6 迁移。老用户升级时不再重建表，历史消息一条不丢。 */
val MESSAGE_TREE_MIGRATION_5_6: Migration = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MessageTreeMigration.STATEMENTS.forEach { db.execSQL(it) }
    }
}

/**
 * 6 → 7 的语句：给 messages 补一列 `thinkingParts`（可空），存思考分段边界。
 *
 * 与 [MessageTreeMigration] 同一套做法——语句抽成常量，JVM 单测用 SQLite 的 JDBC 驱动
 * 跑**同一批字符串**，验证「老库升级后行数不变、旧列一个字节都没动、新列是 null」。
 *
 * 只有一条 `ALTER TABLE ADD COLUMN`，**不回填、不改数据**：
 *  - 老行没有边界可回填——以前只存了整串，任何按空行/句号切出来的边界都是猜的，
 *    猜出来的点画在界面上就是凭空多一个分步点；
 *  - 可空、默认 null 正好等于「没有边界信息」，读取端降级成整串一段，与升级前一模一样。
 */
object ThinkingPartsMigration {
    /**
     * 列声明必须与 [MessageEntity.thinkingParts]（`String?`）在 Room 里生成的一致：
     * 可空 TEXT、无默认值。带 NOT NULL 或 DEFAULT 会在打开库时的 schema 校验里被拒。
     */
    const val ADD_THINKING_PARTS = "ALTER TABLE messages ADD COLUMN thinkingParts TEXT"

    /** 按执行顺序排好的全部语句。 */
    val STATEMENTS: List<String> = listOf(ADD_THINKING_PARTS)
}

/** 真实的 6 → 7 迁移：老用户升级时思考分段一列补上，历史消息一条不丢。 */
val THINKING_PARTS_MIGRATION_6_7: Migration = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        ThinkingPartsMigration.STATEMENTS.forEach { db.execSQL(it) }
    }
}

/**
 * 7 → 8 的语句：给 messages 补一列 `metaReminder`（可空 TEXT），存每条回答生成时的元信息快照。
 *
 * 与 [ThinkingPartsMigration] 同一套做法——语句抽成常量，JVM 单测用 SQLite 的 JDBC 驱动
 * 跑**同一批字符串**，验证「老库升级后行数不变、旧列一个字节都没动、新列是 null」。
 *
 * 只有一条 `ALTER TABLE ADD COLUMN`，**不回填、不改数据**：老行当时发出去的日期/地点没有记录，
 * 任何回填都是猜的；null 正好等于「该轮没有快照」，读取端在该轮不放 reminder，
 * 之后第一条有新快照的回答会补发完整快照。
 */
object MetaReminderMigration {
    /** 列声明必须与 [MessageEntity.metaReminder]（`String?`）在 Room 里生成的一致：可空 TEXT、无默认值。 */
    const val ADD_META_REMINDER = "ALTER TABLE messages ADD COLUMN metaReminder TEXT"

    /** 按执行顺序排好的全部语句。 */
    val STATEMENTS: List<String> = listOf(ADD_META_REMINDER)
}

/** 真实的 7 → 8 迁移：老用户升级时元信息快照一列补上，历史消息一条不丢。 */
val META_REMINDER_MIGRATION_7_8: Migration = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MetaReminderMigration.STATEMENTS.forEach { db.execSQL(it) }
    }
}

/**
 * 数据库定义。
 *
 * version 2：新增会话来源、消息状态/用量/结构化 JSON/归档编号、附件表。
 * version 3：messages.inputTokens / outputTokens 改可空，用来区分「用量未知」与「真 0」。
 *   Room 改列可空只能重建表（SQLite 的 ALTER COLUMN 做不了），所以 3 这一次当时靠破坏性迁移过去。
 * version 4：messages 新增 cacheCreationTokens / cacheReadTokens（同样可空）。
 *   官方累计 token 是 input + cache_creation + cache_read + output 四项之和，不落这两列就永远算不全。
 * version 5：messages 新增 stopReason（可空），用来区分「正常说完」与「被服务端按输出上限截断」。
 * version 6：messages 新增 parentId / selectedChildId 两列 + (sessionId, parentId) 索引，
 *   老数据按 [MessageOrder]（ordinal 为主）回填成一条链。见 [MessageTreeMigration]。
 * version 7：messages 新增 thinkingParts（可空 TEXT），存思考分段边界（段长 + 块号，不重复存正文），
 *   格式见 [encodeThinkingParts]。老行一律 null = 没有边界，读取端降级成整串一段。见 [ThinkingPartsMigration]。
 * version 8：messages 新增 metaReminder（可空 TEXT），存每条回答生成时的元信息快照
 *   （`日期,星期,地点,平台,语言`）。老行一律 null = 该轮没有快照，读取端不在该轮放 reminder。
 *   见 [MetaReminderMigration]。
 *
 * 排序口径不用抬版本号：版式一个字节都没变，只是查出来的顺序变了。已导入的数据也不需要重排——
 * `ordinal` 一直是按归档数组顺序写的，本来就是对的，错的是「拿时间当第一排序键」的那个查询。
 * 唯一会留下坏链的是「在 v6 之前导入、升级时被时间口径回填过」的老库：那时回填把回答串成了提问的父节点。
 * 这类数据靠**重新导入一次**（默认覆盖导入）修好：导入会按归档的 `parent_id` 直接写好
 * `parentId` / `selectedChildId`（含被放弃的分支），不需要为它单独写一个 6 → 7 的迁移去重建整棵树。
 *
 * 从 version 6 起是**真迁移**：5 → 6 由 [MESSAGE_TREE_MIGRATION_5_6] 承担、6 → 7 由
 * [THINKING_PARTS_MIGRATION_6_7] 承担、7 → 8 由 [META_REMINDER_MIGRATION_7_8] 承担，
 * 不再有 fallbackToDestructiveMigration。
 * 1 → 5 之间仍然没有迁移代码：那几版没发布过、也没有要保住的数据，遇到比 5 更老的库会直接报错打不开，
 * 这是刻意的——宁可明确失败，也不要静默把用户的历史消息重建掉。
 */
@Database(
    entities = [SessionEntity::class, MessageEntity::class, AttachmentEntity::class],
    version = 8,
    exportSchema = false,
)
abstract class ChatDb : RoomDatabase() {
    abstract fun sessionDao(): SessionDao
    abstract fun messageDao(): MessageDao
    abstract fun attachmentDao(): AttachmentDao
}
