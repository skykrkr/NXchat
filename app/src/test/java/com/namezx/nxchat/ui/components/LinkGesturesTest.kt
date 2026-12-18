package com.namezx.nxchat.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * 链接的手势分工：**长按什么都不做，短按才打开**。
 *
 * 为什么值得单测：真机上的缺陷是「长按链接 → 松手直接拉起浏览器」，而且**没有报错**——
 * 看上去像是用户自己点了一下。手势本身跑在真实的 View 与事件流里，这台机器上起不了
 * Compose 界面测试，但「长按那一路不打开链接、点击那一路才打开」是回调层面的约定，
 * 可以在这里钉死；接线是否真的交给了 `onLongPress` 只能真机看。
 */
class LinkGesturesTest {

    /** 一条带链接的正文：「详见」0～2，链接「最新文档」2～6，句号 6。 */
    private val text: AnnotatedString = buildAnnotatedString {
        append("详见最新文档。")
        addStringAnnotation(LINK_URL_TAG, "https://example.com/doc", 2, 6)
    }

    @Test
    fun `长按不打开任何链接`() {
        var opened = 0
        val gestures = linkGestures(urlAt = { "https://example.com/doc" }, onOpenLink = { opened += 1 })
        gestures.onLongPress()
        assertEquals(0, opened)
    }

    @Test
    fun `短按落在链接上打开链接`() {
        val opened = mutableListOf<String>()
        val gestures = linkGestures(
            urlAt = { "https://example.com/doc" },
            onOpenLink = { opened += it },
        )
        gestures.onTap(Offset(20f, 10f))
        assertEquals(listOf("https://example.com/doc"), opened)
    }

    @Test
    fun `短按落在非链接的字上不打开`() {
        var opened = 0
        val gestures = linkGestures(urlAt = { null }, onOpenLink = { opened += 1 })
        gestures.onTap(Offset(1f, 1f))
        assertEquals(0, opened)
    }

    @Test
    fun `链接的字符区间能查到 url`() {
        // 命中测试的判据就是这个映射：偏移落在链接区间里才有得开
        assertEquals(null, linkUrlAtOffset(text, 0))
        assertEquals("https://example.com/doc", linkUrlAtOffset(text, 2))
        assertEquals("https://example.com/doc", linkUrlAtOffset(text, 5))
        assertEquals(null, linkUrlAtOffset(text, 6))
    }

    @Test
    fun `失败点不抛异常也不误开`() {
        // 没量出布局时点击一律不算点中（量不出就没有命中区）
        var opened = 0
        val gestures = linkGestures(
            urlAt = { position -> linkUrlAt(text, layout = null, position = position) },
            onOpenLink = { opened += 1 },
        )
        gestures.onTap(Offset(20f, 10f))
        assertEquals(0, opened)
        // 空正文同理
        assertEquals(null, linkUrlAt(AnnotatedString(""), layout = null, position = Offset.Zero))
    }

    @Test
    fun `长按那一路必须存在：没有了就退回点击，长按会开浏览器`() {
        val gestures = linkGestures(urlAt = { null }, onOpenLink = { })
        assertNotNull(gestures.onLongPress)
    }

    @Test
    fun `行内解析出来的链接短按才开、长按与非链接字都不开`() {
        val a = mdInline("详见 [最新文档](https://example.com/doc)。")
        val at = a.text.indexOf("最新文档")
        var opened = 0
        // 落在链接上：长按不动手，短按才打开
        linkGestures(urlAt = { linkUrlAtOffset(a, at) }, onOpenLink = { opened += 1 }).onLongPress()
        assertEquals(0, opened)
        linkGestures(urlAt = { linkUrlAtOffset(a, at) }, onOpenLink = { opened += 1 })
            .onTap(Offset(1f, 1f))
        assertEquals(1, opened)
        // 落在同一行的非链接字上：短按也不打开（对照组）
        linkGestures(urlAt = { linkUrlAtOffset(a, 0) }, onOpenLink = { opened += 1 })
            .onTap(Offset(1f, 1f))
        assertEquals(1, opened)
    }
}
