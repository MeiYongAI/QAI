package io.github.meiyongai.qai.host.qq15900

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A quote edge retains the complete native token until its source is ready for content reads. */
internal class ReplySourceResolver<T, R>(
    private val references: ReferenceResolver<T>,
    private val isForward: (T) -> Boolean,
    private val resolveForward: suspend (ContentLocation, R) -> T,
) {
    private data class Edge(val location: ContentLocation, val ownerId: Long, val elementIndex: Int)
    private val sources = mutableMapOf<Edge, T>()

    suspend fun resolve(location: ContentLocation, ownerId: Long, elementIndex: Int,
        reference: ReplyReference, token: R, expand: Boolean, attached: List<T> = emptyList()): T? {
        currentCoroutineContext().ensureActive()
        val edge = Edge(location, ownerId, elementIndex)
        sources[edge]?.let { return it }
        val display = attached.firstOrNull { references.matchesAttached(reference,it) }
            ?: if (expand) references.resolve(location.forwardRoot, reference, ownerId)
                else references.cached(location.forwardRoot, reference)
        if (!expand || display == null) return display
        val source = if (location.forwardRoot == null && isForward(display)) {
            // QQ ReplyClickHandler resolves the full ReplyElement before opening a quoted forward.
            // The returned card can have a different ID; it is not an alias of the display record.
            resolveForward(location, token)
        } else display
        currentCoroutineContext().ensureActive()
        sources[edge] = source
        return source
    }
}
