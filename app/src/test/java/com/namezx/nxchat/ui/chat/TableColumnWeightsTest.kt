package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.markdown.MarkdownParser
import com.namezx.nxchat.markdown.MdBlock

/**
 * 测什么：表格列宽分摊（[tableColumnWeights]）的纯数值口径。
 *
 * 为什么值得测：长单元格表格里，表格最后一列如果被前几列挤到 0 宽，
 * 0 宽里的中文一个汉字占一行，整行高度按字数翻番。
 * 这条算式一旦有人改回「按内容自然宽」，或者把下限调没了，
 * 单测会当场指出列宽为 0。
 *
 * 这里的表格文本全部是合成样例，只用于覆盖列宽算法。
 */
class TableColumnWeightsTest {

    /** 长单元格合成表格：三列都偏长，最后一列不能被挤成零宽。 */
    private val longCellsMarkdown = """
        ## 示例数据一览

        | 项目 | 内容 | 备注 |
        |---|---|---|
        | **示例指标** | 这是一段较长的合成单元格文本，用来验证列宽算法不会把最后一列挤成零宽喵 | 另一段同样较长的合成说明文本，确保三列表格在长内容下仍能按比例分配宽度并保留最小列宽喵 |
        | **补充说明** | 第二条较长的合成内容，覆盖中文长句场景，验证受限列宽下的渲染高度不会异常增大喵 | 继续用一段合成文字拉长备注列，观察内容列与备注列的权重关系是否符合预期喵 |
    """.trimIndent()

    /** 同一布局下单元格都短的合成样例。 */
    private val shortCellsMarkdown = """
        | 列一喵 | 列二喵 | 列三喵 |
        |---|---|---|
        | 甲喵 | 乙喵 | 丙喵 |
        | 丁喵 | 戊喵 | 己喵 |
    """.trimIndent()

    private fun firstTable(markdown: String): MdBlock.Table {
        val table = MarkdownParser.parse(markdown).filterIsInstance<MdBlock.Table>().firstOrNull()
        requireNotNull(table) { "这段 markdown 里没有表格，测试数据写坏了" }
        return table
    }

    @Test
    fun 复现用例的最后一列不会被挤成零宽() {
        val table = firstTable(longCellsMarkdown)
        val weights = tableColumnWeights(table.header, table.rows)

        assertEquals("三列表格必须正好三个权重", 3, weights.size)
        // 这一条就是缺陷本身：最后一列拿到 0 宽时，它的每个汉字各占一行。
        assertTrue("最后一列权重 ${weights[2]} 必须远大于 0", weights[2] > 0.2f)
        weights.forEachIndexed { i, w ->
            assertTrue("第 ${i + 1} 列权重 $w 低于下限 $TABLE_COLUMN_FLOOR", w >= TABLE_COLUMN_FLOOR - 1e-4f)
        }
        assertEquals("权重总和必须为 1", 1f, weights.sum(), 1e-3f)
        // 内容最长的那一列分得最多，「项目」这种短列只拿保底
        assertTrue("内容列应高于项目列", weights[1] > weights[0])
        assertTrue("备注列应高于项目列", weights[2] > weights[0])
    }

    @Test
    fun 单元格都短时同样是三列平分到下限以上() {
        val table = firstTable(shortCellsMarkdown)
        val weights = tableColumnWeights(table.header, table.rows)
        assertEquals(3, weights.size)
        assertEquals(1f, weights.sum(), 1e-3f)
        weights.forEach { w ->
            assertTrue("权重 $w 低于下限", w >= TABLE_COLUMN_FLOOR - 1e-4f)
        }
    }

    @Test
    fun 单列表格占满整行() {
        val weights = tableColumnWeights(listOf("只有一列"), emptyList())
        assertEquals(1, weights.size)
        assertEquals(1f, weights.single(), 1e-6f)
    }

    @Test
    fun 没有列时返回空表() {
        assertTrue(tableColumnWeights(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun 数据行比表头宽时按最宽的那一行算列数() {
        // 畸形 markdown（表头两列、某行三列）不能把第三列漏掉，
        // 否则渲染时那一格的权重取默认值 1f，会被撑成整行宽
        val weights = tableColumnWeights(
            listOf("甲", "乙"),
            listOf(listOf("甲", "乙"), listOf("甲", "乙", "丙很长很长很长")),
        )
        assertEquals(3, weights.size)
        assertEquals(1f, weights.sum(), 1e-3f)
    }

    @Test
    fun 列多到下限之和超过整行时下限自动退让() {
        // 10 列：每列只能拿 1/10，否则下限之和会大于 1，权重会被 Compose 重新归一化成互相压扁
        assertEquals(0.1, tableColumnFloor(10), 1e-6)
        val weights = tableColumnWeights((1..10).map { "第 $it 列" }, emptyList())
        assertEquals(10, weights.size)
        assertEquals(1f, weights.sum(), 1e-3f)
        weights.forEach { w ->
            assertEquals(1f / 10, w, 1e-4f)
        }
    }

    @Test
    fun 下限在少列时是百分之二十() {
        assertEquals(TABLE_COLUMN_FLOOR.toDouble(), tableColumnFloor(2), 1e-6)
        assertEquals(0.0, tableColumnFloor(0), 0.0)
    }

    @Test
    fun 显示宽度按全角两列半角一列算() {
        // 汉字、中文标点算两列：列宽才会跟「看起来有多宽」对上
        assertEquals(4, cellDisplayWidth("中文"))
        assertEquals(2, cellDisplayWidth("a1"))
        assertEquals(10, cellDisplayWidth("2026年12月"))
        assertEquals(0, cellDisplayWidth(""))
    }
}
