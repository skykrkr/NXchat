package com.namezx.nxchat.data

import com.namezx.nxchat.data.db.MessageEntity

/**
 * 消息树（多版本 / 分支）的纯函数层。
 *
 * 这份实现是上游网页前端 `src/services/chat/branches.ts`（117 行，五个函数）的逐条移植，
 * 数据形状也对齐它：每个节点记 `parentId`（父）与 `selectedChildId`（当前选中哪个子节点）。
 * 界面展示的对话 = 从根沿 `selectedChildId` 走到 null 的那条**路径**，不是整张消息表；
 * 重新生成 = 在同一个父下再挂一个兄弟节点，并把父的 `selectedChildId` 挪过去。
 *
 * 函数对照（左：本文件，右：TS）：
 *
 * | Kotlin | TypeScript | 作用 |
 * |---|---|---|
 * | [MessageTree.normalize] | `normalizeSession`（branches.ts:4-15） | 线性老数据先串成单链 |
 * | [MessageTree.visiblePath] | `getVisibleMessages`（:18-35） | 当前路径 |
 * | [MessageTree.versions] | `buildMessageVersions`（:40-74） | 每个节点的兄弟列表 + 自己的序号 |
 * | [MessageTree.appendBranch] | `appendBranch`（:77-101） | 挂新分支并选中它 |
 * | [MessageTree.selectVersion] | `selectVersion`（:104-117） | 切版本，只允许切当前路径上的节点 |
 * | [MessageTree.leafId] | `toArchive.ts:258-264` 的取值方式 | 当前路径末端 = 导出的 current_message_id |
 * | [MessageTree.fromMessages] | 无（TS 的 `rootMessageId` 存在会话上） | 从库里的一批消息装成树 |
 * | [MessageTree.selectSibling] | 无（UI 里 `onSelect(index ± 1)`） | 左右箭头用：按相对位置切 |
 * | [MessageTree.withRoot] | 无（网页端切根只在视图层换根，不落库） | 内存里换当前根，路径从该根往下算 |
 *
 * 多根会话（同一会话里有不止一条 `parentId == null` 的根）不是「两条对话」：口径是
 * **只显示 `current_message_id` 回溯到的那一条链**，根不是独立字段，而是「叶子属于哪条根」。
 * 这里照同一个口径：[visiblePath] 能拿到叶子就沿 `parentId` 上溯，拿不到就按规则 R 选一条链，
 * **任何形状下都不返回整张表**（整张表会把两条根并排画出来，还会被当成上下文发给模型）。
 * 界面上「切根」用 [withRoot] 在内存里换一条链：官方切根不落库，重开回到最新根。
 *
 * 刻意没有做的事：
 *  - 不改 `sessions` 表加「当前消息」列：单一指针只记得一条路径，切回旧分支会丢掉它内部的深层选择
 *    导出的 `current_message_id` 用 [leafId] 现算。
 *    多根时「当前根」由 [fromMessages] 在内存里现算（规则 R）；用户手动切根用 [withRoot] 覆盖，
 *    同样只在内存里，没有跨重启能力（官方行为就是如此）。
 *  - 不在这一层读写数据库：这里是纯函数，落库在 `ChatRepository`，界面在 `ui/`。
 *
 * 排序约定：所有函数的输入必须是**同一个稳定顺序**（`ordinal ASC, createdAt ASC, id ASC`，
 * 见 `MessageOrder`，与 `MessageDao.listBySession` 一致）。
 * ordinal 为主而不是时间为主：官方归档的 `inserted_at` 有一半以上的会话与数组顺序相反，
 * 按时间排会把回答排到它回答的提问前面。兄弟版本的「n / m」序号就是这个顺序里的位置，换一个顺序序号就变了。
 */
