package com.namezx.nxchat.data.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 测什么：[MessageTreeRepair] 这条修复规则本身——把「回答排在提问前面」的历史脏链重挂成合法树。
 *
 * 为什么值得单独钉：导出端、导入端、老库启动修复三处都靠它一个判断。
 * 它错了，要么产出废包（导出），要么把整份归档拒收（导入），要么把用户的老库改坏（启动修复）。
 *
 * 样本形状覆盖历史脏链的几种典型形态：
 *  - `A,U,A,U…`：按 `inserted_at` 落库后每条回答都跑到它回答的提问前面，根成了 ASSISTANT；
 *  - `U,A,A,U`：同一个毛病拆开后出现的「相邻两条同角色」；
 *  - 重复执行必须什么都不改（幂等），否则启动修复会每次升级都动用户的库。
 */
class MessageTreeRepairTest {

    private val user = MessageTreeRepair.USER
    private val assistant = MessageTreeRepair.ASSISTANT

    /** 只放修复规则用得到的三个事实：角色、时间、现有父。 */
    private fun plan(
        roles: List<String>,
        times: List<Long>,
        parents: List<Int?>,
        archiveParents: List<Int?>? = null,
        currentLeaf: Int? = null,
    ) = MessageTreeRepair.plan(roles, times, parents, archiveParents, currentLeaf)

    /** 父指针列表 → 「下标 → 父」的断言文本：失败时一眼能看出修成了什么。 */
    private fun parents(plan: MessageTreeRepair.Plan) = (0 until plan.parents().size).map { plan.parentOf(it) }

    // ---------- 1. 倒挂对：根是回答 → 根变成提问 ----------

    @Test
    fun 历史脏链_回答排在提问前面_修完根是提问且角色交替() {
        // 实测形状（某会话 4 条）：A(.886) → U(.893) → U(下一轮提问) → A(次日回答)
        val roles = listOf(assistant, user, user, assistant)
        val times = listOf(1_000L, 1_007L, 2_000L, 3_000L)
        val dirty = listOf(null, 0, 1, 2)

        val fixed = requireNotNull(plan(roles, times, dirty))
        val parents = parents(fixed)

        // 修完：U(.893) 当根，A(.886) 挂在它下面，后面两条原样跟上
        assertEquals("根必须落在提问上", user, roles[parents.indexOf(null)])
        assertEquals(listOf(1, null, 0, 2), parents)
        assertTrue("修完必须合法", MessageTreeRepair.isLegal(roles, parents))
        assertEquals("当前路径末端 = 链尾", 3, fixed.currentPath.last())
        assertEquals(MessageTreeRepair.Source.ORDER, fixed.source)
        assertEquals("异常根 1 个", 1, fixed.abnormalRootCount)
    }

    @Test
    fun 脏链里有相邻同角色_也能修成交替链() {
        // 实测形状：U, A, A, U —— 第二个回答与继承下来的提问之间是倒挂的一对
        val roles = listOf(user, assistant, assistant, user)
        val times = listOf(1_000L, 2_000L, 3_995L, 4_000L)
        val dirty = listOf(null, 0, 1, 2)

        val fixed = requireNotNull(plan(roles, times, dirty))
        assertEquals(listOf(null, 0, 3, 1), parents(fixed))
        assertTrue(MessageTreeRepair.isLegal(roles, parents(fixed)))
        assertEquals("当前路径走上最后那条回答", 2, fixed.currentPath.last())
    }

    @Test
    fun 线性老数据_父指针全空但顺序本身是对的_按原顺序串链不换位置() {
        // 这样的会话（本机新建、还没规范化）：角色交替、时间递增，
        // 只是父指针全空 → 每条都成了根，所以「不合法」。修复只能补链，不许把「问, 答」对换掉。
        // 坑点：每条回答的时间戳也早于「下一条提问」1 毫秒，倒挂对规则若直接套用会换错。
        val roles = listOf(user, assistant, user, assistant)
        val times = listOf(1_000L, 1_001L, 2_000L, 2_001L)

        val fixed = requireNotNull(plan(roles, times, listOf(null, null, null, null)))
        assertEquals("按原顺序串成一条链", listOf(null, 0, 1, 2), parents(fixed))
        assertEquals(MessageTreeRepair.Source.ORDER, fixed.source)
        assertEquals("当前路径走到最后一条", 3, fixed.currentPath.last())
    }

