package com.namezx.nxchat.net

import kotlin.math.abs
import kotlin.math.max
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 上传前缩图的规则（上游 chat-demo v0.1.3 `src/utils/resizeUploadImage.ts`）。
 *
 * 用假编解码器（[FakeCodec]）跑**真实规则代码**：本地 JVM 单测里 `android.graphics.Bitmap` 是空壳
 * （android.jar 的方法一律抛 not mocked，项目没引 Robolectric），真解码只能上设备验。
 * 假编解码器把「编码结果」写成 `宽x高` 的字节，所以下面断言读的是**真正编码出来的尺寸**，
 * 而不是缩图函数自己报的数字——报的和编码对不上，测试就会挂。
 */
class ImageResizerTest {

    @Test
    fun `8000x6000 缩到长边 4096，文件名与 MIME 一起改成 jpg`() {
        val original = "原始图片字节".toByteArray()
        val codec = FakeCodec(ImageResizer.Size(8000, 6000))

        val result = resize(original, "IMG_0001.png", "image/png", codec)

        assertTrue("应当发生缩图", result.resized)
        assertFalse("缩图后的字节不能是原数组", result.bytes === original)
        assertEquals(4096, result.width)
        assertEquals(3072, result.height)
        // 编码结果与上报尺寸必须一致
        assertEquals(ImageResizer.Size(4096, 3072), encodedSizeOf(result.bytes))
        assertEquals("IMG_0001.jpg", result.fileName)
        assertEquals("image/jpeg", result.mimeType)
        assertEquals(8000, result.originalWidth)
        assertEquals(6000, result.originalHeight)
    }

    @Test
    fun `长边不超过 4096 的图原样返回，不重编码`() {
        listOf(ImageResizer.Size(4096, 3000), ImageResizer.Size(3000, 4096), ImageResizer.Size(800, 600))
            .forEach { size ->
                val original = "小图".toByteArray()
                val codec = FakeCodec(size)

                val result = resize(original, "a.png", "image/png", codec)

                assertSame("没超限就必须是同一个数组（不重编码）", original, result.bytes)
                assertFalse(result.resized)
                assertEquals("不该调编码器", 0, codec.encodeCalls)
                assertEquals("a.png", result.fileName)
                assertEquals("image/png", result.mimeType)
                assertEquals(size.width, result.width)
                assertEquals(size.height, result.height)
            }
    }

    @Test
    fun `HEIC 小图也转成 JPEG，文件名与 MIME 一起改`() {
        val original = "heic 原始字节".toByteArray()
        val codec = FakeCodec(ImageResizer.Size(4000, 3000))

        val result = resize(original, "IMG20261219021848.heic", "image/heic", codec)

        assertTrue("HEIC 即使没超限也要转码", result.resized)
        assertFalse("转码后的字节不能是原数组", result.bytes === original)
        assertEquals(ImageResizer.Size(4000, 3000), encodedSizeOf(result.bytes))
        assertEquals("IMG20261219021848.jpg", result.fileName)
        assertEquals("image/jpeg", result.mimeType)
        assertEquals(4000, result.width)
        assertEquals(3000, result.height)
        assertEquals(4000, result.originalWidth)
        assertEquals(3000, result.originalHeight)
        assertFalse(result.conversionFailed)
        assertEquals("没超限不应缩放", 0, codec.scaleCalls)
    }

    @Test
    fun `HEIF 与 AVIF 按扩展名或 MIME 都转成 JPEG`() {
        listOf(
            Triple("a.heif", "image/heif", "a.jpg"),
            Triple("b.avif", "image/avif", "b.jpg"),
            Triple("c.bin", "image/heic", "c.jpg"),
            Triple("d.HEIC", "application/octet-stream", "d.jpg"),
        ).forEach { (name, mime, expectedName) ->
            val result = resize("x".toByteArray(), name, mime, FakeCodec(ImageResizer.Size(800, 600)))

            assertTrue("$name / $mime 应转码", result.resized)
            assertEquals(ImageResizer.Size(800, 600), encodedSizeOf(result.bytes))
            assertEquals(expectedName, result.fileName)
            assertEquals("image/jpeg", result.mimeType)
            assertFalse(result.conversionFailed)
        }
    }

    @Test
    fun `HEIC 超限时缩到长边 4096 并转成 JPEG`() {
        val result = resize("heic".toByteArray(), "big.heic", "image/heic", FakeCodec(ImageResizer.Size(8000, 6000)))

        assertTrue(result.resized)
        assertEquals(ImageResizer.Size(4096, 3072), encodedSizeOf(result.bytes))
        assertEquals("big.jpg", result.fileName)
        assertEquals("image/jpeg", result.mimeType)
        assertFalse(result.conversionFailed)
    }

