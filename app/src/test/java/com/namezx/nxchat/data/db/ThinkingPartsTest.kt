package com.namezx.nxchat.data.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.namezx.nxchat.ui.chat.thinkSegments

/**
 * 测什么：思考分段的落盘编码 [encodeThinkingParts] / 解析 [decodeThinkingParts] 的往返与降级。
 *
 * 为什么值得单独测：
 *  - 这一列是「多步思考一个分步点」唯一的落盘载体，写错的表现只是「历史消息少画几个点」，
 *    在界面上几乎看不出来，却会把这条修复的价值全部吃掉；
 *  - 解析端要面对的脏数据不止一种（升级前的老行、别的版本写的、正文被改过的行），
 *    每一种都必须**降级成整串一段**而不是抛异常或切错字——切在字中间画出来的半句话，比少画一个点糟得多；
 *  - 所以这里既断言「好数据能原样回来」，也逐条断言「坏数据一律返回 null」，并且用
 *    渲染层的同一个入口 [thinkSegments] 验证降级后的结果确实是「整串一段」。
 */
class ThinkingPartsTest {

    /** 三段正文 + 三个块号（中间那轮搜索占 1 号块，所以思考段号是 0 / 2 / 4）。 */
    private val whole = "先查资料再核对最后下结论"
    private val parts = listOf("先查资料", "再核对", "最后下结论")
    private val blocks = listOf(0, 2, 4)

    @Test
    fun `编码后再解析能还原出同样的分段与块号`() {
        val stored = encodeThinkingParts(whole, parts, blocks)
        assertEquals("v1|4,3,5|0,2,4", stored)

        val back = decodeThinkingParts(stored, whole)
        assertEquals(parts, back?.parts)
        assertEquals(blocks, back?.blocks)
        // 拼回去必须与整串逐字相等：读取端只拿 thinking 那列，边界只是切片依据
        assertEquals(whole, back?.parts?.joinToString(""))
    }

    @Test
    fun `还原出来的分段能直接画成三个点`() {
        val stored = encodeThinkingParts(whole, parts, blocks)
        val back = decodeThinkingParts(stored, whole)!!
        val segments = thinkSegments(whole, back.parts, back.blocks)

        assertEquals(3, segments.size)
        // 段首下标 = 前几段的长度和；与流式期间算出来的完全一致
        assertEquals(listOf(0, 4, 7), segments.map { it.start })
        assertEquals(blocks, segments.map { it.block })
    }

    /**
     * 只有一段时不存。
     * 理由：一段就是「降级成整串一段」的画法，存它与存 null 在界面上完全等价，
     * 只会在库里多出一列噪音、让导出对账多一处要解释的差异。
     */
    @Test
    fun `只有一段时返回 null 不落盘`() {
        assertNull(encodeThinkingParts("一句话", listOf("一句话"), listOf(0)))
        assertNull(encodeThinkingParts("", emptyList(), emptyList()))
    }

    @Test
    fun `空列与空白列降级成没有边界`() {
        assertNull(decodeThinkingParts(null, whole))
        assertNull(decodeThinkingParts("", whole))
        assertNull(decodeThinkingParts("   ", whole))
    }

    @Test
    fun `长度之和与整串不等就降级`() {
        // 少切一位：说明库里正文与边界不是同一份（正文被别的路径改过），按它切会切在字中间
        assertNull(decodeThinkingParts("v1|4,3,4|0,2,4", whole))
        // 多切一位同理
        assertNull(decodeThinkingParts("v1|4,3,6|0,2,4", whole))
    }

    @Test
    fun `段数与块号数量不等就降级`() {
        assertNull(decodeThinkingParts("v1|4,3,5|0,2", whole))
        assertNull(decodeThinkingParts("v1|4,3,5|0,2,4,6", whole))
    }

    @Test
    fun `乱数据一律降级不抛异常`() {
        val dirty = listOf(
            "v2|4,3,5|0,2,4",          // 版本号不对：以后版本写的，本版读不懂
            "4,3,5|0,2,4",              // 缺版本前缀
            "v1|4;3;5|0;2;4",           // 分隔符不对（逗号才是本版格式）
            "v1|4,3,x|0,2,4",           // 长度不是数字
            "v1|4,3,5|0,2,y",           // 块号不是数字
            "v1|4,3,5",                 // 字段不够（只有两段）
            "v1||",                     // 空表
            "v1|4,0,9|0,2,4",           // 出现 0 长度段
            "v1|-4,3,5|0,2,4",          // 负数长度
            "v1|4,3,5|0,-2,4",          // 小于 -1 的块号（-1 是「没有块号」的合法值）
            "v1|13|0",                  // 只有一段（一段不存，也不该被重新认成两段）
            "完全是别的东西",            // 不是这份格式
        )
        dirty.forEach { stored ->
            assertNull("这份数据必须降级成整串一段：$stored", decodeThinkingParts(stored, whole))
        }
    }

    /** 块号允许 -1：模拟流与归档导入进来的思考都没有 content_block 序号。 */
    @Test
    fun `块号可以是负一表示没有块号`() {
        val stored = encodeThinkingParts(whole, parts, listOf(-1, -1, -1))
        val back = decodeThinkingParts(stored, whole)
        assertEquals(listOf(-1, -1, -1), back?.blocks)
        // 没有块号时渲染层退回「思考在前、工具行在后」的降级排列（见 ChatUnits.thinkSlots）
        val segments = thinkSegments(whole, back?.parts, back?.blocks)
        assertEquals(3, segments.size)
    }

    /** 整串为空时没有可切的东西：直接降级，别去 substring 空串。 */
    @Test
    fun `整串为空时返回 null`() {
        assertNull(decodeThinkingParts("v1|4,3|0,2", ""))
    }

    /** 编码端的三条拒绝条件：段数与块号不等 / 有段拼不上整串 / 有段为空。 */
    @Test
    fun `编码端遇到不自洽的分段宁可不存`() {
        assertNull("段数与块号数量不等", encodeThinkingParts(whole, parts, listOf(0, 2)))
        assertNull("段落拼起来不是整串", encodeThinkingParts(whole, listOf("先查资料", "再核对"), listOf(0, 2)))
        assertNull("有空段", encodeThinkingParts("ab", listOf("a", "", "b"), listOf(0, 1, 2)))
    }
}
