package com.namezx.nxchat.net

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * 朗读音色。取值域照抄开源 chat，不自己造名字：
 *  - `services/api/speech.ts:11`：`export type TtsVoice = 'stella' | 'tide'`
 *  - `services/settings.ts:97`：没保存过时用服务端默认音色 `stella`
 *  - `components/settings/SettingsDialog.tsx:428-431` + `i18n/zh.ts:117-118`：下拉两项的文案
 */
enum class TtsVoice(val id: String, val label: String) {
    STELLA("stella", "海星（女声）"),
    TIDE("tide", "暗潮（男声）"),
    ;

    companion object {
        /** 默认音色：服务端默认就是海星（开源 chat 的 `initialTtsVoice()` 同样只认 'tide'，其余一律 stella）。 */
        val DEFAULT = STELLA

        /** 读到不认识的值（历史脏数据、旧版本写的）一律回落默认，不抛异常也不留空。 */
        fun fromId(raw: String?): TtsVoice = entries.firstOrNull { it.id == raw } ?: DEFAULT
    }
}

/**
 * 朗读开关与音色的读取口。
 *
 * 为什么不走 [com.namezx.nxchat.data.Prefs]：这两个字段由设置页那条线（settings-v2）写进
 * `data/Prefs.kt`，本文件只读不写。两边用的是**同一个 SharedPreferences 文件、同一个键名**
 * （`Prefs.kt` 的 `getSharedPreferences("chatdemo", MODE_PRIVATE)`），所以谁写谁读都不会错位。
 *
 * 为什么每次现读、不缓存：设置页改完回到聊天页要立刻生效；缓存一份就得再补一条失效通知。
 */
object TtsPrefs {
    /** 与 `data/Prefs.kt` 同一个存储文件。 */
    private const val FILE = "chatdemo"

    /** 自动朗读开关；默认 false（朗读默认关闭）。 */
    const val KEY_ENABLED = "ttsEnabled"

    /** 朗读音色；值域见 [TtsVoice]。 */
    const val KEY_VOICE = "ttsVoice"

    fun enabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun voice(context: Context): TtsVoice =
        TtsVoice.fromId(
            context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getString(KEY_VOICE, null),
        )
}

/**
 * 语音合成（TTS）：把一段**正文**合成为裸 PCM 音频。
 *
 * 打的不是聊天那条 `/anthropic/v1/messages`，而是语音工具口 `POST {origin}/v1/tools/tts`
 * （开源 chat `services/api/speech.ts:9,55-58`）：
 * ```
 * POST {API_ORIGIN}/v1/tools/tts
 * Authorization: Bearer <API Key>
 * Content-Type: application/json
 * {"text":"...","voice_id":"stella","format":"pcm","filter_markdown":true}
 * → 200，响应体是裸 PCM 字节流
 * ```
 * 音频参数：24kHz、单声道、16-bit 小端（`speech.ts:14` 的 `TTS_SAMPLE_RATE = 24000`）。
 *
 * 为什么走开放接口：登录态接口依赖用户账号与服务端已存消息，而应用内不保存用户账号；
 * 开源 chat-demo 的 `/v1/tools/tts` 只接收纯文本 + API Key，正好是我们要的形状。
 */
object TtsApi {

    /** 服务端返回的 PCM 采样率；播放侧必须按它建 AudioTrack。 */
    const val SAMPLE_RATE = 24000

    /** 每次都占两字节：16-bit 单声道。 */
    const val BYTES_PER_SAMPLE = 2

    private const val TOOLS_PATH = "/v1/tools/tts"

    private val JSON = "application/json".toMediaType()

