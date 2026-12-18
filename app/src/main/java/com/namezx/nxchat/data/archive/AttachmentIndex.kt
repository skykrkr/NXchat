package com.namezx.nxchat.data.archive

/**
 * 归档里一个附件条目：它属于哪个会话、条目原名是什么、是不是官方布局。
 *
 * [path] 保留 ZIP 里的**原始**字节写法（可能被 macOS 之类写成 NFD），因为最后要用它去
 * `ZipFile.getEntry` 取字节；所有比较都先经 [normalizePath] 归一化成 NFC。
 */
data class AttachmentEntry(
    val sessionId: String,
    val path: String,
    /**
     * false = 官方布局（`chat_sessions/{会话ID}_files/文件名`），true = 第三方重打包的其余写法。
     * 落盘时按这个标志决定要不要相信条目名里的目录：官方布局按原目录解析（越界条目能识别出来），
     * 重打包布局则一律拍平到该会话自己的图片目录，只保留文件名。
     */
    val repacked: Boolean,
)

/**
 * 按会话索引归档里的附件条目，并按会话解析某个附件引用对应哪个条目。
 *
 * **为什么要索引，而不是边读边比对**：导出包的条目顺序是「manifest → 会话 JSON → 索引 → 图片」，
 * 早期实现只在「图片条目出现时、被引用过的路径已经登记过」才落地，于是任何改变顺序、
 * 改目录名或改文件名前缀的第三方重打包都会让图片**静默消失**（导入提示成功，图没了、不计不报）。
 * 这里先把中央目录扫一遍，按会话归好类，之后每读完一个会话就当场把它的图片取出来，
 * 与条目物理顺序彻底无关。
 *
 * **为什么还要文件名兜底**：第三方重打包经常只改名字——
 *  - 保留官方目录、把 `{文件ID}_{原文件名}` 精简成 `{原文件名}`；
 *  - 换一个 ID 前缀（`{别的编号}_{原文件名}`）；
 *  - 干脆删掉 `export_path` 字段，只留 `file_name`。
 * 所以解析按「最可信 → 最宽松」逐级降级，命中即停；全都不中就是**真取不到**，
 * 由调用方计数并写进导入结果文案（不许静默）。
 */
