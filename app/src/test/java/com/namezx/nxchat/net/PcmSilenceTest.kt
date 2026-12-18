package com.namezx.nxchat.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「录到的是不是静音」这个判断决定了两处行为：录满 1 秒全零要不要主动收尾、
 * 以及要不要白跑一次转写请求。判断错了要么让用户按着空等，要么把真说的话丢掉，
 * 所以把边界（空数组、单字节、只看前 N 字节）逐条钉住。
 */
class PcmSilenceTest {

    @Test
    fun `全零采样算没声音`() {
        // 模拟器没接麦克风、系统把输入静音时的真实读数就是全零
        assertFalse(PcmSilence.hasSound(ByteArray(32_000)))
    }

    @Test
    fun `空音频算没声音`() {
        assertFalse(PcmSilence.hasSound(ByteArray(0)))
    }

    @Test
    fun `只要有一个非零字节就算有声音`() {
        val samples = ByteArray(1000)
        samples[777] = 0x01
        assertTrue(PcmSilence.hasSound(samples))
    }

    @Test
    fun `负采样点也算有声音`() {
        // 16-bit 小端里 -1 是 0xFF 0xFF：一个非零字节就够，别按正数判断
        val samples = ByteArray(64)
        samples[0] = 0xFF.toByte()
        assertTrue(PcmSilence.hasSound(samples))
    }

    @Test
    fun `只扫前 length 个字节`() {
        // 缓冲区是复用的：read 之后的那截尾巴是上一轮的旧数据，不能算进这次判断
        val buffer = ByteArray(100)
        buffer[90] = 0x7F
        assertFalse(PcmSilence.hasSound(buffer, length = 50))
        assertTrue(PcmSilence.hasSound(buffer, length = 100))
    }

    @Test
    fun `length 大于缓冲区时按缓冲区全长算`() {
        val buffer = ByteArray(10)
        buffer[9] = 0x0F
        assertTrue(PcmSilence.hasSound(buffer, length = 999))
    }
}
