package io.github.meiyongai.qai.core

import io.github.meiyongai.qai.data.network.StreamRequestFailure
import io.github.meiyongai.qai.domain.CandidateResponseFailure
import io.github.meiyongai.qai.domain.ContextDecisionFailure
import io.github.meiyongai.qai.host.qq15900.ContentQueryFailure
import io.github.meiyongai.qai.host.qq15900.ContentQueryTimeout

/** Throwable messages from QQ/HTTP may contain user data. Keep exception types and call sites only. */
internal fun failureDetails(error: Throwable): String = buildString {
    val visited = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
    var cause: Throwable? = error
    while (cause != null && visited.add(cause)) {
        if (isNotEmpty()) append("\nCaused by: ")
        append(cause.javaClass.name)
        if (cause is StreamRequestFailure) append(" [").append(cause.diagnostic).append(']')
        if (cause is CandidateResponseFailure) append(" [candidateFailure=").append(cause.reason.name).append(']')
        if (cause is ContextDecisionFailure) append(" [").append(cause.diagnostic).append(']')
        if (cause is ContentQueryFailure) append(" [contentQuery=").append(cause.operation.name)
            .append(" resultCode=").append(cause.resultCode).append(" request=").append(cause.requestId).append(']')
        if (cause is ContentQueryTimeout) append(" [contentQuery=").append(cause.operation.name)
            .append(" timeout=true request=").append(cause.requestId).append(']')
        cause.stackTrace.forEach { append("\n  at ").append(it) }
        cause = cause.cause
    }
}