    /**
     * 一块正文一个请求。读超时按「两次数据之间」的量级给：服务端是流式输出，
     * 只要还在出音频就不断有字节到达；读超时太紧会把慢网络下的正常合成判成失败，
     * 也不能无限等——用户点停止时期望一两秒内就安静下来（停止另有 [onCall] 直接取消请求）。
     */
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 合成一块正文，返回**还开着**的响应：裸 PCM 流（24kHz / 单声道 / 16-bit 小端）。
     *
     * 为什么返回响应而不是整段字节：开源 chat 就是「边收边播」——
     * `speech/readAloud.ts:102-131` 拿到 `stream.getReader()` 之后每读到一个 `value` 就排一次播放，
     * 服务端产出首帧就回 200，所以第一声几乎是网络往返的时间，而不是整段合成的时间。
     * 客户端照做之后，**一次请求覆盖几百字，块内部是一条连续的流**：
     * 播放侧写进去的字节之间没有断点，段与段的接缝从「每句一次」降到「每块一次」。
     *
     * 调用方必须 `use { }` 关掉它：不关连接不会还回连接池，下一次请求还得重新握手。
     * 失败一律抛 [ApiError]（与整段模式同一套状态码与中文文案）。
     *
     * [onCall] 把底层的 [Call] 交出去，让调用方在「用户点停止」时能立刻 `cancel()`。
     */
    suspend fun openStream(
        apiKey: String,
        text: String,
        voice: TtsVoice,
        onCall: (Call?) -> Unit = {},
    ): Response = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            // 本地前置校验，没有 HTTP 状态码；status 0 表示「请求没发出去」
            throw ApiError.Http(0, MISSING_KEY)
        }
        if (text.isBlank()) {
            throw ApiError.Http(0, EMPTY_TEXT)
        }
        val payload = buildJsonObject {
            put("text", text)
            put("voice_id", voice.id)
            put("format", "pcm")
            // 服务端侧再过滤一遍 markdown（代码块 / 表格 / 引用标记 / 长公式）。
            // 我们客户端也自己过滤（见 TtsText），两层不冲突：这层是保险，那层保证「代码块一个字都不读」。
            put("filter_markdown", true)
        }.toString()
        val request = Request.Builder()
            .url(ApiClient.apiOrigin + TOOLS_PATH)
            .header("Authorization", "Bearer $apiKey")
            .post(payload.toRequestBody(JSON))
            .build()

        val call = client.newCall(request)
        onCall(call)
        try {
            val response = call.execute()
            if (!response.isSuccessful) {
                val raw = runCatching { response.body?.string() ?: "" }.getOrDefault("")
                response.close()
                val detail = errorMessageOf(runCatching { appJson.parseToJsonElement(raw) }.getOrNull())
                    ?: raw.take(MAX_ERROR_TEXT)
                throw ApiError.Http(response.code, detail.ifBlank { response.message })
            }
            // 空响应体比「播放一段无声」好：那会让用户以为朗读坏了又没有任何提示
            if (response.body == null) {
                response.close()
                throw ApiError.Protocol(200, "TTS 没有返回音频")
            }
            response
        } catch (e: ApiError) {
            onCall(null)
            throw e
        } catch (e: IOException) {
            // call.cancel() 也走这里：上层已经知道是自己停的，不会再当失败弹提示
            onCall(null)
            throw ApiError.Network(e)
        }
    }

    /** 没填 Key 时的提示；与聊天侧、语音识别侧同一句措辞。 */
    const val MISSING_KEY = "未填写 API Key，请先在设置里填入"

    /** 还没有可朗读的正文（比如整段都是代码块）。 */
    const val EMPTY_TEXT = "这条回答暂时没有可朗读的正文"

    private const val MAX_ERROR_TEXT = 300
}

/**
 * 把 [TtsApi.openStream] 抛出的异常翻成一句中文，分档照开源 chat 的 `describeReadAloudError`
 * （`speech/readAloud.ts:56-74`）与上游 i18n（`i18n/zh.ts:194-195` 的 ttsUnavailable / ttsFailed）。
 *
 * 鉴权与参数类错误直接把服务端那句带出来：只说「朗读失败」会让用户不知道要换 Key。
 */
