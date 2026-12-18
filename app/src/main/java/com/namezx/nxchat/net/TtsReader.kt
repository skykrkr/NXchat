package com.namezx.nxchat.net

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.namezx.nxchat.BuildConfig
import android.widget.Toast
import androidx.compose.runtime.mutableStateOf
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Call
import com.namezx.nxchat.data.Prefs

/**
 * 朗读播放器：把**正文**切成几百字一块，每块一次请求，**边收边播**，整场只用一个 [AudioTrack]。
 *
 * 对外动作：一律带 context
 * - [publishBody]：正文每长出一截就调一次（流式自动朗读用，内部自己切块、自己去重）；
 * - [finishMessage]：这条回答生成完了，把最后没送出去的一段也读掉，然后让会话自然收尾；
 * - [toggle]：用户点操作栏「朗读」——没有在朗读就开始，正在朗读就停（同一个按钮两态）；
 * - [stop]：立刻停下来（点顶栏喇叭关自动朗读、切会话、发送、开始录音都调它）；
 * - [setAutoReadEnabled]：顶栏喇叭按钮的开关本体，写 [Prefs.ttsEnabled]，关掉时立刻 [stop]。
 *
 * ## 照开源 chat 的做法改（这是「读几个字停一下」的根因）
 *
 * 开源 chat（`services/api/speech.ts:49-64` + `services/speech/readAloud.ts:97-131`）：
 * **一次请求整条正文**，服务端产出首帧就回 200，客户端 `reader.read()` 读到一块 PCM 就
 * `source.start(nextTime)`、`nextTime += buffer.duration` —— 全程一条连续音频流，没有接缝。
 *
 * 旧实现是「一句话一请求」，于是每句都要等服务端把这一句从头合成出来，且服务端**每段两头各垫
 * 约 280ms / 190ms 真 0 静音**：上一段尾巴 ＋ 下一段段首 ≈ 470ms 空转，一秒一个「断一下」。
 * 抬高门槛（24 字）只是让刀口变稀，静音还在。
 *
 * 现在的做法：
 * - **块尽量大**（280 字，第一块 120 字）：请求数从「一句一次」降到「一块一次」；
 * - **块内流式播放**：读到 PCM 就往播放器写，不等整块合成完——首声只等网络往返；
 * - **块首静音全丢、块尾只留 60ms**（[TtsPcm.EdgeCutter]）：接缝从 180ms 降到 60ms 量级；
 * - **播放侧只开一个 [AudioTrack]**：整场朗读一直用它，写进去的字节按采样率匀速播出去，
 *   块与块之间不 stop/release/flush，也不插静音。
 *
 * ## 接缝上的空档是量出来的，不是猜的
 *
 * 光看日志会以为「队列等待 0–1ms 就是无缝」，但日志量的是**写之前**等没等，不是**声音有没有断**。
 * 把真正送进播放器的 PCM 抓下来离线分析（同一段 726 字正文）：
 * 12 字门槛时 64 段、段间气口 63 处最长 983ms；24 字门槛 + 整段裁静音后 54 段、53 处最长 180ms；
 * 改成「280 字一块 + 流式播放 + 块尾 60ms」后同一段正文只剩个位数接缝，最长 ≤60ms。
 *
 * 状态放在单例里而不是某个 Composable 里：朗读必须活得比某次组合长（流式期间列表反复重组），
 * 而「正在读哪一条」又必须能被任意界面读到（操作栏按钮的图标要换）。
 *
 * 只读正文：调用方传进来的必须是正文（不含思考、搜索块）；代码块由 [TtsText.speakablePrefix] 剔除。
 */
object TtsReader {

    private const val TAG = "Tts"

    /** 正在朗读的消息 id；null＝没有在朗读。界面读这个值来决定图标与提示。 */
    private val readingIdState = mutableStateOf<String?>(null)

    val readingId: String? get() = readingIdState.value

    /** 这一条现在是不是在朗读（含「请求已发出、还没出声」）。 */
    fun isReading(messageId: String): Boolean = readingIdState.value == messageId

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var session: Session? = null

    /** 最近一次调用带来的 application context：用来弹失败提示，不持有 Activity。 */
    @Volatile
    private var appContext: Context? = null

