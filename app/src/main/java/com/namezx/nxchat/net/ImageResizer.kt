package com.namezx.nxchat.net

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import com.namezx.nxchat.BuildConfig

/**
 * 上传前的图片缩图：长边超过 4096 像素的图先按比例缩小再上传。
 *
 * 为什么必须有这一步：相机直出、48MP 原图、长截图拼接的长边动辄 6000～12000 像素。这类图上传本身能过，
 * 但带它的 file_id 发消息会被服务端拒掉，用户看到的是整轮对话失败；历史会话里再引用同一张图时
 * 补传的仍是原图，每次都失败，绕不过去。上游 chat-demo 在 v0.1.3 修的就是这个
 * （`src/utils/resizeUploadImage.ts`：`MAX_IMAGE_EDGE = 4096`，超限按 `4096 / 最长边` 等比缩小；
 * 接入点 `src/services/api/client.ts:116` 用 `purpose === null` 判断，即只对图片生效）。
 *
 * 规则：
 * - 只处理图片（[isImage] 由调用方按 MIME / 扩展名判定），文档类原样返回，不做任何解码；
 * - 先用 `inJustDecodeBounds` 只读宽高（不分配像素内存）；长边不超过 4096 时**原样返回**，不重编码；
 * - 超限时先按 `inSampleSize` 降采样解码（避免 8000×6000 直接按原尺寸分配约 190MB 内存），
 *   再把长边重采样到恰好 4096；
 * - 统一编码成 JPEG，质量 100（上游 `resizeUploadImage.ts:52` 的 `canvas.toBlob(..., 1)` 就是最高质量，
 *   取到上游值所以不用 90 的兜底）。上游对 JPEG/WebP 保原格式、其余转 PNG；我们统一转 JPEG 是有意的取舍：
 *   服务端只需要一种解码路径，代价是带透明通道的 PNG 截图会丢掉透明（JPEG 没有 alpha 通道）。
 *   文件名后缀跟着实际编码改成 jpg，MIME 一并改成 image/jpeg，两者不许对不上；
 * - 缩图失败（解码失败、内存不足、编码失败）**一律退回原图**并记一条调试日志：宁可让服务端拒一次，
 *   也不能因为缩图把本来就传得上去的文件弄成传不上去；
 * - 例外：HEIC / HEIF / AVIF 服务端不接受，**无论尺寸都先在本机解码转成 JPEG 再上传**（长边仍受 4096 限制）。
 *   这类图解码/编码失败时不按原图上传，标记 [Prepared.conversionFailed]，由调用方提示用户换图；
 * - 动图只保留首帧（解码出来就是第一帧），这是上游的已知取舍，照做。
 */
object ImageResizer {

    /** 上传图片的长边上限（`resizeUploadImage.ts:4`）。 */
    const val MAX_IMAGE_EDGE = 4096

    /** JPEG 质量，0～100。上游用 `1`（最高），对应这里的 100。 */
    const val JPEG_QUALITY = 100

    /** 缩图后统一的 MIME，与 [jpegNameOf] 给出的后缀必须成对。 */
    private const val JPEG_MIME = "image/jpeg"

    private const val TAG = "ImageResizer"

    /** 解码最多试几次：首次按理想采样率，内存不够就加倍降采样再试。 */
    private const val DECODE_ATTEMPTS = 3

    /**
     * 一次上传准备的结果。
     *
     * [bytes] 可能就是传进来的原字节数组本身（没缩图、或缩图失败退回），调用方不要原地修改它。
     * [width]/[height] 是**实际编码进 [bytes] 的像素尺寸**；读不出尺寸时是 0。
     */
    data class Prepared(
        val bytes: ByteArray,
        val fileName: String,
        val mimeType: String,
        /** 是否发生重编码（缩图或转码为 JPEG）。 */
        val resized: Boolean,
        val width: Int,
        val height: Int,
        val originalWidth: Int,
        val originalHeight: Int,
        /** HEIC / HEIF / AVIF 在本机解码或转码失败：调用方不要上传原图，提示用户换图。 */
        val conversionFailed: Boolean = false,
    )

    /** 服务端上传接口不接受的图片扩展名（开源 chat-demo 的上传白名单同样不含 heic/heif）。 */
    private val SERVER_UNSUPPORTED_IMAGE_EXTS = setOf("heic", "heif", "avif")

    /** 服务端上传接口不接受的图片 MIME（含序列变体）。 */
    private val SERVER_UNSUPPORTED_IMAGE_MIMES = setOf(
        "image/heic", "image/heif", "image/avif",
        "image/heic-sequence", "image/heif-sequence", "image/avif-sequence",
    )

