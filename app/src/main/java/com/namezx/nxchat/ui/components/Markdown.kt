package com.namezx.nxchat.ui.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.namezx.nxchat.markdown.InlineSeg
import com.namezx.nxchat.markdown.InlineSyntax
import com.namezx.nxchat.ui.chat.CitationSource
import com.namezx.nxchat.ui.chat.citationSourceAt
import com.namezx.nxchat.ui.theme.Palette

/**
 * 行内 Markdown 与「逐字淡入」两个纯函数。
 *
 * 为什么这个文件只剩这两件事：块级渲染（标题/段落/代码/列表/表格/图片/公式）只有一条路径，
 * 在 ChatUnitViews.kt 的 BlockView 里按块逐项渲染；这里若再留一份整段渲染的 composable，
 * 改样式时就会改到不跑的那一份上。这里只放与 Compose 布局无关、BlockView 直接调用的部分。
 *
 * 语法判断（哪段是链接、哪段是公式）在 markdown/InlineSyntax.kt，这里只负责「画成什么样式」。
 */

/**
 * 链接 / 行内代码 / 行内公式的 SpanStyle，**每次就地构造**。
 *
 * 不能存成顶层 `val`：那样初始化时会把「当时那套主题」的颜色钉死，系统切深浅色后
 * 行内代码底还停在旧主题（深底 + 深色正文 = 看不见）。这里每个都是纯函数，
 * 取的是 `Palette` 当前那一套，切换后自然跟着变。
 *
 * 链接色取 `Palette.link`（深色 #6799FE / 浅色 #426EFE）；span 里只有颜色，没有下划线。
 */
private fun linkSpan() = SpanStyle(color = Palette.link)

/**
 * 链接命中区的注解标签：文本里「哪几个字是链接、指向哪里」只记在这条字符串注解里。
 *
 * **不用 `LinkAnnotation`**：带上它，`Text` 会自己接管点击，在**抬手时**直接打开链接——
 * 长按链接 1～2.5 秒再松手也照开（那时消息菜单已经先弹出来，看起来就是「菜单弹了、浏览器也开了」），
 * 外层手势拦不住。字符串注解只是数据，框架不碰；开不打开全交给 [LinkText] 自己的手势：
 * 短按才开，长按不动。
 */
internal const val LINK_URL_TAG = "chatdemo.link.url"

private fun inlineCodeSpan() = SpanStyle(fontFamily = FontFamily.Monospace, background = Palette.codeBlock)

/** 行内公式：等宽 + 底色，与行内代码同底不同义（公式不表示「代码」）。 */
private fun inlineMathSpan() = SpanStyle(fontFamily = FontFamily.Monospace, background = Palette.codeBlock)

/**
 * 引用角标（`[citation:N]` 的 N）的样式：正文里的一颗上标小数字。
 *
 * 本应用把它画成**行内文字**——正文走一个 AnnotatedString 加自己的点击手势
 * （见 [LinkText]），塞不进 Compose 的行内组件，所以取两条本质：
 * 字比正文小、抬到基线以上；不画胶囊的底色/描边（正文里一串带框的小方块比数字更像噪音）。
 *
 * 字号 10sp（官方那颗胶囊里的数字是 9sp）：没有胶囊兜着时 9sp 太小，取 10sp 兼顾可读性，
 * 基线上移 0.4em 让它落在上标位置。**只改 span、不改行高**：不换行、也不撑高行。
 */
private fun citationSpan() = SpanStyle(
    fontSize = 10.sp,
    baselineShift = BaselineShift(0.4f),
    color = Palette.link,
)

/**
 * 角标两侧的细空格（U+2009，约 1/5 em）：相邻两颗角标（`[citation:1][citation:2]`）不留空
 * 就会粘成「12」，看起来像一个两位数。官方是两颗独立胶囊，天然有间距。
 */
internal const val CITATION_PAD = "\u2009"

/** 一段可见文字 + 它该用的样式 + 可选的链接目标。图片/公式最终都折成若干 Run。 */
internal class Run(val text: String, val style: SpanStyle?, val url: String?)