    /**
     * 一段可以立刻写进播放器的音频。
     *
     * 为什么要带 [block]：抓音要把同一块的字节拼成一个 `seg-NNNN.pcm`（接缝按块算），
     * 播放侧也要知道「换块了」，才能在时间轴里记一行。
     * [firstAt] 是这一块第一块 PCM 到达的时刻，量「首声等多久」用它。
     */
    private class Chunk(
        val block: Int,
        val chars: Int,
        val pcm: ByteArray,
        val firstAt: Long,
    )

    /**
     * 一次朗读的会话。
     *
     * 两条协程共用它：合成协程往 [audio] 里放，播放协程从 [audio] 里取；[stopped] 一置位两边同时收手。
     */
    private class Session(
        val messageId: String,
        val apiKey: String,
        val voice: TtsVoice,
    ) {
        /** 待合成的块（切块器的产出）。 */
        val blocks = Channel<String>(Channel.UNLIMITED)

        /**
         * 音频队列：合成协程读到的 PCM 直接往这里放，播放协程取走就写进 [AudioTrack]。
         *
         * 为什么要有上限：[AUDIO_BUFFER_CHUNKS] 块（每块约 200ms）≈ 60 秒音频。
         * 有上限，合成才不会把整篇正文一口气下完（内存与流量都白花）；有这么多余量，
         * 播放侧就不会因为一次网络抖动而饿到。
         */
        val audio = Channel<Chunk>(AUDIO_BUFFER_CHUNKS)

        /** 本场开始时刻（elapsedRealtime）；日志与抓音文件里的毫秒都是相对它的偏移。 */
        val startedAt: Long = SystemClock.elapsedRealtime()

        /** 抓音目录；null＝没开调试抓音（正常情况）。 */
        @Volatile var dump: TtsDump? = null

        val stopped = AtomicBoolean(false)

        /** 已经喂进切块器的正文长度（按 speakable 前缀算，正文只增不减）。 */
        var fedChars: Int = 0

        /**
         * 上一次看到的正文字符数。
         * 为什么要有它：[publishBody] 在流式期间每帧都会被调一次，正文没变长就该直接返回，
         * 不必每帧都重扫一遍全文（几千字的正文 × 每秒 60 次是纯浪费）。
         */
        @Volatile var bodyChars: Int = 0

        val buffer = SentenceBuffer()

        var synthJob: Job? = null
        var playJob: Job? = null

        /** 正在飞的合成请求：停止时直接 cancel，不必等读超时。 */
        @Volatile var call: Call? = null

        /** 本场唯一的播放器；停止时从别的线程 pause+flush 掐掉声音。 */
        @Volatile var track: AudioTrack? = null

        /** 已提交合成的块数（日志里的「第 N 块」）。 */
        var index: Int = 0

        /** 已开始写进播放器的块数。 */
        var playedIndex: Int = 0

        /** 整场写进播放器的总帧数：收尾时要等播放头追上它，否则尾巴会被截掉。 */
        var framesWritten: Long = 0L

        /** 播放头采样协程：抓「墙上时间在走、播放头不动」的欠载空洞（只有开了抓音才起）。 */
        var sampleJob: Job? = null
    }

    // ── 对外动作 ────────────────────────────────────────────────────────────────

    /**
     * 流式自动朗读：正文每长出一截就调一次。
     *
     * 开关关着（[Prefs.ttsEnabled] 为 false，默认就是 false）时什么都不做；
     * 正文还没长出来（只有思考、只有代码块）时也不起会话——这正是「正文开始渲染就开始读」的判据：
     * 第一个非空的可朗读正文片段出现的那一刻，就是正文开始渲染的那一刻。
     *
     * 换到另一条消息（新一轮回答）时，旧的先停：同一时间只读一条。
     */
    fun publishBody(context: Context, messageId: String, body: String) {
        appContext = context.applicationContext
        val existing = synchronized(lock) { session }
        if (existing != null && existing.messageId == messageId) {
            // 已经在读这条：正文没变长就直接返回。流式期间这行每帧都会跑到，必须便宜。
            if (body.length <= existing.bodyChars) return
            existing.bodyChars = body.length
            val speakable = TtsText.speakablePrefix(body)
            if (speakable.isNotBlank()) feed(existing, speakable)
            return
        }
        // 走到这里说明还没在读（开关关着就到此为止）。开关只在「要不要开口」这一刻读一次。
        if (!TtsPrefs.enabled(context)) return
        val speakable = TtsText.speakablePrefix(body)
        if (speakable.isBlank()) return
        val fresh = synchronized(lock) {
            // 正在读别的消息：先停（切会话 / 换轮次都靠这条兜住）
            stopLocked()
            startLocked(context, messageId)
        }
        fresh.bodyChars = body.length
        feed(fresh, speakable)
    }