internal fun describeTtsError(error: Throwable): String {
    val api = error as? ApiError
    return when {
        // status == 0 是本地前置校验（没填 Key / 空文本），detail 本身就是人话
        api is ApiError.Http && api.status == 0 -> api.detail
        // 400：这段正文服务端无法合成（开源实现同样单列一档）
        api is ApiError.Http && api.status == 400 -> "这条回答暂时无法朗读"
        api is ApiError.Http && api.status == 401 -> "API Key 无效或已过期，请到设置里重新填写"
        api is ApiError.Http && api.status == 402 -> "账户余额不足，请充值后再试"
        api is ApiError.Http && api.status == 429 -> "请求太频繁，请稍后再试"
        api is ApiError.Network -> "网络连接异常，请稍后重试"
        api != null -> api.describe()
        else -> "朗读失败，请稍后再试"
    }
}

/**
 * 朗读用的文本处理：**只读正文**，代码块一个字都不进 TTS。
 *
 * 三条都是纯函数，能单测（`TtsSentenceTest`）；拆开写是为了「流式取前缀」与「切句」互不牵扯。
 */
internal object TtsText {

    /** 正文里被围栏包住的部分（``` / ~~~）整段不读；没闭合的围栏也整段不读（还没写完的代码）。 */
    fun speakablePrefix(markdown: String): String {
        if (markdown.isEmpty()) return ""
        val out = StringBuilder(markdown.length)
        var inFence = false
        // 按行扫：围栏一定是行首标记，行内出现的 ``` 不算（官方 Markdown 语法同样如此）
        for (line in markdown.split('\n')) {
            val head = line.trimStart()
            if (head.startsWith("```") || head.startsWith("~~~")) {
                inFence = !inFence
                continue
            }
            if (inFence) continue
            out.append(line).append('\n')
        }
        return out.toString()
    }

    /** 表格行整行不读：与上游 `filter_markdown` 过滤表格同口径（读「a | b | c」没有任何信息量）。 */
    private fun isTableRow(trimmed: String): Boolean =
        trimmed.startsWith("|") || (trimmed.contains('|') && trimmed.replace("|", "").isBlank())

    /**
     * 去掉行内 markdown 标记，留下「人念出来能听懂的字」。
     *
     * 只处理确定会破坏朗读的那几种：标题井号、列表符号、引用符、粗斜体星号、行内反引号、
     * 链接地址、图片、分隔线。表格与围栏在上一层已经处理掉了。
     */
    fun plainForSpeech(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (line in raw.split('\n')) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (isTableRow(trimmed)) continue
            if (trimmed.all { it == '-' || it == '*' || it == '_' || it == ' ' }) continue
            var text = trimmed
            // 行首标记：标题 #、引用 >、无序列表 - * +、有序列表 1. / 1)
            text = text.removePrefix("> ").removePrefix(">")
            text = text.replace(Regex("^#{1,6}\\s*"), "")
            text = text.replace(Regex("^[-*+]\\s+"), "")
            text = text.replace(Regex("^\\d{1,3}[.)、]\\s*"), "")
            // 图片整段丢掉（alt 也不读：那是图注不是正文）；链接只留文字
            text = text.replace(Regex("!\\[[^\\]]*]\\([^)]*\\)"), "")
            text = text.replace(Regex("\\[([^\\]]*)]\\([^)]*\\)"), "$1")
            // 行内代码的反引号去掉，内容照读（它通常是个词，不是代码块）
            text = text.replace("`", "")
            // 粗体/斜体标记
            text = text.replace(Regex("\\*\\*|__|\\*|_"), "")
            // 行内多余空白（链接去掉 URL 后常留双空格）
            text = text.replace(Regex("\\s{2,}"), " ").trim()
            if (text.isNotEmpty()) sb.append(text).append('\n')
        }
        // 逐行处理时每行都补了一个换行，收尾要把首尾的空白去掉（否则最后一句会多带一个换行）
        return sb.toString().trim()
    }
}

