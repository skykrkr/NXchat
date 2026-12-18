package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * **第三方重打包结构**的整份导入：附件要取到、取不到要计数、类型要按文件头回填。
 *
 * 造的包按下面这份布局（与官方导出包不同的两处就是被测的东西）：
 *
 * | 官方导出包 | 本用例的重打包包 |
 * |---|---|
 * | 图片在 `chat_sessions/{会话ID}_files/{文件ID}_{原文件名}` | 图片在 `files/{会话ID}/{…}`，根目录名被换掉 |
 * | 条目顺序：manifest → 会话 JSON → 索引 → 图片 | 图片排在**会话 JSON 之前**，索引夹在中间 |
 * | 文件名恒为 `{文件ID}_{原文件名}` | 文件名三种写法混着来：去掉 ID、换 ID、保留 ID |
 *
 * 旧实现在这种包上会**一张图都不落地、也不报错**（图片条目先到，回头查「有没有被引用过」时
 * 会话还没读，引用表是空的）——这正是「导入成功但图没了」的现场。现在的要求是：
 *  - 两种布局都要按会话取到附件；
 *  - 真没有对应条目的那一个附件要**计数**（「缺附件 N 个」），不许静默；
 *  - 类型按前 16 字节嗅探回填 MIME 与落盘扩展名，认不出的保持原样并计入「未知类型」。
 */
class RepackedArchiveImportTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ---------- 造包 ----------

    private fun pngBytes(): ByteArray =
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D) +
            "IHDR-placeholder".toByteArray(Charsets.US_ASCII)

    private fun jpegBytes(): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10) +
            "JFIF-placeholder".toByteArray(Charsets.US_ASCII)

    private fun webpBytes(): ByteArray =
        "RIFF".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x24, 0x00, 0x00, 0x00) +
            "WEBPVP8-placeholder".toByteArray(Charsets.US_ASCII)

    /** 认不出类型的图片条目（归档里 `is_image` 为真，内容却不是图片）。 */
    private fun unknownBytes(): ByteArray = "not-an-image-at-all".toByteArray(Charsets.US_ASCII)

    private fun zipOf(entries: List<Pair<String, ByteArray>>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            for ((name, content) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(content)
                out.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun indexJson(): ByteArray = """
        [{"id":"s1","title":"重打包会话","pinned":false,"message_count":1,
          "inserted_at":"2024-01-01T00:00:00Z","updated_at":"2024-01-02T00:00:00Z"},
         {"id":"s2","title":"另一条","pinned":false,"message_count":1,
          "inserted_at":"2024-01-01T00:00:00Z","updated_at":"2024-01-02T00:00:00Z"}]
    """.trimIndent().toByteArray(Charsets.UTF_8)

    /**
     * 一条提问带六个图片引用，分别覆盖五种「怎么取」：
     * f1 去掉 ID 前缀、f2 目录变了名字没变、f3/f4 没写 export_path、f5 真的没有条目、f6 换了 ID 前缀。
     */
    private fun sessionJson(): ByteArray = """
        {
          "id": "s1",
          "title": "重打包会话",
          "pinned": false,
          "current_message_id": 1,
          "inserted_at": "2024-01-01T00:00:00Z",
          "updated_at": "2024-01-02T00:00:00Z",
          "messages": [
            {
              "id": 1, "parent_id": null, "role": "USER", "status": "FINISHED",
              "thinking_enabled": false, "search_enabled": false,
              "accumulated_token_usage": 0, "inserted_at": "2024-01-01T00:00:00Z",
              "fragments": [
                {"type": "FILE", "files": [
                  {"id": "f1", "file_name": "a", "file_size": 24, "is_image": true,
                   "export_path": "chat_sessions/s1_files/f1_a", "inserted_at": "2024-01-01T00:00:00Z"},
                  {"id": "f2", "file_name": "shot.png", "file_size": 16, "is_image": true,
                   "export_path": "chat_sessions/s1_files/zzz_shot.png", "inserted_at": "2024-01-01T00:00:00Z"},
                  {"id": "f3", "file_name": "c.webp", "file_size": 20, "is_image": true,
                   "export_path": null, "inserted_at": "2024-01-01T00:00:00Z"},
                  {"id": "f4", "file_name": "odd.bin", "file_size": 18, "is_image": true,
                   "export_path": null, "inserted_at": "2024-01-01T00:00:00Z"},
                  {"id": "f5", "file_name": "q.png", "file_size": 9, "is_image": true,
                   "export_path": "chat_sessions/s1_files/f5_q.png", "inserted_at": "2024-01-01T00:00:00Z"},
                  {"id": "f6", "file_name": "b.png", "file_size": 24, "is_image": true,
                   "export_path": null, "inserted_at": "2024-01-01T00:00:00Z"}
                ]},
                {"type": "REQUEST", "content": "带了六张图"}
              ]
            }
          ]
        }
    """.trimIndent().toByteArray(Charsets.UTF_8)

    private fun secondSessionJson(): ByteArray = """
        {
          "id": "s2",
          "title": "另一条",
          "pinned": false,
          "current_message_id": 1,
          "inserted_at": "2024-01-01T00:00:00Z",
          "updated_at": "2024-01-02T00:00:00Z",
          "messages": [
            {
              "id": 1, "parent_id": null, "role": "USER", "status": "FINISHED",
              "thinking_enabled": false, "search_enabled": false,
              "accumulated_token_usage": 0, "inserted_at": "2024-01-01T00:00:00Z",
              "fragments": [{"type": "REQUEST", "content": "没有附件"}]
            }
          ]
        }
    """.trimIndent().toByteArray(Charsets.UTF_8)

    /**
     * 重打包包：manifest 仍然第一个（读取端的硬要求），其余顺序故意与标准包不同——
     * 图片全部排在会话 JSON 之前，索引夹在中间。
     */
    private fun repackedZip(): ByteArray = zipOf(
        listOf(
            MANIFEST_PATH to """{"export_format_version":3}""".toByteArray(Charsets.UTF_8),
            // 五个真图片条目，文件名三种写法（去掉 ID / 换 ID / 保留官方 ID + 原文件名）
            "files/s1/a" to pngBytes(),
            "files/s1/zzz_shot.png" to jpegBytes(),
            "files/s1/f3_c.webp" to webpBytes(),
            "files/s1/odd.bin" to unknownBytes(),
            "files/s1/prefix9_b.png" to pngBytes(),
            INDEX_PATH to indexJson(),
            sessionPath("s1") to sessionJson(),
            sessionPath("s2") to secondSessionJson(),
        ),
    )

    private fun read(objectsDir: File?, onProgress: ((ImportProgress) -> Unit)? = null): PlannedArchive =
        repackedZip().inputStream().use { ArchiveImporter.read(it, objectsDir, onProgress) }

    private fun attachmentOf(planned: PlannedArchive, fileId: String) =
        planned.attachments.single { it.id == "$fileId@s1" }

    // ---------- 断言 ----------

    @Test
    fun 重打包结构_图片排在会话JSON之前也要全部取到() {
        val objectsDir = temp.newFolder("objects")
        val planned = read(objectsDir)

        assertEquals("两个会话都要进来", 2, planned.sessions.size)
        assertEquals("六条附件元数据", 6, planned.attachments.size)
        assertEquals("五个真条目都落地", 5, planned.writtenImageCount)
        assertEquals("只有 f5 真的没有条目", 1, planned.missingAttachmentCount)
        assertEquals("越界条目为 0", 0, planned.rejectedEntryCount)
        assertEquals("odd.bin 认不出类型", 1, planned.unknownImageTypeCount)

        // 每个附件各自怎么取到的，逐一钉住
        assertEquals("f1 去掉了 ID 前缀，按 file_name 取到", "image/png", attachmentOf(planned, "f1").mimeType)
        assertEquals("f2 目录变了、文件名没变", "image/jpeg", attachmentOf(planned, "f2").mimeType)
        assertEquals("f3 没有 export_path，靠官方命名规则取到", "image/webp", attachmentOf(planned, "f3").mimeType)
        assertEquals("f4 类型未知：MIME 留空，不猜", "", attachmentOf(planned, "f4").mimeType)
        assertEquals("f6 换了 ID 前缀也能取到", "image/png", attachmentOf(planned, "f6").mimeType)
        assertNull("f5 取不到就是取不到，本地路径为空", attachmentOf(planned, "f5").localPath)
    }

    @Test
    fun 重打包结构_扩展名按文件头回填且只落在本会话目录里() {
        val objectsDir = temp.newFolder("objects")
        val planned = read(objectsDir)

        // 条目名 "a" 没有扩展名 → 落成 a.png；"zzz_shot.png" 内容是 JPEG → 落成 …shot.jpg
        val f1 = File(attachmentOf(planned, "f1").localPath!!)
        assertEquals("a.png", f1.name)
        assertTrue("f1 落盘内容要与条目逐字节相同", f1.readBytes().contentEquals(pngBytes()))
        assertEquals("zzz_shot.jpg", File(attachmentOf(planned, "f2").localPath!!).name)
        assertEquals("f3_c.webp", File(attachmentOf(planned, "f3").localPath!!).name)
        assertEquals("odd.bin", File(attachmentOf(planned, "f4").localPath!!).name)

        // 重打包布局一律拍平到本会话的图片目录：目录名不再相信归档里的写法
        val sessionDir = File(objectsDir, "chat_sessions/s1_files").canonicalPath
        val landed = planned.attachments.mapNotNull { it.localPath }.map { File(it).canonicalPath }
        assertEquals("落地文件数", 5, landed.size)
        assertTrue(
            "所有落地文件都必须在 chat_sessions/s1_files/ 之下：$landed",
            landed.all { it.startsWith(sessionDir + File.separator) },
        )
    }

    @Test
    fun 进度按会话上报_先报总数再逐个推进() {
        val objectsDir = temp.newFolder("objects")
        val reports = ArrayList<ImportProgress>()
        read(objectsDir) { reports += it }

        assertTrue("至少要报一次进度", reports.isNotEmpty())
        assertEquals("开始时报 0 / 总数", ImportProgress(0, 2), reports.first())
        assertEquals("结束时报全部", ImportProgress(2, 2), reports.last())
        assertEquals("两个会话各报一次", listOf(0, 1, 2), reports.map { it.processed })
        assertTrue(
            "进度只许单调前进：$reports",
            reports.zipWithNext().all { (left, right) -> right.processed >= left.processed },
        )
        assertEquals("走完是 100%", 100, reports.last().percent)
    }

    @Test
    fun 不落盘时就不判缺失_只解析元数据() {
        // 只解析元数据（objectsDir 为空）时没有「取不到」这个动作：计数保持 0，本地路径全空
        val planned = read(null)

        assertEquals(6, planned.attachments.size)
        assertEquals(0, planned.writtenImageCount)
        assertEquals(0, planned.missingAttachmentCount)
        assertEquals(0, planned.unknownImageTypeCount)
        assertTrue(planned.attachments.all { it.localPath == null })
    }
}
