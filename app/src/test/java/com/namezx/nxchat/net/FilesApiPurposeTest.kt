package com.namezx.nxchat.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 上传时 `purpose` 的选择规则。
 *
 * 依据上游网页前端 `src/services/attachments.ts:getUploadPurpose`：
 * 图片**不发**这个字段，PDF / Word / PPT 要服务端做版面解析用 `rich_layout_recognition`，
 * 其余用 `user_data`。发错不会报错，只会让服务端按纯文本处理 PDF，用户看到的是「它好像没看懂这份文档」。
 */
class FilesApiPurposeTest {

    @Test
    fun `图片不发 purpose`() {
        assertNull(FilesApi.purposeFor("photo.jpg", isImage = true))
        // 扩展名不是图片时以 isImage 为准：界面判过 MIME，这里只认结论
        assertNull(FilesApi.purposeFor("noext", isImage = true))
    }

    @Test
    fun `需要版面解析的文档用 rich_layout_recognition`() {
        listOf("a.pdf", "b.doc", "c.docx", "d.ppt", "e.pptx", "UPPER.PDF").forEach { name ->
            assertEquals(name, FilesApi.PURPOSE_RICH_LAYOUT, FilesApi.purposeFor(name, isImage = false))
        }
    }

    @Test
    fun `其余文档用 user_data`() {
        listOf("notes.txt", "code.py", "sheet.xlsx", "book.epub", "unknown").forEach { name ->
            assertEquals(name, FilesApi.PURPOSE_USER_DATA, FilesApi.purposeFor(name, isImage = false))
        }
    }

    @Test
    fun `大小上限按 purpose 分两档`() {
        val mb = 1024L * 1024
        assertEquals(32 * mb, FilesApi.maxBytesFor("notes.txt", isImage = false))
        assertEquals(64 * mb, FilesApi.maxBytesFor("a.pdf", isImage = false))
        // 图片走 64MB 那一档（上游 getMaxSizeMB 里只有 user_data 才降到 32MB）
        assertEquals(64 * mb, FilesApi.maxBytesFor("photo.png", isImage = true))
    }

    @Test
    fun `扩展名取法`() {
        assertEquals("pdf", FilesApi.extensionOf("a.PDF"))
        assertEquals("", FilesApi.extensionOf("noext"))
        assertEquals("", FilesApi.extensionOf(".hidden"))
        assertEquals("tar", FilesApi.extensionOf("a.tar"))
    }

    @Test
    fun `测试版开关取值与官方一致`() {
        // 引用 Files API 的 file_id 必须带这个头，值写错服务端不认
        assertEquals("files-api-2025-04-14", FilesApi.FILES_BETA)
    }
}