    @Test
    fun `HEIC 解码失败标记 conversionFailed，不回退原图上传`() {
        val original = "heic".toByteArray()
        val codec = FakeCodec(ImageResizer.Size(4000, 3000), failDecodeTimes = Int.MAX_VALUE)

        val result = resize(original, "IMG.heic", "image/heic", codec)

        assertTrue(result.conversionFailed)
        assertSame(original, result.bytes)
        assertFalse(result.resized)
        assertEquals("IMG.heic", result.fileName)
        assertEquals("image/heic", result.mimeType)
    }

    @Test
    fun `HEIC 读不出尺寸或编码失败都标记 conversionFailed`() {
        val noBounds = resize("heic".toByteArray(), "a.heic", "image/heic", FakeCodec(null))
        assertTrue(noBounds.conversionFailed)

        val encodeFail = resize("heic".toByteArray(), "b.heic", "image/heic",
            FakeCodec(ImageResizer.Size(800, 600), failEncode = true))
        assertTrue(encodeFail.conversionFailed)
    }

    @Test
    fun `needsJpegConversion 只认 HEIC HEIF AVIF`() {
        assertTrue(ImageResizer.needsJpegConversion("a.heic", "image/heic"))
        assertTrue(ImageResizer.needsJpegConversion("a.HEIF", "application/octet-stream"))
        assertTrue(ImageResizer.needsJpegConversion("a", "image/heic-sequence"))
        assertTrue(ImageResizer.needsJpegConversion("a.avif", "image/jpeg"))
        assertFalse(ImageResizer.needsJpegConversion("a.jpg", "image/jpeg"))
        assertFalse(ImageResizer.needsJpegConversion("a.png", "image/png"))
        assertFalse(ImageResizer.needsJpegConversion("a.webp", "image/webp"))
    }

    @Test
    fun `缩图后长边不超过 4096 且宽高比误差不超过百分之一`() {
        listOf(
            ImageResizer.Size(8000, 6000),
            ImageResizer.Size(6000, 8000),
            ImageResizer.Size(12000, 9000),
            ImageResizer.Size(10000, 1000),
            ImageResizer.Size(4097, 2048),
        ).forEach { size ->
            val result = resize("x".toByteArray(), "shot.png", "image/png", FakeCodec(size))
            val encoded = encodedSizeOf(result.bytes)

            assertTrue("${size.width}x${size.height} 长边超了：$encoded", max(encoded.width, encoded.height) <= ImageResizer.MAX_IMAGE_EDGE)
            val originalRatio = size.width.toDouble() / size.height
            val resizedRatio = encoded.width.toDouble() / encoded.height
            val error = abs(resizedRatio - originalRatio) / originalRatio
            assertTrue("${size.width}x${size.height} → $encoded 宽高比误差 ${error * 100}%", error <= 0.01)
        }
    }

    @Test
    fun `非图片不管尺寸都不缩`() {
        val pdf = "%PDF-1.7".toByteArray()
        val codec = FakeCodec(ImageResizer.Size(9000, 9000))

        val result = resize(pdf, "长篇报告.pdf", "application/pdf", codec, isImage = false)

        assertSame(pdf, result.bytes)
        assertFalse(result.resized)
        assertEquals("文档类不该被解码", 0, codec.boundsCalls)
        assertEquals("长篇报告.pdf", result.fileName)
        assertEquals("application/pdf", result.mimeType)
    }

    @Test
    fun `缩图失败时退回原图（解码一直失败）`() {
        val original = "原图字节".toByteArray()
        val codec = FakeCodec(ImageResizer.Size(8000, 6000), failDecodeTimes = Int.MAX_VALUE)

        val result = resize(original, "big.png", "image/png", codec)

        assertSame(original, result.bytes)
        assertFalse(result.resized)
        assertEquals("big.png", result.fileName)
        assertEquals("image/png", result.mimeType)
        assertEquals("解码失败不该走到编码", 0, codec.encodeCalls)
    }

    @Test
    fun `缩图失败时退回原图（编码失败）`() {
        val original = "原图字节".toByteArray()
        val codec = FakeCodec(ImageResizer.Size(8000, 6000), failEncode = true)

        val result = resize(original, "big.png", "image/png", codec)

        assertSame(original, result.bytes)
        assertFalse(result.resized)
        assertEquals("big.png", result.fileName)
        assertEquals("image/png", result.mimeType)
    }

    @Test
    fun `读不出尺寸的图片退回原图（改过后缀的伪图片）`() {
        val original = "其实是文本".toByteArray()
        val codec = FakeCodec(original = null)

        val result = resize(original, "fake.jpg", "image/jpeg", codec)

        assertSame(original, result.bytes)
        assertFalse(result.resized)
        assertEquals(0, result.width)
        assertEquals("fake.jpg", result.fileName)
    }

