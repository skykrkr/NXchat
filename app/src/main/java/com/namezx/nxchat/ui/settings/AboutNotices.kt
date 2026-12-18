package com.namezx.nxchat.ui.settings

/**
 * 第三方许可与署名的数据结构与解析器。
 *
 * 数据唯一来源是仓库根的 `THIRD-PARTY-NOTICES.md`（构建时由 Gradle 同步进 assets/licenses/）。
 * 这里**不手抄**任何依赖条目或许可正文：列表页把 assets 里的原文交给 [AboutNotices.parse]
 * 现场解析，文件文案润色后条目仍自动跟随。
 *
 * 解析只认表格结构（表头 + 数据行），不认章节标题与说明段落：文档润色措辞不影响结果；
 * 结构对不上（缺 chat-demo 元信息表、缺依赖表、缺随附 NOTICE 表）时返回 null，
 * 由页面降级到「完整原文」入口，不抛异常、不崩。
 */

/** DeepSeek chat-demo 条目（THIRD-PARTY-NOTICES.md 第一节的「项 / 内容」表）。 */
internal data class ChatDemoNotice(
    /** 展示名，如 `DeepSeek chat-demo`。 */
    val name: String,
    /** 许可证名，如 `MIT`。 */
    val license: String,
    /** 版权声明，如 `Copyright (c) 2026 DeepSeek`。 */
    val copyright: String,
    /** 上游仓库地址（已去掉 Markdown 标记）；仅展示，不做外链跳转。 */
    val repository: String?,
)

/** 依赖表一行（THIRD-PARTY-NOTICES.md 第二节）。 */
internal data class ThirdPartyDependency(
    /** 文件里的序号（当前为 2–17）；缺失或非数字时为 0。 */
    val index: Int,
    /** 依赖坐标，如 `androidx.core:core-ktx:1.13.1`。 */
    val coordinate: String,
    /** 许可证名，如 `Apache-2.0`；JUnit 为 `Eclipse Public License 1.0`。 */
    val license: String,
    /** 「我们用它的什么」简述。 */
    val usage: String,
) {
    /** 仅单元测试使用、不进入发行包：junit 条目。 */
    val isTestOnly: Boolean
        get() = coordinate.startsWith("junit:") || usage.contains("单元测试")
}

/** 依赖中随附的 NOTICE（THIRD-PARTY-NOTICES.md 第 2.1 节）。 */
internal data class BundledNotice(
    /** 来源（哪个 jar 的哪个文件）。 */
    val source: String,
    /** NOTICE 内容摘要。 */
    val content: String,
    /** 该 NOTICE 对应的许可说明。 */
    val license: String,
)

/** 从 THIRD-PARTY-NOTICES.md 解析出的全部条目；顺序与文件一致。 */
internal data class ThirdPartyNotices(
    val chatDemo: ChatDemoNotice,
    val dependencies: List<ThirdPartyDependency>,
    val bundledNotices: List<BundledNotice>,
) {
    /** 列表页的项目数口径：chat-demo 1 项 + 依赖表条目数（随附 NOTICE 归属对应依赖，不另计）。 */
    val entryCount: Int get() = 1 + dependencies.size
}

internal object AboutNotices {
    /** chat-demo 的用途简述：由条目要求固定写这句，不属于许可正文/依赖清单。 */
    const val CHAT_DEMO_USAGE: String = "部分实现移植自该项目（消息树、事件流、接口客户端、设计令牌、地区数据等）"

    /** 解析原文；结构不符合预期时返回 null（页面降级到完整原文），不抛异常。 */
    fun parse(markdown: String): ThirdPartyNotices? {
        val tables = collectTables(markdown)
        var chatDemo: ChatDemoNotice? = null
        var dependencies: List<ThirdPartyDependency>? = null
        var bundledNotices: List<BundledNotice>? = null
        for (table in tables) {
            if (chatDemo == null) chatDemo = parseChatDemo(table)
            if (dependencies == null) dependencies = parseDependencies(table)
            if (bundledNotices == null) bundledNotices = parseBundledNotices(table)
        }
        if (chatDemo == null || dependencies.isNullOrEmpty() || bundledNotices.isNullOrEmpty()) return null
        return ThirdPartyNotices(
            chatDemo = chatDemo,
            dependencies = dependencies,
            bundledNotices = bundledNotices,
        )
    }

