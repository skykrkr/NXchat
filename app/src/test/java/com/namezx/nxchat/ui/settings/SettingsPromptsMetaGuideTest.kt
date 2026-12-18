package com.namezx.nxchat.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * system 的组成：可编辑的基底（默认官方身份句）→ 人格提示词 → **隐藏且不可改的系统使用说明**。
 *
 * 为什么值得钉住：
 *  - 那段说明用户看不到、也改不到，只能由组装函数保证「无论系统提示词/人格提示词空不空、清没清空，
 *    它都始终发送」，少发一段模型就会把 latest_reminder 当成用户说的话；
 *  - system 是提示词缓存的最长前缀：里面只能有恒定文本，不能出现日期、时刻、地点、平台等动态值；
 *  - 搜索规则以模型看得到的工具列表里有没有 deepseek_web_search 为准，不让模型自省本轮请求字段；
 *  - 官方身份句仍是设置栏的默认值，可被用户修改或清空，不能被隐藏说明挤掉可编辑性。
 */
class SettingsPromptsMetaGuideTest {

    private val official = SettingsPrompts.OFFICIAL_SYSTEM_PROMPT
    private val zh = SettingsPrompts.META_GUIDE_ZH
    private val en = SettingsPrompts.META_GUIDE_EN

    // ---- ① 官方身份句：仍是可编辑的默认值 ----

    @Test
    fun `官方身份句原文不变且仍是默认基底`() {
        assertEquals("该助手为DeepSeek，由深度求索公司创造。", official)
        assertEquals("$official\n$zh", SettingsPrompts.compose(official, "", "zh-CN"))
    }

    @Test
    fun `用户可改系统提示词 不回落官方句`() {
        val out = SettingsPrompts.compose("我是甲方", "", "zh-CN")
        assertTrue(out.startsWith("我是甲方"))
        assertFalse("用户改过就不该再带官方身份句：$out", out.contains(official))
        assertTrue("隐藏说明仍要附带：$out", out.endsWith(zh))
    }

    @Test
    fun `清空系统提示词后官方句不再发送 但隐藏说明仍在`() {
        val out = SettingsPrompts.compose("", "", "zh-CN")
        assertFalse("清空后不该回落官方句：$out", out.contains(official))
        assertEquals("清空后 system 就是那段隐藏说明", zh, out)
    }

    // ---- ② 隐藏说明的内容（中文） ----

    @Test
    fun `中文说明写明 latest_reminder 是应用附带的上下文信息 不是用户说的话也不是用户提供的事实`() {
        assertTrue(zh, zh.contains("latest_reminder"))
        assertTrue(zh, zh.contains("应用附带的上下文信息"))
        assertTrue(zh, zh.contains("不是用户说的话"))
        assertTrue(zh, zh.contains("也不是用户提供的事实"))
        assertTrue(zh, zh.contains("日期、星期、地点、平台、语言"))
    }

    @Test
    fun `中文说明写明以最新一条为准 旧的已被覆盖`() {
        assertTrue(zh, zh.contains("请以最近一条为准"))
        assertTrue(zh, zh.contains("更早的旧记录已被覆盖"))
        assertTrue(zh, zh.contains("可以忽略"))
    }

    @Test
    fun `中文说明写明不要主动复述强调解释来源 也不要说成用户提供的信息`() {
        assertTrue(zh, zh.contains("仅在相关时使用"))
        assertTrue(zh, zh.contains("不要主动向用户复述、强调或解释它的来源"))
        assertTrue(zh, zh.contains("不要把其中的内容说成用户提供的信息"))
    }

    @Test
    fun `中文说明写明地点是用户手动设置 不是设备定位`() {
        assertTrue(zh, zh.contains("地点来自用户在应用设置里的手动选择"))
        assertTrue(zh, zh.contains("不是设备定位"))
    }

