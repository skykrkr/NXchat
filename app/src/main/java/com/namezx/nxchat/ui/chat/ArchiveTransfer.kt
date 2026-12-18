package com.namezx.nxchat.ui.chat

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 归档导入导出的纯逻辑：选择器文件名清洗、导入副本落盘、旧归档清理、下载文件名去重。
 *
 * 只碰 java.io.File 与 InputStream，不依赖 Android 运行时，单测可以直接在 JVM 里跑；
 * 真正调系统选择器 / MediaStore / 分享面板的部分在 ChatViewModel 与 ArchiveDownloads。
 */

/** 系统文件选择器允许挑选的 MIME 类型：各家文件管理器给 zip 标得不一样，这几种都放行。 */
internal val ARCHIVE_PICKER_MIME_TYPES: Array<String> = arrayOf(
    "application/zip",
    "application/x-zip-compressed",
    "application/x-zip",
    "application/octet-stream",
)

/** 导出文件名沿用网页版口径：`deepseek_data-<yyyy-MM-dd-HHmmss>.zip`。 */
internal const val ARCHIVE_EXPORT_PREFIX = "deepseek_data-"
internal const val ARCHIVE_ZIP_SUFFIX = ".zip"

/** 导出文件名：只由调用方传入的时间戳拼成，不接任何路径。 */
internal fun archiveExportFileName(timestamp: String): String =
    "$ARCHIVE_EXPORT_PREFIX$timestamp$ARCHIVE_ZIP_SUFFIX"

/**
 * 系统选择器给出的显示名 → 归档目录里可用的文件名。
 *
 * 只取最后一段（去掉 `/` 与 `\` 之前的路径，挡住 `../` 之类的路径穿越）；空名回落 `import.zip`；
 * 不以 `.zip` 结尾的补上扩展名（大小写不敏感地认 `.zip`，保留用户原来的写法）。
 */
internal fun archiveImportFileName(displayName: String?): String {
    val raw = displayName.orEmpty()
    val base = raw.substringAfterLast('/').substringAfterLast('\\').trim().trim('\u0000')
    if (base.isEmpty() || base == "." || base == "..") return "import.zip"
    return if (base.endsWith(ARCHIVE_ZIP_SUFFIX, ignoreCase = true)) base else base + ARCHIVE_ZIP_SUFFIX
}

/**
 * 把选择器读到的内容复制进归档目录，返回最终文件；同名文件直接覆盖。
 *
 * 先写同目录临时文件再改名：写到一半失败只留下被删掉的临时文件，不会把同名旧归档写坏。
 * 调用方负责给出已打开的输入流，这里负责关闭它。
 */
internal fun copyArchiveInto(input: InputStream, dir: File, fileName: String): File {
    if (!dir.exists() && !dir.mkdirs()) throw IOException("无法创建归档目录")
    val target = File(dir, fileName)
    val temp = File(dir, ".import-${System.nanoTime()}.tmp")
    try {
        input.use { source ->
            temp.outputStream().use { sink -> source.copyTo(sink) }
        }
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } catch (e: Throwable) {
        temp.delete()
        throw e
    }
    return target
}

/**
 * 导入失败后清理归档目录：只删本次刚复制进来的 [copy]，旧 zip 与其它文件原样保留。
 *
 * 复制阶段就失败时不会产生副本（[copyArchiveInto] 只在改名成功后才返回，临时文件失败时已删），
 * 所以这里只在「复制成功、解析/写库失败」的路径调用；副本本就不存在也算清理完成。
 */
internal fun discardFailedImportCopy(copy: File): Boolean {
    if (!copy.exists()) return true
    return copy.delete()
}

/**
 * 导入成功后清理归档目录：除 [keep] 外的 `.zip` 普通文件全部删掉，返回被删掉的文件名。
 *
 * 只动直接子文件：非 zip 文件与子目录不碰，避免误删别的数据。
 */
internal fun removeOtherArchiveZips(dir: File, keep: File): List<String> {
    val keepPath = keep.canonicalFile
    val zips = dir.listFiles { f ->
        f.isFile && f.name.endsWith(ARCHIVE_ZIP_SUFFIX, ignoreCase = true)
    } ?: return emptyList()
    return zips.filter { it.canonicalFile != keepPath }
        .sortedBy { it.name }
        .filter { it.delete() }
        .map { it.name }
}

/**
 * 下载目录里的最终文件名：先试基准名，被占用就依次试 `<基准>-2.zip`、`-3.zip`…
 *
 * 不依赖 MediaStore 对同名文件自动加「(1)」的行为——各家系统实现不一致，自己算出来才可预期。
 * 比较不区分大小写：下载目录在多数设备上落在大小写不敏感的文件系统里。
 */
internal fun uniqueDownloadFileName(baseName: String, takenNames: Collection<String>): String {
    val taken = takenNames.map { it.lowercase() }.toSet()
    fun occupied(name: String) = name.lowercase() in taken
    if (!occupied(baseName)) return baseName
    val stem = if (baseName.endsWith(ARCHIVE_ZIP_SUFFIX, ignoreCase = true)) {
        baseName.dropLast(ARCHIVE_ZIP_SUFFIX.length)
    } else {
        baseName
    }
    var index = 2
    while (true) {
        val candidate = "$stem-$index$ARCHIVE_ZIP_SUFFIX"
        if (!occupied(candidate)) return candidate
        index++
    }
}