    /** 解析「项 / 内容」两列表；含 项目名、许可证、版权声明 三项才算 chat-demo 元信息表。 */
    private fun parseChatDemo(table: MarkdownTable): ChatDemoNotice? {
        if (table.header.size != 2) return null
        if (!table.header[0].contains("项") || !table.header[1].contains("内容")) return null
        val meta = LinkedHashMap<String, String>()
        for (row in table.rows) {
            if (row.size < 2) continue
            meta[cleanInline(row[0])] = cleanInline(row[1])
        }
        fun value(prefix: String): String? =
            meta.entries.firstOrNull { it.key.startsWith(prefix) }?.value?.takeIf { it.isNotEmpty() }
        val project = value("项目名") ?: return null
        val license = value("许可证") ?: return null
        val copyright = value("版权声明") ?: return null
        val repository = value("上游仓库")
        val name = if (project.startsWith("DeepSeek")) project else "DeepSeek $project"
        return ChatDemoNotice(name = name, license = license, copyright = copyright, repository = repository)
    }

    /** 解析「# | 依赖坐标 | 许可证 | 我们用它的什么 | 本地核实」表。 */
    private fun parseDependencies(table: MarkdownTable): List<ThirdPartyDependency>? {
        val header = table.header.map { cleanInline(it) }
        val coordinateCol = header.indexOfFirst { it.contains("依赖坐标") }
        if (coordinateCol < 0) return null
        val licenseCol = header.indexOfFirst { it.contains("许可证") }
        val usageCol = header.indexOfFirst { it.contains("我们用") || it.contains("用途") }
        if (licenseCol < 0 || usageCol < 0) return null
        val indexCol = header.indexOfFirst { it == "#" || it.contains("序号") }
        val maxCol = maxOf(coordinateCol, licenseCol, usageCol)
        val deps = table.rows.mapNotNull { row ->
            if (row.size <= maxCol) return@mapNotNull null
            val coordinate = cleanInline(row[coordinateCol])
            val license = cleanInline(row[licenseCol])
            val usage = cleanInline(row[usageCol])
            if (coordinate.isEmpty() || license.isEmpty() || usage.isEmpty()) return@mapNotNull null
            val index = if (indexCol >= 0) cleanInline(row[indexCol]).toIntOrNull() ?: 0 else 0
            ThirdPartyDependency(index = index, coordinate = coordinate, license = license, usage = usage)
        }
        return deps.takeIf { it.isNotEmpty() }
    }

    /** 解析「来源 | 内容 | 许可」表（第 2.1 节随附 NOTICE）。 */
    private fun parseBundledNotices(table: MarkdownTable): List<BundledNotice>? {
        val header = table.header.map { cleanInline(it) }
        val sourceCol = header.indexOfFirst { it.contains("来源") }
        val contentCol = header.indexOfFirst { it.contains("内容") }
        val licenseCol = header.indexOfFirst { it.contains("许可") }
        if (sourceCol < 0 || contentCol < 0 || licenseCol < 0) return null
        val maxCol = maxOf(sourceCol, contentCol, licenseCol)
        val notices = table.rows.mapNotNull { row ->
            if (row.size <= maxCol) return@mapNotNull null
            val source = cleanInline(row[sourceCol])
            val content = cleanInline(row[contentCol])
            val license = cleanInline(row[licenseCol])
            if (source.isEmpty() || content.isEmpty() || license.isEmpty()) return@mapNotNull null
            BundledNotice(source = source, content = content, license = license)
        }
        return notices.takeIf { it.isNotEmpty() }
    }
}

/** 一段连续的 Markdown 表格：表头 + 数据行（分隔行已跳过）。 */
private data class MarkdownTable(val header: List<String>, val rows: List<List<String>>)

/** 收集全文里的所有管道表格；连续以 `|` 开头的行算一张表。 */
private fun collectTables(markdown: String): List<MarkdownTable> {
    val tables = mutableListOf<MarkdownTable>()
    var header: List<String>? = null
    var rows = mutableListOf<List<String>>()
    fun flush() {
        val h = header
        if (h != null && rows.isNotEmpty()) tables += MarkdownTable(h, rows)
        header = null
        rows = mutableListOf()
    }
    for (raw in markdown.lineSequence()) {
        val line = raw.trim()
        if (!line.startsWith("|")) {
            flush()
            continue
        }
        val cells = splitRow(line)
        if (cells.isEmpty()) continue
        if (isSeparatorRow(cells)) continue
        if (header == null) header = cells else rows += cells
    }
    flush()
    return tables
}

private fun splitRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

private fun isSeparatorRow(cells: List<String>): Boolean = cells.isNotEmpty() && cells.all { cell ->
    val s = cell.replace(" ", "")
    s.isNotEmpty() && s.all { it == '-' || it == ':' }
}

private val MD_LINK = Regex("\\[([^\\]]+)\\]\\(([^)]+)\\)")
private val ANGLE_URL = Regex("<(https?://[^>]+)>")

/** 去掉行内 Markdown 标记（链接留文字、尖括号 URL 去掉尖括号、强调与反引号去掉），只留可读文本。 */
private fun cleanInline(raw: String): String =
    raw.trim()
        .replace(MD_LINK, "$1")
        .replace(ANGLE_URL, "$1")
        .replace("**", "")
        .replace("__", "")
        .replace("`", "")
        .trim()
