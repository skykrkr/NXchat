package com.namezx.nxchat.ui.chat

import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.net.ChatMessage
import com.namezx.nxchat.net.FileBlockParam
import com.namezx.nxchat.net.ROLE_LATEST_REMINDER
import com.namezx.nxchat.net.ROLE_USER

/**
 * 把「当前路径上的候选消息 + 本轮回答的快照」重建成真正发出去的 messages。
 *
 * 元信息走一条独立的 `latest_reminder` 角色消息，**不进 system、也不贴进用户正文**：
 *  - 每一轮（一条提问 + 它的回答）有自己的快照，存在回答行的 `metaReminder` 上；
 *  - 按轮次顺序重放：该轮快照非空、且（前面还没发过快照 或 与上一次发出的快照不同）时，
 *    在该轮提问**正前方**插一条 `ChatMessage(ROLE_LATEST_REMINDER, 快照)`，然后才是提问原文与回答；
 *  - 快照相同不重复发；变化过、后来又变回旧值也要发（比较的是「上一次发出的那条」）；
 *  - 没有快照的轮次（迁移前的老行、官方归档或旧版自产归档导入的行）不放 reminder，也不重置「上一次发出的快照」；
 *    之后第一条有快照的新回答会因「与上一次不同 / 还没发过」而补发一条完整快照；
 *  - 当前这一轮（本轮提问）的快照由调用方通过 [currentSnapshot] 传入：发送与编辑提问是本轮新回答
 *    刚算出的快照，重新生成是新版本的快照，继续生成是被续写回答原有的快照。
 *
 * 为什么这样最稳：
 *  1. **确定性**：历史只由库里的路径与快照决定，不读内存、不看当下时间；重启、切会话、切版本、
 *     重新生成后重放出的旧消息逐字不变；
 *  2. **纯追加**：历史轮次的提醒位置与内容只取决于它自己的快照，新一轮只在末尾追加（提醒 + 提问），
 *     不会改写前面的字节，前缀缓存能一路接上；
 *  3. **不产生孤立提醒**：提醒只在某条提问被保留进上下文时紧贴它之前插入；该轮被
 *     [contextMessages] 整轮过滤掉（空正文、回答未正常结束等）时，它的快照不会漏到别处。
 *
 * 纯函数、不碰数据库：附件块与消息过滤都用参数传入（[contextMessages] 管过滤），单测直接喂行即可。
 *
 * @param rows 当前可见路径上的候选消息，按会话稳定顺序；本轮提问是最后一条，且必须是 user 行
 * @param attachedIds 挂了附件的消息 id（这些消息即使正文为空也保留为上下文）
 * @param currentSnapshot 本轮回答的元信息快照；null＝本轮没有快照（老回答继续生成、旧会话等）
 * @param filesOf 取某条消息的附件块；默认无附件
 */
internal fun replayRequestMessages(
    rows: List<MessageEntity>,
    attachedIds: Set<String>,
    currentSnapshot: String?,
    filesOf: (MessageEntity) -> List<FileBlockParam> = { emptyList() },
): List<ChatMessage> {
    val context = contextMessages(rows, attachedIds)
    // 本轮提问只认 rows 的最后一条提问：它没有回答行在 context 里，快照单独由 currentSnapshot 给出。
    val currentQuestionId = rows.lastOrNull()?.takeIf { it.role == ROLE_USER }?.id
    val out = ArrayList<ChatMessage>(context.size + 2)
    // 上一次真正发出去的快照；null＝前面还没发过（或只有无快照的旧轮次）。
    var previous: String? = null
    var i = 0
    while (i < context.size) {
        val row = context[i]
        if (row.role != ROLE_USER) {
            // 没有紧邻提问的回答（孤立回答，或它的提问被过滤掉了）：原样带回，不放 reminder。
            out += ChatMessage(row.role, row.text, filesOf(row))
            i += 1
            continue
        }
        // 这一轮的回答 = context 里紧跟在提问后、父指针指向这条提问的 assistant。
        // 不能只按「下一条是 assistant」认：前面的回答被过滤掉时，下一条 assistant 可能属于更后面的提问。
        val reply = context.getOrNull(i + 1)?.takeIf { it.role == "assistant" && it.parentId == row.id }
        val snapshot = (
            if (row.id == currentQuestionId) currentSnapshot else reply?.metaReminder
            ).orEmpty().trim()
        if (snapshot.isNotEmpty() && snapshot != previous) {
            out += ChatMessage(ROLE_LATEST_REMINDER, snapshot)
            previous = snapshot
        }
        out += ChatMessage(ROLE_USER, row.text, filesOf(row))
        if (reply != null) {
            out += ChatMessage(reply.role, reply.text, filesOf(reply))
            i += 2
        } else {
            i += 1
        }
    }
    return out
}
