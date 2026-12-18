package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.archive.ToolHit
import com.namezx.nxchat.data.archive.ToolRead
import com.namezx.nxchat.data.archive.ToolRound
import com.namezx.nxchat.data.archive.ToolSummary

/**
 * 测什么：正文角标序号 → 具体来源 的映射。
 *
 * 为什么值得单独测：这套映射是**一条链**（服务端结果顺序 → 逐轮记录 allHits → 消息级来源表 →
 * 正文里的上标数字 → 抽屉里的列表行号），中间任何一步少去重一次、多收一类数据，
 * 都会让角标指向别的网页。**映射错位比没做更糟**：用户点「3」看到的是第 4 条来源，
 * 而且界面上完全看不出错——所以这里把顺序、去重、编号、越界四条都钉死。
 *
 * 编号口径：「引用 N」的 N 是**整条消息**的序号，
 * 它自己也是在前端把这条消息的搜索结果汇总成一张表再编号的（官方埋点里那份
 * 「地址列表 + 序号列表」成对上报的就是这张表），去重范围由服务端配置控制。
 */
class CitationSourcesTest {

    private fun hit(url: String, title: String = "标题 $url", snippet: String? = "摘要是两行\n第二行") =
        ToolHit(title = title, url = url, siteName = "站点 $url", snippet = snippet)

    private fun round(vararg hits: ToolHit, pages: List<ToolRead> = emptyList()) = ToolRound(
        hasSearch = true,
        hitCount = hits.size,
        hits = hits.take(4).toList(),
        allHits = hits.toList(),
        pageCount = pages.size,
        allPages = pages,
    )

    @Test
    fun `单轮命中按服务端顺序编号`() {
        val sources = citationSourcesOf(listOf(round(hit("https://a.test/1"), hit("https://b.test/2"))))

        assertEquals(listOf(1, 2), sources.map { it.index })
        assertEquals(listOf("https://a.test/1", "https://b.test/2"), sources.map { it.url })
        assertEquals(listOf("标题 https://a.test/1", "标题 https://b.test/2"), sources.map { it.title })
    }

    /** 多轮搜索：第二轮的序号接着第一轮往下数，不从 1 重来。 */
    @Test
    fun `多轮搜索的序号跨轮累计`() {
        val sources = citationSourcesOf(
            listOf(
                round(hit("https://a.test/1"), hit("https://b.test/2")),
                round(hit("https://c.test/3")),
                round(hit("https://d.test/4")),
            ),
        )

        assertEquals(listOf(1, 2, 3, 4), sources.map { it.index })
        assertEquals("https://c.test/3", sources[2].url)
        assertEquals("https://d.test/4", sources[3].url)
    }

    /** 同一个网页被两轮都命中：只占一个号，后面每条来源的号都要跟着前移。 */
    @Test
    fun `同一网址跨轮去重只占一个号`() {
        val sources = citationSourcesOf(
            listOf(
                round(hit("https://a.test/1"), hit("https://b.test/2")),
                round(hit("https://b.test/2"), hit("https://c.test/3")),
            ),
        )

        assertEquals(listOf("https://a.test/1", "https://b.test/2", "https://c.test/3"), sources.map { it.url })
        assertEquals(listOf(1, 2, 3), sources.map { it.index })
    }

    /** 打开 / 阅读过的页面不进来源表：它们没有角标，混进来会把号整体顶偏。 */
    @Test
    fun `浏览过的页面不占引用号`() {
        val sources = citationSourcesOf(
            listOf(
                round(
                    hit("https://a.test/1"),
                    pages = listOf(ToolRead("https://page.test/x", "某个页面")),
                ),
            ),
        )

        assertEquals(listOf("https://a.test/1"), sources.map { it.url })
    }

    /** 没搜过（或历史消息里没有工具记录）：空表——界面据此不画角标、也不出「引用 N」。 */
    @Test
    fun `没有来源时是空表`() {
        assertTrue(citationSourcesOf(rounds = emptyList()).isEmpty())
        assertTrue(citationSourcesOf(summary = null).isEmpty())
        assertTrue(citationSourcesOf(listOf(ToolRound())).isEmpty())
        // 只读了页面、一次都没搜：同样没有引用来源
        assertTrue(citationSourcesOf(listOf(round(pages = listOf(ToolRead("https://p.test/1", "页"))))).isEmpty())
    }

    /** 空地址的命中不占号：点不开的来源不该挤掉别的号。 */
    @Test
    fun `空地址的命中不占号`() {
        val sources = citationSourcesOf(listOf(round(hit(""), hit("https://a.test/1"))))

        assertEquals(listOf("https://a.test/1"), sources.map { it.url })
        assertEquals(1, sources.single().index)
    }

    /** 摘要原样留着（抽屉自己只取第一行）；空白摘要存成 null，抽屉据此不画那一行。 */
    @Test
    fun `摘要与站点名原样带下去`() {
        val sources = citationSourcesOf(listOf(round(hit("https://a.test/1"), hit("https://b.test/2", snippet = "  "))))

        assertEquals("摘要是两行\n第二行", sources[0].snippet)
        assertEquals("站点 https://a.test/1", sources[0].siteName)
        assertNull(sources[1].snippet)
    }

    /** 按序号取来源：正常取到；0、越界、空表一律 null（渲染层据此整段不画）。 */
    @Test
    fun `按序号取来源`() {
        val sources = citationSourcesOf(listOf(round(hit("https://a.test/1"), hit("https://b.test/2"))))

        assertEquals("https://a.test/1", citationSourceAt(sources, 1)?.url)
        assertEquals("https://b.test/2", citationSourceAt(sources, 2)?.url)
        assertNull(citationSourceAt(sources, 0))
        assertNull(citationSourceAt(sources, 3))
        assertNull(citationSourceAt(sources, -1))
        assertNull(citationSourceAt(emptyList(), 1))
    }

    /** 抽屉列表与来源表一一对应：行号就是角标号，摘要只取第一行。 */
    @Test
    fun `抽屉条目与来源表一一对应`() {
        val sources = citationSourcesOf(listOf(round(hit("https://a.test/1"), hit("https://b.test/2", title = ""))))

        val entries = citationSheetEntries(sources)

        assertEquals(2, entries.size)
        // 行号（itemsIndexed 的 index + 1）就是角标号：第 2 行对应 sources[1]
        assertEquals(sources.map { it.url }, entries.map { it.url })
        assertEquals("标题 https://a.test/1", entries[0].title)
        // 标题为空时兜域名，与搜索抽屉同一条规则
        assertEquals("b.test", entries[1].title)
        assertEquals("摘要是两行", entries[0].summary)
    }

    /** 汇总降级路径（只有 ToolSummary、没有逐轮数据）也要有来源表。 */
    @Test
    fun `汇总降级路径也能得到来源表`() {
        val summary = ToolSummary(
            queries = listOf("问题"),
            hitCount = 1,
            hits = listOf(hit("https://a.test/1")),
            searching = false,
            failed = false,
            readCount = 0,
            reads = emptyList(),
        )

        assertEquals(listOf("https://a.test/1"), citationSourcesOf(summary).map { it.url })
    }
}
