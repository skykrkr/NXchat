package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.MessageTree
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus

/**
 * 测什么：多根会话（改第一条提问产生两个根）里完整走一遍
 * 「改第一条提问 → 新根追问 → 对回答重新生成 → 切版本 → 切根 → 再发送」，
 * 每一步的可见路径、当前根、版本表、重新生成/发送的父节点与上下文。
 *
 * 落库语义与 `ChatRepository` 一致：新行拿到递增 ordinal，appendBranch 改父节点的 selectedChildId，
 * 切版本只改父节点的 selectedChildId（不删任何行），每个节点自己记着选的子节点。
 * 重新读库 = 用同一批 rows 重新调 `messageTreeOf` / `fromMessages`，这是界面状态流的真实路径。
 *
 * 判据（已定的正常行为 1–6）：
 *  1. 改第一条提问 → 新提问是第二个根、旧根完整保留、默认显示新根；
 *  2. 后续提问只挂当前可见链末端，上下文只带当前链；
 *  3. 对任意回答重新生成只重发那一条：同父兄弟、旧回答及子树保留、切到新版本；
 *  4. 版本切换器可用：切旧版看到旧回答及原后续，切回新版只看新版；
 *  5. 切根/切版本后继续提问接在当前看到的版本后，一次发送只产生一问一答；
 *  6. 同一会话里各分支的深层选择各自记住。
 */
class MultiRootBranchFlowTest {

    private var clock = 0L

    private fun message(
        id: String,
        role: String,
        parentId: String? = null,
        selectedChildId: String? = null,
        text: String = "正文-$id",
        session: String = "session-mroot",
    ) = MessageEntity(
        id = id,
        sessionId = session,
        role = role,
        text = text,
        createdAt = ++clock,
        ordinal = clock,
        status = MessageStatus.FINISHED,
        parentId = parentId,
        selectedChildId = selectedChildId,
    )

    /** 按 `ChatRepository.appendBranch` 的语义落库：写新行、链表内部与父节点改选新来的那条。 */
    private fun applyTurn(rows: MutableList<MessageEntity>, plan: TurnPlan) {
        val next = messageTreeOf(rows).appendBranch(plan.parentId, plan.newMessages)
        rows.clear()
        rows += next.messages
    }

    /** 按 `ChatViewModel.selectBranch` 的语义切版本：只把父节点的 selectedChildId 改成目标并落库。 */
    private fun switchVersion(rows: MutableList<MessageEntity>, messageId: String) {
        val switched = messageTreeOf(rows).selectVersion(messageId)
        rows.clear()
        rows += switched.messages
    }

    private fun ids(rows: List<MessageEntity>) = rows.map { it.id }

    private fun snapshot(rows: List<MessageEntity>, rootOverride: String? = null): ChatSnapshot =
        chatSnapshotOf(messageTreeOf(rows), rootOverride)

    /** 当前会话的树（含切根覆盖），与 `ChatViewModel` 读库后算出的那份同源。 */
    private fun currentTree(rows: List<MessageEntity>, rootOverride: String? = null): MessageTree =
        messageTreeOf(rows).withRoot(rootOverride)

    /** 与 `ChatViewModel.send` 同一套输入：当前会话树（含切根覆盖）。 */
    private fun sendLikeViewModel(
        rows: List<MessageEntity>,
        rootOverride: String?,
        user: MessageEntity,
        assistant: MessageEntity,
    ): TurnPlan = planSend(currentTree(rows, rootOverride), user, assistant)

    /** 与 `ChatViewModel.send(editOf=...)` 同一套输入：当前会话树（含切根覆盖）。 */
    private fun editLikeViewModel(
        rows: List<MessageEntity>,
        rootOverride: String?,
        editedId: String,
        user: MessageEntity,
        assistant: MessageEntity,
    ): TurnPlan? = planEdit(currentTree(rows, rootOverride), editedId, user, assistant)

    /** 与 `ChatViewModel.regenerate` 同一套输入：当前会话树 + 点击的那条回答 id。 */
    private fun regenerateLikeViewModel(
        rows: List<MessageEntity>,
        rootOverride: String?,
        newAssistant: MessageEntity,
        targetId: String?,
    ): TurnPlan? = planRegenerate(currentTree(rows, rootOverride), newAssistant, targetId)

