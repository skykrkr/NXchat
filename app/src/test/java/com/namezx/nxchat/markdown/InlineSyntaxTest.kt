package com.namezx.nxchat.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 行内语法切片的单测。
 *
 * 重点不在「好看的例子能解析」，而在三件容易被改坏的事：
 * 1) 链接 / 图片 / 公式一旦没闭合，输出里**不能出现源码碎片**（`[`、`](`、半个 URL、`$`）；
 * 2) 钱（`$5`）不能被当成公式；
 * 3) 引用角标 `[1]` 不能被当成链接吃掉括号。
 */
class InlineSyntaxTest {

    /** 把所有片段拍平成可断言的一行：类型:内容[->目标]。 */
    private fun dump(segs: List<InlineSeg>): String = segs.joinToString("|") { seg ->
        when (seg) {
            is InlineSeg.Text -> "T:${seg.text}"
            is InlineSeg.Bold -> "B:${seg.text}"
            is InlineSeg.Italic -> "I:${seg.text}"
            is InlineSeg.Code -> "C:${seg.text}"
            is InlineSeg.Link -> "L:${seg.label}->${seg.url}"
            is InlineSeg.Image -> "G:${seg.alt}->${seg.url}"
            is InlineSeg.Math -> "M:${seg.tex}"
            // 引用角标单独一个前缀（`C:` 已经被代码占用了）
            is InlineSeg.Citation -> "N:${seg.index}"
        }
    }

    private fun visible(segs: List<InlineSeg>): String = dump(segs)

    @Test
    fun `链接解析出标签与目标`() {
        assertEquals("L:DeepSeek 官网->https://www.deepseek.com", dump(InlineSyntax.scan("[DeepSeek 官网](https://www.deepseek.com)")))
    }

    @Test
    fun `自动链接用地址本身当文字`() {
        assertEquals("L:https://example.com/a->https://example.com/a", dump(InlineSyntax.scan("<https://example.com/a>")))
    }

    @Test
    fun `尖括号里的普通文本不当链接`() {
        assertEquals("T:<div>", dump(InlineSyntax.scan("<div>")))
    }

    @Test
    fun `行内图片`() {
        assertEquals("G:示意图->https://x.test/a.png", dump(InlineSyntax.scan("![示意图](https://x.test/a.png)")))
    }

    @Test
    fun `行内公式去掉美元符`() {
        assertEquals("T:质能方程：|M:E=mc^2|T: 就是这样", dump(InlineSyntax.scan("质能方程：\$E=mc^2\$ 就是这样")))
    }

    @Test
    fun `双美元行内公式也认`() {
        assertEquals("M:E=mc^2", dump(InlineSyntax.scan("\$\$E=mc^2\$\$")))
    }

    @Test
    fun `金额不被当成公式`() {
        val segs = InlineSyntax.scan("一共 \$5，另一件 \$10")
        assertEquals("T:一共 \$5，另一件 \$10", dump(segs))
    }

    @Test
    fun `转义的美元符按字面量`() {
        assertEquals("T:价格 \$5", dump(InlineSyntax.scan("价格 \\\$5")))
    }

    @Test
    fun `未闭合的链接不吐源码`() {
        // 半个 URL 一个字符都不能留下，只留人能读的文字
        val out = visible(InlineSyntax.scan("[官网](https://www.deep"))
        assertEquals("L:官网->", out)
    }

    @Test
    fun `未闭合的行内公式不吐美元符`() {
        val out = visible(InlineSyntax.scan("公式 \$a^2+b"))
        assertEquals("T:公式 |M:a^2+b", out)
        assertTrue(!out.contains("\$"))
    }

    @Test
    fun `引用角标保持原样`() {
        assertEquals("T:见 [1] 与 [12]", dump(InlineSyntax.scan("见 [1] 与 [12]")))
    }

