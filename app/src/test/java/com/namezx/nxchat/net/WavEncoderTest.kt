package com.namezx.nxchat.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WAV 封装是唯一能纯计算验证的一环，而头部任何一处写错服务端都会直接拒收
 * （表现为「语音识别失败」，看不出是本地封包的问题），所以逐字段验。
 */
class WavEncoderTest {

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun le16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String =
        String(bytes, offset, length, Charsets.US_ASCII)

    @Test
    fun `头部按 RIFF PCM 规范逐字段写对`() {
        val pcm = ByteArray(3200) // 16000Hz 单声道 16bit 下的 100ms
        val wav = WavEncoder.wrap(pcm)

        assertEquals(WavEncoder.HEADER_BYTES + pcm.size, wav.size)
        assertEquals("RIFF", ascii(wav, 0, 4))
        assertEquals(WavEncoder.HEADER_BYTES - 8 + pcm.size, le32(wav, 4))
        assertEquals("WAVE", ascii(wav, 8, 4))
        assertEquals("fmt ", ascii(wav, 12, 4))
        assertEquals(16, le32(wav, 16)) // fmt 子块长度
        assertEquals(1, le16(wav, 20)) // PCM
        assertEquals(1, le16(wav, 22)) // 单声道
        assertEquals(16_000, le32(wav, 24))
        assertEquals(32_000, le32(wav, 28)) // 字节率 = 采样率 × 1 声道 × 2 字节
        assertEquals(2, le16(wav, 32)) // 块对齐
        assertEquals(16, le16(wav, 34)) // 位深
        assertEquals("data", ascii(wav, 36, 4))
        assertEquals(pcm.size, le32(wav, 40))
    }

    @Test
    fun `采样数据原样搬进 data 段`() {
        val pcm = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        val wav = WavEncoder.wrap(pcm)
        assertTrue(wav.copyOfRange(WavEncoder.HEADER_BYTES, wav.size).contentEquals(pcm))
    }

    @Test
    fun `奇数字节被丢掉不留半个采样点`() {
        // 服务端按采样点解析，多出来的半个字节会让整个长度算错
        val wav = WavEncoder.wrap(ByteArray(5))
        assertEquals(WavEncoder.HEADER_BYTES + 4, wav.size)
        assertEquals(4, le32(wav, 40))
    }

    @Test
    fun `空音频只有头`() {
        val wav = WavEncoder.wrap(ByteArray(0))
        assertEquals(WavEncoder.HEADER_BYTES, wav.size)
        assertEquals(0, le32(wav, 40))
    }

    @Test
    fun `毫秒换算按 16kHz 单声道 16bit`() {
        assertEquals(1000L, WavEncoder.millisOf(32_000))
        assertEquals(500L, WavEncoder.millisOf(16_000))
        assertEquals(0L, WavEncoder.millisOf(0))
    }
}