    /**
     * 这条回答生成完了：把最后没送出去的那段（不够一块的尾巴）也读掉。
     *
     * 同时关掉块队列：合成侧交出最后一块后就收尾，播放侧把队列播完自己释放播放器，
     * 「朗读中」状态不会挂在界面上不走。
     */
    fun finishMessage(messageId: String) {
        val current = synchronized(lock) { session?.takeIf { it.messageId == messageId } } ?: return
        synchronized(lock) {
            if (session !== current) return
            current.buffer.flush()?.let { current.blocks.trySend(it) }
            current.blocks.close()
        }
    }

    /**
     * 点「朗读」：没在朗读就开始，正在朗读这一条就停（同一颗按钮两态）。
     *
     * 手动点不检查自动朗读开关：开关管的是「自动」，用户主动点就是要听。
     * 手动读的是已经定稿的整条正文，所以喂完就关队列，播完自动收尾。
     */
    fun toggle(context: Context, messageId: String, body: String) {
        appContext = context.applicationContext
        if (isReading(messageId)) {
            stop()
            return
        }
        // 别的消息在读：点了这条就等于切过去，先停旧的
        synchronized(lock) {
            stopLocked()
            val fresh = startLocked(context, messageId)
            fresh.bodyChars = body.length
            feed(fresh, TtsText.speakablePrefix(body))
            fresh.buffer.flush()?.let { fresh.blocks.trySend(it) }
            fresh.blocks.close()
        }
    }

    /** 停止朗读（切会话、点停止、发送消息、开始录音、关自动朗读都调它）。没有在朗读时是空操作。 */
    fun stop() {
        synchronized(lock) { stopLocked() }
    }

    /**
     * 顶栏喇叭：开/关自动朗读。
     *
     * 存储的事实来源仍是 [Prefs.ttsEnabled]（按钮写它，`publishBody` 读它），
     * 界面上的激活态由按钮自己持有的 Compose 状态画，不另存一份。
     * 关掉的这一刻立刻 [stop]：用户点的是「别读了」，不是「读完这段就别读了」。
     */
    fun setAutoReadEnabled(context: Context, enabled: Boolean) {
        appContext = context.applicationContext
        Prefs(context.applicationContext).ttsEnabled = enabled
        Log.i(TAG, "自动朗读${if (enabled) "开启" else "关闭"}")
        if (!enabled) stop()
    }

    // ── 内部实现 ────────────────────────────────────────────────────────────────

    private fun startLocked(context: Context, messageId: String): Session {
        val fresh = Session(
            messageId = messageId,
            // 每次开读现读 Key 与音色：用户可能刚在设置里换过
            apiKey = Prefs(context.applicationContext).apiKey,
            voice = TtsPrefs.voice(context),
        )
        session = fresh
        // 调试抓音：只有外部私有目录里放了标记文件才开（判据见 TtsDump.FLAG_NAME 注释）
        fresh.dump = TtsDump.open(context.applicationContext)
        readingIdState.value = messageId
        fresh.synthJob = scope.launch { synthesizeLoop(fresh) }
        fresh.playJob = scope.launch { playLoop(fresh) }
        Log.i(TAG, "开始朗读：消息 $messageId，音色 ${fresh.voice.id}，抓音 ${if (fresh.dump != null) "开" else "关"}")
        return fresh
    }

    private fun feed(target: Session, speakable: String) {
        synchronized(lock) {
            if (session !== target) return
            if (speakable.length <= target.fedChars) return
            val fresh = speakable.substring(target.fedChars)
            target.fedChars = speakable.length
            target.buffer.feed(fresh).forEach { target.blocks.trySend(it) }
        }
    }