    @Test
    fun 已经是合法树_不修_一个字段都不动() {
        // 官方形状：1(问) → 3(答) → 4(问) → {5, 6}(同一提问下的两个回答版本)
        val roles = listOf(user, assistant, user, assistant, assistant)
        val parents = listOf(null, 0, 1, 2, 2)
        assertNull("合法树不该被判成要修", plan(roles, listOf(1L, 2L, 3L, 4L, 5L), parents))
    }

    // ---------- 2. 老库还有归档编号：按它精确复原（含被放弃的分支） ----------

    @Test
    fun 有归档父指针时_按归档树复原而不是拍平() {
        // 现有父指针是坏的（按时间串成 A,U,A,U），归档父指针是对的：1(问) ← 2(答) ← 3(问) ← {4,5}(两版回答)
        val roles = listOf(user, assistant, user, assistant, assistant)
        val times = listOf(1_010L, 1_000L, 2_010L, 2_000L, 2_020L)
        val dirty = listOf(1, 3, null, 2, 4)
        val archive = listOf(null, 0, 1, 2, 2)

        val fixed = requireNotNull(plan(roles, times, dirty, archive, currentLeaf = 4))
        assertEquals(MessageTreeRepair.Source.ARCHIVE, fixed.source)
        assertEquals("被放弃的分支（4）必须还在", listOf(null, 0, 1, 2, 2), parents(fixed))
        assertEquals("当前路径沿 5 走：1→2→3→5", listOf(0, 1, 2, 4), fixed.currentPath)
    }

    // ---------- 3. 修不了：保留为孤儿，不假装修好了 ----------

    @Test
    fun 会话里只有回答_修不出提问根_返回null() {
        val roles = listOf(assistant, assistant)
        val times = listOf(1_000L, 2_000L)
        val dirty = listOf(null, 0)
        assertNull("没有提问可当根，不能硬造", plan(roles, times, dirty))
        // 宽容路线要给出「能落库、能显示」的树：根保留，不成环
        val tolerant = MessageTreeRepair.tolerantLinks(roles, listOf(null, 0))
        assertFalseHasCycle(tolerant)
    }

    @Test
    fun 悬空父指针与环_宽容路线会断开而不是死循环() {
        val roles = listOf(user, assistant, user)
        val parents = listOf(2, 0, 1) // 1→2→3→1 成环
        val tolerant = MessageTreeRepair.tolerantLinks(roles, parents)
        assertFalseHasCycle(tolerant)
        assertEquals(3, tolerant.size)
    }

    // ---------- 4. 幂等：修完的结果再进来必须「不用修」 ----------

    @Test
    fun 修完的树再跑一遍_不再改动() {
        val roles = listOf(assistant, user, user, assistant)
        val times = listOf(1_000L, 1_007L, 2_000L, 3_000L)
        val first = requireNotNull(plan(roles, times, listOf(null, 0, 1, 2)))
        val second = plan(roles, times, parents(first))
        assertNull("第二次必须返回 null（幂等）", second)
    }

    @Test
    fun 空会话说不用修() {
        assertNull(plan(emptyList(), emptyList(), emptyList()))
    }

    // ---------- 工具 ----------

    private fun assertFalseHasCycle(parents: List<Int?>) {
        for (start in parents.indices) {
            val seen = HashSet<Int>(8)
            var cursor: Int? = start
            while (cursor != null) {
                assertTrue("父指针成环（$start 出发）", seen.add(cursor))
                cursor = parents[cursor]
            }
        }
    }
}
