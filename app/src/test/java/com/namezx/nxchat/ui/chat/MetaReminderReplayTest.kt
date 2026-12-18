package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.MessageTree
import com.namezx.nxchat.data.db.MessageEntity
import com.namezx.nxchat.data.db.MessageStatus
import com.namezx.nxchat.net.ChatMessage
import com.namezx.nxchat.net.ChatRequest
import com.namezx.nxchat.net.FileBlockParam
import com.namezx.nxchat.net.FileSourceParam
import com.namezx.nxchat.net.ROLE_LATEST_REMINDER
import com.namezx.nxchat.net.ROLE_USER
import com.namezx.nxchat.net.encodeChatRequestJson

/**
 * 历史重放：把「每条回答的快照」按当前可见路径重建成请求消息里的 `latest_reminder` 角色消息。
 *
 * 为什么值得这么多断言：这套规则错了**不会报错**——要么模型拿到过期日期/旧地点，
 * 要么每轮重复注入白花 token，要么把提醒放错位置被服务端 400。而它同时要满足五件事：
 *  - 首轮发、相同不发、变化才在提问正前方发、变回旧值也要发；
 *  - 老轮次没有快照时不在该轮放提醒；之后第一条有新快照的回答补发一条完整快照；
 *  - 被过滤掉的轮次不把它的快照漏成孤立提醒，每条提醒都紧跟一条提问；
 *  - 同一份输入重建字节一致、新增一轮只在末尾追加（前缀缓存不被改写）；
 *  - 重新生成/继续生成/切版本各自按「回答行上的快照」重放，不改旧行、不按当下重算。
 */
class MetaReminderReplayTest {

    private val s1 = "2026-12-10,星期四,示例市,App,中文"
    private val s2 = "2026-12-11,星期五,示例市,App,中文"
    private val s3 = "2026-12-11,星期五,测试市,App,中文"
    private val s4 = "2026-12-12,星期六,,App,English"

    private var clock = 0L

    private fun message(
        id: String,
        role: String,
        text: String = if (role == "user") "问-$id" else "答-$id",
        parentId: String? = null,
        selectedChildId: String? = null,
        meta: String? = null,
        status: String = MessageStatus.FINISHED,
    ) = MessageEntity(
        id = id,
        sessionId = "s1",
        role = role,
        text = text,
        createdAt = ++clock,
        status = status,
        parentId = parentId,
        selectedChildId = selectedChildId,
        metaReminder = meta,
    )

    private fun user(id: String, text: String = "问-$id", parentId: String? = null, selectedChildId: String? = null) =
        message(id, "user", text = text, parentId = parentId, selectedChildId = selectedChildId)

    private fun assistant(
        id: String,
        parentId: String,
        meta: String? = null,
        text: String = "答-$id",
        status: String = MessageStatus.FINISHED,
        selectedChildId: String? = null,
    ) = message(id, "assistant", text = text, parentId = parentId, selectedChildId = selectedChildId, meta = meta, status = status)

    private fun roles(messages: List<ChatMessage>) = messages.map { it.role }

    /** 请求里所有 `latest_reminder` 都必须紧跟一条 `user`，且最后一条不能是提醒。 */
    private fun assertNoOrphanReminder(messages: List<ChatMessage>) {
        messages.forEachIndexed { index, message ->
            if (message.role == ROLE_LATEST_REMINDER) {
                val next = messages.getOrNull(index + 1)
                assertTrue("提醒后面必须是提问：${roles(messages)}", next != null && next.role == ROLE_USER)
            }
        }
        assertTrue("最后一条不能是提醒：${roles(messages)}", messages.lastOrNull()?.role != ROLE_LATEST_REMINDER)
    }

    // ---- ① 首轮 / 相同 / 变化 / 变回旧值 ----

    @Test
    fun `首轮发一条完整快照 紧跟在提问前`() {
        val out = replayRequestMessages(listOf(user("q1")), emptySet(), currentSnapshot = s1)
        assertEquals(listOf(ROLE_LATEST_REMINDER, ROLE_USER), roles(out))
        assertEquals(s1, out[0].content)
        assertEquals("问-q1", out[1].content)
        assertEquals("用户正文必须原样 没有任何前缀", "问-q1", out[1].content)
        assertNoOrphanReminder(out)
    }

