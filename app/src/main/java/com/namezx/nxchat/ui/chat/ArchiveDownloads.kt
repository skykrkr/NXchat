package com.namezx.nxchat.ui.chat

import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import com.namezx.nxchat.data.archive.ArchiveExportResult
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * 导出的落盘与分享：把归档安静地写进手机公共「下载」目录，再把内容 Uri 交给系统分享面板。
 *
 * 接口 29 及以上走 MediaStore.Downloads（实现在 ArchiveDownloadsApi29.kt）：不需要任何存储权限。
 * 接口 26–28 没有 Downloads 集合：退化为直接写公共下载目录（需 WRITE_EXTERNAL_STORAGE，
 * 由设置页在点导出时申请），分享地址用 FileProvider 的 external-path（见 res/xml/file_paths.xml）。
 */

/** 一次写入下载目录的结果：内容 Uri 用于随后拉起系统分享，[result] 用于状态区文案。 */
internal data class SavedExport(
    val uri: Uri,
    val displayName: String,
    val result: ArchiveExportResult,
)

/** 接口 29 以下写公共下载目录还需要存储权限；接口 29+ 走 MediaStore，不需要任何权限。 */
internal fun needsLegacyStoragePermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
        context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

/**
 * 把归档写到手机公共「下载」目录，返回可分享的内容 Uri。
 *
 * @param write 真正产出归档字节的写入口（接到 ChatRepository.exportArchiveStream），只在 IO 线程调用。
 */
internal suspend fun saveExportToDownloads(
    context: Context,
    timestamp: String,
    write: suspend (OutputStream) -> ArchiveExportResult,
): SavedExport =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        saveExportViaMediaStore(context, timestamp, write)
    } else {
        saveViaPublicDirectory(context, timestamp, write)
    }

@Suppress("DEPRECATION")
private suspend fun saveViaPublicDirectory(
    context: Context,
    timestamp: String,
    write: suspend (OutputStream) -> ArchiveExportResult,
): SavedExport {
    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    if (!dir.exists() && !dir.mkdirs()) throw IOException("无法创建手机「下载」目录")
    val displayName = uniqueDownloadFileName(
        archiveExportFileName(timestamp),
        dir.list()?.toList().orEmpty(),
    )
    val target = File(dir, displayName)
    val temp = File(dir, ".$displayName.part")
    val result: ArchiveExportResult
    try {
        result = temp.outputStream().use { stream -> write(stream) }
        if (target.exists() && !target.delete()) throw IOException("无法覆盖同名导出文件")
        if (!temp.renameTo(target)) throw IOException("导出文件保存失败")
    } catch (e: Throwable) {
        temp.delete()
        throw e
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
    return SavedExport(uri = uri, displayName = displayName, result = result)
}

/**
 * 立刻拉起系统分享面板分享刚导出的 zip。
 *
 * 使用 application context + FLAG_ACTIVITY_NEW_TASK：此时应用在前台（用户刚点完导出），
 * 系统允许拉起分享面板；用户取消分享只是关闭面板，startActivity 正常返回，不算导出失败。
 * 启动失败（没有可处理分享的组件等）由调用方捕获并提示，避免误以为导出没成功。
 */
internal fun shareExportedArchive(context: Context, saved: SavedExport) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_STREAM, saved.uri)
        clipData = ClipData.newUri(context.contentResolver, saved.displayName, saved.uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(send, "分享导出文件").apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(chooser)
}
