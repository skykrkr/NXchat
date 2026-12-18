package com.namezx.nxchat.net

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 测什么：失败路径的映射——流里的 error 帧怎么变成「失败」，以及网络层错误怎么分类。
 * 具体是 net/ApiClient.kt 的 errorMessageOf、net/ApiErrors.kt 的 ApiError / classifyStatus /
 * isRetryableApiError，加上 SseDecoder 对 `event: error` 的透传。
 *
 * 为什么这么测：
 *  - 服务端在流式返回中途报错（超时、限流、内容被拦）时不发 message_stop，而是丢一帧错误；
 *    这一步要是没接住，界面会停在「正在生成」直到下次操作，看起来像卡死；
 *  - 判断「值不值得重试」只由错误分类决定，分类错会导致要么无限重试烧额度，要么一次都不重试；
 *  - ApiClient.pump 里的粘合部分是 private（且不改动 net/ 以实现可测性重构），
 *    这里改为把它的三段判据当作纯函数测：错误对象识别、事件名透传、错误分类。粘合顺序
 *    「先认 error 对象，再认 event: error，最后当正常事件」未在此覆盖。
 */
class ApiErrorMappingTest {

    private fun json(text: String) = Json.parseToJsonElement(text)

    // ---------- error 帧 → 失败 ----------

    @Test
    fun 错误帧_能取出服务端的错误文案() {
        assertEquals("等待生成超时", errorMessageOf(json("""{"error":{"message":"等待生成超时"}}""")))
    }

    @Test
    fun 错误帧_形状不符时不误判为错误() {
        // 只认 { error: { message: String } } 这一种形状（含 error 对象里没有 message 字段的情况）
        assertNull(errorMessageOf(json("""{"error":"字符串不是对象"}""")))
        assertNull(errorMessageOf(json("""{"error":{"code":"x"}}""")))
        assertNull(errorMessageOf(json("""[1,2,3]""")))
        assertNull(errorMessageOf(null))
        // 反过来：任何帧只要带 error.message 都算错误帧（不按 type 过滤），
        // 这正是「先认 error 对象」的判据，写死在这里防止有人给它加类型白名单
        assertEquals("x", errorMessageOf(json("""{"type":"content_block_delta","error":{"message":"x"}}""")))
    }

    @Test
    fun 错误帧_错误对象要映射成stream类失败并带分类() {
        val error = ApiError.Stream("等待生成超时")
        assertEquals(ApiErrorKind.STREAM, error.kind)
        assertTrue(error.describe().contains("等待生成超时"))
        assertTrue(error.describe().startsWith("服务在流式返回中报错"))
    }

    @Test
    fun 错误帧_事件名error由解码器原样透传() {
        // pump 靠 sse.event == "error" 判断「这是错误帧」，事件名一旦被吃掉就接不住失败
        val decoder = SseDecoder()
        val events = decoder.push("event: error\ndata: {\"error\":{\"message\":\"boom\"}}\n\n")
        assertEquals(1, events.size)
        assertEquals("error", events[0].event)
        assertEquals("boom", errorMessageOf(json(events[0].data)))
    }

    // ---------- 失败分类与是否值得重试 ----------

    @Test
    fun 分类_按状态码归类() {
        assertEquals(ApiErrorCondition.UNAUTHORIZED, classifyStatus(401))
        assertEquals(ApiErrorCondition.INSUFFICIENT_BALANCE, classifyStatus(402))
        assertEquals(ApiErrorCondition.TOO_LARGE, classifyStatus(413))
        assertEquals(ApiErrorCondition.RATE_LIMITED, classifyStatus(429))
        assertEquals(ApiErrorCondition.SERVER_BUSY, classifyStatus(503))
        assertEquals(ApiErrorCondition.OTHER, classifyStatus(400))
        assertEquals(ApiErrorCondition.OTHER, classifyStatus(null))
    }

    @Test
    fun 分类_网络错误与协议错误各有归属() {
        assertEquals(ApiErrorCondition.NETWORK, classifyApiError(ApiError.Network(java.io.IOException("断网"))))
        assertEquals(ApiErrorCondition.SERVER_BUSY, classifyApiError(ApiError.Http(500, "")))
        assertEquals(ApiErrorCondition.OTHER, classifyApiError(ApiError.Stream("x")))
        assertEquals(ApiErrorCondition.OTHER, classifyApiError(IllegalStateException("非接口异常")))
    }

    @Test
    fun 重试_只有网络限流与服务繁忙才值得重试() {
        assertTrue(isRetryableApiError(ApiError.Network(java.io.IOException("断网"))))
        assertTrue(isRetryableApiError(ApiError.Http(429, "")))
        assertTrue(isRetryableApiError(ApiError.Http(500, "")))
        assertFalse(isRetryableApiError(ApiError.Http(401, "")))
        assertFalse(isRetryableApiError(ApiError.Http(402, "")))
        assertFalse(isRetryableApiError(ApiError.Stream("x")))
        assertFalse(isRetryableApiError(ApiError.Interrupted()))
    }

    @Test
    fun 文案_错误描述里不许出现请求头或密钥这类内容() {
        val describe = ApiError.Http(401, "invalid api key").describe()
        assertTrue(describe.contains("401"))
        assertFalse(describe.contains("Bearer"))
        assertFalse(describe.contains("x-api-key"))
    }
}
