package com.namezx.nxchat.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.namezx.nxchat.data.db.MessageDao

/**
 * 流式落盘的合流器。
 *
 * 为什么要它：界面每 16ms 拿一次增量，若每次增量都写库，一秒就是六十多次事务，
 * 主线程的读取流会被反复打断，写放大也很可观。
 * 做法是缓冲区只保留「最新快照」（Channel.CONFLATED），写库协程写完一次等一个合并窗口，
 * 窗口内到达的所有快照被后面的覆盖掉——数据库最终落盘的永远是最新内容，中间状态本来也没人要。
 *
 * 副作用需要知道：进程被杀死时最多丢一个合并窗口（默认 60ms）内的增量；
 * 这比每帧写库换来的一致性并不差，因为流式内容在下一帧就会被完整覆盖。
 */
class MessageStreamWriter internal constructor(
    private val dao: MessageDao,
    private val messageId: String,
    private val coalesceMs: Long = 60L,
) {
    private data class Snapshot(
        val text: String,
        val thinking: String,
        /** 思考分段边界的落盘编码；null = 这一帧还拿不到分段（见 `encodeThinkingParts`）。 */
        val thinkingParts: String?,
        val seconds: Int?,
        val error: String?,
    )

    private val channel = Channel<Snapshot>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val finished = CompletableDeferred<Unit>()

    init {
        scope.launch {
            try {
                for (snapshot in channel) {
                    // 正文、思考、分段边界一条语句写：分开写会出现「正文是新的、边界是旧的」，
                    // 那一刻重开会话会按旧边界切新正文。
                    dao.updateContent(
                        messageId,
                        snapshot.text,
                        snapshot.thinking,
                        snapshot.thinkingParts,
                        snapshot.seconds,
                        snapshot.error,
                    )
                    // 写完再等一个窗口：让窗口内的新快照合并掉，避免逐条写。
                    delay(coalesceMs)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 落盘失败不向流式过程抛：一条消息写不进去不该打断正在生成的回答。
            } finally {
                finished.complete(Unit)
            }
        }
    }

    /**
     * 提交最新快照；不挂起、不排队，超高频调用只会覆盖上一条。
     *
     * [thinkingParts] 跟着 [thinking] 一起提交（不是只在收尾时写一次）：
     * 进程被杀死或用户直接切走时，收尾那条路径可能根本走不到，
     * 想让「回答写到一半就断掉」的消息也保住分段，就得每帧都带上。
     */
    fun submit(
        text: String,
        thinking: String,
        seconds: Int?,
        error: String? = null,
        thinkingParts: String? = null,
    ) {
        channel.trySend(Snapshot(text, thinking, thinkingParts, seconds, error))
    }

    /** 结束流式：把缓冲区剩余快照写完再返回，调用方随后可以放心读最新值。 */
    suspend fun close() {
        channel.close()
        finished.await()
        scope.cancel()
    }
}
