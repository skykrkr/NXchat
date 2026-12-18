package com.namezx.nxchat.net

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 语音识别（ASR）：把一段 WAV 转成文字。
 *
 * 打的不是聊天那条 `/anthropic/v1/messages`，而是语音工具口
 * `POST {origin}/v1/tools/asr`（开源 chat-demo 前端 `src/services/api/speech.ts`：
 * `TOOLS_BASE_URL = ${API_ORIGIN}/v1/tools`，`form.append('file', audio, 'recording.wav')`）。
 *
 * 契约（同 `speech.ts`）：multipart 里一个 `file` 部件；音频为 WAV（单声道 16-bit PCM）
 * 或 Ogg Opus，时长 ≤120 秒、大小 ≤8 MiB；鉴权用 `Authorization: Bearer <API Key>`；
 * 成功返回 JSON `{"text": "..."}`，没有别的字段可用。
 *
 * 为什么走开放接口：语音工具端点只认 API Key，不依赖登录态；
 * 应用内不保存用户账号，所以只走这条可用的公开路径。
 */
object SpeechApi {

    /** 语音工具的路径前缀。 */
    private const val TOOLS_PATH = "/v1/tools"

    /** 上传文件名固定这个：接口按扩展名判容器，随便起的名字会被拒。 */
    private const val UPLOAD_NAME = "recording.wav"

    private val WAV = "audio/wav".toMediaType()

    /**
     * 一次性请求，但要比聊天宽松：一段 120 秒的 WAV 在小上行带宽上光上传就要几十秒，
     * 识别本身也不是瞬时返回，读写超时给紧了会把正常请求判成失败。
     */
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 转写一段 WAV，返回识别出的文字（可能是空串，服务端认定没人说话时如此）。
     *
     * 失败一律抛 [ApiError]：界面对照着分类给中文提示，不用解析文案猜原因。
     */
    suspend fun transcribe(apiKey: String, wav: ByteArray): String = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            // 本地前置校验，没有 HTTP 状态码。用 0 表达「没发出去」，
            // 文案由 describeTranscribeError 原样取出，不会拼成「HTTP 0」。
            throw ApiError.Http(0, MISSING_KEY)
        }
        if (wav.size <= WavEncoder.HEADER_BYTES) {
            // 只有头没有采样：发出去也是白跑一趟，还占一次往返
            throw ApiError.Http(0, EMPTY_AUDIO)
        }
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", UPLOAD_NAME, wav.toRequestBody(WAV))
            .build()
        val request = Request.Builder()
            .url(ApiClient.apiOrigin + TOOLS_PATH + "/asr")
            .header("Authorization", "Bearer $apiKey")
            .post(body)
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
        val value = root?.get("text")
        // 只认 { "text": String } 这一种形状：缺了就说明中间有东西改了响应，
        // 直接把原文当识别结果填进输入框会变成一堆 JSON
        val spoken = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw ApiError.Protocol(200, payload.take(MAX_ERROR_TEXT))
        spoken
    }

    /** 没填 Key 时的提示；与聊天侧 `ApiClient.stream` 的措辞一致。 */
    const val MISSING_KEY = "未填写 API Key，请先在设置里填入"

    /** 录到的是空音频。 */
    const val EMPTY_AUDIO = "没有听到声音，请再说一次"

    private const val MAX_ERROR_TEXT = 300
}

/**
 * 把 [SpeechApi.transcribe] 抛出的异常翻成一句中文，按失败类别给可操作的提示：
 * 网络失败 / 识别中断 / 其他识别失败。文案为本项目自写。
 *
 * 鉴权与参数类错误直接把服务端那句带出来：只说「识别失败」会让用户不知道要换 Key。
 */
internal fun describeTranscribeError(error: Throwable): String {
    val api = error as? ApiError
    return when {
        // status == 0 是本地前置校验（没填 Key / 空音频），[ApiError.Http.detail] 本身就是人话
        api is ApiError.Http && api.status == 0 -> api.detail
        api is ApiError.Network -> "网络连接异常，请稍后重试"
        api is ApiError.Http && api.status == 401 -> "API Key 无效或已过期，请到设置里重新填写"
        api is ApiError.Http && api.status == 413 -> "录音太长，请缩短后重试"
        api is ApiError.Http && api.status == 429 -> "请求太频繁，请稍后再试"
        api != null -> api.describe()
        else -> "语音识别失败，请稍后重试"
    }
}
