package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 测什么：界面与朗读用的实时正文（[liveReplyText]）是「续写前缀 + 本轮已收到的全部新增正文」。
 *
 * 为什么值得测：客户端不再按 2 字/帧放行之后，收到多少就要显示多少——
 * 哪怕服务端一次推来一大段，屏上那一拍也必须是**整段**而不是被截去尾巴；
 * 同时续写的半截回答不能被覆盖掉，必须接在新增正文前面。
 */
class LiveReplyTextTest {

    @Test
    fun `已收到的正文全部进入实时文本_不截断不排队`() {
        val received = "这是一整段一次性到达的正文，共三十多个字，客户端不再按每帧字数放行。"
        assertEquals(received, liveReplyText(baseText = "", received = received))
    }

    @Test
    fun `续写时接在已有半截回答后面`() {
        // 续写前：半截回答在前缀里，本轮新增为空 → 屏幕仍显示完整的半截回答
        val received = StringBuilder()
        assertEquals("前半截", liveReplyText("前半截", received))
        // 本轮新增到了：显示「已有前缀 + 本轮收到的全部新增」
        received.append("，后面新增的内容")
        assertEquals("前半截，后面新增的内容", liveReplyText("前半截", received))
    }
}
