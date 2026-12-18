package com.namezx.nxchat.data.db

/**
 * 一条会话的修复计划：把 [MessageTreeRepair] 的「下标版」结果翻成本地消息 id，告诉调用方改哪几行。
 *
 * 抽出来是为了让**同一套判断**既给 `ChatRepository.repairRoots()`（启动时的老库修复）用，
 * 也能在 JVM 单测里对着真实的脏库跑——Room 的 DAO 在 JVM 里跑不起来，
 * 但「哪些行要改成什么」这段逻辑可以完全共用，单测只需要照单执行 UPDATE。
 */
internal class RootRepairSession(
    val sessionId: String,
    /** 修好的树（含当前路径），调用方可用它做额外断言。 */
    val plan: MessageTreeRepair.Plan,
    /** 需要改写的行；已经正确的不在其中（所以「没有变化」= 空列表）。 */
    val changes: List<Change>,
) {
    /** 一行要改成的样子；两列都给出，调用方按 [parentChanged] / [selectedChildChanged] 决定写哪列。 */
    class Change(
        val messageId: String,
        val parentId: String?,
        val selectedChildId: String?,
        val parentChanged: Boolean,
        val selectedChildChanged: Boolean,
    )

    companion object {

        /**
         * @param rows 一个会话的全部消息，**必须是 `MessageOrder.ASC`（ordinal 为主）的顺序**，
         *   `rowIndex` 就是修复规则里的下标
         * @return null = 树已经合法（不用修）或怎么都修不出合法树（导出端会跳过它）
         */
        fun plan(sessionId: String, rows: List<MessageEntity>): RootRepairSession? {
            if (rows.size < 2) return null
            val indexById = HashMap<String, Int>(rows.size * 2)
            rows.forEachIndexed { index, row -> indexById[row.id] = index }
            val roles = rows.map { row ->
                if (row.role == "user") MessageTreeRepair.USER else MessageTreeRepair.ASSISTANT
            }
            val parents = rows.map { row -> row.parentId?.let { indexById[it] } }
            val selected = rows.map { row -> row.selectedChildId?.let { indexById[it] } }
            val plan = MessageTreeRepair.plan(
                roles = roles,
                times = rows.map { it.createdAt },
                parents = parents,
                archiveParents = archiveParents(rows, indexById),
                currentLeaf = MessageTreeRepair.currentLeafIndex(selected, parents),
            ) ?: return null
            val changes = ArrayList<Change>(rows.size)
            rows.forEachIndexed { index, row ->
                val parent = plan.parentOf(index)?.let { rows[it].id }
                val child = plan.selectedChildOf(index)?.let { rows[it].id }
                if (parent == row.parentId && child == row.selectedChildId) return@forEachIndexed
                changes += Change(
                    messageId = row.id,
                    parentId = parent,
                    selectedChildId = child,
                    parentChanged = parent != row.parentId,
                    selectedChildChanged = child != row.selectedChildId,
                )
            }
            return RootRepairSession(sessionId, plan, changes)
        }

        /**
         * 归档编号给出的父指针（`archiveParentId` → 同会话里 `archiveId` 相等的那条行）。
         *
         * 整份会话都带归档编号时才可用：老库这两列还是导入当时的原值，按它复原出来的树最准
         * （连被放弃的分支一起）；有本机新建的行（没有编号）时返回 null，让规则退到「顺序」那条路。
         */
        private fun archiveParents(
            rows: List<MessageEntity>,
            indexById: Map<String, Int>,
        ): List<Int?>? {
            if (rows.any { it.archiveId == null }) return null
            val byArchiveId = HashMap<Long, Int>(rows.size * 2)
            rows.forEachIndexed { index, row -> row.archiveId?.let { byArchiveId[it] = index } }
            return rows.map { row ->
                row.archiveParentId?.let { parent ->
                    byArchiveId[parent]?.takeIf { it != indexById[row.id] }
                }
            }
        }
    }
}
