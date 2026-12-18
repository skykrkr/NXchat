package com.namezx.nxchat.net

import java.io.IOException

/**
 * 接口失败的统一分类（上游 client.ts 的 ApiErrorKind）。
 *
 * 为什么要分类而不是直接抛字符串：五类错误的处置完全不同——
 * http/interrupted 可以只提示、network 值得重试、protocol 说明中间有代理或网关在改响应。
 * 界面按 kind 决定文案与是否给「重试」。
 */
enum class ApiErrorKind { HTTP, STREAM, NETWORK, INTERRUPTED, PROTOCOL }

sealed class ApiError(message: String, cause: Throwable? = null) : Exception(message, cause) {

    abstract val kind: ApiErrorKind

    /** 给界面用的一句话中文；不含任何凭据，也不含请求头。 */
    abstract fun describe(): String

    /** 非 2xx 响应；[detail] 优先取服务端 error.message。 */
    class Http(val status: Int, val detail: String) : ApiError(detail.ifBlank { "HTTP $status" }) {
        override val kind = ApiErrorKind.HTTP
        override fun describe(): String =
            if (detail.isBlank()) "服务返回 HTTP $status" else "服务返回 HTTP $status：$detail"
    }

    /** 流中出现错误帧（例如等待生成超时），随后服务端会关连接。 */
    class Stream(val detail: String) : ApiError(detail) {
        override val kind = ApiErrorKind.STREAM
        override fun describe(): String = "服务在流式返回中报错：$detail"
    }

    /** 请求没到服务端：断网、DNS 失败、连接被重置。 */
    class Network(val origin: Throwable) : ApiError(origin.message ?: origin.javaClass.simpleName, origin) {
        override val kind = ApiErrorKind.NETWORK
        // 用构造参数 origin 而不是 Exception.cause：后者可空，编译器要求每次判空
        override fun describe(): String =
            "网络连接失败：${origin.message ?: origin.javaClass.simpleName}"
    }

    /** 流在 message_stop 之前结束：内容可能被截断，但不能推测原因。 */
    class Interrupted : ApiError("流在 message_stop 之前结束") {
        override val kind = ApiErrorKind.INTERRUPTED
        override fun describe(): String = "连接在回复结束前中断，内容可能不完整"
    }

    /** 响应不是事件流（常见于中间代理返回的 JSON 错误页）。 */
    class Protocol(val status: Int, val detail: String) : ApiError(detail.ifBlank { "响应不是事件流" }) {
        override val kind = ApiErrorKind.PROTOCOL
        override fun describe(): String =
            if (detail.isBlank()) "响应不是事件流（非 SSE），可能有代理改写了响应" else "响应不是事件流（非 SSE）：$detail"
    }
}

/** 上游 errors.ts 的 ApiErrorCondition：只按状态码归类，不生成文案。 */
enum class ApiErrorCondition {
    UNAUTHORIZED,
    INSUFFICIENT_BALANCE,
    TOO_LARGE,
    RATE_LIMITED,
    SERVER_BUSY,
    NETWORK,
    OTHER,
}

/** 401 换 Key、402 充值、413 附件过大、429 限流、5xx 服务繁忙；其余归 OTHER。 */
fun classifyStatus(status: Int?): ApiErrorCondition = when {
    status == 401 -> ApiErrorCondition.UNAUTHORIZED
    status == 402 -> ApiErrorCondition.INSUFFICIENT_BALANCE
    status == 413 -> ApiErrorCondition.TOO_LARGE
    status == 429 -> ApiErrorCondition.RATE_LIMITED
    (status ?: 0) >= 500 -> ApiErrorCondition.SERVER_BUSY
    else -> ApiErrorCondition.OTHER
}

fun classifyApiError(error: Throwable): ApiErrorCondition {
    if (error !is ApiError) return ApiErrorCondition.OTHER
    if (error is ApiError.Network) return ApiErrorCondition.NETWORK
    val status = (error as? ApiError.Http)?.status
    return classifyStatus(status)
}

/** 网络、限流、服务端繁忙这三种重试可能成功；鉴权与参数类错误重试无用。 */
fun isRetryableApiError(error: Throwable): Boolean = when (classifyApiError(error)) {
    ApiErrorCondition.NETWORK,
    ApiErrorCondition.RATE_LIMITED,
    ApiErrorCondition.SERVER_BUSY,
    -> true
    else -> false
}

/**
 * 把任意异常收拢成五类之一。
 *
 * 为什么兜底也归 NETWORK：开源 chat-demo 的实现里 fetch 抛出的任何异常都算「请求没到服务端」，
 * 保持同一语义；异常类名保留在 cause 里，排错时仍能看出真实原因。
 */
internal fun asApiError(error: Throwable): ApiError = when (error) {
    is ApiError -> error
    is IOException -> ApiError.Network(error)
    else -> ApiError.Network(error)
}
