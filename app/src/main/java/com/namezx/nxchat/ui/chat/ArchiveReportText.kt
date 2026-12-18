package com.namezx.nxchat.ui.chat

import com.namezx.nxchat.data.ArchiveImportResult
import com.namezx.nxchat.data.archive.ArchiveExportResult
import com.namezx.nxchat.data.archive.ImportProgress

/**
 * 导出 / 导入的收尾文案，以及导入进行中的进度文案。
 *
 * 收尾文案按段拼接：结果条数 → 被跳过的部分 → 被修复的部分 → 缺附件 → 未知类型。
 * 数字与原因全部取数据层的结果对象，这里不重新统计、也不新增原因；数据层那句原因带内部术语
 * （根角色、自检），经 [plainReason] 翻成用户能懂的说法后才显示。
 *
 * 放在纯函数里是为了能钉住整串文案：界面（设置页）只负责把这段文字显示出来。
 */

/** 导出收尾：`已导出 3 个对话、12 条消息（1.2 KB）；跳过 1 个会话（原因：…）；修复 1 个异常根`。 */
internal fun exportResultText(result: ArchiveExportResult, sizeText: String): String {
    val text = StringBuilder("已导出 ${result.sessionCount} 个对话、${result.messageCount} 条消息（$sizeText）")
    if (result.skippedSessionCount > 0) {
        text.append("；跳过 ${result.skippedSessionCount} 个会话")
        // 同一个原因只写一次：跳过多个会话时原因往往完全一样，逐条重复会把文案撑爆。
        val reasons = result.skippedSessions.map { plainReason(it.reason) }.distinct()
        if (reasons.isNotEmpty()) text.append("（原因：${reasons.joinToString("、")}）")
    }
    if (result.repairedRootCount > 0) {
        text.append("；修复 ${result.repairedRootCount} 个异常根")
    }
    return text.toString()
}

/** 导出成功后的落点说明：只报手机「下载」目录，不回显任何绝对路径。 */
internal const val EXPORT_SAVED_LOCATION = "已导出到手机下载目录"

/** 导出成功后的状态区文案：条数等结果 + 一行落点说明。 */
internal fun exportSavedText(result: ArchiveExportResult, sizeText: String): String =
    exportResultText(result, sizeText) + "\n" + EXPORT_SAVED_LOCATION

/** 导出成功但系统分享面板没拉起来时的提示：先说已导出，再说分享没打开和手动去处。 */
internal fun exportShareFailedText(result: ArchiveExportResult, sizeText: String, reason: String): String =
    exportSavedText(result, sizeText) + "\n系统分享没有打开：$reason；可到手机「下载」目录手动分享"

/** 数据管理页底部说明：导出落点与分享行为、导入来源与覆盖/不共存口径。 */
internal const val DATA_MANAGEMENT_NOTE =
    "导出：保存到手机「下载」目录，写完后自动弹出系统分享。\n" +
        "导入：从系统文件选择器选择单个 ZIP，复制到应用归档目录并覆盖当前数据；新的导入会替换旧归档，不保留旧副本。"

/**
 * 导入收尾：`已导入 3 个对话、12 条消息（来自 a.zip）；跳过 1 个无法解析的片段；修复 1 个异常根`。
 *
 * 后两段（缺附件 / 未知类型）是**新的口径**：以前归档里取不到的图片会被静默跳过，
 * 导入照样报「成功」，用户只有在会话里看到「图片已不可用」才知道少东西。
 * 现在一律报出来——少了就说明少，不许让一份不完整的导入看起来是完整的。
 */
internal fun importResultText(result: ArchiveImportResult, fileName: String): String {
    val text = StringBuilder("已导入 ${result.sessionCount} 个对话、${result.messageCount} 条消息（来自 $fileName）")
    if (result.skippedFragmentCount > 0) {
        text.append("；跳过 ${result.skippedFragmentCount} 个无法解析的片段")
    }
    if (result.repairedRootCount > 0) {
        text.append("；修复 ${result.repairedRootCount} 个异常根")
    }
    if (result.orphanSessionCount > 0) {
        text.append("；${result.orphanSessionCount} 个会话降级为孤儿根")
    }
    if (result.missingAttachmentCount > 0) {
        text.append("；缺附件 ${result.missingAttachmentCount} 个")
    }
    if (result.unknownImageTypeCount > 0) {
        text.append("；未知类型 ${result.unknownImageTypeCount} 个")
    }
    return text.toString()
}

/**
 * 导入进行中：`正在导入 123 / 785 个对话（15%）`。
 *
 * 单独一段文案、不并进 [importResultText]：进度是**过程**、结果是**结论**，
 * 两者在界面上是不同位置的两行；总数还没数出来（0）时只说「正在导入…」，
 * 不显示一个「0 / 0」的假进度。
 */
internal fun importProgressText(progress: ImportProgress): String =
    if (progress.total <= 0) {
        "正在导入…"
    } else {
        "正在导入 ${progress.processed} / ${progress.total} 个对话（${progress.percent}%）"
    }

/**
 * 数据层原因 → 用户能懂的一句话。
 *
 * 只做翻译、不改口径：数据层给的每一种「修不出合法树」都落在同一类结构问题上，
 * 按原因里出现的字面量分流，不在这里判断该不该跳过。
 */
private fun plainReason(raw: String): String = when {
    // 只认数据层真正报「编号」问题的两种写法；「归档编号」是导出端的用词，不在此列
    raw.contains("编号重复") || raw.contains("编号必须小于") -> "原始数据的消息编号不连续"
    else -> "原始数据的会话结构异常"
}
