package com.namezx.nxchat.ui.settings

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 关于页的纯 JVM 单测：第三方许可解析、生成 assets 与仓库根文件一致性、导航与文案约束。
 *
 * 解析器直接吃真实仓库根的 THIRD-PARTY-NOTICES.md（不是内嵌摘要），依赖条数不写死：
 * 以当前根文件依赖表的数据行数为准（文档增删依赖行后测试自动跟随），只钉结构不变量
 * （chat-demo 置首、序号递增、顺序与文件一致、字段非空、JUnit / sqlite-jdbc 等仅测试依赖
 * 必须注明不进入 APK）。
 */
class AboutNoticesTest {

    // ── 定位辅助 ────────────────────────────────────────────────────────────────────────

    /** 从 Gradle 测试工作目录（通常是 app/）向上找仓库根：同时有 LICENSE 与 THIRD-PARTY-NOTICES.md。 */
    private fun repoRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "LICENSE").isFile && File(dir, "THIRD-PARTY-NOTICES.md").isFile) return dir
            dir = dir.parentFile
        }
        error("找不到仓库根目录（从 ${File("").absolutePath} 向上没找到 LICENSE 与 THIRD-PARTY-NOTICES.md）")
    }

    private fun repoFile(name: String): File = File(repoRoot(), name)

    /** Gradle syncLicenseAssets 生成到 build/generated/licenseAssets/licenses/ 的副本。 */
    private fun generatedAsset(name: String): File {
        val candidates = listOf(
            File("build/generated/licenseAssets/licenses/$name"),
            File("app/build/generated/licenseAssets/licenses/$name"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("生成 assets 不存在：$name；已找过 ${candidates.joinToString(" / ") { it.absolutePath }}")
    }

    private fun realNoticesText(): String = repoFile("THIRD-PARTY-NOTICES.md").readText(Charsets.UTF_8)

    private fun parseReal(): ThirdPartyNotices {
        val parsed = AboutNotices.parse(realNoticesText())
        assertNotNull("真实 THIRD-PARTY-NOTICES.md 应能解析出完整结构", parsed)
        return parsed!!
    }

    // ── 测试侧独立的表格读取（不复用被测解析器，只按 Markdown 管道表格结构取原始单元格）──────

    private fun splitTestRow(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

    private fun isSeparatorRow(cells: List<String>): Boolean =
        cells.isNotEmpty() && cells.all { cell ->
            val s = cell.replace(" ", "")
            s.isNotEmpty() && s.all { it == '-' || it == ':' }
        }

    private fun cleanTestCell(raw: String): String =
        raw.trim().replace("**", "").replace("__", "").replace("`", "").trim()

    /** 根文件依赖表的原始数据行（表头含「依赖坐标」的连续表格，不含表头与分隔行）。 */
    private fun dependencyTableRows(markdown: String): List<List<String>> {
        val lines = markdown.lines()
        val headerIndex = lines.indexOfFirst { it.trim().startsWith("|") && it.contains("依赖坐标") }
        require(headerIndex >= 0) { "根文件里找不到依赖表（表头含「依赖坐标」）" }
        val rows = mutableListOf<List<String>>()
        var i = headerIndex + 1
        while (i < lines.size && lines[i].trim().startsWith("|")) {
            val cells = splitTestRow(lines[i])
            if (!isSeparatorRow(cells)) rows += cells
            i++
        }
        require(rows.all { it.size >= 5 }) { "依赖表行列数不足（应为 # / 依赖坐标 / 许可证 / 用途 / 本地核实 五列）" }
        return rows
    }

    /** 去掉「来源 | 内容 | 许可」那张随附 NOTICE 表（用来构造缺 NOTICE 表的残缺输入）。 */
    private fun stripBundledNoticesTable(markdown: String): String {
        val lines = markdown.lines()
        val headerIndex = lines.indexOfFirst { line ->
            line.trim().startsWith("|") &&
                splitTestRow(line).any { it.contains("来源") } &&
                splitTestRow(line).any { it.contains("许可") }
        }
        require(headerIndex >= 0) { "根文件里找不到随附 NOTICE 表" }
        var end = headerIndex
        while (end < lines.size && lines[end].trim().startsWith("|")) end++
        return (lines.subList(0, headerIndex) + lines.subList(end, lines.size)).joinToString("\n")
    }

    // ── 解析器：chat-demo / 依赖 / 随附 NOTICE ──────────────────────────────────────────

    @Test
    fun chat_demo_is_first_and_keeps_mit_license_and_copyright() {
        val parsed = parseReal()
        val chat = parsed.chatDemo
        assertEquals("DeepSeek chat-demo", chat.name)
        assertEquals("MIT", chat.license)
        assertEquals("Copyright (c) 2026 DeepSeek", chat.copyright)
        assertEquals("https://github.com/deepseek-ai/chat-demo", chat.repository)
        assertEquals("项目数 = chat-demo 1 项 + 当前依赖条数", 1 + parsed.dependencies.size, parsed.entryCount)
        assertEquals(
            "部分实现移植自该项目（消息树、事件流、接口客户端、设计令牌、地区数据等）",
            AboutNotices.CHAT_DEMO_USAGE,
        )
        assertTrue("chat-demo 的用途简述必须说明移植关系", AboutNotices.CHAT_DEMO_USAGE.contains("移植"))
    }

    @Test
    fun dependencies_follow_file_order_with_dynamic_row_count() {
        val raw = realNoticesText()
        val rows = dependencyTableRows(raw)
        val deps = parseReal().dependencies

        assertTrue("根文件依赖表应有数据行", rows.isNotEmpty())
        assertEquals("解析条数应等于当前根文件依赖表数据行数", rows.size, deps.size)
        assertEquals(
            "依赖顺序与文件完全一致",
            rows.map { cleanTestCell(it[1]) },
            deps.map { it.coordinate },
        )
        assertEquals(
            "序号与文件一致（当前为 2 起连续编号）",
            rows.map { cleanTestCell(it[0]).toInt() },
            deps.map { it.index },
        )
        assertTrue(
            "序号严格递增、不跳号",
            deps.map { it.index }.zipWithNext().all { (a, b) -> b == a + 1 },
        )
        assertEquals("第一行仍是 androidx.core:core-ktx:1.13.1", "androidx.core:core-ktx:1.13.1", deps.first().coordinate)
        assertTrue(
            "androidx.compose:compose-bom:2024.09.02 仍在依赖表中",
            deps.any { it.coordinate == "androidx.compose:compose-bom:2024.09.02" },
        )
    }

    @Test
    fun every_dependency_has_name_license_and_usage() {
        val rows = dependencyTableRows(realNoticesText())
        val deps = parseReal().dependencies
        assertEquals(rows.size, deps.size)
        deps.forEachIndexed { i, dep ->
            val cells = rows[i]
            assertTrue("依赖名非空：$dep", dep.coordinate.isNotBlank())
            assertTrue("依赖坐标应含 group:artifact:version：$dep", dep.coordinate.split(':').size >= 3)
            assertTrue("许可证非空：$dep", dep.license.isNotBlank())
            assertTrue("用途简述非空：$dep", dep.usage.isNotBlank())
            assertEquals("许可证列与文件一致：${dep.coordinate}", cleanTestCell(cells[2]), dep.license)
            assertEquals("用途列与文件一致：${dep.coordinate}", cleanTestCell(cells[3]), dep.usage)
        }
        // 非仅测试依赖全是 Apache-2.0；这条钉住许可证列没有读错列。
        deps.filter { !it.isTestOnly }.forEach { dep ->
            assertEquals("${dep.coordinate} 的许可证", "Apache-2.0", dep.license)
        }
        // 抽查首行用途，确认读到的是「我们用它的什么」那一列，而不是本地核实列。
        assertEquals("Android 基础 API 的 Kotlin 扩展", deps.first { it.coordinate == "androidx.core:core-ktx:1.13.1" }.usage)
    }

    @Test
    fun junit_is_epl_1_0_and_marked_test_only_not_in_apk() {
        val deps = parseReal().dependencies
        val junit = deps.first { it.coordinate.startsWith("junit:junit:") }
        assertEquals("junit:junit:4.13.2", junit.coordinate)
        assertEquals("Eclipse Public License 1.0", junit.license)
        assertTrue("用途必须注明单元测试", junit.usage.contains("单元测试"))
        assertTrue("用途必须注明不进入 APK", junit.usage.contains("不进入 APK"))
        assertTrue("junit 条目应被识别为仅测试依赖", junit.isTestOnly)

        // 所有仅测试依赖（当前已知 junit、sqlite-jdbc）都必须在用途里写明单元测试且不进 APK。
        val testOnly = deps.filter { it.isTestOnly }
        assertTrue("至少包含 junit", testOnly.any { it.coordinate.startsWith("junit:junit:") })
        testOnly.forEach { dep ->
            assertTrue("${dep.coordinate} 应注明单元测试：${dep.usage}", dep.usage.contains("单元测试"))
            assertTrue("${dep.coordinate} 应注明不进入 APK：${dep.usage}", dep.usage.contains("不进入 APK"))
        }
        // 新增的 sqlite-jdbc（若文档已有该行）按同一口径：Apache-2.0、仅单元测试、不进 APK。
        deps.firstOrNull { it.coordinate.startsWith("org.xerial:sqlite-jdbc:") }?.let { sqlite ->
            assertEquals("Apache-2.0", sqlite.license)
            assertTrue("sqlite-jdbc 应被识别为仅测试依赖", sqlite.isTestOnly)
        }
    }

    @Test
    fun bundled_notices_are_two_and_carry_source_content_and_license() {
        val notices = parseReal().bundledNotices
        assertEquals("随附 NOTICE 条数", 2, notices.size)
        val okhttp = notices[0]
        assertTrue(
            "第一条来源是 okhttp 的 publicsuffix NOTICE：${okhttp.source}",
            okhttp.source.contains("okhttp") && okhttp.source.contains("publicsuffix/NOTICE"),
        )
        assertTrue("内容提到 Public Suffix List：${okhttp.content}", okhttp.content.contains("Public Suffix List"))
        assertEquals("Mozilla Public License 2.0", okhttp.license)
        val room = notices[1]
        assertTrue(
            "第二条来源是 room-compiler 的 NOTICE.txt：${room.source}",
            room.source.contains("room-compiler") && room.source.contains("NOTICE.txt"),
        )
        assertTrue("内容非空：${room.content}", room.content.isNotBlank())
        assertTrue("许可说明非空：${room.license}", room.license.isNotBlank())
    }

    @Test
    fun parser_ignores_prose_rewording_and_only_depends_on_table_structure() {
        val real = realNoticesText()
        // 模拟另一条任务润色文档：所有标题、开头说明段换措辞，表格行原样保留。
        val reworded = real.lineSequence().joinToString("\n") { line ->
            when {
                line.startsWith("# ") -> "# 改写后的总标题"
                line.startsWith("## ") -> "## 改写后的章节标题"
                line.startsWith("### ") -> "### 改写后的小节标题"
                line.startsWith("本项目") -> "改写后的开头说明段落。"
                else -> line
            }
        }
        assertNotEquals("改写文本应与原文不同", real, reworded)

        val base = parseReal()
        val parsed = AboutNotices.parse(reworded)
        assertNotNull("只改措辞、保留表格结构时应仍能解析", parsed)
        parsed!!
        assertEquals(base.chatDemo, parsed.chatDemo)
        assertEquals(base.dependencies, parsed.dependencies)
        assertEquals(base.bundledNotices, parsed.bundledNotices)
    }

    @Test
    fun malformed_or_incomplete_text_returns_null_instead_of_throwing() {
        assertNull(AboutNotices.parse(""))
        assertNull(AboutNotices.parse("# 只有标题\n\n没有表格。"))
        assertNull(
            AboutNotices.parse(
                """
                | 项 | 内容 |
                |---|---|
                | 项目名 | chat-demo |
                | 许可证 | MIT |
                | 版权声明 | Copyright (c) 2026 DeepSeek |
                """.trimIndent(),
            ),
        )
        val real = realNoticesText()
        assertNull(
            "缺随附 NOTICE 表时整体降级",
            AboutNotices.parse(stripBundledNoticesTable(real)),
        )
        val withoutProjectRow = real.lineSequence()
            .filterNot { it.trim().startsWith("| 项目名") }
            .joinToString("\n")
        assertNotEquals("应确实删掉了项目名那一行", real, withoutProjectRow)
        assertNull(
            "缺 chat-demo 元信息键时整体降级",
            AboutNotices.parse(withoutProjectRow),
        )
    }

    // ── 许可文本来源：Gradle 生成的 assets 与仓库根文件逐字一致 ──────────────────────────────

    @Test
    fun generated_assets_are_verbatim_copies_of_repo_root_files() {
        for (name in listOf("LICENSE", "THIRD-PARTY-NOTICES.md")) {
            val rootBytes = repoFile(name).readBytes()
            val generatedBytes = generatedAsset(name).readBytes()
            assertArrayEquals("$name 的生成副本必须与仓库根文件逐字节一致", rootBytes, generatedBytes)
            assertEquals(
                "$name 的文本内容也必须一致",
                repoFile(name).readText(Charsets.UTF_8),
                generatedAsset(name).readText(Charsets.UTF_8),
            )
        }
        val names = generatedAsset("LICENSE").parentFile?.listFiles()?.map { it.name }?.toSet()
        assertEquals("assets/licenses 下只应生成这两份文件", setOf("LICENSE", "THIRD-PARTY-NOTICES.md"), names)
        assertFalse(
            "不得在源码树里提交许可副本（唯一来源是仓库根文件，副本由构建生成）",
            File(repoRoot(), "app/src/main/assets/licenses").exists(),
        )
    }

    // ── 文案与导航约束 ──────────────────────────────────────────────────────────────────

    @Test
    fun visible_copy_matches_new_positioning_and_avoids_official_or_multi_ai_claims() {
        val disclaimers = listOf(ABOUT_DISCLAIMER_1, ABOUT_DISCLAIMER_2)
        assertEquals(
            "本应用为个人开发的非官方客户端，部分实现移植自 DeepSeek 开源项目 chat-demo（MIT 许可）。",
            ABOUT_DISCLAIMER_1,
        )
        assertEquals("非官方项目，与 DeepSeek 无隶属关系，也未获其背书或支持。", ABOUT_DISCLAIMER_2)
        assertEquals("复刻 DeepSeek 官方 App 体验的第三方客户端", ABOUT_TAGLINE)
        assertEquals("仅支持 DeepSeek · 当前仅支持 deepseek-flash", ABOUT_MODEL_LINE)
        assertEquals("非官方客户端", ABOUT_NON_OFFICIAL_BADGE)
        assertEquals("MIT License · Copyright (c) 2026 namezx", ABOUT_LICENSE_LINE)
        assertEquals("© 2026 namezx", ABOUT_COPYRIGHT_LINE)
        assertEquals("兼容官方导出格式，可导入 chat-demo 导出的 ZIP。", ABOUT_COMPAT_NOTE)

        val visible = disclaimers + listOf(
            ABOUT_TAGLINE,
            ABOUT_MODEL_LINE,
            ABOUT_NON_OFFICIAL_BADGE,
            ABOUT_COMPAT_NOTE,
            ABOUT_LICENSE_LINE,
            ABOUT_COPYRIGHT_LINE,
        )
        val all = visible.joinToString("\n")
        assertTrue("必须有非官方声明", all.contains("非官方客户端") && all.contains("无隶属关系"))
        assertTrue("必须说明与 chat-demo 的移植关系与 MIT 许可", all.contains("chat-demo") && all.contains("MIT"))
        assertTrue("必须写明仅支持 DeepSeek 与 deepseek-flash", all.contains("仅支持 DeepSeek") && all.contains("deepseek-flash"))

        val forbidden = listOf(
            "兼容其他 AI", "兼容其他AI", "兼容其他", "多种模型", "多模型", "多服务商", "多个服务商",
            "官方支持", "官方合作", "官方版", "深度求索出品", "官方出品", "官方认证",
        )
        for (word in forbidden) {
            assertFalse("关于页文案不得出现「$word」", all.contains(word))
        }
        // 「复刻官方 App 体验」允许出现，但同一屏必须有紧邻的非官方声明（徽标 + 免责声明）。
        assertTrue(ABOUT_TAGLINE.contains("复刻"))
        assertTrue(ABOUT_TAGLINE.contains("第三方客户端"))
        assertTrue(ABOUT_NON_OFFICIAL_BADGE.contains("非官方"))
    }

    @Test
    fun back_navigation_closes_subpages_before_about() {
        assertNull("主页面按返回＝关闭关于页、回到设置弹窗", aboutBackTarget(AboutRoute.Main))
        assertEquals("MIT 全文返回关于主页面", AboutRoute.Main, aboutBackTarget(AboutRoute.License))
        assertEquals("第三方许可列表返回关于主页面", AboutRoute.Main, aboutBackTarget(AboutRoute.NoticesList))
        assertEquals("第三方许可原文返回列表页", AboutRoute.NoticesList, aboutBackTarget(AboutRoute.NoticesRaw))

        // 从第三方原文一路按返回：原文 → 列表 → 主页面 → 关闭（null）。
        val path = mutableListOf<AboutRoute>()
        var cursor: AboutRoute? = AboutRoute.NoticesRaw
        while (cursor != null) {
            path += cursor
            cursor = aboutBackTarget(cursor)
        }
        assertEquals(
            listOf(AboutRoute.NoticesRaw, AboutRoute.NoticesList, AboutRoute.Main),
            path,
        )
    }

    @Test
    fun version_and_package_labels_use_runtime_values() {
        assertEquals("版本 0.1.0（1）", formatVersionLabel("0.1.0", 1))
        assertEquals("版本 2.3.4（567）", formatVersionLabel("2.3.4", 567))
        assertEquals("包名 com.namezx.nxchat", formatPackageLabel("com.namezx.nxchat"))
    }
}
