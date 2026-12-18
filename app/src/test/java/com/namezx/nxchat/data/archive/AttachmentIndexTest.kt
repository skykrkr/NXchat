package com.namezx.nxchat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 按会话索引附件条目：**同一个附件，两种目录结构都要取到；取不到要能判成「没有」**。
 *
 * 为什么这是一层独立的纯函数：附件查找是「静默丢图」的唯一入口。
 * 早期实现在读到图片条目时才回头查有没有被引用过，于是任何改变条目顺序、目录名、
 * 文件名前缀的第三方重打包都让图片悄悄消失（导入照样报成功）。这层逻辑用纯字符串跑，
 * 才能把「官方写法 / 重打包写法 / 真的没有」三种情况逐一钉住。
 */
class AttachmentIndexTest {

    // ---------- 条目名解析：认哪些目录写法 ----------

    @Test
    fun 官方布局_认成会话目录且不算重打包() {
        val entry = AttachmentIndex.parse("chat_sessions/s1_files/f1_a.png")
        assertNotNull(entry)
        assertEquals("s1", entry!!.sessionId)
        assertFalse("官方布局要按原目录解析（越界条目才识别得出来）", entry.repacked)
    }

    @Test
    fun 重打包_多套一层目录() {
        val entry = AttachmentIndex.parse("chat_sessions/s1/files/f1_a.png")
        assertNotNull(entry)
        assertEquals("s1", entry!!.sessionId)
        assertTrue(entry.repacked)
    }

    @Test
    fun 重打包_换了根目录名() {
        for (root in listOf("files", "attachments", "images", "uploads")) {
            val entry = AttachmentIndex.parse("$root/s1/a.png")
            assertNotNull("$root/ 这种根目录名要认", entry)
            assertEquals("s1", entry!!.sessionId)
            assertTrue(entry.repacked)
        }
    }

    @Test
    fun 重打包_会话图片目录提到了根上() {
        val entry = AttachmentIndex.parse("s1_files/a.png")
        assertNotNull(entry)
        assertEquals("s1", entry!!.sessionId)
        assertTrue(entry.repacked)
    }

    @Test
    fun 会话JSON本身不是附件条目() {
        assertNull("chat_sessions/s1.json 是会话本体", AttachmentIndex.parse("chat_sessions/s1.json"))
        assertNull("随便一个目录不猜", AttachmentIndex.parse("notes/readme.txt"))
        assertNull(AttachmentIndex.parse("manifest.json"))
    }

    // ---------- 按会话解析：命中 / 兜底 / 未命中 ----------

    private val officialPath = "chat_sessions/s1_files/f1_a.png"

    private fun indexOf(vararg paths: String, sessions: Set<String> = setOf("s1")) =
        AttachmentIndex.build(paths.toList(), sessions)

    @Test
    fun 官方布局_引用与条目逐字一致时直接命中() {
        val index = indexOf(officialPath)
        val entry = index.resolve("s1", officialPath, "f1", "a.png")
        assertEquals(officialPath, entry?.path)
        assertFalse(entry!!.repacked)
    }

    @Test
    fun 目录被改_但文件名没变_按最后一段命中() {
        // 重打包把 chat_sessions/s1_files/ 换成了 files/s1/，文件名原样
        val index = indexOf("files/s1/f1_a.png")
        val entry = index.resolve("s1", officialPath, "f1", "a.png")
        assertEquals("files/s1/f1_a.png", entry?.path)
        assertTrue("取到的是重打包条目，落盘要按拍平口径", entry!!.repacked)
    }

    @Test
    fun 去掉了ID前缀_按原文件名命中() {
        val index = indexOf("files/s1/a.png")
        assertEquals("files/s1/a.png", index.resolve("s1", officialPath, "f1", "a.png")?.path)
    }

    @Test
    fun 换了别的ID前缀_按任意前缀加原文件名命中() {
        val index = indexOf("files/s1/prefix9_b.png")
        assertEquals("files/s1/prefix9_b.png", index.resolve("s1", null, "f9", "b.png")?.path)
    }

    @Test
    fun 没有export_path字段_靠文件名也能命中() {
        // 官方命名规则：{文件ID}_{原文件名}
        val byOfficialName = indexOf("files/s1/f1_a.png")
        assertEquals("files/s1/f1_a.png", byOfficialName.resolve("s1", null, "f1", "a.png")?.path)
        // 重打包只留原文件名
        val byPlainName = indexOf("files/s1/a.png")
        assertEquals("files/s1/a.png", byPlainName.resolve("s1", null, "f1", "a.png")?.path)
    }

    @Test
    fun 真的没有对应条目就是未命中() {
        val index = indexOf("files/s1/other.png")
        assertNull(index.resolve("s1", officialPath, "f1", "a.png"))
        assertNull("会话名下一张图都没有时也不许跨会话乱取", index.resolve("s1", null, "f1", "a.png"))
    }

    @Test
    fun 不许跨会话取图() {
        val index = indexOf("files/s2/a.png", sessions = setOf("s1", "s2"))
        assertNull("s1 的引用只能命中 s1 目录下的条目", index.resolve("s1", "chat_sessions/s1_files/a.png", "f1", "a.png"))
        assertEquals("files/s2/a.png", index.resolve("s2", null, "f1", "a.png")?.path)
    }

    @Test
    fun 未知会话的目录不建索引_免得吞掉未预期条目() {
        val index = indexOf("files/unknown/a.png", sessions = setOf("s1"))
        assertNull(index.sessionOf("files/unknown/a.png"))
        assertNull(index.resolve("unknown", null, "f1", "a.png"))
    }

    @Test
    fun 同名条目两种布局都在时优先官方布局() {
        val index = indexOf("files/s1/f1_a.png", officialPath)
        val entry = index.resolve("s1", officialPath, "f1", "a.png")
        assertEquals(officialPath, entry?.path)
        assertFalse(entry!!.repacked)
    }

    @Test
    fun 条目数是NFD引用是NFC也要对上() {
        // macOS 之类重打包会把文件名写成 NFD；两层都归一成 NFC 之后必须还是同一张图
        val nfc = "caf\u00e9.png"
        val nfd = java.text.Normalizer.normalize(nfc, java.text.Normalizer.Form.NFD)
        val index = indexOf("chat_sessions/s1_files/f1_$nfd")
        val entry = index.resolve("s1", "chat_sessions/s1_files/f1_$nfc", "f1", nfc)
        assertNotNull(entry)
        assertEquals("返回的必须是 ZIP 里的原始条目名（取字节要用它）", "chat_sessions/s1_files/f1_$nfd", entry!!.path)
    }

    @Test
    fun sessionOf_认得两种布局的条目() {
        val index = indexOf(officialPath, "files/s1/b.png")
        assertEquals("s1", index.sessionOf(officialPath))
        assertEquals("s1", index.sessionOf("files/s1/b.png"))
        assertNull(index.sessionOf("chat_sessions/s1.json"))
    }
}
