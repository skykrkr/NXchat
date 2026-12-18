package com.namezx.nxchat.net

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 带附件的请求体：官方把附件放在 `content` 的块数组里，且**文件块排在文字块之前**
 * （上游网页前端 `src/services/chat/reply.ts:toUserParam`）。
 *
 * 这条错了不会报错：服务端只会说「内容格式不对」或者干脆看不到附件，
 * 界面上完全看不出是本地拼错，所以直接对 JSON 断言。
 */
class FileBlockRequestTest {

    private fun parse(json: String): JsonObject = appJson.parseToJsonElement(json).jsonObject

    private fun ChatRequest.encode() = encodeChatRequestJson(this)

    @Test
    fun `没有附件时 content 仍是字符串`() {
        val json = ChatRequest(messages = listOf(ChatMessage("user", "你好"))).encode()
        val content = parse(json)["messages"]!!.jsonArray[0].jsonObject["content"]!!
        assertTrue("content 应该是字符串，实际：$content", content is JsonPrimitive)
        assertEquals("你好", (content as JsonPrimitive).content)
    }

    @Test
    fun `图片附件用 image 块且 file_id 原样带出`() {
        val message = ChatMessage(
            role = "user",
            content = "这是什么",
            files = listOf(FileBlockParam.of("file_abc123", isImage = true)),
        )
        val content = parse(ChatRequest(messages = listOf(message)).encode())["messages"]!!
            .jsonArray[0].jsonObject["content"]!!.jsonArray

        assertEquals(2, content.size)
        val block = content[0].jsonObject
        assertEquals("image", (block["type"] as JsonPrimitive).content)
        val source = block["source"]!!.jsonObject
        assertEquals("file", (source["type"] as JsonPrimitive).content)
        assertEquals("file_abc123", (source["file_id"] as JsonPrimitive).content)
    }

    @Test
    fun `非图片附件用 document 块`() {
        val message = ChatMessage("user", "", files = listOf(FileBlockParam.of("file_doc", isImage = false)))
        val content = parse(ChatRequest(messages = listOf(message)).encode())["messages"]!!
            .jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals("document", (content[0].jsonObject["type"] as JsonPrimitive).content)
    }

    @Test
    fun `文件块排在文字块之前`() {
        val message = ChatMessage("user", "正文", files = listOf(FileBlockParam.of("file_1", isImage = true)))
        val content = parse(ChatRequest(messages = listOf(message)).encode())["messages"]!!
            .jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals("image", (content[0].jsonObject["type"] as JsonPrimitive).content)
        assertEquals("text", (content[1].jsonObject["type"] as JsonPrimitive).content)
        assertEquals("正文", (content[1].jsonObject["text"] as JsonPrimitive).content)
    }

    @Test
    fun `只发图片不写字时没有空文字块`() {
        // 上游 toUserParam 里 `...(content ? [{type:'text'}] : [])`：文字为空就不加这一块
        val message = ChatMessage("user", "", files = listOf(FileBlockParam.of("file_2", isImage = true)))
        val content = parse(ChatRequest(messages = listOf(message)).encode())["messages"]!!
            .jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals(1, content.size)
        assertEquals("image", (content[0].jsonObject["type"] as JsonPrimitive).content)
    }

    @Test
    fun `多个附件保持顺序`() {
        val message = ChatMessage(
            "user",
            "看图",
            files = listOf(
                FileBlockParam.of("f1", isImage = true),
                FileBlockParam.of("f2", isImage = false),
                FileBlockParam.of("f3", isImage = true),
            ),
        )
        val content = parse(ChatRequest(messages = listOf(message)).encode())["messages"]!!
            .jsonArray[0].jsonObject["content"]!!.jsonArray
        val ids = (0 until 3).map {
            (content[it].jsonObject["source"]!!.jsonObject["file_id"] as JsonPrimitive).content
        }
        assertEquals(listOf("f1", "f2", "f3"), ids)
    }

    @Test
    fun `不带附件的消息在有附件的一轮里仍是字符串`() {
        // 历史里只有这一轮带图，前面的纯文字轮不能被一起改成块数组（服务端对 assistant 的
        // 块形态另有要求，多改一处就多一处炸点）
        val json = ChatRequest(
            messages = listOf(
                ChatMessage("user", "第一句"),
                ChatMessage("assistant", "第一答"),
                ChatMessage("user", "看图", files = listOf(FileBlockParam.of("f9", isImage = true))),
            ),
        ).encode()
        val messages = parse(json)["messages"]!!.jsonArray
        assertTrue(messages[0].jsonObject["content"] is JsonPrimitive)
        assertTrue(messages[1].jsonObject["content"] is JsonPrimitive)
        assertTrue(messages[2].jsonObject["content"] is JsonArray)
    }

    @Test
    fun `附件不改动其它字段`() {
        val json = ChatRequest(
            messages = listOf(ChatMessage("user", "hi", files = listOf(FileBlockParam.of("f", true)))),
            system = "you are a helper",
        ).encode()
        assertTrue(json.contains("\"system\":\"you are a helper\""))
        assertFalse(json.contains("files"))
        assertFalse(json.contains("max_tokens"))
    }
}
