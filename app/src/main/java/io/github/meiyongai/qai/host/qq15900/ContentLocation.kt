package io.github.meiyongai.qai.host.qq15900

/** Content namespace; a quoted image's occurrence address must never change this. */
internal data class ContentLocation(
    val chatType: Int,
    val peerUid: String,
    val guildId: String = "",
    val forwardRoot: Long? = null,
) {
    init { require(chatType > 0 && peerUid.isNotBlank() && forwardRoot != 0L) }

    fun forward(cardId: Long): ForwardAddress {
        require(cardId != 0L)
        return ForwardAddress(copy(forwardRoot = forwardRoot ?: cardId), cardId)
    }

    fun media(messageId: Long) = MediaLocation(
        MediaAddress(chatType, peerUid, forwardRoot ?: messageId, guildId),
        if (forwardRoot == null) MediaOrigin.MESSAGE else MediaOrigin.FORWARD,
    )

    companion object {
        /** Only the AIO snapshot boundary translates QQ's effective media/root parameters. */
        fun fromAio(media: MediaLocation) = with(media.address) {
            ContentLocation(chatType, peerUid, guildId, media.scope)
        }
    }
}

internal data class ForwardAddress(val location: ContentLocation, val parentId: Long) {
    val rootId: Long get() = checkNotNull(location.forwardRoot)
}
