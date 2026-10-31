package io.github.meiyongai.qai.domain

/** Application-owned diagnostics contain no model text or provider error body. */
enum class CandidateFailureReason(val description: String) {
    EMPTY_RESPONSE("模型返回了空正文，未生成候选回复"),
    INVALID_JSON("模型返回的候选内容不是完整有效的 JSON"),
    INVALID_STRUCTURE("模型未按约定返回 candidates 字符串数组"),
    NO_CANDIDATES("模型返回了空候选列表，本次未生成可选择的回复"),
    BLANK_CANDIDATE("模型返回了空白候选回复"),
    DUPLICATE_CANDIDATE("模型返回了重复候选回复"),
}

class CandidateResponseFailure(val reason: CandidateFailureReason) : IllegalArgumentException(reason.description)

object CandidateReplies {
    fun validate(values: List<String>) {
        if (values.isEmpty()) throw CandidateResponseFailure(CandidateFailureReason.NO_CANDIDATES)
        if (values.any(String::isBlank)) throw CandidateResponseFailure(CandidateFailureReason.BLANK_CANDIDATE)
        if (values.map(String::trim).distinct().size != values.size)
            throw CandidateResponseFailure(CandidateFailureReason.DUPLICATE_CANDIDATE)
    }
}