/**
 * 半帧续接：把从网络读到的字节对齐成 16-bit 整帧。
 *
 * ## 为什么必须有它
 * `InputStream.read()` 返回多少字节由网络决定，**可能是奇数**。16-bit 单声道一帧两字节，
 * 把奇数长度的字节直接当 PCM 用，尾部那 1 个字节要么被丢掉、要么把后面的样本整体挪半帧——
 * 挪半帧之后听到的是**满刻度的噪声**（实测：错位区间的相邻样本相关性从 0.90 掉到 0.05，
 * 而且错位奇数次是噪声、偶数次又"对齐"，所以听感是「一长段一长段的大声噪声」）。
 *
 * 开源 chat 也是这么处理的：读到的字节先和上一轮剩下的半个样本拼起来，
 * 只把整帧交给播放，剩下的留在 `rest` 里（`speech/readAloud.ts:110-114`）。
 *
 * 用法：把这次读到的字节写进 `buffer[carry, carry+read)`，调 [align] 拿到可用长度；
 * [align] 会把剩下的半个样本挪到 `buffer[0]`，下次从 `carry` 处接着写。
 */
internal class FrameAligner(
    private val bytesPerSample: Int = TtsApi.BYTES_PER_SAMPLE,
) {
    private val rest = ByteArray(1)

    /** 缓冲区开头已经有几个字节是上一轮剩下的半帧（0 或 1）。 */
    var carry: Int = 0
        private set

    /** 遇到过多少次奇数读：只用于日志与单测自证。 */
    var oddReads: Int = 0
        private set

    /**
     * 下一轮读之前调：把上一轮剩下的半个样本放到 [buffer] 开头，返回新字节应该从哪个下标开始写。
     *
     * 为什么不当场挪：`align()` 是**先算长度、后消费字节**的，当场挪会覆盖掉还没被消费的第一个字节。
     */
    fun prepare(buffer: ByteArray): Int {
        if (carry > 0) buffer[0] = rest[0]
        return carry
    }

    /** 读完之后调：返回 [buffer] 前 [len] 个字节里可以安全消费的整帧长度，并暂存多余的半个样本。 */
    fun align(buffer: ByteArray, len: Int): Int {
        val usable = len - (len % bytesPerSample)
        if (usable < len) {
            oddReads += 1
            rest[0] = buffer[usable]
            carry = 1
        } else {
            carry = 0
        }
        return usable
    }
}

/**
 * 朗读音频的边角处理：把服务端每块 PCM 两头的静音掐掉。
 *
 * ## 为什么必须掐（实测依据）
 * 服务端每合成一次，都会在两头垫**真 0 静音**：段首约 280ms、段尾约 190ms
 * （对原始 PCM 做离线分析得到的统计值）。
 * 这些静音落在块的边界上：上一块尾巴 190ms ＋ 下一块开头 280ms ≈ **470ms 空转**，
 * 一秒一个「读几个字停一下」就是这么来的。
 *
 * ## 为什么是「流式裁」而不是整段裁
 * 整段裁要等这一块合成完，首帧就退回「整段合成时间」；而边收边播要求**读到一个字节就往下送**。
 * 所以做成一个状态机：
 * - **块首**：第一个超过门限的样本之前全部丢掉（[KEEP_HEAD_MS] = 0，一点不留）；
 * - **块中**：语音之间的静音是真的句间停顿，原样放行；
 * - **块尾**：只有流结束那一刻才知道哪段是尾巴，所以先把「最后一段静音」扣在手里，
 *   后面再来语音就证明它是句内停顿、原样放行；流结束才裁到只剩 [KEEP_TAIL_MS]。
 *
 * 于是块边界只剩 0 ＋ 60ms 的停顿，和正常句末标点同量级。
 *
 * 只认真静音：门限 300（满量程 32767 的 0.9%，约 -41 dBFS），比任何语音都低，不会吃掉轻声。
 */
internal object TtsPcm {

    /** 判定静音的幅度门限（16-bit 满量程 32767，约 -41 dBFS）。 */
    const val SILENCE_THRESHOLD = 300

    /** 块首保留多少毫秒静音：一点不留——上一块自己已经带过句末停顿了。 */
    const val KEEP_HEAD_MS = 0

    /** 块尾保留多少毫秒静音：60ms 够听出「这句话说完了」，又不至于像卡住。 */
    const val KEEP_TAIL_MS = 60

    private val EMPTY = ByteArray(0)

