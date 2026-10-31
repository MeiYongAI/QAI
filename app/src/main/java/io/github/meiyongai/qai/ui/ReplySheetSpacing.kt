package io.github.meiyongai.qai.ui

/** Host padding already reserves the navigation bar; sheet spacing must not reserve it twice. */
internal object ReplySheetSpacing {
    fun bottomPadding(minimumSpacing: Int, navigationInset: Int, imeVisible: Boolean): Int {
        require(minimumSpacing >= 0 && navigationInset >= 0)
        // A visible keyboard replaces the navigation area, so retain a small gap above its keys.
        return if (imeVisible) minimumSpacing else (minimumSpacing - navigationInset).coerceAtLeast(0)
    }
}
