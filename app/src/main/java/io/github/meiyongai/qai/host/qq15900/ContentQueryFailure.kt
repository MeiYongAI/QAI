package io.github.meiyongai.qai.host.qq15900

internal enum class ContentQueryOperation(val label: String) {
    BY_ID("消息"), REFERENCE("引用消息"), LEGACY_REFERENCE("旧版引用消息"),
    FORWARD_REFERENCE("转发内引用消息"), QUOTED_FORWARD("引用聊天记录定位"), FORWARD("聊天记录"),
}

/** Native text can contain chat data. Only the operation and numeric result are diagnostic. */
internal class ContentQueryFailure(val operation: ContentQueryOperation, val resultCode: Int, val requestId: Long? = null) :
    IllegalStateException("QQ ${operation.label}读取失败（错误码 $resultCode）" +
        (requestId?.let { "（读取追踪号 $it）" } ?: ""))

internal class ContentQueryTimeout(val operation: ContentQueryOperation, val requestId: Long) :
    IllegalStateException("QQ ${operation.label}读取超时（读取追踪号 $requestId）")
