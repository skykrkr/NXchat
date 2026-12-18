package com.namezx.nxchat.ui.chat

import androidx.compose.runtime.mutableStateMapOf

/**
 * 一条消息里的一个附件，供消息气泡渲染。
 *
 * 为什么只有渲染要的字段：气泡需要的是「画缩略图还是画文件卡」，不需要 file_id、
 * token 用量这些。上传凭据留在 ViewModel 里，界面拿不到也就泄不出去。
 */
data class AttachmentPreview(
    val fileName: String,
    val fileSize: Long,
    val isImage: Boolean,
    /** 本地副本绝对路径；为 null 表示这份附件只剩元数据（如导入的归档没带原件）。 */
    val localPath: String?,
)

/**
 * 消息 ID → 附件预览的索引。
 *
 * 为什么需要这么一层：渲染单元（ChatUnits.kt）只拿到 [com.namezx.nxchat.data.db.MessageEntity]，
 * 而消息列表组件（ChatMessageList.kt）已经定死 `UserUnit(unit.m)` 的调用形态，
 * 改不动也不该改。用一份 Compose 快照状态把「消息 → 附件」放在中间，
 * 气泡自己去问，两边都不用改签名。
 *
 * 状态是 Compose 的 mutableStateMap：ViewModel 一更新，用到它的气泡就重组，
 * 不需要额外的通知机制。
 */
internal object AttachmentPreviews {

    private val byMessage = mutableStateMapOf<String, List<AttachmentPreview>>()

    /** 整批替换（按会话的 attachments 流每次全量推进来）。 */
    fun set(index: Map<String, List<AttachmentPreview>>) {
        byMessage.clear()
        byMessage.putAll(index)
    }

    /** 取某条消息的附件；没有就返回空列表，调用点不用判空。 */
    fun of(messageId: String): List<AttachmentPreview> = byMessage[messageId].orEmpty()
}