data class MessageTree(
    /** 整张消息表（一个会话的全部节点，含不在当前路径上的分支）。 */
    val messages: List<MessageEntity>,
    /**
     * 当前路径的根节点 id；null = 还没规范化（老数据/新会话），此时 [normalize] 会按线性顺序串链。
     * 对应 TS `Session.rootMessageId`（`undefined` 与 `null` 在那边区分「没规范化」与「空会话」，
     * 这里合成一个 null：空会话本来就走到 `messages` 为空，行为一致）。
     */
    val rootMessageId: String?,
    /**
     * 已知的「当前消息」（叶子，官方 `current_message_id`）——见 [fromMessages] 的同名参数。
     *
     * 非空时 [visiblePath] **只走它的祖先链**：显式给了叶子就按它定位，不按 `selectedChildId` 重新猜。
     * 多根会话的默认路径不把规则 R 的叶子写进这里：规则 R 只用来选默认根，根内路径仍按
     * `selectedChildId` 走（见 [fromMessages]），否则版本切换会失效。
     * 唯一会由推导写入这里的兜底是「默认根没有任何可用的选中子节点」（导入的旧根只沿当前路径写选中关系）。
     * [selectVersion] 与 [appendBranch] 会把它清空：那两步改的是「选中哪条子节点」，
     * 叶子本来就该按 `selectedChildId` 重新现算，留着旧叶子会让切换看起来没反应。
     */
    val currentLeafId: String? = null,
) {

    /** 当前路径末端（界面上最后一条）。空会话为 null。 */
    val leafId: String? get() = visiblePath().lastOrNull()?.id

    /**
     * 线性数据 → 单链，对应 `normalizeSession`。
     *
     * 触发条件是 [rootMessageId] 为 null：导入的老归档、迁移前的 v5 数据都只有
     * `ORDER BY ordinal, createdAt, id` 这一条直线，没有任何父子信息。
     * 已经在树上（`rootMessageId` 有值）时原样返回，不重复串链。
     */
    fun normalize(): MessageTree {
        if (rootMessageId != null) return this
        val first = messages.firstOrNull()?.id ?: return this
        return MessageTree(
            messages = messages.mapIndexed { index, message ->
                message.copy(
                    parentId = messages.getOrNull(index - 1)?.id,
                    selectedChildId = messages.getOrNull(index + 1)?.id,
                )
            },
            rootMessageId = first,
            currentLeafId = null,
        )
    }

    /**
     * 当前路径，对应 `getVisibleMessages`。**任何消息树形状下都只有一条链**。
     *
     * 三条来源，前一条不成立才看下一条：
     *  1. [currentLeafId]：沿 `parentId` 上溯到它自己的根，再正序返回。显式给了叶子时走这条
     *     （导出的 `current_message_id` 对应的祖先链）；也是默认根没有选中子节点时的兜底。
     *  2. [rootMessageId]：从根沿 `selectedChildId` 向下。多根会话默认根按规则 R 选，
     *     根内路径与版本切换（改父节点的选中子节点）都走这条；单根会话同样走这条。
     *  3. 兜底：稳定顺序最后一条消息（= `ordinal` 最大）上溯。多根又给不出叶子时，
     *     宁可只显示这一条链，也不许把两条根并排显示。
     *
     * **绝不返回整张表**：以前 `rootMessageId == null` 时 `return messages`，多根会话会画出两段对话，
     * 而且 `ChatRepository.currentPath()` 会把这些消息全发给模型（上下文污染）。
     *
     * 访问过的节点记进 `visited`：`selectedChildId` / `parentId` 万一成环（坏数据、手工改库），
     * 这里停下来而不是死循环——界面宁可少一条，不许卡死。
     */
    fun visiblePath(): List<MessageEntity> {
        if (messages.isEmpty()) return emptyList()
        val byId = messages.associateBy { it.id }
        chainUp(currentLeafId, byId)?.let { return it }
        rootMessageId?.let { root -> chainDown(root, byId)?.let { return it } }
        return chainUp(messages.last().id, byId) ?: emptyList()
    }

    /**
     * 每个节点的兄弟版本信息，对应 `buildMessageVersions`。
     *
     * 分组键是父节点 id（根节点们归一组）：同一父下的多条 assistant 就是「重新生成出来的 n 个版本」，
     * 同一父下的多条 user 就是「重发/编辑出来的提问分支」，两者在数据结构上是同一套机制，
     * 只是角色不同（历史数据里也是这样）。
     *
     * [previous] 是上一轮的结果：内容没变时**原对象原样返回**（TS 用同一个技巧避免流式正文更新时
     * 把整段历史消息重绘一遍）。Kotlin 这边没有 React 的引用相等预算，但留着这一条是为了
     * 以后的 Compose 侧能用引用相等做 `remember` 的 key，行为与官方保持同一套。
     */
    fun versions(previous: Map<String, MessageVersions> = emptyMap()): Map<String, MessageVersions> {
        val groups = LinkedHashMap<String?, MutableList<String>>()
        val linear = rootMessageId == null
        for (message in messages) {
            // 没规范化时每条消息自成一组（版本数恒为 1），与 TS 的 key 取 message.id 一致
            val key = if (linear) message.id else message.parentId
            val ids = groups[key]
            if (ids != null) ids += message.id else groups[key] = mutableListOf(message.id)
        }

        val versions = HashMap<String, MessageVersions>(messages.size)
        var unchanged = previous.size == messages.size
        for (ids in groups.values) {
            val cachedIds = previous[ids.first()]?.ids
            val stableIds = if (cachedIds != null && cachedIds.size == ids.size &&
                cachedIds.indices.all { cachedIds[it] == ids[it] }
            ) {
                cachedIds
            } else {
                ids.toList()
            }
            ids.forEachIndexed { index, id ->
                val cached = previous[id]
                val version = if (cached !== null && cached.ids === stableIds && cached.index == index) {
                    cached
                } else {
                    MessageVersions(stableIds, index)
                }
                versions[id] = version
                if (version !== cached) unchanged = false
            }
        }
        return if (unchanged) previous else versions
    }

    /**
     * 把新消息挂到 [parentId] 底下，并让父节点选中它——对应 `appendBranch`。
     *
     * 语义两条：
     *  1. 原节点与它原来的后续**一个字都不动**（老的回答版本仍在表里，切回去就能看）；
     *  2. 新加的这条**自动成为当前**（父的 `selectedChildId` 指向它）。
     * 因此「重新生成」只要传「同父、新 id 的 assistant」进来，就自然变成多版本里的最新一个。
     *
     * [parentId] 为 null 表示新消息是新的根（空会话的第一条提问）。
     * 一批消息时按顺序串成链：第一条挂在 [parentId] 下，其余各挂前一条。
     */
    fun appendBranch(parentId: String?, newMessages: List<MessageEntity>): MessageTree {
        val session = normalize()
        val first = newMessages.firstOrNull() ?: return session
        return MessageTree(
            messages = session.messages.map { message ->
                if (message.id == parentId) message.copy(selectedChildId = first.id) else message
            } + newMessages.mapIndexed { index, message ->
                message.copy(
                    parentId = newMessages.getOrNull(index - 1)?.id ?: parentId,
                    selectedChildId = newMessages.getOrNull(index + 1)?.id,
                )
            },
            rootMessageId = if (parentId == null) first.id else session.rootMessageId,
            // 新消息成为父节点选中的子节点，叶子由 selectedChildId 链重新现算；旧叶子留着会把新行挡在路径外
            currentLeafId = null,
        )
    }

    /** 单条版本的 [appendBranch]：`send` / `regenerate` 最常见的形态。 */
    fun appendBranch(parentId: String?, newMessage: MessageEntity): MessageTree =
        appendBranch(parentId, listOf(newMessage))

    /**
     * 切换到 [messageId] 这条版本——对应 `selectVersion`。
     *
     * 只允许切**当前路径上某个节点的兄弟**：`message.parentId` 必须在当前路径上出现过。
     * 否则返回原树（TS 同样 `return original`）：切到一条看不见的分支上，用户会觉得「点了没反应」，
     * 而且会把当前路径换成一条他根本没走到过的链。
     *
     * 切完只改父节点的一个字段，其余节点（包括那条分支自己记住的后续选择）原样保留，
     * 所以「切走再切回」时深层选择会自动恢复。
     */
    fun selectVersion(messageId: String): MessageTree {
        val session = normalize()
        val message = session.messages.firstOrNull { it.id == messageId } ?: return this
        if (session.visiblePath().none { it.parentId == message.parentId }) return this
        return MessageTree(
            messages = session.messages.map { item ->
                if (item.id == message.parentId) item.copy(selectedChildId = message.id) else item
            },
            rootMessageId = if (message.parentId == null) message.id else session.rootMessageId,
            // 切版本改的就是「选中哪条子节点」，叶子必须跟着 selectedChildId 重新现算，不能沿用旧叶子
            currentLeafId = null,
        )
    }

    /**
     * 用 [rootId] 覆盖「当前根」——**只在内存里生效**，一行都不改。
     *
     * 多根会话的口径是「会话库只存叶子 `current_message_id`，切根不落库」，
     * 本仓库也没有这一列；界面上切根就走这里：把根换成 [rootId]，
     * [visiblePath] 随即走第 2 条来源（从根沿 `selectedChildId` 向下的一条单链），
     * 与官方「切根 = 整段对话换成另一条链」同形，退出会话再进／重开 App 自然回到默认根。
     *
     * **落地形状的两种可能**（都仍然只走 [visiblePath]，不另算路径）：
     *  - 沿途记着 `selectedChildId`（上游活库就是这样，每一步都由 `appendBranch` 写）→ 正常向下走；
     *  - 一个子节点都没选中（导入的归档只沿**当前路径**写这两列，旧根那条链是空的）→
     *    退回规则 R 的子树版：在这条根的子树里取稳定顺序最后一条，沿 `parentId` 上溯（[chainUp]）。
     *    否则切到旧根只会看见那条提问一条，而切回来又是整段，观感上像坏了。
     *
     * 三种情况原样返回（覆盖被忽略，路径仍按默认规则算）：
     *  - [rootId] 为 null（没有覆盖）；
     *  - [rootId] 等于 [rootMessageId]：不需要包装，保持叶子链那条默认口径；
     *  - [rootId] 不是本会话的根（表里没有，或它有 `parentId`）：坏数据／刚切了会话，
     *    宁可回到默认链，也不许给出空路径。
     */
    fun withRoot(rootId: String?): MessageTree {
        if (rootId == null || rootId == rootMessageId) return this
        if (messages.none { it.id == rootId && it.parentId == null }) return this
        val byId = messages.associateBy { it.id }
        val down = chainDown(rootId, byId)
        if (down != null && down.size > 1) return MessageTree(messages, rootId, currentLeafId = null)
        // 这条根没有「选中的子节点」可走：取它子树里 ordinal 最大的那条，上溯成一条链
        val leaf = messages.lastOrNull { chainUp(it.id, byId)?.firstOrNull()?.id == rootId } ?: return this
        return MessageTree(messages, rootId, currentLeafId = leaf.id)
    }

    /**
     * 按相对位置切版本（界面的左右箭头：`onSelect(index - 1)` / `onSelect(index + 1)`）。
     * 越界时原样返回，对应官方 `enabled = index > 0` / `index < total - 1` 的禁用条件。
     */
    fun selectSibling(messageId: String, delta: Int): MessageTree {
        val session = normalize()
        val versions = session.versions()[messageId] ?: return this
        val target = versions.index + delta
        if (target !in versions.ids.indices) return this
        return session.selectVersion(versions.ids[target])
    }

    companion object {
        /**
         * 从库里的一批消息装成树（[messages] 必须已是稳定顺序：`ordinal ASC, createdAt ASC, id ASC`）。
         *
         * 「当前路径走哪条根」的推导顺序：
         *  1. [currentLeafId] 有效（这条消息真的在 [messages] 里）→ 当前路径 = 它的祖先链，
         *     根也由这条链唯一决定。归档 schema 只存 `current_message_id`，
         *     根是「叶子属于哪条根」，没有独立的根字段。
         *  2. [currentLeafId] 缺失或失效（指向不存在 / 已删的行）→ 恰好一条根就用它。
         *  3. 多根 → **规则 R** 只用来选默认根：取 `ordinal` 最大的那条消息，
         *     沿 `parentId` 上溯到它自己的根；**根内的路径仍按 `selectedChildId` 向下**
         *     （[visiblePath] 第 2 条来源），版本切换才会生效。只有这条根沿 `selectedChildId`
         *     走不出一跳（导入的旧根只沿当前路径写选中关系）时，才退回叶子（规则 R 的那条消息）
         *     的祖先链兜底，避免默认根只显示一条提问。
         *     依据：归档里 `current_message_id` 通常落在最新那条链上，新根链上的 id 更大。
         *     这是**形状推断而不是语义保证**（用户切到旧根后再没发消息，
         *     两者就会分叉），要跨重启记住当前根得加列，那是另一步。
         *  4. 一条根都没有（成环 / 脏数据）→ null，路径由 [visiblePath] 的兜底链给出。
         *
         * 为什么不再「根不唯一 → 返回 null」：null 会让 [visiblePath] 退化返回整张表，
         * 多根会话于是把两段对话并排画出来，发送与重新生成的上下文还会把两条根一起发给模型
         * （「上下文污染」，导入带多根的包就会触发）。宁可只显示一条链。
         *
         * [currentLeafId] 只在「归档 / 库里真的存了当前消息」时有值：本仓库 `sessions` 没有这一列，
         * 所以 App 里通常传 null，多根会话走规则 R。
         */
        fun fromMessages(messages: List<MessageEntity>, currentLeafId: String? = null): MessageTree {
            if (messages.isEmpty()) return MessageTree(emptyList(), null)
            val byId = messages.associateBy { it.id }
            if (currentLeafId != null) {
                val chain = chainUp(currentLeafId, byId)
                if (chain != null) {
                    return MessageTree(messages, chain.firstOrNull()?.id, currentLeafId)
                }
                // 叶子失效：当作没给，往下走规则推导；绝不退化成整张表
            }
            val roots = messages.filter { it.parentId == null }
            roots.singleOrNull()?.let { return MessageTree(messages, it.id) }
            if (roots.size < 2) return MessageTree(messages, null)
            // 所有行都没有父指针 = 迁移前的线性老数据（每条看起来都像根），交给 [normalize] 串成单链
            if (messages.none { it.parentId != null }) return MessageTree(messages, null)
            // 规则 R：稳定顺序的最后一条（ordinal 最大）上溯到它自己的根
            val leaf = messages.maxWithOrNull(compareBy<MessageEntity>({ it.ordinal }, { it.createdAt }, { it.id }))
                ?: return MessageTree(messages, null)
            val chain = chainUp(leaf.id, byId) ?: return MessageTree(messages, null)
            val rootId = chain.firstOrNull()?.id
            // 默认根由规则 R 选；根内路径交给 selectedChildId，版本切换才能生效
            val down = rootId?.let { chainDown(it, byId) }
            if (down != null && down.size > 1) return MessageTree(messages, rootId)
            // 根沿 selectedChildId 走不出去（导入的旧根没写选中子节点）：退回规则 R 叶子的祖先链
            if (rootId == null || leaf.id == rootId) return MessageTree(messages, rootId)
            return MessageTree(messages, rootId, leaf.id)
        }
    }
}

