package io.github.meiyongai.qai.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ReplySheetSpacingTest {
    @Test fun observedGestureNavigationDoesNotAddAnotherInnerGap() {
        // The device reserves 63 px for navigation; the old sheet added another 43 px.
        val navigation = 63
        val padding = ReplySheetSpacing.bottomPadding(32, navigation, imeVisible = false)
        assertEquals(0, padding)
        assertEquals(63, navigation + padding)
    }

    @Test fun hiddenGestureAndThreeButtonBarsUseOneMinimumSafeGap() {
        for (navigation in listOf(0, 20, 63, 126)) {
            val padding = ReplySheetSpacing.bottomPadding(32, navigation, imeVisible = false)
            assertEquals(maxOf(32, navigation), navigation + padding)
        }
    }

    @Test fun keyboardOpeningAndClosingRestoreTheirOwnSpacing() {
        val navigation = 63
        val keyboardHeight = 800
        val open = ReplySheetSpacing.bottomPadding(32, navigation, imeVisible = true)
        assertEquals(keyboardHeight + 32, maxOf(keyboardHeight, navigation) + open)
        val closed = ReplySheetSpacing.bottomPadding(32, navigation, imeVisible = false)
        assertEquals(navigation, navigation + closed)
    }
}