/**
 * 把行内片段摊平成「一段文字一个样式」的线性格子。
 *
 * 为什么要摊平：逐字淡入要按「第几个字」定位淡入区间，样式树套样式树不好数下标；
 * 摊平之后链接里嵌套粗体也只是两段 Run 叠加合并后的 SpanStyle。
 *
 * @param citations 本条消息的来源表（跨轮去重后的一张总表）：`[citation:N]` 的 N 按它换成
 *   一颗上标数字 + 该来源的地址（点一下用浏览器打开，与行内链接同一套手势）。
 *   空表＝这条消息没有来源可对（历史消息、导入归档、思考正文），此时角标整段不画。
 */
private fun collect(
    segs: List<InlineSeg>,
    base: SpanStyle?,
    url: String?,
    out: MutableList<Run>,
    depth: Int,
    citations: List<CitationSource>,
) {
    for (seg in segs) {
        when (seg) {
            is InlineSeg.Text -> emitText(seg.text, base, url, out)
            is InlineSeg.Bold ->
                emitText(seg.text, merge(base, SpanStyle(fontWeight = FontWeight.SemiBold)), url, out)
            is InlineSeg.Italic ->
                emitText(
                    seg.text,
                    merge(base, SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)),
                    url,
                    out,
                )
            is InlineSeg.Code -> out += Run(seg.text, merge(base, inlineCodeSpan()), url)
            is InlineSeg.Math -> out += Run(seg.tex, merge(base, inlineMathSpan()), url)
            is InlineSeg.Citation -> {
                // 序号 → 来源：解析不到就整段不画（不许出现 `[citation:N]` 这种源码，
                // 也不许画一颗点开没有东西的数字）。历史消息、导入归档、序号越界都走这条路。
                val source = citationSourceAt(citations, seg.index)
                if (source != null) {
                    val number = seg.index.toString()
                    out += Run("$CITATION_PAD$number$CITATION_PAD", merge(base, citationSpan()), source.url)
                }
            }
            is InlineSeg.Link -> {
                val target = url ?: InlineSyntax.normalizeUrl(seg.url).takeIf { seg.url.isNotEmpty() }
                if (seg.label.isEmpty()) {
                    // `[](url)` 没有可见文字：把地址本身当文字，否则点击区长度为 0，等于坏链接
                    out += Run(target ?: "", merge(base, linkSpan()), target)
                } else if (depth >= 3) {
                    out += Run(seg.label, merge(base, linkSpan()), target)
                } else {
                    collect(InlineSyntax.scan(seg.label), merge(base, linkSpan()), target, out, depth + 1, citations)
                }
            }
            is InlineSeg.Image -> {
                val target = url ?: InlineSyntax.normalizeUrl(seg.url).takeIf { seg.url.isNotEmpty() }
                // 行内图片没有独立布局位：退化成「可点文字」（alt 优先），独占一行时才由 BlockView 用 Coil 画
                val label = seg.alt.ifEmpty { target.orEmpty().ifEmpty { "图片" } }
                out += Run(label, merge(base, linkSpan()), target)
            }
        }
    }
}

private fun merge(base: SpanStyle?, extra: SpanStyle): SpanStyle =
    if (base == null) extra else base.merge(extra)

// ---------------------------------------------------------------------------------------------
// 裸网址自动识别
// ---------------------------------------------------------------------------------------------

/**
 * 顶级域名白名单：只有收尾在这个表里的裸串才当域名。
 *
 * 为什么要白名单而不是「点后面跟两个字母就算」：正文里到处是 `readme.md`、`node.js`、
 * `app.kt`、`config.json`、`v1.2` 这类写法，按「字母点字母」的宽判据会把它们全染成链接，
 * 用户点一下反而跳出一个打不开的网址。宁可漏认几个冷门域名，也不能乱认。
 */
private const val URL_TLDS =
    "com|cn|net|org|io|dev|ai|co|me|app|xyz|top|info|edu|gov|cc|tv|so|sh|ly|us|uk|jp|hk|tw|" +
        "ru|de|fr|kr|in|br|tech|site|online|cloud|work|life|news|blog|shop|store|vip|club|pro|" +
        "plus|world|live|fun|space|run|gg|moe|link|page|wiki|mobi|asia|biz|name|group|design|" +
        "art|studio|tools|network"