    /** 是否必须在客户端转成 JPEG 才能上传（按文件名后缀或 MIME 判定）。 */
    internal fun needsJpegConversion(fileName: String, mimeType: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val mime = mimeType.substringBefore(';').trim().lowercase()
        return ext in SERVER_UNSUPPORTED_IMAGE_EXTS || mime in SERVER_UNSUPPORTED_IMAGE_MIMES
    }

    /**
     * 上传前处理一张附件：图片超限就缩，其余情况原样返回。
     *
     * 这是阻塞调用（解码、缩放、编码都是同步的），要在 IO 线程上跑。
     */
    fun prepare(bytes: ByteArray, fileName: String, mimeType: String, isImage: Boolean): Prepared =
        prepareWith(bytes, fileName, mimeType, isImage, AndroidBitmapCodec, ::debugLog)

    /**
     * 规则本体，位图操作经 [codec] 注入。
     *
     * 拆出这一层只为让本地单元测试能真跑规则：`android.graphics.Bitmap` 在 JVM 单测里是空壳
     * （android.jar 的方法一律抛 not mocked，项目没引 Robolectric），真解码只能上设备验。
     *
     * @param log 调试日志出口；发布构建里由 [debugLog] 拦掉，测试里换成收集器。
     */
    internal fun <B : Any> prepareWith(
        bytes: ByteArray,
        fileName: String,
        mimeType: String,
        isImage: Boolean,
        codec: ImageCodec<B>,
        log: (String) -> Unit,
    ): Prepared {
        val untouched = Prepared(bytes, fileName, mimeType, false, 0, 0, 0, 0)
        if (!isImage) return untouched
        val mustConvert = needsJpegConversion(fileName, mimeType)

        val size = try {
            codec.bounds(bytes)
        } catch (e: Exception) {
            null
        }
        if (size == null || size.width <= 0 || size.height <= 0) {
            // 解不出尺寸：不是位图（改过后缀的伪图片）、或是本机解码器不认的格式（旧系统的 HEIC/AVIF）
            log("缩图：读不出图片尺寸，按原图上传（$fileName）")
            return if (mustConvert) untouched.copy(conversionFailed = true) else untouched
        }
        val longest = max(size.width, size.height)
        val oversized = longest > MAX_IMAGE_EDGE
        if (!oversized && !mustConvert) {
            // 没超限就一点都不动：重编码只会掉画质、还会把动图变成静图
            return untouched.copy(
                width = size.width,
                height = size.height,
                originalWidth = size.width,
                originalHeight = size.height,
            )
        }

        // 目标尺寸：宽高同乘「长边上限 ÷ 原长边」；极细长图的短边可能舍入成 0，至少留 1 像素（上游同样取 max(1, ...)）
        val scale = MAX_IMAGE_EDGE.toDouble() / longest
        val targetWidth = max(1, (size.width * scale).roundToInt())
        val targetHeight = max(1, (size.height * scale).roundToInt())

        val decoded = decodeWithRetry(codec, bytes, longest)
        if (decoded == null) {
            log("缩图：解码失败，按原图上传（$fileName，${size.width}×${size.height}）")
            return if (mustConvert) untouched.copy(conversionFailed = true) else untouched
        }

        val encoded = encodeScaled(codec, decoded, targetWidth, targetHeight)
        if (encoded == null) {
            log("缩图：编码失败，按原图上传（$fileName，${size.width}×${size.height}）")
            return if (mustConvert) untouched.copy(conversionFailed = true) else untouched
        }
        if (oversized) {
            log(
                "缩图：${size.width}×${size.height} → ${encoded.second.width}×${encoded.second.height}，" +
                    "字节 ${bytes.size}→${encoded.first.size}",
            )
        } else {
            log(
                "转码：${size.width}×${size.height} 转为 JPEG（$fileName），" +
                    "字节 ${bytes.size}→${encoded.first.size}",
            )
        }
        return Prepared(
            bytes = encoded.first,
            fileName = jpegNameOf(fileName),
            mimeType = JPEG_MIME,
            resized = true,
            width = encoded.second.width,
            height = encoded.second.height,
            originalWidth = size.width,
            originalHeight = size.height,
        )
    }

    /**
     * 降采样倍率：一直翻倍到「再翻一倍就低于上限」为止，保证解出来的长边仍 ≥ 4096
     * （少丢分辨率），剩下的零头交给 [encodeScaled] 里的重采样补成恰好 4096。
     */
    internal fun sampleSizeFor(longestEdge: Int): Int {
        var sample = 1
        while (longestEdge / (sample * 2) >= MAX_IMAGE_EDGE) sample *= 2
        return sample
    }

    /**
     * 缩图后的文件名：统一编码成 JPEG，后缀跟着实际编码走。
     *
     * 上游的写法是 `file.name.replace(/\.[^.]*$/, '') + '.' + extension`，这里等价：
     * 有后缀就把后缀换掉，没有后缀就补一个。
     */
    internal fun jpegNameOf(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        return "$base.jpg"
    }

