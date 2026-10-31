package io.github.meiyongai.qai.host.qq15900

/** QQ 15900 leaves sourcePath and thumbPath null until a local cache exists. */
internal class PictureCache(private val field: (Any, String) -> Any?) {
    fun path(picture: Any): String? {
        val source = field(picture, "sourcePath") as String?
        if (readableImage(source)) return source

        val thumbnails = field(picture, "thumbPath") as Map<*, *>? ?: return null
        return thumbnails.entries.sortedBy { it.key as Int }
            .asSequence().map { it.value as String? }.firstOrNull(::readableImage)
    }

}
