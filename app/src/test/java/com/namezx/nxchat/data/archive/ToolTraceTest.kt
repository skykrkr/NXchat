package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.net.SearchHit
import com.namezx.nxchat.net.ToolBlock

/**
 * 测什么：把服务端工具块折成归档片段 / 界面摘要这一层（data/archive/ToolTrace.kt）。
 *
 * 为什么值得单独测：
 *  - 这一段决定「搜了什么词、命中几条、能不能在界面和导出里看到」，写错不会崩，只会静默丢内容；
 *  - 结果块与调用块是靠 tool_use_id 关联的，顺序错了或 id 对不上，界面上就只剩一条没有关键词的记录；
 *  - searchJson 是导出与重新打开会话的唯一来源，必须能原样往返（上游 toArchive.ts:47-117）。
 *
 * 输入用上游报文里的真实字段形状（types.ts:37-114），不经过网络，因此结果确定。
 */
class ToolTraceTest {

    private fun call(id: String = "srvtoolu_s_1", vararg queries: String) = ToolBlock.Call(
        id = id,
        name = "deepseek_web_search",
        kind = "search",
        action = "search",
        queries = queries.toList(),
    )

    private fun hit(title: String, url: String, site: String? = null) =
        SearchHit(title = title, url = url, snippet = "摘要", siteName = site)

    /** 读链接的调用块：官方工具名 deepseek_read_url、kind/action 都是 read_link。 */
    private fun readLinkCall(id: String, url: String) =
        ToolBlock.Call(id = id, name = "deepseek_read_url", kind = "read_link", action = "read_link", url = url)

    @Test
    fun 调用加结果折成一条搜索片段并算出摘要() {
        val trace = ToolTrace()
        trace.accept(call("id1", "今天的新闻里有什么大事"))
        trace.accept(
            ToolBlock.SearchOutcome(
                toolUseId = "id1",
                kind = "search",
                hits = listOf(
                    hit("今日要闻", "https://news.example.com/a", "示例新闻"),
                    hit("财经早报", "https://b.example.org/b"),
                    hit("重复项", "https://news.example.com/a"),
                ),
            ),
        )

        val summary = trace.summary()!!
        assertEquals(listOf("今天的新闻里有什么大事"), summary.queries)
        // 同一 URL 只算一条：多轮搜索常命中同一批网页
        assertEquals(2, summary.hitCount)
        assertEquals("今日要闻", summary.hits[0].title)
        assertEquals("示例新闻", summary.hits[0].siteName)
        assertTrue(!summary.searching)
        assertTrue(!summary.failed)
        assertTrue(!summary.empty)
    }

    @Test
    fun 只有调用还没有结果时算正在搜索() {
        val trace = ToolTrace()
        trace.accept(call("id1", "今天的新闻"))
        val summary = trace.summary()!!
        assertTrue(summary.searching)
        assertEquals(0, summary.hitCount)
        // 正在搜索不能被当成「没搜到」
        assertTrue(!summary.empty)
    }

    @Test
    fun 结果块报错时标记失败而不是没结果() {
        val trace = ToolTrace()
        trace.accept(call("id1", "今天的新闻"))
        trace.accept(ToolBlock.SearchOutcome("id1", "search", error = "unavailable"))
        val summary = trace.summary()!!
        assertTrue(summary.failed)
        assertEquals(0, summary.hitCount)
    }

    @Test
    fun 孤立结果块也要留一条记录_不许静默消失() {
        val trace = ToolTrace()
        // 没有对应的 server_tool_use：官方导出会丢，本应用要求界面上仍能看见这次搜索
        trace.accept(ToolBlock.SearchOutcome("id9", "search", hits = listOf(hit("某条", "https://x.example.com/1"))))
        val summary = trace.summary()!!
        assertEquals(1, summary.hitCount)
        assertTrue(summary.queries.isEmpty())
    }