    @Test
    fun `中文说明写明日期星期按最新 latest_reminder 实时问题按工具是否可用决定搜索`() {
        assertTrue(zh, zh.contains("用户询问当前日期或星期时，按最新的 latest_reminder 回答"))
        assertTrue(zh, zh.contains("工具列表里有 deepseek_web_search"))
        assertTrue(zh, zh.contains("需要实时信息的问题"))
        assertTrue(zh, zh.contains("当前具体时刻"))
        assertTrue(zh, zh.contains("先用它搜索核实再回答"))
        assertTrue(zh, zh.contains("没有可用的搜索工具或搜不到时"))
        assertTrue(zh, zh.contains("直接说明拿不到，不要编造"))
        assertTrue(zh, zh.contains("普通聊天、翻译、写作等不需要实时信息的请求不必搜索"))
    }

    @Test
    fun `说明不再让模型自省请求字段 也不带元信息元话术`() {
        for (old in listOf("声明", "元信息", "元数据", "搜索状态")) {
            assertFalse("中文说明不该再出现旧措辞「$old」：$zh", zh.contains(old))
        }
        for (old in listOf("declar", "metadata", "search status", "system-injected")) {
            assertFalse("英文说明不该再出现旧措辞「$old」：$en", en.contains(old, ignoreCase = true))
        }
    }

    // ---- ③ 隐藏说明的内容（英文） ----

    @Test
    fun `英文说明覆盖同等要点且不混中文`() {
        assertTrue(en, en.contains("latest_reminder"))
        assertTrue(en, en.contains("context information supplied by the app"))
        assertTrue(en, en.contains("not something the user said"))
        assertTrue(en, en.contains("nor facts provided by the user"))
        assertTrue(en, en.contains("most recent latest_reminder"))
        assertTrue(en, en.contains("older ones have been superseded"))
        assertTrue(en, en.contains("do not proactively repeat, emphasize, or explain its source"))
        assertTrue(en, en.contains("do not present its content as information the user provided"))
        assertTrue(en, en.contains("manual selection in the app settings"))
        assertTrue(en, en.contains("not device-based positioning"))
        assertTrue(en, en.contains("current date or weekday"))
        assertTrue(en, en.contains("tool list includes deepseek_web_search"))
        assertTrue(en, en.contains("needs real-time information"))
        assertTrue(en, en.contains("current time of day"))
        assertTrue(en, en.contains("use it to search and verify first"))
        assertTrue(en, en.contains("no search tool is available or the search returns nothing"))
        assertTrue(en, en.contains("cannot get the information and do not make it up"))
        assertTrue(en, en.contains("do not require a search"))
        assertFalse("英文说明不该混进中文：$en", Regex("""[\u4e00-\u9fff]""").containsMatchIn(en))
    }

    @Test
    fun `说明按界面语言取中文或英文`() {
        assertEquals(zh, SettingsPrompts.metaGuide("zh-CN"))
        assertEquals(zh, SettingsPrompts.metaGuide("zh"))
        assertEquals(en, SettingsPrompts.metaGuide("en-US"))
        assertEquals(en, SettingsPrompts.metaGuide("en-GB"))
    }

    // ---- ④ 拼装位置：永远在末尾，且只有一段 ----

    @Test
    fun `说明接在官方提示词后面 中间只有一行换行`() {
        assertEquals(
            "$official\n$zh",
            SettingsPrompts.compose(official, "", "zh-CN"),
        )
    }

    @Test
    fun `人格提示词用空行分隔 说明仍在最后`() {
        val out = SettingsPrompts.compose("我是甲方", "说话简短些", "zh-CN")
        assertEquals("我是甲方\n\n说话简短些\n$zh", out)
        assertTrue("说明必须在最后：$out", out.endsWith(zh))
    }

    @Test
    fun `基底与人格都是空白时只发隐藏说明`() {
        assertEquals(zh, SettingsPrompts.compose("   ", "  ", "zh-CN"))
        assertEquals(en, SettingsPrompts.compose("", "", "en-US"))
    }

    @Test
    fun `清空系统提示词但保留人格时 人格与说明都在 官方句不在`() {
        val out = SettingsPrompts.compose("", "说话简短些", "zh-CN")
        assertEquals("说话简短些\n$zh", out)
        assertFalse(out.contains(official))
    }

