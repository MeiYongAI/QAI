package io.github.meiyongai.qai.host.qq15900

/** Native lookup address. In a forward this belongs to the outermost card, not the child record. */
internal data class MediaAddress(val chatType: Int, val peerUid: String, val msgId: Long, val guildId: String = "") {
    init {
        require(chatType > 0 && peerUid.isNotBlank() && msgId != 0L) { "QQ 图片消息地址无效" }
    }
}

internal enum class MediaOrigin { MESSAGE, REPLY, FORWARD }

internal data class MediaLocation(val address: MediaAddress, val origin: MediaOrigin) {
    val scope: Long? get() = address.msgId.takeIf { origin == MediaOrigin.FORWARD }

    /** Nested forwards and their quoted children keep the same native root address. */
    fun forwarded() = copy(origin = MediaOrigin.FORWARD)
    /** The quote edge owns the effective native address; canonical original identity stays separate. */
    fun quoted() = if(scope != null) this else copy(origin=MediaOrigin.REPLY)

    fun image(contentMessageId: Long, elementId: Long) = MediaSource(this, contentMessageId, elementId)
}

internal data class MediaSource(val location: MediaLocation, val contentMessageId: Long, val elementId: Long) {
    init {
        require(contentMessageId != 0L && elementId != 0L) { "QQ 图片内容标识无效" }
    }

    val address: MediaAddress get() = location.address
    // Request-local identity only. Never put this key, peer IDs or file paths into diagnostic logs.
    val key: String get() = with(address) {
        listOf("qq-media", chatType, peerUid, guildId, msgId, contentMessageId, elementId).joinToString("/")
    }
}
