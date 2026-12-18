package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.MessageTree
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus

/**
 * 测什么：`重新生成 = 新兄弟版本` 这条语义在 ViewModel 那一层的落库计划
 * （[planSend] / [planRegenerate] / [contextMessages] / [messageTreeOf]）。
 *
 * 为什么在纯函数上测而不是跑 Room：这些函数的输出就是「要写哪些行、父挂在谁底下、上下文截到哪」，
 * 是这次改动里唯一容易写错的部分；数据库那一步只是照单子写行（`ChatRepository.appendBranch`）。
 * 用例里的 [applyTurn] 按 `appendBranch` 的语义把计划落成行，所以断言的对象与真实库里的行一致。
 *
 * 判据（S3/S4）：
 *  - 老回答一个字都不动，新回答成为父节点当前选中的子节点；
 *  - 连点 n 次 = 该提问下 n+1 条回答，失败/中断的版本同样占位（17 次里 16 条 TIMEOUT）；
 *  - 发给模型的是当前分支、截到本轮提问为止，别的版本不许进上下文；
 *  - 发送时新提问挂在当前路径末端（切到旧版本再提问就是分叉）。
 */
class ChatBranchPlanTest {

    private val session = "session-1"

    /** 递增时间戳：库里的顺序就是这个顺序（`createdAt ASC, ordinal ASC, id ASC`）。 */
    private var clock = 0L

    private fun message(
        id: String,
        role: String,
        parentId: String? = null,
        selectedChildId: String? = null,
        text: String = "正文-$id",
        status: String = MessageStatus.FINISHED,
    ) = MessageEntity(
        id = id,
        sessionId = session,
        role = role,
        text = text,
        createdAt = ++clock,
        status = status,
        parentId = parentId,
        selectedChildId = selectedChildId,
    )

    /**
     * 按 `ChatRepository.appendBranch` 的语义落库：写新行、父节点改选新来的那条。
     * 用 [MessageTree.appendBranch] 而不是自己拼，是为了让断言跑在与生产同一套函数上。
     */
    private fun applyTurn(rows: MutableList<MessageEntity>, plan: TurnPlan) {
        val next = messageTreeOf(rows).appendBranch(plan.parentId, plan.newMessages)
        rows.clear()
        rows += next.messages
    }

    /** 收尾时写状态（`persistFinal` 干的事）：只改状态，一行都不删。 */
    private fun MutableList<MessageEntity>.setStatus(id: String, status: String) {
        val index = indexOfFirst { it.id == id }
        this[index] = this[index].copy(status = status)
    }

    private fun ids(rows: List<MessageEntity>) = rows.map { it.id }

    /** 起一个「一个提问 + 一条回答」的会话。 */
    private fun startConversation(question: String = "第一个问题", answer: String = "原回答"):
        MutableList<MessageEntity> {
        val rows = mutableListOf<MessageEntity>()
        applyTurn(rows, planSend(rows, message("q1", "user", text = question), message("a1", "assistant", text = answer)))
        return rows
    }

    // ---------- ① 两次重新生成 → 三条回答，选中最新 ----------

    @Test
    fun 连做两次重新生成_同一提问下三条助手消息_选中最新那条() {
        val rows = startConversation()
        applyTurn(rows, planRegenerate(rows, message("a2", "assistant", text = "第二版"))!!)
        applyTurn(rows, planRegenerate(rows, message("a3", "assistant", text = "第三版"))!!)

        // 同一提问下三条助手消息（原始 + 两次重生成），全表也就这三条，没有多出来的行
        assertEquals(listOf("a1", "a2", "a3"), ids(rows.filter { it.parentId == "q1" }))
        assertEquals(3, rows.count { it.role == "assistant" })

        // 父提问选中最新那条：界面上的当前分支 = 提问 + 第三版
        assertEquals("a3", rows.first { it.id == "q1" }.selectedChildId)
        val tree = messageTreeOf(rows)
        assertEquals(listOf("q1", "a3"), ids(tree.visiblePath()))
        assertEquals("a3", tree.leafId)

        // 版本号：老的是 1 / 3，当前是 3 / 3
        val versions = tree.versions()
        assertEquals("1 / 3", versions["a1"]!!.display)
        assertEquals("2 / 3", versions["a2"]!!.display)
        assertEquals("3 / 3", versions["a3"]!!.display)

        // 老回答一个字都没动：正文与状态原样（不是被清空重跑）
        assertEquals("原回答", rows.first { it.id == "a1" }.text)
        assertEquals(MessageStatus.FINISHED, rows.first { it.id == "a1" }.status)
    }

