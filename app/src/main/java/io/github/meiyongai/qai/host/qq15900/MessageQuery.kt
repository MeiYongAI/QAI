package io.github.meiyongai.qai.host.qq15900

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Callback ownership ends on completion/cancellation; a late native result cannot mutate the reader. */
internal suspend fun <T> awaitMessageQuery(
    timeoutMillis: Long = 30_000,
    timeoutFailure: () -> Throwable = { IllegalStateException("QQ 引用消息读取超时，请打开被引用消息确认它仍可读取后重试") },
    submit: ((Result<List<T>>) -> Unit) -> Unit,
): List<T> {
    val result = CompletableDeferred<List<T>>()
    try {
        submit { records -> records.fold(result::complete, result::completeExceptionally) }
        return withTimeoutOrNull(timeoutMillis) { result.await() }
            ?: throw timeoutFailure()
    } finally { result.cancel() }
}