    private fun assertNoTwoQuestionsMerged(history: List<MessageEntity>) {
        history.zipWithNext().forEach { (a, b) ->
            assertTrue(
                "上下文里出现两条相邻提问：${a.id} → ${b.id}，模型会把两问合成一个答案",
                !(a.role == "user" && b.role == "user"),
            )
        }
    }

    // ---------- 1. 改第一条提问 → 新根追问 → 重新生成 → 切版本 → 再问 → 切根 → 再问 ----------

    @Test
    fun 改第一条提问到切根再问答_全链路按当前所见版本走() {
        // 旧根：q1 → a1
        val rows = mutableListOf<MessageEntity>()
        applyTurn(
            rows,
            sendLikeViewModel(rows, null, message("q1", "user", text = "旧问"), message("a1", "assistant", text = "旧答")),
        )

        // 改第一条提问：新提问成为第二个根，旧根完整保留
        val editPlan = editLikeViewModel(rows, null, "q1", message("q1b", "user", text = "新问"), message("a1b", "assistant", text = "新答"))
        assertNotNull("改第一条提问必须有计划", editPlan)
        assertEquals("新提问的父为空 = 新的根", null, editPlan!!.parentId)
        assertEquals(listOf("q1b"), ids(editPlan.history))
        applyTurn(rows, editPlan)

        val afterEdit = snapshot(rows)
        assertEquals(listOf("q1", "q1b"), afterEdit.roots)
        assertEquals("默认显示新根（规则 R：最新链）", listOf("q1b", "a1b"), ids(afterEdit.messages))
        assertEquals("2 / 2", afterEdit.rootSwitch?.display)
        assertEquals("旧根原样保留", "旧问", rows.first { it.id == "q1" }.text)

        // 新分支里追问：只挂当前可见链末端
        val followUp = sendLikeViewModel(rows, null, message("q2b", "user", text = "追问"), message("a2b", "assistant", text = "第二答"))
        assertEquals("a1b", followUp.parentId)
        assertEquals(listOf("q1b", "a1b", "q2b"), ids(followUp.history))
        assertNoTwoQuestionsMerged(followUp.history)
        applyTurn(rows, followUp)
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b"), ids(snapshot(rows).messages))

        // 对新分支的第二条回答重新生成：同父兄弟，旧回答保留
        val regen = regenerateLikeViewModel(rows, null, message("a2b2", "assistant", text = "第二答新版"), "a2b")
        assertNotNull("新根里对回答重新生成要有计划", regen)
        assertEquals("q2b", regen!!.parentId)
        assertEquals(listOf("a2b2"), ids(regen.newMessages))
        assertEquals(listOf("q1b", "a1b", "q2b"), ids(regen.history))
        applyTurn(rows, regen)

        val afterRegen = snapshot(rows)
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b2"), ids(afterRegen.messages))
        val versions = branchSwitchesOf(rows)
        assertEquals("1 / 2", versions["a2b"]?.display)
        assertEquals("2 / 2", versions["a2b2"]?.display)
        assertEquals("a2b", versions["a2b2"]?.previousId)
        assertEquals("旧回答仍在库里", "第二答", rows.first { it.id == "a2b" }.text)

        // 版本切换到旧回答：路径必须跟着 selectedChildId 走，而不是钉在规则 R 的叶子上
        switchVersion(rows, "a2b")
        val oldTree = currentTree(rows)
        assertEquals("多根时根仍按规则 R 选", "q1b", oldTree.rootMessageId)
        assertEquals("同根内路径跟 selectedChildId，root 仍按规则 R 选", null, oldTree.currentLeafId)
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b"), ids(oldTree.visiblePath()))
        val oldSnap = snapshot(rows)
        assertEquals(0, oldSnap.branches["a2b"]?.index)
        assertEquals("1 / 2", oldSnap.branches["a2b"]?.display)
        assertTrue("切到旧版后新版回答不在路径上", oldSnap.messages.none { it.id == "a2b2" })

        // 切回新版：只看新版
        switchVersion(rows, "a2b2")
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b2"), ids(snapshot(rows).messages))

        // 切到旧版后对当前看到的旧回答重新生成：只重发那一条
        switchVersion(rows, "a2b")
        val regenOld = regenerateLikeViewModel(rows, null, message("a2b3", "assistant", text = "第二答第三版"), "a2b")
        assertNotNull("切版本后对当前可见回答重新生成不能静默失败", regenOld)
        assertEquals("q2b", regenOld!!.parentId)
        assertEquals(listOf("q1b", "a1b", "q2b"), ids(regenOld.history))
        applyTurn(rows, regenOld)
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b3"), ids(snapshot(rows).messages))
        assertEquals(listOf("a2b", "a2b2", "a2b3"), rows.filter { it.parentId == "q2b" }.map { it.id })
        assertEquals("旧回答一个字都不动", "第二答", rows.first { it.id == "a2b" }.text)
        assertEquals("3 / 3", branchSwitchesOf(rows)["a2b3"]?.display)

        // 切到旧版，在旧版后面继续问：新提问挂在旧回答后，历史 = 当前链 + 新提问
        switchVersion(rows, "a2b")
        val userCountBefore = rows.count { it.role == "user" }
        val sendOnOld = sendLikeViewModel(rows, null, message("q3b", "user", text = "旧版追问"), message("a3b", "assistant", text = "旧版回答"))
        assertEquals("a2b", sendOnOld.parentId)
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b", "q3b"), ids(sendOnOld.history))
        assertEquals("一次发送只产生一条提问 + 一条回答", 2, sendOnOld.newMessages.size)
        assertEquals("a2b", sendOnOld.newMessages[0].parentId)
        assertEquals("q3b", sendOnOld.newMessages[1].parentId)
        assertNoTwoQuestionsMerged(sendOnOld.history)
        applyTurn(rows, sendOnOld)
        assertEquals(userCountBefore + 1, rows.count { it.role == "user" })
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b", "q3b", "a3b"), ids(snapshot(rows).messages))

        // 各分支的深层选择各自记住：切到另一个回答版本只看它自己的后续，切回来旧版的后续还在
        switchVersion(rows, "a2b2")
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b2"), ids(snapshot(rows).messages))
        switchVersion(rows, "a2b")
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b", "q3b", "a3b"), ids(snapshot(rows).messages))
        switchVersion(rows, "a2b3")
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b3"), ids(snapshot(rows).messages))

        // 切到旧根：看到旧根那条链，根切换器 1 / 2
        val oldRootSnap = snapshot(rows, "q1")
        assertEquals(listOf("q1", "a1"), ids(oldRootSnap.messages))
        assertEquals(0, oldRootSnap.rootIndex)
        assertEquals("1 / 2", oldRootSnap.rootSwitch?.display)

        // 切到旧根后继续问：接在旧根链末端，旧根外的提问不串进上下文
        val sendOldRoot = sendLikeViewModel(rows, "q1", message("q2", "user", text = "旧根追问"), message("a2", "assistant", text = "旧根新答"))
        assertEquals("a1", sendOldRoot.parentId)
        assertEquals(listOf("q1", "a1", "q2"), ids(sendOldRoot.history))
        assertNoTwoQuestionsMerged(sendOldRoot.history)
        applyTurn(rows, sendOldRoot)
        assertEquals(listOf("q1", "a1", "q2", "a2"), ids(snapshot(rows, "q1").messages))
        assertEquals("旧根上的新后续不进另一条根", listOf("q1b", "a1b", "q2b", "a2b3"), ids(snapshot(rows, "q1b").messages))
        // 规则 R：最新一轮落在旧根上，重进（清除覆盖）默认回到最新链的根
        assertEquals(listOf("q1", "a1", "q2", "a2"), ids(snapshot(rows).messages))
        assertEquals("1 / 2", snapshot(rows).rootSwitch?.display)

        // 在另一条根（新根）上继续问：仍接在它当前选中的版本后
        val sendNewRoot = sendLikeViewModel(rows, "q1b", message("q4b", "user", text = "新根再问"), message("a4b", "assistant", text = "新根再答"))
        assertEquals("a2b3", sendNewRoot.parentId)
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b3", "q4b"), ids(sendNewRoot.history))
        assertNoTwoQuestionsMerged(sendNewRoot.history)
    }