    // ---------- ② 当前路径不被别的版本污染 / 上下文只走当前分支 ----------

    @Test
    fun 当前路径与上下文都只走当前分支_别的版本不进来() {
        val rows = startConversation()
        val plan2 = planRegenerate(rows, message("a2", "assistant"))!!
        // 第 2 个版本的上下文 = 提问本身（截到 target 那条提问为止），老回答不在里面
        assertEquals(listOf("q1"), ids(plan2.history))
        applyTurn(rows, plan2)

        val plan3 = planRegenerate(rows, message("a3", "assistant"))!!
        assertEquals(listOf("q1"), ids(plan3.history))
        applyTurn(rows, plan3)

        // 路径上没有 a1 / a2：它们还在库里，但不在当前分支上
        val path = messageTreeOf(rows).visiblePath()
        assertEquals(listOf("q1", "a3"), ids(path))
        assertTrue(path.none { it.id == "a1" || it.id == "a2" })

        // 再发一轮提问：上下文 = 当前分支（提问 + 当前回答）+ 新提问
        val plan4 = planSend(rows, message("q2", "user", text = "追问"), message("a4", "assistant"))
        assertEquals(listOf("q1", "a3", "q2"), ids(plan4.history))
        assertFalse(plan4.history.any { it.id == "a1" || it.id == "a2" })

        // 过滤之后真正发给模型的就是这三条
        assertEquals(listOf("q1", "a3", "q2"), ids(contextMessages(plan4.history, emptySet())))
        // 新提问挂在当前路径末端（= 分叉点由当前选择决定）
        assertEquals("a3", plan4.parentId)
    }

    @Test
    fun 重新生成请求历史_本轮提问原样不改写() {
        val question = "请解释一下这个问题。\n"
        val rows = startConversation(question = question)
        val plan = planRegenerate(rows, message("a2", "assistant"))!!

        // 请求历史最后一条就是本轮提问原文：不追加任何风格/语气指令，前面历史也不动
        assertEquals(listOf("q1"), ids(plan.history))
        assertEquals(question, plan.history.last().text)
        // 过滤后真正发给模型的上下文同样保持原样
        val sent = contextMessages(plan.history, emptySet())
        assertEquals(listOf("q1"), ids(sent))
        assertEquals(question, sent.single().text)
    }

    @Test
    fun 上下文过滤_半截回答与空正文不进_但挂附件的空提问要进() {
        val rows = listOf(
            MessageEntity("q1", session, "user", "问", createdAt = 1),
            MessageEntity("a1", session, "assistant", "半截", createdAt = 2, status = MessageStatus.INCOMPLETE),
            MessageEntity("q2", session, "user", "", createdAt = 3),
            MessageEntity("a2", session, "assistant", "答", createdAt = 4),
        )
        // 空正文的用户消息只有「挂了附件」才保留：图片本身就是输入内容
        assertEquals(listOf("q1", "a2"), ids(contextMessages(rows, emptySet())))
        assertEquals(listOf("q1", "q2", "a2"), ids(contextMessages(rows, setOf("q2"))))
    }

    // ---------- ③ 失败 / 中断的版本仍然占位 ----------

