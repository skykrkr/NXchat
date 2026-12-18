package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.net.SearchHit
import com.namezx.nxchat.net.ToolBlock
import com.namezx.nxchat.ui.chat.browseRowText
import com.namezx.nxchat.ui.chat.searchRowText
import com.namezx.nxchat.ui.chat.toolRounds

/**
 * 测什么：**流到一半被停止**时，工具片段的收尾定稿（data/archive/ToolTrace.kt 的 [ToolTrace.finalizeForStore]）。
 *
 * 为什么值得单独测：WIP 是「调用已到、结果还没来」的中间态。用户点停止 / 切会话后，
 * 那条协程再也不会收事件，结果块永远不会到——若把 WIP 原样写进库，重新打开会话那一行
 * 就永远停在「搜索 …」「正在浏览网页」，而且没有任何后续机会改回来。
 * 这类残留只在「中途停止」时出现，正常跑完的流程测不到，所以必须在这里单独造一个中断场景。
 *
 * 断言分两层，对应两处必须成立的事实：
 *  1. 落库数据（searchJson，就是库里 searchJson 列存的字符串）里没有 WIP；
 *  2. 重开时读库的路（searchSummaryOf → toolRounds → 行文案）画出来的不是「正在…」。
 * 第二层用的是界面层真实的行文案函数，不是复述一遍字符串——文案改了这里才跟得住。
 */
class WipFinalizeTest {

    private fun searchCall(id: String, vararg queries: String) = ToolBlock.Call(
        id = id,
        name = "deepseek_web_search",
        kind = "search",
        action = "search",
        queries = queries.toList(),
    )

    private fun hit(title: String, url: String) =
        SearchHit(title = title, url = url, snippet = "摘要")

    private fun openCall(id: String, url: String?) = ToolBlock.Call(
        id = id,
        name = "deepseek_web_search",
        kind = "search",
        action = "open_page",
        url = url,
    )

    private fun readLinkCall(id: String, url: String) = ToolBlock.Call(
        id = id,
        name = "deepseek_read_url",
        kind = "read_link",
        action = "read_link",
        url = url,
    )

    /** 重开会话那一屏会画出的所有联网行文案（历史消息走的就是 searchSummaryOf → toolRounds）。 */
    /**
     * 一轮里可能同时有搜索行和浏览行（先搜、再打开页面），两行都要算进来；
     * 只取其中一行会把「浏览了 N 个页面」漏掉，断言就会误判。
     */
    private fun restoredRowTexts(storeJson: String?): List<String> = buildList {
        toolRounds(searchSummaryOf(storeJson)).forEach { round ->
            if (round.showSearchRow) add(searchRowText(round))
            if (round.showBrowseRow) add(browseRowText(round))
        }
    }

    // ---------- 搜索：流到一半停止 ----------

    /** 点了停止时搜索还在等结果：不能留「正在搜索」，也不能落成「没搜到」。 */
    @Test
    fun 搜索中断后落库是失败态而不是正在搜索() {
        val trace = ToolTrace()
        trace.accept(searchCall("s1", "今天的新闻"), index = 1)

        // 中断前的内存摘要是「正在搜索」（这就是界面那一行的来源）
        assertTrue(trace.summary()!!.searching)

        val stored = trace.finalizeForStore()!!

        // ① 落库数据里没有 WIP
        assertFalse("落库 JSON 里还有 WIP：$stored", stored.contains("WIP"))
        val fragment = decodeStoredFragments(stored).single() as ToolSearchFragment
        assertEquals("FAILED", fragment.status)
        // 关键词不能丢：重开后仍要看得出来搜过什么
        assertEquals(listOf("今天的新闻"), fragment.queries)

        // ② 重开（读库）不是「正在…」，也不是「没有找到合适的内容」
        val restored = searchSummaryOf(stored)!!
        assertFalse(restored.searching)
        assertTrue(restored.failed)
        val texts = restoredRowTexts(stored)
        assertEquals(listOf("联网搜索暂不可用"), texts)
        assertTrue(texts.none { it.startsWith("正在") || it.startsWith("搜索 ") })
    }

    /** 前一轮已经搜到结果、后一轮还没回来就停止：前一轮保持成功，后一轮定稿，一行都不许停在「正在」。 */
    @Test
    fun 前一轮成功后再中断_只有未完成那轮定稿() {
        val trace = ToolTrace()
        trace.accept(searchCall("s1", "第一轮"), index = 1)
        trace.accept(
            ToolBlock.SearchOutcome("s1", "search", hits = listOf(hit("今日要闻", "https://news.example.com/a"))),
            index = 1,
        )
        trace.accept(searchCall("s2", "第二轮"), index = 3)

        val stored = trace.finalizeForStore()!!

        val rounds = searchSummaryOf(stored)!!.rounds
        assertEquals(2, rounds.size)
        assertEquals("找到 1 个网页", searchRowText(rounds[0]))
        assertEquals("联网搜索暂不可用", searchRowText(rounds[1]))
        assertFalse(rounds[0].failed)
        assertFalse(rounds[0].searching)
        assertFalse(rounds[1].searching)
        assertFalse("落库 JSON 里还有 WIP：$stored", stored.contains("WIP"))
    }

