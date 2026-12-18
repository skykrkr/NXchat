package com.namezx.nxchat

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 软键盘由 Compose 的 imePadding 统一处理：Manifest 指定 adjustResize，
 * Activity 让窗口不替内容让位，两者缺一都会在真机上出现窗口平移与 insets 叠加。
 */
class MainActivityWindowConfigTest {
    private fun source(relative: String): File {
        val candidates = listOf(File(relative), File("app/$relative"))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $relative（工作目录 ${File(".").absolutePath}）")
    }

    @Test
    fun mainActivityLeavesImeInsetsToCompose() {
        val manifest = source("src/main/AndroidManifest.xml")
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)
        val activities = document.getElementsByTagName("activity")
        var softInputMode: String? = null
        for (index in 0 until activities.length) {
            val activity = activities.item(index) as org.w3c.dom.Element
            if (activity.getAttribute("android:name") == ".MainActivity") {
                softInputMode = activity.getAttribute("android:windowSoftInputMode")
            }
        }
        assertEquals("adjustResize", softInputMode)

        val activitySource = source("src/main/java/com/namezx/nxchat/MainActivity.kt").readText()
        assertTrue(
            "MainActivity 需要在 setContent 前调用 setDecorFitsSystemWindows(window, false)",
            activitySource.contains("WindowCompat.setDecorFitsSystemWindows(window, false)"),
        )
    }
}
