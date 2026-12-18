package com.namezx.nxchat.net

/**
 * 把裸 PCM 数据封成 WAV（RIFF）字节。
 *
 * 为什么要自己封：语音识别接口只收 **WAV（单声道 16-bit PCM）或 Ogg Opus**
 * （上游网页前端 `src/services/api/speech.ts` 的 transcribe 注释与实现）。
 * Android 的 MediaRecorder 能出的容器只有 AMR/AAC/3GP，都不在受理范围内，
 * 所以录音走 AudioRecord 拿原始 PCM，再按 RIFF 头自己包一层。
 *
 * 参数与上游录音器一致（`src/services/speech/recorder.ts`：SAMPLE_RATE = 16000、
 * 单声道、16-bit 小端），这里不另选采样率——换了就要服务端也支持，属契约外改动。
 *
 * 这个文件只有纯计算，不碰 Android API，所以能在单元测试里直接验头部字节。
 */
internal object WavEncoder {

    /** 官方录音器的采样率；也是 ASR 期望的采样率。 */
    const val SAMPLE_RATE = 16_000

    /** 每个采样点 16 位 = 2 字节。 */
    private const val BYTES_PER_SAMPLE = 2

    /** 单声道。 */
    private const val CHANNELS = 1

    /** 标准 PCM 的 RIFF 头长度。 */
    const val HEADER_BYTES = 44

    /**
     * 给一段单声道 16-bit 小端 PCM 套上 WAV 头。
     *
     * @param pcm 裸采样字节，长度必须是 2 的整数倍（半个采样点没法还原成一个数）。
     * @param sampleRate 采样率，默认取官方录音器的 16000。
     */
    fun wrap(pcm: ByteArray, sampleRate: Int = SAMPLE_RATE): ByteArray {
        val dataSize = pcm.size - (pcm.size % BYTES_PER_SAMPLE)
        val out = ByteArray(HEADER_BYTES + dataSize)
        val blockAlign = CHANNELS * BYTES_PER_SAMPLE
        val byteRate = sampleRate * blockAlign

        // RIFF 容器：chunk 大小字段按规范是「总长 - 8」
        writeAscii(out, 0, "RIFF")
        writeInt32(out, 4, HEADER_BYTES - 8 + dataSize)
        writeAscii(out, 8, "WAVE")

        // fmt 子块：PCM 固定 16 字节
        writeAscii(out, 12, "fmt ")
        writeInt32(out, 16, 16)
        writeInt16(out, 20, 1) // 1 = PCM，未压缩
        writeInt16(out, 22, CHANNELS)
        writeInt32(out, 24, sampleRate)
        writeInt32(out, 28, byteRate)
        writeInt16(out, 32, blockAlign)
        writeInt16(out, 34, BYTES_PER_SAMPLE * 8)

        // data 子块
        writeAscii(out, 36, "data")
        writeInt32(out, 40, dataSize)

        System.arraycopy(pcm, 0, out, HEADER_BYTES, dataSize)
        return out
    }

    /** 采样点数 → 毫秒。用来判断「太短，没说话」与显示录音时长。 */
    fun millisOf(pcmBytes: Int, sampleRate: Int = SAMPLE_RATE): Long =
        (pcmBytes / BYTES_PER_SAMPLE).toLong() * 1000L / sampleRate

    private fun writeAscii(target: ByteArray, offset: Int, text: String) {
        for (i in text.indices) target[offset + i] = text[i].code.toByte()
    }

    /** WAV 里所有数值都是小端。 */
    private fun writeInt32(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        target[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeInt16(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}
