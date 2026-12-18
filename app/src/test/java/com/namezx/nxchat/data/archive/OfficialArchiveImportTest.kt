package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.data.db.SessionSource
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 测什么：**标准导出包**（`deepseek_data-YYYY-MM-DD.zip`）能不能被本机导入。
 *
 * `ArchiveImporterTest` 里的样本是按开源 chat-demo 的 schema 手写的；
 * 这里再放一份条目结构、字段集合与取值域按归档格式构造的**合成样本**
 * （`app/src/test/resources/official/`，合成方式见该目录 README）。
 *
 * 样本里有、手写样本里容易漏掉的格式特征，这条测试逐一盯住：
 *  - `TOOL_IMAGE_SEARCH` 片段 —— 不认就会被当未知片段丢掉；
 *  - `stage_id` / `site_icon` 这类本端不建模的键 —— 必须忽略而不是判非法；
 *  - 有分支的消息树（导入保留整棵树，`current_message_id` 只决定「当前选中哪个子节点」）；
 *  - `accumulated_token_usage` 每条消息都有（读取端要求必填）；
 *  - `user.json` 带账号信息 —— 必须跳过，不许进库。
 */
class OfficialArchiveImportTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ---------- 样本 ----------

    private fun resource(path: String): ByteArray =
        javaClass.getResourceAsStream(path)?.use { it.readBytes() }
            ?: throw IllegalStateException("缺少测试样本：$path")

    private val session1 = "11111111-1111-4111-8111-111111111111"
    private val session2 = "22222222-2222-4222-8222-222222222222"
    private val imageEntry = "chat_sessions/${session1}_files/aaaaaaaa-1111-4111-8111-aaaaaaaaaaaa_placeholder.png"

    /** 图片条目：样本以 base64 文本存放（仓库 .gitignore 排除了 *.png），这里解码成原始字节。 */
    private fun imageBytes(): ByteArray {
        val text = resource("/official/chat_sessions/${session1}_files/$imageFileName")
            .toString(Charsets.UTF_8)
        return java.util.Base64.getMimeDecoder().decode(text.trim())
    }

    private val imageFileName = "aaaaaaaa-1111-4111-8111-aaaaaaaaaaaa_placeholder.png.b64"

    /**
     * 按官方产物的条目顺序拼：manifest → user → 全部会话 JSON → 索引 → 图片。
     * 顺序不是装饰：读取端要求 manifest 第一个、会话在索引之前。
     */
    private fun officialZip(): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            fun put(name: String, content: ByteArray) {
                out.putNextEntry(ZipEntry(name))
                out.write(content)
                out.closeEntry()
            }
            put(MANIFEST_PATH, resource("/official/manifest.json"))
            put(USER_PATH, resource("/official/user.json"))
            put(sessionPath(session1), resource("/official/chat_sessions/$session1.json"))
            put(sessionPath(session2), resource("/official/chat_sessions/$session2.json"))
            put(INDEX_PATH, resource("/official/chat_session_index.json"))
            put(imageEntry, imageBytes())
        }
        return bytes.toByteArray()
    }

    private fun read(objectsDir: java.io.File? = null): PlannedArchive =
        officialZip().inputStream().use { ArchiveImporter.read(it, objectsDir) }

    private fun epochMillis(iso: String): Long = Instant.parse(iso).toEpochMilli()

    // ---------- 导出包能整份读进来 ----------

    @Test
    fun 导出包_版本会话数消息数都对得上() {
        val planned = read()

        assertEquals("导出包的 manifest 就是 3，不许被别的版本号挡住", 3, planned.formatVersion)
        assertEquals("样本里两个会话", 2, planned.sessions.size)
        // 会话一 5 条（含被放弃的分支 4），会话二 2 条：整棵树都留下，不再只取当前分支
        assertEquals(7, planned.messages.size)
    }

    @Test
    fun 导出包_没有片段被当成未知丢掉() {
        // 样本里的片段类型全部在本端有定义；丢一条就说明有类型没认出来
        assertEquals(0, read().skippedFragmentCount)
    }

    @Test
    fun 导出包_会话字段与时间精确到毫秒() {
        val session = read().sessions.single { it.id == session1 }

        assertEquals("占位标题一", session.title)
        assertEquals(false, session.pinned)
        assertEquals(
            "来源必须标成导入，界面才能把导出数据整体识别出来",
            SessionSource.IMPORTED,
            session.source,
        )
        assertEquals(epochMillis("2026-12-07T02:31:36.123Z"), session.createdAt)
        assertEquals(epochMillis("2026-12-07T03:05:11.900Z"), session.updatedAt)
    }

    @Test
    fun 导出包_标题为null的会话落成空串() {
        assertEquals("", read().sessions.single { it.id == session2 }.title)
    }

    @Test
    fun 导出包_被放弃的分支也留着_当前路径靠selectedChildId表示() {
        val messages = read().messages.filter { it.sessionId == session1 }

        // 官方会话一的树：1(问) → 2(答) → 3(问) → {4(超时的答，被放弃), 6(当前答)}
        // 导入保留整棵树，被放弃的 4 不再被丢掉。
        assertEquals(
            listOf("arc-$session1-1", "arc-$session1-2", "arc-$session1-3", "arc-$session1-4", "arc-$session1-6"),
            messages.map { it.id },
        )
        assertEquals(listOf("user", "assistant", "user", "assistant", "assistant"), messages.map { it.role })
        // ordinal = 前序下标：父一定排在子前面，因此按 ordinal 排序时提问永远在它的回答之前
        assertEquals(listOf(0L, 1L, 2L, 3L, 4L), messages.map { it.ordinal })
    }

    @Test
    fun 导出包_父子链照parent_id建_沿途父节点选中当前路径上的子() {
        val byId = read().messages.associateBy { it.id }
        fun localId(archiveId: Long) = "arc-$session1-$archiveId"

        assertNull("根没有父", byId.getValue(localId(1)).parentId)
        assertEquals(localId(1), byId.getValue(localId(2)).parentId)
        assertEquals(localId(2), byId.getValue(localId(3)).parentId)
        // 4 与 6 是同一个提问下的两个回答版本：老版本一条都不删
        assertEquals("被放弃的版本也必须挂在父提问下", localId(3), byId.getValue(localId(4)).parentId)
        assertEquals(localId(3), byId.getValue(localId(6)).parentId)

        // 当前路径 1→2→3→6：链上每个父节点都选中链上的下一个
        assertEquals(localId(2), byId.getValue(localId(1)).selectedChildId)
        assertEquals(localId(3), byId.getValue(localId(2)).selectedChildId)
        assertEquals("父提问选中的是 current_message_id 那条", localId(6), byId.getValue(localId(3)).selectedChildId)
        assertNull("被放弃的版本自己没有后续", byId.getValue(localId(4)).selectedChildId)
        assertNull("当前末端没有后续", byId.getValue(localId(6)).selectedChildId)

        // 归档编号原样留着：导出时对账、以及「旧导入数据只有 archiveParentId」时重建父指针都要用
        assertEquals(6L, byId.getValue(localId(6)).archiveId)
        assertEquals(3L, byId.getValue(localId(6)).archiveParentId)
    }

    @Test
    fun 导出包_多根会话的每个根都必须是提问() {
        // 官方里 8 个会话有多个根（编辑/重发提问产生的分支），每个根都是提问，导入照建树。
        val session = """
        {
          "id": "$session2", "title": null, "pinned": false, "current_message_id": 3,
          "inserted_at": "2026-12-06T11:00:00Z", "updated_at": "2026-12-06T11:00:00Z",
          "messages": [
            {"id": 1, "parent_id": null, "role": "USER", "status": "FINISHED",
             "inserted_at": "2026-12-06T11:00:00Z", "fragments": [{"type": "REQUEST", "content": "问题甲"}]},
            {"id": 2, "parent_id": null, "role": "USER", "status": "FINISHED",
             "inserted_at": "2026-12-06T11:01:00Z", "fragments": [{"type": "REQUEST", "content": "问题乙"}]},
            {"id": 3, "parent_id": 2, "role": "ASSISTANT", "status": "FINISHED",
             "inserted_at": "2026-12-06T11:02:00Z", "fragments": [{"type": "RESPONSE", "content": "答乙"}]}
          ]
        }
        """.trimIndent()
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            fun put(name: String, content: String) {
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
            put(MANIFEST_PATH, """{"export_format_version":3}""")
            put(sessionPath(session2), session)
            put(
                INDEX_PATH,
                """[{"id":"$session2","title":null,"pinned":false,"message_count":3,
                    "inserted_at":"2026-12-06T11:00:00Z","updated_at":"2026-12-06T11:00:00Z"}]""",
            )
        }
        val messages = bytes.toByteArray().inputStream().use { ArchiveImporter.read(it, null) }.messages

        assertEquals("两个根都留下来", 2, messages.count { it.parentId == null })
        // 当前路径是 2→3：只有这条链上的根被选中
        assertEquals("arc-$session2-3", messages.single { it.id == "arc-$session2-2" }.selectedChildId)
        assertNull("另一条根不是当前分支", messages.single { it.id == "arc-$session2-1" }.selectedChildId)
    }

    @Test
    fun 导出包_提问与附件来自FILE加REQUEST片段() {
        val user = read().messages.first { it.id == "arc-$session1-1" }

        assertEquals("提问占位一", user.text)
        assertEquals(MessageStatus.FINISHED, user.status)
    }

    @Test
    fun 导出包_思考片段与秒数正确() {
        val assistant = read().messages.first { it.id == "arc-$session1-2" }

        assertEquals("思考占位一", assistant.thinking)
        // elapsed_secs = 4.53，本地只有整数秒，四舍五入到 5
        assertEquals(5, assistant.thinkingSeconds)
        assertEquals("回答占位一", assistant.text)
        // 归档只有沿分支累计的 token，落在输出列
        assertEquals(1200, assistant.outputTokens)
        assertNull(assistant.error)
    }

    @Test
    fun 导出包_工具片段与风险提示整段保留在结构化列里() {
        val assistant = read().messages.first { it.id == "arc-$session1-2" }
        val tools = assistant.searchJson.orEmpty()

        assertTrue("搜索片段要保留：$tools", tools.contains("TOOL_SEARCH"))
        assertTrue("打开网页片段要保留：$tools", tools.contains("TOOL_OPEN"))
        assertTrue("内容风险提示要保留：$tools", tools.contains("CONTENT_RISK"))
    }

    @Test
    fun 导出包_图搜片段要认得出来() {
        val assistant = read().messages.first { it.id == "arc-$session1-6" }
        val tools = assistant.searchJson.orEmpty()

        assertTrue("样本含有 TOOL_IMAGE_SEARCH，必须保留：$tools", tools.contains("TOOL_IMAGE_SEARCH"))
        assertTrue("页面内查找片段要保留：$tools", tools.contains("TOOL_FIND"))
        assertEquals("回答占位二", assistant.text)
        assertEquals("思考占位二", assistant.thinking)
    }

    @Test
    fun 导出包_内容安全拦截的回复只留模板并丢弃正文() {
        val assistant = read().messages.first { it.id == "arc-$session2-2" }

        assertEquals(MessageStatus.CONTENT_FILTER, assistant.status)
        assertEquals("模板占位（内容安全）", assistant.text)
        assertEquals("被拦下的正文不可信，不许进正文", "", assistant.thinking)
    }

    @Test
    fun 导出包_账号信息不进库() {
        val planned = read()
        // user.json 里有邮箱与手机号字段，整份导入结果里不许出现这些内容
        val everything = planned.sessions.joinToString { "${it.id}|${it.title}" } +
            planned.messages.joinToString { "${it.text}|${it.thinking}|${it.searchJson}" }
        assertTrue("账号信息漏进了导入结果", !everything.contains("placeholder@example.invalid"))
        assertTrue(
            "账号信息漏进了导入结果",
            !everything.contains("00000000-0000-0000-0000-000000000000"),
        )
    }

    @Test
    fun 导出包_被引用的图片条目落地并回填路径() {
        val dir = temp.newFolder("objects")
        val planned = read(dir)

        assertEquals(1, planned.writtenImageCount)
        assertEquals(0, planned.rejectedEntryCount)
        val attachment = planned.attachments.single()
        assertEquals("aaaaaaaa-1111-4111-8111-aaaaaaaaaaaa@$session1", attachment.id)
        assertEquals("placeholder.png", attachment.fileName)
        assertEquals(true, attachment.isImage)
        assertEquals(640, attachment.width)
        assertEquals(480, attachment.height)
        val localPath = attachment.localPath
        assertNotNull("被引用的图片必须落盘", localPath)
        // 落盘内容要和归档条目逐字节相同（PNG 头 89 50 4E 47）
        val bytes = java.io.File(localPath!!).readBytes()
        assertEquals(listOf<Byte>(0x89.toByte(), 0x50, 0x4E, 0x47), bytes.take(4))
    }

    // ---------- 导出包之外的边界（同样来自归档 schema 的硬约束） ----------

    /** 索引里重复登记同一个会话，读取端判 backupIncomplete；本端也必须拒绝。 */
    @Test
    fun 拒绝_索引重复登记同一会话() {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            fun put(name: String, content: String) {
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
            put(MANIFEST_PATH, """{"export_format_version":3}""")
            put(sessionPath(session2), String(resource("/official/chat_sessions/$session2.json"), Charsets.UTF_8))
            put(
                INDEX_PATH,
                """[{"id":"$session2","title":null,"pinned":false,"message_count":2,
                    "inserted_at":"2026-12-06T11:00:00.000Z","updated_at":"2026-12-07T02:33:23.270Z"},
                   {"id":"$session2","title":null,"pinned":false,"message_count":2,
                    "inserted_at":"2026-12-06T11:00:00.000Z","updated_at":"2026-12-07T02:33:23.270Z"}]""",
            )
        }
        try {
            bytes.toByteArray().inputStream().use { ArchiveImporter.read(it, null) }
            org.junit.Assert.fail("索引重复登记同一会话应当被拒绝")
        } catch (e: ArchiveException) {
            assertTrue("报错要说明是重复：${e.message}", e.message.orEmpty().contains("重复"))
        }
    }

    /**
     * 条目名与 `export_path` 的 Unicode 归一化形式不一致时（macOS 重打包会写成 NFD），
     * 仍要认出同一张图：读取端两侧都按 NFC 比较，本端同样处理。
     */
    @Test
    fun 条目名是NFD时仍能对上export_path的NFC写法() {
        val dir = temp.newFolder("objects")
        // 用带重音的文件名：它的 NFC（é）与 NFD（e + 组合重音）是两种不同字节序列
        val nfcName = "caf\u00e9.png"
        val nfdName = java.text.Normalizer.normalize(nfcName, java.text.Normalizer.Form.NFD)
        assertTrue("样本文件名必须真的能分解", nfcName != nfdName)
        val exportPathNfc = "chat_sessions/$session2" + "_files/bbbbbbbb-2222-4222-8222-bbbbbbbbbbbb_$nfcName"
        val entryNfd = "chat_sessions/${session2}_files/bbbbbbbb-2222-4222-8222-bbbbbbbbbbbb_$nfdName"

        val session = """
        {
          "id": "$session2", "title": "占位", "pinned": false, "current_message_id": 1,
          "inserted_at": "2026-12-06T11:00:00Z", "updated_at": "2026-12-06T11:00:00Z",
          "messages": [
            {
              "id": 1, "parent_id": null, "role": "USER", "status": "FINISHED",
              "thinking_enabled": false, "search_enabled": false,
              "accumulated_token_usage": 0, "inserted_at": "2026-12-06T11:00:00Z",
              "fragments": [
                {"type": "FILE", "files": [{"id": "bbbbbbbb-2222-4222-8222-bbbbbbbbbbbb",
                  "file_name": "$nfcName", "file_size": 3, "token_usage": null,
                  "inserted_at": "2026-12-06T11:00:00Z", "export_path": "$exportPathNfc",
                  "is_image": true, "width": 1, "height": 1}]},
                {"type": "REQUEST", "content": "占位提问"}
              ]
            }
          ]
        }
        """.trimIndent()

        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            fun put(name: String, content: ByteArray) {
                out.putNextEntry(ZipEntry(name))
                out.write(content)
                out.closeEntry()
            }
            put(MANIFEST_PATH, """{"export_format_version":3}""".toByteArray(Charsets.UTF_8))
            put(sessionPath(session2), session.toByteArray(Charsets.UTF_8))
            put(INDEX_PATH, """[{"id":"$session2","title":"占位","pinned":false,"message_count":1,
                "inserted_at":"2026-12-06T11:00:00Z","updated_at":"2026-12-06T11:00:00Z"}]""".toByteArray(Charsets.UTF_8))
            put(entryNfd, byteArrayOf(1, 2, 3))
        }

        val planned = bytes.toByteArray().inputStream().use { ArchiveImporter.read(it, dir) }

        assertEquals("NFD 条目名也要对上 NFC 的 export_path", 1, planned.writtenImageCount)
        assertNotNull(planned.attachments.single().localPath)
    }
}
