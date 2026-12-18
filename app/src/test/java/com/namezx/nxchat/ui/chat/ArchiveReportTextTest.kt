package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.ArchiveImportResult
import com.namezx.nxchat.data.archive.ArchiveExportResult
import com.namezx.nxchat.data.archive.ImportProgress
import com.namezx.nxchat.data.archive.SkippedExportSession

/**
 * 导出 / 导入收尾文案：三种情况（正常 / 有跳过 / 有修复）各钉一句整串文案。
 *
 * 为什么钉整串而不是分段匹配：这段文字是用户唯一能看到的「数据到底少没少」的证据，
 * 段与段之间是分号还是逗号、原因放不放进括号，都得由测试管住，不能靠改动时手感。
 */
class ArchiveReportTextTest {

    @Test
    fun `导出正常时只报条数与体积`() {
        assertEquals(
            "已导出 3 个对话、12 条消息（1.2 KB）",
            exportResultText(exportResult(sessionCount = 3, messageCount = 12), "1.2 KB"),
        )
    }

    @Test
    fun `导出有跳过时报条数与一句原因`() {
        // 两个会话的跳过原因取自数据层，字面量完全一样：界面上只该出现一句
        val dirty = "根不是 USER，且沿父链 / 归档编号都拼不出合法的「提问-回答」链（8 条消息）"
        val result = exportResult(
            sessionCount = 2,
            messageCount = 9,
            skipped = listOf(
                SkippedExportSession("s1", "会话一", 8, dirty),
                SkippedExportSession("s2", "会话二", 8, dirty),
            ),
        )
        assertEquals(
            "已导出 2 个对话、9 条消息（1.2 KB）；跳过 2 个会话（原因：原始数据的会话结构异常）",
            exportResultText(result, "1.2 KB"),
        )
    }

    @Test
    fun `导出有修复时报修复的异常根`() {
        val result = exportResult(
            sessionCount = 3,
            messageCount = 12,
            skipped = listOf(SkippedExportSession("s1", "会话一", 4, "自检未通过：根不是提问")),
            repairedRootCount = 2,
        )
        assertEquals(
            "已导出 3 个对话、12 条消息（1.2 KB）；跳过 1 个会话（原因：原始数据的会话结构异常）；修复 2 个异常根",
            exportResultText(result, "1.2 KB"),
        )
    }

    // ---------- 导出落点与分享提示、数据管理底部说明 ----------

    @Test
    fun `导出成功状态报条数并说明已落到手机下载目录且不回显路径`() {
        val text = exportSavedText(exportResult(sessionCount = 3, messageCount = 12), "1.2 KB")
        assertEquals(
            "已导出 3 个对话、12 条消息（1.2 KB）\n已导出到手机下载目录",
            text,
        )
        assertFalse("不回显「路径：」", text.contains("路径"))
        assertFalse("不提归档目录", text.contains("归档目录"))
        assertFalse("不出现绝对路径", text.contains("/storage"))
    }

    @Test
    fun `导出成功但分享没拉起时仍说明已导出并可到下载目录手动分享`() {
        val text = exportShareFailedText(
            exportResult(sessionCount = 2, messageCount = 7),
            "2.0 KB",
            "没有可用的分享应用",
        )
        assertEquals(
            "已导出 2 个对话、7 条消息（2.0 KB）\n已导出到手机下载目录\n" +
                "系统分享没有打开：没有可用的分享应用；可到手机「下载」目录手动分享",
            text,
        )
    }

    @Test
    fun `数据管理底部说明写清导出落点分享与导入来源覆盖不共存`() {
        val note = DATA_MANAGEMENT_NOTE
        assertTrue("说明导出落在下载目录", note.contains("导出：保存到手机「下载」目录"))
        assertTrue("说明自动弹分享", note.contains("自动弹出系统分享"))
        assertTrue("说明导入走系统文件选择器且单选", note.contains("从系统文件选择器选择单个 ZIP"))
        assertTrue("说明复制进归档目录", note.contains("复制到应用归档目录"))
        assertTrue("说明覆盖当前数据", note.contains("覆盖当前数据"))
        assertTrue("说明新导入替换旧归档", note.contains("新的导入会替换旧归档"))
        assertTrue("说明不保留旧副本", note.contains("不保留旧副本"))
        assertFalse("旧口径「路径：」不再出现", note.contains("路径："))
        assertFalse("旧口径「导出目录里没有」不再出现", note.contains("导出目录里没有"))
        assertFalse("旧口径「最新的一份 ZIP」不再出现", note.contains("最新的一份 ZIP"))
    }

