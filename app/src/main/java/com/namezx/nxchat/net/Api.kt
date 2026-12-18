package com.namezx.nxchat.net

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * 网络层共用类型与常量。
 *
 * 为什么集中放在一个文件：界面（ui 包）只认这里的 ChatMessage / ChatRequest / ThinkingConfig /
 * StreamEvent 四个名字，网络实现的其它部分（Sse.kt / MessageEvent.kt / ApiErrors.kt / ApiClient.kt）
 * 可以独立演进，不必反过来改界面。
 */

/** 默认生产地址；联调本地代理时改 [ApiClient.apiOrigin]，对应 chat-demo 的构建期 __API_ORIGIN__。 */
const val DEFAULT_API_ORIGIN = "https://api.deepseek.com"

/** Anthropic 兼容接口的前缀（对应开源 chat-demo `client.ts` 的 ANTHROPIC_BASE_URL 后缀）。 */
const val ANTHROPIC_PATH = "/anthropic/v1"

/**
 * 继续生成单独走的 Chat Completions beta 路径。
 *
 * 为什么必须带 `/beta`：对话前缀续写（Beta）的 `prefix: true` 只在 beta 接口生效；
 * 普通发送 / 重新生成仍走 [ANTHROPIC_PATH] 的 Messages 接口。
 */
const val CHAT_CONTINUE_PATH = "/beta/chat/completions"

/**
 * 上游可选的两个模型名（types.ts 的 ChatModel）。
 * 分发型只开放 [MODEL_FLASH]；[MODEL_PRO] 仅保留给底层回退/保护逻辑与测试（v4-pro 因服务端
 * latest_reminder 限制暂下架），界面选项与 Prefs 不再放行它。
 */
const val MODEL_FLASH = "deepseek-flash"
const val MODEL_PRO = "deepseek-v4-pro"

/** 服务端契约之外的宽松解析：多出来的字段忽略，缺省的字段用默认值。 */
val appJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    // 请求里 system / thinking 为空时要整项消失，而不是发个 null 让服务端按「显式置空」理解
    explicitNulls = false
}

@Serializable
data class ChatMessage(
    val role: String,
    val content: String,
    /**
     * 这条消息附带的文件引用（Files API 的 file_id）。
     *
     * 为什么不并进 [content]：官方把附件放在内容块数组里
     * （上游网页前端 `src/services/chat/reply.ts:toFileBlocks`），
     * 而 content 是字符串时不能同时装文件块。这里用 `@Transient` 让标准序列化跳过它，
     * 真正组装请求体走 [encodeChatRequestJson]，那里按官方形态把 content 换成块数组。
     */
    @Transient val files: List<FileBlockParam> = emptyList(),
)

/**
 * 消息里的文件块：图片用 `image`、其余用 `document`，来源恒为 Files API 的 file_id。
 *
 * 契约来源：上游网页前端 `src/services/api/types.ts:126-131` 的 FileBlockParam——
 * `{ type: 'image' | 'document', source: { type: 'file', file_id: string } }`。
 */
@Serializable
data class FileBlockParam(val type: String, val source: FileSourceParam) {
    companion object {
        /** 按「是不是图片」选块类型；两条分支照上游 toFileBlocks。 */
        fun of(fileId: String, isImage: Boolean) = FileBlockParam(
            type = if (isImage) "image" else "document",
            source = FileSourceParam(file_id = fileId),
        )
    }
}

/** 文件块的来源，目前只有一种合法形态（上游 types.ts:130）。 */
@Serializable
data class FileSourceParam(val type: String = "file", val file_id: String)

/**
 * 组装最终发出去的请求体 JSON。
 *
 * 与 [appJson.encodeToString] 的区别只有一处：带附件的消息把 `content` 从字符串换成块数组，
 * 顺序照上游 `reply.ts:toUserParam` —— **文件块在前、文字块在后**，文字为空时只有文件块。
 */
