package com.namezx.nxchat.data.archive

/**
 * 导入进度：已处理会话数 / 会话总数。
 *
 * 为什么进度按**会话**而不是字节：归档包里会话 JSON 与图片的大小差异极大，
 * 按字节算出来的进度在最后几十张图那里会长时间停在 99%；上游的进度条同样按会话数报，
 * 用户看到的「已导入 N / N 个对话」与自己数得上的东西对得起来。
 *
 * 这个类型只做计数与换算，不做文本、不碰界面：界面文案在 `ArchiveReportText` 里，
 * 这样百分比边界（0 个、全部）能被单测钉住。
 */
data class ImportProgress(
    /** 已经读完并解析完的会话数。 */
    val processed: Int = 0,
    /** 归档里的会话总数；0 表示还没数出来（或空归档）。 */
    val total: Int = 0,
) {
    /**
     * 百分比（向下取整）。
     *
     * 只有 `processed >= total` 才会到 100：取整之后如果中途就报 100，用户会以为已经导入完、
     * 而实际上最后几个会话（往往挂着一堆图片）还在落盘。总数未知时一律报 0。
     */
    val percent: Int
        get() = if (total <= 0) 0 else (processed.coerceIn(0, total) * 100) / total

    /** 是否已经走完全部会话（总数未知时为 false）。 */
    val finished: Boolean get() = total > 0 && processed >= total
}
