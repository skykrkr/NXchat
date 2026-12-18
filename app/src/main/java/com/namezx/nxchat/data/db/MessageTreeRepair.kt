package com.namezx.nxchat.data.db

/**
 * 「根不是提问（USER）」这一类历史脏链的修复规则。
 *
 * 三处共用同一套判据：归档导入（`ArchiveImporter`）、归档导出（`ArchiveExporter`）、
 * 老库启动修复（`ChatRepository.repairRoots`）。纯函数、只看下标——调用方把自己那套 id
 * （本地字符串 / 归档整数）先映射成下标再进来，规则与标识无关。
 *
 * ## 脏链长什么样
 *
 * 老版本按 `inserted_at` 落库、并按时间回填父子链，而导出数据里可能出现「回答」时间戳比
 * 它回答的「提问」早几毫秒的倒挂（服务端先给回答打时间戳）。于是链被串成
 * `A, U, A, U…`（回答排在它的提问前面），根成了 ASSISTANT；个别会话还会出现相邻两条同角色。
 *
 * ## 修复规则
 *
 * 一句话：**相邻的「回答, 提问」对（回答时间更早）是倒挂的，换回来，再按顺序重新串链。**
 * 换完根一定落在提问上；`parent` 恒为前一条，所以角色天然交替、编号也天然「父小于子」。
 * 对含倒挂链的测试样本验证过：能修好的会话当前路径与原始归档逐条一致。
 *
 * 老库里还有一条更精确的路：`archiveId` / `archiveParentId` 两列仍是导入当时的原值，
 * 按它们复原出来的树与归档当时一模一样（含被放弃的分支）。所以先试归档指针，再试顺序。
 */
internal object MessageTreeRepair {

    /** 本地与归档里表示角色的两种取值都收：调用方自己归一。 */
    const val USER = "user"
    const val ASSISTANT = "assistant"

    /** 修复时父指针的来源。 */
    enum class Source {
        /** 现状本来就合法，没有修。 */
        NONE,

        /** 按归档编号复原：老库里 `archiveParentId` 还是导入时的原值，是精确解（含被放弃的分支）。 */
        ARCHIVE,

        /** 按顺序 + 倒挂对交换重串：没有归档编号可用时的兜底（本机新建 / 早期导入的会话走这条）。 */
        ORDER,
    }

    /**
     * 一条会话修好后的结果。除 [source] 为 [Source.NONE] 外都代表「需要落盘」。
     */
    class Plan(
        private val parents: List<Int?>,
        private val selectedChild: List<Int?>,
        val source: Source,
        /** 原来是「根不是提问」的根数（修复结果里报告用）。 */
        val abnormalRootCount: Int,
        /** 有几条边的父子角色相同（修复结果里报告用）。 */
        val brokenEdgeCount: Int,
        /** 修完的当前路径：从根到叶子。要写进 `selectedChildId` 与 `current_message_id`。 */
        val currentPath: List<Int>,
    ) {
        fun parentOf(index: Int): Int? = parents[index]

        fun selectedChildOf(index: Int): Int? = selectedChild[index]

        fun parents(): List<Int?> = parents
    }

    /**
     * 宽容修复：悬空 / 自指 / 成环的父指针就地断开（当根），其余原样保留。
     *
     * 给「怎么都修不出合法树」的那一类会话兜底：导入端宁可留一个孤儿根（消息一条不丢、界面看得见），
     * 也不整份拒收。导出端遇到这类会话会跳过并在结果里报原因，因为包里出现非提问根就被读取端拒收。
     */
    fun tolerantLinks(roles: List<String>, parents: List<Int?>): List<Int?> = sanitize(roles, parents)

    /**
     * 顺着「选中哪个子节点」走到末端，返回现有路径的末条下标。三处都要用它：
     * 导出算 `current_message_id`、老库修复判断该保留哪条分支、导入兜底。
     *
     * 根怎么定：恰好一个根就是它；多根时取唯一一个被选中过子节点的根
     * ——导入时只有当前路径沿途的节点才会写 `selectedChildId`；连这个都选不出来时退回第一个根，
     * 宁可给一个确定的答案也不猜。每一步优先走 `selectedChildId`，没有记录时走最后一个子节点。
     */
    fun currentLeafIndex(selectedChild: List<Int?>, parents: List<Int?>): Int? {
        if (parents.isEmpty() || selectedChild.size != parents.size) return null
        val children = HashMap<Int, MutableList<Int>>(parents.size * 2)
        val roots = ArrayList<Int>()
        for (index in parents.indices) {
            val parent = parents[index]
            if (parent == null) roots += index else children.getOrPut(parent) { ArrayList(2) } += index
        }
        val root = when {
            roots.size == 1 -> roots.first()
            roots.isEmpty() -> parents.lastIndex
            else -> roots.firstOrNull { selectedChild[it] != null } ?: roots.first()
        }
        var current = root
        val seen = HashSet<Int>(parents.size * 2)
        while (seen.add(current)) {
            val next = selectedChild[current]?.takeIf { children[current]?.contains(it) == true }
                ?: children[current]?.lastOrNull()
                ?: break
            current = next
        }
        return current
    }

