package io.github.meiyongai.qai.core

import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.InvocationTargetException
import io.github.meiyongai.qai.data.network.StreamRequestFailure
import io.github.meiyongai.qai.domain.CandidateFailureReason
import io.github.meiyongai.qai.domain.CandidateResponseFailure
import io.github.meiyongai.qai.domain.ContextDecision
import io.github.meiyongai.qai.domain.ContextDecisionStage
import io.github.meiyongai.qai.domain.ContextPlan
import io.github.meiyongai.qai.domain.Conversation
import io.github.meiyongai.qai.domain.ChatMessage
import io.github.meiyongai.qai.domain.MessagePart
import io.github.meiyongai.qai.domain.SessionKey
import io.github.meiyongai.qai.host.qq15900.ContentQueryFailure
import io.github.meiyongai.qai.host.qq15900.ContentQueryOperation
import io.github.meiyongai.qai.host.qq15900.ContentQueryTimeout

class FailureLogTest {
    @Test fun contextDiagnosticsKeepReasonStageAndSafePathWithoutRawResponse() {
        val target=ChatMessage(1,"private-sender",listOf(MessagePart.Text("private-chat")),1,false,"private-uid")
        val input=Conversation(SessionKey("account",2,"private-group"),"private-title",target,emptyList())
        val error=runCatching { ContextDecision.parse("{\"private-secret-key\":1,\"private-secret-key\":\"private-provider-text\"}",input,
            ContextPlan.create(input,8),ContextDecisionStage.REFINEMENT) }.exceptionOrNull()!!
        val log=failureDetails(error)
        assertTrue(log.contains("contextFailure=DUPLICATE_FIELD stage=REFINEMENT path=$.unknown"))
        assertFalse(log.contains("private"))
    }
    @Test fun nativeContentErrorsRetainOperationAndNumericResult() {
        val log=failureDetails(ContentQueryFailure(ContentQueryOperation.FORWARD,12345))
        assertTrue(log.contains("contentQuery=FORWARD resultCode=12345"))
    }

    @Test fun nativeLookupFailuresAndTimeoutsKeepRouteAndRequestIdentity() {
        for (operation in ContentQueryOperation.values()) {
            val rejected = failureDetails(ContentQueryFailure(operation,4,12))
            assertTrue(rejected.contains("contentQuery=" + operation.name + " resultCode=4 request=12"))
            val timedOut = failureDetails(ContentQueryTimeout(operation,13))
            assertTrue(timedOut.contains("contentQuery=" + operation.name + " timeout=true request=13"))
        }
    }
    @Test fun candidateDiagnosticsRetainPreciseReasonWithoutModelContent() {
        for (reason in CandidateFailureReason.values()) {
            assertTrue(failureDetails(CandidateResponseFailure(reason)).contains("candidateFailure=" + reason.name))
        }
    }
    @Test fun httpMetadataSurvivesWithoutProviderOrUserContent() {
        val error = StreamRequestFailure(400, true, IllegalStateException("private body secret-key"))
        val text = failureDetails(error)
        assertTrue(text.contains("httpStatus=400 output=CANDIDATES"))
        assertFalse(text.contains("private"))
        assertFalse(text.contains("secret-key"))
    }

    @Test fun logsRetainCauseTypesAndCallSitesWithoutExceptionMessages() {
        val cause = IllegalStateException("private-peer /sdcard/private-picture.jpg secret-key")
        val error = InvocationTargetException(cause, "private request body")
        val text = failureDetails(error)
        assertTrue(text.contains("InvocationTargetException"))
        assertTrue(text.contains("IllegalStateException"))
        assertTrue(text.contains("FailureLogTest"))
        assertFalse(text.contains("private"))
        assertFalse(text.contains("secret-key"))
    }
}
