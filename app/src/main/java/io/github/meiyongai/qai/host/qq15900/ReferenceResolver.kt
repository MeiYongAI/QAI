package io.github.meiyongai.qai.host.qq15900

import io.github.meiyongai.qai.domain.MessageReferenceIndex
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Root IDs address the enclosing forward; they are never aliases for its quoted child. */
internal data class LegacyReply(val clientSequence: Long, val time: Long)

internal data class ReplyReference(val ids: List<Long>, val sequence: Long?, val sender: String,
    val legacy: LegacyReply? = null) {
    init {
        require(ids.all { it != 0L } && ids.distinct().size == ids.size)
        require(sequence == null || sequence > 0)
    }
}

/** AIO cache and native results must satisfy the same identity and chat checks. */
internal class ReferenceResolver<T>(
    private val index: MessageReferenceIndex<T>,
    private val idOf: (T) -> Long,
    private val sequenceOf: (T) -> Long,
    private val senderOf: (T) -> String,
    private val inConversation: (T) -> Boolean,
    private val byIds: suspend (List<Long>) -> List<T>,
    private val bySource: suspend (Long, Long) -> List<T>,
    private val byForward: suspend (Long, Long) -> List<T>,
    private val byLegacy: suspend (LegacyReply) -> List<T>,
    private val clientSequenceOf: (T) -> Long,
    private val timeOf: (T) -> Long,
    private val stored: suspend (ReplyReference) -> List<T>,
) {
    var loaded = 0; private set
    var fetched = 0; private set
    var missing = 0; private set

    private fun accepts(scope: Long?, reference: ReplyReference, record: T) =
        (reference.sender.isBlank() || senderOf(record) == reference.sender) &&
            (reference.sequence == null || sequenceOf(record) == reference.sequence) &&
            (scope != null || inConversation(record))

    private fun matchesLegacy(reference: ReplyReference, record: T) = reference.legacy?.let {
        clientSequenceOf(record) == it.clientSequence && timeOf(record) == it.time
    } == true

    /** Embedded records are attached to this quote; their original peer need not be this chat. */
    fun matchesAttached(reference: ReplyReference, record: T): Boolean =
        (reference.sender.isBlank() || senderOf(record) == reference.sender) &&
            (idOf(record) in reference.ids || reference.sequence?.let { sequenceOf(record) == it } == true ||
                matchesLegacy(reference,record))

    fun cached(scope: Long?, reference: ReplyReference): T? =
        index.resolve(scope, reference.ids) { accepts(scope, reference, it) }
            ?: reference.sequence?.let { seq -> index.find(scope) { sequenceOf(it) == seq && accepts(scope, reference, it) } }
            ?: reference.legacy?.let { index.find(scope) { matchesLegacy(reference, it) && accepts(scope, reference, it) } }

    suspend fun resolve(scope: Long?, reference: ReplyReference, replyMessageId: Long): T? {
        require(replyMessageId != 0L)
        currentCoroutineContext().ensureActive()
        cached(scope, reference)?.let { loaded++; return it }
        if (scope == null) {
            val saved = stored(reference).filter { accepts(scope, reference, it) &&
                (idOf(it) in reference.ids || reference.sequence?.let { seq -> sequenceOf(it) == seq } == true || matchesLegacy(reference, it)) }
            currentCoroutineContext().ensureActive()
            saved.singleOrNull()?.let {
                index.register(scope, listOf(it)); loaded++; return it
            }
        }
        // Choose once from the source contract. A failed route never falls through to another namespace.
        val records = when {
            scope != null -> byForward(scope, replyMessageId)
            reference.legacy != null && reference.sequence == null -> byLegacy(reference.legacy)
            reference.sequence != null -> bySource(replyMessageId, reference.sequence)
            reference.ids.isNotEmpty() -> byIds(reference.ids)
            else -> emptyList()
        }
        currentCoroutineContext().ensureActive()
        val matched = records.singleOrNull { candidate -> accepts(scope, reference, candidate) && when {
            scope != null -> true // V2 resolves this exact quoting child inside this root.
            reference.legacy != null && reference.sequence == null -> matchesLegacy(reference, candidate)
            reference.sequence != null -> sequenceOf(candidate) == reference.sequence
            else -> idOf(candidate) in reference.ids
        } }
        if (matched != null) {
            index.register(scope, listOf(matched)); fetched++; return matched
        }
        missing++
        return null
    }
}