    /**
     * `[citation:N]` 是服务端写的角标标记（官方 `\[citation:\d+]`），不是给人读的源码：
     * 整段收成一个片段，序号单独拿出来，前后的中文一个字都不许跟着进去。
     */
    @Test
    fun `citation标记收成角标片段`() {
        assertEquals("T:答案|N:2|T:。", dump(InlineSyntax.scan("答案[citation:2]。")))
        // 相邻两颗各自成段：渲染层要能分别映射到两条来源
        assertEquals("N:1|N:12", dump(InlineSyntax.scan("[citation:1][citation:12]")))
        // 序号后面还有别的字（`[citation:3abc]`）就不是角标，按普通方括号文字保留
        assertEquals("T:[citation:3abc]", dump(InlineSyntax.scan("[citation:3abc]")))
    }

    /** 模型写出的全角行号式引用 `【N+Lm】`：只取来源序号，行号不进数据。 */
    @Test
    fun `全角行号式citation标记收成角标片段`() {
        assertEquals("T:答案|N:3|T:。", dump(InlineSyntax.scan("答案【3+L14】。")))
        assertEquals("N:1|N:12", dump(InlineSyntax.scan("【1+L2】【12+L345】")))
        // 嵌在句子里、与前后文字紧贴也能认
        assertEquals("T:见|N:3|T:来源", dump(InlineSyntax.scan("见【3+L14】来源")))
    }

    /** 方括号形态兼容行号后缀 `[citation:N+Lm]`，纯数字形态保持不变。 */
    @Test
    fun `方括号citation标记兼容行号后缀`() {
        assertEquals("T:答案|N:3|T:。", dump(InlineSyntax.scan("答案[citation:3+L14]。")))
        assertEquals("N:2|N:7", dump(InlineSyntax.scan("[citation:2][citation:7+L9]")))
        assertEquals("N:3", dump(InlineSyntax.scan("[citation:3]")))
        // 行号后缀形状不对的仍按普通文字
        assertEquals("T:[citation:3+L]", dump(InlineSyntax.scan("[citation:3+L]")))
        assertEquals("T:[citation:3+Lx]", dump(InlineSyntax.scan("[citation:3+Lx]")))
    }

    /** 全角形态只认「数字+L数字」；别的写法照常当普通文字，不吞字符。 */
    @Test
    fun `不是行号式引用的全角方括号保持原样`() {
        assertEquals("T:【3+14】", dump(InlineSyntax.scan("【3+14】")))
        assertEquals("T:【注意】和【3+L】", dump(InlineSyntax.scan("【注意】和【3+L】")))
        assertEquals("T:【3+Lx】", dump(InlineSyntax.scan("【3+Lx】")))
        assertEquals("T:【1234567+L1】", dump(InlineSyntax.scan("【1234567+L1】")))
    }

    /** 流式：全角与方括号行号式引用的半截形态都不画，闭合那一刻直接成角标。 */
    @Test
    fun `流式中的半截行号式citation标记不画出来`() {
        assertEquals("T:答案", dump(InlineSyntax.scan("答案【3+L1", predict = true)))
        assertEquals("T:答案", dump(InlineSyntax.scan("答案【3+L", predict = true)))
        assertEquals("T:答案", dump(InlineSyntax.scan("答案【3+", predict = true)))
        assertEquals("T:答案", dump(InlineSyntax.scan("答案【3", predict = true)))
        assertEquals("T:答案", dump(InlineSyntax.scan("答案【", predict = true)))
        assertEquals("T:答案", dump(InlineSyntax.scan("答案[citation:3+L", predict = true)))
        assertEquals("T:答案", dump(InlineSyntax.scan("答案[citation:3+L1", predict = true)))
        // 闭合后立刻是角标
        assertEquals("T:答案|N:3", dump(InlineSyntax.scan("答案【3+L14】", predict = true)))
        assertEquals("T:答案|N:3", dump(InlineSyntax.scan("答案[citation:3+L14]", predict = true)))
        // 非预测模式保持原文，不吞掉半截
        assertEquals("T:答案【3+L1", dump(InlineSyntax.scan("答案【3+L1", predict = false)))
        assertEquals("T:答案[citation:3+L", dump(InlineSyntax.scan("答案[citation:3+L", predict = false)))
        // 流式里已经能确定不是行号式引用的半截照常显示
        assertEquals("T:答案【3+14", dump(InlineSyntax.scan("答案【3+14", predict = true)))
    }

