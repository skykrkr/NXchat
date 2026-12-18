package com.namezx.nxchat.net

import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.annotation.RequiresPermission
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 录音：16kHz、单声道、16-bit PCM，停止时直接给出可以上传的 WAV。
 *
 * 为什么不用 MediaRecorder：它只能出 AMR/AAC/3GP，语音识别接口只收 WAV 或 Ogg Opus
 * （上游网页前端 `src/services/api/speech.ts`）。AudioRecord 拿裸 PCM 再自己封 WAV
 * （见 [WavEncoder]），格式与采样率都和官方录音器一致。
 *
 * 上限 [maxMillis] 秒与上游一致（`src/services/speech/recorder.ts` 的 MAX_SECONDS = 120）：
 * 到点自己停，用户不会因为录太久在服务端拿一个 413。
 *
 * 生命周期：一个实例对应一次录音。开始前必须已经拿到 `RECORD_AUDIO` 权限，
 * 否则 AudioRecord 构造出来是未初始化状态，这里抛异常而不是静默返回空音频。
 *
 * 「设备静音」与「设备坏了」在 AudioRecord 这一层长得一样：初始化成功、read 正常返回，
 * 但每个采样点都是 0。所以这里在采集时顺带记下「有没有听到过非零采样」，
 * 界面靠 [silentSoFar] 判断该不该继续等用户说话。
 */
class AudioRecorder(
    private val sampleRate: Int = WavEncoder.SAMPLE_RATE,
    private val maxMillis: Long = MAX_RECORD_MILLIS,
) {

    private var record: AudioRecord? = null
    private var pump: Job? = null
    private var pcm = ByteArrayOutputStream()

    /** 本次录音是否采到过非零采样；由采集协程写、界面线程读，所以用 @Volatile。 */
    @Volatile
    private var heardSound = false

    /** 采样到的最短音频：低于 [MIN_VOICE_MILLIS] 按「没说话」处理，不浪费一次请求。 */
    private val minBytes get() = (sampleRate * MIN_VOICE_MILLIS / 1000L).toInt() * 2

    /**
     * 开始录音。调用前必须已经拿到 `RECORD_AUDIO` 权限。
     *
     * @return 拿到声音的字节会累积到内部缓冲；异常说明麦克风不可用（被占用、未授权、参数不支持），
     *   异常文案是可以直接给用户看的一句话。
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun start(scope: CoroutineScope) {
        // 上一次没收干净（stop 失败、页面被强杀）时先释放，别让残留句柄把这次录音顶掉
        if (record != null) cancel()

        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        // 接口返回负数表示这套参数不被设备接受；此时继续构造只会拿到未初始化对象
        if (minBuffer <= 0) throw IllegalStateException("当前设备不支持 16kHz 单声道录音")
        // 缓冲取 200ms 与设备最小值的较大者：太小会丢帧，太大反而让首包延迟明显
        val bufferSize = maxOf(minBuffer, sampleRate / 5 * 2)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize * 2,
            )
        } catch (e: IllegalArgumentException) {
            // 参数被拒（部分设备不支持 16kHz 直采）也算「这台设备录不了」
            throw IllegalStateException("当前设备不支持 16kHz 单声道录音", e)
        } catch (e: SecurityException) {
            throw IllegalStateException("没有麦克风权限，请在设置中开启", e)
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            throw IllegalStateException("麦克风不可用，可能被其它应用占用")
        }
        val sink = ByteArrayOutputStream(sampleRate * 2 * 4)
        try {
            recorder.startRecording()
        } catch (e: RuntimeException) {
            // 初始化成功但起不来（设备被抢占、HAL 拒绝）：必须释放，否则下次构造会拿到同一个死句柄
            runCatching { recorder.release() }
            throw IllegalStateException("麦克风不可用，可能被其它应用占用", e)
        }
        pcm = sink
        record = recorder
        heardSound = false
        pump = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(bufferSize)
            val startedAt = SystemClock.elapsedRealtime()
            while (isActive) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read > 0) {
                    sink.write(buffer, 0, read)
                    if (!heardSound && PcmSilence.hasSound(buffer, read)) heardSound = true
                } else if (read < 0) {
                    // 负值是设备层报错，继续读会把错误当静音录下去，直接收工
                    break
                }
                if (SystemClock.elapsedRealtime() - startedAt >= maxMillis) break
            }
        }
    }

    /** 到目前为止一个非零采样都没采到（设备没送来声音）。 */
    fun silentSoFar(): Boolean = !heardSound

    /**
     * 停止录音并返回 WAV 字节；没采到有效声音时返回 null。
     *
     * 返回 null 而不是抛异常：录得太短是用户操作问题，界面只需要一句提示，
     * 不该走异常通道把「识别失败」那种语气搬过来。
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    suspend fun stop(): ByteArray? = withContext(Dispatchers.IO) {
        // 先等采集协程退出再释放设备：边读边 stop 会读到 -3（invalid operation）
        pump?.cancelAndJoin()
        pump = null
        record?.let { recorder ->
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
        record = null
        val samples = pcm.toByteArray()
        pcm = ByteArrayOutputStream(0)
        if (samples.size < minBytes) return@withContext null
        WavEncoder.wrap(samples, sampleRate)
    }

    /** 放弃这次录音（用户取消、页面销毁）。不产出任何字节。 */
    fun cancel() {
        pump?.cancel()
        pump = null
        record?.let { recorder ->
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
        record = null
        pcm = ByteArrayOutputStream(0)
        heardSound = false
    }

    companion object {
        /** 服务端受理的单次时长上限（上游 recorder.ts 的 MAX_SECONDS）。 */
        const val MAX_RECORD_MILLIS = 120_000L

        /** 短于这个时长的录音按「没说话」处理：0.5 秒大约就是一个字的长度。 */
        const val MIN_VOICE_MILLIS = 500L
    }
}