    @Test
    fun 失败版本仍然占一个版本位_不删不顶掉() {
        val rows = startConversation()
        val plan2 = planRegenerate(rows, message("a2", "assistant", text = ""))!!
        applyTurn(rows, plan2)
        // 收尾时判定失败（官方连点 17 次里 16 条 TIMEOUT 就是这个位置）
        rows.setStatus("a2", MessageStatus.TIMEOUT)

        // 失败版本照样是当前选中的那条、路径末端就是它（界面上要能看见错误提示）
        assertEquals("a2", rows.first { it.id == "q1" }.selectedChildId)
        assertEquals("a2", messageTreeOf(rows).leafId)

        // 再点一次重新生成：第三条挂上来，失败那条仍在，编号 2 / 3
        val plan3 = planRegenerate(rows, message("a3", "assistant"))!!
        applyTurn(rows, plan3)
        assertEquals(listOf("a1", "a2", "a3"), ids(rows.filter { it.parentId == "q1" }))
        assertEquals(MessageStatus.TIMEOUT, rows.first { it.id == "a2" }.status)
        assertEquals("2 / 3", messageTreeOf(rows).versions()["a2"]!!.display)

        // 失败版本不进下一轮上下文（截到提问为止）
        assertEquals(listOf("q1"), ids(plan3.history))
        assertEquals(listOf("q1"), ids(contextMessages(plan3.history, emptySet())))
    }

    // ---------- ④ 发送后 parentId 链正确 ----------

    @Test
    fun 连发三轮_parentId链与当前叶子都正确() {
        val rows = mutableListOf<MessageEntity>()
        applyTurn(rows, planSend(rows, message("q1", "user", text = "一问"), message("a1", "assistant")))
        applyTurn(rows, planSend(rows, message("q2", "user", text = "二问"), message("a2", "assistant")))
        applyTurn(rows, planSend(rows, message("q3", "user", text = "三问"), message("a3", "assistant")))

        // 链：第一条是根，之后每条都挂在上一条底下
        assertNull(rows.first { it.id == "q1" }.parentId)
        assertEquals("q1", rows.first { it.id == "a1" }.parentId)
        assertEquals("a1", rows.first { it.id == "q2" }.parentId)
        assertEquals("a2", rows.first { it.id == "q3" }.parentId)
        assertEquals("q3", rows.first { it.id == "a3" }.parentId)

        // 每个父都选中自己的下一条：对话是一条直链
        assertEquals("a1", rows.first { it.id == "q1" }.selectedChildId)
        assertEquals("q2", rows.first { it.id == "a1" }.selectedChildId)
        assertEquals("a2", rows.first { it.id == "q2" }.selectedChildId)
        assertEquals("q3", rows.first { it.id == "a2" }.selectedChildId)
        assertEquals("a3", rows.first { it.id == "q3" }.selectedChildId)
        // 叶子没有后续 → 它就是 current_message_id 的取值
        assertNull(rows.first { it.id == "a3" }.selectedChildId)

        val tree = messageTreeOf(rows)
        assertEquals(listOf("q1", "a1", "q2", "a2", "q3", "a3"), ids(tree.visiblePath()))
        assertEquals("a3", tree.leafId)
        // 线性会话里每条消息都是单版本，界面上不该出现任何版本标记
        assertTrue(tree.versions().values.none { it.switchable })
    }

    // ---------- 边界：老线性数据、没有可重发目标 ----------

    @Test
    fun 老线性数据_路径等于原来那条直线_新提问挂末端() {
        // S1（schema 6）之前写下的行：没有任何父指针，库里的顺序就是那条直线
        val legacy = mutableListOf(
            message("m1", "user", text = "第一句"),
            message("m2", "assistant", text = "第一答"),
        )
        assertEquals(listOf("m1", "m2"), ids(messageTreeOf(legacy).visiblePath()))

        val plan = planSend(legacy, message("m3", "user", text = "第二句"), message("m4", "assistant"))
        assertEquals("m2", plan.parentId)
        assertEquals(listOf("m1", "m2", "m3"), ids(plan.history))
    }