    @Test
    fun 阅读链接结果记成读过的网页() {
        val trace = ToolTrace()
        trace.accept(
            ToolBlock.Call(
                id = "rl1", name = "deepseek_read_url", kind = "read_link",
                action = "read_link", url = "https://example.com/p",
            ),
        )
        trace.accept(
            ToolBlock.ReadOutcome(
                toolUseId = "rl1", kind = "read_link",
                url = "https://example.com/p", title = "页面标题", signature = "sig",
            ),
        )
        val summary = trace.summary()!!
        assertEquals(1, summary.readCount)
        assertEquals("页面标题", summary.reads[0].title)
    }

    /** 落库 → 读回：searchJson 必须能原样解回同样的片段，否则重新打开会话就看不到搜索块。 */
    @Test
    fun searchJson往返后摘要不变() {
        val trace = ToolTrace()
        trace.accept(call("id1", "今天的新闻里有什么大事"))
        trace.accept(
            ToolBlock.SearchOutcome("id1", "search", hits = listOf(hit("今日要闻", "https://news.example.com/a", "示例新闻"))),
        )
        val json = trace.searchJson()!!

        val fragments = decodeStoredFragments(json)
        assertEquals(1, fragments.size)
        val fragment = fragments[0] as ToolSearchFragment
        assertEquals(listOf("今天的新闻里有什么大事"), fragment.queries)
        assertEquals("FINISHED", fragment.status)
        assertEquals("今日要闻", fragment.results[0].title)
        assertEquals("https://news.example.com/a", fragment.results[0].url)

        val summary = searchSummaryOf(json)!!
        assertEquals(1, summary.hitCount)
        assertEquals(listOf("今天的新闻里有什么大事"), summary.queries)
    }

    @Test
    fun 没有任何工具块时summary与searchJson都为空() {
        val trace = ToolTrace()
        assertNull(trace.searchJson())
        assertNull(trace.summary())
    }

    /**
     * 多轮搜索**不合并**：网页端一次回答里每一轮搜索各占一行。
     * 汇总口径（hitCount/queries/hits）保持原来的全局去重，逐轮口径在 rounds 上。
     */
    @Test
    fun 两次搜索分成两轮而不是并成一行() {
        val trace = ToolTrace()
        trace.accept(call("id1", "第一轮"), index = 1)
        trace.accept(
            ToolBlock.SearchOutcome("id1", "search", hits = listOf(hit("A", "https://a.example.com/1"))),
            index = 1,
        )
        trace.accept(call("id2", "第二轮"), index = 3)
        trace.accept(
            ToolBlock.SearchOutcome(
                "id2", "search",
                hits = listOf(hit("A 又命中", "https://a.example.com/1"), hit("B", "https://b.example.com/2")),
            ),
            index = 3,
        )

        val summary = trace.summary()!!
        assertEquals(2, summary.rounds.size)
        // 逐轮各算各的条数
        assertEquals(1, summary.rounds[0].hitCount)
        assertEquals(2, summary.rounds[1].hitCount)
        assertEquals(listOf("第一轮"), summary.rounds[0].queries)
        assertEquals(listOf("第二轮"), summary.rounds[1].queries)
        // 全局汇总不变：同一个 URL 整条消息只算一次
        assertEquals(2, summary.hitCount)
        // 块号留着给界面交错排序
        assertEquals(1, summary.rounds[0].searchBlock)
        assertEquals(3, summary.rounds[1].searchBlock)
    }

