package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.net.SearchHit
import com.namezx.nxchat.net.ToolBlock

/**
 * 测什么：结构化引用（citations_delta）在流式累积层怎么折成正文里的 `[citation:N]`。
 *
 * 这些断言覆盖从「搜索命中落进 ToolTrace」到「本条消息来源表」再到「落库正文」的整条累积路径：
 * 序号必须等于 [citationSourcesOf] 给出的 1 基序号，标记必须落在事件到达时的块末，
 * 来源表里没有的地址必须跳过。
 */
class StreamCitationTest {

    private val twoHits = listOf(
        "第一条" to "https://a.test/1",
        "第二条" to "https://b.test/2",
    )

    /** 用真实的 ToolTrace 累积搜索块，与 collectInto 收到 StreamEvent.Tool 时走同一条路。 */
    private fun stateWith(vararg rounds: List<Pair<String, String>>): StreamState {
        val state = StreamState("assistant-1")
        var index = 0
        rounds.forEachIndexed { roundIndex, hits ->
            val id = "t$roundIndex"
            state.tools.accept(
                ToolBlock.Call(id, "deepseek_web_search", "search", "search", queries = listOf("问题$roundIndex")),
                index++,
            )
            state.tools.accept(
                ToolBlock.SearchOutcome(
                    id,
                    "search",
                    hits = hits.map { (title, url) -> SearchHit(title = title, url = url) },
                ),
                index++,
            )
        }
        return state
    }

    @Test
    fun `搜索块加正文加结构化引用后落库文本末尾带正确序号`() {
        val state = stateWith(twoHits)
        state.text.append("这是答案。")
        assertTrue(state.acceptCitation("https://b.test/2"))

        assertEquals("这是答案。[citation:2]", state.storedBody())
        assertEquals("这是答案。[citation:2]", state.fullText())
        assertTrue(state.text.endsWith("[citation:2]"))
    }

    @Test
    fun `来源表里找不到URL时不加标记`() {
        val state = stateWith(twoHits)
        state.text.append("答案")

        assertFalse(state.acceptCitation("https://unknown.test/x"))
        assertFalse(state.acceptCitation(null))
        assertFalse(state.acceptCitation(""))
        assertEquals("答案", state.storedBody())
    }

    @Test
    fun `两个text块各自带引用时标记各在其块末`() {
        val state = stateWith(twoHits)
        state.text.append("第一块正文")
        assertTrue(state.acceptCitation("https://a.test/1"))
        state.text.append("第二块正文")
        assertTrue(state.acceptCitation("https://b.test/2"))

        assertEquals("第一块正文[citation:1]第二块正文[citation:2]", state.storedBody())
    }

    @Test
    fun `跨轮去重后的序号以本条消息当前来源表为准`() {
        val state = stateWith(
            twoHits,
            listOf("第二条" to "https://b.test/2", "第三条" to "https://c.test/3"),
        )
        state.text.append("答案")
        // a=1, b=2, c=3（b 第二轮再次命中不重新编号）
        assertTrue(state.acceptCitation("https://c.test/3"))
        assertTrue(state.acceptCitation("https://b.test/2"))

        assertEquals("答案[citation:3][citation:2]", state.storedBody())
    }

    @Test
    fun `URL比较先精确再退一步去掉片段`() {
        val state = stateWith(
            listOf(
                "带锚点一" to "https://a.test/page#s1",
                "带锚点二" to "https://a.test/page#s2",
            ),
        )
        state.text.append("答案")
        // 精确命中第二个锚点：不能被同路径的第一个抢先
        assertTrue(state.acceptCitation("https://a.test/page#s2"))
        assertTrue(state.acceptCitation("https://a.test/page#s3"))
        // 来源带片段、引用不带片段：去掉片段后仍能对上第一条
        assertTrue(state.acceptCitation("https://a.test/page"))

        assertEquals(
            "答案[citation:2][citation:1][citation:1]",
            state.storedBody(),
        )
    }

    @Test
    fun `纯函数按URL找序号且空地址返回不存在`() {
        val sources = citationSourcesOf(stateWith(twoHits).tools.summary())
        assertEquals(1, citationIndexOf(sources, "https://a.test/1"))
        assertEquals(2, citationIndexOf(sources, "https://b.test/2"))
        assertEquals(2, citationIndexOf(sources, "https://b.test/2#part"))
        assertNull(citationIndexOf(sources, "https://b.test/other"))
        assertNull(citationIndexOf(sources, null))
        assertNull(citationIndexOf(sources, "  "))
    }
}