    // ---------- 1a. 根提问下重新生成后切回旧答：路径要沿 selectedChildId 走到旧答的后续 ----------

    /**
     * 设备库复现形状（会话 `732e8713-…`）：
     * 新根提问 `r0` 下有旧答 `a0`，`a0 → q1 → a1` 是原来的后续；
     * 在 `r0` 下重新生成长出 `a2`（兄弟回答、ordinal 全场最大）；随后版本切换把
     * `r0.selectedChildId` 改回 `a0`。规则 R 的叶子仍是 `a2`，但可见路径必须跟选中子节点走：
     * `r0 → a0 → q1 → a1`。此时再提问只能挂在旧版后续回答 `a1` 下；若路径按叶子重推成
     * `[r0]`，新提问就会挂到 user 根 `r0` 上（user 挂 user），上下文变成两条相邻提问。
     */
    @Test
    fun 根提问下重新生成后切回旧答_可见链与再发送都接旧答后续() {
        val rows = mutableListOf<MessageEntity>()
        applyTurn(rows, sendLikeViewModel(rows, null, message("old-q", "user", text = "旧问"), message("old-a", "assistant", text = "旧答")))
        // 改第一条提问：新根 r0 → 首答 a0，旧根保留
        applyTurn(
            rows,
            editLikeViewModel(rows, null, "old-q", message("r0", "user", text = "明天几号"), message("a0", "assistant", text = "首版答"))!!,
        )
        // 新根后续：a0 → q1 → a1
        applyTurn(rows, sendLikeViewModel(rows, null, message("q1", "user", text = "是"), message("a1", "assistant", text = "后续答")))

        // 在根提问 r0 下重新生成：新回答 a2 是 a0 的兄弟，ordinal 全场最大
        val regen = regenerateLikeViewModel(rows, null, message("a2", "assistant", text = "重生成答"), "a0")
        assertNotNull(regen)
        assertEquals("r0", regen!!.parentId)
        assertEquals(listOf("r0"), ids(regen.history))
        applyTurn(rows, regen)
        assertEquals(listOf("r0", "a2"), ids(snapshot(rows).messages))
        assertEquals("r0", rows.maxByOrNull { it.ordinal }!!.parentId)
        assertEquals("a2", rows.maxByOrNull { it.ordinal }!!.id)

        // 版本切换点回旧答 a0：r0.selectedChildId = a0，规则 R 的叶子仍是 a2
        switchVersion(rows, "a0")
        assertEquals("a0", rows.first { it.id == "r0" }.selectedChildId)
        val tree = currentTree(rows)
        assertEquals("多根默认根仍按规则 R 选", "r0", tree.rootMessageId)
        assertEquals(listOf("r0", "a0", "q1", "a1"), ids(tree.visiblePath()))
        val snap = snapshot(rows)
        assertEquals("1 / 2", snap.branches["a0"]?.display)
        assertEquals("2 / 2", snap.branches["a2"]?.display)
        assertEquals(listOf("r0", "a0", "q1", "a1"), ids(snap.messages))

        // 切版本后对当前可见的旧后续回答重新生成：不得返回 null
        val regenOld = regenerateLikeViewModel(rows, null, message("a1b", "assistant", text = "旧后续新版"), "a1")
        assertNotNull("切版本后对可见旧答重新生成不得返回 null", regenOld)
        assertEquals("q1", regenOld!!.parentId)
        assertEquals(listOf("r0", "a0", "q1"), ids(regenOld.history))

        // 此时发送新提问：必须挂在旧版后续回答 a1 下，不能挂到 user 根 r0 上
        val sendOld = sendLikeViewModel(rows, null, message("q2", "user", text = "我在什么地方"), message("a2new", "assistant", text = "新答"))
        assertEquals("a1", sendOld.parentId)
        assertEquals("新提问的父是助手回答，不是 user 根", "assistant", rows.first { it.id == sendOld.parentId }.role)
        assertEquals(listOf("r0", "a0", "q1", "a1", "q2"), ids(sendOld.history))
        assertNoTwoQuestionsMerged(sendOld.history)
        applyTurn(rows, sendOld)
        assertEquals(listOf("r0", "a0", "q1", "a1", "q2", "a2new"), ids(snapshot(rows).messages))
        assertEquals("另一条根原样保留", listOf("old-q", "old-a"), ids(snapshot(rows, "old-q").messages))

        // 切回新版 a2：只看新版
        switchVersion(rows, "a2")
        assertEquals(listOf("r0", "a2"), ids(snapshot(rows).messages))
    }

