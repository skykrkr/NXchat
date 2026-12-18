package com.namezx.nxchat.ui.chat

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.namezx.nxchat.data.archive.ArchiveExportResult
import java.io.IOException
import java.io.OutputStream

/**
 * 导出落盘的系统接口 29+ 实现：MediaStore.Downloads，不需要任何存储权限。
 *
 * 单独放一个文件并标 [RequiresApi]：接口 26–28 上这个类不会被加载，
 * 那些系统里还不存在的 MediaStore.Downloads 常量就不会进入旧版本的类校验。
 *
 * 流程：先探测下载目录里已占用的同名文件算出最终文件名（同名追加 -2、-3…），
 * 以 IS_PENDING=1 插入并写入，写完置 0 才对其他应用可见；任何一步失败都删掉 pending 行，
 * 下载目录里不会留下半成品。
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal suspend fun saveExportViaMediaStore(
    context: Context,
    timestamp: String,
    write: suspend (OutputStream) -> ArchiveExportResult,
): SavedExport {
    val resolver = context.contentResolver
    val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
    val displayName = uniqueDownloadFileName(
        archiveExportFileName(timestamp),
        existingDownloadNames(resolver, collection),
    )
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
        put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(collection, values)
        ?: throw IOException("无法在手机「下载」目录创建文件")
    val result: ArchiveExportResult
    try {
        val out = resolver.openOutputStream(uri)
            ?: throw IOException("无法写入手机「下载」目录")
        result = out.use { stream -> write(stream) }
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        if (resolver.update(uri, done, null, null) <= 0) {
            throw IOException("导出文件保存失败")
        }
    } catch (e: Throwable) {
        // 失败不留半成品：删掉 pending 行会把它名下的文件一起清掉
        runCatching { resolver.delete(uri, null, null) }
        throw e
    }
    return SavedExport(uri = uri, displayName = displayName, result = result)
}

/** 下载目录里已经占用的名字（只取我们自己的 deepseek_data- 前缀，少读无关文件）。 */
private fun existingDownloadNames(resolver: ContentResolver, collection: Uri): List<String> {
    val names = ArrayList<String>()
    runCatching {
        resolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            arrayOf("$ARCHIVE_EXPORT_PREFIX%"),
            null,
        )?.use { cursor ->
            val index = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            if (index >= 0) {
                while (cursor.moveToNext()) {
                    if (!cursor.isNull(index)) cursor.getString(index)?.let { names += it }
                }
            }
        }
    }
    return names
}