/**
 * 从 [leafId] 沿 `parentId` 上溯，返回「根在前、叶在后」的那条链；叶子不在表里时返回 null。
 *
 * 父指针指向一条不存在的行时停在它自己能到达的最高那条（脏数据里仍然给出确定答案，不抛异常）；
 * 成环时靠 [visited] 停下，不会死循环。
 */
private fun chainUp(leafId: String?, byId: Map<String, MessageEntity>): List<MessageEntity>? {
    var current = leafId?.let { byId[it] } ?: return null
    val visited = HashSet<String>()
    val reversed = ArrayList<MessageEntity>()
    while (visited.add(current.id)) {
        reversed += current
        current = current.parentId?.let { byId[it] } ?: break
    }
    return reversed.asReversed()
}

/** 从 [rootId] 沿 `selectedChildId` 向下；根不在表里时返回 null。成环时靠 [visited] 停下。 */
private fun chainDown(rootId: String, byId: Map<String, MessageEntity>): List<MessageEntity>? {
    var current = byId[rootId] ?: return null
    val visited = HashSet<String>()
    val path = ArrayList<MessageEntity>()
    while (visited.add(current.id)) {
        path += current
        current = current.selectedChildId?.let { byId[it] } ?: break
    }
    return path
}

/**
 * 一个节点的版本信息，对应 TS 的 `MessageVersions`（`{ ids, index }`）。
 *
 * [index] 是 0 基（与 `BranchSwitcher` 的 `onSelect(index)` 一致）；界面显示用 [display]，
 * 用户看到的是「2 / 3」这种 1 基写法。
 */
data class MessageVersions(val ids: List<String>, val index: Int) {
    val count: Int get() = ids.size

    /** 「第 index+1 个 / 共 count 个」；照上游 `BranchSwitcher.tsx:28-55` 的 `{index + 1} / {ids.length}`。 */
    val display: String get() = "${index + 1} / $count"

    /** 版本数 ≤ 1 时整块不显示（官方 `if (ids.length <= 1) return null`）。 */
    val switchable: Boolean get() = ids.size > 1
}
