package io.github.meiyongai.qai.host.qq15900

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

internal data class MediaDownloadEvent(
    val msgId: Long,
    val elementId: Long,
    val downloadType: Int,
    val status: Int,
    val path: String?,
    val errorCode: Long,
    val serverErrorCode: Long,
)

/** One QQ service instance owns both subscription and submission. */
internal interface MediaTransport {
    fun subscribe(listener: (Result<MediaDownloadEvent>) -> Unit): AutoCloseable
    fun request(source: MediaSource)
}

internal class MediaTrace(private val write: (String) -> Unit) {
    val id = sequence.incrementAndGet()
    private val started = System.nanoTime()
    fun event(detail: String) = write("MediaRead request=$id elapsedMs=${(System.nanoTime() - started) / 1_000_000} $detail")

    companion object {
        private val sequence = AtomicLong()
    }
}

/** QQ 15900 completion protocol, independent of reflection so races and cancellation can be tested. */
internal class MediaDownload(
    private val transport: MediaTransport,
    private val trace: MediaTrace,
    private val readable: (String?) -> Boolean = ::readableImage,
) {
    suspend fun read(source: MediaSource): String {
        val result = CompletableDeferred<String>()
        val callbacks = AtomicInteger()
        val matching = AtomicInteger()
        val lastRelevant = AtomicReference("none")
        var subscription: AutoCloseable? = null
        var failure: Throwable? = null
        try {
            coroutineContext.ensureActive()
            subscription = transport.subscribe { notification ->
                if (result.isActive) notification.fold(onSuccess = { event ->
                    callbacks.incrementAndGet()
                    val messageMatches = event.msgId == source.address.msgId
                    val elementMatches = event.elementId == source.elementId
                    if (messageMatches || elementMatches) {
                        val detail = "messageMatch=$messageMatches elementMatch=$elementMatches " +
                            "contentMessageMatch=${event.msgId == source.contentMessageId} " +
                            "downloadType=${event.downloadType} status=${event.status} " +
                            "errorCode=${event.errorCode} serverErrorCode=${event.serverErrorCode}"
                        lastRelevant.set(detail)
                        trace.event("event=callback $detail")
                    }
                    if (messageMatches && elementMatches) {
                        matching.incrementAndGet()
                        try {
                            when (event.status) {
                                4 -> if (event.downloadType == 0 || event.downloadType == 1) {
                                    check(readable(event.path)) { "QQ 图片下载完成，但文件不可读（追踪号 ${trace.id}）" }
                                    result.complete(checkNotNull(event.path))
                                }
                                // QQ reports terminal failures independently of the requested picture size.
                                5, 6 -> result.completeExceptionally(IllegalStateException(
                                    "QQ 图片下载失败：错误码 ${event.errorCode}，服务端码 ${event.serverErrorCode}（追踪号 ${trace.id}）"))
                                // Progress/nonterminal notifications cannot complete a download.
                            }
                        } catch (error: Exception) {
                            result.completeExceptionally(error)
                        }
                    }
                }, onFailure = { error -> result.completeExceptionally(error) })
            }
            coroutineContext.ensureActive()
            trace.event("event=request downloadType=1 thumbSize=0")
            transport.request(source)
            val path = withTimeoutOrNull(30_000) { result.await() }
            if (path == null) {
                trace.event("event=timeout callbacks=${callbacks.get()} matching=${matching.get()} last=${lastRelevant.get()}")
                error("QQ 图片读取超时：30 秒内未获得有效下载结果（追踪号 ${trace.id}）")
            }
            trace.event("event=complete callbacks=${callbacks.get()} matching=${matching.get()}")
            return path
        } catch (error: Throwable) {
            failure = error
            trace.event("event=${if (error is CancellationException) "cancelled" else "failed"} exception=${error.javaClass.simpleName}")
            throw error
        } finally {
            // Ignore late notifications, including a callback racing listener removal.
            result.cancel()
            try {
                subscription?.close()
                if (subscription != null) trace.event("event=listener_removed")
            } catch (error: Exception) {
                trace.event("event=listener_remove_failed exception=${error.javaClass.simpleName}")
                if (failure == null) throw error else failure.addSuppressed(error)
            }
        }
    }
}

internal fun readableImage(path: String?): Boolean =
    !path.isNullOrBlank() && File(path).let { it.isFile && it.canRead() && it.length() > 0 }
