package com.namezx.nxchat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分发型「只用 flash」的两道闸：
 * ① 模型选项清单 [RELEASE_MODELS] 只含 deepseek-flash；
 * ② [releaseModel] 把老数据/脏数据里的模型名归一化回 flash。
 *
 * 为什么只测纯函数：Prefs 依赖 Android 的 SharedPreferences，纯 JVM 单测造不出来；
 * 而 Prefs.model 的读口、写口与启动迁移共用这一个函数，钉住它等于钉住了三条路径的归一化结果。
 */
class ReleaseModelTest {

    @Test
    fun `分发型模型清单只有 flash`() {
        assertEquals(listOf("deepseek-flash"), RELEASE_MODELS)
    }

    @Test
    fun `已下架与未知模型值一律回落 flash`() {
        // 老版本存下的 v4-pro、空白、大小写或带空格写法、其它未知值、null：读出来都只能是 flash
        assertEquals("deepseek-flash", releaseModel("deepseek-flash"))
        assertEquals("deepseek-flash", releaseModel("deepseek-v4-pro"))
        assertEquals("deepseek-flash", releaseModel(null))
        assertEquals("deepseek-flash", releaseModel(""))
        assertEquals("deepseek-flash", releaseModel("   "))
        assertEquals("deepseek-flash", releaseModel("DEEPSEEK-FLASH"))
        assertEquals("deepseek-flash", releaseModel(" deepseek-flash "))
        assertEquals("deepseek-flash", releaseModel("deepseek-chat"))
    }

    @Test
    fun `归一化结果永远在分发型清单内`() {
        val samples = listOf(null, "", " ", "deepseek-flash", "deepseek-v4-pro", "deepseek-reasoner", "garbage")
        samples.forEach { stored ->
            val result = releaseModel(stored)
            assertTrue("存储值 $stored 归一化后应为清单内模型", result in RELEASE_MODELS)
            assertEquals("存储值 $stored 应回落 flash", "deepseek-flash", result)
        }
    }
}