/**
 * 裸网址：三类写法一起认。
 *
 *  - `https://…` / `http://…`：带协议头的整串，一律认；
 *  - `www.…`：用户手写的常见写法；
 *  - 裸域名 `example.com`、`a.b.com/path`：靠 [URL_TLDS] 收口。
 *
 * 前面那个否定环视是「别从半个词中间起头」：`a@example.com` 是邮箱、`1.5.com` 这种前面紧贴
 * 字母数字点划线的一律不认。字符集里排除了空白与引号/中文标点，所以中文句子里夹的网址也能断对。
 */
private val BARE_URL = Regex(
    "(?<![A-Za-z0-9@/._-])(" +
        "(?:https?://)[^\\s<>\"'`]+" +
        "|www\\.[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*(?![A-Za-z0-9-])(?::\\d{1,5})?(?:/[^\\s<>\"'`]*)?" +
        "|(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\\.)+(?:$URL_TLDS)(?![A-Za-z0-9-])" +
        "(?::\\d{1,5})?(?:/[^\\s<>\"'`]*)?" +
        ")",
    RegexOption.IGNORE_CASE,
)

/** 网址结尾要剥掉的标点：句子尾巴上的句号、逗号、右括号都不是网址的一部分。 */
private const val URL_TRAILING = ".,;:!?、。，；：！？）)】]》>」』\"'`…"

private fun trimUrlTrail(raw: String): String {
    var end = raw.length
    while (end > 0 && URL_TRAILING.indexOf(raw[end - 1]) >= 0) {
        val ch = raw[end - 1]
        // 成对的括号不裁：`.../Function_(math)` 那个右括号是地址本身的一部分
        if (ch == ')' && raw.substring(0, end).contains('(')) break
        if (ch == ']' && raw.substring(0, end).contains('[')) break
        end--
    }
    return raw.substring(0, end)
}

/** 把认出来的裸网址补成能交给浏览器打开的目标；只有协议头没有主机的整串不算（`支持 http://`）。 */
private fun webUrlOf(raw: String): String? {
    val u = raw.trim()
    if (u.isEmpty()) return null
    val lower = u.lowercase()
    val target = when {
        lower.startsWith("http://") || lower.startsWith("https://") -> {
            // `http://` 后面什么都没有：多半在讲协议本身，不是链接
            if (lower.endsWith("://")) return null
            u
        }
        else -> "https://$u"
    }
    return if (InlineSyntax.isOpenable(target)) target else null
}

/**
 * 发一段纯文字进 runs：里面的裸网址切出来，各自变成一个「链接色 + 有链接目标」的 Run。
 *
 * 已经在链接/图片标签里（[url] 非空）时不再二次识别——否则 `[看这里](https://a.com)`
 * 里的标签文字会被当成新链接，链接套链接。
 */
private fun emitText(text: String, style: SpanStyle?, url: String?, out: MutableList<Run>) {
    if (text.isEmpty()) return
    if (url != null) {
        out += Run(text, style, url)
        return
    }
    var cursor = 0
    for (match in BARE_URL.findAll(text)) {
        val raw = trimUrlTrail(match.value)
        val target = webUrlOf(raw) ?: continue
        if (match.range.first > cursor) {
            out += Run(text.substring(cursor, match.range.first), style, null)
        }
        out += Run(raw, merge(style, linkSpan()), target)
        cursor = match.range.first + raw.length
    }
    if (cursor == 0) {
        out += Run(text, style, null)
    } else if (cursor < text.length) {
        out += Run(text.substring(cursor), style, null)
    }
}

// ---------------------------------------------------------------------------------------------
// 逐字淡入（时间轴版）
// ---------------------------------------------------------------------------------------------

/**
 * 淡入时长：每段 300ms（设计约定：
 * `animateTo(1f, tween(durationMillis = 300, delayMillis = 0, easing = 三次贝塞尔(0,0,0.2,1)))`）。
 */