    /** 已经收到结果的搜索片段本来就是终态，定稿不许改它（不能把成功改成失败）。 */
    @Test
    fun 已完成的搜索不受定稿影响() {
        val trace = ToolTrace()
        trace.accept(searchCall("s1", "英伟达财报"))
        trace.accept(
            ToolBlock.SearchOutcome("s1", "search", hits = listOf(hit("英伟达发布财报", "https://nvidianews.nvidia.com/1"))),
        )

        val before = trace.searchJson()
        assertEquals(0, trace.finalizePending())
        assertEquals(before, trace.finalizeForStore())
        assertEquals("找到 1 个网页", restoredRowTexts(before).single())
    }

    // ---------- 浏览：流到一半停止 ----------

    /**
     * 打开页面停在 WIP：调用里已经带了地址，这一页算浏览成功（「浏览了 1 个页面」），
     * 不能因为标题还没回来就把整页丢掉、也不能停在「正在浏览网页」。
     */
    @Test
    fun 浏览中断但有地址时按完成一页定稿() {
        val trace = ToolTrace()
        trace.accept(searchCall("s1", "英伟达财报"), index = 1)
        trace.accept(
            ToolBlock.SearchOutcome("s1", "search", hits = listOf(hit("A", "https://a.example.com/1"))),
            index = 1,
        )
        trace.accept(openCall("op1", "https://nvidianews.nvidia.com/1"), index = 5)

        // 中断前：这一轮是「正在浏览」
        assertTrue(trace.summary()!!.rounds.single().browsing)

        val stored = trace.finalizeForStore()!!

        assertFalse("落库 JSON 里还有 WIP：$stored", stored.contains("WIP"))
        val round = searchSummaryOf(stored)!!.rounds.single()
        assertFalse(round.browsing)
        assertFalse(round.browseFailed)
        assertEquals(1, round.pageCount)
        assertEquals("nvidianews.nvidia.com", round.pages.single().title) // 标题没回来时用域名兜底
        assertEquals("浏览了 1 个页面", browseRowText(round))
    }

    /** 连地址都没有（调用块不完整就断了）：不允许留中间态，明确标成浏览失败。 */
    @Test
    fun 浏览中断且没有地址时标失败() {
        val trace = ToolTrace()
        trace.accept(openCall("op1", null), index = 3)

        val stored = trace.finalizeForStore()!!

        assertFalse("落库 JSON 里还有 WIP：$stored", stored.contains("WIP"))
        val round = searchSummaryOf(stored)!!.rounds.single()
        assertTrue(round.browseFailed)
        assertFalse(round.browsing)
        assertEquals(0, round.pageCount)
        assertEquals("浏览页面失败", browseRowText(round))
    }

    /** 读链接停在 WIP（页面地址要等结果块才回来，中断时拿不到）：定稿成浏览失败。 */
    @Test
    fun 读链接中断后标失败而不是正在浏览() {
        val trace = ToolTrace()
        trace.accept(readLinkCall("rl1", "https://example.com/p"), index = 0)
        assertTrue(trace.summary()!!.rounds.single().browsing)

        val stored = trace.finalizeForStore()!!

        assertFalse("落库 JSON 里还有 WIP：$stored", stored.contains("WIP"))
        val restored = searchSummaryOf(stored)!!
        assertFalse(restored.browsing)
        assertTrue(restored.rounds.single().browseFailed)
        assertEquals("浏览页面失败", restoredRowTexts(stored).single())
    }

    /** 页内查找停在 WIP：同样不许留中间态。 */
    @Test
    fun 页内查找中断后定稿成失败() {
        val trace = ToolTrace()
        trace.accept(
            ToolBlock.Call(id = "f1", name = "deepseek_web_search", kind = "search", action = "find_in_page", pattern = "营收"),
            index = 2,
        )

        val stored = trace.finalizeForStore()!!

        assertFalse("落库 JSON 里还有 WIP：$stored", stored.contains("WIP"))
        val fragment = decodeStoredFragments(stored).single() as ToolFindFragment
        assertEquals("FAILED", fragment.status)
        assertEquals("营收", fragment.pattern)
    }

    // ---------- 综合 ----------

    /** 搜索 + 浏览同时中断：两种残留一起定稿，重开后没有任何一行是「正在…」。 */
    @Test
    fun 搜索与浏览同时中断时都能定稿() {
        val trace = ToolTrace()
        // 第一轮：搜索还在等结果，页面已经有地址
        trace.accept(searchCall("s1", "英伟达财报"), index = 1)
        trace.accept(openCall("op1", "https://nvidianews.nvidia.com/1"), index = 3)
        // 第二轮：搜到了结果，接着的读链接还没回来
        trace.accept(searchCall("s2", "营收"), index = 5)
        trace.accept(
            ToolBlock.SearchOutcome("s2", "search", hits = listOf(hit("财报原文", "https://nvidianews.nvidia.com/2"))),
            index = 5,
        )
        trace.accept(readLinkCall("rl1", "https://example.com/p"), index = 7)

        // 三处 WIP：第一轮搜索、第一轮页面、第二轮读链接
        assertEquals(3, trace.finalizePending())

        val stored = trace.searchJson()!!
        assertFalse("落库 JSON 里还有 WIP：$stored", stored.contains("WIP"))

        val texts = restoredRowTexts(stored)
        assertTrue("还有「正在」残留：$texts", texts.none { it.startsWith("正在") || it.startsWith("搜索 ") })
        assertTrue(texts.contains("浏览了 1 个页面"))
        assertTrue(texts.contains("浏览页面失败"))

        // 定稿是幂等的：再调一次什么都不改（收尾路径可能重入）
        assertEquals(0, trace.finalizePending())
        assertEquals(stored, trace.searchJson())
    }
}
