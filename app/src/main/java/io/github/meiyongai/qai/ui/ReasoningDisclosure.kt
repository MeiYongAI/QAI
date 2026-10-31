package io.github.meiyongai.qai.ui

/** Thinking opens the text automatically; completing a thought collapses it once. */
internal class ReasoningDisclosure {
    var expanded: Boolean = false
        private set

    private var thinking = false

    fun update(active: Boolean) {
        if (thinking == active) return
        thinking = active
        expanded = active
    }

    fun toggle() { expanded = !expanded }
    fun reset() { thinking = false; expanded = false }
    fun isVisible(text: String): Boolean = text.isNotBlank()
}