    /** 第 [index] 个样本的幅度（16-bit 小端有符号）。 */
    private fun readSample(pcm: ByteArray, index: Int): Int {
        val at = index * TtsApi.BYTES_PER_SAMPLE
        return ((pcm[at].toInt() and 0xFF) or (pcm[at + 1].toInt() shl 8)).toShort().toInt()
    }

    /**
     * 流式裁头尾静音。一次合成（一个块）用一个实例，进程内不复用。
     *
     * 用法：`feed()` 每读到一块 PCM 调一次，返回的字节可以直接写进播放器（可能为空）；
     * 流结束时调一次 [finish]，把扣着的尾巴按 [KEEP_TAIL_MS] 交出来。
     */
    internal class EdgeCutter(
        private val sampleRate: Int = TtsApi.SAMPLE_RATE,
        private val keepTailMs: Int = KEEP_TAIL_MS,
        private val silence: Int = SILENCE_THRESHOLD,
    ) {

        /** 是否已经出现过语音（出现过才谈得上「块中」与「块尾」）。 */
        private var started = false

        /** 扣在手里的尾部候选静音：后面接语音就是句内停顿，流结束就是块尾静音。 */
        private val held = ByteArrayOutputStream(4096)

        /** 裁掉的总字节数：只用于日志里给出「裁了多少毫秒」的证据。 */
        private var droppedBytes = 0

        fun feed(src: ByteArray, len: Int = src.size): ByteArray {
            if (len < TtsApi.BYTES_PER_SAMPLE) return EMPTY
            val samples = len / TtsApi.BYTES_PER_SAMPLE
            var firstLoud = -1
            var lastLoud = -1
            for (i in 0 until samples) {
                val v = readSample(src, i)
                if (v > silence || v < -silence) {
                    if (firstLoud < 0) firstLoud = i
                    lastLoud = i
                }
            }
            if (lastLoud < 0) {
                // 整块都没有语音：块首那截是服务端垫的静音，直接丢掉；块中先扣着（可能是句尾）
                if (started) {
                    held.write(src, 0, samples * TtsApi.BYTES_PER_SAMPLE)
                } else {
                    droppedBytes += samples * TtsApi.BYTES_PER_SAMPLE
                }
                return EMPTY
            }

            val alreadyStarted = started
            val out = ByteArrayOutputStream(len)
            if (alreadyStarted) {
                // 扣着的静音后面又接上了语音：那是句内停顿，原样放行
                held.writeTo(out)
                held.reset()
            } else {
                // 块首静音一点不留
                droppedBytes += firstLoud * TtsApi.BYTES_PER_SAMPLE
            }
            started = true

            val from = if (alreadyStarted) 0 else firstLoud
            val to = lastLoud + 1
            out.write(src, from * TtsApi.BYTES_PER_SAMPLE, (to - from) * TtsApi.BYTES_PER_SAMPLE)

            val tailSamples = samples - to
            if (tailSamples > 0) {
                held.write(src, to * TtsApi.BYTES_PER_SAMPLE, tailSamples * TtsApi.BYTES_PER_SAMPLE)
            }
            return out.toByteArray()
        }

        /** 流结束：尾部候选静音只保留前 [keepTailMs] 毫秒（紧跟在语音后面的那一小段）。 */
        fun finish(): ByteArray {
            val all = held.toByteArray()
            held.reset()
            if (!started || all.isEmpty()) return EMPTY
            val keepBytes = minOf(all.size, sampleRate * keepTailMs / 1000 * TtsApi.BYTES_PER_SAMPLE)
            droppedBytes += all.size - keepBytes
            return all.copyOfRange(0, keepBytes)
        }

        /** 到目前为止裁掉的毫秒数（块首 + 块尾）。 */
        fun droppedMs(): Int =
            droppedBytes * 1000 / TtsApi.BYTES_PER_SAMPLE / sampleRate
    }
}