    @Test
    fun `行内代码里的全角行号式citation保持原文`() {
        assertEquals("C:【3+L14】", dump(InlineSyntax.scan("`【3+L14】`")))
        assertEquals("C:[citation:3+L14]", dump(InlineSyntax.scan("`[citation:3+L14]`")))
    }

    /** 行内代码里的标记是用户要看的内容，不能变成角标。 */
    @Test
    fun `行内代码里的citation保持原文`() {
        assertEquals("C:[citation:1]", dump(InlineSyntax.scan("`[citation:1]`")))
    }

    /** 流式：还没等到 `]` 的半截标记先不画，出现的那一刻就已经是角标，不会闪源码。 */
    @Test
    fun `流式中的半截citation标记不画出来`() {
        assertEquals("T:答案", dump(InlineSyntax.scan("答案[citation:", predict = true)))
        assertEquals("T:答案", dump(InlineSyntax.scan("答案[citation:12", predict = true)))
        // 不是 citation 形状的方括号（可能是链接的前半截）照旧按已有规则处理
        assertEquals("T:见 [a", dump(InlineSyntax.scan("见 [a", predict = false)))
    }

    @Test
    fun `流式里的半截链接方括号不出现`() {
        val out = visible(InlineSyntax.scan("参考 [官网] 的说明", predict = true))
        assertEquals("T:参考 |L:官网->|T: 的说明", out)
    }

    @Test
    fun `未闭合粗体只在流式时预测`() {
        assertEquals("T:**重点", dump(InlineSyntax.scan("**重点")))
        assertEquals("B:重点", dump(InlineSyntax.scan("**重点", predict = true)))
    }

    @Test
    fun `链接里可以嵌粗体`() {
        val segs = InlineSyntax.scan("[**粗**标题](https://a.test)")
        assertEquals("L:**粗**标题->https://a.test", dump(segs))
    }

    @Test
    fun `行内代码与斜体不被新语法影响`() {
        assertEquals("C:val x = 1", dump(InlineSyntax.scan("`val x = 1`")))
        assertEquals("I:斜体", dump(InlineSyntax.scan("*斜体*")))
    }

    @Test
    fun `缺协议头的链接补成 https`() {
        assertEquals("https://example.com/a", InlineSyntax.normalizeUrl("example.com/a"))
        assertEquals("https://example.com/a", InlineSyntax.normalizeUrl("//example.com/a"))
        assertEquals("mailto:a@b.c", InlineSyntax.normalizeUrl("mailto:a@b.c"))
    }

    @Test
    fun `不安全的协议不交给浏览器`() {
        assertTrue(!InlineSyntax.isOpenable("javascript:alert(1)"))
        assertTrue(!InlineSyntax.isOpenable(""))
        assertTrue(InlineSyntax.isOpenable("https://a.test"))
    }

    @Test
    fun `整段文本不会把源码漏出来`() {
        // 混合场景：长句里同时有链接、公式、图片与普通文字
        val text = "看 [文档](https://a.test/doc)，其中 \$x=1\$ 表示 ![图](https://a.test/i.png) 的位置"
        val out = visible(InlineSyntax.scan(text))
        assertTrue(out.contains("L:文档->https://a.test/doc"))
        assertTrue(out.contains("M:x=1"))
        assertTrue(out.contains("G:图->https://a.test/i.png"))
        assertTrue(!out.contains("]("))
    }
}
