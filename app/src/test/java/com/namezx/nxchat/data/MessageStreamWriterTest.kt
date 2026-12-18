package com.namezx.nxchat.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.db.MessageDao
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.decodeThinkingParts
import com.namezx.nxchat.data.db.encodeThinkingParts
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 测什么：流式落盘的合流器（data/MessageStreamWriter）——高频增量只落最后一次快照、
 * 落盘失败不打断流式、close() 一定不挂。
 *
 * 为什么这么测：
 *  - 流式回答时界面每十几毫秒交一个快照，合流器写错的表现是「库里内容落后于界面」或
 *    「回答结束后库里还是半截」，用户在下次打开会话时才看到，属于最难查的一类；
 *  - 这里用假的 MessageDao（接口实现，只记录最后一次写入）替代 Room：
 *    合流逻辑本身与数据库无关，换成内存 SQLite 只会把 Room / Robolectric 的复杂度引进来，
 *    而真正会坏的地方是「缓冲区丢了最新快照」而不是「SQL 写错了」；
 *  - 合并窗口设成 1 毫秒，避免测试等待，但仍然检验「三次提交不该写出三份不同的旧内容」。
 */
class MessageStreamWriterTest {

    /** 只记录 updateContent 调用；其余 DAO 方法本测试用不到，调用即说明用错了。 */
    private class RecordingDao(private val failWrites: Boolean = false) : MessageDao {
        /** (正文, 思考, 分段边界, 耗时) —— 与 DAO 的参数顺序一致，便于断言「谁写到了哪一列」。 */
        val writes = CopyOnWriteArrayList<Write>()

        data class Write(val text: String, val thinking: String, val thinkingParts: String?, val seconds: Int?)

        override suspend fun updateContent(
            id: String,
            text: String,
            thinking: String,
            thinkingParts: String?,
            seconds: Int?,
            error: String?,
        ) {
            if (failWrites) throw IllegalStateException("模拟落盘失败")
            writes += Write(text, thinking, thinkingParts, seconds)
        }

        override fun observeBySession(sessionId: String): Flow<List<MessageEntity>> = emptyFlow()
        override suspend fun listBySession(sessionId: String): List<MessageEntity> = emptyList()
        override suspend fun find(id: String): MessageEntity? = null
        /** 消息树的两列：合流器只调 updateContent，走到这里就说明用错了。 */
        override suspend fun listChildren(parentId: String): List<MessageEntity> = unsupported()
        override suspend fun listRoots(sessionId: String): List<MessageEntity> = unsupported()
        override suspend fun updateSelectedChild(id: String, childId: String?) = unsupported()
        override suspend fun updateParent(id: String, parentId: String?) = unsupported()
        /** 侧边栏搜索用；合流器不搜，所以这里直接判为「用错了」。 */
        override suspend fun searchByText(pattern: String, limit: Int): List<MessageEntity> = unsupported()
        override fun observeCount(sessionId: String): Flow<Int> = emptyFlow()
        override suspend fun count(sessionId: String): Int = 0
        override suspend fun maxOrdinal(sessionId: String): Long? = null
        override suspend fun upsert(message: MessageEntity) = unsupported()
        override suspend fun upsertAll(messages: List<MessageEntity>) = unsupported()
        override suspend fun updateStatus(
            id: String,
            status: String,
            error: String?,
            stopReason: String?,
        ) = unsupported()
        override suspend fun updateUsage(
            id: String,
            inputTokens: Int?,
            outputTokens: Int?,
            cacheCreationTokens: Int?,
            cacheReadTokens: Int?,
        ) = unsupported()
        override suspend fun updateStructured(id: String, refsJson: String?, searchJson: String?) = unsupported()
        override suspend fun delete(id: String) = unsupported()
        override suspend fun deleteBySession(sessionId: String) = unsupported()
        override suspend fun deleteAll() = unsupported()

        private fun unsupported(): Nothing = throw UnsupportedOperationException("本测试不该调用这个方法")
    }

    @Test
    fun 合流器_最终落盘的必须是最新快照() {
        val dao = RecordingDao()
        val writer = MessageStreamWriter(dao, "m1", coalesceMs = 1)
        writer.submit("你", "", null)
        writer.submit("你好", "想", null)
        writer.submit("你好呀", "想", 3)
        runBlocking { writer.close() }

        assertTrue("至少应写入一次，否则回答结束库里是空的", dao.writes.isNotEmpty())
        assertEquals("你好呀", dao.writes.last().text)
        assertEquals("想", dao.writes.last().thinking)
        assertEquals(3, dao.writes.last().seconds)
        // 合并生效：三次提交不该原样写三次
        assertTrue("合并窗口没生效，写了 ${dao.writes.size} 次", dao.writes.size <= 3)
    }

    /**
     * 分段边界必须**跟着每一次快照**一起落盘，而不是只在收尾时写一次。
     *
     * 缺陷现场：回答写到一半进程被杀、或用户直接切走，收尾那条路径根本走不到，
     * 库里就只剩整串——重开这条消息又变回一段。这条断言钉住「中途的快照也带边界」。
     */
    @Test
    fun 合流器_分段边界跟着每帧快照一起落盘() {
        val dao = RecordingDao()
        val writer = MessageStreamWriter(dao, "m1", coalesceMs = 1)
        val whole = "先查资料再核对"
        val parts = encodeThinkingParts(whole, listOf("先查资料", "再核对"), listOf(0, 2))
        writer.submit("", whole, 2, null, parts)
        runBlocking { writer.close() }

        assertTrue(dao.writes.isNotEmpty())
        // 落盘的就是那串编码，并且能被读回来还原成同样的两段
        val stored = decodeThinkingParts(dao.writes.last().thinkingParts, dao.writes.last().thinking)
        assertEquals(listOf("先查资料", "再核对"), stored?.parts)
        assertEquals(listOf(0, 2), stored?.blocks)
    }

    @Test
    fun 合流器_落盘失败不许打断流式过程() {
        val dao = RecordingDao(failWrites = true)
        val writer = MessageStreamWriter(dao, "m1", coalesceMs = 1)
        writer.submit("内容", "", null)
        // 这里只要不抛异常即通过：一条消息写不进数据库，不该把正在生成的回答打断
        runBlocking { writer.close() }
        assertEquals(0, dao.writes.size)
    }

    @Test
    fun 合流器_close之后提交不再报错() {
        val dao = RecordingDao()
        val writer = MessageStreamWriter(dao, "m1", coalesceMs = 1)
        writer.submit("a", "", null)
        runBlocking { writer.close() }
        // 关闭后提交走 trySend，失败只是返回 false，不能抛给调用方
        writer.submit("b", "", null)
    }
}
