package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.data.db.SessionSource
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 测什么：归档导入的解析层（data/archive/ArchiveImporter.read）——把一份 ZIP 读成待写库的
 * 会话 / 消息 / 附件，以及各种坏归档要被拒绝。
 *
 * 为什么这么测：
 *  - 归档是用户数据的唯一进出口，导入错的后果是「数据被写坏且看不出来」，比崩溃更糟；
 *  - 解析层本身不碰数据库（PlannedArchive 只是纯数据），所以能在纯 JVM 里跑：
 *    自己按官方 schema 造最小 ZIP，断言条数与字段，既不需要真机也不需要网络；
 *  - 写库那一步（Repository.importArchive）要 Room，见 ChatRepositoryRoomTest 的说明。
 *
 * 造样本的方式：ZIP 条目顺序有语义（manifest.json 必须是第一个），所以按顺序写，
 * 不用随机访问的 ZipFile。
 */
class ArchiveImporterTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ---------- 造样本 ----------

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            for ((name, content) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun zipWithImage(
        sessionJson: String,
        imagePath: String,
        imageBytes: ByteArray,
    ): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            out.putNextEntry(ZipEntry(MANIFEST_PATH))
            out.write("""{"export_format_version":3}""".toByteArray(Charsets.UTF_8))
            out.closeEntry()
            out.putNextEntry(ZipEntry(sessionPath("s1")))
            out.write(sessionJson.toByteArray(Charsets.UTF_8))
            out.closeEntry()
            out.putNextEntry(ZipEntry(imagePath))
            out.write(imageBytes)
            out.closeEntry()
            out.putNextEntry(ZipEntry(INDEX_PATH))
            out.write(indexJson("s1", "测试会话", 1).toByteArray(Charsets.UTF_8))
            out.closeEntry()
        }
        return bytes.toByteArray()
    }

    private fun indexJson(id: String, title: String, messageCount: Int): String =
        """[{"id":"$id","title":"$title","pinned":false,"message_count":$messageCount,
            "inserted_at":"2024-01-01T00:00:00Z","updated_at":"2024-01-02T00:00:00Z"}]"""

    /** 一问一答的最小会话：USER(id=1) → ASSISTANT(id=2)，含思考片段。 */
    private fun sessionJson(
        id: String = "s1",
        title: String? = "测试会话",
        currentMessageId: Long = 2,
    ): String {
        val titleField = if (title == null) "null" else "'$title'".replace('\'', '"')
        return """
        {
          "id": "$id",
          "title": $titleField,
          "pinned": false,
          "current_message_id": $currentMessageId,
          "inserted_at": "2024-01-01T00:00:00Z",
          "updated_at": "2024-01-02T00:00:00Z",
          "messages": [
            {
              "id": 1, "parent_id": null, "role": "USER", "status": "FINISHED",
              "thinking_enabled": false, "search_enabled": false,
              "accumulated_token_usage": 0, "inserted_at": "2024-01-01T00:00:00Z",
              "fragments": [{"type": "REQUEST", "content": "你好"}]
            },
            {
              "id": 2, "parent_id": 1, "role": "ASSISTANT", "status": "FINISHED",
              "thinking_enabled": true, "search_enabled": false,
              "accumulated_token_usage": 42, "inserted_at": "2024-01-02T00:00:00Z",
              "fragments": [
                {"type": "THINK", "content": "先想", "elapsed_secs": 2.5},
                {"type": "RESPONSE", "content": "你好呀"}
              ]
            }
          ]
        }
        """.trimIndent()
    }

    private fun read(bytes: ByteArray, objectsDir: java.io.File? = null): PlannedArchive =
        bytes.inputStream().use { ArchiveImporter.read(it, objectsDir) }

    private fun epochMillis(iso: String): Long = java.time.Instant.parse(iso).toEpochMilli()

    // ---------- 正常导入 ----------

    @Test
    fun 最小归档_会话数与消息数正确() {
        val planned = read(
            zip(
                MANIFEST_PATH to """{"export_format_version":3}""",
                sessionPath("s1") to sessionJson(),
                INDEX_PATH to indexJson("s1", "测试会话", 2),
            ),
        )
        assertEquals(3, planned.formatVersion)
        assertEquals(1, planned.sessions.size)
        assertEquals(2, planned.messages.size)
        assertEquals(0, planned.skippedFragmentCount)
    }

    @Test
    fun 最小归档_标题来源时间都要正确() {
        val session = read(
            zip(
                MANIFEST_PATH to """{"export_format_version":3}""",
                sessionPath("s1") to sessionJson(),
                INDEX_PATH to indexJson("s1", "测试会话", 2),
            ),
        ).sessions.single()

        assertEquals("s1", session.id)
        assertEquals("测试会话", session.title)
        // 归档的置顶状态本来就不在导出范围内，导入一律不置顶
        assertEquals(false, session.pinned)
        // 来源必须标成 imported，界面才能把导入数据整体识别出来
        assertEquals(SessionSource.IMPORTED, session.source)
        assertEquals(epochMillis("2024-01-01T00:00:00Z"), session.createdAt)
        // updated_at 晚于最后一条消息，取归档里的值
        assertEquals(epochMillis("2024-01-02T00:00:00Z"), session.updatedAt)
    }

    @Test
    fun 最小归档_一问一答的正文思考顺序都对得上() {
        val messages = read(
            zip(
                MANIFEST_PATH to """{"export_format_version":3}""",
                sessionPath("s1") to sessionJson(),
                INDEX_PATH to indexJson("s1", "测试会话", 2),
            ),
        ).messages

        assertEquals(listOf("arc-s1-1", "arc-s1-2"), messages.map { it.id })
        assertEquals(listOf("user", "assistant"), messages.map { it.role })

        val user = messages[0]
        assertEquals("你好", user.text)
        assertEquals(0L, user.ordinal)
        assertEquals(MessageStatus.FINISHED, user.status)

        val assistant = messages[1]
        assertEquals("你好呀", assistant.text)
        assertEquals("先想", assistant.thinking)
        // elapsed_secs 是小数，本地只有一个整数位，四舍五入到 3 秒
        assertEquals(3, assistant.thinkingSeconds)
        assertEquals(1L, assistant.ordinal)
        assertNull(assistant.error)
        // 归档只有「沿分支累计的 token」，落在输出列属近似值
        assertEquals(42, assistant.outputTokens)
        // 归档编号要留着，导出时才能重建同一棵消息树
        assertEquals(1L, assistant.archiveParentId)
    }

    @Test
    fun 标题为null的会话_本地落成空串由界面显示新对话() {
        val session = read(
            zip(
                MANIFEST_PATH to """{"export_format_version":3}""",
                sessionPath("s1") to sessionJson(title = null),
                INDEX_PATH to indexJson("s1", "x", 2),
            ),
        ).sessions.single()
        assertEquals("", session.title)
    }

    @Test
    fun 账户条目读到即忽略_不影响导入() {
        val planned = read(
            zip(
                MANIFEST_PATH to """{"export_format_version":3}""",
                USER_PATH to """{"id":"u1","name":"谁"}""",
                sessionPath("s1") to sessionJson(),
                INDEX_PATH to indexJson("s1", "测试会话", 2),
            ),
        )
        assertEquals(1, planned.sessions.size)
    }

    @Test
    fun 坏的片段只丢自己_其余片段照常导入且计数为1() {
        val json = sessionJson().replace(
            """{"type": "THINK", "content": "先想", "elapsed_secs": 2.5},""",
            """{"type": "完全没见过的片段类型", "content": "x"},""",
        )
        val planned = read(
            zip(
                MANIFEST_PATH to """{"export_format_version":3}""",
                sessionPath("s1") to json,
                INDEX_PATH to indexJson("s1", "测试会话", 2),
            ),
        )
        assertEquals(1, planned.skippedFragmentCount)
        // 正文片段没被牵连
        assertEquals("你好呀", planned.messages[1].text)
        assertEquals("", planned.messages[1].thinking)
    }

    @Test
    fun 被引用的图片条目要落地并回填本地路径() {
        val dir = temp.newFolder("objects")
        val json = sessionJson().replace(
            """{"type": "REQUEST", "content": "你好"}""",
            """{"type": "FILE", "files": [{"id": "f1", "file_name": "a.png", "file_size": 3,
               "is_image": true, "export_path": "chat_sessions/s1_files/f1_a.png",
               "inserted_at": "2024-01-01T00:00:00Z"}]},""" +
                """{"type": "REQUEST", "content": "你好"}""",
        )
        val planned = read(
            zipWithImage(json, "chat_sessions/s1_files/f1_a.png", byteArrayOf(1, 2, 3)),
            dir,
        )

        assertEquals(1, planned.writtenImageCount)
        assertEquals(1, planned.attachments.size)
        val attachment = planned.attachments.single()
        assertEquals("f1@s1", attachment.id)
        assertEquals("arc-s1-1", attachment.messageId)
        assertEquals("a.png", attachment.fileName)
        assertEquals(true, attachment.isImage)
        val localPath = attachment.localPath
        assertNotNull("图片被引用就应该落盘并回填路径", localPath)
        assertEquals(listOf<Byte>(1, 2, 3), java.io.File(localPath!!).readBytes().toList())
    }

    /**
     * 安全：越界条目必须被拒。
     *
     * `chat_sessions/s1_files/../../evil.png` 规范化之后落在图片根目录之外。归档来自外部，
     * 这类条目名是典型的路径穿越（可覆盖用户任意可写文件），所以：不落盘、不回填本地路径，
     * 只计数；并且**不中止整份导入**——一个坏条目不该让别人给的好数据也导不进来。
     */
    @Test
    fun 拒绝_图片条目越界不得写到图片目录之外() {
        val dir = temp.newFolder("objects")
        val escape = "chat_sessions/s1_files/../../evil.png"
        val json = sessionJson().replace(
            """{"type": "REQUEST", "content": "你好"}""",
            """{"type": "FILE", "files": [{"id": "f1", "file_name": "evil.png", "file_size": 3,
               "is_image": true, "export_path": "$escape",
               "inserted_at": "2024-01-01T00:00:00Z"}]},""" +
                """{"type": "REQUEST", "content": "你好"}""",
        )

        val planned = read(zipWithImage(json, escape, byteArrayOf(9, 9, 9)), dir)

        assertEquals("越界条目必须计入被拒绝条目", 1, planned.rejectedEntryCount)
        assertEquals("越界条目不许落盘", 0, planned.writtenImageCount)
        assertNull("越界条目不许回填本地路径", planned.attachments.single().localPath)
        // 整份导入照常完成，其余消息都在
        assertEquals(2, planned.messages.size)
        // 图片根目录之外一个字节都不许写出来（遍历整个临时目录找 evil.png）
        val leaked = temp.root.walkTopDown().filter { it.name == "evil.png" }.toList()
        assertTrue("图片目录之外被写入了：$leaked", leaked.isEmpty())
    }

    // ---------- 坏归档必须被拒绝 ----------

    @Test
    fun 拒绝_第一个条目不是manifest() {
        assertArchiveError("第一个条目必须是") {
            read(
                zip(
                    sessionPath("s1") to sessionJson(),
                    MANIFEST_PATH to """{"export_format_version":3}""",
                    INDEX_PATH to indexJson("s1", "x", 2),
                ),
            )
        }
    }

    @Test
    fun 拒绝_格式版本不符() {
        assertArchiveError("格式版本") {
            read(
                zip(
                    MANIFEST_PATH to """{"export_format_version":2}""",
                    sessionPath("s1") to sessionJson(),
                    INDEX_PATH to indexJson("s1", "x", 2),
                ),
            )
        }
    }

    @Test
    fun 拒绝_格式版本高于当前支持时要提示升级且不崩溃() {
        // 关键点有两个：一是「拒绝」而不是硬读下去（读出半份错数据比报错糟），
        // 二是不许抛别的异常类型（界面按这个文案提示用户升级）
        assertArchiveError("请升级应用") {
            read(
                zip(
                    MANIFEST_PATH to """{"export_format_version":4}""",
                    sessionPath("s1") to sessionJson(),
                    INDEX_PATH to indexJson("s1", "x", 2),
                ),
            )
        }
    }

    @Test
    fun 拒绝_缺会话索引() {
        assertArchiveError(INDEX_PATH) {
            read(
                zip(
                    MANIFEST_PATH to """{"export_format_version":3}""",
                    sessionPath("s1") to sessionJson(),
                ),
            )
        }
    }

    @Test
    fun 拒绝_索引与实际会话对不上() {
        assertArchiveError("会话索引与实际会话不一致") {
            read(
                zip(
                    MANIFEST_PATH to """{"export_format_version":3}""",
                    sessionPath("s1") to sessionJson(),
                    INDEX_PATH to indexJson("s9", "x", 2),
                ),
            )
        }
    }

    @Test
    fun 拒绝_会话角色不合法() {
        val json = sessionJson().replace("\"role\": \"USER\"", "\"role\": \"SYSTEM\"")
        assertArchiveError("角色不合法") {
            read(
                zip(
                    MANIFEST_PATH to """{"export_format_version":3}""",
                    sessionPath("s1") to json,
                    INDEX_PATH to indexJson("s1", "x", 2),
                ),
            )
        }
    }

    @Test
    fun 拒绝_current_message_id指向不存在的消息() {
        assertArchiveError("current_message_id") {
            read(
                zip(
                    MANIFEST_PATH to """{"export_format_version":3}""",
                    sessionPath("s1") to sessionJson(currentMessageId = 99),
                    INDEX_PATH to indexJson("s1", "x", 2),
                ),
            )
        }
    }

    private fun assertArchiveError(fragment: String, block: () -> Unit) {
        try {
            block()
            fail("这份归档应当被拒绝（期望报错包含：$fragment）")
        } catch (e: ArchiveException) {
            assertTrue("报错文案应包含「$fragment」，实际是：${e.message}", e.message.orEmpty().contains(fragment))
        }
    }
}
