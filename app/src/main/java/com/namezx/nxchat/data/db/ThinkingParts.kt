package com.namezx.nxchat.data.db

/**
 * 「思考分段」的落盘编码：`messages.thinkingParts` 这一列的全部格式规则都在这里。
 *
 * 为什么要单独存边界，而不是把每段正文再存一遍：正文（含各段）已经在 `thinking` 列里，
 * 再存一遍等于同一份内容写两遍，导出/去重/对账时两边还会不一致。所以这一列只存**边界**：
 * 每段长度 + 每段对应的 content_block 序号。渲染层拿 `thinking` 按长度切片就还原出各段，
 * 同时能用块号把搜索行 / 浏览行插回段落之间——这两件事正是流式期间看着对、
 * 落库后就丢的东西。
 *
 * 格式：`v1|段长1,段长2,...|块号1,块号2,...`
 *  - `v1` 是格式版本：以后要加字段（比如段样式）时另起前缀，老数据照旧能读；
 *  - 块号允许 -1：模拟流与部分历史来源没有 content_block 序号，渲染层遇到 -1 按出现顺序降级排列。
 *
 * **解析一律不抛异常、不猜**（见 [decodeThinkingParts]）：这一列是「可选的增强」，
 * 读不出来最多少画几个点；若为了它抛异常或按空行瞎切，整条历史消息就废了。
 */
internal const val THINKING_PARTS_VERSION = "v1"

/** 分隔符：段与段之间用 `|`，段内数字用 `,`。段正文里可能出现任何字符，所以格式里不出现正文。 */
private const val FIELD_SEP = '|'
private const val ITEM_SEP = ','

/** 还原出来的分段（与 `ThinkingBlocks.parts` / `blockIndexes` 一一对应）。 */
internal data class StoredThinkingParts(
    val parts: List<String>,
    val blocks: List<Int>,
)

/**
 * 分段 → 落盘字符串；**不值得存时返回 null**（列写 null = 没有边界信息）。
 *
 * 返回 null 的三种情况都是刻意的：
 *  1. 只有一段：一段就是「降级成整串一段」的画法，存它只会让库多一列噪音；
 *  2. 任一段为空：空段在流式累积时已经被滤掉（没有字就没有点可画），
 *     存进来只说明调用方传错了，宁可不存也不写一份解析时必然要退回的数据；
 *  3. 各段拼起来与整串不等长，或段数与块号数量对不上：这份边界已经不可信，
 *     写进去会让读取端拿错切片——不存比存错好。
 *
 * [whole] 必须是真正要写进 `thinking` 列的那串：读取端按它的长度切，
 * 两者一旦不是同一份内容，边界就会切在字中间。
 */
internal fun encodeThinkingParts(
    whole: String,
    parts: List<String>,
    blocks: List<Int>,
): String? {
    if (parts.size < 2) return null
    if (parts.size != blocks.size) return null
    if (parts.any { it.isEmpty() }) return null
    if (parts.joinToString("") != whole) return null
    val lengths = parts.joinToString(ITEM_SEP.toString()) { it.length.toString() }
    val blockList = blocks.joinToString(ITEM_SEP.toString())
    return "$THINKING_PARTS_VERSION$FIELD_SEP$lengths$FIELD_SEP$blockList"
}

/**
 * 落盘字符串 → 分段；**任何一处不对都返回 null**，由调用方降级成「整串一段」。
 *
 * 逐条拒绝的脏数据（不抛异常、不尝试修复）：
 *  - 列为 null / 空串 / 只有空白：老数据（升级前写下的行、导出包导入的行）本来就是这种，属正常；
 *  - 前缀不是 [THINKING_PARTS_VERSION]：不是这份格式，或以后版本写的；
 *  - 字段不是正好三段（版本 / 长度表 / 块号表）；
 *  - 有非数字、长度不是正数、块号小于 -1、两个表条数不等、只有一段；
 *  - 长度之和与 `thinking` 的实际长度不等——这条最要紧：说明库里正文和边界不是同一份
 *    （正文被别的路径改过、或边界是别的版本写的），按它切片会画出一半的句子。
 *
 * [whole] 一律传 `thinking` 列读出来的整串。
 */
internal fun decodeThinkingParts(stored: String?, whole: String): StoredThinkingParts? {
    if (stored.isNullOrBlank()) return null
    if (whole.isEmpty()) return null
    val fields = stored.split(FIELD_SEP)
    if (fields.size != 3) return null
    if (fields[0] != THINKING_PARTS_VERSION) return null
    val lengths = fields[1].parseIntList() ?: return null
    val blocks = fields[2].parseIntList() ?: return null
    if (lengths.size != blocks.size) return null
    if (lengths.size < 2) return null
    if (lengths.any { it <= 0 }) return null
    if (blocks.any { it < -1 }) return null
    if (lengths.sum() != whole.length) return null
    // 切片：长度之和已校验，所以这里不会越界；每段都非空（长度 > 0 已校验）
    val parts = ArrayList<String>(lengths.size)
    var at = 0
    for (length in lengths) {
        parts += whole.substring(at, at + length)
        at += length
    }
    return StoredThinkingParts(parts, blocks)
}

/** `"4,3,15"` → `[4, 3, 15]`；空串、多余分隔符、非数字一律返回 null。 */
private fun String.parseIntList(): List<Int>? {
    if (isEmpty()) return null
    val out = ArrayList<Int>(4)
    for (item in split(ITEM_SEP)) {
        out += item.toIntOrNull() ?: return null
    }
    return out
}
