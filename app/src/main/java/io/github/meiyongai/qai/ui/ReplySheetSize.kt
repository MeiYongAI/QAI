package io.github.meiyongai.qai.ui

import kotlin.math.min
import kotlin.math.max
import kotlin.math.roundToInt

/** Maximum content size AFTER system bars, cutouts and the keyboard. */
internal data class ReplySheetSize(val width: Int, val height: Int) {
    companion object {
        fun fit(availableWidth: Int, availableHeight: Int, density: Float): ReplySheetSize {
            require(density > 0 && density.isFinite())
            val width = availableWidth.coerceAtLeast(0)
            val height = availableHeight.coerceAtLeast(0)
            // A short window (landscape, split screen, IME) needs all remaining space.
            val desiredHeight = min(height, max((300 * density).roundToInt(), (height * 0.60f).roundToInt()))
            return ReplySheetSize(min(width, (640 * density).roundToInt()),
                min(desiredHeight, (520 * density).roundToInt()))
        }
    }
}