internal const val FADE_MILLIS = 300L

/**
 * 新到字符的起始透明度：0.35（先灰后白，仍清晰可见）。
 *
 * 新字不是从全透明淡入：初始值取 0.35（先灰后亮，仍清晰可见），
 * 再在 [FADE_MILLIS] 内用同一条缓动曲线升到 1。
 * 只用 alpha 折算现有字色（深色/浅色主题同一套逻辑），不新增颜色。
 */
internal const val FADE_START_ALPHA = 0.35f

/**
 * 缓动曲线：`CubicBezier(0f, 0f, 0.2f, 1f)`（线性起、慢收尾），
 * 不是默认的 FastOutSlowIn（0.4, 0, 0.2, 1）（设计约定）。
 */
private val FadeEasing = CubicBezierEasing(0f, 0f, 0.2f, 1f)

/**
 * 上一段淡入进度还不足三分之一时，新字并入同一段：对应的透明度门槛 =
 * [FADE_START_ALPHA] + (1 − [FADE_START_ALPHA]) / 3。否则每个字都会各淡各的，
 * 屏幕上会出现「一条锯齿状的淡入前沿」。
 */
private const val MERGE_ALPHA = FADE_START_ALPHA + (1f - FADE_START_ALPHA) / 3f

/**
 * 一次淡入：字符区间 `[start, end)` 在 [startMs] 之后的 [FADE_MILLIS] 内
 * 把透明度从 [FADE_START_ALPHA] 升到 1。
 */
internal class FadeRange(val start: Int, var end: Int, val startMs: Long) {
    fun alphaAt(nowMs: Long): Float {
        val elapsed = nowMs - startMs
        if (elapsed <= 0L) return FADE_START_ALPHA
        if (elapsed >= FADE_MILLIS) return 1f
        val eased = FadeEasing.transform(elapsed.toFloat() / FADE_MILLIS)
        return FADE_START_ALPHA + (1f - FADE_START_ALPHA) * eased
    }
}

/**
 * 逐字淡入的时间轴状态机（设计约定：remember 起点、update 追加、动画完成回调三段）。
 *
 * 设计要点：
 *  - 透明度由**时间**决定，与位置无关：新到的字从 [FADE_START_ALPHA]（0.35，可见的灰）涨到 1，全程 300ms；
 *  - **只给还在淡入的那几段挂样式**，前面已经稳定的字一律按原样式整段画，
 *    不会每帧重算整段文字的透明度；
 *  - 一段淡完就从列表里删掉（动画结束后 `remove`，设计约定），
 *    没有活跃段时上层可以彻底停下每帧回调。
 */
internal class StreamingTextFade {
    private var text = ""
    private val ranges = ArrayList<FadeRange>(4)

    /** 当前还在淡入的段（按起点升序）。渲染与断言都读它。 */
    val active: List<FadeRange> get() = ranges

    /** 屏幕上这段文字现在应该整体不透明了吗（没有活跃段 = 已经全部稳定）。 */
    fun idle(): Boolean = ranges.isEmpty()

    /**
     * 文本变化时调用（在 `LaunchedEffect(text)` 里跑同一套判断）。
     *
     * @param live 还在流式输出。结束（false）时把整段当作稳定文字：所有字 alpha=1。
     * @param nowMs 单调时钟毫秒（与 [FadeRange.startMs] 同一来源）。
     */
    fun update(newText: String, live: Boolean, nowMs: Long) {
        if (!live) {
            // 流式结束：把尾巴当成已完成片段，整段不再淡入，全部 alpha=1
            text = newText
            ranges.clear()
            return
        }
        val appended = newText.length > text.length && newText.startsWith(text)
        if (!appended) {
            // 整段被替换（换会话 / 回滚）：没有「新增的尾巴」，全部按稳定文字处理
            text = newText
            ranges.clear()
            return
        }
        val last = ranges.lastOrNull()
        if (last != null && last.alphaAt(nowMs) < MERGE_ALPHA) {
            // 上一段淡入进度还不到三分之一：并成一段，从它原来的起点继续淡入（设计约定）
            last.end = newText.length
        } else {
            ranges += FadeRange(text.length, newText.length, nowMs)
        }
        text = newText
    }

