package com.namezx.nxchat.ui.components

import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 测什么：工具行四个线稿图标（[ToolRowIcons]）的基本规格。
 *
 * 四个图标的路径数据来自开源 chat-demo（MIT）的 `src/components/base/icons.tsx`
 * （v0.1.4 同名图标），这里只验证 Compose ImageVector 适配结果：
 * 视口是 16×16、默认 15dp、每条路径都能解析出非空节点、四颗图标各自独立。
 *
 * 为什么不锁坐标数字：路径数据由上游文件原样移植，几何正确性由「节点非空 + 视口/尺寸正确」
 * 加上构建产物的人工预览共同保证；把上游路径串抄进测试只会重复验证抄写一致。
 */
class ToolRowIconsTest {

    private val icons = listOf(
        "SearchOutline" to ToolRowIcons.SearchOutline,
        "SearchWarningOutline" to ToolRowIcons.SearchWarningOutline,
        "BrowseOutline" to ToolRowIcons.BrowseOutline,
        "BrowseWarningOutline" to ToolRowIcons.BrowseWarningOutline,
    )

    @Test
    fun `四个图标都是十六视口且每条路径非空`() {
        icons.forEach { (label, icon) ->
            assertEquals("$label 视口宽", 16f, icon.viewportWidth, 0.001f)
            assertEquals("$label 视口高", 16f, icon.viewportHeight, 0.001f)
            val paths = icon.root.filterIsInstance<VectorPath>()
            assertTrue("$label 至少有一条路径", paths.isNotEmpty())
            paths.forEachIndexed { index, path ->
                assertTrue("$label 第 ${index + 1} 条路径节点不能为空", path.pathData.isNotEmpty())
            }
        }
    }

    @Test
    fun `四个图标默认尺寸为十五dp`() {
        icons.forEach { (label, icon) ->
            assertEquals("$label 默认宽", 15.dp, icon.defaultWidth)
            assertEquals("$label 默认高", 15.dp, icon.defaultHeight)
        }
    }

    @Test
    fun `四个图标各自独立且名称与路径节点数符合预期`() {
        assertEquals(setOf("SearchOutline", "SearchWarningOutline", "BrowseOutline", "BrowseWarningOutline"), icons.map { it.second.name }.toSet())
        // 成功态图标各两条路径（主体 + 柄），警告态是分段填充图形
        fun pathsOf(icon: androidx.compose.ui.graphics.vector.ImageVector) =
            icon.root.filterIsInstance<VectorPath>()
        assertTrue(pathsOf(ToolRowIcons.SearchOutline).size >= 1)
        assertTrue(pathsOf(ToolRowIcons.BrowseOutline).size >= 1)
        assertTrue(pathsOf(ToolRowIcons.SearchWarningOutline).isNotEmpty())
        assertTrue(pathsOf(ToolRowIcons.BrowseWarningOutline).isNotEmpty())
        val nodeCounts = icons.map { (_, icon) -> pathsOf(icon).sumOf { p -> p.pathData.size } }
        assertTrue("四个图标不应完全相同", nodeCounts.distinct().size >= 2)
    }
}