/**
 * 增量切块器：喂「已经长出来的正文」，交出「攒够几百字、又落在段落或句边界上的一整块」。
 *
 * ## 为什么门槛从 24 字抬到 280 字
 * 开源 chat 是**一次请求整条正文**（`speech/readAloud.ts:102` 把整段 `text` 交给 `synthesize`），
 * 服务端一次合成、客户端边收边播，全程只有一条音频流，**没有任何接缝**。
 * 我们为了「边生成边读」必须在客户端切，但每切一刀就是一次请求、一次服务端垫头尾静音：
 * 24 字门槛下实测 726 字正文被切成 54 段、每 7 秒一刀，段间气口 53 处（最长 180ms）。
 * 抬到 280 字后同一段正文只剩 3–4 块，接缝数量降一个数量级——这是「隔一段断一下」的主因。
 *
 * ## 三条切分规则
 * 1. **段落结束**（空行）且已经够 [PARAGRAPH_MIN_CHARS] 字 → 就在这里切（一句话的段落也当一块）；
 * 2. 否则攒到 [BLOCK_CHARS]（第一块用 [FIRST_BLOCK_CHARS]，让开口早点出声），
 *    在**攒够之后的第一个句边界**切，所以块长落在 280–400 字；
 * 3. 一直没有句末标点的长串（公式、无标点口语）到 [MAX_BLOCK_CHARS] 就在最近的软边界断开。
 */
internal class SentenceBuffer {

    private val pending = StringBuilder()

    /** 已经交出去多少块：只用来决定「第一块用小门槛」。 */
    private var emitted = 0

    /**
     * 喂入新长出来的一段文本，返回这次能交出去的完整块（可能 0 块）。
     *
     * 句子边界：中文/全角句末（。！？；…）、换行、以及英文句点（后面跟空白或到文本末尾时才认，
     * 「3.14」这种小数点不切）。句尾的引号/括号跟着上一句走。
     */
    fun feed(chunk: String): List<String> {
        if (chunk.isEmpty()) return emptyList()
        pending.append(chunk)
        val out = ArrayList<String>(2)
        while (true) {
            val cut = nextCut() ?: break
            emit(pending.substring(0, cut), out)
            pending.delete(0, cut)
            emitted += 1
        }
        return out
    }

    /** 正文不再增长（读完了 / 手动朗读整段）时把最后半块也交出去。 */
    fun flush(): String? {
        if (pending.isBlank()) {
            pending.setLength(0)
            return null
        }
        val rest = pending.toString()
        pending.setLength(0)
        val plain = TtsText.plainForSpeech(rest)
        // 和 [emit] 同一把尺子：只有标点的一小块没有朗读价值，送出去只会读出一段噪声
        if (plain.isBlank() || plain.none { it.isLetterOrDigit() }) return null
        return plain.trim()
    }

    /**
     * 找这一块的切点；不够长就返回 null（说明攒的还不够，等下一批正文）。
     *
     * 段落结束与句边界取更早的那个：一段可能只有 80 字，那就按段落切，
     * 不必为了凑字数和下一段拼在一起（拼起来会让段落之间没有停顿）。
     */
    private fun nextCut(): Int? {
        val threshold = if (emitted == 0) FIRST_BLOCK_CHARS else BLOCK_CHARS
        val paragraph = paragraphCut()
        val sentence = boundaryAtLeast(threshold)
        val cut = when {
            paragraph != null && sentence != null -> minOf(paragraph, sentence)
            paragraph != null -> paragraph
            else -> sentence
        }
        if (cut != null) return cut
        // 一直没有句末标点的长句（公式、无标点口语）不能无限等：到长度上限就在最近的软边界断开
        if (pending.length >= MAX_BLOCK_CHARS) return softCutIndex()
        return null
    }

    /** 段落结束（空行）的切点；不足 [PARAGRAPH_MIN_CHARS] 字就跳过，继续往后找。 */
    private fun paragraphCut(): Int? {
        var from = 0
        while (true) {
            val at = pending.indexOf(PARAGRAPH_BREAK, from)
            if (at < 0) return null
            val end = at + PARAGRAPH_BREAK.length
            if (TtsText.plainForSpeech(pending.substring(0, end)).length >= PARAGRAPH_MIN_CHARS) {
                return end
            }
            from = end
        }
    }