    /**
     * 判定一条会话要不要修、怎么修。
     *
     * @param roles 每条消息的角色，只接受 [USER] / [ASSISTANT]
     * @param times 每条消息的时间（毫秒）：只用来判断相邻一对是不是「回答早于提问」
     * @param parents 现有的父（下标），根为 null；悬空 / 越界 / 自指一律当根处理
     * @param archiveParents 归档父（下标）；会话里没有归档编号时整列传 null
     * @param currentLeaf 现在这条路径的末端（下标）；不知道就传 null。修完尽量保留它当初的选择
     * @return null = 现状合法、不用改；非 null = 修好的父指针与当前路径
     */
    fun plan(
        roles: List<String>,
        times: List<Long>,
        parents: List<Int?>,
        archiveParents: List<Int?>?,
        currentLeaf: Int?,
    ): Plan? {
        if (roles.isEmpty()) return null
        if (parents.size != roles.size) return null
        if (isLegal(roles, parents)) return null

        val restored = archiveParents?.let { sanitize(roles, it) }
        if (restored != null && isLegal(roles, restored)) {
            return build(roles, restored, currentLeaf, parents, Source.ARCHIVE)
        }
        // 先看「数组顺序本身就是一条合法链」：线性老数据（父指针全空、顺序是对的）走这条，
        // 一个字段都不该被换位置。这一步不能省——本机新建的会话里，每条回答的时间戳也早于
        // 「下一条提问」1 毫秒，如果直接交给下面的倒挂对交换，会把本来正确的「问, 答」对也换掉。
        val plain = chainOf(roles.indices.toList())
        if (isLegal(roles, plain)) {
            return build(roles, plain, currentLeaf, parents, Source.ORDER)
        }
        val chained = chainOf(repairOrder(roles, times))
        if (isLegal(roles, chained)) {
            return build(roles, chained, currentLeaf, parents, Source.ORDER)
        }
        return null
    }

    /**
     * 一条会话的树是否合法（与归档读取端的三条硬不变量一致）：
     *  1. 每个根都是提问（USER）；
     *  2. 每条边两端角色交替（提问下面只能是回答，反之亦然）；
     *  3. 没有环（顺着父指针一定走得到根）。
     *
     * `parent_id < id` 不在这里判：编号是写归档时按「父先」重排出来的，天然成立；
     * 读取端拿到的编号是否升序由 `checkSessionTree` 单独看。
     */
    fun isLegal(roles: List<String>, parents: List<Int?>): Boolean {
        for (index in roles.indices) {
            val parent = parents[index]
            if (parent == null) {
                if (roles[index] != USER) return false
            } else {
                if (parent !in roles.indices || parent == index) return false
                if (roles[parent] == roles[index]) return false
            }
        }
        return !hasCycle(parents)
    }

    /** 一条会话里「根不是提问」的根数 + 角色相同的边数：只用来报告修了多少。 */
    fun brokenCounts(roles: List<String>, parents: List<Int?>): Int {
        var broken = 0
        for (index in roles.indices) {
            val parent = parents[index]
            if (parent == null) {
                if (roles[index] != USER) broken++
            } else if (parent in roles.indices && parent != index && roles[parent] == roles[index]) {
                broken++
            }
        }
        return broken
    }

    /**
     * 顺序修复：从左到右扫一遍，遇到「回答, 提问」相邻且回答时间更早，就把这一对换回来。
     *
     * 只为「顺序本身就是非法链」的数据准备（[plan] 已经先试过原顺序，合法的根本走不到这里）：
     * 倒挂是时间戳先落在回答上造成的，之后按时间串链就必然把「回答, 提问」摆成相邻的一对。
     * 同角色相邻（`A, A`）不用单独处理：它们是另一个倒挂对拆开后的产物，扫到那一对时会被一起换回来。
     *
     * 注意不能拿这条规则去「顺手修」本来正确的数据：本机新建的会话里，每条回答的时间戳也早于
     * **下一条提问** 1 毫秒左右，直接套用会把 `问, 答` 正确的一对也换掉（测试样本里有两份
     * 父指针全空的线性会话就是这么被换坏的）。所以 [plan] 里「原顺序」这一关必须先过。
     */
    private fun repairOrder(roles: List<String>, times: List<Long>): List<Int> {
        val order = ArrayList<Int>(roles.size)
        var index = 0
        while (index < roles.size) {
            val next = index + 1
            val inverted = next < roles.size &&
                roles[index] == ASSISTANT && roles[next] == USER &&
                times[index] < times[next]
            if (inverted) {
                order += next
                order += index
                index += 2
            } else {
                order += index
                index++
            }
        }
        return order
    }

