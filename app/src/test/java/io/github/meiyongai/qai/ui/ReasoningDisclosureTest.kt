package io.github.meiyongai.qai.ui

import org.junit.Assert.*
import org.junit.Test

class ReasoningDisclosureTest {
    @Test fun reasoningAutomaticallyOpensWhenThinkingStarts() {
        val state = ReasoningDisclosure()
        assertFalse(state.expanded)
        state.update(active = true)
        assertTrue(state.expanded)
        assertTrue(state.isVisible("正在分析目标消息"))
    }

    @Test fun manualCollapseIsPreservedAcrossFurtherReasoningChunks() {
        val state = ReasoningDisclosure()
        state.update(active = true)
        state.toggle()
        repeat(3) { state.update(active = true); assertFalse(state.expanded) }
        state.toggle()
        state.update(active = true)
        assertTrue(state.expanded)
    }

    @Test fun completionAutomaticallyCollapsesTheVisibleText() {
        val state = ReasoningDisclosure()
        state.update(active = true)
        state.update(active = false)
        assertFalse(state.expanded)
        assertTrue(state.isVisible("完整思考内容"))
    }

    @Test fun completedReasoningCanBeExpandedAndStaysExpandedOnOtherStateUpdates() {
        val state = ReasoningDisclosure()
        state.update(active = true)
        state.update(active = false)
        state.toggle()
        repeat(3) { state.update(active = false); assertTrue(state.expanded) }
        state.toggle()
        assertFalse(state.expanded)
    }

    @Test fun regenerationClearsThePreviousExpansionAndOpensTheNewThought() {
        val state = ReasoningDisclosure()
        state.update(active = true)
        state.reset()
        assertFalse(state.expanded)
        state.update(active = true)
        assertTrue(state.expanded)
        state.update(active = false)
        assertFalse(state.expanded)
    }

    @Test fun reasoningWithoutAnObservedActivePhaseRemainsCollapsed() {
        // StateFlow may conflate a fast thought and deliver only the completed snapshot.
        val state = ReasoningDisclosure()
        state.update(active = false)
        assertTrue(state.isVisible("完整思考"))
        assertFalse(state.expanded)
    }

    @Test fun emptyReasoningDoesNotDisplayASection() {
        val state = ReasoningDisclosure()
        state.update(active = true)
        assertFalse(state.isVisible(""))
        assertFalse(state.isVisible("  \n"))
    }
}