    // ---------- 1b. 对较早回答重新生成：切旧版带回旧回答及原后续，切新版只看新版 ----------

    @Test
    fun 多根_对较早回答重新生成_切旧版带回原后续切新版只看新版() {
        val rows = mutableListOf<MessageEntity>()
        applyTurn(rows, sendLikeViewModel(rows, null, message("q1", "user"), message("a1", "assistant")))
        applyTurn(
            rows,
            editLikeViewModel(rows, null, "q1", message("q1b", "user"), message("a1b", "assistant"))!!,
        )
        applyTurn(rows, sendLikeViewModel(rows, null, message("q2b", "user"), message("a2b", "assistant")))
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b"), ids(snapshot(rows).messages))

        // 对第一条回答重新生成：只重发 a1b，旧回答和它的后续 q2b → a2b 整段保留为另一版本
        val regen = regenerateLikeViewModel(rows, null, message("a1b2", "assistant", text = "首答新版"), "a1b")
        assertNotNull(regen)
        assertEquals("q1b", regen!!.parentId)
        assertEquals(listOf("q1b"), ids(regen.history))
        applyTurn(rows, regen)
        assertEquals("新版下面没有下一轮", listOf("q1b", "a1b2"), ids(snapshot(rows).messages))
        val versions = branchSwitchesOf(rows)
        assertEquals("1 / 2", versions["a1b"]?.display)
        assertEquals("2 / 2", versions["a1b2"]?.display)

        // 切回旧版：旧回答及它原来的后续
        switchVersion(rows, "a1b")
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b"), ids(snapshot(rows).messages))

        // 再切回新版：只看新版；在新版后继续问接在新版后，旧版后续不进上下文
        switchVersion(rows, "a1b2")
        assertEquals(listOf("q1b", "a1b2"), ids(snapshot(rows).messages))
        val follow = sendLikeViewModel(rows, null, message("q2b2", "user"), message("a2b2", "assistant"))
        assertEquals("a1b2", follow.parentId)
        assertEquals(listOf("q1b", "a1b2", "q2b2"), ids(follow.history))
        assertNoTwoQuestionsMerged(follow.history)
        applyTurn(rows, follow)
        assertEquals(listOf("q1b", "a1b2", "q2b2", "a2b2"), ids(snapshot(rows).messages))

        // 两个版本各自的深层后续各自记住（旧版仍带原后续，新版带新后续）
        switchVersion(rows, "a1b")
        assertEquals(listOf("q1b", "a1b", "q2b", "a2b"), ids(snapshot(rows).messages))
        switchVersion(rows, "a1b2")
        assertEquals(listOf("q1b", "a1b2", "q2b2", "a2b2"), ids(snapshot(rows).messages))
    }

