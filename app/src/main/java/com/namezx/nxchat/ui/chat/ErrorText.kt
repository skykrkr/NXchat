package com.namezx.nxchat.ui.chat

import com.namezx.nxchat.net.ApiError
import com.namezx.nxchat.net.ApiErrorKind

/**
 * 把网络层的错误分类翻成「用户看了知道该干什么」的一句中文。
 *
 * 为什么不让界面直接显示 describe()：那是给排错看的（带英文原文与状态码），
 * 而鉴权失败、断网、中途中断三件事的处置完全不同——换 Key、重试、接受内容不完整。
 * 先把动作写清楚，再在括号里附上原始描述，既不丢线索也不让人对着英文发呆。
 */
internal fun streamErrorText(kind: ApiErrorKind, status: Int?, detail: String): String {
    // 网络类错误自带的 describe() 也以「网络连接失败：」开头，直接用会在界面上重复一遍，
    // 这里只保留后面的具体原因（例如 DNS 解析失败、连接被重置）
    val clean = detail.removePrefix("网络连接失败：").removePrefix("网络连接失败:")
    val tail = if (clean.isBlank()) "" else "（$clean）"
    return when {
        status == 401 -> "鉴权失败：API Key 无效或已失效，请到设置页重新填写$tail"
        status == 402 -> "账户余额不足，请充值后重试$tail"
        status == 429 -> "请求过于频繁，稍等一会儿再试$tail"
        status != null && status >= 500 -> "服务端暂时不可用（HTTP $status），请稍后重试$tail"
        status != null -> "请求被拒绝（HTTP $status）$tail"
        kind == ApiErrorKind.NETWORK -> "网络连接失败，请检查网络设置后重试$tail"
        kind == ApiErrorKind.INTERRUPTED -> "连接在回复结束前中断，上面的内容可能不完整"
        kind == ApiErrorKind.PROTOCOL -> "响应不是事件流，可能有代理改写了返回内容$tail"
        kind == ApiErrorKind.STREAM -> "服务在返回途中报错$tail"
        // 剩下的情况（例如本地前置校验）文案本身就是中文，直接用它
        else -> detail
    }
}

/** 异常版：设置页校验这类「一次性请求」拿到的是异常，不是流事件。 */
internal fun errorTextOf(error: Throwable): String =
    if (error is ApiError) {
        streamErrorText(error.kind, (error as? ApiError.Http)?.status, error.message.orEmpty())
    } else {
        // 不认识的异常只报最朴素的一句：堆栈里可能带请求头，绝不能进界面或日志
        "本地请求失败：${error.javaClass.simpleName}"
    }

/**
 * 校验按钮专用的文案。
 *
 * 与消息气泡里的文案区别：用户此刻就站在设置页、Key 就在输入框里，
 * 再写「请到设置页重新填写」纯属绕圈子；这里只告诉他「这个 Key 不行」。
 */
internal fun verifyErrorText(error: Throwable): String =
    if (error is ApiError) {
        // ApiError.message 就是服务端的原始 detail（不含「服务返回 HTTP xxx」前缀）
        val detail = error.message.orEmpty()
        when {
            (error as? ApiError.Http)?.status == 401 ->
                if (detail.isBlank()) "Key 无效或已失效" else "Key 无效或已失效（$detail）"
            error.kind == ApiErrorKind.NETWORK -> {
                val clean = detail.removePrefix("网络连接失败：").removePrefix("网络连接失败:")
                if (clean.isBlank()) "网络连接失败，请检查网络设置后重试" else "网络连接失败，请检查网络设置后重试（$clean）"
            }
            else -> streamErrorText(error.kind, (error as? ApiError.Http)?.status, detail)
        }
    } else {
        // 同上：只露异常类名，避免把请求细节带进界面
        "本地请求失败：${error.javaClass.simpleName}"
    }