    /**
     * 每帧推进一次：删掉已经淡完的段（设计约定）。
     *
     * @return 还有没有需要继续走帧的段。false 表示可以停下每帧回调。
     */
    fun advance(nowMs: Long): Boolean {
        ranges.removeAll { it.alphaAt(nowMs) >= 1f }
        return ranges.isNotEmpty()
    }

    /** 现在这一刻该用的透明度：区间 [from, to) 落在某段淡入里就取那一段的 alpha，否则 1。 */
    fun alphaAt(index: Int, nowMs: Long): Float {
        for (range in ranges) {
            if (index >= range.start && index < range.end) return range.alphaAt(nowMs)
        }
        return 1f
    }
}

/** 把 run 的 [from, to) 这一段按原样式（或按 [alpha] 折算的不透明度）append 进去。 */
private fun AnnotatedString.Builder.appendPiece(run: Run, from: Int, to: Int, alpha: Float?, baseColor: Color) {
    if (from >= to) return
    val piece = run.text.substring(from, to)
    if (alpha == null) {
        if (run.style == null) append(piece) else withStyle(run.style) { append(piece) }
    } else {
        // 没有自带颜色的 run（纯文字、粗体）用调用方给的底色：正文是正文色、思考是次要色。
        // 固定取 textPrimary 会让思考里正在淡入的字比周围亮一档。
        val own = run.style?.color?.takeIf { it != Color.Unspecified }
        val color = (own ?: baseColor).copy(alpha = (own ?: baseColor).alpha * alpha)
        withStyle((run.style ?: SpanStyle()).copy(color = color)) { append(piece) }
    }
}

/**
 * 把 runs 画成 AnnotatedString。
 *
 * 链接只写成 [LINK_URL_TAG] 字符串注解（纯数据的命中区），样式照旧由 run 自己的 SpanStyle 给；
 * 文本里**不放** `LinkAnnotation`，否则框架会在抬手时自己打开链接，把长按也当成点击。
 *
 * @param fade 为 null 或没有活跃段时走「整段一次成形」的快路径——稳定文字不逐字处理，
 *   这正是这次改动的重点（旧 RAMP 每帧要给每个字建一个 SpanStyle）。
 */
private fun AnnotatedString.Builder.appendRuns(
    runs: List<Run>,
    fade: StreamingTextFade?,
    nowMs: Long,
    /** 没有自带颜色的 run 在淡入时按这个底色折算透明度（正文=正文色，思考=次要色）。 */
    baseColor: Color = Palette.textPrimary,
) {
    var index = 0
    for (run in runs) {
        if (run.text.isEmpty()) continue
        val from = length
        val end = index + run.text.length
        val act = fade?.active.orEmpty()
        val overlaps = act.isNotEmpty() && act.first().start < end && act.last().end > index
        if (!overlaps) {
            if (run.style == null) append(run.text) else withStyle(run.style) { append(run.text) }
        } else {
            // 只在「有淡入的那几个字」上按段切：一段淡入内的透明度是同一个值，一段 span 就够。
            // 稳定部分仍然整段一次性 append，不逐字处理（旧 RAMP 每帧给每个字建一个 SpanStyle）。
            val fading = fade!!
            val fadeFrom = maxOf(index, act.first().start)
            val fadeTo = minOf(end, act.last().end)
            appendPiece(run, 0, fadeFrom - index, null, baseColor)
            var cursor = fadeFrom - index
            while (cursor < fadeTo - index) {
                val alpha = fading.alphaAt(index + cursor, nowMs)
                var stop = cursor + 1
                while (stop < fadeTo - index && fading.alphaAt(index + stop, nowMs) == alpha) stop++
                appendPiece(run, cursor, stop, if (alpha >= 1f) null else alpha, baseColor)
                cursor = stop
            }
            appendPiece(run, fadeTo - index, run.text.length, null, baseColor)
        }
        index = end
        val target = run.url
        // 链接区间只写成命中区地图（字符串注解）：框架不会因此接管抬手时的点击，
        // 点不点得开由 LinkText 的手势决定（短按才开，长按不动）。
        if (target != null && InlineSyntax.isOpenable(target)) {
            addStringAnnotation(LINK_URL_TAG, target, from, length)
        }
    }
}