internal fun encodeChatRequestJson(request: ChatRequest): String {
    val encoded = appJson.encodeToJsonElement(ChatRequest.serializer(), request).jsonObject
    if (request.messages.none { it.files.isNotEmpty() }) return encoded.toString()

    val messages = JsonArray(
        request.messages.map { message ->
            val blocks = JsonArray(message.files.map { appJson.encodeToJsonElement(FileBlockParam.serializer(), it) })
            if (blocks.isEmpty()) {
                buildJsonObject {
                    put("role", JsonPrimitive(message.role))
                    put("content", JsonPrimitive(message.content))
                }
            } else {
                val content = ArrayList<JsonElement>(blocks)
                if (message.content.isNotEmpty()) {
                    content += buildJsonObject {
                        put("type", JsonPrimitive("text"))
                        put("text", JsonPrimitive(message.content))
                    }
                }
                buildJsonObject {
                    put("role", JsonPrimitive(message.role))
                    put("content", JsonArray(content))
                }
            }
        },
    )
    val merged = buildJsonObject {
        encoded.forEach { (key, value) -> if (key != "messages") put(key, value) }
        put("messages", messages)
    }
    return merged.toString()
}

/** 用户提问的角色名；`latest_reminder` 消息必须紧跟一条 user 消息。 */
const val ROLE_USER = "user"

/** 「最新提醒」的角色名，逐字照上游前端 `reply.ts` 的 `role: 'latest_reminder'`。 */
const val ROLE_LATEST_REMINDER = "latest_reminder"

/**
 * 元信息提醒：`日期,星期,地点,平台,语言`，逗号分隔的固定五项。
 *
 * 在请求体 messages 里它是一条独立的 `role: "latest_reminder"` 消息，由请求组装层按每条回答的快照插入
 * （见 ChatViewModel.historyOf 与 replayRequestMessages）：某轮是首轮、或该轮快照与上一次发出的不同，
 * 就在该轮提问**前**放一条；相同不重复放。历史里每条回答的快照存在库里的回答行上，重放只读快照、不重算，
 * 因此同一份库无论重启多少次，组装出的请求消息逐字一致。用户与回答的正文不带任何前缀。
 *
 * 五项与格式（服务端硬约束）：
 *  - 日期用**设备本地时区**的 `YYYY-MM-DD`，不能带时刻：服务端按
 *    `<date>,<weekday>,<location>,<platform>,<language>` 严格校验，写成 `2026-12-10 01:55,...`
 *    会被 400 拒绝（`invalid date ... Expected '<date>,<weekday>,<location>,<platform>,<language>'`）；
 *  - 星期用**界面语言的长名**：中文「星期三」、英文「Wednesday」；
 *  - 地点是用户在设置里手选的地点名，没设置时是**空串**，仍保留逗号槽位（五段不塌缩成四段）；
 *  - 平台恒为 [PLATFORM]（`App`：服务端只接受 `App` 或 `Web`，本应用不用 `Web`）；
 *  - 语言是「中文」或「English」。
 *
 * 元信息里**不含搜索状态、不含时刻**：能否联网搜索只看本轮请求有没有声明 `tools`；
 * 「现在几点」由 system 末尾的隐藏说明指导模型：工具列表里有 deepseek_web_search 时按需先搜再答，
 * 没有可用搜索工具或搜不到就直说拿不到。
 *
 * 第二条服务端约束：这条消息**必须紧跟一条 `user` 消息**，放到列表末位会被 400 拒绝
 * （``a `latest_reminder` message must be immediately followed by a `user` message``）。
 * 重放函数把每条提醒都紧挨着插在对应提问前面，不会产生孤立的提醒。
 *
 * 纯函数、不碰 Android：地点与语言由调用方从 Prefs 取好传进来（`Prefs.locationLabel`、
 * `Prefs.language`），格式用普通单元测试钉住。
 */
object LatestReminder {

    /** 平台一项的固定取值：服务端只接受 `App` 或 `Web`；本应用不用 `Web`，取 `App`。 */
    const val PLATFORM = "App"

    /** 与开源 formatDate 同形：四位年、两位月日、`-` 连接（服务端只认这个形状，见类注释）。 */
    private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