    @Test
    fun `没有快照也没有当前快照时只发原文`() {
        val out = replayRequestMessages(listOf(user("q1")), emptySet(), currentSnapshot = null)
        assertEquals(listOf(ROLE_USER), roles(out))
        assertEquals("问-q1", out[0].content)
        val blank = replayRequestMessages(listOf(user("q1")), emptySet(), currentSnapshot = "   ")
        assertEquals(listOf(ROLE_USER), roles(blank))
    }

    @Test
    fun `下面的轮次快照没变就不重复发`() {
        val out = replayRequestMessages(
            listOf(user("q1"), assistant("a1", "q1", meta = s1), user("q2")),
            emptySet(),
            currentSnapshot = s1,
        )
        assertEquals(listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant", ROLE_USER), roles(out))
        assertEquals(1, out.count { it.role == ROLE_LATEST_REMINDER })
        assertEquals(listOf(s1, "问-q1", "答-a1", "问-q2"), out.map { it.content })
        assertNoOrphanReminder(out)
    }

    @Test
    fun `快照变了就在变化那轮的提问前发新的`() {
        val out = replayRequestMessages(
            listOf(user("q1"), assistant("a1", "q1", meta = s1), user("q2")),
            emptySet(),
            currentSnapshot = s2,
        )
        assertEquals(
            listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant", ROLE_LATEST_REMINDER, ROLE_USER),
            roles(out),
        )
        assertEquals(listOf(s1, "问-q1", "答-a1", s2, "问-q2"), out.map { it.content })
        assertNoOrphanReminder(out)
    }

    @Test
    fun `多条历史变化依次在各自提问前重放 没变化的轮次不再发`() {
        val out = replayRequestMessages(
            listOf(
                user("q1"), assistant("a1", "q1", meta = s1),
                user("q2"), assistant("a2", "q2", meta = s2),
                user("q3"), assistant("a3", "q3", meta = s2),
                user("q4"),
            ),
            emptySet(),
            currentSnapshot = s3,
        )
        assertEquals(
            listOf(
                ROLE_LATEST_REMINDER, ROLE_USER, "assistant",
                ROLE_LATEST_REMINDER, ROLE_USER, "assistant",
                ROLE_USER, "assistant",
                ROLE_LATEST_REMINDER, ROLE_USER,
            ),
            roles(out),
        )
        assertEquals(
            listOf(s1, "问-q1", "答-a1", s2, "问-q2", "答-a2", "问-q3", "答-a3", s3, "问-q4"),
            out.map { it.content },
        )
        assertNoOrphanReminder(out)
    }

    @Test
    fun `变回旧值也要发 因为与上一次发出的不同`() {
        val out = replayRequestMessages(
            listOf(
                user("q1"), assistant("a1", "q1", meta = s1),
                user("q2"), assistant("a2", "q2", meta = s2),
                user("q3"),
            ),
            emptySet(),
            currentSnapshot = s1,
        )
        assertEquals(
            listOf(
                ROLE_LATEST_REMINDER, ROLE_USER, "assistant",
                ROLE_LATEST_REMINDER, ROLE_USER, "assistant",
                ROLE_LATEST_REMINDER, ROLE_USER,
            ),
            roles(out),
        )
        assertEquals(s1, out[0].content)
        assertEquals(s2, out[3].content)
        assertEquals("变回旧值仍要在当前提问前再发一条", s1, out[6].content)
        assertEquals(listOf(s1, s2, s1), out.filter { it.role == ROLE_LATEST_REMINDER }.map { it.content })
        assertNoOrphanReminder(out)
    }

    @Test
    fun `当前提问用 currentSnapshot 而不是上一条回答的快照`() {
        val out = replayRequestMessages(
            listOf(user("q1"), assistant("a1", "q1", meta = s1), user("q2")),
            emptySet(),
            currentSnapshot = s2,
        )
        assertEquals(s1, out.first().content)
        assertEquals(s2, out[out.lastIndex - 1].content)
        assertEquals(ROLE_USER, out.last().role)
    }

    // ---- ② 老数据 / 缺失快照 ----

    @Test
    fun `旧会话全无快照 之后首个新快照轮补发完整快照`() {
        val out = replayRequestMessages(
            listOf(
                user("q1"), assistant("a1", "q1", meta = null),
                user("q2"), assistant("a2", "q2", meta = null),
                user("q3"),
            ),
            emptySet(),
            currentSnapshot = s1,
        )
        assertEquals(
            listOf("user", "assistant", "user", "assistant", ROLE_LATEST_REMINDER, ROLE_USER),
            roles(out),
        )
        assertEquals(listOf("问-q1", "答-a1", "问-q2", "答-a2", s1, "问-q3"), out.map { it.content })
        assertNoOrphanReminder(out)
    }

    @Test
    fun `老会话里的旧轮次没有快照时不发提醒 当前新回答才发`() {
        val out = replayRequestMessages(
            listOf(user("q1"), assistant("a1", "q1", meta = null), user("q2")),
            emptySet(),
            currentSnapshot = s2,
        )
        assertEquals(listOf("user", "assistant", ROLE_LATEST_REMINDER, ROLE_USER), roles(out))
        assertEquals(1, out.count { it.role == ROLE_LATEST_REMINDER })
        assertEquals(s2, out[2].content)
        assertNoOrphanReminder(out)
    }

    @Test
    fun `老会话里重新生成的新版本也会补发完整快照`() {
        // 重新生成：历史截到提问 q2 为止，q1 的回答没有快照，新版本带着当前快照
        val out = replayRequestMessages(
            listOf(user("q1"), assistant("a1", "q1", meta = null), user("q2")),
            emptySet(),
            currentSnapshot = s1,
        )
        assertEquals(listOf("user", "assistant", ROLE_LATEST_REMINDER, ROLE_USER), roles(out))
        assertNoOrphanReminder(out)
    }

    @Test
    fun `没有快照的旧轮次不重置上一次发出的快照`() {
        val out = replayRequestMessages(
            listOf(
                user("q1"), assistant("a1", "q1", meta = s1),
                user("q2"), assistant("a2", "q2", meta = null),
                user("q3"),
            ),
            emptySet(),
            currentSnapshot = s1,
        )
        // q1 发了 s1；q2 的旧回答没快照不发；q3 的当前快照仍是 s1，与上一次发出的相同 → 也不发
        assertEquals(
            listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant", "user", "assistant", "user"),
            roles(out),
        )
        assertEquals(1, out.count { it.role == ROLE_LATEST_REMINDER })
        assertEquals("问-q2", out[3].content)
        assertNoOrphanReminder(out)
    }

    // ---- ③ 过滤：被跳过的轮次不产生孤立提醒 ----

    @Test
    fun `被过滤掉的失败回答不发出它的快照 当前快照照常发`() {
        val out = replayRequestMessages(
            listOf(
                user("q1"), assistant("a1", "q1", meta = s1, status = MessageStatus.FAILED),
                user("q2"),
            ),
            emptySet(),
            currentSnapshot = s2,
        )
        // q1 还在上下文里，但它的回答被过滤了；q1 前不放任何提醒，s1 不出现
        assertEquals(listOf(ROLE_USER, ROLE_LATEST_REMINDER, ROLE_USER), roles(out))
        assertEquals(listOf("问-q1", s2, "问-q2"), out.map { it.content })
        assertFalse("被过滤回答的快照不能漏出来", out.any { it.content == s1 })
        assertNoOrphanReminder(out)
    }

    @Test
    fun `被过滤掉的空正文回答不发出它的快照`() {
        val out = replayRequestMessages(
            listOf(
                user("q1"), assistant("a1", "q1", meta = s1, text = ""),
                user("q2"),
            ),
            emptySet(),
            currentSnapshot = s1,
        )
        // 空回答被过滤，前面还没发过快照；当前快照 s1 必须完整发一条（不能因被跳过的轮次而漏发）
        assertEquals(listOf(ROLE_USER, ROLE_LATEST_REMINDER, ROLE_USER), roles(out))
        assertEquals(listOf("问-q1", s1, "问-q2"), out.map { it.content })
        assertNoOrphanReminder(out)
    }

    @Test
    fun `前面的提问被过滤时 后面的回答不会被误配成它的快照`() {
        // 病态数据：q1 的回答失败被过滤、q2 是空正文提问被过滤但 a2 保留。
        // 不能把 a2 当成 q1 的回答，也不能把 a2 的快照当 q1 的提醒。
        val out = replayRequestMessages(
            listOf(
                user("q1"),
                assistant("a1", "q1", meta = s1, status = MessageStatus.FAILED),
                user("q2", text = ""),
                assistant("a2", "q2", meta = s2),
            ),
            emptySet(),
            currentSnapshot = s3,
        )
        assertEquals(listOf(ROLE_USER, "assistant"), roles(out))
        assertEquals(listOf("问-q1", "答-a2"), out.map { it.content })
        assertNoOrphanReminder(out)
    }

    @Test
    fun `只有当前提问被过滤掉时 不会把当前快照塞到别的轮次前`() {
        val out = replayRequestMessages(
            listOf(
                user("q1"), assistant("a1", "q1", meta = s1),
                user("q2", text = ""),
            ),
            emptySet(),
            currentSnapshot = s2,
        )
        assertEquals(listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant"), roles(out))
        assertEquals(listOf(s1, "问-q1", "答-a1"), out.map { it.content })
        assertFalse("被过滤的当前提问的快照不能出现", out.any { it.content == s2 })
        assertNoOrphanReminder(out)
    }

    @Test
    fun `孤立回答不带提醒 末条不是提问时当前快照不生效`() {
        val onlyAnswer = replayRequestMessages(
            listOf(assistant("a1", "q1", meta = s1)),
            emptySet(),
            currentSnapshot = null,
        )
        assertEquals(listOf("assistant"), roles(onlyAnswer))
        // rows 末尾是回答（没有当前提问）：currentSnapshot 不往已完成的轮次上贴
        val noQuestion = replayRequestMessages(
            listOf(user("q1"), assistant("a1", "q1", meta = s1)),
            emptySet(),
            currentSnapshot = s2,
        )
        assertEquals(listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant"), roles(noQuestion))
        assertEquals(listOf(s1, "问-q1", "答-a1"), noQuestion.map { it.content })
        assertNoOrphanReminder(noQuestion)
    }

    // ---- ④ 确定性 / 纯追加 / 序列化 ----

    @Test
    fun `同一输入重建两次结果完全一致 序列化字节也一致`() {
        val rows = listOf(
            user("q1"), assistant("a1", "q1", meta = s1),
            user("q2"), assistant("a2", "q2", meta = s2),
            user("q3"),
        )
        val first = replayRequestMessages(rows, emptySet(), currentSnapshot = s3)
        val second = replayRequestMessages(rows, emptySet(), currentSnapshot = s3)
        assertEquals(first, second)
        assertEquals(
            encodeChatRequestJson(ChatRequest(messages = first)),
            encodeChatRequestJson(ChatRequest(messages = second)),
        )
    }

    @Test
    fun `没有变化时追加新一轮 不改变上一轮请求的任何一个字节`() {
        val req1 = replayRequestMessages(listOf(user("q1")), emptySet(), currentSnapshot = s1)
        val req2 = replayRequestMessages(
            listOf(user("q1"), assistant("a1", "q1", meta = s1), user("q2")),
            emptySet(),
            currentSnapshot = s1,
        )
        assertEquals(listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant", ROLE_USER), roles(req2))
        assertEquals("上一轮请求必须原样是新请求的前缀", req1, req2.take(req1.size))
        val req3 = replayRequestMessages(
            listOf(
                user("q1"), assistant("a1", "q1", meta = s1),
                user("q2"), assistant("a2", "q2", meta = s1),
                user("q3"),
            ),
            emptySet(),
            currentSnapshot = s2,
        )
        assertEquals(listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant", ROLE_USER, "assistant", ROLE_LATEST_REMINDER, ROLE_USER), roles(req3))
        assertEquals("变化轮只在末尾追加提醒与提问", req2, req3.take(req2.size))
        assertNoOrphanReminder(req3)
    }

    @Test
    fun `变化轮的请求同样是它下一轮请求的前缀`() {
        val req = replayRequestMessages(
            listOf(user("q1"), assistant("a1", "q1", meta = s1), user("q2")),
            emptySet(),
            currentSnapshot = s2,
        )
        assertEquals(
            listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant", ROLE_LATEST_REMINDER, ROLE_USER),
            roles(req),
        )
        val next = replayRequestMessages(
            listOf(
                user("q1"), assistant("a1", "q1", meta = s1),
                user("q2"), assistant("a2", "q2", meta = s2),
                user("q3"),
            ),
            emptySet(),
            currentSnapshot = s2,
        )
        assertEquals(
            listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant", ROLE_LATEST_REMINDER, ROLE_USER, "assistant", ROLE_USER),
            roles(next),
        )
        assertEquals(req, next.take(req.size))
    }

    @Test
    fun `序列化后 latest_reminder 角色与原文都在 提问正文不带前缀`() {
        val out = replayRequestMessages(
            listOf(user("q1", text = "今天几号"), assistant("a1", "q1", meta = s1), user("q2", text = "附近天气")),
            emptySet(),
            currentSnapshot = s2,
        )
        val json = encodeChatRequestJson(ChatRequest(messages = out))
        assertTrue(json, json.contains("""{"role":"latest_reminder","content":"$s1"}"""))
        assertTrue(json, json.contains("""{"role":"latest_reminder","content":"$s2"}"""))
        assertTrue(json, json.contains("""{"role":"user","content":"今天几号"}"""))
        assertTrue(json, json.contains("""{"role":"user","content":"附近天气"}"""))
        assertFalse("用户正文不能带提醒前缀：$json", json.contains("""content":"[提醒"""))
        assertTrue(json, json.indexOf(s1) < json.indexOf("今天几号"))
        assertTrue(json, json.indexOf(s2) < json.indexOf("附近天气"))
    }

    @Test
    fun `带附件的空正文提问仍然保留 且文件块跟着原消息`() {
        val block = FileBlockParam("image", FileSourceParam(file_id = "file-1"))
        val out = replayRequestMessages(
            rows = listOf(user("q1", text = ""), assistant("a1", "q1", meta = s1), user("q2", text = "")),
            attachedIds = setOf("q1", "q2"),
            currentSnapshot = s1,
            filesOf = { message -> if (message.id == "q1" || message.id == "q2") listOf(block) else emptyList() },
        )
        assertEquals(listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant", ROLE_USER), roles(out))
        assertEquals(listOf(block), out[1].files)
        assertEquals(listOf(block), out[3].files)
        assertEquals(listOf(s1, "", "答-a1", ""), out.map { it.content })
        assertNoOrphanReminder(out)
    }

    // ---- ⑤ 重新生成 / 继续生成 / 切版本：各用各的快照 ----

    @Test
    fun `重新生成 新版本用当前快照 旧版本保留自己的快照`() {
        val q1 = user("q1", selectedChildId = "a1")
        val a1 = assistant("a1", "q1", meta = s1, selectedChildId = "q2")
        val q2 = user("q2", parentId = "a1", selectedChildId = "a2new")
        // 原始回答 a2old 的快照是 s1（与上一轮相同，所以原请求在 q2 前不发提醒）
        val a2old = assistant("a2old", "q2", meta = s1)
        // 重新生成产生的新版本 a2new：用点击时的当前快照 s2
        val a2new = assistant("a2new", "q2", meta = s2)
        val rows = listOf(q1, a1, q2, a2old, a2new)

        val tree = MessageTree.fromMessages(rows)
        assertEquals(listOf("q1", "a1", "q2", "a2new"), tree.visiblePath().map { it.id })

        // 重新生成时发出的请求：历史截到 q2 为止，当前快照是新版本的 s2
        val regenRequest = replayRequestMessages(tree.visiblePath().take(3), emptySet(), currentSnapshot = s2)
        assertEquals(
            listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant", ROLE_LATEST_REMINDER, ROLE_USER),
            roles(regenRequest),
        )
        assertEquals(listOf(s1, "问-q1", "答-a1", s2, "问-q2"), regenRequest.map { it.content })

        // 新版本落库后，下一轮提问（快照仍为 s2）重放：q2 前的提醒来自 a2new 自己的快照
        val next = replayRequestMessages(tree.visiblePath() + user("q3"), emptySet(), currentSnapshot = s2)
        assertEquals(
            listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant", ROLE_LATEST_REMINDER, ROLE_USER, "assistant", ROLE_USER),
            roles(next),
        )
        assertEquals(listOf(s1, "问-q1", "答-a1", s2, "问-q2", "答-a2new", "问-q3"), next.map { it.content })
        assertEquals("旧版本一行都不能被改", s1, rows.first { it.id == "a2old" }.metaReminder)
        assertNoOrphanReminder(next)
    }

    @Test
    fun `切版本后重放用该版本自己的快照 切回旧版本再切回新版本结果确定`() {
        val rows = mutableListOf(
            user("q1", selectedChildId = "a1"),
            assistant("a1", "q1", meta = s1, selectedChildId = "q2"),
            user("q2", parentId = "a1", selectedChildId = "a2new"),
            assistant("a2old", "q2", meta = s1),
            assistant("a2new", "q2", meta = s2),
        )
        val tree = MessageTree.fromMessages(rows)

        // 切到旧版本：路径换成 a2old，q2 前按旧版本的 s1 重放（与上一轮 s1 相同 → 不发第二条）
        val oldTree = tree.selectVersion("a2old")
        val oldPath = oldTree.visiblePath()
        assertEquals(listOf("q1", "a1", "q2", "a2old"), oldPath.map { it.id })
        val oldNext = replayRequestMessages(oldPath + user("q3"), emptySet(), currentSnapshot = s3)
        assertEquals(
            listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant", ROLE_USER, "assistant", ROLE_LATEST_REMINDER, ROLE_USER),
            roles(oldNext),
        )
        assertEquals(listOf(s1, "问-q1", "答-a1", "问-q2", "答-a2old", s3, "问-q3"), oldNext.map { it.content })

        // 切回新版本：路径恢复，q2 前按新版本的 s2 重放
        val newTree = oldTree.selectVersion("a2new")
        val newPath = newTree.visiblePath()
        assertEquals(listOf("q1", "a1", "q2", "a2new"), newPath.map { it.id })
        val newNext = replayRequestMessages(newPath + user("q3"), emptySet(), currentSnapshot = s3)
        assertEquals(listOf(s1, "问-q1", "答-a1", s2, "问-q2", "答-a2new", s3, "问-q3"), newNext.map { it.content })

        // 同一条路径再重放一次，字节完全一致；旧行快照未被改动
        assertEquals(newNext, replayRequestMessages(newTree.visiblePath() + user("q3"), emptySet(), currentSnapshot = s3))
        assertEquals(s1, oldTree.visiblePath().last().metaReminder)
        assertNoOrphanReminder(oldNext)
        assertNoOrphanReminder(newNext)
    }

    @Test
    fun `继续生成沿用原回答快照 当前状态变了也不重算`() {
        // 原回答 a2 的快照是 s2（STOPPED 才能继续生成）
        val target = assistant("a2", "q2", meta = s2, status = MessageStatus.STOPPED)
        val prior = listOf(user("q1"), assistant("a1", "q1", meta = s1), user("q2"))
        // 生成 a2 时的请求（当前快照就是 a2 自己的 s2）
        val original = replayRequestMessages(prior, emptySet(), currentSnapshot = target.metaReminder)
        assertEquals(
            listOf(ROLE_LATEST_REMINDER, ROLE_USER, "assistant", ROLE_LATEST_REMINDER, ROLE_USER),
            roles(original),
        )
        assertEquals(listOf(s1, "问-q1", "答-a1", s2, "问-q2"), original.map { it.content })

        // 现在日期/地点已经变成 s3，续写仍传原回答的 s2：请求前缀与原请求逐字相同，再追加半截回答
        val continued = replayRequestMessages(prior, emptySet(), currentSnapshot = target.metaReminder) +
            ChatMessage("assistant", target.text)
        assertEquals(original, continued.take(original.size))
        assertEquals(s2, continued[3].content)
        assertFalse("续写不能按当下重算成新快照", continued.any { it.content == s3 })
        assertNoOrphanReminder(continued.dropLast(1))
    }

    @Test
    fun `继续生成的老回答没有快照时不补发当前状态`() {
        val target = assistant("a2", "q2", meta = null, status = MessageStatus.STOPPED)
        val prior = listOf(user("q1"), assistant("a1", "q1", meta = null), user("q2"))
        val out = replayRequestMessages(prior, emptySet(), currentSnapshot = target.metaReminder) +
            ChatMessage("assistant", target.text)
        assertEquals(listOf("user", "assistant", "user", "assistant"), roles(out))
        assertFalse(out.any { it.role == ROLE_LATEST_REMINDER })
    }

    @Test
    fun `提醒永远紧跟提问 任何重放结果里都没有孤立提醒`() {
        val cases = listOf(
            listOf(user("q1")) to s1,
            listOf(user("q1"), assistant("a1", "q1", meta = s4), user("q2")) to s4,
            listOf(user("q1"), assistant("a1", "q1", meta = s1, status = MessageStatus.FAILED), user("q2")) to s2,
            listOf(user("q1"), assistant("a1", "q1", meta = null), user("q2")) to s4,
            listOf(user("q1"), assistant("a1", "q1", meta = s1), user("q2"), assistant("a2", "q2", meta = s2), user("q3")) to s1,
        )
        cases.forEach { (rows, current) ->
            val out = replayRequestMessages(rows, emptySet(), currentSnapshot = current)
            assertNoOrphanReminder(out)
            // 不会出现两条连续提醒
            out.zipWithNext().forEach { (a, b) ->
                assertFalse("不能有连续提醒：${roles(out)}", a.role == ROLE_LATEST_REMINDER && b.role == ROLE_LATEST_REMINDER)
            }
        }
    }
}