    @Test
    fun 没有可重发的目标时返回空() {
        // 空会话
        assertNull(planRegenerate(emptyList(), message("x", "assistant")))
        // 只有提问、还没有回答
        assertNull(planRegenerate(listOf(message("q1", "user")), message("y", "assistant")))

        // 目标不在当前路径上（切到 a3 之后再对 a1 重新生成）：拒绝，切到看不见的分支会让用户觉得点了没反应
        val rows = startConversation()
        applyTurn(rows, planRegenerate(rows, message("a2", "assistant"))!!)
        assertNull(planRegenerate(rows, message("a3", "assistant"), targetId = "a1"))
        // 目标不是助手消息：同样拒绝
        assertNull(planRegenerate(rows, message("a3", "assistant"), targetId = "q1"))
    }

    @Test
    fun 指定目标时挂在那条回答的提问下() {
        val rows = startConversation()
        applyTurn(rows, planRegenerate(rows, message("a2", "assistant"))!!)
        // 界面对哪条回答点「重新生成」就把那条的 id 作为 targetId 传进来；
        // 当前选中的是 a2，对它重新生成 = 在 q1 下面再挂一个兄弟
        val plan = planRegenerate(rows, message("a3", "assistant"), targetId = "a2")!!
        assertEquals("q1", plan.parentId)
        assertEquals(listOf("q1"), ids(plan.history))
        applyTurn(rows, plan)
        assertEquals("a3", rows.first { it.id == "q1" }.selectedChildId)
        assertEquals("3 / 3", messageTreeOf(rows).versions()["a3"]!!.display)
        // 前两个版本一条没丢
        assertEquals(listOf("a1", "a2", "a3"), ids(rows.filter { it.parentId == "q1" }))
    }

    // ---------- ⑥ 指定某一条回答：中间轮 / 末尾 / 旧版本 / 看不见的分支 ----------

    /**
     * 点第 2 轮回答的「重新生成」重发第 2 轮，不是末尾那轮。
     *
     * 新回答挂在第 2 轮的提问下；旧回答与它后面的第 3 轮整段留作另一条分支；新分支后面没有下一轮。
     * 上下文截到第 2 轮的提问为止——第 2 轮回答与第 3 轮都不许进请求。
     */
    @Test
    fun 指定中间某轮回答重新生成_新版本挂在该提问下_旧回答与后续整段保留() {
        val rows = mutableListOf<MessageEntity>()
        applyTurn(rows, planSend(rows, message("q1", "user", text = "第一问"), message("a1", "assistant", text = "第一答")))
        applyTurn(rows, planSend(rows, message("q2", "user", text = "第二问"), message("a2", "assistant", text = "第二答")))
        applyTurn(rows, planSend(rows, message("q3", "user", text = "第三问"), message("a3", "assistant", text = "第三答")))

        val plan = planRegenerate(rows, message("a2b", "assistant", text = "第二答新版"), targetId = "a2")!!
        // 新回答挂在第 2 轮的提问下，不是挂在末尾
        assertEquals("q2", plan.parentId)
        assertEquals(listOf("a2b"), plan.newMessages.map { it.id })
        assertEquals("q2", plan.newMessages.single().parentId)
        // 上下文 = 从根到该回答之前的那条提问：第 2 轮回答、第 3 轮整段都不进
        assertEquals(listOf("q1", "a1", "q2"), ids(plan.history))
        assertEquals(listOf("q1", "a1", "q2"), ids(contextMessages(plan.history, emptySet())))

        applyTurn(rows, plan)
        // 新版本成为 q2 当前选中的子节点；它后面没有下一轮，旧后续不串进新链
        assertEquals("a2b", rows.first { it.id == "q2" }.selectedChildId)
        assertEquals(listOf("q1", "a1", "q2", "a2b"), ids(messageTreeOf(rows).visiblePath()))

        // 旧回答一个字没动，它的后续（第 3 轮）原样挂在它底下：切回去就是完整旧分支
        assertEquals("第二答", rows.first { it.id == "a2" }.text)
        assertEquals("q3", rows.first { it.id == "a2" }.selectedChildId)
        assertEquals("a2", rows.first { it.id == "q3" }.parentId)
        assertEquals(listOf("a2", "a2b"), ids(rows.filter { it.parentId == "q2" }))
        val versions = messageTreeOf(rows).versions()
        assertEquals("1 / 2", versions["a2"]!!.display)
        assertEquals("2 / 2", versions["a2b"]!!.display)

        // 切回旧版本：第三轮整段回来；再切回新版本：仍是「第 2 轮提问 + 新回答」
        val oldBranch = messageTreeOf(rows).selectVersion("a2")
        assertEquals(listOf("q1", "a1", "q2", "a2", "q3", "a3"), ids(oldBranch.visiblePath()))
        assertEquals(
            listOf("q1", "a1", "q2", "a2b"),
            ids(oldBranch.selectVersion("a2b").visiblePath()),
        )

        // 新分支上继续追问：挂在新版本后面，上下文是新分支 + 新提问
        val followUp = planSend(rows, message("q3b", "user", text = "第四问"), message("a3b", "assistant"))
        assertEquals("a2b", followUp.parentId)
        assertEquals(listOf("q1", "a1", "q2", "a2b", "q3b"), ids(followUp.history))
    }