    /** 浏览器打开过的页面挂在当前这一轮上：一轮 = 一次搜索 + 它之后读的页面。 */
    @Test
    fun 浏览页面挂到当前这一轮() {
        val trace = ToolTrace()
        trace.accept(call("id1", "英伟达财报"), index = 1)
        trace.accept(ToolBlock.SearchOutcome("id1", "search", hits = listOf(hit("A", "https://a.example.com/1"))), index = 1)
        trace.accept(
            ToolBlock.Call(
                id = "op1", name = "deepseek_web_search", kind = "search",
                action = "open_page", url = "https://nvidianews.nvidia.com/1",
            ),
            index = 5,
        )
        trace.accept(
            ToolBlock.ReadOutcome(
                toolUseId = "op1", kind = "deep_search",
                url = "https://nvidianews.nvidia.com/1", title = "英伟达发布财报",
            ),
            index = 5,
        )
        trace.accept(
            ToolBlock.Call(
                id = "op2", name = "deepseek_web_search", kind = "search",
                action = "open_page", url = "https://example.com/2",
            ),
            index = 7,
        )
        trace.accept(
            ToolBlock.ReadOutcome(
                toolUseId = "op2", kind = "deep_search",
                url = "https://example.com/2", title = "第二篇",
            ),
            index = 7,
        )

        val round = trace.summary()!!.rounds.single()
        assertEquals(2, round.pageCount)
        assertEquals(listOf("英伟达发布财报", "第二篇"), round.pages.map { it.title })
        // 浏览块的位置取本轮第一个打开块
        assertEquals(5, round.browseBlock)
        assertTrue(round.showSearchRow)
        assertTrue(round.showBrowseRow)
    }

    /** 只有打开页面、没有搜索（用户给的链接被直接阅读）时也要能画一行，不能整块消失。 */
    @Test
    fun 只有浏览时也出一行() {
        val trace = ToolTrace()
        trace.accept(
            ToolBlock.Call(
                id = "rl1", name = "deepseek_read_url", kind = "read_link",
                action = "read_link", url = "https://example.com/p",
            ),
            index = 0,
        )
        trace.accept(
            ToolBlock.ReadOutcome(
                toolUseId = "rl1", kind = "read_link",
                url = "https://example.com/p", title = "页面标题", signature = "sig",
            ),
            index = 0,
        )

        val summary = trace.summary()!!
        val round = summary.rounds.single()
        assertTrue(!round.showSearchRow)
        assertTrue(round.showBrowseRow)
        assertEquals(1, round.pageCount)
    }

    /**
     * 读链接失败：片段要带 FAILED 状态，这一轮要算「浏览失败」——
     * 否则界面上这次阅读什么都没有（上游正是在这里整条丢掉，所以界面看不到失败）。
     */
    @Test
    fun 阅读链接失败也留一条片段并标失败() {
        val trace = ToolTrace()
        trace.accept(readLinkCall("rl1", "https://example.com/p"), index = 0)
        trace.accept(ToolBlock.ReadOutcome("rl1", "read_link", error = "url_not_accessible"), index = 0)

        val fragment = decodeStoredFragments(trace.searchJson()!!).single() as ReadLinkFragment
        assertEquals("FAILED", fragment.status)
        assertTrue(fragment.results.isEmpty())

        val round = trace.summary()!!.rounds.single()
        assertTrue(round.browseFailed)
        assertTrue(round.showBrowseRow)
        assertTrue(!round.browsing)
        assertEquals(0, round.pageCount)
    }

    /** 失败状态要能穿过落库/读回（历史消息重开、导出再导入都会走这条路）。 */
    @Test
    fun 阅读链接失败状态落库后读回仍然是失败() {
        val trace = ToolTrace()
        trace.accept(readLinkCall("rl1", "https://example.com/p"), index = 0)
        trace.accept(ToolBlock.ReadOutcome("rl1", "read_link", error = "url_not_accessible"), index = 0)

        val restored = searchSummaryOf(trace.searchJson())!!
        assertTrue(restored.rounds.single().browseFailed)
        assertTrue(restored.rounds.single().showBrowseRow)
    }

    /** 调用已到、结果还没到：这一轮算「正在浏览」，界面才有中间态可画。 */
    @Test
    fun 阅读链接还没有结果时算正在浏览() {
        val trace = ToolTrace()
        trace.accept(readLinkCall("rl1", "https://example.com/p"), index = 0)

        val fragment = decodeStoredFragments(trace.searchJson()!!).single() as ReadLinkFragment
        assertEquals("WIP", fragment.status)

        val round = trace.summary()!!.rounds.single()
        assertTrue(round.browsing)
        assertTrue(round.showBrowseRow)
        assertEquals(0, round.pageCount)
    }

