package io.github.meiyongai.qai.ui

/** Semantic colors resolved by the host adapter when opening the panel. */
data class ReplyPalette(
    val surface: Int,
    val card: Int,
    val text: Int,
    val secondaryText: Int,
    val hint: Int,
    val border: Int,
    val accent: Int,
    val selected: Int,
    val primaryButton: Int,
    val primaryDisabled: Int,
    val onPrimary: Int,
    val onPrimaryDisabled: Int,
    val onSecondary: Int,
    val onSecondaryDisabled: Int,
    val error: Int,
)
