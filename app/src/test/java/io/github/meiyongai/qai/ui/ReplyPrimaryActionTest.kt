package io.github.meiyongai.qai.ui

import io.github.meiyongai.qai.domain.ReplyPhase
import io.github.meiyongai.qai.domain.ReplyState
import org.junit.Assert.*
import org.junit.Test

class ReplyPrimaryActionTest {
    @Test fun completedCandidatesNeedAnExplicitSelectionBeforeSend() {
        val state = ReplyState(phase = ReplyPhase.READY, multiple = true, candidates = listOf("候选一", "候选二"))
        assertEquals(ReplyPrimaryAction.SELECT, state.primaryAction())
        assertFalse(state.primaryAction().enabled)
        assertEquals(ReplyPrimaryAction.SEND, state.copy(selectedIndex = 1).primaryAction())
    }

    @Test fun pendingAndUnconfirmedSendingCannotTriggerASecondSubmission() {
        val selected = ReplyState(phase = ReplyPhase.READY, candidates = listOf("原文"), selectedIndex = 0)
        val pending = selected.copy(phase = ReplyPhase.SENDING).primaryAction()
        assertEquals(ReplyPrimaryAction.SENDING, pending)
        assertFalse(pending.enabled)
        for (phase in listOf(ReplyPhase.SENT, ReplyPhase.INSERTED, ReplyPhase.SEND_UNCONFIRMED)) {
            val completed = selected.copy(phase = phase).primaryAction()
            assertEquals(ReplyPrimaryAction.NONE, completed)
            assertFalse(completed.enabled)
        }
    }

    @Test fun cancellationAndFailureExposeStopOrRegenerationInsteadOfSending() {
        for (phase in listOf(ReplyPhase.PREPARING, ReplyPhase.GENERATING)) {
            assertEquals(ReplyPrimaryAction.STOP, ReplyState(phase = phase).primaryAction())
        }
        for (phase in listOf(ReplyPhase.STOPPED, ReplyPhase.ERROR)) {
            assertEquals(ReplyPrimaryAction.RETRY, ReplyState(phase = phase).primaryAction())
        }
        assertFalse(ReplyState().primaryAction().enabled)
    }
}
