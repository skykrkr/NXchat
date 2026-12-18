package com.namezx.nxchat.net

import android.os.Environment
import org.json.JSONObject
import com.namezx.nxchat.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 开发期抓取的真实实现：把每轮请求体与响应 usage 落盘。**只在 debug 构建里编译**
 * （`app/src/debug/java/...`），release 包里没有这个类，主源集的 [ChatDump] 用反射找不到它就空转。
 *
 * ## 怎么开、怎么关
 * 平时完全不开（每轮只多一次 `File.exists()`）。外部私有目录里放一个标记文件就开：
 * ```
 * adb shell touch /sdcard/Android/data/com.namezx.nxchat/files/chat-dump.flag
 * # 关掉：adb shell rm /sdcard/Android/data/com.namezx.nxchat/files/chat-dump.flag
 * ```
 * 产物在 `/sdcard/Android/data/com.namezx.nxchat/files/chat-dump/`：
 * - `req-0001.json` 这一轮真正发出去的请求体，**逐字原文**（system / messages / tools 都在里面）；
 * - `res-0001.json` 响应侧的元信息与 `usage` 原文（不含任何响应正文）。
 *
 * 为什么一份请求一个文件而不是一行一条 JSONL：本工具要读的是**相邻两轮的差异**
 * （system 第几轮变了、messages 前缀断在哪一条），单文件能直接给编辑器/`git diff`/脚本按结构比对；
 * JSONL 一行十几 KB，diff 只能逐字节看，且请求与响应到达时刻不同，合并成一行要等流结束才能写。
 *
 * 为什么不用 Context 取目录：调用方（[ApiClient]）是纯网络层，手上没有 Context，
 * 而给它加一个参数要改界面那几个调用点。应用自己的外部私有目录路径是固定的，直接拼出来即可；
 * 只支持设备主用户（开发机场景够用）。
 *
 * 序号跨进程延续：重启 App 后接着上次的最大序号往后写，改完地点再问的那几轮不会覆盖前几轮。
 */
internal class ChatDumpDebug : ChatDumpSink {

    private val lock = Any()

    /** 抓到哪写到哪；null＝当前没在抓（标记文件不在）。 */
    private var dir: File? = null

    /** 应用外部私有 `files` 目录，只算一次。 */
    private var base: File? = null

    /** 下一个序号；-1＝还没扫过目录（扫一次拿到续号，见 [seq]）。 */
    private var nextSeq = -1

    override fun begin(payloadJson: String, meta: ChatDumpMeta): ChatDumpTicket? {
        val target = synchronized(lock) { dirLocked() } ?: return null
        val number = seq(target)
        return try {
            File(target, fileName(REQ_PREFIX, number)).writeText(payloadJson)
            ChatDumpTicket(number, System.currentTimeMillis(), meta)
        } catch (_: Throwable) {
            // 抓取是调试手段，写盘失败不能影响对话本身：这一轮当没开抓
            null
        }
    }

    override fun finish(ticket: ChatDumpTicket) {
        val target = synchronized(lock) { dirLocked() } ?: return
        runCatching { File(target, fileName(RES_PREFIX, ticket.seq)).writeText(responseJson(ticket)) }
    }

    /**
     * 标记文件在才返回目录；不在返回 null（正常情况）。
     *
     * **每轮都要重新看一次标记文件**：删掉标记文件就该立刻停写，不能拿着上一次的结果继续写——
     * 第一版把目录缓存在内存里，于是「关掉」之后还在落盘，等于开关只有开没有关。
     * 代价只是每轮一次 `File.exists()`。
     */
    private fun dirLocked(): File? {
        val files = baseLocked() ?: return null
        if (!File(files, FLAG_NAME).exists()) {
            dir = null
            return null
        }
        val target = File(files, DIR_NAME)
        if (!target.isDirectory && !target.mkdirs()) return null
        dir = target
        return target
    }

    /** 应用的外部私有 `files` 目录；拼一次就记住（它不随标记文件变化）。 */
    private fun baseLocked(): File? {
        base?.let { return it }
        val computed = runCatching {
            File(Environment.getExternalStorageDirectory(), "Android/data/${BuildConfig.APPLICATION_ID}/files")
        }.getOrNull() ?: return null
        base = computed
        return computed
    }

    /** 接着目录里已有请求文件的最大序号往后编，见类注释「序号跨进程延续」。 */
    private fun seq(target: File): Int = synchronized(lock) {
        if (nextSeq < 0) {
            val used = target.listFiles()
                ?.mapNotNull { SEQ_RX.find(it.name)?.groupValues?.get(1)?.toIntOrNull() }
                ?.maxOrNull()
                ?: 0
            nextSeq = used + 1
        }
        nextSeq++
    }

    /**
     * 响应侧的文件内容。
     *
     * 手工拼而不是上序列化框架：`usage` 要按**原文**嵌进来（服务端多给的字段一个都不许丢），
     * 序列化会按定义的字段重新生成，那正是这里最不想看到的。
     */
    private fun responseJson(ticket: ChatDumpTicket): String {
        val sb = StringBuilder(1024)
        sb.append("{\n")
        sb.append("  \"seq\": ").append(ticket.seq).append(",\n")
        sb.append("  \"startedAt\": ").append(quote(iso(ticket.startedAtMillis))).append(",\n")
        sb.append("  \"elapsedMillis\": ").append(System.currentTimeMillis() - ticket.startedAtMillis).append(",\n")
        sb.append("  \"request\": {\n")
        sb.append("    \"path\": ").append(quote(ticket.meta.path)).append(",\n")
        sb.append("    \"model\": ").append(quote(ticket.meta.model)).append(",\n")
        sb.append("    \"thinking\": ").append(ticket.meta.thinking).append(",\n")
        sb.append("    \"tools\": ").append(ticket.meta.tools.joinToString(", ", "[", "]") { quote(it) }).append(",\n")
        sb.append("    \"hasFiles\": ").append(ticket.meta.hasFiles).append(",\n")
        sb.append("    \"bearerAuth\": ").append(ticket.meta.bearerAuth).append("\n")
        sb.append("  },\n")
        sb.append("  \"response\": {\n")
        sb.append("    \"status\": ").append(ticket.status ?: "null").append(",\n")
        sb.append("    \"contentType\": ").append(ticket.contentType?.let { quote(it) } ?: "null").append(",\n")
        sb.append("    \"stopReason\": ").append(ticket.stopReason?.let { quote(it) } ?: "null").append(",\n")
        sb.append("    \"error\": ").append(ticket.error?.let { quote(it.take(300)) } ?: "null").append("\n")
        sb.append("  },\n")
        sb.append("  \"usageEvents\": [")
        ticket.usageEvents.forEachIndexed { index, event ->
            sb.append(if (index == 0) "\n" else ",\n")
            sb.append("    {\"where\": ").append(quote(event.where))
                .append(", \"usage\": ").append(event.usageJson).append("}")
        }
        sb.append(if (ticket.usageEvents.isEmpty()) "]" else "\n  ]")
        sb.append("\n}\n")
        return sb.toString()
    }

    private fun quote(text: String): String = JSONObject.quote(text)

    private fun iso(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(millis))

    private fun fileName(prefix: String, number: Int): String = "$prefix-%04d.json".format(number)

    companion object {

        /** 外部私有目录里的标记文件名；存在才抓。 */
        const val FLAG_NAME = "chat-dump.flag"

        private const val DIR_NAME = "chat-dump"

        private const val REQ_PREFIX = "req"

        private const val RES_PREFIX = "res"

        private val SEQ_RX = Regex("^(?:req|res)-(\\d+)\\.json$")
    }
}
