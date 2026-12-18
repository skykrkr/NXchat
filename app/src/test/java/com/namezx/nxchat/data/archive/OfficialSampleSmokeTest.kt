package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 抽样验证：拿**一份标准导出包**（`deepseek_data-YYYY-MM-DD.zip`）整份跑一遍导入。
 *
 * 为什么不常驻跑：大导出包不属于仓库样本，也不该让日常单测依赖它。
 * 所以这个用例靠环境变量触发，没设就自动跳过（`assumeTrue`）：
 *
 * ```
 * $env:NXCHAT_TEST_ARCHIVE_SAMPLE = '<导出的 zip 绝对路径>'
 * gradle testDebugUnitTest --tests '*OfficialSampleSmokeTest*'
 * ```
 *
 * 断言检查结构与自洽：会话与消息非空、越界条目/缺附件/未知图片类型为 0、
 * **没有任何片段被当成未知丢掉**、没有正文的回复有错误文案兜底。
 * 不写死具体规模，换一份导出包也能跑。
 */
class OfficialSampleSmokeTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun 可选导出包_整份导入成功且没有片段被丢掉() {
        val path = System.getenv("NXCHAT_TEST_ARCHIVE_SAMPLE").orEmpty()
        assumeTrue("没有设置 NXCHAT_TEST_ARCHIVE_SAMPLE，跳过可选导出包抽样", path.isNotEmpty())
        val file = File(path)
        assumeTrue("NXCHAT_TEST_ARCHIVE_SAMPLE 指向的文件不存在：$path", file.isFile)

        val objectsDir = temp.newFolder("objects")
        val planned = file.inputStream().use { ArchiveImporter.read(it, objectsDir) }

        val textless = planned.messages.filter {
            it.text.isEmpty() && it.thinking.isEmpty() && it.searchJson == null
        }
        textless.filter { it.role != "user" }.take(3).forEach { message ->
            println("[无正文回答] ${message.id} status=${message.status} error=${message.error}")
        }
        println(
            "[可选包抽样] 会话=${planned.sessions.size} 消息=${planned.messages.size} " +
                "落地图片=${planned.writtenImageCount} 附件=${planned.attachments.size} " +
                "跳过片段=${planned.skippedFragmentCount} 越界条目=${planned.rejectedEntryCount} " +
                "缺附件=${planned.missingAttachmentCount} 未知类型=${planned.unknownImageTypeCount} " +
                "无正文（提问）=${textless.count { it.role == "user" }} " +
                "无正文（回答）=${textless.count { it.role != "user" }}",
        )
        val mimeCounts = planned.attachments.filter { it.localPath != null }.groupingBy { it.mimeType }.eachCount()
        println("[可选包抽样] 回填的 MIME 分布=$mimeCounts")

        assertEquals(3, planned.formatVersion)
        assertTrue("归档应当含有会话", planned.sessions.isNotEmpty())
        assertTrue("整棵树的消息数应不少于会话数", planned.messages.size >= planned.sessions.size)
        assertTrue("应当有落地图片", planned.writtenImageCount > 0)
        assertEquals("越界图片条目数", 0, planned.rejectedEntryCount)
        // 所有图片引用都应当指着真实条目：一个都不许缺（缺了就是「静默丢图」回来了）
        assertEquals("缺附件数", 0, planned.missingAttachmentCount)
        assertEquals("认不出类型的图片数", 0, planned.unknownImageTypeCount)
        assertTrue(
            "落地图片必须都回填了 MIME：$mimeCounts",
            planned.attachments.filter { it.localPath != null }.all { it.mimeType.isNotEmpty() },
        )
        assertEquals("被当成未知丢掉的片段数", 0, planned.skippedFragmentCount)

        // 正文、思考、工具片段都为空的消息可能是「只发附件」或「超时失败」，
        // 解析失败会体现在 skippedFragmentCount（上面已断言为 0）。
        // 没有正文的回复必须有错误文案兜底，否则界面上就是一条空白消息：
        val textlessAssistant = textless.filter { it.role != "user" }
        assertTrue(
            "没有正文的回复必须有错误文案兜底，否则界面上就是一条空白消息：" +
                textlessAssistant.joinToString { "${it.id}/${it.status}/${it.error}" },
            textlessAssistant.all { !it.error.isNullOrBlank() },
        )
    }
}
