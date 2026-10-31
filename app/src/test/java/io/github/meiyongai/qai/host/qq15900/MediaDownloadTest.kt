package io.github.meiyongai.qai.host.qq15900

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class MediaDownloadTest {
    @get:Rule val files = TemporaryFolder()
    private val root = MediaLocation(MediaAddress(2, "private-peer", 900), MediaOrigin.MESSAGE)
    private val source = root.forwarded().forwarded().image(17, 301)

    private class Transport : MediaTransport {
        val listeners = mutableListOf<(Result<MediaDownloadEvent>) -> Unit>()
        val requests = mutableListOf<MediaSource>()
        var onRequest: (MediaSource) -> Unit = {}
        var removed = 0
        var closeError: Exception? = null
        override fun subscribe(listener: (Result<MediaDownloadEvent>) -> Unit): AutoCloseable {
            listeners += listener
            return AutoCloseable {
                listeners -= listener
                removed++
                closeError?.let { throw it }
            }
        }
        override fun request(source: MediaSource) {
            check(listeners.isNotEmpty()) { "must subscribe before submitting" }
            requests += source
            onRequest(source)
        }
        fun emit(event: MediaDownloadEvent) = listeners.toList().forEach { it(Result.success(event)) }
    }

    private fun image() = files.newFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }.absolutePath
    private fun event(path: String? = null, msg: Long = 900, element: Long = 301, type: Int = 1,
        status: Int = 4, code: Long = 0, serverCode: Long = 0) =
        MediaDownloadEvent(msg, element, type, status, path, code, serverCode)

    @Test fun nestedForwardUsesOuterAddressForRequestAndCompletion() = runTest {
        val transport = Transport()
        val path = image()
        val result = async { MediaDownload(transport, MediaTrace {}).read(source) }
        runCurrent()
        val request = transport.requests.single()
        assertEquals(root.address, request.address)
        assertEquals(17L, request.contentMessageId)
        assertEquals(301L, request.elementId)
        transport.emit(event(path, msg = 17)) // The displayed child is not the native download address.
        runCurrent()
        assertFalse(result.isCompleted)
        transport.emit(event(path))
        assertEquals(path, result.await())
        assertEquals(1, transport.removed)
    }

    @Test fun normalAndReplyMessagesKeepTheirOwnEffectiveAddresses() = runTest {
        val path = image()
        val normal = root.image(900, 301)
        val reply = MediaLocation(MediaAddress(1, "reply-peer", 800), MediaOrigin.REPLY).image(81, 301)
        for (source in listOf(normal, reply)) {
            val transport = Transport().apply {
                onRequest = { emit(event(path, msg = it.address.msgId)) }
            }
            assertEquals(path, MediaDownload(transport, MediaTrace {}).read(source))
            assertEquals(source.address, transport.requests.single().address)
        }
    }

    @Test fun genericAndOriginalCompletionsBothResolveIncludingSynchronousCallback() = runTest {
        for (type in listOf(0, 1)) {
            val path = image()
            val transport = Transport().apply { onRequest = { emit(event(path, type = type)) } }
            assertEquals(path, MediaDownload(transport, MediaTrace {}).read(source))
            assertEquals(1, transport.removed)
        }
    }

    @Test fun anotherElementThumbnailAndProgressCannotCompleteOriginalRequest() = runTest {
        val path = image()
        val transport = Transport()
        val result = async { MediaDownload(transport, MediaTrace {}).read(source) }
        runCurrent()
        transport.emit(event(path, element = 302))
        transport.emit(event(path, type = 2))
        transport.emit(event(path, status = 2))
        runCurrent()
        assertFalse(result.isCompleted)
        transport.emit(event(path, type = 0))
        assertEquals(path, result.await())
    }

    @Test fun twoForwardRootsWithSameChildIdsDoNotShareResults() = runTest {
        val transport = Transport()
        val other = root.copy(address = root.address.copy(msgId = 901)).forwarded().image(17, 301)
        assertNotEquals(source.key, other.key)
        val first = async { MediaDownload(transport, MediaTrace {}).read(source) }
        val second = async { MediaDownload(transport, MediaTrace {}).read(other) }
        runCurrent()
        val firstPath = image()
        val secondPath = image()
        transport.emit(event(secondPath, msg = 901))
        runCurrent()
        assertFalse(first.isCompleted)
        assertEquals(secondPath, second.await())
        transport.emit(event(firstPath))
        assertEquals(firstPath, first.await())
        assertEquals(2, transport.removed)
    }

    @Test fun terminalErrorsAreImmediateAndRetainBothErrorCodes() = runTest {
        for (status in listOf(5, 6)) for (type in listOf(0, 1, 2)) {
            val transport = Transport().apply {
                onRequest = { emit(event(type = type, status = status, code = 2006021, serverCode = 403)) }
            }
            val error = runCatching { MediaDownload(transport, MediaTrace {}).read(source) }.exceptionOrNull()
            assertNotNull(error)
            assertTrue(error!!.message!!.contains("2006021"))
            assertTrue(error.message!!.contains("403"))
            assertFalse(error.message!!.contains("超时"))
            assertEquals(1, transport.removed)
        }
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test fun completedDownloadRequiresAReadableNonemptyFile() = runTest {
        val empty = files.newFile().absolutePath
        for (path in listOf(null, "", "missing-picture", empty, files.root.absolutePath)) {
            val transport = Transport().apply { onRequest = { emit(event(path)) } }
            val error = runCatching { MediaDownload(transport, MediaTrace {}).read(source) }.exceptionOrNull()
            assertTrue(error!!.message!!.contains("文件不可读"))
            assertEquals(1, transport.removed)
        }
    }

    @Test fun timeoutRecordsWhyNotificationsDidNotMatchWithoutInventingNetworkFailure() = runTest {
        val log = mutableListOf<String>()
        val transport = Transport()
        val result = async { runCatching { MediaDownload(transport, MediaTrace(log::add)).read(source) } }
        runCurrent()
        transport.emit(event(image(), msg = 17))
        advanceTimeBy(29_999)
        assertFalse(result.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        val error = result.await().exceptionOrNull()!!
        assertTrue(error.message!!.contains("超时"))
        assertFalse(error.message!!.contains("网络"))
        assertTrue(log.any { "event=timeout callbacks=1 matching=0" in it && "contentMessageMatch=true" in it })
        assertEquals(1, transport.removed)
    }

    @Test fun cancellationDetachesAndLateCallbackCannotAffectNextRead() = runTest {
        val transport = Transport()
        val first = async { MediaDownload(transport, MediaTrace {}).read(source) }
        runCurrent()
        val late = transport.listeners.single()
        first.cancelAndJoin()
        assertEquals(1, transport.removed)
        val second = async { MediaDownload(transport, MediaTrace {}).read(source) }
        runCurrent()
        late(Result.success(event(image())))
        runCurrent()
        assertFalse(second.isCompleted)
        val path = image()
        transport.emit(event(path))
        assertEquals(path, second.await())
        assertEquals(2, transport.removed)
    }

    @Test fun submitAndDecodeFailuresBothReleaseListenerWithoutWaiting() = runTest {
        val failure = IllegalArgumentException("contract error")
        val submit = Transport().apply { onRequest = { throw failure } }
        assertSame(failure, runCatching { MediaDownload(submit, MediaTrace {}).read(source) }.exceptionOrNull())
        assertEquals(1, submit.removed)
        val decode = Transport().apply { onRequest = { listeners.single()(Result.failure(failure)) } }
        val decodedError = runCatching { MediaDownload(decode, MediaTrace {}).read(source) }.exceptionOrNull()
        // Coroutines can copy exceptions when recovering an asynchronous stack trace.
        assertEquals(failure.javaClass, decodedError!!.javaClass)
        assertEquals(failure.message, decodedError.message)
        assertEquals(1, decode.removed)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test fun cleanupFailureDoesNotReplaceOriginalFailure() = runTest {
        val failure = IllegalStateException("request failed")
        val cleanup = IllegalStateException("remove failed")
        val transport = Transport().apply { onRequest = { throw failure }; closeError = cleanup }
        val error = runCatching { MediaDownload(transport, MediaTrace {}).read(source) }.exceptionOrNull()
        assertSame(failure, error)
        assertEquals(listOf(cleanup), error!!.suppressed.toList())
    }

    @Test fun diagnosticsNeverIncludePeerSourceKeyOrPath() = runTest {
        val log = mutableListOf<String>()
        val path = image()
        val transport = Transport().apply { onRequest = { emit(event(path)) } }
        MediaDownload(transport, MediaTrace(log::add)).read(source)
        val text = log.joinToString("\n")
        assertTrue(text.contains("event=request"))
        assertTrue(text.contains("event=callback"))
        assertTrue(text.contains("event=complete"))
        assertFalse(text.contains(source.address.peerUid))
        assertFalse(text.contains(source.key))
        assertFalse(text.contains(path))
    }
}
