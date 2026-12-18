package com.namezx.nxchat.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 测什么：Messages API 流式事件解析（net/MessageEvent.kt 的 MessageEventParser）。
 *
 * 为什么这么测：
 *  - 解析层决定「一段回答里哪些字进正文、哪些进思考、哪些必须丢弃」，写错的表现是内容串台
 *    （思考混进正文、签名被当正文显示）或整段回答被打断，都属于线上才知道、本地难复现的问题；
 *  - 上游实现刻意「只校验消费这条事件所需字段，认不出来的静默丢弃」，这条容错策略也是被测对象：
 *    一个陌生事件不许让整段回答崩掉；
 *  - 直接用 JSON 字面量当输入（与线上报文字节一致），不经网络，因此结果是确定性的。
 *
 * 说明：MessageEventParser 是 internal（只在本模块内可见），单测在同一个 Gradle 模块内，
 * 可以直接调用；这样测的是生产代码本身，而不是复制一份解析逻辑。
 */
class MessageEventParserTest {

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private fun read(text: String): MessageStreamEvent? = MessageEventParser.read(json(text))

    // ---------- content_block_delta 的两条路径 ----------

    @Test
    fun delta_文本增量走正文路径() {
        val event = read("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"你好"}}""")
        assertEquals(MessageStreamEvent.ContentBlockDelta(0, BlockDelta.Text("你好")), event)
    }

    @Test
    fun delta_思考增量走思考路径不许混进正文() {
        val event = read("""{"type":"content_block_delta","index":1,"delta":{"type":"thinking_delta","thinking":"先想一想"}}""")
        assertEquals(MessageStreamEvent.ContentBlockDelta(1, BlockDelta.Thinking("先想一想")), event)
    }

    @Test
    fun delta_签名增量单独成一路界面不展示() {
        val event = read("""{"type":"content_block_delta","index":1,"delta":{"type":"signature_delta","signature":"abc"}}""")
        assertEquals(MessageStreamEvent.ContentBlockDelta(1, BlockDelta.Signature("abc")), event)
    }

    @Test
    fun delta_本轮不消费的增量类型返回null() {
        assertNull(read("""{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{"}}"""))
    }

    // ---------- citations_delta：服务端用结构化字段下发引用 ----------

    @Test
    fun delta_结构化引用事件解出地址标题与引用原文() {
        val event = read(
            """{"type":"content_block_delta","index":2,"delta":{"type":"citations_delta",
               "citation":{"type":"web_search_result_location","url":"https://a.test/1",
               "title":"示例标题","encrypted_index":"","cited_text":"被引用的原文"}}}""",
        )
        assertEquals(
            MessageStreamEvent.ContentBlockDelta(
                2,
                BlockDelta.Citation("https://a.test/1", "示例标题", "被引用的原文"),
            ),
            event,
        )
    }

    @Test
    fun delta_引用缺url或标题或引用原文时按不存在处理不丢事件() {
        assertEquals(
            MessageStreamEvent.ContentBlockDelta(0, BlockDelta.Citation(null, null, "只有原文")),
            read("""{"type":"content_block_delta","index":0,"delta":{"type":"citations_delta","citation":{"cited_text":"只有原文"}}}"""),
        )
        assertEquals(
            MessageStreamEvent.ContentBlockDelta(0, BlockDelta.Citation("https://a.test/1", null, null)),
            read("""{"type":"content_block_delta","index":0,"delta":{"type":"citations_delta","citation":{"url":"https://a.test/1"}}}"""),
        )
        // 字段为 null 同样按「不存在」
        assertEquals(
            MessageStreamEvent.ContentBlockDelta(0, BlockDelta.Citation(null, null, null)),
            read("""{"type":"content_block_delta","index":0,"delta":{"type":"citations_delta","citation":{"url":null,"title":null,"cited_text":null}}}"""),
        )
        // 字段类型不对：这一项按不存在，其余字段照常解析
        assertEquals(
            MessageStreamEvent.ContentBlockDelta(0, BlockDelta.Citation(null, "标题", null)),
            read("""{"type":"content_block_delta","index":0,"delta":{"type":"citations_delta","citation":{"url":123,"title":"标题","cited_text":["x"]}}}"""),
        )
    }