    @Test
    fun `内存不足时翻倍降采样重试`() {
        val codec = FakeCodec(ImageResizer.Size(8000, 6000), failDecodeTimes = 1)

        val result = resize("原图".toByteArray(), "huge.jpg", "image/jpeg", codec)

        assertTrue("重试应当成功", result.resized)
        assertEquals("首轮采样率 1，失败后翻倍到 2", 2, codec.lastDecodeSample)
        val encoded = encodedSizeOf(result.bytes)
        assertTrue("$encoded 超了", max(encoded.width, encoded.height) <= ImageResizer.MAX_IMAGE_EDGE)
    }

    @Test
    fun `缩图日志一行，写明尺寸与字节变化`() {
        val original = ByteArray(1234)
        val codec = FakeCodec(ImageResizer.Size(8000, 6000))
        val logs = mutableListOf<String>()

        val result = ImageResizer.prepareWith(original, "a.png", "image/png", true, codec, logs::add)

        assertEquals(1, logs.size)
        assertEquals("缩图：8000×6000 → 4096×3072，字节 1234→${result.bytes.size}", logs.single())
        assertTrue(logs.single().contains("字节 1234→9"))
    }

    @Test
    fun `采样率取 2 的幂且解出来仍不小于上限`() {
        assertEquals(1, ImageResizer.sampleSizeFor(4096))
        assertEquals(1, ImageResizer.sampleSizeFor(8000))
        assertEquals(2, ImageResizer.sampleSizeFor(12000))
        assertEquals(4, ImageResizer.sampleSizeFor(20000))
    }

    @Test
    fun `缩图后后缀跟实际编码改`() {
        assertEquals("a.jpg", ImageResizer.jpegNameOf("a.png"))
        assertEquals("a.b.jpg", ImageResizer.jpegNameOf("a.b.PNG"))
        assertEquals("没有后缀.jpg", ImageResizer.jpegNameOf("没有后缀"))
        assertEquals(".hidden.jpg", ImageResizer.jpegNameOf(".hidden"))
    }

    private fun resize(
        bytes: ByteArray,
        fileName: String,
        mimeType: String,
        codec: FakeCodec,
        isImage: Boolean = true,
    ): ImageResizer.Prepared = ImageResizer.prepareWith(bytes, fileName, mimeType, isImage, codec) {}

    /** 假编码器把尺寸写进字节，测试从这里读「真正编码出来的尺寸」。 */
    private fun encodedSizeOf(bytes: ByteArray): ImageResizer.Size {
        val text = bytes.toString(Charsets.UTF_8)
        val parts = text.split('x')
        assertEquals("编码结果应当是 宽x高：$text", 2, parts.size)
        return ImageResizer.Size(parts[0].toInt(), parts[1].toInt())
    }
}

/** 测试用的假图片：只有宽高。 */
private class FakeImage(val width: Int, val height: Int)

/**
 * 假编解码器：按 `inSampleSize` 把尺寸除下去，编码成 `宽x高` 文本。
 *
 * @param original 读出来的原始尺寸，null 表示「读不出尺寸」（不是图片）
 * @param failDecodeTimes 前几次解码抛内存不足
 * @param failEncode 编码是否返回 null
 */
private class FakeCodec(
    private val original: ImageResizer.Size?,
    private val failDecodeTimes: Int = 0,
    private val failEncode: Boolean = false,
) : ImageResizer.ImageCodec<FakeImage> {

    var boundsCalls = 0
        private set
    var encodeCalls = 0
        private set
    var scaleCalls = 0
        private set
    var lastDecodeSample = 0
        private set
    private var decodeCalls = 0

    override fun bounds(bytes: ByteArray): ImageResizer.Size? {
        boundsCalls += 1
        return original
    }

    override fun decodeSampled(bytes: ByteArray, inSampleSize: Int): ImageResizer.Decoded<FakeImage>? {
        decodeCalls += 1
        lastDecodeSample = inSampleSize
        if (decodeCalls <= failDecodeTimes) throw OutOfMemoryError("模拟内存不足")
        val size = original ?: return null
        val width = max(1, size.width / inSampleSize)
        val height = max(1, size.height / inSampleSize)
        return ImageResizer.Decoded(FakeImage(width, height), width, height)
    }

    override fun scale(source: FakeImage, width: Int, height: Int): FakeImage {
        scaleCalls += 1
        return FakeImage(width, height)
    }

    override fun encodeJpeg(source: FakeImage, quality: Int): ByteArray? {
        encodeCalls += 1
        assertEquals("质量必须取上游值 1（即 100）", ImageResizer.JPEG_QUALITY, quality)
        if (failEncode) return null
        return "${source.width}x${source.height}".toByteArray()
    }

    override fun release(source: FakeImage) = Unit
}
