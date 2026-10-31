package io.github.meiyongai.qai.domain

enum class ContextDecisionStage { INITIAL, REFINEMENT }
enum class ContextFailureReason(val description: String) {
    INVALID_JSON("不是完整有效的 JSON"), INVALID_TYPE("字段类型不符合约定"),
    MISSING_FIELD("缺少必需字段"),
    DUPLICATE_FIELD("包含重复字段"), DUPLICATE_ID("包含重复证据 ID"),
    EMPTY_VALUE("必需内容为空"), INVALID_KIND("事实类别不符合约定"),
    INVALID_MESSAGE_ID("证据标识不符合本次短编号格式"),
    UNAVAILABLE_HISTORY_ID("所选背景不属于本次背景消息"),
    UNAVAILABLE_SOURCE_ID("事实来源不属于本次顶层证据"),
    UNAVAILABLE_MEDIA_ID("所选图片不属于本次媒体索引"),
}

/** Application-owned paths and token names only; never attach model output as a cause. */
class ContextDecisionFailure(val reason: ContextFailureReason, val fieldPath: String,
    val stage: ContextDecisionStage, val expectedType: String? = null, val actualType: String? = null) :
    IllegalStateException("上下文理解校验失败：${reason.description}（$fieldPath），已停止本次生成") {
    val diagnostic: String get() = buildString {
        append("contextFailure=").append(reason.name).append(" stage=").append(stage.name).append(" path=").append(fieldPath)
        expectedType?.let { append(" expected=").append(it) }
        actualType?.let { append(" actual=").append(it) }
    }
}
