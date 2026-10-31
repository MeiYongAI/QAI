package io.github.meiyongai.qai.data.network

import java.io.IOException

/** Only protocol metadata is loggable; provider bodies and exception messages are not. */
internal class StreamRequestFailure(
    val httpStatus: Int?,
    val structured: Boolean,
    cause: Throwable?,
    val attemptedKeys: Int = 1,
    val context: Boolean = false,
) : IOException((if (attemptedKeys > 1) "已尝试 $attemptedKeys 条密钥，均不可用。" else "") + message(httpStatus, structured, context), cause) {
    val canRotateKey: Boolean get() = httpStatus in setOf(401, 402, 403, 429)
    val diagnostic: String get() = "httpStatus=${httpStatus ?: "none"} output=${if (context) "CONTEXT" else if (structured) "CANDIDATES" else "TEXT"} attemptedKeys=$attemptedKeys"

    companion object {
        private fun message(status: Int?, structured: Boolean, context: Boolean): String = when {
            status == null -> "模型接口连接失败，未收到 HTTP 响应"
            status == 401 -> "模型接口认证失败（HTTP 401），请检查 API Key"
            status == 402 -> "模型接口余额或额度不足（HTTP 402），请检查账号额度"
            status == 403 -> "模型接口拒绝访问（HTTP 403），请检查账号和模型访问权限"
            status == 429 -> "模型接口限流或额度不足（HTTP 429），请检查服务商返回的限制"
            context && status in setOf(400, 422) ->
                "上下文理解请求被接口拒绝（HTTP $status），请检查请求参数及接口和模型的 JSON Output 支持"
            structured && status in setOf(400, 422) ->
                "候选请求被接口拒绝（HTTP $status），请检查请求参数及接口和模型的 JSON Output 支持"
            status in 200..299 -> "模型流式响应异常（HTTP $status），请检查响应格式或连接中断"
            else -> "模型接口请求失败（HTTP $status）"
        }
    }
}