    /**
     * 找第一个「切下来够长」的句边界；找不到返回 null。
     *
     * 判「够长」用**去掉标记后的字数**：正文里 `1.`、`- `、`**`、空行这些标记也占位置，
     * 只按原始下标判会把「只有三个字、剩下全是标记」的碎片当成整块送出去。
     */
    private fun boundaryAtLeast(threshold: Int): Int? {
        var from = 0
        while (true) {
            val cut = findBoundary(from) ?: return null
            if (cut >= threshold &&
                TtsText.plainForSpeech(pending.substring(0, cut)).length >= threshold
            ) {
                return cut
            }
            from = cut
        }
    }

    /** 无标点长串的断点：从长度上限往回找最近的软边界（逗号、顿号、冒号、空白）。 */
    private fun softCutIndex(): Int {
        val limit = minOf(pending.length, MAX_BLOCK_CHARS)
        for (i in limit - 1 downTo BLOCK_CHARS) {
            if (pending[i] in SOFT_BOUNDARIES) return i + 1
        }
        return MAX_BLOCK_CHARS
    }

    /** 找从 [from] 开始的第一个可切位置（返回切点下标 + 1 的「保留到哪」），找不到返回 null。 */
    private fun findBoundary(from: Int): Int? {
        for (i in from until pending.length) {
            val c = pending[i]
            val isTerminator = when {
                c == '\n' -> true
                c in CJK_TERMINATORS -> true
                c == '.' -> isEnglishDot(i)
                else -> false
            }
            if (!isTerminator) continue
            var end = i + 1
            // 句尾的引号/括号算这一句的
            while (end < pending.length && pending[end] in TRAILERS) end++
            // 换行本身不算内容，切点留在换行之后即可
            return end
        }
        return null
    }

    /** 英文句点：后面必须已经是空白或（流式中已到末尾且再没有别的字符），且前一个字符不是数字。 */
    private fun isEnglishDot(index: Int): Boolean {
        val prev = pending.getOrNull(index - 1)
        if (prev != null && prev.isDigit()) return false
        val next = pending.getOrNull(index + 1) ?: return true
        return next.isWhitespace()
    }

    private fun emit(raw: String, out: MutableList<String>) {
        val plain = TtsText.plainForSpeech(raw)
        // 只有标点/符号的一小块（比如单独一个「。」「---」）没有朗读价值，直接丢。
        // 用「有没有字母或数字」判：汉字本身是字母，标点不是。
        if (plain.isNotBlank() && plain.any { it.isLetterOrDigit() }) {
            out.add(plain.trim())
        }
    }

    private companion object {
        const val CJK_TERMINATORS = "。！？；…"
        const val TRAILERS = "”’」』）)]\"'】"

        /** 段落分隔（空行）。正文里段落之间就是一个空行。 */
        const val PARAGRAPH_BREAK = "\n\n"

        /**
         * 第一块的字数门槛。比 [BLOCK_CHARS] 小，只为让「开口」早点发生：
         * 正文是按屏幕显示速度长出来的，第一块太大等于开场白干等好几秒。
         */
        const val FIRST_BLOCK_CHARS = 120

        /**
         * 之后的块门槛：一块 ≈ 280 字，读起来约一分多钟，一次请求一次接缝。
         *
         * 离线分析（同一段正文）：24 字门槛 726 字正文切成 54 段、
         * 段间气口 53 处（最长 180ms）；一块 280 字只需 3–4 次请求，接缝降到个位数。
         * 上限取 400：再大也只是把「首帧」往后拖（服务端要先把开头合成出来）。
         */
        const val BLOCK_CHARS = 280

        /** 块长硬上限：超过这个长度一律断开，无标点长串靠它兜底。 */
        const val MAX_BLOCK_CHARS = 400

        /** 段落结束就切的最小字数：太短的段落（如单独一行标题）并到下一段里。 */
        const val PARAGRAPH_MIN_CHARS = 60

        /** 软边界：断了也不至于把词拆开的位置。 */
        const val SOFT_BOUNDARIES = "，、；：,;: 　"
    }
}
