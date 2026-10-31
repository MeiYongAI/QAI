package io.github.meiyongai.qai.ui

import org.junit.Assert.*
import org.junit.Test

class ReplySheetSizeTest {
    @Test fun portraitLeavesConversationVisibleAboveTheSheet() {
        val size = ReplySheetSize.fit(1080, 2100, 3f)
        assertEquals(1080, size.width)
        assertEquals(1260, size.height)
        assertTrue(size.height <= 2100 * 0.6f)
    }

    @Test fun keyboardAndLandscapeUseOnlyTheRemainingSpace() {
        for (height in listOf(240, 600, 840, 900)) {
            val size = ReplySheetSize.fit(1080, height, 3f)
            assertEquals(height, size.height)
            assertTrue(size.width <= 1080)
        }
    }

    @Test fun tabletAndDesktopDoNotStretchReadingWidthOrHeight() {
        val size = ReplySheetSize.fit(2560, 2400, 2f)
        assertEquals(1280, size.width)
        assertEquals(1040, size.height)
    }

    @Test fun animatedResizingIsMonotonicAndNeverExceedsAvailableSpace() {
        for (density in listOf(1f, 2.75f, 3f, 4f)) {
            var previous = 0
            for (height in 0..3200) {
                val size = ReplySheetSize.fit(1080, height, density)
                assertTrue(size.height in previous..height)
                assertTrue(size.height - previous <= 1)
                previous = size.height
            }
        }
    }

    @Test fun insetsDuringWindowTransitionsCannotProduceNegativeSizes() {
        assertEquals(ReplySheetSize(0, 0), ReplySheetSize.fit(-20, -40, 3f))
    }
}
