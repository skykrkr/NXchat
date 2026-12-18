package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 测什么：发送前托盘里一个附件整块能做什么，按状态与类型分派。
 *
 * 为什么值得测：成功态的文档卡片不可点，点它无反应、无提示；
 * 失败/停止态点卡片仍是重试上传；只有图片可以点开全屏预览；上传中不可点。
 * 这些分支只在界面上靠手点才能分辨，抽成纯函数后就能被机器判。
 */
class AttachmentChipActionTest {

    private val uploaded = UploadState.Uploaded("file-id")
    private val failed = UploadState.Failed("上传失败")

    @Test
    fun `已上传文档没有点击动作`() {
        // 本地副本在不在都不该可点：文档成功态就是静态卡片
        assertEquals(AttachmentChipAction.None, attachmentChipAction(uploaded, isImage = false, localFileExists = true))
        assertEquals(AttachmentChipAction.None, attachmentChipAction(uploaded, isImage = false, localFileExists = false))
    }

    @Test
    fun `已上传图片本地副本还在时全屏预览`() {
        assertEquals(AttachmentChipAction.Preview, attachmentChipAction(uploaded, isImage = true, localFileExists = true))
    }

    @Test
    fun `已上传图片副本缺失时不预览`() {
        assertEquals(AttachmentChipAction.None, attachmentChipAction(uploaded, isImage = true, localFileExists = false))
    }

    @Test
    fun `失败态点卡片重试上传_文档与图片一致`() {
        assertEquals(AttachmentChipAction.Retry, attachmentChipAction(failed, isImage = false, localFileExists = true))
        assertEquals(AttachmentChipAction.Retry, attachmentChipAction(failed, isImage = true, localFileExists = true))
    }

    @Test
    fun `上传中文档与图片都不可点`() {
        assertEquals(AttachmentChipAction.None, attachmentChipAction(UploadState.Uploading, isImage = false, localFileExists = true))
        assertEquals(AttachmentChipAction.None, attachmentChipAction(UploadState.Uploading, isImage = true, localFileExists = true))
    }
}
