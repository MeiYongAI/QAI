package io.github.meiyongai.qai.host.qq15900

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PictureCacheTest {
    @get:Rule val files = TemporaryFolder()
    // Java DTO semantics: both fields may be null even though their declared types exist.
    class Picture(
        @JvmField var sourcePath: String? = null,
        @JvmField var thumbPath: Map<Int, String?>? = null
    )
    private val cache = PictureCache { obj, name -> obj.javaClass.getField(name).get(obj) }
    private fun cached(name: String) = files.newFile(name).apply { writeBytes(byteArrayOf(1)) }.absolutePath

    @Test fun nullSourceAndNullThumbnailsMeanUncached() {
        assertNull(cache.path(Picture()))
    }

    @Test fun nullSourceCanUseExistingThumbnail() {
        val thumbnail = cached("thumbnail.jpg")
        assertEquals(thumbnail, cache.path(Picture(thumbPath = mapOf(1 to thumbnail))))
    }

    @Test fun originalIsPreferredOverThumbnail() {
        val original = cached("original.jpg")
        assertEquals(original, cache.path(Picture(original, mapOf(1 to cached("thumbnail.jpg")))))
    }

    @Test fun nullEmptyMissingAndZeroLengthPathsAreNotImages() {
        val empty = files.newFile("empty.jpg").absolutePath
        assertNull(cache.path(Picture("", mapOf(1 to null, 2 to "", 3 to "missing.jpg", 4 to empty))))
    }

    @Test fun staleOriginalStillAllowsCachedThumbnail() {
        val thumbnail = cached("thumbnail.jpg")
        assertEquals(thumbnail, cache.path(Picture("missing.jpg", mapOf(1 to thumbnail))))
    }

    @Test(expected = NoSuchFieldException::class)
    fun missingFieldIsStillAContractError() {
        cache.path(Any())
    }

    @Test(expected = ClassCastException::class)
    fun wrongFieldTypeIsStillAContractError() {
        PictureCache { _, _ -> 42 }.path(Picture())
    }
}