    /** 解码：内存不足或解码器拒绝时翻倍降采样重试，最多 [DECODE_ATTEMPTS] 次。 */
    private fun <B : Any> decodeWithRetry(codec: ImageCodec<B>, bytes: ByteArray, longest: Int): Decoded<B>? {
        var sample = sampleSizeFor(longest)
        repeat(DECODE_ATTEMPTS) { attempt ->
            // OutOfMemoryError 也要接：48MP 解一次就要接近 200MB，接不住就是整个应用崩掉，
            // 而这里失败的代价只是「按原图上传」。
            val decoded = runCatching { codec.decodeSampled(bytes, sample) }.getOrNull()
            if (decoded != null && decoded.width > 0 && decoded.height > 0) return decoded
            if (attempt < DECODE_ATTEMPTS - 1) sample *= 2
        }
        return null
    }

    /**
     * 把解码结果缩到目标尺寸再编码成 JPEG。
     *
     * 只有「降采样后长边仍超限」才重采样；已经不超过 4096 时不做上采样（宁可小一点也不放大）。
     */
    private fun <B : Any> encodeScaled(
        codec: ImageCodec<B>,
        decoded: Decoded<B>,
        targetWidth: Int,
        targetHeight: Int,
    ): Pair<ByteArray, Size>? {
        var source = decoded.image
        var width = decoded.width
        var height = decoded.height
        try {
            if (max(width, height) > MAX_IMAGE_EDGE) {
                val scaled = codec.scale(source, targetWidth, targetHeight) ?: return null
                if (scaled !== source) codec.release(source)
                source = scaled
                width = targetWidth
                height = targetHeight
            }
            val encoded = codec.encodeJpeg(source, JPEG_QUALITY)?.takeIf { it.isNotEmpty() } ?: return null
            return encoded to Size(width, height)
        } finally {
            codec.release(source)
        }
    }

    /** 像素尺寸。 */
    internal data class Size(val width: Int, val height: Int)

    /** 解码结果：位图对象 + 实际像素尺寸（`inSampleSize` 的真实结果以解码器为准，不按公式猜）。 */
    internal data class Decoded<B : Any>(val image: B, val width: Int, val height: Int)

    /**
     * 位图操作的抽象。生产实现只有 [AndroidBitmapCodec]；测试注入假实现，走的是同一套规则代码。
     */
    internal interface ImageCodec<B : Any> {
        /** 只读宽高（`inJustDecodeBounds`），读不出来返回 null。 */
        fun bounds(bytes: ByteArray): Size?

        /** 按 `inSampleSize` 降采样解码。 */
        fun decodeSampled(bytes: ByteArray, inSampleSize: Int): Decoded<B>?

        /** 重采样到指定尺寸。 */
        fun scale(source: B, width: Int, height: Int): B?

        /** 编码成 JPEG，失败返回 null。 */
        fun encodeJpeg(source: B, quality: Int): ByteArray?

        /** 回收位图占用的内存（真机上是堆外图形内存，不回收会攒出内存不足）。 */
        fun release(source: B)
    }

    /** 真机实现：`BitmapFactory` 读尺寸与解码、`createScaledBitmap` 重采样、`Bitmap.compress` 编码。 */
    private object AndroidBitmapCodec : ImageCodec<Bitmap> {
        override fun bounds(bytes: ByteArray): Size? {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            return if (options.outWidth > 0 && options.outHeight > 0) {
                Size(options.outWidth, options.outHeight)
            } else {
                null
            }
        }

        override fun decodeSampled(bytes: ByteArray, inSampleSize: Int): Decoded<Bitmap>? {
            val options = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize.coerceAtLeast(1)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
            return Decoded(bitmap, bitmap.width, bitmap.height)
        }

        override fun scale(source: Bitmap, width: Int, height: Int): Bitmap? =
            runCatching { Bitmap.createScaledBitmap(source, width, height, true) }.getOrNull()

        override fun encodeJpeg(source: Bitmap, quality: Int): ByteArray? = runCatching {
            ByteArrayOutputStream(1 shl 16).use { out ->
                if (source.compress(Bitmap.CompressFormat.JPEG, quality, out)) out.toByteArray() else null
            }
        }.getOrNull()

        /** 位图占的是堆外图形内存，用完必须回收，否则连着选几张 48MP 的图就会内存不足。 */
        override fun release(source: Bitmap) {
            if (!source.isRecycled) source.recycle()
        }
    }

    /** 调试日志：发布构建里不打（缩图是热路径，日志也要能整条关掉）。 */
    private fun debugLog(message: String) {
        if (BuildConfig.DEBUG) Log.d(TAG, message)
    }
}
