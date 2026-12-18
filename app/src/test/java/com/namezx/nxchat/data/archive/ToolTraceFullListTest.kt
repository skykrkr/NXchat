package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.net.SearchHit
import com.namezx.nxchat.net.ToolBlock

/**
 * 测什么：抽屉要用的**完整**列表（[ToolRound.allHits] / [ToolRound.allPages]）。
 *
 * 为什么单独测这一层：抽屉列的是全量结果，而汇总里的 `hits` / `pages` 是给站点图标与行内预览的
 * **截断版**。两者混用不会崩，只会让抽屉少列几条——这种「少了几条」肉眼很难发现，
 * 所以这里把三条口径钉死：
 *  1. 多轮里每一轮都有自己的完整列表，条数与 `hitCount` 一致；
 *  2. 流式路径（`ToolTrace.summary()`）与历史反解路径（`searchSummaryOf(searchJson)`）拿到的东西一致；
 *  3. `hits` / `pages` 的截断语义不变（图标最多 4 条、页面预览最多 30 条），
 *     完整列表不能被同一个上限连带截掉。
 */
class ToolTraceFullListTest {

    private fun call(id: String, vararg queries: String) = ToolBlock.Call(
        id = id,
        name = "deepseek_web_search",
        kind = "search",
        action = "search",
        queries = queries.toList(),
    )

    private fun openCall(id: String, url: String) = ToolBlock.Call(
        id = id,
        name = "deepseek_web_search",
        kind = "search",
        action = "open_page",
        url = url,
    )

    private fun hit(title: String, url: String, site: String? = null, snippet: String = "摘要") =
        SearchHit(title = title, url = url, snippet = snippet, siteName = site)

    private fun opened(id: String, url: String, title: String) =
        ToolBlock.ReadOutcome(toolUseId = id, kind = "deep_search", url = url, title = title)

    @Test
    fun 多轮里每一轮都有自己的完整命中列表() {
        val trace = ToolTrace()
        // 第一轮 6 条（超过站点图标的 4 条上限），第二轮 2 条
        trace.accept(call("s1", "第一轮"), index = 1)
        trace.accept(
            ToolBlock.SearchOutcome(
                "s1", "search",
                hits = (1..6).map { hit("第一篇-$it", "https://a.example.com/$it") },
            ),
            index = 1,
        )
        trace.accept(call("s2", "第二轮"), index = 5)
        trace.accept(
            ToolBlock.SearchOutcome(
                "s2", "search",
                hits = listOf(hit("第二篇-1", "https://b.example.com/1"), hit("第二篇-2", "https://b.example.com/2")),
            ),
            index = 5,
        )

        val rounds = trace.summary()!!.rounds
        assertEquals(2, rounds.size)
        // 完整列表：一条都不少
        assertEquals(listOf(6, 2), rounds.map { it.allHits.size })
        assertEquals(listOf(6, 2), rounds.map { it.hitCount })
        // 站点图标那一份仍是截断的 4 条，且正好是完整列表的前 4 条
        assertEquals(4, rounds[0].hits.size)
        assertEquals(rounds[0].allHits.take(4), rounds[0].hits)
        // 两轮的词与地址各归各的，不许串轮
        assertEquals("第一轮", rounds[0].queries.single())
        assertEquals("https://a.example.com/1", rounds[0].allHits.first().url)
        assertEquals("https://b.example.com/2", rounds[1].allHits.last().url)
    }

    @Test
    fun 命中带摘要_空摘要记为没有() {
        val trace = ToolTrace()
        trace.accept(call("s1", "摘要"), index = 1)
        trace.accept(
            ToolBlock.SearchOutcome(
                "s1", "search",
                hits = listOf(
                    hit("有摘要", "https://a.example.com/1", snippet = "第一行内容\n第二行内容"),
                    hit("空摘要", "https://a.example.com/2", snippet = ""),
                ),
            ),
            index = 1,
        )

        val hits = trace.summary()!!.rounds.single().allHits
        assertEquals("第一行内容\n第二行内容", hits[0].snippet)
        // 空摘要不留空串：界面靠 null 判断「这一项没有摘要行」
        assertNull(hits[1].snippet)
    }

    @Test
    fun 页面超过行内预览上限时抽屉仍然拿全量() {
        val trace = ToolTrace()
        trace.accept(call("s1", "很多页面"), index = 1)
        trace.accept(ToolBlock.SearchOutcome("s1", "search", hits = listOf(hit("A", "https://a.example.com/1"))), index = 1)
        // 31 个页面：比行内预览的 30 条上限多一个
        for (n in 1..31) {
            trace.accept(openCall("op$n", "https://p.example.com/$n"), index = 3)
            trace.accept(opened("op$n", "https://p.example.com/$n", "页面 $n"), index = 3)
        }

        val round = trace.summary()!!.rounds.single()
        assertEquals(31, round.pageCount)
        assertEquals(30, round.pages.size)
        assertEquals(31, round.allPages.size)
        // 完整列表的顺序与到达顺序一致，且预览是它的前缀
        assertEquals("页面 1", round.allPages.first().title)
        assertEquals("页面 31", round.allPages.last().title)
        assertEquals(round.allPages.take(30), round.pages)
    }

    /** 最要紧的一条：历史消息反解出来的完整列表必须与流式期算出来的**一模一样**。 */
    @Test
    fun 历史反解与流式路径的完整列表一致() {
        val trace = ToolTrace()
        trace.accept(call("s1", "第一轮"), index = 1)
        trace.accept(
            ToolBlock.SearchOutcome(
                "s1", "search",
                hits = (1..5).map { hit("甲-$it", "https://a.example.com/$it", site = "甲站", snippet = "甲摘要 $it") },
            ),
            index = 1,
        )
        trace.accept(openCall("op1", "https://a.example.com/1"), index = 3)
        trace.accept(opened("op1", "https://a.example.com/1", "甲第一页"), index = 3)

        trace.accept(call("s2", "第二轮"), index = 5)
        trace.accept(
            ToolBlock.SearchOutcome(
                "s2", "search",
                hits = (1..3).map { hit("乙-$it", "https://b.example.com/$it", snippet = "乙摘要 $it") },
            ),
            index = 5,
        )

        val live = trace.summary()!!.rounds
        val stored = searchSummaryOf(trace.searchJson()!!)!!.rounds
        assertEquals(live.size, stored.size)
        live.forEachIndexed { at, round ->
            // 条数、内容（标题 / 地址 / 摘要 / 站点名）、顺序，全部逐项相等
            assertEquals("第 $at 轮的命中条数", round.allHits, stored[at].allHits)
            assertEquals("第 $at 轮的页面", round.allPages, stored[at].allPages)
            assertEquals(round.hitCount, stored[at].hitCount)
            assertEquals(round.pageCount, stored[at].pageCount)
        }
        // 抽查一条：摘要与站点名确实穿过了落库/读回
        assertEquals("甲摘要 1", stored[0].allHits.first().snippet)
        assertEquals("甲站", stored[0].allHits.first().siteName)
        assertEquals("甲第一页", stored[0].allPages.single().title)
        assertTrue(stored[0].allHits.size > stored[0].hits.size)
    }
}