    @Test
    fun `导入正常时只报条数与文件名`() {
        assertEquals(
            "已导入 3 个对话、12 条消息（来自 deepseek_data-2030-01-02-030405.zip）",
            importResultText(importResult(sessionCount = 3, messageCount = 12), ARCHIVE_NAME),
        )
    }

    @Test
    fun `导入有跳过片段时报跳过条数`() {
        assertEquals(
            "已导入 3 个对话、12 条消息（来自 deepseek_data-2030-01-02-030405.zip）；跳过 2 个无法解析的片段",
            importResultText(importResult(skippedFragmentCount = 2), ARCHIVE_NAME),
        )
    }

    @Test
    fun `导入有修复时报异常根与孤儿`() {
        val result = importResult(repairedRootCount = 2, orphanSessionCount = 1)
        assertEquals(
            "已导入 3 个对话、12 条消息（来自 deepseek_data-2030-01-02-030405.zip）；修复 2 个异常根；1 个会话降级为孤儿根",
            importResultText(result, ARCHIVE_NAME),
        )
    }

    @Test
    fun `导入有缺附件与未知类型时要报出来`() {
        // 这两项以前是「导入成功但图没了」的静默口子：必须逐个说出来，顺序固定在孤儿之后
        val result = importResult(missingAttachmentCount = 2, unknownImageTypeCount = 1)
        assertEquals(
            "已导入 3 个对话、12 条消息（来自 deepseek_data-2030-01-02-030405.zip）；缺附件 2 个；未知类型 1 个",
            importResultText(result, ARCHIVE_NAME),
        )
    }

    @Test
    fun `导入六项都有时不漏项也不重复`() {
        val result = importResult(
            skippedFragmentCount = 2,
            repairedRootCount = 2,
            orphanSessionCount = 1,
            missingAttachmentCount = 3,
            unknownImageTypeCount = 4,
        )
        assertEquals(
            "已导入 3 个对话、12 条消息（来自 deepseek_data-2030-01-02-030405.zip）" +
                "；跳过 2 个无法解析的片段；修复 2 个异常根；1 个会话降级为孤儿根；缺附件 3 个；未知类型 4 个",
            importResultText(result, ARCHIVE_NAME),
        )
    }

    // ---------- 导入进行中的进度文案 ----------

    @Test
    fun `导入进度报已处理数与百分比`() {
        assertEquals(
            "正在导入 123 / 785 个对话（15%）",
            importProgressText(ImportProgress(processed = 123, total = 785)),
        )
    }

    @Test
    fun `导入进度在总数未知时不报假的零比零`() {
        assertEquals("正在导入…", importProgressText(ImportProgress()))
        assertEquals("正在导入…", importProgressText(ImportProgress(processed = 0, total = 0)))
    }

    @Test
    fun `导入进度走完时报满`() {
        assertEquals("正在导入 12 / 12 个对话（100%）", importProgressText(ImportProgress(12, 12)))
    }

    private fun exportResult(
        sessionCount: Int,
        messageCount: Int,
        skipped: List<SkippedExportSession> = emptyList(),
        repairedRootCount: Int = 0,
    ) = ArchiveExportResult(
        sessionCount = sessionCount,
        messageCount = messageCount,
        attachmentCount = 0,
        byteCount = 1229L,
        repairedSessionCount = if (repairedRootCount > 0) 1 else 0,
        repairedRootCount = repairedRootCount,
        skippedSessions = skipped,
    )

    private fun importResult(
        sessionCount: Int = 3,
        messageCount: Int = 12,
        skippedFragmentCount: Int = 0,
        repairedRootCount: Int = 0,
        orphanSessionCount: Int = 0,
        missingAttachmentCount: Int = 0,
        unknownImageTypeCount: Int = 0,
    ) = ArchiveImportResult(
        formatVersion = 1,
        sessionCount = sessionCount,
        messageCount = messageCount,
        attachmentCount = 0,
        skippedFragmentCount = skippedFragmentCount,
        writtenImageCount = 0,
        replacedAll = true,
        repairedSessionCount = if (repairedRootCount > 0) 1 else 0,
        repairedRootCount = repairedRootCount,
        orphanSessionCount = orphanSessionCount,
        missingAttachmentCount = missingAttachmentCount,
        unknownImageTypeCount = unknownImageTypeCount,
    )

    private companion object {
        const val ARCHIVE_NAME = "deepseek_data-2030-01-02-030405.zip"
    }
}