/** 行内：**粗体**、*斜体*、`代码`、[文字](url)、<自动链接>、$公式$，外加 `[citation:N]` 角标。 */
fun mdInline(text: String, citations: List<CitationSource> = emptyList()): AnnotatedString = buildAnnotatedString {
    appendRuns(collectFlat(InlineSyntax.scan(text, predict = false), citations), fade = null, nowMs = 0L)
}

/** 行内解析结果（摊平后的线性格子），流式那段要缓存它、只让淡入随时间重画。 */
internal fun mdRuns(
    text: String,
    predict: Boolean,
    citations: List<CitationSource> = emptyList(),
): List<Run> = collectFlat(InlineSyntax.scan(text, predict = predict), citations)

/** 把摊平后的 runs 画成 AnnotatedString（淡入段按 [StreamingTextFade] 的当前透明度着色）。 */
internal fun mdFaded(
    runs: List<Run>,
    fade: StreamingTextFade?,
    nowMs: Long,
    baseColor: Color = Palette.textPrimary,
): AnnotatedString = buildAnnotatedString { appendRuns(runs, fade, nowMs, baseColor) }

private fun collectFlat(segs: List<InlineSeg>, citations: List<CitationSource>): List<Run> {
    val out = ArrayList<Run>(segs.size)
    collect(segs, null, null, out, 0, citations)
    return out
}

/**
 * 正在生成的最后一段：逐字淡入（时间轴，300ms，从 0.35 的可见灰升到满亮）
 * + 未闭合 **粗体** / `行内代码` 预测。历史段落走 [mdInline]，不经过这里。
 *
 * 过程：
 *  - `remember(text, live)` 里登记新增的尾巴（[StreamingTextFade.update]）；
 *  - `LaunchedEffect(text, live)` 里每帧推进，淡完就停（[StreamingTextFade.advance]）——
 *    没有活跃段时这个组合不再被帧回调唤醒，长回答不会一直重组；
 *  - 渲染时只给活跃段算透明度和挂 span。
 *
 * 链接 / 图片 / 公式在两种模式下都不预测源码：没闭合时只画人能读的部分（见 InlineSyntax.scan）。
 *
 * @param baseColor 淡入时给「没有自带颜色的字」用的底色。正文块用默认的正文色（行为不变），
 *   思考正文传次要色——否则思考里正在淡入的字会按正文色算，比周围亮一档。
 * @param citations 本条消息的来源表：`[citation:N]` 按它换成上标数字 + 可点来源，
 *   与 [mdInline] 同一个口径；思考正文不传（那边没有角标可说）。
 */
@Composable
fun mdLiveParagraph(
    text: String,
    live: Boolean,
    baseColor: Color = Palette.textPrimary,
    citations: List<CitationSource> = emptyList(),
): AnnotatedString {
    val fade = remember { StreamingTextFade() }
    // 文本或流式状态变了才登记一次；每帧只推进时间，不重新解析行内语法
    remember(text, live) { fade.update(text, live, nowMs()) }
    // 帧计数：只在还有没淡完的段时递增，淡完就停
    var frame by remember { mutableIntStateOf(0) }
    LaunchedEffect(text, live) {
        if (fade.idle()) return@LaunchedEffect
        do {
            withFrameMillis { frame++ }
        } while (fade.advance(nowMs()))
    }
    // citations 进 key：来源表变了（新一轮搜索回来）要重算角标，否则正文里的号会停在旧表上
    val runs = remember(text, live, citations) { mdRuns(text, predict = live, citations = citations) }
    return remember(runs, frame, baseColor) { mdFaded(runs, fade, nowMs(), baseColor) }
}

/** 单调时钟毫秒，与 `withFrameMillis` 同一基准（都来自 `System.nanoTime()`）。 */
private fun nowMs(): Long = System.nanoTime() / 1_000_000L