    /**
     * 页脚刷新图标那条默认路径（不带 id）重发的就是当前分支最后一条回答：
     * 指定末尾回答与不指定目标得到同一份计划，旧行为不回归。
     */
    @Test
    fun 指定末尾回答重新生成_与页脚默认路径得到同一份计划() {
        val rows = mutableListOf<MessageEntity>()
        applyTurn(rows, planSend(rows, message("q1", "user"), message("a1", "assistant")))
        applyTurn(rows, planSend(rows, message("q2", "user"), message("a2", "assistant")))

        val next = message("a3", "assistant")
        val withId = planRegenerate(rows, next, targetId = "a2")!!
        val default = planRegenerate(rows, next)!!
        assertEquals(default, withId)
        assertEquals("q2", withId.parentId)
        assertEquals(listOf("q1", "a1", "q2"), ids(withId.history))
    }

    /**
     * 切到旧版本之后，那条旧回答重新回到当前路径上，对它点「重新生成」同样长在同一个提问下；
     * 被切走的最新版本仍在库里，三个版本共用一个提问。
     */
    @Test
    fun 切到旧版本后_对当前可见的旧回答重新生成_新版本挂同一个提问下() {
        val rows = startConversation()
        applyTurn(rows, planRegenerate(rows, message("a2", "assistant"))!!)
        // 当前选中的是 a2；切回旧版本 a1，路径只剩 q1 → a1
        val switched = messageTreeOf(rows).selectVersion("a1")
        assertEquals(listOf("q1", "a1"), ids(switched.visiblePath()))
        val rowsOnOld = switched.messages.toMutableList()

        val plan = planRegenerate(rowsOnOld, message("a3", "assistant"), targetId = "a1")!!
        // 目标虽然是旧版本，但它在当前路径上：挂回同一个提问，上下文只有那条提问
        assertEquals("q1", plan.parentId)
        assertEquals(listOf("q1"), ids(plan.history))

        applyTurn(rowsOnOld, plan)
        assertEquals(listOf("q1", "a3"), ids(messageTreeOf(rowsOnOld).visiblePath()))
        assertEquals("a3", rowsOnOld.first { it.id == "q1" }.selectedChildId)
        assertEquals(listOf("a1", "a2", "a3"), ids(rowsOnOld.filter { it.parentId == "q1" }))
        assertEquals("3 / 3", messageTreeOf(rowsOnOld).versions()["a3"]!!.display)
    }

