package com.namezx.nxchat.ui.chat

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.unit.dp
import com.namezx.nxchat.ui.components.ChatDemoSendIcon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 测什么：发送键箭头图标的基本规格——它是 16×16 视口、默认 16dp 的单路径矢量，
 * 路径数据来自开源 chat-demo 的 `IconSendOutline16`（MIT）。
 *
 * 为什么值得测：发送键的箭头是自绘矢量而不是字体字符或系统箭头；路径节点一旦为空，
 * 界面上就是一颗没有箭头的蓝色圆，肉眼看不出原因。这里锁住「图标能建出来、有内容、尺寸对」。
 */
class SendArrowGeometryTest {

    @Test
    fun `发送箭头是十六视口的单路径矢量`() {
        val icon = ChatDemoSendIcon
        assertEquals("视口宽", 16f, icon.viewportWidth, 0.001f)
        assertEquals("视口高", 16f, icon.viewportHeight, 0.001f)
        val paths = icon.root.filterIsInstance<VectorPath>()
        assertEquals("只有一条填充路径", 1, paths.size)
        val path = paths.single()
        assertTrue("路径节点不能为空", path.pathData.isNotEmpty())
        val fill = path.fill as? SolidColor
        assertEquals("填充色为纯黑（由 Icon 的 tint 着色）", 0xFF000000.toInt(), fill?.value?.toArgb())
    }

    @Test
    fun `发送箭头默认尺寸为十六dp`() {
        val icon = ChatDemoSendIcon
        assertEquals("默认宽", 16.dp, icon.defaultWidth)
        assertEquals("默认高", 16.dp, icon.defaultHeight)
        assertEquals("图标名", "SendOutline16", icon.name)
    }
}