    /**
     * @param now 当前时刻。[zone] 必须是设备本地时区，日期与星期都按它算
     * @param languageKey 界面语言的键（`zh-CN` / `en-US`，见 [com.namezx.nxchat.data.AppLanguage]）
     * @param locationLabel 地点名，市 → 省 → 国家 取第一个有值的；空串＝用户没设置（保留空槽位）
     */
    fun text(now: Instant, zone: ZoneId, languageKey: String, locationLabel: String): String {
        val local = now.atZone(zone)
        val locale = Locale.forLanguageTag(languageKey)
        return listOf(
            local.toLocalDate().format(DATE),
            local.dayOfWeek.getDisplayName(TextStyle.FULL, locale),
            locationLabel.trim(),
            PLATFORM,
            languageLabel(languageKey),
        ).joinToString(",")
    }

    /** 语言一项：中文界面写「中文」，其余写「English」（开源 i18n 的 latestReminderLanguage）。 */
    fun languageLabel(languageKey: String): String =
        if (languageKey.startsWith("zh", ignoreCase = true)) "中文" else "English"
}

@Serializable
data class ThinkingConfig(val type: String) // enabled / disabled

/**
 * POST /anthropic/v1/messages 的请求体（上游 types.ts:175-184 的 CreateMessageRequest，只保留文本对话用到的部分）。
 *
 * 为什么不带 max_tokens：官方请求体里根本没有这个字段，输出上限由服务端按模型默认值决定。
 * 自己写死一个数（以前是 4096）有两个坏处：请求体里多一个契约外字段；上限一旦比服务端默认值小，
 * 回答会被悄悄截断。而「被截断」这件事服务端会用 `stop_reason: "max_tokens"` 明确告诉我们，
 * 不需要客户端猜，所以这里一个字节都不发。
 */
@Serializable
data class ChatRequest(
    val model: String = MODEL_FLASH,
    val stream: Boolean = true,
    val thinking: ThinkingConfig? = ThinkingConfig("enabled"),
    val system: String? = null,
    /**
     * 安全审核。请求体里只有两种形态：带 `{ "level": "high" }`，或整个字段不出现
     * （types.ts 里 `safety_check?: { level: 'high' }`，没有 'off' 这类取值）。
     * 所以「关闭审核」＝这里给 null，序列化时整个键消失，而不是发一个编出来的值。
     */
    val safety_check: SafetyCheck? = null,
    /**
     * 联网工具声明（types.ts:180 `tools: (DeepseekWebSearchTool | DeepseekReadUrlTool)[]`）。
     *
     * 为什么可空：上游「智能搜索」关闭时只声明 deepseek_read_url（store.ts:64-73），
     * 本应用没有链接阅读入口，所以关闭时整个字段不发（tasks 要求「芯片打开时才带」）；
     * 给 null 而不是空数组，是因为空数组会被序列化成 `"tools":[]` 发出去，
     * 既不是官方形态，也容易让服务端按「声明了但没有」处理。
     */
    val tools: List<ServerToolDeclaration>? = null,
    val messages: List<ChatMessage>,
)

/**
 * 一个联网工具声明（types.ts:163-173）：`type` 与 `name` 恒为同一个上游工具名，
 * 没有其它字段。写成类是为了让调用点不可能拼错名字。
 */
@Serializable
data class ServerToolDeclaration(val type: String, val name: String) {
    companion object {
        /** 文字搜索兼边想边搜（types.ts:163-167）。 */
        val WEB_SEARCH = ServerToolDeclaration(TOOL_WEB_SEARCH, TOOL_WEB_SEARCH)

        /** 阅读用户消息里的链接（types.ts:169-173），与搜索独立声明。 */
        val READ_URL = ServerToolDeclaration(TOOL_READ_URL, TOOL_READ_URL)
    }
}

/**
 * 安全审核参数（开源前端 types.ts:182 `safety_check?: { level: 'high' }`）。
 * level 目前只有一个合法取值 high，写成类而不是 Map，是为了让调用点不可能拼错键名。
 */
@Serializable
data class SafetyCheck(val level: String = SAFETY_LEVEL_HIGH)

