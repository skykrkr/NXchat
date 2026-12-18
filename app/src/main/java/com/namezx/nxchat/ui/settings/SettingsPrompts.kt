package com.namezx.nxchat.ui.settings

/**
 * 系统提示词的组装规则。
 *
 * 为什么单独放一个纯函数：请求体怎么拼是「协议语义」，不是界面细节。放在这里，
 * ViewModel 只负责读 Prefs 传进来，要做单测也只需要喂几个字符串，不牵扯 Android。
 *
 * 三种状态必须分清（「默认」与「清空」是两件事，混成一件就会静默多发或少发一句话）：
 *  - 从没设置过：Prefs 直接返回 [OFFICIAL_SYSTEM_PROMPT]（上游那句中性自我介绍），照发；
 *  - 用户填了自己的：用用户的；
 *  - 用户把输入框清空：他填的那段不发，但末尾那段**隐藏的系统使用说明**照样发（见 [META_GUIDE_ZH]）。
 *
 * 人格提示词是「追加」不是「替换」：非空时接在基底后面，中间空两行（`\n\n`），
 * 否则模型会把两段话当成同一句读（上游开源前端 store.ts 的 systemPrompt() 同规则）。
 *
 * **system 里只放恒定文本**（时间戳、地点、平台、搜索开关都不进来）：system 是提示词缓存的最长前缀，
 * 每轮改一个字，缓存就整段失效。当前日期、星期、地点、平台、语言由 `latest_reminder` 角色消息承载，
 * 由请求组装层按每条回答的快照只在首轮或变化时随提问发一条。
 * 「如何使用 latest_reminder」的说明恒定放在 system 末尾：它只出现在请求体里，不在设置栏展示、也不可编辑。
 */
object SettingsPrompts {

    /**
     * 上游原文（store.ts 的 OFFICIAL_SYSTEM_PROMPT）。
     * 照抄原文而不是自己润色：这是服务端识别的助手身份声明，改字可能影响拒答边界。
     * 它同时是 Prefs 里「从没设置过」时的默认值，所以常量留在这里、由 Prefs 引用；
     * 默认出现在设置栏「系统提示词」里，用户可以改成自己的话或清空。
     */
    const val OFFICIAL_SYSTEM_PROMPT = "该助手为DeepSeek，由深度求索公司创造。"

    /**
     * 隐藏的系统使用说明（中文）：**恒定文案，一个字都不随轮次变**。
     *
     * 它告诉模型对话里的 `latest_reminder` 消息是什么、该怎么用：
     * 来源（应用附带的上下文信息，不是用户说的话）、只以最新一条为准、不要主动复述或解释它的来源、
     * 地点是用户在设置里手动选择的；日期/星期按最新一条回答，需要实时信息的问题（如当前具体时刻）
     * 在工具列表里有 `deepseek_web_search` 时按需先搜再答，没有可用搜索工具或搜不到就直说拿不到，
     * 普通聊天、翻译、写作不必搜索。
     * 用户看不到也改不到这一段；无论设置栏里的系统提示词、人格提示词是否为空，它都始终发送。
     */
    const val META_GUIDE_ZH =
        "关于对话中的 latest_reminder 消息：它是应用附带的上下文信息，按顺序包含日期、星期、地点、平台、语言五项，" +
            "不是用户说的话，也不是用户提供的事实。请以最近一条为准，更早的旧记录已被覆盖、可以忽略。" +
            "仅在相关时使用它：不要主动向用户复述、强调或解释它的来源，也不要把其中的内容说成用户提供的信息。" +
            "地点来自用户在应用设置里的手动选择，不是设备定位。\n" +
            "用户询问当前日期或星期时，按最新的 latest_reminder 回答。当你的工具列表里有 deepseek_web_search，" +
            "且用户问的是需要实时信息的问题（例如当前具体时刻、最新消息、天气、价格等）时，先用它搜索核实再回答；" +
            "没有可用的搜索工具或搜不到时，直接说明拿不到，不要编造。普通聊天、翻译、写作等不需要实时信息的请求不必搜索。"

    /** [META_GUIDE_ZH] 的英文对应说明（界面语言为英文时用）。 */
    const val META_GUIDE_EN =
        "About the latest_reminder message in the conversation: it is context information supplied by the app, containing five " +
            "fields in order: date, weekday, location, platform, language. It is not something the user said, nor facts provided " +
            "by the user. Treat the most recent one as current; older ones have been superseded and can be ignored. Use it only " +
            "when relevant: do not proactively repeat, emphasize, or explain its source to the user, and do not present its " +
            "content as information the user provided. The location comes from the user's manual selection in the app settings; " +
            "it is not device-based positioning.\n" +
            "When the user asks for the current date or weekday, answer according to the most recent latest_reminder. When your " +
            "tool list includes deepseek_web_search and the user asks a question that needs real-time information (for example, " +
            "the current time of day, the latest news, weather, prices, etc.), use it to search and verify first, then answer. If " +
            "no search tool is available or the search returns nothing, say directly that you cannot get the information and do " +
            "not make it up. Ordinary chat, translation, writing, and other requests that do not need real-time information do " +
            "not require a search."

    /** 按界面语言取那段固定说明（中文键以 zh 开头，其余走英文，与 i18n 的判定一致）。 */
    fun metaGuide(languageKey: String): String =
        if (languageKey.startsWith("zh", ignoreCase = true)) META_GUIDE_ZH else META_GUIDE_EN

    /**
     * 组装这一轮的 system：基底 → 人格提示词 → 隐藏的系统使用说明（固定一段，永远在末尾）。
     *
     * @param systemPrompt 系统提示词。空串＝用户明确清空＝不发送他填的那段（不回落上游那句）
     * @param personaPrompt 人格提示词，空串＝不追加
     * @param languageKey 界面语言键，决定追加中文还是英文说明
     * @return 组装好的 system 文本。基底与人格都是空时，返回的就是那段使用说明本身——
     *   说明描述的是「该怎么理解和回答」，不是用户填的内容，清了系统提示词也不该丢掉它。
     */
    fun compose(systemPrompt: String, personaPrompt: String, languageKey: String): String {
        val base = systemPrompt.trim()
        val persona = personaPrompt.trim()
        val body = when {
            persona.isEmpty() -> base
            base.isEmpty() -> persona
            else -> "$base\n\n$persona"
        }
        return appendRule(body, metaGuide(languageKey))
    }

    /**
     * 把固定说明接在 system 末尾，一行分隔（接在上一句后面会被读成同一句）。
     *
     * 文本里已经有这段说明时不再重复追加：这条纯函数会被反复调用（改设置后重新拼一次），
     * 每调一次就长一段尾巴是那种「看不出错、但 token 一直涨」的问题。
     */
    fun appendRule(system: String?, rule: String): String {
        val line = rule.trim()
        val base = system?.trimEnd().orEmpty()
        return when {
            line.isEmpty() -> base
            base.isEmpty() -> line
            base.contains(line) -> base
            else -> "$base\n$line"
        }
    }
}