    @Test
    fun `重复拼装或重复追加不会长出第二段说明`() {
        val once = SettingsPrompts.compose(official, "", "zh-CN")
        assertEquals(once, SettingsPrompts.compose(once, "", "zh-CN"))
        assertEquals(once, SettingsPrompts.appendRule(once, zh))
        assertEquals(1, Regex(Regex.escape(zh)).findAll(once).count())
        // 英文同理：把拼好的整段再当基底传进来，不会叠出第二段
        val onceEn = SettingsPrompts.compose("", "be brief", "en-US")
        assertTrue(onceEn.endsWith(en))
        assertEquals(onceEn, SettingsPrompts.compose(onceEn, "", "en-US"))
        assertEquals(onceEn, SettingsPrompts.appendRule(onceEn, en))
        assertEquals(1, Regex(Regex.escape(en)).findAll(onceEn).count())
        // 用户把含说明的整段当基底、又带人格：说明已存在就不再追加第二段（只接人格）
        val withPersonaAgain = SettingsPrompts.compose(onceEn, "多加点例子", "en-US")
        assertEquals(1, Regex(Regex.escape(en)).findAll(withPersonaAgain).count())
        assertTrue(withPersonaAgain.endsWith("多加点例子"))
    }

    // ---- ⑤ system 里不许有会变的东西（缓存前提） ----

    @Test
    fun `system 里没有时刻与日期`() {
        for (language in listOf("zh-CN", "en-US")) {
            val out = SettingsPrompts.compose(official, "人格", language)
            assertFalse("不能出现日期：$out", Regex("""\d{4}-\d{2}-\d{2}""").containsMatchIn(out))
            assertFalse("不能出现时刻：$out", Regex("""\d{1,2}:\d{2}""").containsMatchIn(out))
            assertFalse("不能带年份数字：$out", Regex("""20\d{2}""").containsMatchIn(out))
            assertFalse("不能写具体星期：$out", Regex("""星期[一二三四五六日天]""").containsMatchIn(out))
            assertFalse("不能写具体星期英文：$out", Regex("""\b(Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday)\b""").containsMatchIn(out))
        }
    }

    @Test
    fun `system 里不出现具体地点与平台值`() {
        for (language in listOf("zh-CN", "en-US")) {
            val out = SettingsPrompts.compose(official, "", language)
            for (place in listOf("示例市", "测试市", "中国", "所在城市", "App")) {
                assertFalse("system 里不能出现动态值 $place：$out", out.contains(place))
            }
        }
    }

    @Test
    fun `同样的设置拼两次结果完全相同`() {
        assertEquals(
            SettingsPrompts.compose(official, "人格", "zh-CN"),
            SettingsPrompts.compose(official, "人格", "zh-CN"),
        )
        assertEquals(
            SettingsPrompts.compose("", "", "en-US"),
            SettingsPrompts.compose("", "", "en-US"),
        )
    }

    @Test
    fun `隐藏说明是编译期常量 只随界面语言取 不接搜索开关或模型`() {
        // const val 编译成 static final：运行期没有任何入口能按搜索开关或模型改掉它
        for (name in listOf("META_GUIDE_ZH", "META_GUIDE_EN")) {
            val field = SettingsPrompts::class.java.getDeclaredField(name)
            assertTrue("$name 应是 static 常量", java.lang.reflect.Modifier.isStatic(field.modifiers))
            assertTrue("$name 应是 final 常量", java.lang.reflect.Modifier.isFinal(field.modifiers))
        }
        // compose 只收基底、人格、语言三个字符串：搜索开关与模型不是它的输入
        val compose = SettingsPrompts::class.java.declaredMethods.single { it.name == "compose" }
        assertEquals(
            listOf(String::class.java, String::class.java, String::class.java),
            compose.parameterTypes.toList(),
        )
        // 反复取值逐字相同，且只有中文/英文两套
        assertEquals(zh, SettingsPrompts.metaGuide("zh-CN"))
        assertEquals(zh, SettingsPrompts.metaGuide("zh-TW"))
        assertEquals(en, SettingsPrompts.metaGuide("en-US"))
        assertEquals(en, SettingsPrompts.metaGuide("en-GB"))
        assertEquals(en, SettingsPrompts.metaGuide("ja-JP"))
    }
}