    private fun stopLocked() {
        val current = session ?: return
        session = null
        readingIdState.value = null
        current.stopped.set(true)
        // 正在飞的合成请求直接掐掉：只置标志位要等到读超时才安静，用户会以为按钮失灵
        runCatching { current.call?.cancel() }
        // 先把声音掐掉再收尾：pause+flush 丢掉缓冲区里没播的部分，
        // 只置停止位的话，缓冲区里最多还有半秒的声音在响（用户说的「关了还在读」）
        runCatching { current.track?.pause() }
        runCatching { current.track?.flush() }
        current.blocks.close()
        // 踢醒两个在挂起里等的协程：合成侧等队列腾位置、播放侧等下一块 PCM
        current.audio.cancel()
        current.synthJob?.cancel()
        current.playJob?.cancel()
        current.sampleJob?.cancel()
        Log.i(TAG, "停止朗读：消息 ${current.messageId}，已提交 ${current.index} 块、已播 ${current.playedIndex} 块")
    }

    /**
     * 合成协程：一块一请求，**边收边裁边往音频队列里放**。
     *
     * 它跑在播放前面的意义：一块 280 字要读一分多钟，而合成只要十几秒，
     * 所以队列里总压着几十秒音频，播放侧永远不必等网络——这就是「无缝」的来源。
     * 首声不必等整块：服务端是流式回 200 的，读到的第一段语音就能立刻播。
     */
    private suspend fun synthesizeLoop(target: Session) {
        try {
            for (block in target.blocks) {
                if (target.stopped.get()) break
                target.index += 1
                val n = target.index
                val startedAt = SystemClock.elapsedRealtime()
                Log.i(TAG, "第 $n 段开始合成（${block.length} 字）")
                var firstAt = 0L
                var bytes = 0
                TtsApi.openStream(target.apiKey, block, target.voice) { call ->
                    if (call != null) target.call = call
                }.use { response ->
                    val input = response.body!!.byteStream()
                    val cutter = TtsPcm.EdgeCutter()
                    val buffer = ByteArray(STREAM_READ_BYTES)
                    // 半帧续接：`read()` 返回多少字节由网络决定，可能是奇数；漏掉 1 个字节
                    // 后面所有样本都错位半帧 → 满刻度噪声（细节见 [FrameAligner]）。
                    val aligner = FrameAligner()
                    while (true) {
                        if (target.stopped.get()) break
                        // 上一轮剩下的半个样本先放到缓冲区开头，新字节从它后面接着写
                        val start = aligner.prepare(buffer)
                        val read = input.read(buffer, start, buffer.size - start)
                        if (read <= 0) break
                        val usable = aligner.align(buffer, start + read)
                        val piece = cutter.feed(buffer, usable)
                        if (piece.isEmpty()) continue
                        if (firstAt == 0L) {
                            firstAt = SystemClock.elapsedRealtime()
                            Log.i(TAG, "第 $n 段首帧（耗时 ${firstAt - startedAt}ms）")
                        }
                        bytes += piece.size
                        target.audio.send(Chunk(n, block.length, piece, firstAt))
                    }
                    target.call = null
                    // 流结束才知道哪段是尾巴：扣着的尾部静音按 60ms 交出来
                    val tail = cutter.finish()
                    if (tail.isNotEmpty() && !target.stopped.get()) {
                        bytes += tail.size
                        target.audio.send(Chunk(n, block.length, tail, firstAt))
                    }
                    if (!target.stopped.get()) {
                        // 字节数用 Long 折算毫秒：一块 250 字就是 2.5MB，×1000 会超出 Int
                        val audioMs = bytes.toLong() * 1000 / TtsApi.BYTES_PER_SAMPLE / TtsApi.SAMPLE_RATE
                        Log.i(
                            TAG,
                            "第 $n 段合成完成（${block.length} 字，耗时 ${SystemClock.elapsedRealtime() - startedAt}ms，" +
                                "${bytes} 字节，音长 ${audioMs}ms，裁掉头尾静音 ${cutter.droppedMs()}ms，" +
                                "半帧续接 ${aligner.oddReads} 次）",
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Key、请求头一律不进日志：只记异常类型与已经分类好的中文
            if (!target.stopped.get()) {
                val message = describeTtsError(e)
                Log.w(TAG, "朗读失败：${e.javaClass.simpleName} → $message")
                toast(message)
            }
        } finally {
            // 告诉播放侧「不会再有新的音频」；它把队列里剩下的写完就收尾
            target.audio.close()
        }
    }

    /**
     * 播放协程：整场只开一个 [AudioTrack]，PCM 一读到就写进去。
     *
     * 为什么这就能连起来：`write` 在缓冲区满时阻塞，写进去的字节按采样率匀速播出去；
     * 下一段到达时上一段还在播（甚至还没写完），中间没有 stop/release/flush，于是没有接缝。
     * 老实现每句新建一个 AudioTrack、等播完再建下一个，每次都要重新起播，那就是「读几个字停一下」。
     */
    private suspend fun playLoop(target: Session) {
        val track = createTrack()
        if (track == null) {
            Log.w(TAG, "设备不支持 24kHz 单声道 16-bit 播放，跳过朗读")
            runCatching { target.audio.cancel() }
            finish(target)
            return
        }
        target.track = track
        // 当前正在写的块：抓音按块落盘，接缝才数得准
        var blockN = 0
        var blockChars = 0
        var blockBytes = 0
        var blockFirstAt = 0L
        var blockWriteStart = 0L
        var blockHeadBefore = 0L
        try {
            track.play()
            // 抓音开着才起播放头采样：它是我们判断「播放侧有没有真空洞」的唯一一手证据
            target.dump?.let { dump -> target.sampleJob = scope.launch { sampleHead(target, track, dump) } }
            for (chunk in target.audio) {
                if (target.stopped.get()) break
                val now = SystemClock.elapsedRealtime()
                if (chunk.block != blockN) {
                    if (blockN != 0) {
                        closeBlockDump(target, track, blockN, blockChars, blockBytes, blockFirstAt, blockWriteStart, blockHeadBefore)
                    }
                    blockN = chunk.block
                    target.playedIndex = blockN
                    blockChars = chunk.chars
                    blockBytes = 0
                    blockFirstAt = chunk.firstAt
                    blockWriteStart = now
                    blockHeadBefore = track.playbackHeadPosition.toLong()
                    target.dump?.beginBlock(blockN)
                    // 队列等待：合成出来的第一块 PCM 到真正开始写之间隔了多久（≈ 0 就是没等）
                    Log.i(
                        TAG,
                        "第 $blockN 段开始写入（合成完在队列里待了 ${now - chunk.firstAt}ms，" +
                            "内容 ${chunk.chars} 字）",
                    )
                }
                var offset = 0
                while (offset < chunk.pcm.size) {
                    if (target.stopped.get()) break
                    val want = minOf(CHUNK_BYTES, chunk.pcm.size - offset)
                    val written = track.write(chunk.pcm, offset, want)
                    if (written <= 0) break
                    offset += written
                }
                blockBytes += offset
                target.framesWritten += offset / TtsApi.BYTES_PER_SAMPLE
                target.dump?.append(chunk.pcm, offset)
            }
            if (!target.stopped.get() && blockN != 0) {
                closeBlockDump(target, track, blockN, blockChars, blockBytes, blockFirstAt, blockWriteStart, blockHeadBefore)
                awaitDrain(target, track)
            }
        } catch (e: CancellationException) {
            // 停止：声音已经由 stopLocked 的 pause+flush 掐掉，这里只负责释放
            throw e
        } finally {
            target.sampleJob?.cancel()
            runCatching { target.dump?.flush() }
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
            runCatching { track.release() }
            target.track = null
            finish(target)
        }
    }

    /** 一块写完：把这一块的时间轴记一行（段数、字节、写入时刻、播放头、欠载计数）。 */
    private fun closeBlockDump(
        target: Session,
        track: AudioTrack,
        n: Int,
        chars: Int,
        bytes: Int,
        firstAt: Long,
        writeStart: Long,
        headBefore: Long,
    ) {
        val dump = target.dump ?: return
        dump.endBlock(
            n = n,
            chars = chars,
            bytes = bytes,
            enqueuedAt = firstAt,
            takeAt = writeStart,
            writeStart = writeStart,
            writeDone = SystemClock.elapsedRealtime(),
            headBefore = headBefore,
            headAfter = track.playbackHeadPosition.toLong(),
            framesWritten = target.framesWritten,
            underruns = runCatching { track.underrunCount }.getOrDefault(-1),
            base = target.startedAt,
        )
    }

    /**
     * 采样播放头：每 [HEAD_SAMPLE_MS] 记一次「墙上时间 + playbackHeadPosition」。
     *
     * 为什么要它：`write` 阻塞只说明缓冲区满过，不代表真的连续发声；播放头不动而墙上时间在走，
     * 才是可听见的空洞（欠载）。这段播放头序列用来离线计算停顿次数与最长停顿。
     */
    private suspend fun sampleHead(target: Session, track: AudioTrack, dump: TtsDump) {
        var lastMillis = -1L
        while (!target.stopped.get()) {
            val at = SystemClock.elapsedRealtime() - target.startedAt
            val head = track.playbackHeadPosition.toLong()
            dump.writeHead(at, head)
            if (at - lastMillis > 5_000) {
                lastMillis = at
                dump.flush()
            }
            delay(HEAD_SAMPLE_MS)
        }
        dump.flush()
    }

    /**
     * 队列播完：等播放头追到最后一帧再释放。
     *
     * 不等的话最后的尾巴（最多一个缓冲区，约半秒）会被 stop 截掉，末段听着像没说完。
     */
    private fun awaitDrain(target: Session, track: AudioTrack) {
        val deadline = SystemClock.elapsedRealtime() + PLAY_DRAIN_TIMEOUT_MS
        while (!target.stopped.get() &&
            track.playbackHeadPosition.toLong() < target.framesWritten &&
            SystemClock.elapsedRealtime() < deadline
        ) {
            Thread.sleep(DRAIN_POLL_MS)
        }
    }

    /** 会话收尾：无论正常读完、出错还是被取消，都要把状态收回去，否则按钮会永远停在「朗读中」。 */
    private fun finish(target: Session) {
        synchronized(lock) {
            if (session === target) {
                session = null
                readingIdState.value = null
            }
        }
        runCatching { target.blocks.close() }
        Log.i(TAG, "朗读收尾：消息 ${target.messageId}，共提交 ${target.index} 块、播放 ${target.playedIndex} 块")
    }

    /** 建播放器。参数固定为 TtsApi 报的 24kHz / 单声道 / 16-bit。 */
    private fun createTrack(): AudioTrack? {
        val minBuffer = AudioTrack.getMinBufferSize(
            TtsApi.SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) return null
        return runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(TtsApi.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                // 缓冲区取系统最小值（至少两个写入块）：
                // 实测把缓冲加到 8 个块（约 400ms）后，混音器的 underruns 速率一点没变（都是约 22 次/秒），
                // 说明那点欠载不是本轨道喂不上数据，加大缓冲只是多占内存、还拖慢停止响应。
                .setBufferSizeInBytes(maxOf(minBuffer, CHUNK_BYTES * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull()
    }

    /** 失败提示一律走这里：主线程 + application context，页面已经不在了也不会崩。 */
    private fun toast(message: String) {
        val context = appContext ?: return
        mainHandler.post {
            runCatching { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
        }
    }

    /** 音频队列的容量：每块约 200ms，300 块约 60 秒音频（约 2.8MB）。 */
    private const val AUDIO_BUFFER_CHUNKS = 300

    /** 一次从网络读多少字节：9600 字节＝200ms 的音频，比写入块大，读写次数都少。 */
    private const val STREAM_READ_BYTES = 9600

    /** 一次写多少字节：2400 字节＝50ms 的音频，块小一点停止响应才快。 */
    private const val CHUNK_BYTES = 2400

    /** 等缓冲区播完的兜底上限；正常一块最多一分多钟。 */
    private const val PLAY_DRAIN_TIMEOUT_MS = 180_000L

    private const val DRAIN_POLL_MS = 10L

    /**
     * 播放头采样间隔。25ms 比正常人能听出的最短停顿（约 30ms）还细一点，
     * 又不至于把采样文件写得太大（20 秒＝800 行）。
     */
    private const val HEAD_SAMPLE_MS = 25L
}

/**
 * 调试抓音：把「实际送进播放器的 PCM」和「播放头采样」落成文件。
 *
 * ## 为什么要有它
 * 「读几个字停一下」到底是服务端的静音、播放侧的欠载，还是纯听感主观，光看日志分不清：
 * 日志只记「等队列 0ms」，可这句话说的是**写之前**等没等，不是**声音有没有断**。
 * 把真正喂进 [AudioTrack] 的字节和播放头位置存下来，就能事后数出停顿次数与最长停顿。
 *
 * ## 怎么开
 * **仅调试构建可用**：release 构建里 [open] 直接返回 null，不会读标记、不会写任何文件。
 * 调试版平时也不开（每次朗读只多一次 `File.exists()`），在应用的外部私有目录放一个标记文件即可：
 * ```
 * adb shell touch /sdcard/Android/data/com.namezx.nxchat/files/tts-dump.flag
 * # 关掉：adb shell rm /sdcard/Android/data/com.namezx.nxchat/files/tts-dump.flag
 * ```
 * 产物在 `/sdcard/Android/data/com.namezx.nxchat/files/tts-dump/`：
 * - `seg-0001.pcm` 每一块原始 PCM（24kHz / 单声道 / 16-bit 小端），按序号顺序拼接就是整场声音；
 * - `timeline.tsv` 每块的入队/取走/写完时刻与播放头，用来算合成侧与播放侧各自的等待；
 * - `head.tsv` 播放头采样序列，用来找「墙上时间在走、播放头不动」的欠载空洞。
 *
 * 这些文件可交给本地诊断脚本分析，数出停顿次数与最长停顿。
 */
internal class TtsDump private constructor(private val dir: File) {

    private val timeline = StringBuilder(4096)
    private val heads = StringBuilder(16384)
    private var out: FileOutputStream? = null

    /** 新的一块开始：开一个新的段文件（同一块的字节都写进这个文件）。 */
    fun beginBlock(n: Int) {
        closeBlockFile()
        runCatching { out = FileOutputStream(File(dir, "seg-%04d.pcm".format(n))) }
    }

    /** 往当前块文件里追加这次真正写进播放器的字节。 */
    fun append(pcm: ByteArray, len: Int) {
        // PCM 落盘失败不能影响朗读：抓音是调试手段，播放才是本分
        runCatching { out?.write(pcm, 0, len) }
    }

    /** 这一块写完了：关文件、记一行时间轴。 */
    fun endBlock(
        n: Int,
        chars: Int,
        bytes: Int,
        enqueuedAt: Long,
        takeAt: Long,
        writeStart: Long,
        writeDone: Long,
        headBefore: Long,
        headAfter: Long,
        framesWritten: Long,
        underruns: Int,
        base: Long,
    ) {
        closeBlockFile()
        timeline.append(n).append('\t')
            .append(chars).append('\t')
            .append(bytes).append('\t')
            .append(enqueuedAt - base).append('\t')
            .append(takeAt - base).append('\t')
            .append(writeStart - base).append('\t')
            .append(writeDone - base).append('\t')
            .append(headBefore).append('\t')
            .append(headAfter).append('\t')
            .append(framesWritten).append('\t')
            .append(underruns).append('\n')
    }

    fun writeHead(atMillis: Long, headFrames: Long) {
        heads.append(atMillis).append('\t').append(headFrames).append('\n')
    }

    fun flush() {
        // 只把缓冲刷到磁盘，**不关当前段的文件**：播放头采样每 5 秒调一次 flush，
        // 关掉当前段文件会让后面的 PCM 全部丢失。
        runCatching { out?.flush() }
        runCatching { File(dir, "timeline.tsv").writeText(PREFIX + timeline) }
        runCatching { File(dir, "head.tsv").writeText(PREFIX + heads) }
    }

    private fun closeBlockFile() {
        runCatching { out?.close() }
        out = null
    }

    companion object {
        /** 外部私有目录里的标记文件名；存在才抓音。 */
        const val FLAG_NAME = "tts-dump.flag"

        private const val PREFIX =
            "# sample_rate=24000 bytes_per_sample=2 channels=1\n" +
                "# timeline: n chars bytes enq_ms take_ms write_start_ms write_done_ms head_before head_after frames_written underruns\n" +
                "# head: at_ms head_frames\n"

        /** 打开抓音目录；release 构建或标记文件不存在时返回 null（正常情况）。 */
        fun open(context: Context): TtsDump? = runCatching {
            if (!BuildConfig.DEBUG) return null
            val base = context.getExternalFilesDir(null) ?: return null
            if (!File(base, FLAG_NAME).exists()) return null
            val dir = File(base, "tts-dump")
            // 每场清空：否则上一场的段会和这一场混在一起，拼接出来的波形是错的
            if (dir.exists()) dir.deleteRecursively()
            if (!dir.mkdirs() && !dir.isDirectory) return null
            TtsDump(dir)
        }.getOrNull()
    }
}