    @Test
    fun delta_引用事件形状不对时不崩且丢弃() {
        // citation 不是对象
        assertNull(read("""{"type":"content_block_delta","index":0,"delta":{"type":"citations_delta","citation":"https://a.test/1"}}"""))
        assertNull(read("""{"type":"content_block_delta","index":0,"delta":{"type":"citations_delta","citation":["https://a.test/1"]}}"""))
        assertNull(read("""{"type":"content_block_delta","index":0,"delta":{"type":"citations_delta","citation":null}}"""))
        // 没有 citation 字段 / delta 不是对象 / 事件不是对象：当坏帧或未知事件跳过
        assertNull(read("""{"type":"content_block_delta","index":0,"delta":{"type":"citations_delta"}}"""))
        assertNull(read("""{"type":"content_block_delta","index":0,"delta":"citations_delta"}"""))
        assertNull(MessageEventParser.read(json("[]")))
        // 类型不对的增量不是引用事件
        assertNull(read("""{"type":"content_block_delta","index":0,"delta":{"type":"citation","url":"https://a.test/1"}}"""))
    }

    @Test
    fun delta_缺text字段或index非法都不猜_直接丢弃() {
        assertNull(read("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta"}}"""))
        assertNull(read("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"x"}}"""))
        assertNull(read("""{"type":"content_block_delta","index":-1,"delta":{"type":"text_delta","text":"x"}}"""))
        assertNull(read("""{"type":"content_block_delta","index":"0","delta":{"type":"text_delta","text":"x"}}"""))
    }

    // ---------- content_block_start 的块类型 ----------

    @Test
    fun start_文本块与思考块分别识别() {
        assertEquals(
            MessageStreamEvent.ContentBlockStart(0, OutputBlock.Text("")),
            read("""{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}"""),
        )
        assertEquals(
            MessageStreamEvent.ContentBlockStart(1, OutputBlock.Thinking("摘要", "sig")),
            read(
                """{"type":"content_block_start","index":1,"content_block":
                   {"type":"thinking","thinking":"摘要","signature":"sig"}}""",
            ),
        )
    }

    @Test
    fun start_客户端工具块归到Other不当作坏帧() {
        // tool_use 是客户端工具调用，本应用没有客户端工具，认识它只是不要当成坏帧
        assertEquals(
            MessageStreamEvent.ContentBlockStart(0, OutputBlock.Other("tool_use")),
            read("""{"type":"content_block_start","index":0,"content_block":{"type":"tool_use"}}"""),
        )
    }

    @Test
    fun start_陌生块类型当作不认识丢弃() {
        assertNull(read("""{"type":"content_block_start","index":0,"content_block":{"type":"mystery"}}"""))
        assertNull(read("""{"type":"content_block_start","index":0}"""))
    }

    // ---------- 其余事件的正常与异常分支 ----------

    @Test
    fun 会话开始与分块结束() {
        assertEquals(
            MessageStreamEvent.MessageStart("msg_1", "deepseek"),
            read("""{"type":"message_start","message":{"id":"msg_1","model":"deepseek"}}"""),
        )
        assertEquals(MessageStreamEvent.ContentBlockStop(0), read("""{"type":"content_block_stop","index":0}"""))
    }

    @Test
    fun 结束原因只认官方四个取值() {
        assertEquals(
            MessageStreamEvent.MessageDelta("end_turn"),
            read("""{"type":"message_delta","delta":{"stop_reason":"end_turn"}}"""),
        )
        assertNull(read("""{"type":"message_delta","delta":{"stop_reason":"made_up"}}"""))
        assertNull(read("""{"type":"message_delta","delta":{}}"""))
    }

    @Test
    fun 正常结束的唯一信号是message_stop() {
        assertEquals(MessageStreamEvent.MessageStop, read("""{"type":"message_stop"}"""))
    }

    // ---------- 用量：命中缓存时必须解析出缓存两项 ----------

    /**
     * 协议语义：input_tokens 只是「未命中缓存的输入」，真正喂进模型的上下文还要加上
     * cache_creation_input_tokens 与 cache_read_input_tokens。只读 input/output 会把缓存部分整段漏掉，
     * 导出累计 token 时就是静默低估，所以这两项必须在解析层就落地。
     */
    @Test
    fun 命中缓存时_usage里的缓存两项要解析出来() {
        val event = read(
            """{"type":"message_start","message":{"id":"msg_1","model":"deepseek","usage":
               {"input_tokens":13,"cache_creation_input_tokens":7,
                "cache_read_input_tokens":4000,"output_tokens":1}}}""",
        )
        assertEquals(
            MessageStreamEvent.MessageStart("msg_1", "deepseek", TokenUsage(13, 1, 7, 4000)),
            event,
        )
    }

    /** 没带缓存两项的老响应仍要能解析，缓存两列保持 null（未知），不能被补成 0。 */
    @Test
    fun usage缺缓存两项时_缓存列保持null() {
        val event = read(
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"},
               "usage":{"input_tokens":13,"output_tokens":42}}""",
        )
        assertEquals(
            MessageStreamEvent.MessageDelta("end_turn", TokenUsage(13, 42, null, null)),
            event,
        )
    }

    @Test
    fun 不认识的事件与心跳一律静默丢弃且不抛异常() {
        assertNull(read("""{"type":"ping"}"""))
        assertNull(read("""{"type":"totally_new_event","payload":1}"""))
        assertNull(MessageEventParser.read(JsonNull))
        assertNull(MessageEventParser.read(null))
        assertTrue(true) // 本用例的核心是「没抛异常」
    }

    // ---------- 服务端工具块：搜索真的是服务端做的，客户端要如实解出来 ----------

    /**
     * 上游把调用块与结果块分开下发、用 tool_use_id 关联（types.ts:46-55、80-86）。
     * 这两段 JSON 就是「搜了什么词 + 搜到哪些网页」的原始报文形状；
     * 解析层丢了它们，界面就只能显示一段没有来源的回答。
     */
    private val callJson = """
        {"type":"content_block_start","index":0,"content_block":{
          "type":"server_tool_use","id":"srvtoolu_s_1_9f","name":"deepseek_web_search",
          "kind":"search","caller":{"type":"direct"},
          "input":{"action":"search","queries":["今天的新闻里有什么大事","今日要闻"]}}}
    """.trimIndent()

    private val resultJson = """
        {"type":"content_block_start","index":1,"content_block":{
          "type":"web_search_tool_result","tool_use_id":"srvtoolu_s_1_9f","kind":"search",
          "content":[
            {"type":"web_search_result","title":"今日要闻","url":"https://news.example.com/a",
             "snippet":"摘要一","site_name":"示例新闻","site_icon":"https://news.example.com/favicon.ico",
             "page_age":"2026-12-08T02:00:00Z","encrypted_content":"xx"},
            {"type":"web_search_result","title":"第二条","url":"https://b.example.org/b",
             "snippet":null,"site_name":null,"site_icon":null,"page_age":null,
             "encrypted_content":"yy"}]}}
    """.trimIndent()

    @Test
    fun 搜索调用块_带出关键词与工具名() {
        val event = read(callJson) as MessageStreamEvent.ContentBlockStart
        val block = event.block as OutputBlock.Tool
        assertEquals(
            ToolBlock.Call(
                id = "srvtoolu_s_1_9f",
                name = TOOL_WEB_SEARCH,
                kind = "search",
                action = "search",
                queries = listOf("今天的新闻里有什么大事", "今日要闻"),
            ),
            block.block,
        )
    }

    @Test
    fun 搜索结果块_逐条解出标题地址片段与站点名() {
        val event = read(resultJson) as MessageStreamEvent.ContentBlockStart
        val block = event.block as OutputBlock.Tool
        val outcome = block.block as ToolBlock.SearchOutcome
        assertEquals("srvtoolu_s_1_9f", outcome.toolUseId)
        assertNull(outcome.error)
        assertEquals(2, outcome.hits.size)
        assertEquals(
            SearchHit(
                title = "今日要闻",
                url = "https://news.example.com/a",
                snippet = "摘要一",
                siteName = "示例新闻",
                siteIcon = "https://news.example.com/favicon.ico",
                pageAge = "2026-12-08T02:00:00Z",
            ),
            outcome.hits[0],
        )
        // 上游允许这些字段为 null（parseEvent.ts:107-110）；null 不等于「这条结果不存在」
        assertEquals("", outcome.hits[1].snippet)
        assertNull(outcome.hits[1].siteName)
    }

    @Test
    fun 搜索失败块_记下错误码且没有结果() {
        val event = read(
            """{"type":"content_block_start","index":0,"content_block":
               {"type":"web_search_tool_result","tool_use_id":"srvtoolu_s_1","kind":"search",
                "content":[{"type":"web_search_tool_result_error","error_code":"unavailable"}]}}""",
        ) as MessageStreamEvent.ContentBlockStart
        val outcome = (event.block as OutputBlock.Tool).block as ToolBlock.SearchOutcome
        assertEquals("unavailable", outcome.error)
        assertTrue(outcome.hits.isEmpty())
    }

    @Test
    fun 阅读链接结果块_成功时带出地址标题与签名_失败时只带错误码() {
        val ok = read(
            """{"type":"content_block_start","index":0,"content_block":
               {"type":"web_fetch_tool_result","tool_use_id":"srvtoolu_rl_1","kind":"read_link",
                "signature":"sig-1",
                "content":{"type":"web_fetch_result","url":"https://example.com/p",
                  "content":{"type":"document","media_type":"text/plain","data":"正文","title":"页面标题"},
                  "published_at":"2026-12-01T00:00:00Z"}}}""",
        ) as MessageStreamEvent.ContentBlockStart
        assertEquals(
            ToolBlock.ReadOutcome(
                toolUseId = "srvtoolu_rl_1",
                kind = "read_link",
                url = "https://example.com/p",
                title = "页面标题",
                publishedAt = "2026-12-01T00:00:00Z",
                signature = "sig-1",
            ),
            (ok.block as OutputBlock.Tool).block,
        )

        val failed = read(
            """{"type":"content_block_start","index":0,"content_block":
               {"type":"web_fetch_tool_result","tool_use_id":"srvtoolu_rl_2","kind":"read_link",
                "content":{"type":"web_fetch_tool_result_error","error_code":"url_not_accessible"}}}""",
        ) as MessageStreamEvent.ContentBlockStart
        assertEquals(
            ToolBlock.ReadOutcome("srvtoolu_rl_2", "read_link", error = "url_not_accessible"),
            (failed.block as OutputBlock.Tool).block,
        )
    }

    /**
     * 上游 types.ts:88-99：`title` 与 `published_at` 都允许为 null。
     * 只有 url 才能画出「浏览了 N 个页面 + 首个网址」那一行，所以不能因为缺标题/日期整块丢。
     */
    @Test
    fun 阅读链接结果缺标题与日期时仍认这条块() {
        val event = read(
            """{"type":"content_block_start","index":0,"content_block":
               {"type":"web_fetch_tool_result","tool_use_id":"srvtoolu_rl_3","kind":"deep_search",
                "content":{"type":"web_fetch_result","url":"https://nvidianews.nvidia.com/x",
                  "content":{"type":"document","media_type":"text/plain","data":"正文","title":null},
                  "published_at":null}}}""",
        ) as MessageStreamEvent.ContentBlockStart
        val outcome = (event.block as OutputBlock.Tool).block as ToolBlock.ReadOutcome
        assertEquals("https://nvidianews.nvidia.com/x", outcome.url)
        assertNull(outcome.title)
        assertNull(outcome.publishedAt)
    }

    /**
     * 上游只校验「消费这条事件所需的字段」，缺字段就不认这条块（parseEvent.ts:50-140）：
     * 认不出来的工具块宁可整块丢，也不要拼出一个半截的搜索记录。
     */
    @Test
    fun 工具块字段不全或工具名不认识时整块丢弃() {
        // 缺 id
        assertNull(
            read(
                """{"type":"content_block_start","index":0,"content_block":
                   {"type":"server_tool_use","name":"deepseek_web_search","kind":"search",
                    "input":{"action":"search","queries":["a"]}}}""",
            ),
        )
        // 工具名不在官方两个之内
        assertNull(
            read(
                """{"type":"content_block_start","index":0,"content_block":
                   {"type":"server_tool_use","id":"x","name":"my_search","kind":"search",
                    "input":{"action":"search","queries":["a"]}}}""",
            ),
        )
        // action=search 但 queries 不是字符串数组
        assertNull(
            read(
                """{"type":"content_block_start","index":0,"content_block":
                   {"type":"server_tool_use","id":"x","name":"deepseek_web_search","kind":"search",
                    "input":{"action":"search","queries":[1]}}}""",
            ),
        )
        // 搜索结果块缺 content 数组
        assertNull(
            read(
                """{"type":"content_block_start","index":0,"content_block":
                   {"type":"web_search_tool_result","tool_use_id":"x","kind":"search"}}""",
            ),
        )
    }
}
