package com.namezx.nxchat.net

import kotlinx.serialization.encodeToString
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 请求体序列化：system 必带、safety_check 只在「开启审核」时出现。
 *
 * 为什么值得单独测：这两处错了不会报错，只会悄悄少发一个字段或带上一个非法的取值，
 * 界面上完全看不出来，只有把 JSON 打出来才露馅。上游协议（types.ts:175 的 CreateMessageRequest）
 * 只认 `safety_check?: { level: 'high' }`，没有「关闭」这个取值。
 */
class ChatRequestJsonTest {

    private fun encode(safetyCheck: Boolean): String = appJson.encodeToString(
        ChatRequest.serializer(),
        ChatRequest(
            messages = listOf(ChatMessage("user", "hi")),
            system = "you are a helper",
            safety_check = if (safetyCheck) SafetyCheck() else null,
        ),
    )

    @Test
    fun `开启审核时带 safety_check 且取值是 high`() {
        val json = encode(true)
        assertTrue(json.contains("\"safety_check\":{\"level\":\"high\"}"))
        // system 是官方必填字段：拼好的提示词必须真出现在请求体里
        assertTrue(json.contains("\"system\":\"you are a helper\""))
    }

    @Test
    fun `关闭审核时整个字段消失而不是发 false`() {
        val json = encode(false)
        assertFalse(json.contains("safety_check"))
        assertFalse(json.contains("\"level\""))
    }

    /**
     * 上游 CreateMessageRequest（types.ts:175-184）没有 max_tokens 这个字段：
     * 输出上限由服务端按模型默认值决定。以前写死 4096 会让请求体多一个契约外字段，
     * 而且上限一旦比服务端默认值小，回答会被悄悄截断（截断原因只能从 stop_reason 看出来）。
     */
    @Test
    fun `请求体不带 max_tokens`() {
        val json = encode(true)
        assertFalse("请求体不该出现 max_tokens：$json", json.contains("max_tokens"))
        assertFalse("请求体不该出现 maxTokens：$json", json.contains("maxTokens"))
    }

    /**
     * 工具声明（上游 types.ts:163-180）：只有打开「智能搜索」时才发，
     * 且工具名与 type 都必须正好是 deepseek_web_search / deepseek_read_url。
     * 这条错了不会报错，只会安静地联网搜不到东西——所以直接对 JSON 断言。
     */
    @Test
    fun `打开智能搜索时声明两个官方工具`() {
        val json = appJson.encodeToString(
            ChatRequest.serializer(),
            ChatRequest(
                messages = listOf(ChatMessage("user", "今天的新闻里有什么大事")),
                tools = listOf(ServerToolDeclaration.READ_URL, ServerToolDeclaration.WEB_SEARCH),
            ),
        )
        assertTrue(json.contains("""{"type":"deepseek_read_url","name":"deepseek_read_url"}"""))
        assertTrue(json.contains("""{"type":"deepseek_web_search","name":"deepseek_web_search"}"""))
    }

    @Test
    fun `关闭智能搜索时整个 tools 字段不出现`() {
        val json = appJson.encodeToString(
            ChatRequest.serializer(),
            ChatRequest(messages = listOf(ChatMessage("user", "hi")), tools = null),
        )
        assertFalse(json.contains("tools"))
        assertFalse(json.contains("deepseek_web_search"))
    }
}