/** 官方唯一取值；默认带它＝官方默认行为。 */
const val SAFETY_LEVEL_HIGH = "high"

/**
 * 服务端下发的 token 用量。
 *
 * 为什么字段都可空：input 侧只在 message_start 里出现，output 侧只在 message_delta 里出现，
 * 缺哪一段都拿不到对应值。用 null 表达「服务端没说」，才不会把未知记成 0；
 * 界面与数据库只在输入输出都拿到时才落盘（见 ChatViewModel.persistFinal）。
 *
 * [cacheCreation] / [cacheRead] 对应 Messages API 的 cache_creation_input_tokens / cache_read_input_tokens，
 * 这两个字段不能省：协议语义里 [inputTokens] 只是「未命中缓存的输入」
 * （services/api/types.ts:194），归档的累计 token 是四项之和
 * （services/chat/history/toArchive.ts:200-207）。少算缓存两项会把命中缓存的会话严重低估，
 * 而且是静默错值——文件里有数，看不出是漏算的。
 */
data class TokenUsage(
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val cacheCreation: Int? = null,
    val cacheRead: Int? = null,
)

/** 界面只消费这几类增量，协议细节留在 [MessageStreamEvent]。 */
sealed interface StreamEvent {
    data class Text(val text: String) : StreamEvent

    /**
     * 思考增量。
     * [block] 是 SSE 内容块序号（`content_block_start` / `content_block_delta` 的 `index`）：
     * 官方一个思考片段就是一个内容块，所以它就是**分段边界**，累积层按它分桶才画得出「一步一个点」。
     * [THINK_UNKNOWN_BLOCK] 表示来源没有块序号（模拟流），累积层按同一段处理。
     */
    data class Thinking(val text: String, val block: Int = THINK_UNKNOWN_BLOCK) : StreamEvent

    /**
     * 服务端工具块（调用 / 搜索结果 / 阅读结果），按到达顺序下发。
     * 界面把它折成「搜索了哪些词、命中几条」，库里的 searchJson 存的就是这一路的记录。
     *
     * [index] 是这一块的 SSE 内容块序号（与 [Thinking.block] 同一套坐标）：
     * 一个工具块就是一个内容块，界面拿它和思考分段的块号比大小，才能把「搜索行 / 浏览行」
     * 按块号插到对应的思考段落之间（网页端与移动端都是这个次序）。
     * [THINK_UNKNOWN_BLOCK] 表示来源没有块号（模拟流），界面按出现顺序降级排列。
     */
    data class Tool(val block: ToolBlock, val index: Int = THINK_UNKNOWN_BLOCK) : StreamEvent

    /**
     * 服务端结构化下发的引用（`citations_delta`），到达时正文块已写到引用所在位置。
     * 字段可为空（服务端缺字段或类型不符）；累积层按 [url] 在当前来源表里找序号并折成 `[citation:N]`，
     * 找不到就不加标记。标题与引用原文只随事件带过来，编号与展示都以来源表为准。
     */
    data class Citation(
        val url: String?,
        val title: String? = null,
        val citedText: String? = null,
    ) : StreamEvent

    /** [usage] 只在服务端真的下发过用量时才非空；界面对 null 不补 0。 */
    data class Finished(val stopReason: String?, val usage: TokenUsage? = null) : StreamEvent

    /**
     * 失败。
     * [kind] 与 [status] 是给界面分文案用的：只说「失败了」用户没法处置，
     * 而鉴权（401 换 Key）、网络（重试）、中断（内容不完整）三类的处置完全不同。
     * 网络层已经把分类算出来了，直接带过来，界面不必再解析文案猜原因。
     */
    data class Failed(
        val message: String,
        val kind: ApiErrorKind,
        val status: Int? = null,
    ) : StreamEvent
}

/**
 * 没有块序号的思考增量（模拟流）用这个值。
 * 负数不可能是服务端的 index（解析层已按「非负整数」校验过），所以可以安全当哨兵；
 * 累积层见它就并到同一段，画出来仍是一个点。
 */
const val THINK_UNKNOWN_BLOCK: Int = -1