class AttachmentIndex private constructor(
    private val sessions: Map<String, SessionAttachments>,
    /** NFC 条目全路径 → 附件条目，供主循环判断「这个条目是不是附件」用。 */
    private val entryByPath: Map<String, AttachmentEntry>,
) {

    /** 一个会话名下认出来的附件条目。 */
    private class SessionAttachments(
        /** NFC 全路径 → 附件条目。 */
        val byPath: Map<String, AttachmentEntry>,
        /** NFC 条目文件名（最后一段）→ 附件条目。 */
        val byBaseName: Map<String, AttachmentEntry>,
    ) {
        /** 文件名按字典序排一次，给「任意前缀 + _原文件名」的兜底用。 */
        private val sortedBaseNames: List<String> by lazy { byBaseName.keys.sorted() }

        fun resolve(exportPath: String?, fileId: String, fileName: String): AttachmentEntry? {
            val normalizedExport = exportPath?.takeIf { it.isNotBlank() }?.let(::normalizePath)
            if (normalizedExport != null) {
                // 1. 引用与条目逐字一致（官方布局，也是重打包后仍保留 export_path 的情况）
                byPath[normalizedExport]?.let { return it }
                // 2. 目录变了、文件名没变：只按最后一段找
                byBaseName[baseName(normalizedExport)]?.let { return it }
            }
            val name = normalizePath(fileName)
            if (name.isNotEmpty()) {
                // 3. 官方命名规则：{文件ID}_{原文件名}
                byBaseName[normalizePath("${safeName(fileId)}_${safeName(name)}")]?.let { return it }
                // 4. 重打包去掉了 ID 前缀：直接就是原文件名
                byBaseName[name]?.let { return it }
                // 5. 重打包用了别的 ID 前缀：{任意}_{原文件名}
                val suffix = "_$name"
                sortedBaseNames.firstOrNull { it.endsWith(suffix) }?.let { return byBaseName.getValue(it) }
            }
            return null
        }
    }

    /** 这个条目是不是某个**已知会话**的附件条目；返回会话 ID，不是则 null。 */
    fun sessionOf(path: String): String? = entryByPath[normalizePath(path)]?.sessionId

    /** 这个条目认出来是附件条目时返回它（含布局标志）；不是则 null。 */
    fun entryOf(path: String): AttachmentEntry? = entryByPath[normalizePath(path)]

    /**
     * 一个附件引用（[exportPath] 可能为空）在**本会话**名下对应哪个条目；对不上就是 null。
     * 只在本会话里找：跨会话取图等于把别人的图写进这个会话，宁可报缺。
     */
    fun resolve(
        sessionId: String,
        exportPath: String?,
        fileId: String,
        fileName: String,
    ): AttachmentEntry? = sessions[sessionId]?.resolve(exportPath, fileId, fileName)

    companion object {
        /**
         * 建立索引。
         *
         * @param paths 归档里的全部非目录条目名（中央目录顺序）
         * @param sessionIds 归档里**真实存在**的会话 ID：只有落在这些会话名下的条目才当附件，
         *   否则一个 `files/notes/readme.txt` 会被当成某个不存在会话的附件，把「未预期条目」的报错吞掉
         */
        fun build(paths: Collection<String>, sessionIds: Set<String>): AttachmentIndex {
            val bySession = LinkedHashMap<String, MutableList<AttachmentEntry>>()
            val entryByPath = LinkedHashMap<String, AttachmentEntry>(paths.size * 2)
            for (path in paths) {
                val entry = parse(path) ?: continue
                if (entry.sessionId !in sessionIds) continue
                bySession.getOrPut(entry.sessionId) { ArrayList() } += entry
                entryByPath.putIfAbsent(normalizePath(path), entry)
            }
            val sessions = LinkedHashMap<String, SessionAttachments>(bySession.size * 2)
            for ((sessionId, entries) in bySession) {
                val byPath = LinkedHashMap<String, AttachmentEntry>(entries.size * 2)
                val byBaseName = LinkedHashMap<String, AttachmentEntry>(entries.size * 2)
                // 官方布局优先：同一个文件名在两种目录里都出现时，信官方那份（与导出端写出的顺序一致）
                for (entry in entries.sortedBy { if (it.repacked) 1 else 0 }) {
                    val normalized = normalizePath(entry.path)
                    byPath.putIfAbsent(normalized, entry)
                    byBaseName.putIfAbsent(baseName(normalized), entry)
                }
                sessions[sessionId] = SessionAttachments(byPath, byBaseName)
            }
            return AttachmentIndex(sessions, entryByPath)
        }

        /**
         * 条目名 → 附件条目。认这几种目录写法（先官方、后重打包）：
         *
         *  - `chat_sessions/{会话ID}_files/…`：标准导出包，读取端认可的写法；
         *  - `chat_sessions/{会话ID}/…`、`chat_sessions/{会话ID}/files/…`：重打包多套了一层目录；
         *  - `files/{会话ID}/…`、`attachments/{会话ID}/…`、`images/{会话ID}/…`：重打包换了根目录名；
         *  - `{会话ID}_files/…`：重打包把会话图片目录提到了根上。
         *
         * 不认的写法返回 null，由调用方按「未预期条目」处理（宁可整份报错，也不静默丢）。
         */
        fun parse(path: String): AttachmentEntry? {
            OFFICIAL.find(path)?.let { match ->
                return AttachmentEntry(match.groupValues[1], path, repacked = false)
            }
            for (pattern in REPACKED_PATTERNS) {
                val match = pattern.find(path) ?: continue
                return AttachmentEntry(match.groupValues[1], path, repacked = true)
            }
            return null
        }

        /** 条目名的最后一段（不含目录）。 */
        fun baseName(path: String): String = path.substringAfterLast('/')

        private val OFFICIAL = Regex("^chat_sessions/([^/]+)_files/(.+)$")

        private val REPACKED_PATTERNS = listOf(
            // 重打包多套了一层目录：chat_sessions/{id}/…（`{id}.json` 是会话本体，没有第二段斜杠，不会命中）
            Regex("^chat_sessions/([^/]+)/.+$"),
            // 重打包换了根目录名
            Regex("^(?:files|attachments|images|uploads)/([^/]+)/.+$"),
            // 重打包把会话图片目录提到了根上
            Regex("^([^/]+)_files/.+$"),
        )
    }
}
