package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.archive.ToolHit
import com.namezx.nxchat.data.archive.ToolRead

/**
 * 测什么：抽屉条目的组装（`SearchResultSheet.kt` 里两个纯函数）。
 *
 * 为什么值得测：抽屉是唯一能看到「摘要」的地方，而摘要、标题、地址三处都有兜底分支
 * （摘要可能为空、标题可能为空、页面可能没有标题）。这些分支写错不会崩，只会在抽屉里
 * 显示一行空白或者一整段换行摘要——那种问题只有真的打开抽屉才看得见。
 */
class SearchSheetEntriesTest {

    @Test
    fun 摘要只取第一行并且去空白() {
        val entries = searchSheetEntries(
            listOf(ToolHit(title = "标题", url = "https://a.example.com/1", siteName = "甲站", snippet = " 第一行\n第二行 ")),
        )
        assertEquals("第一行", entries.single().summary)
    }

    @Test
    fun 没有摘要时摘要行为空串() {
        val entries = searchSheetEntries(
            listOf(
                ToolHit(title = "标题", url = "https://a.example.com/1", siteName = null, snippet = null),
                ToolHit(title = "标题2", url = "https://a.example.com/2", siteName = null, snippet = "   "),
            ),
        )
        assertTrue(entries.all { it.summary.isEmpty() })
    }

    @Test
    fun 标题为空时退回域名() {
        val entries = searchSheetEntries(
            listOf(ToolHit(title = "", url = "https://www.news.example.com/a/b", siteName = null)),
        )
        assertEquals("news.example.com", entries.single().title)
    }

    @Test
    fun 页面的摘要位放地址() {
        val entries = pageSheetEntries(
            listOf(
                ToolRead(url = "https://a.example.com/1", title = "页面标题"),
                ToolRead(url = "https://b.example.com/2", title = null),
            ),
        )
        assertEquals("页面标题", entries[0].title)
        assertEquals("https://a.example.com/1", entries[0].summary)
        // 没有标题的页面不能被画成空白行：数据层兜域名，这里再兜一次
        assertEquals("b.example.com", entries[1].title)
        assertEquals("https://b.example.com/2", entries[1].summary)
    }

    @Test
    fun 顺序与条数原样保留() {
        val hits = (1..7).map { ToolHit(title = "第 $it 条", url = "https://a.example.com/$it", siteName = null) }
        val entries = searchSheetEntries(hits)
        assertEquals(7, entries.size)
        assertEquals("第 1 条", entries.first().title)
        assertEquals("第 7 条", entries.last().title)
    }
}
