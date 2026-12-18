package com.namezx.nxchat.ui.chat.selection

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 原地选择的状态机：进入 / 退出 / 换一条消息 / 换一种选法，以及「复制整条」拿到的文本。
 *
 * 为什么要单独守这一层：界面上「拉得出选区、复制得了」看着就是好了，但漏掉的状态
 * （会话计数没还回去、工具条留着上一条的矩形与回调）只有连着操作第二条消息时才现形，
 * 而这类路径靠手点是撞不稳的。都是纯状态断言，不需要 Android 环境。
 */
class InPlaceSelectionStateTest {

    private val sampleRect = Rect(0f, 0f, 120f, 40f)

    // ---- 进入 / 退出 ----

    @Test
    fun `进入原地选择后处于选择态并开了一次会话`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "第一条正文")
        assertTrue(state.active)
        assertEquals("m1", state.inPlace?.messageId)
        assertEquals("第一条正文", state.inPlace?.bodyText)
        assertEquals(1, state.registry.sessionCount)
    }

    @Test
    fun `退出后状态干净：没有选中、会话计数归零、工具条收起`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "第一条正文")
        state.toolbar.show(sampleRect, copy = {})
        state.close()
        assertFalse(state.active)
        assertNull(state.inPlace)
        assertNull(state.atomic)
        assertEquals(0, state.registry.sessionCount)
        assertFalse(state.toolbar.visible)
        assertNull(state.toolbar.anchor)
        assertNull(state.toolbar.onCopy)
    }

    @Test
    fun `重复退出不会把会话计数减成负数`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "第一条正文")
        state.close()
        state.close()
        assertEquals(0, state.registry.sessionCount)
        assertFalse(state.active)
    }

    @Test
    fun `还没进入选择态时状态是空的`() {
        val state = TextSelectionState()
        assertFalse(state.active)
        assertNull(state.inPlace)
        assertEquals(0, state.registry.sessionCount)
    }

    // ---- 换一条消息 ----

    @Test
    fun `换一条消息仍在选择态且只算一次会话`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "甲")
        state.selectInPlace("m2", "乙")
        assertTrue(state.active)
        assertEquals("m2", state.inPlace?.messageId)
        assertEquals("乙", state.inPlace?.bodyText)
        assertEquals(1, state.registry.sessionCount)
    }

    @Test
    fun `换一条消息会清掉上一条的选区矩形与复制回调`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "甲")
        state.toolbar.show(sampleRect, copy = {})
        state.selectInPlace("m2", "乙")
        assertFalse(state.toolbar.visible)
        assertNull(state.toolbar.anchor)
        assertNull(state.toolbar.onCopy)
    }

    // ---- 与原子选中互斥 ----

    @Test
    fun `从原地选择切到原子块时原地状态清空且计数不变`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "甲")
        val payload = AtomicPayload("m1#b0", AtomicKind.Code, "val a = 1")
        state.selectAtomic(payload)
        assertNull(state.inPlace)
        assertEquals(payload, state.atomic)
        assertTrue(state.active)
        assertEquals(1, state.registry.sessionCount)
    }

    @Test
    fun `从原子块切回原地选择时原子状态清空`() {
        val state = TextSelectionState()
        state.selectAtomic(AtomicPayload("m1#b0", AtomicKind.Image, "https://example.com/a.png"))
        state.selectInPlace("m1", "甲")
        assertNull(state.atomic)
        assertEquals("m1", state.inPlace?.messageId)
        assertEquals(1, state.registry.sessionCount)
    }

    // ---- 工具条状态 ----

    @Test
    fun `还没有拉出选区时工具条贴正文且只给复制整条`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "甲")
        state.toolbar.showAt(sampleRect)
        assertTrue(state.toolbar.visible)
        assertEquals(sampleRect, state.toolbar.anchor)
        // 框架没给选区时没有复制回调 → 卡片上只剩「复制整条」，不给点了没反应的灰键
        assertNull(state.toolbar.onCopy)
    }

    @Test
    fun `拉出选区后工具条带上框架给的复制回调`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "甲")
        val copy: () -> Unit = {}
        state.toolbar.show(sampleRect, copy)
        assertTrue(state.toolbar.visible)
        assertEquals(sampleRect, state.toolbar.anchor)
        assertEquals(copy, state.toolbar.onCopy)
    }

    @Test
    fun `框架收起工具条时不再显示`() {
        val state = TextSelectionState()
        state.toolbar.show(sampleRect, copy = {})
        state.toolbar.hide()
        assertFalse(state.toolbar.visible)
    }

    // ---- 进入选择态时补的那一次长按 ----

    @Test
    fun `进入原地选择会记下手指按住的那一块与那个点`() {
        val state = TextSelectionState()
        val press = Offset(100f, 200f)
        state.selectInPlace(
            messageId = "m1",
            bodyText = "甲",
            pressedUnit = "m1#b0",
            press = press,
            holdMillis = 650L,
        )
        assertEquals("m1#b0", state.inPlace?.pressedUnit)
        assertEquals(press, state.inPlace?.seed?.root)
        assertEquals(650L, state.inPlace?.seed?.holdMillis)
    }

    @Test
    fun `退出选择态会让还没派发的合成长按作废`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "甲", pressedUnit = "u#m1", press = Offset(1f, 2f), holdMillis = 650L)
        val seed = state.inPlace?.seed!!
        val token = seed.claim()
        assertNotNull(token)
        state.close()
        assertFalse(seed.isLive(token!!))
    }

    @Test
    fun `换一条消息会让上一条还没派发的合成长按作废`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "甲", pressedUnit = "u#m1", press = Offset(1f, 2f), holdMillis = 650L)
        val first = state.inPlace?.seed!!
        state.selectInPlace("m2", "乙", pressedUnit = "u#m2", press = Offset(3f, 4f), holdMillis = 650L)
        assertFalse(first.isLive(1))
        assertEquals(Offset(3f, 4f), state.inPlace?.seed?.root)
    }

    @Test
    fun `没给按住点时不补长按`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "甲")
        assertNull(state.inPlace?.seed)
    }

    @Test
    fun `按住点与兜底点分别记下：兜底点用于没落地时改派`() {
        val state = TextSelectionState()
        state.selectInPlace(
            messageId = "m1",
            bodyText = "甲",
            pressedUnit = "m1#b0",
            press = Offset(100f, 200f),
            holdMillis = 650L,
            fallback = Offset(30f, 240f),
        )
        assertEquals(Offset(100f, 200f), state.inPlace?.seed?.root)
        assertEquals(Offset(30f, 240f), state.inPlace?.seed?.fallback)
    }

    @Test
    fun `算不出兜底点时保留按住点`() {
        val state = TextSelectionState()
        state.selectInPlace(
            messageId = "m1",
            bodyText = "甲",
            pressedUnit = "m1#b0",
            press = Offset(100f, 200f),
            holdMillis = 650L,
        )
        assertEquals(Offset(100f, 200f), state.inPlace?.seed?.root)
        assertNull(state.inPlace?.seed?.fallback)
    }

    // ---- 选择目标：回答正文 vs 展开的思考栏 ----

    @Test
    fun `默认选择目标是回答正文`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "回答正文")
        assertEquals(InPlaceTarget.Body, state.inPlace?.target)
        assertFalse(state.inPlace?.target == InPlaceTarget.Think)
        // 直接构造的旧用法也默认正文
        assertEquals(InPlaceTarget.Body, InPlaceSelection("m1", "回答正文").target)
    }

    @Test
    fun `思考目标由展开的思考菜单进入并带上思考全文`() {
        val state = TextSelectionState()
        state.selectInPlace(
            messageId = "m1",
            bodyText = "先想一步\n再想一步",
            pressedUnit = "m1#think",
            press = Offset(100f, 200f),
            holdMillis = 650L,
            target = InPlaceTarget.Think,
        )
        val target = state.inPlace!!
        assertEquals(InPlaceTarget.Think, target.target)
        assertEquals("先想一步\n再想一步", target.bodyText)
        assertEquals("m1#think", target.pressedUnit)
        assertTrue(state.active)
        assertEquals(1, state.registry.sessionCount)
    }

    @Test
    fun `思考目标复制整条同样洗掉 markdown 与引用标记`() {
        val target = InPlaceSelection(
            messageId = "m1",
            bodyText = "看 **重点** 和 `code`，详见[文档](https://example.com/a) 与角标[citation:3]。",
            target = InPlaceTarget.Think,
        )
        assertEquals("看 重点 和 code，详见文档 与角标。", target.copyAllText)
    }

    @Test
    fun `思考选择换成正文选择时旧选区与旧长按一起作废且计数不变`() {
        val state = TextSelectionState()
        state.selectInPlace(
            messageId = "m1",
            bodyText = "思考",
            pressedUnit = "m1#think",
            press = Offset(1f, 2f),
            holdMillis = 650L,
            target = InPlaceTarget.Think,
        )
        val seed = state.inPlace?.seed!!
        val token = seed.claim()!!
        state.toolbar.show(sampleRect, copy = {})
        state.selectInPlace(
            messageId = "m1",
            bodyText = "回答正文",
            pressedUnit = "m1#b0",
            press = Offset(3f, 4f),
            holdMillis = 650L,
        )
        assertFalse(seed.isLive(token))
        assertEquals(InPlaceTarget.Body, state.inPlace?.target)
        assertEquals("回答正文", state.inPlace?.bodyText)
        assertFalse(state.toolbar.visible)
        assertNull(state.toolbar.onCopy)
        assertEquals(1, state.registry.sessionCount)
    }

    @Test
    fun `长按菜单口径_展开思考走思考内容_折叠思考与普通单元走回答正文`() {
        assertEquals(
            PressMenuTarget(text = "思考全文", target = InPlaceTarget.Think),
            pressMenuTarget(answerText = "回答正文", thinkText = "思考全文", thinkExpanded = true),
        )
        // 折叠态不可选：保持旧的回答正文口径
        assertEquals(
            PressMenuTarget(text = "回答正文", target = InPlaceTarget.Body),
            pressMenuTarget(answerText = "回答正文", thinkText = "思考全文", thinkExpanded = false),
        )
        // 不是思考单元（正文块 / 用户气泡）：thinkText 为 null
        assertEquals(
            PressMenuTarget(text = "回答正文", target = InPlaceTarget.Body),
            pressMenuTarget(answerText = "回答正文", thinkText = null, thinkExpanded = false),
        )
        // 空思考不会被选成思考目标（思考为空时不会产出 Think 单元，这里再兜一层）
        assertEquals(
            PressMenuTarget(text = "", target = InPlaceTarget.Body),
            pressMenuTarget(answerText = "", thinkText = null, thinkExpanded = true),
        )
    }

    // ---- 复制整条拿到的文本 ----

    @Test
    fun `复制整条拿到的是整条正文而不是某一块`() {
        val target = InPlaceSelection("m1", "第一段\n\n第二段\n\n第三段")
        assertEquals("第一段\n\n第二段\n\n第三段", target.copyAllText)
    }

    @Test
    fun `复制整条把行内标记洗掉`() {
        val target = InPlaceSelection("m1", "看 **重点** 和 `code`，详见[文档](https://example.com/a)")
        assertEquals("看 重点 和 code，详见文档", target.copyAllText)
    }

    @Test
    fun `复制整条保留代码正文与块的先后顺序`() {
        val body = "标题\n\n```kotlin\nval a = 1\n```\n\n结尾"
        val text = InPlaceSelection("m1", body).copyAllText
        assertFalse(text.contains("```"))
        assertTrue(text.contains("val a = 1"))
        assertTrue(text.indexOf("标题") < text.indexOf("val a = 1"))
        assertTrue(text.indexOf("val a = 1") < text.indexOf("结尾"))
    }

    @Test
    fun `复制整条抹掉引用角标`() {
        val target = InPlaceSelection("m1", "答案是四十二[citation:3]。")
        assertEquals("答案是四十二。", target.copyAllText)
    }

    // ---- 补按闸门与进入前钩子 ----

    @Test
    fun `进入原地选择后补按闸门先关着_放行当前这一次才打开`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "甲", pressedUnit = "m1#b0", press = Offset(1f, 2f), holdMillis = 650L)
        val target = state.inPlace!!
        assertFalse(state.seedReady)
        state.releaseSeed(target)
        assertTrue(state.seedReady)
    }

    @Test
    fun `旧选择的放行不会打开新选择的闸门`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "甲", pressedUnit = "m1#b0", press = Offset(1f, 2f), holdMillis = 650L)
        val first = state.inPlace!!
        state.selectInPlace("m2", "乙", pressedUnit = "m2#b0", press = Offset(3f, 4f), holdMillis = 650L)
        state.releaseSeed(first)
        assertFalse(state.seedReady)
        state.releaseSeed(state.inPlace!!)
        assertTrue(state.seedReady)
    }

    @Test
    fun `进入前钩子在原地选择状态改变之前被调用`() {
        val state = TextSelectionState()
        var calls = 0
        var wasEmptyInside = false
        state.beforeInPlace = {
            calls++
            wasEmptyInside = state.inPlace == null
        }
        state.selectInPlace("m1", "甲", pressedUnit = "m1#b0")
        assertEquals(1, calls)
        assertTrue(wasEmptyInside)
        assertEquals("m1", state.inPlace?.messageId)
    }

    @Test
    fun `退出选择或切到原子选择后补按闸门复位`() {
        val state = TextSelectionState()
        state.selectInPlace("m1", "甲", pressedUnit = "m1#b0")
        assertFalse(state.seedReady)
        state.close()
        assertTrue(state.seedReady)

        state.selectInPlace("m1", "甲", pressedUnit = "m1#b0")
        assertFalse(state.seedReady)
        state.selectAtomic(AtomicPayload("m1#b0", AtomicKind.Code, "val a = 1"))
        assertTrue(state.seedReady)
    }
}