    /**
     * 目标必须既在**当前可见路径**上、又是助手消息。
     * 切走的旧分支（含它的后续轮次）、另一条根上的回答、当前路径上的提问、不存在的 id，一律返回 null。
     */
    @Test
    fun 指定看不见的分支或非助手目标时拒绝() {
        val rows = mutableListOf<MessageEntity>()
        applyTurn(rows, planSend(rows, message("q1", "user"), message("a1", "assistant")))
        applyTurn(rows, planSend(rows, message("q2", "user"), message("a2", "assistant")))
        applyTurn(rows, planSend(rows, message("q3", "user"), message("a3", "assistant")))
        // 对第 2 轮重新生成 → 当前路径换成 q1,a1,q2,a2b；a2 与其后的 q3、a3 整条旧分支看不见了
        applyTurn(rows, planRegenerate(rows, message("a2b", "assistant"), targetId = "a2")!!)
        assertEquals(listOf("q1", "a1", "q2", "a2b"), ids(messageTreeOf(rows).visiblePath()))

        assertNull("旧分支的回答不在当前路径上", planRegenerate(rows, message("x", "assistant"), targetId = "a2"))
        assertNull("旧分支的后续提问不在当前路径上", planRegenerate(rows, message("x", "assistant"), targetId = "q3"))
        assertNull("旧分支的后续回答不在当前路径上", planRegenerate(rows, message("x", "assistant"), targetId = "a3"))
        assertNull("当前路径上的提问不是助手消息", planRegenerate(rows, message("x", "assistant"), targetId = "q2"))
        assertNull("不存在的 id", planRegenerate(rows, message("x", "assistant"), targetId = "no-such-id"))

        // 多根会话：另一条根上的回答也不在当前路径上
        val multiRoot = listOf(
            message("1", "user", text = "旧提问"),
            message("2", "assistant", parentId = "1", text = "旧回答"),
            message("3", "user", text = "新提问"),
            message("4", "assistant", parentId = "3", text = "新回答"),
        )
        assertNull(planRegenerate(multiRoot, message("x", "assistant"), targetId = "2"))
    }

    @Test
    fun 线性会话的路径与整张表一致_不会多画别的分支() {
        // 这条用例盯的是「改动对线性会话零可见变化」：没有分支时路径就是全表，顺序也一样
        val rows = startConversation()
        applyTurn(rows, planSend(rows, message("q2", "user"), message("a2", "assistant")))
        val tree = messageTreeOf(rows)
        assertEquals(rows.size, tree.visiblePath().size)
        assertEquals(ids(rows), ids(tree.visiblePath()))
        assertEquals(MessageTree.fromMessages(rows).rootMessageId, tree.rootMessageId)
    }

    // ---------- ⑤ 多根会话：发送与重新生成只带叶子那条链 ----------

    /**
     * 多根会话（两条提问各带回答）时，以前「根不唯一」会退化成整张表，
     * 发送与重新生成的上下文会把两条根一起发给模型（上下文污染）。
     * 现在只走叶子那条链，另一条根一个字都不许进请求。
     */
    @Test
    fun 多根会话_发送与重新生成的上下文只带叶子那条链() {
        // 多根会话的形状：1 → 2 是旧根，3 → 4 是当前链（current_message_id = 4）
        val rows = mutableListOf(
            message("1", "user", text = "旧提问"),
            message("2", "assistant", parentId = "1", text = "旧回答"),
            message("3", "user", text = "新提问"),
            message("4", "assistant", parentId = "3", text = "新回答"),
        )

        // 路径只含当前链，旧的提问与回答仍在库里但不在路径上
        assertEquals(listOf("3", "4"), ids(messageTreeOf(rows).visiblePath()))

        // 发送：父 = 当前链末端；上下文 = 当前链 + 新提问
        val plan = planSend(rows, message("5", "user", text = "接着问"), message("6", "assistant"))
        assertEquals("4", plan.parentId)
        assertEquals(listOf("3", "4", "5"), ids(plan.history))
        assertTrue("旧根那条链不许进上下文", plan.history.none { it.id == "1" || it.id == "2" })

        // 重新生成：目标 = 当前链最后一条回答（4），上下文截到它的提问（3）
        val regen = planRegenerate(rows, message("7", "assistant"))!!
        assertEquals("3", regen.parentId)
        assertEquals(listOf("3"), ids(regen.history))
    }
}
