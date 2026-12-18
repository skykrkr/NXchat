package com.namezx.nxchat.data.archive

/**
 * 图片类型（MIME + 落盘扩展名）。
 *
 * 为什么要单独一张表：归档里 `FILE` 片段只有 `is_image` 一个布尔，没有 MIME；
 * 早期导出包与第三方重打包的条目名还经常缺扩展名、或者扩展名与真实内容不符。
 * 导入时要靠**文件头**判定真实类型，再回填 MIME 与落盘扩展名，否则界面按扩展名解码会显示不出来。
 */
data class ImageType(val mimeType: String, val extension: String)

/**
 * 按文件头嗅探图片类型。
 *
 * 判据（前缀字节，全部只读头部，不需要整张图）：
 *  - JPEG：`FF D8 FF`
 *  - PNG：`89 50 4E 47 0D 0A 1A 0A`
 *  - GIF：ASCII `GIF87a` / `GIF89a`
 *  - WebP：ASCII `RIFF` + 第 8~11 字节 `WEBP`
 *  - BMP：`42 4D`；TIFF：`49 49 2A 00` 或 `4D 4D 00 2A`；AVIF：第 4~7 字节 `ftyp` 且品牌为 `avif`/`avis`
 *
 * 后三种不在必需清单里，但读取端同样认它们；多认几种只会让更多图片能显示，不会误判——
 * 每种都要求完整的魔数前缀，且都排在必需四种之后。
 *
 * 认不出来返回 null：调用方保持条目原样（不改扩展名、MIME 留空）并计入「未知类型」，
 * 不猜、不硬套一个类型上去。
 */
object ImageTypeSniffer {

    /** 读取端只读前 12 字节就够判别；给 16 字节留余量。 */
    const val HEAD_BYTES = 16

    fun sniff(head: ByteArray, length: Int = head.size): ImageType? {
        val size = if (length < 0) 0 else minOf(length, head.size)
        fun byte(index: Int): Int = if (index < size) head[index].toInt() and 0xFF else -1
        fun startsWith(vararg expected: Int): Boolean =
            expected.indices.all { byte(it) == expected[it] }
        /** 头部 ASCII 片段：越界一律返回空串，避免短条目被当成命中。 */
        fun ascii(from: Int, to: Int): String {
            if (to > size) return ""
            return buildString(to - from) {
                for (index in from until to) append(byte(index).toChar())
            }
        }

        // 必需清单：JPEG / PNG / GIF / WebP
        if (startsWith(0xFF, 0xD8, 0xFF)) return ImageType("image/jpeg", "jpg")
        if (startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
            return ImageType("image/png", "png")
        }
        if (ascii(0, 6) == "GIF87a" || ascii(0, 6) == "GIF89a") {
            return ImageType("image/gif", "gif")
        }
        if (ascii(0, 4) == "RIFF" && ascii(8, 12) == "WEBP") {
            return ImageType("image/webp", "webp")
        }
        // 不在必需清单、但同样是真图片的几种
        if (startsWith(0x42, 0x4D)) return ImageType("image/bmp", "bmp")
        if (startsWith(0x49, 0x49, 0x2A, 0x00) || startsWith(0x4D, 0x4D, 0x00, 0x2A)) {
            return ImageType("image/tiff", "tiff")
        }
        if (ascii(4, 8) == "ftyp" && (ascii(8, 12) == "avif" || ascii(8, 12) == "avis")) {
            return ImageType("image/avif", "avif")
        }
        return null
    }

    /**
     * 落盘文件名：把扩展名换成真实类型的扩展名。
     *
     * 三种情况都要处理，这三种在真实的第三方重打包包里都出现过：
     *  - 没有扩展名（`f1_a`）→ 补上；
     *  - 扩展名与内容不符（名字叫 `.jpg`，内容是 PNG）→ 换成真实的；
     *  - 扩展名大小写不同（`.JPG`）→ 归一成小写。
     * 嗅探不出来（[type] 为 null）就原样返回，不猜。
     *
     * `name` 必须是条目里的**最后一段**（不含目录分隔符）：落盘目录由调用方按会话定，
     * 文件名本身不许带路径，否则又能绕出会话目录。
     */
    fun fileNameWithSniffedExtension(name: String, type: ImageType?): String {
        if (type == null) return name
        val dot = name.lastIndexOf('.')
        val hasExtension = dot > 0 && dot < name.length - 1 && name.length - dot - 1 <= 5
        if (!hasExtension) return "$name.${type.extension}"
        return name.substring(0, dot + 1) + type.extension
    }
}
