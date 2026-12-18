package com.namezx.nxchat.net

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 附件上传（Files API）与消息里的文件块。
 *
 * 契约依据是开源 chat-demo 前端（MIT）的 Files API 用法；应用内不保存用户账号，
 * 只走 API Key 可用的开放接口。
 *
 * 接口约定：
 * - 上传 `POST {origin}/anthropic/v1/files`，multipart，头 `x-api-key` +
 *   `anthropic-beta: files-api-2025-04-14`（`src/services/api/client.ts:16-17,102-117`）；
 * - `purpose` 只有两种取值，且**图片不发这个字段**：PDF/Word/PPT 要服务端做版面解析，
 *   用 `rich_layout_recognition`；纯文本、代码、表格、电子书用 `user_data`
 *   （`src/services/attachments.ts:getUploadPurpose`）。
 */
object FilesApi {

    /** 引用 Files API 的文件时必带的测试版开关；纯文本聊天不必带。 */
    const val FILES_BETA = "files-api-2025-04-14"

    /** Files API 在 Anthropic 兼容前缀下的路径。 */
    private const val FILES_PATH = "$ANTHROPIC_PATH/files"

    /** 单文件上限：需要版面解析的 64MB、user_data 32MB（`attachments.ts` 的 MAX_SIZE_MB / MAX_USER_DATA_SIZE_MB）。 */
    const val MAX_SIZE_MB = 64
    const val MAX_USER_DATA_SIZE_MB = 32

    /** 单会话附件数上限（`attachments.ts` 的 MAX_COUNT）。 */
    const val MAX_COUNT = 50

    /** 传输用普通超时即可：上传是同步等结果的，没有长静默。 */
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(180, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 上传一个文件，返回服务端给的 file_id（[FileObject.id]）。
     *
     * @param purpose 传 [purposeFor] 的结果；图片传 null（等于整个字段不出现）。
     */
    suspend fun upload(
        apiKey: String,
        bytes: ByteArray,
        fileName: String,
        mimeType: String,
        purpose: String?,
    ): FileObject = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) throw ApiError.Http(0, MISSING_KEY)
        val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
        // purpose 必须排在 file 前面：multipart 是按顺序解析的，反了服务端读不到 purpose
        if (purpose != null) builder.addFormDataPart("purpose", purpose)
        builder.addFormDataPart("file", fileName, bytes.toRequestBody(safeMediaType(mimeType)))
        val request = Request.Builder()
            .url(ApiClient.apiOrigin + FILES_PATH)
            .header("x-api-key", apiKey)
            .header("anthropic-beta", FILES_BETA)
            .post(builder.build())
            .build()

        val payload = try {
            client.newCall(request).execute().use { response ->
                val text = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
                if (!response.isSuccessful) {
                    val detail = errorMessageOf(runCatching { appJson.parseToJsonElement(text) }.getOrNull())
                        ?: text.take(MAX_ERROR_TEXT)
                    throw ApiError.Http(response.code, detail.ifBlank { response.message })
                }
                text
            }
        } catch (e: ApiError) {
            throw e
        } catch (e: IOException) {
            throw ApiError.Network(e)
        }

