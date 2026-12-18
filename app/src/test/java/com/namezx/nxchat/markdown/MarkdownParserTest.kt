package com.namezx.nxchat.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 块级解析：独立公式与独立图片。
 *
 * 这里守的是两条线：`$$…$$` 与独占一行的 `![]()` 必须各自成块（否则会掉进段落被当正文吐出来）；
 * 流式写了一半的图片行则整行不出块——半个地址拿去请求图片只会得到一个破图。
 */
class MarkdownParserTest {

    private fun kinds(blocks: List<MdBlock>): String = blocks.joinToString(",") {
        when (it) {
            is MdBlock.Math -> "M"
            is MdBlock.Image -> "G"
            is MdBlock.Paragraph -> "P"
            is MdBlock.Code -> "C"
            is MdBlock.Heading -> "H"
            is MdBlock.Bullet -> "B"
            is MdBlock.Ordered -> "O"
            is MdBlock.Quote -> "Q"
            is MdBlock.Table -> "TB"
            MdBlock.Divider -> "D"
        }
    }

    @Test
    fun `多行公式成块且不含美元符`() {
        val blocks = MarkdownParser.parse("前文\n\n$$\nE = mc^2\n$$\n\n后文")
        assertEquals("P,M,P", kinds(blocks))
        val math = blocks[1] as MdBlock.Math
        assertEquals("E = mc^2", math.latex)
        assertTrue(!math.latex.contains("\$"))
    }

    @Test
    fun `单行公式成块`() {
        val blocks = MarkdownParser.parse("\$\$a^2+b^2=c^2\$\$")
        assertEquals("M", kinds(blocks))
        assertEquals("a^2+b^2=c^2", (blocks[0] as MdBlock.Math).latex)
    }

    @Test
    fun `未闭合的块公式也不吐源码`() {
        val blocks = MarkdownParser.parse("\$\$\n\\frac{a}{b}")
        assertEquals("M", kinds(blocks))
        assertEquals("\\frac{a}{b}", (blocks[0] as MdBlock.Math).latex)
    }

    @Test
    fun `独占一行的图片成块`() {
        val blocks = MarkdownParser.parse("![示意图](https://x.test/a.png)")
        assertEquals("G", kinds(blocks))
        val img = blocks[0] as MdBlock.Image
        assertEquals("示意图", img.alt)
        assertEquals("https://x.test/a.png", img.url)
    }

    @Test
    fun `段落里的图片被切成独立块`() {
        val blocks = MarkdownParser.parse("上面这句\n![图](https://x.test/a.png)\n下面这句")
        assertEquals("P,G,P", kinds(blocks))
        assertEquals("https://x.test/a.png", (blocks[1] as MdBlock.Image).url)
    }

    @Test
    fun `写了一半的图片行不出块`() {
        val blocks = MarkdownParser.parse("说明\n![图](https://x.test/a.pn")
        // 只剩下说明这一行；半个地址若当段落渲染，界面上就会出现 `![图](https://…` 源码
        assertEquals("P", kinds(blocks))
    }

    @Test
    fun `公式块不影响后面的代码块`() {
        val blocks = MarkdownParser.parse("\$\$x\$\$\n\n```kotlin\nval a = 1\n```")
        assertEquals("M,C", kinds(blocks))
        assertEquals("kotlin", (blocks[1] as MdBlock.Code).lang)
    }

    @Test
    fun `表格里的公式留在单元格内`() {
        val blocks = MarkdownParser.parse("| 名称 | 式子 |\n| --- | --- |\n| 质能 | \$E=mc^2\$ |")
        assertEquals("TB", kinds(blocks))
        val table = blocks[0] as MdBlock.Table
        assertEquals("\$E=mc^2\$", table.rows[0][1])
    }
}
