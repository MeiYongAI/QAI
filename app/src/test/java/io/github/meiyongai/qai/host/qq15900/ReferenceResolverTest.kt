package io.github.meiyongai.qai.host.qq15900

import io.github.meiyongai.qai.domain.MessageReferenceIndex
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReferenceResolverTest {
    private data class Record(val id: Long, val seq: Long = id, val sender: String = "author", val peer: String = "chat",
        val clientSeq: Long = 0, val time: Long = 0)
    private class Fixture {
        val index = MessageReferenceIndex<Record> { it.id }
        val idCalls = mutableListOf<List<Long>>()
        val seqCalls = mutableListOf<Long>()
        val replyCalls = mutableListOf<Long>()
        val forwardCalls = mutableListOf<Pair<Long,Long>>()
        val legacyCalls = mutableListOf<LegacyReply>()
        var idResult: suspend (List<Long>) -> List<Record> = { emptyList() }
        var seqResult: suspend (Long) -> List<Record> = { emptyList() }
        var forwardResult: suspend (Long,Long) -> List<Record> = { _,_ -> emptyList() }
        var legacyResult: suspend (LegacyReply) -> List<Record> = { emptyList() }
        var storedResult: suspend (ReplyReference) -> List<Record> = { emptyList() }
        val resolver = ReferenceResolver(index, Record::id, Record::seq, Record::sender, { it.peer == "chat" },
            { idCalls += it; idResult(it) }, { replyId, seq -> replyCalls += replyId; seqCalls += seq; seqResult(seq) },
            { root, child -> forwardCalls += root to child; forwardResult(root,child) },
            { legacyCalls += it; legacyResult(it) }, Record::clientSeq, Record::time, { storedResult(it) })
        suspend fun resolve(scope: Long?, reference: ReplyReference) = resolver.resolve(scope, reference, 1000L)
    }
    private fun reference(id: Long = 7, seq: Long? = null) = ReplyReference(listOf(id), seq, "author")

    @Test fun quoteOutsideRecentHistoryUsesAllLoadedRecordsWithoutNativeCall() = runTest {
        val f = Fixture()
        f.index.register(null, (1L..100L).map { Record(it) })
        assertEquals(7L, f.resolve(null, reference())!!.id)
        assertTrue(f.idCalls.isEmpty()); assertTrue(f.seqCalls.isEmpty())
        assertEquals(1, f.resolver.loaded)
    }

    @Test fun unloadedQuoteIsFetchedByIdentityAndCachedForThisRead() = runTest {
        val f = Fixture()
        f.idResult = { listOf(Record(7)) }
        repeat(2) { assertEquals(7L, f.resolve(null, reference())!!.id) }
        assertEquals(listOf(listOf(7L)), f.idCalls)
        assertEquals(1, f.resolver.fetched); assertEquals(1, f.resolver.loaded)
    }

    @Test fun sequenceResolvesLocalIdMappingButNeverAcceptsItsNeighbors() = runTest {
        val f = Fixture()
        f.idResult = { listOf(Record(7, 29)) }
        f.seqResult = { listOf(Record(80, 29), Record(81, 30), Record(82, 31)) }
        assertEquals(81L, f.resolve(null, reference(seq = 30))!!.id)
        assertEquals(listOf(30L), f.seqCalls)
        assertEquals(listOf(1000L), f.replyCalls)
        assertTrue(f.idCalls.isEmpty())
        assertEquals(81L, f.index.find(null) { it.seq == 30L }!!.id)
        val missing = Fixture().apply { seqResult = { listOf(Record(80, 29), Record(82, 31)) } }
        assertNull(missing.resolve(null, reference(seq = 30)))
        assertEquals(1, missing.resolver.missing)
    }

    @Test fun loadedSequenceCanResolveChangedMessageIdWithoutQuery() = runTest {
        val f = Fixture()
        f.index.register(null, listOf(Record(81, 30)))
        assertEquals(81L, f.resolve(null, reference(seq = 30))!!.id)
        assertTrue(f.idCalls.isEmpty())
    }

    @Test fun matchingIdFromAnotherPeerOrSenderIsRejected() = runTest {
        for (record in listOf(Record(7, sender = "other"), Record(7, peer = "other"))) {
            val f = Fixture().apply { idResult = { listOf(record) } }
            f.index.register(null, listOf(record))
            assertNull(f.resolve(null, reference()))
            assertNull(f.index.find(null) { it.peer == "chat" && it.sender == "author" })
        }
    }

    @Test fun forwardNamespaceNeverFallsThroughIntoOrdinaryChatQuery() = runTest {
        val f = Fixture().apply { idResult = { listOf(Record(7)) } }
        f.index.register(null, listOf(Record(7)))
        assertNull(f.resolve(100, reference()))
        assertTrue(f.idCalls.isEmpty()); assertTrue(f.seqCalls.isEmpty())
        assertEquals(listOf(100L to 1000L), f.forwardCalls)
        f.index.register(100, listOf(Record(7, peer = "forward")))
        assertEquals("forward", f.resolve(100, reference())!!.peer)
    }

    @Test fun forwardQueryUsesRootAndQuotingChildAndCachesWithinOnlyThatRoot() = runTest {
        val f = Fixture().apply { forwardResult = { _,_ -> listOf(Record(81,30,peer="original-chat")) } }
        assertEquals(81L, f.resolve(100,reference(seq=30))!!.id)
        assertEquals(listOf(100L to 1000L),f.forwardCalls)
        assertNull(f.index.resolve(null,listOf(81)))
        assertNull(f.index.resolve(200,listOf(81)))
        assertEquals(81L,f.index.resolve(100,listOf(81))!!.id)
        assertTrue(f.idCalls.isEmpty()); assertTrue(f.seqCalls.isEmpty())
    }

    @Test fun legacyReferenceUsesClientSequenceAndTimeInsteadOfDisplayId() = runTest {
        val f = Fixture().apply { legacyResult = { listOf(
            Record(80,clientSeq=60,time=10),Record(81,clientSeq=60,time=11)) } }
        val legacy = LegacyReply(60,11)
        assertEquals(81L,f.resolve(null,ReplyReference(listOf(7),null,"author",legacy))!!.id)
        assertEquals(listOf(legacy),f.legacyCalls)
        assertTrue(f.idCalls.isEmpty()); assertTrue(f.seqCalls.isEmpty())
    }

    @Test fun unrelatedPersistedSequenceDoesNotSuppressNativeSourceQuery() = runTest {
        val f = Fixture().apply {
            storedResult = { listOf(Record(7,30,sender="wrong-author")) }
            seqResult = { listOf(Record(81,30)) }
        }
        assertEquals(81L,f.resolve(null,reference(seq=30))!!.id)
        assertEquals(listOf(30L),f.seqCalls)
    }

    @Test fun nativeRouteFailureIsReturnedWithoutTryingOtherAddresses() = runTest {
        val failure = ContentQueryFailure(ContentQueryOperation.FORWARD_REFERENCE,4,1)
        val f = Fixture().apply { forwardResult = { _,_ -> throw failure } }
        assertSame(failure,runCatching { f.resolve(100,reference()) }.exceptionOrNull())
        assertTrue(f.idCalls.isEmpty()); assertTrue(f.seqCalls.isEmpty()); assertTrue(f.legacyCalls.isEmpty())
        assertEquals(0,f.resolver.fetched)
    }

    @Test fun queryTimeoutRetainsItsActualOperation() = runTest {
        val timedOut = async { runCatching {
            awaitMessageQuery<Int>(100, { ContentQueryTimeout(ContentQueryOperation.QUOTED_FORWARD,5) }) { }
        } }
        advanceUntilIdle()
        val failure = timedOut.await().exceptionOrNull() as ContentQueryTimeout
        assertEquals(ContentQueryOperation.QUOTED_FORWARD,failure.operation)
        assertEquals(5L,failure.requestId)
    }

    @Test fun cancellationCannotRegisterLateNativeResult() = runTest {
        val f = Fixture()
        val gate = CompletableDeferred<Unit>()
        f.idResult = { withContext(NonCancellable) { gate.await() }; listOf(Record(7)) }
        val job = launch { f.resolve(null, reference()) }
        runCurrent(); job.cancel(); gate.complete(Unit); advanceUntilIdle()
        assertTrue(job.isCancelled)
        assertNull(f.index.resolve(null, listOf(7)))
        assertEquals(0, f.resolver.fetched)
    }

    @Test fun queryHandlesSynchronousCallbackErrorsAndTimeout() = runTest {
        assertEquals(listOf(7), awaitMessageQuery<Int> { it(Result.success(listOf(7))) })
        assertTrue(runCatching { awaitMessageQuery<Int> { it(Result.failure(IllegalStateException("native rejected"))) } }
            .exceptionOrNull()!!.message!!.contains("native rejected"))
        val timedOut = async { runCatching { awaitMessageQuery<Int>(100) { } } }
        advanceUntilIdle()
        assertTrue(timedOut.await().exceptionOrNull()!!.message!!.contains("引用消息读取超时"))
    }

    @Test fun lateOrDuplicateCallbacksCannotChangeCompletedQueryOrNextQuery() = runTest {
        lateinit var first: (Result<List<Int>>) -> Unit
        val stopped = async { awaitMessageQuery<Int> { first = it } }
        runCurrent(); stopped.cancel(); runCurrent()
        first(Result.success(listOf(7)))
        lateinit var second: (Result<List<Int>>) -> Unit
        val next = async { awaitMessageQuery<Int> { second = it } }
        runCurrent(); first(Result.failure(IllegalStateException("late")))
        assertFalse(next.isCompleted)
        second(Result.success(listOf(8))); second(Result.success(listOf(9)))
        assertEquals(listOf(8), next.await())
    }
}