    /** 同一个片段从 WIP 换成结果：正在浏览 → 浏览了 1 个页面，轮数不变（就地切换，不多一行）。 */
    @Test
    fun 结果到达后正在浏览无缝变成已浏览() {
        val trace = ToolTrace()
        trace.accept(readLinkCall("rl1", "https://example.com/p"), index = 0)
        assertTrue(trace.summary()!!.rounds.single().browsing)

        trace.accept(
            ToolBlock.ReadOutcome(
                toolUseId = "rl1", kind = "read_link",
                url = "https://example.com/p", title = "页面标题", signature = "sig",
            ),
            index = 0,
        )
        val round = trace.summary()!!.rounds.single()
        assertTrue(!round.browsing)
        assertTrue(!round.browseFailed)
        assertEquals(1, round.pageCount)
        assertEquals("页面标题", round.pages.single().title)
    }

    /** 孤立的结果块（没有调用）报错时也留一条：界面不许「点了没反应」。 */
    @Test
    fun 孤立失败结果块也留一条记录() {
        val trace = ToolTrace()
        trace.accept(ToolBlock.ReadOutcome("rl9", "read_link", error = "url_not_accessible"), index = 0)

        val fragment = decodeStoredFragments(trace.searchJson()!!).single() as ReadLinkFragment
        assertEquals("FAILED", fragment.status)
        assertTrue(trace.summary()!!.rounds.single().browseFailed)
    }

    /**
     * 旧归档包/旧库里的 READ_LINK 没有 status 字段（上游只写成功结果，从不写状态）：
     * 必须读成 FINISHED，不能因为缺字段整条作废或判成失败。
     */
    @Test
    fun 旧归档包的READ_LINK缺status时读成成功() {
        val legacy = """
            [{"type":"READ_LINK","results":[{"signature":"sig","url":"https://example.com/p","title":"旧页面"}]}]
        """.trimIndent()
        val fragment = decodeStoredFragments(legacy).single() as ReadLinkFragment
        assertEquals("FINISHED", fragment.status)
        assertEquals("旧页面", fragment.results.single().title)

        val round = searchSummaryOf(legacy)!!.rounds.single()
        assertTrue(!round.browsing)
        assertTrue(!round.browseFailed)
        assertEquals(1, round.pageCount)
        assertTrue(round.showBrowseRow)
    }

    /** 落库再读回（历史消息）：轮次结构与块号一起恢复，重开后行序的依据与流式期一致。 */
    @Test
    fun 从searchJson恢复逐轮结构时块号一起带回() {
        val trace = ToolTrace()
        trace.accept(call("id1", "第一轮"), index = 1)
        trace.accept(ToolBlock.SearchOutcome("id1", "search", hits = listOf(hit("A", "https://a.example.com/1"))), index = 1)
        trace.accept(call("id2", "第二轮"), index = 3)
        trace.accept(ToolBlock.SearchOutcome("id2", "search", hits = listOf(hit("B", "https://b.example.com/2"))), index = 3)

        val restored = searchSummaryOf(trace.searchJson())!!
        assertEquals(2, restored.rounds.size)
        assertEquals(1, restored.rounds[0].searchBlock)
        assertEquals(3, restored.rounds[1].searchBlock)
        assertEquals(1, restored.rounds[1].hitCount)
    }

    /** 站点名缺失时用域名兜底：界面那一行不能只剩一个光秃秃的标题。 */
    @Test
    fun 域名兜底去掉协议与www前缀() {
        assertEquals("news.example.com", domainOf("https://www.news.example.com/a/b?c=1"))
        assertEquals("b.example.org", domainOf("http://b.example.org/x"))
        assertEquals("not-a-url", domainOf("not-a-url"))
    }
}
