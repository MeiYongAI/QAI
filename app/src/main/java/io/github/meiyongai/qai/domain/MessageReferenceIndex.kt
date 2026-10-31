package io.github.meiyongai.qai.domain

/** QQ forward collections have their own message-id namespace. */
class MessageReferenceIndex<T>(private val idOf: (T) -> Long) {
    private val scopes = mutableMapOf<Long?, MutableMap<Long, T>>()
    fun register(scope: Long?, records: List<T>) {
        val index = scopes.getOrPut(scope) { mutableMapOf() }
        records.forEach { record ->
            val id = idOf(record)
            require(id != 0L) { "QQ 返回无效消息 ID" }
            index.putIfAbsent(id, record)
        }
    }
    fun resolve(scope: Long?, candidateIds: List<Long>, accepts: (T) -> Boolean = { true }): T? = candidateIds.asSequence()
        .filter { it != 0L }.mapNotNull { scopes[scope]?.get(it) }.firstOrNull(accepts)

    fun find(scope: Long?, accepts: (T) -> Boolean): T? = scopes[scope]?.values?.singleOrNull(accepts)
}
