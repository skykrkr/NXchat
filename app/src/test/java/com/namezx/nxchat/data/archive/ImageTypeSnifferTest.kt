package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 图片类型嗅探：**只按文件头判定**，不看扩展名。
 *
 * 为什么必须这么判：归档里 `FILE` 片段只有 `is_image` 一个布尔，没有 MIME；
 * 第三方重打包的包又经常把条目名写成没有扩展名、或者扩展名与真实内容不符。
 * 按名字猜的后果是界面解码失败、图片显示不出来，而导入却报「成功」。
 *
 * 判据与读取端同一套：JPEG / PNG / GIF / WebP 是必需四种，
 * BMP / TIFF / AVIF 是它同样认的另外三种；认不出来就是 null（不猜）。
 */
class ImageTypeSnifferTest {

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun ascii(text: String): ByteArray = text.toByteArray(Charsets.US_ASCII)

    @Test
    fun JPEG_按前三个字节认出() {
        val type = ImageTypeSniffer.sniff(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10) + ascii("JFIF"))
        assertEquals(ImageType("image/jpeg", "jpg"), type)
    }

    @Test
    fun PNG_按八个字节的魔数认出() {
        val type = ImageTypeSniffer.sniff(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + bytes(0, 0))
        assertEquals(ImageType("image/png", "png"), type)
    }

    @Test
    fun GIF_两种版本都要认() {
        assertEquals(ImageType("image/gif", "gif"), ImageTypeSniffer.sniff(ascii("GIF87a") + bytes(1, 2)))
        assertEquals(ImageType("image/gif", "gif"), ImageTypeSniffer.sniff(ascii("GIF89a") + bytes(1, 2)))
    }

    @Test
    fun WebP_要求RIFF与第八字节起的WEBP同时命中() {
        val good = ascii("RIFF") + bytes(0x24, 0, 0, 0) + ascii("WEBP") + bytes(0x56, 0x50)
        assertEquals(ImageType("image/webp", "webp"), ImageTypeSniffer.sniff(good))
        // 只有 RIFF 没有 WEBP：是别的 RIFF 容器（wav/avi），不许当成 webp
        val riffOnly = ascii("RIFF") + bytes(0x24, 0, 0, 0) + ascii("WAVE")
        assertNull(ImageTypeSniffer.sniff(riffOnly))
    }

    @Test
    fun 另外三种真图片也要认() {
        assertEquals(ImageType("image/bmp", "bmp"), ImageTypeSniffer.sniff(bytes(0x42, 0x4D, 0x36, 0)))
        assertEquals(ImageType("image/tiff", "tiff"), ImageTypeSniffer.sniff(bytes(0x49, 0x49, 0x2A, 0x00)))
        assertEquals(ImageType("image/tiff", "tiff"), ImageTypeSniffer.sniff(bytes(0x4D, 0x4D, 0x00, 0x2A)))
        val avif = bytes(0, 0, 0, 0x1C) + ascii("ftypavif") + bytes(0, 0, 0, 0)
        assertEquals(ImageType("image/avif", "avif"), ImageTypeSniffer.sniff(avif))
    }

    @Test
    fun 认不出来就是未知_不许猜() {
        assertNull("纯文本不是图片", ImageTypeSniffer.sniff(ascii("hello, world!")))
        // ZIP 的 PK 头也不是图片：归档里被误当成图片的条目会落到这里
        assertNull(ImageTypeSniffer.sniff(bytes(0x50, 0x4B, 0x03, 0x04)))
    }

    @Test
    fun 空文件与残头都返回未知() {
        assertNull(ImageTypeSniffer.sniff(ByteArray(0)))
        // 只有两个字节的 JPEG 头：不足 3 字节，不能算命中
        assertNull(ImageTypeSniffer.sniff(bytes(0xFF, 0xD8)))
        // 传进来的长度比数组短时只按实际长度判断
        assertNull(ImageTypeSniffer.sniff(bytes(0xFF, 0xD8, 0xFF), 2))
    }

    @Test
    fun 扩展名按真实类型回填_没扩展名补上_不匹配的换掉() {
        val png = ImageType("image/png", "png")
        assertEquals("a.png", ImageTypeSniffer.fileNameWithSniffedExtension("a", png))
        // 名字里写着 jpg、内容其实是 png：以内容为准
        assertEquals("a.png", ImageTypeSniffer.fileNameWithSniffedExtension("a.jpg", png))
        // 大写扩展名归一
        assertEquals("shot.png", ImageTypeSniffer.fileNameWithSniffedExtension("shot.JPG", png))
        // 多个点只换最后一段
        assertEquals("v1.2.png", ImageTypeSniffer.fileNameWithSniffedExtension("v1.2.jpeg", png))
    }

    @Test
    fun 类型未知时文件名原样保留() {
        assertEquals("odd.bin", ImageTypeSniffer.fileNameWithSniffedExtension("odd.bin", null))
        assertEquals("noext", ImageTypeSniffer.fileNameWithSniffedExtension("noext", null))
    }
}
