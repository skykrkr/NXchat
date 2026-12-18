package com.namezx.nxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * 导入导出的纯逻辑：
 * 选择器显示名清洗、导入副本落盘与失败保护、旧归档清理、下载文件名去重。
 *
 * 系统选择器 / MediaStore / 分享面板本身要真机或仪器测试才碰得到，这里只钉住能在 JVM 上证明的部分。
 */
class ArchiveTransferTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ---------- 导入文件名：去路径、补 .zip、空名回落 ----------

    @Test
    fun `导入文件名_正常的zip原样保留`() {
        assertEquals("deepseek_data-2030-05-06.zip", archiveImportFileName("deepseek_data-2030-05-06.zip"))
        assertEquals("聊天记录备份.zip", archiveImportFileName("聊天记录备份.zip"))
    }

    @Test
    fun `导入文件名_没有zip后缀就补上`() {
        assertEquals("聊天记录备份.zip", archiveImportFileName("聊天记录备份"))
        assertEquals("archive.tar.gz.zip", archiveImportFileName("archive.tar.gz"))
    }

    @Test
    fun `导入文件名_zip后缀大小写不敏感且保留原写法`() {
        assertEquals("BACKUP.ZIP", archiveImportFileName("BACKUP.ZIP"))
        assertEquals("Backup.Zip", archiveImportFileName("Backup.Zip"))
    }

    @Test
    fun `导入文件名_去掉路径只取最后一段`() {
        assertEquals("evil.zip", archiveImportFileName("../../evil.zip"))
        assertEquals("x.zip", archiveImportFileName("../dir/sub/x.zip"))
        // 合成样例在运行时用几段字符串拼成盘符路径：源码不出现字面盘符路径，免得导出时的
        // 本机路径扫描把测试输入当成真实路径改写掉
        assertEquals("b.zip", archiveImportFileName("C:" + "\\" + "Users" + "\\" + "someone" + "\\" + "b.zip"))
        assertEquals("c.zip", archiveImportFileName("a/b\\c"))
    }

    @Test
    fun `导入文件名_空名空白与点号回落import_zip`() {
        assertEquals("import.zip", archiveImportFileName(null))
        assertEquals("import.zip", archiveImportFileName(""))
        assertEquals("import.zip", archiveImportFileName("   "))
        assertEquals("import.zip", archiveImportFileName("dir/"))
        assertEquals("import.zip", archiveImportFileName("."))
        assertEquals("import.zip", archiveImportFileName(".."))
    }

    @Test
    fun `导入文件名_前后空白会被去掉`() {
        assertEquals("备份.zip", archiveImportFileName("  备份.zip  "))
    }

    // ---------- 复制进归档目录：同名覆盖、失败不毁旧文件 ----------

    @Test
    fun `复制进归档目录_写出文件且不留临时文件`() {
        val dir = tmp.newFolder("archive")
        val target = copyArchiveInto(ByteArrayInputStream("hello".toByteArray()), dir, "a.zip")
        assertEquals("a.zip", target.name)
        assertEquals(dir.canonicalFile, target.parentFile!!.canonicalFile)
        assertEquals("hello", target.readText())
        assertEquals(listOf("a.zip"), dir.list()!!.toList())
    }

    @Test
    fun `复制进归档目录_同名旧归档直接覆盖`() {
        val dir = tmp.newFolder("archive")
        val existing = File(dir, "a.zip").apply { writeText("old-content") }
        val target = copyArchiveInto(ByteArrayInputStream("new".toByteArray()), dir, "a.zip")
        assertEquals(existing.canonicalFile, target.canonicalFile)
        assertEquals("new", existing.readText())
        assertEquals(listOf("a.zip"), dir.list()!!.toList())
    }

    @Test
    fun `复制进归档目录_目录不存在会创建`() {
        val dir = File(tmp.root, "fresh/archive")
        val target = copyArchiveInto(ByteArrayInputStream("x".toByteArray()), dir, "a.zip")
        assertEquals("x", target.readText())
    }

    @Test
    fun `复制中途失败_旧归档原样保留且临时文件被清掉`() {
        val dir = tmp.newFolder("archive")
        val existing = File(dir, "a.zip").apply { writeText("old-content") }
        val broken = object : InputStream() {
            private var readCount = 0
            override fun read(): Int {
                if (readCount < 4) {
                    readCount++
                    return 'x'.code
                }
                throw IOException("读取中断")
            }
        }
        try {
            copyArchiveInto(broken, dir, "a.zip")
            fail("读取中断应当抛出来")
        } catch (e: IOException) {
            assertEquals("读取中断", e.message)
        }
        assertEquals("old-content", existing.readText())
        assertEquals(listOf("a.zip"), dir.list()!!.toList())
    }

    @Test
    fun `复制失败且原本没有同名文件_目录里什么都不留`() {
        val dir = tmp.newFolder("archive")
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("打不开")
        }
        try {
            copyArchiveInto(broken, dir, "new.zip")
            fail("应当抛出")
        } catch (_: IOException) {
        }
        assertTrue(dir.list()!!.isEmpty())
    }

    // ---------- 导入失败：只删本次副本，旧 zip 保留 ----------

    @Test
    fun `导入失败后只删本次副本_旧zip与非zip文件保留`() {
        val dir = tmp.newFolder("archive")
        val old = File(dir, "deepseek_data-old.zip").apply { writeText("old-good") }
        val note = File(dir, "note.txt").apply { writeText("keep") }
        // 复制阶段成功：本次副本已经落到归档目录，随后解析/写库失败
        val copied = copyArchiveInto(ByteArrayInputStream("not-a-zip".toByteArray()), dir, "bad.zip")
        assertTrue(copied.exists())

        assertTrue(discardFailedImportCopy(copied))

        assertFalse("本次刚复制的失败副本要删掉", copied.exists())
        assertTrue("旧 zip 必须保留", old.exists())
        assertEquals("old-good", old.readText())
        assertTrue("非 zip 文件不碰", note.exists())
        assertEquals(listOf("deepseek_data-old.zip", "note.txt"), dir.list()!!.sorted())
    }

    @Test
    fun `失败清理时副本不存在也算成功_目录里其它文件不动`() {
        val dir = tmp.newFolder("archive")
        val old = File(dir, "old.zip").apply { writeText("old") }
        assertTrue(discardFailedImportCopy(File(dir, "never-copied.zip")))
        assertEquals(listOf("old.zip"), dir.list()!!.toList())
        assertTrue(old.exists())
    }

    // ---------- 旧归档清理：只保留本次导入的这一份 ----------

    @Test
    fun `导入成功后清理旧zip_只保留本次这一份且不碰非zip与子目录`() {
        val dir = tmp.newFolder("archive")
        val keep = File(dir, "new.zip").apply { writeText("new") }
        val oldLower = File(dir, "old-1.zip").apply { writeText("1") }
        val oldUpper = File(dir, "OLD.ZIP").apply { writeText("2") }
        val note = File(dir, "note.txt").apply { writeText("keep") }
        val dirNamedZip = File(dir, "folder.zip").apply { mkdirs() }
        File(dirNamedZip, "inner.zip").apply { writeText("inner") }
        val plainDir = File(dir, "sub").apply { mkdirs() }
        val nestedZip = File(plainDir, "nested.zip").apply { writeText("nested") }

        val removed = removeOtherArchiveZips(dir, keep)

        assertEquals(listOf("OLD.ZIP", "old-1.zip"), removed)
        assertTrue(keep.exists())
        assertFalse(oldLower.exists())
        assertFalse(oldUpper.exists())
        assertTrue(note.exists())
        assertTrue(dirNamedZip.isDirectory)
        assertTrue(File(dirNamedZip, "inner.zip").exists())
        assertTrue(nestedZip.exists())
    }

    @Test
    fun `旧归档清理_没有旧zip时返回空且保留本次文件`() {
        val dir = tmp.newFolder("archive")
        val keep = File(dir, "only.zip").apply { writeText("only") }
        assertTrue(removeOtherArchiveZips(dir, keep).isEmpty())
        assertTrue(keep.exists())
    }

    @Test
    fun `旧归档清理_同名副本不算旧文件`() {
        val dir = tmp.newFolder("archive")
        val keep = File(dir, "same.zip").apply { writeText("new") }
        // 传入的 keep 与目录里的文件可能不是同一个 File 实例，按规范化路径比较
        val removed = removeOtherArchiveZips(dir, File(dir, "./same.zip"))
        assertTrue(removed.isEmpty())
        assertEquals("new", keep.readText())
    }

    // ---------- 下载文件名：沿用旧格式，同名追加序号 ----------

    @Test
    fun `导出文件名沿用deepseek_data前缀与时分秒`() {
        assertEquals("deepseek_data-2030-05-06-101112.zip", archiveExportFileName("2030-05-06-101112"))
    }

    @Test
    fun `下载目录没有同名文件时用基准名`() {
        val base = archiveExportFileName("2030-05-06-101112")
        assertEquals(base, uniqueDownloadFileName(base, emptyList()))
        assertEquals(base, uniqueDownloadFileName(base, listOf("deepseek_data-2030-05-06-101111.zip", "other.zip")))
    }

    @Test
    fun `下载目录同名时依次追加2和3`() {
        val base = archiveExportFileName("2030-05-06-101112")
        val second = "deepseek_data-2030-05-06-101112-2.zip"
        val third = "deepseek_data-2030-05-06-101112-3.zip"
        assertEquals(second, uniqueDownloadFileName(base, listOf(base)))
        assertEquals(third, uniqueDownloadFileName(base, listOf(base, second)))
        assertEquals(
            "deepseek_data-2030-05-06-101112-4.zip",
            uniqueDownloadFileName(base, listOf(base, second, third)),
        )
    }

    @Test
    fun `下载目录同名判断不区分大小写`() {
        val base = archiveExportFileName("2030-05-06-101112")
        assertEquals(
            "deepseek_data-2030-05-06-101112-2.zip",
            uniqueDownloadFileName(base, listOf(base.uppercase())),
        )
    }

    // ---------- 选择器 MIME ----------

    @Test
    fun `选择器至少放行三种zip类型`() {
        val types = ARCHIVE_PICKER_MIME_TYPES.toSet()
        assertTrue(types.containsAll(setOf("application/zip", "application/x-zip-compressed", "application/octet-stream")))
    }
}
