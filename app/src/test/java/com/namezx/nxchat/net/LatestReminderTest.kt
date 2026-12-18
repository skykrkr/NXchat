package com.namezx.nxchat.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * 元信息提醒（`latest_reminder` 角色消息）的格式：`日期,星期,地点,App,语言`。
 *
 * 为什么值得这么细地测：格式错了**不会报错**，要么被服务端 400 拒绝，要么模型把地点认错位；
 * 界面上完全看不出来。断言对着服务端的严格校验规则：
 *  - 五段逗号串，日期只认 `YYYY-MM-DD`（带时刻会被 400 拒绝）；
 *  - 日期与星期按设备本地时区算（UTC 会跨日说错「今天」）；
 *  - 星期用界面语言长名，语言项是「中文」/「English」；
 *  - 平台恒为 `App`；
 *  - 地点为空时保留空槽位（`2026-12-10,星期四,,App,中文`，仍是五段）；
 *  - 元信息里没有搜索开关、没有时刻。
 */
class LatestReminderTest {

    /** 2026-12-10 是星期四。北京时间 = UTC+8，所以 UTC 的 12-09T17:30 已经是北京的 12-10。 */
    private val beijing = ZoneId.of("Asia/Shanghai")
    private val noonBeijing: Instant = Instant.parse("2026-12-10T04:00:00Z")

    private fun text(
        now: Instant = noonBeijing,
        zone: ZoneId = beijing,
        languageKey: String = "zh-CN",
        location: String = "示例市",
    ) = LatestReminder.text(now, zone, languageKey, location)

    // ---- ① 五项格式 ----

    @Test
    fun `中文界面生成 日期,星期,地点,Android_App,语言 五项`() {
        assertEquals("2026-12-10,星期四,示例市,App,中文", text())
    }

    @Test
    fun `英文界面星期与语言项都跟着变`() {
        assertEquals("2026-12-10,Thursday,示例市,App,English", text(languageKey = "en-US"))
    }

    /**
     * 日期这一项**只能是 `YYYY-MM-DD`**：服务端按 `<date>,<weekday>,<location>,<platform>,<language>`
     * 严格校验这条消息的 content，带时刻会被 400 拒绝。
     */
    @Test
    fun `日期项不带时刻 只有年月日`() {
        val line = text()
        assertTrue("日期必须是 YYYY-MM-DD 开头：$line", Regex("""^\d{4}-\d{2}-\d{2},""").containsMatchIn(line))
        assertFalse("latest_reminder 里不能出现时刻：$line", Regex(""":\d{2}""").containsMatchIn(line))
        assertEquals("逗号串必须是五项：$line", 5, line.split(",").size)
        assertEquals("逗号必须有四个：$line", 4, line.count { it == ',' })
    }

    @Test
    fun `日期按本地时区算而不是 UTC`() {
        val instant = Instant.parse("2026-12-09T17:30:00Z")
        assertEquals("2026-12-10,星期四,示例市,App,中文", LatestReminder.text(instant, beijing, "zh-CN", "示例市"))
        assertEquals("2026-12-09,星期三,示例市,App,中文", LatestReminder.text(instant, ZoneId.of("UTC"), "zh-CN", "示例市"))
    }

    @Test
    fun `跨零点时日期与星期同时翻到新的一天`() {
        val instant = Instant.parse("2026-12-09T15:59:00Z") // 北京 12-09 23:59
        assertEquals("2026-12-09,星期三,示例市,App,中文", LatestReminder.text(instant, beijing, "zh-CN", "示例市"))
        val next = Instant.parse("2026-12-09T16:01:00Z") // 北京 12-10 00:01
        assertEquals("2026-12-10,星期四,示例市,App,中文", LatestReminder.text(next, beijing, "zh-CN", "示例市"))
    }

    /**
     * 地点为空时**保留空槽位**，仍是五段：`日期,星期,,App,语言`。
     * 服务端按五段校验；空槽只表示「用户没在设置里选地点」，模型不需要去猜。
     */
    @Test
    fun `地点为空时保留五个字段的空槽位`() {
        val line = text(location = "")
        assertEquals("2026-12-10,星期四,,App,中文", line)
        assertEquals("空地点也必须保留五段：$line", 5, line.split(",").size)
        assertEquals("第三个字段是空串：$line", "", line.split(",")[2])
        assertEquals("平台仍在第四段：$line", "App", line.split(",")[3])
    }

    @Test
    fun `只有空白的地点同样按空槽位处理`() {
        val line = text(location = "   ")
        assertEquals("2026-12-10,星期四,,App,中文", line)
        assertEquals(5, line.split(",").size)
    }

    // ---- ② 平台、语言、无搜索状态 ----

    @Test
    fun `平台固定为 App 不是 Web`() {
        assertEquals("App", LatestReminder.PLATFORM)
        assertTrue(text().split(",")[3] == "App")
        assertFalse("平台一项不能是 Web：${text()}", text().contains("Web"))
        assertFalse("平台一项不能是 Web：${text(languageKey = "en-US")}", text(languageKey = "en-US").contains("Web"))
    }

    @Test
    fun `元信息里没有任何搜索开关字样`() {
        for (language in listOf("zh-CN", "en-US")) {
            val line = text(languageKey = language)
            for (word in listOf("搜索", "联网", "search", "Search", "tools", "Web", "网页")) {
                assertFalse("元信息里不该出现「$word」：$line", line.contains(word))
            }
        }
    }

    @Test
    fun `元信息里没有当前时刻`() {
        val line = text(now = Instant.parse("2026-12-10T13:45:00Z")) // 北京 21:45
        assertFalse("不能带时:分：$line", Regex("""\d{1,2}:\d{2}""").containsMatchIn(line))
        assertFalse("不能带日期之外的数字串：$line", line.contains("21:45") || line.contains("13:45"))
        assertEquals(5, line.split(",").size)
    }

    @Test
    fun `语言项按界面语言取中文或 English`() {
        assertEquals("中文", LatestReminder.languageLabel("zh-CN"))
        assertEquals("English", LatestReminder.languageLabel("en-US"))
        assertEquals("English", text(languageKey = "en-GB").split(",").last())
    }

    @Test
    fun `同样的输入生成完全相同的字符串`() {
        assertEquals(text(), text())
        assertEquals(text(languageKey = "en-US", location = ""), text(languageKey = "en-US", location = ""))
    }

    // ---- ③ 序列化：角色就是 latest_reminder，且紧跟在提问前 ----

    @Test
    fun `序列化后 role 就是 latest_reminder 且紧跟 user 之前`() {
        val line = "2026-12-10,星期四,,App,中文"
        val messages = listOf(
            ChatMessage(ROLE_LATEST_REMINDER, line),
            ChatMessage("user", "今天几号"),
        )
        val json = encodeChatRequestJson(ChatRequest(messages = messages))
        assertTrue(
            json,
            json.contains("""{"role":"latest_reminder","content":"2026-12-10,星期四,,App,中文"}"""),
        )
        assertTrue("提醒必须在提问之前：$json", json.indexOf("latest_reminder") < json.indexOf("今天几号"))
        // 用户正文不被加任何前缀
        assertTrue(json, json.contains("""{"role":"user","content":"今天几号"}"""))
    }
}