        val root = runCatching { appJson.parseToJsonElement(payload).jsonObject }.getOrNull()
            ?: throw ApiError.Protocol(200, payload.take(MAX_ERROR_TEXT))
        val id = (root["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw ApiError.Protocol(200, payload.take(MAX_ERROR_TEXT))
        FileObject(
            id = id,
            sizeBytes = (root["size_bytes"] as? JsonPrimitive)?.content?.toLongOrNull() ?: bytes.size.toLong(),
            filename = (root["filename"] as? JsonPrimitive)?.content ?: fileName,
            mimeType = (root["mime_type"] as? JsonPrimitive)?.content ?: mimeType,
        )
    }

    /** 删掉服务端的一个文件（`DELETE /anthropic/v1/files/{file_id}`，`client.ts:119-125`）。 */
    suspend fun delete(apiKey: String, fileId: String): Unit = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(ApiClient.apiOrigin + FILES_PATH + "/" + fileId)
            .header("x-api-key", apiKey)
            .header("anthropic-beta", FILES_BETA)
            .delete()
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val text = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
                    val detail = errorMessageOf(runCatching { appJson.parseToJsonElement(text) }.getOrNull())
                        ?: text.take(MAX_ERROR_TEXT)
                    throw ApiError.Http(response.code, detail.ifBlank { response.message })
                }
            }
        } catch (e: ApiError) {
            throw e
        } catch (e: IOException) {
            throw ApiError.Network(e)
        }
    }

    /**
     * 按文件类型选 purpose；返回 null 表示「这个字段不发」（图片）。
     *
     * 三条分支照上游 `attachments.ts:getUploadPurpose` 与 `LAYOUT_RECOGNITION_EXTS`：
     * 图片不发、要版面解析的（pdf/doc/docx/ppt/pptx）用 rich_layout_recognition、其余 user_data。
     */
    fun purposeFor(fileName: String, isImage: Boolean): String? = when {
        isImage -> null
        extensionOf(fileName) in LAYOUT_RECOGNITION_EXTS -> PURPOSE_RICH_LAYOUT
        else -> PURPOSE_USER_DATA
    }

    /** 这个文件按 purpose 允许的最大字节数（图片走 64MB 那一档，与上游 getMaxSizeMB 一致）。 */
    fun maxBytesFor(fileName: String, isImage: Boolean): Long {
        val mb = if (purposeFor(fileName, isImage) == PURPOSE_USER_DATA) MAX_USER_DATA_SIZE_MB else MAX_SIZE_MB
        return mb.toLong() * 1024 * 1024
    }

    /** 扩展名（小写、不含点）；没有扩展名时为空串。 */
    fun extensionOf(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) fileName.substring(dot + 1).lowercase() else ""
    }

    /** 需要服务端做版面解析的扩展名（`attachments.ts:LAYOUT_RECOGNITION_EXTS`）。 */
    val LAYOUT_RECOGNITION_EXTS = setOf("pdf", "doc", "docx", "ppt", "pptx")

    const val PURPOSE_RICH_LAYOUT = "rich_layout_recognition"
    const val PURPOSE_USER_DATA = "user_data"

    const val MISSING_KEY = "未填写 API Key，请先在设置里填入"

    private const val MAX_ERROR_TEXT = 300

    /**
     * 把系统给的 MIME 转成 OkHttp 的类型对象。
     *
     * 为什么包一层：`toMediaType` 遇到畸形字符串会直接抛 IllegalArgumentException，
     * 而 MIME 来自第三方文件提供方（网盘、下载器都可能给出奇怪的取值），
     * 一个畸形字符串不该让整个上传崩掉——退回通用二进制类型，服务端照样能收。
     */
    private fun safeMediaType(mimeType: String) = runCatching {
        mimeType.ifBlank { "application/octet-stream" }.toMediaType()
    }.getOrElse { "application/octet-stream".toMediaType() }

    /** 上传成功后界面要记住的最小信息。字段对应开源 chat-demo 的 `FileObject`（`api/types.ts:238-246`）。 */
    @Serializable
    data class FileObject(
        val id: String,
        val sizeBytes: Long,
        val filename: String,
        val mimeType: String,
    )
}

/**
 * 上传失败的中文文案。
 *
 * 按失败类别分档：解析失败 / 上传文件数达到上限 / 一般上传失败 / 服务繁忙。
 * 文案为本项目自写，个别短词与开源 chat-demo 相同。
 */
internal fun describeUploadError(error: Throwable): String {
    val api = error as? ApiError
    return when {
        api is ApiError.Http && api.status == 0 -> api.detail
        api is ApiError.Network -> "网络连接异常，请稍后重试"
        api is ApiError.Http && api.status == 401 -> "API Key 无效或已过期，请到设置里重新填写"
        api is ApiError.Http && api.status == 413 -> "文件太大，请换小一点的文件"
        api is ApiError.Http && api.status == 429 -> "请求太频繁，请稍后再试"
        api is ApiError.Http && api.status >= 500 -> "服务繁忙，请稍后再试"
        api != null && api.message.orEmpty().contains("parse", ignoreCase = true) -> "解析失败"
        api != null -> "上传失败：${api.describe()}"
        else -> "上传失败"
    }
}