    /** 顺序 → 父指针：每条挂在它前一条下面，第一条为根。 */
    private fun chainOf(order: List<Int>): List<Int?> {
        val parents = arrayOfNulls<Int>(order.size)
        for (position in 1 until order.size) {
            parents[order[position]] = order[position - 1]
        }
        return parents.toList()
    }

    /** 悬空 / 越界 / 自指的父指针当根；成环时断开环上编号最小的那个节点（让它当根）。 */
    private fun sanitize(roles: List<String>, parents: List<Int?>): List<Int?> {
        val fixed = parents.mapIndexed { index, parent ->
            parent?.takeIf { it in roles.indices && it != index }
        }.toMutableList()
        // 父指针只有一条出口，顺着走一遍就能把环整段找出来；断环只断一次，别把环下游的边也改掉。
        val state = IntArray(roles.size) // 0 未访问 / 1 在本次栈上 / 2 已确认
        for (start in roles.indices) {
            if (state[start] != 0) continue
            val stack = ArrayList<Int>(8)
            var cursor: Int? = start
            while (cursor != null && state[cursor] == 0) {
                state[cursor] = 1
                stack += cursor
                cursor = fixed[cursor]
            }
            if (cursor != null && state[cursor] == 1) {
                val cycle = stack.subList(stack.indexOf(cursor), stack.size)
                fixed[cycle.min()] = null
            }
            stack.forEach { state[it] = 2 }
        }
        return fixed
    }

    private fun hasCycleAt(parents: List<Int?>, start: Int): Boolean {
        val seen = HashSet<Int>(8)
        var cursor: Int? = start
        while (cursor != null) {
            if (!seen.add(cursor)) return true
            cursor = parents[cursor]
        }
        return false
    }

    private fun hasCycle(parents: List<Int?>): Boolean {
        for (start in parents.indices) {
            if (hasCycleAt(parents, start)) return true
        }
        return false
    }

    /**
     * 组装结果：父指针已经合法，剩下要算出「当前路径」。
     *
     * 路径怎么走：从根开始，每一步优先走**旧路径当初选中的那个子节点**（它还在新树里的话），
     * 没有就取最后一个子节点。旧路径的叶子常常不是新路径的叶子——例如脏链 `U, A, A, U`
     * 换完是 `U, A, U, A`，旧链末尾那条提问后面还挂着它的回答；只保叶子会把回答挤到路径外，
     * 所以这里按「旧路径的每一步选择」走，走到底为止。
     */
    private fun build(
        roles: List<String>,
        parents: List<Int?>,
        currentLeaf: Int?,
        oldParents: List<Int?>,
        source: Source,
    ): Plan {
        val children = HashMap<Int, MutableList<Int>>(roles.size * 2)
        roles.indices.forEach { index ->
            parents[index]?.let { parent -> children.getOrPut(parent) { ArrayList(2) } += index }
        }
        val oldPath = pathOf(oldParents, currentLeaf, roles.size)
        val oldNext = HashMap<Int, Int>(oldPath.size)
        oldPath.zipWithNext { parent, child -> oldNext[parent] = child }

        val roots = roles.indices.filter { parents[it] == null }
        val root = oldPath.firstOrNull { parents[it] == null } ?: roots.firstOrNull()
        val path = ArrayList<Int>(roles.size)
        if (root != null) {
            val seen = HashSet<Int>(roles.size * 2)
            var cursor: Int? = root
            while (cursor != null && seen.add(cursor)) {
                path += cursor
                val kids = children[cursor] ?: break
                cursor = oldNext[cursor]?.takeIf { kids.contains(it) } ?: kids.lastOrNull()
            }
        }
        val selected = arrayOfNulls<Int>(roles.size)
        path.zipWithNext { parent, child -> selected[parent] = child }
        return Plan(
            parents = parents,
            selectedChild = selected.toList(),
            source = source,
            abnormalRootCount = countAbnormalRoots(roles, oldParents),
            brokenEdgeCount = countBrokenEdges(roles, oldParents),
            currentPath = path,
        )
    }

    /** 顺着父指针从 [leaf] 往上走到根，再反过来：`root → … → leaf`。 */
    private fun pathOf(parents: List<Int?>, leaf: Int?, size: Int): List<Int> {
        if (leaf == null || leaf !in 0 until size) return emptyList()
        val path = ArrayList<Int>(size)
        val seen = HashSet<Int>(size * 2)
        var cursor: Int? = leaf
        while (cursor != null) {
            if (!seen.add(cursor)) break
            path += cursor
            cursor = parents[cursor]?.takeIf { it in 0 until size }
        }
        path.reverse()
        return path
    }

    private fun countAbnormalRoots(roles: List<String>, parents: List<Int?>): Int =
        roles.indices.count { parents[it] == null && roles[it] != USER }

    private fun countBrokenEdges(roles: List<String>, parents: List<Int?>): Int =
        roles.indices.count { index ->
            val parent = parents[index]
            parent != null && parent in roles.indices && parent != index && roles[parent] == roles[index]
        }
}