    // ---------- 1c. 切到旧根时改第一条提问：默认落到新根，旧根各自保留 ----------

    @Test
    fun 切到旧根时改它的第一条提问_默认落到新根且旧根各自保留() {
        val rows = mutableListOf<MessageEntity>()
        applyTurn(rows, sendLikeViewModel(rows, null, message("q1", "user"), message("a1", "assistant")))
        applyTurn(
            rows,
            editLikeViewModel(rows, null, "q1", message("q1b", "user"), message("a1b", "assistant"))!!,
        )
        // 用户切到旧根（覆盖 = q1），在旧根上改第一条提问
        val edit = editLikeViewModel(rows, "q1", "q1", message("q1c", "user"), message("a1c", "assistant"))
        assertNotNull(edit)
        assertEquals("改的是当前根的第一条提问，新提问仍是根", null, edit!!.parentId)
        assertEquals(listOf("q1c"), ids(edit.history))
        applyTurn(rows, edit)

        // 改完清掉切根覆盖（ChatViewModel 在 append 前清）：默认按规则 R 落到刚写入的新根
        val snap = snapshot(rows)
        assertEquals(listOf("q1", "q1b", "q1c"), snap.roots)
        assertEquals(listOf("q1c", "a1c"), ids(snap.messages))
        assertEquals("3 / 3", snap.rootSwitch?.display)
        assertEquals("旧根一原样保留", listOf("q1", "a1"), ids(snapshot(rows, "q1").messages))
        assertEquals("旧根二原样保留", listOf("q1b", "a1b"), ids(snapshot(rows, "q1b").messages))
    }

    // ---------- 2. 导入的旧根没写 selectedChildId：切过去仍按看到的整条链发送 / 重新生成 ----------

    /**
     * 官方多根归档形状：旧根 `1 → 2` 完全没写 selectedChildId（导入只沿当前路径写选中关系），
     * 新根 `3 → 4` 沿途都写了。切到旧根时显示靠 withRoot 的子树兜底给出 `1, 2`。
     */
    private fun importedMultiRoot(): MutableList<MessageEntity> = mutableListOf(
        message("1", "user", text = "旧问"),
        message("2", "assistant", parentId = "1", text = "旧答"),
        message("3", "user", selectedChildId = "4", text = "新问"),
        message("4", "assistant", parentId = "3", text = "新答"),
    )

    @Test
    fun 归档旧根没写选中子节点_切根后对当前可见旧回答重新生成() {
        val rows = importedMultiRoot()
        val tree = currentTree(rows, "1")
        assertEquals("切到旧根看到整段旧对话（子树兜底）", listOf("1", "2"), ids(tree.visiblePath()))

        val regen = regenerateLikeViewModel(rows, "1", message("5", "assistant", text = "旧答新版"), "2")
        assertNotNull("对当前可见的旧回答重新生成不能静默失败", regen)
        assertEquals("1", regen!!.parentId)
        assertEquals(listOf("1"), ids(regen.history))
        applyTurn(rows, regen)

        assertEquals(listOf("1", "5"), ids(snapshot(rows, "1").messages))
        assertEquals("旧回答保留为另一版本", listOf("2", "5"), rows.filter { it.parentId == "1" }.map { it.id })
        val versions = branchSwitchesOf(rows)
        assertEquals("1 / 2", versions["2"]?.display)
        assertEquals("2 / 2", versions["5"]?.display)

        // 重新生成后版本切换器同样可用
        switchVersion(rows, "2")
        assertEquals("1, 2", listOf("1", "2"), ids(snapshot(rows, "1").messages))
        switchVersion(rows, "5")
        assertEquals(listOf("1", "5"), ids(snapshot(rows, "1").messages))
    }

    @Test
    fun 归档旧根没写选中子节点_切根后发送接在旧回答后且不把两问并成一问() {
        val rows = importedMultiRoot()
        val tree = currentTree(rows, "1")
        assertEquals(listOf("1", "2"), ids(tree.visiblePath()))

        val userBefore = rows.count { it.role == "user" }
        val plan = sendLikeViewModel(rows, "1", message("5", "user", text = "旧根追问"), message("6", "assistant", text = "旧根追问的回答"))
        assertEquals("新提问接在当前看到的旧回答后面，不是挂在旧提问下面", "2", plan.parentId)
        assertEquals(listOf("1", "2", "5"), ids(plan.history))
        assertNoTwoQuestionsMerged(plan.history)
        applyTurn(rows, plan)

        assertEquals("一次发送只多一条提问", userBefore + 1, rows.count { it.role == "user" })
        assertEquals("切根后看到旧对话 + 新的一问一答", listOf("1", "2", "5", "6"), ids(snapshot(rows, "1").messages))
        assertEquals("另一条根原样保留", listOf("3", "4"), ids(snapshot(rows, "3").messages))

        // 旧根仍没写根的 selectedChildId：再问一轮照样接在最新回答后（兜底叶子链跟到最新）
        val second = sendLikeViewModel(rows, "1", message("7", "user", text = "再问"), message("8", "assistant", text = "再答"))
        assertEquals("6", second.parentId)
        assertEquals(listOf("1", "2", "5", "6", "7"), ids(second.history))
        assertNoTwoQuestionsMerged(second.history)
        applyTurn(rows, second)
        assertEquals(listOf("1", "2", "5", "6", "7", "8"), ids(snapshot(rows, "1").messages))
    }

    // ---------- 3. 单根会话回归：切版本后重读仍按 selectedChildId ----------

    @Test
    fun 单根会话_切版本后重读路径仍跟着选中子节点走() {
        val rows = mutableListOf<MessageEntity>()
        applyTurn(rows, sendLikeViewModel(rows, null, message("q1", "user"), message("a1", "assistant")))
        applyTurn(rows, regenerateLikeViewModel(rows, null, message("a2", "assistant"), "a1")!!)
        assertEquals(listOf("q1", "a2"), ids(snapshot(rows).messages))

        switchVersion(rows, "a1")
        val tree = messageTreeOf(rows)
        assertEquals("q1", tree.rootMessageId)
        assertEquals(null, tree.currentLeafId)
        assertEquals(listOf("q1", "a1"), ids(tree.visiblePath()))

        switchVersion(rows, "a2")
        assertEquals(listOf("q1", "a2"), ids(messageTreeOf(rows).visiblePath()))
    }
}
