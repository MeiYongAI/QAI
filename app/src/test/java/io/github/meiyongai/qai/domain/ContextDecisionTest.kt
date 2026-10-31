package io.github.meiyongai.qai.domain

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ContextDecisionTest {
    private fun message(id: Long,parts: List<MessagePart> = listOf(MessagePart.Text("正文")))=
        ChatMessage(id,"用户",parts,1,false,"private-uid")
    private val input=Conversation(SessionKey("account",2,"private-group"),"群",message(10),listOf(message(1,
        listOf(MessagePart.Text("背景"),MessagePart.Forward(listOf(message(2)))))))
    private fun valid()=JSONObject().put("focus","理解目标").put("history_ids",JSONArray()).put("media_ids",JSONArray()).put("facts",JSONArray())
    private fun fact(kind: String = "fact",sources: List<String> = listOf("m1"))=JSONObject()
        .put("kind",kind).put("text","private-model-text").put("source_ids",JSONArray(sources))
    private fun rejected(raw: String, reason: ContextFailureReason, path: String,
        stage: ContextDecisionStage = ContextDecisionStage.INITIAL): ContextDecisionFailure {
        val error=runCatching { ContextDecision.parse(raw,input,ContextPlan.create(input,8),stage) }.exceptionOrNull()
        assertTrue(error is ContextDecisionFailure)
        val failure=error as ContextDecisionFailure
        assertEquals(reason,failure.reason); assertEquals(path,failure.fieldPath); assertEquals(stage,failure.stage)
        assertNull(failure.cause)
        return failure
    }
    @Test fun diagnosticsDistinguishAllContractFailures() {
        data class Case(val raw: String,val reason: ContextFailureReason,val path: String)
        val missing=valid().also { it.remove("facts") }
        val cases=listOf(
            Case("{",ContextFailureReason.INVALID_JSON,"$"),
            Case(valid().put("history_ids",JSONArray().put(1)).toString(),ContextFailureReason.INVALID_TYPE,"$.history_ids[0]"),
            Case(missing.toString(),ContextFailureReason.MISSING_FIELD,"$.facts"),
            Case("{\"focus\":\"a\",\"focus\":\"b\",\"history_ids\":[],\"media_ids\":[],\"facts\":[]}",ContextFailureReason.DUPLICATE_FIELD,"$.focus"),
            Case(valid().put("history_ids",JSONArray(listOf("m1","m1"))).toString(),ContextFailureReason.DUPLICATE_ID,"$.history_ids[1]"),
            Case(valid().put("focus","  ").toString(),ContextFailureReason.EMPTY_VALUE,"$.focus"),
            Case(valid().put("facts",JSONArray().put(fact(kind="other"))).toString(),ContextFailureReason.INVALID_KIND,"$.facts[0].kind"),
            Case(valid().put("history_ids",JSONArray(listOf("private-id"))).toString(),ContextFailureReason.INVALID_MESSAGE_ID,"$.history_ids[0]"),
            Case(valid().put("history_ids",JSONArray(listOf("m0"))).toString(),ContextFailureReason.UNAVAILABLE_HISTORY_ID,"$.history_ids[0]"),
            Case(valid().put("facts",JSONArray().put(fact(sources=listOf("m2")))).toString(),ContextFailureReason.UNAVAILABLE_SOURCE_ID,"$.facts[0].source_ids[0]"),
            Case(valid().put("media_ids",JSONArray(listOf("img99"))).toString(),ContextFailureReason.UNAVAILABLE_MEDIA_ID,"$.media_ids[0]"),
        )
        assertEquals(ContextFailureReason.values().toSet(),cases.map { it.reason }.toSet())
        cases.forEach { rejected(it.raw,it.reason,it.path) }
    }
    @Test fun numericIdsRemainRejectedWithoutConvertingOrRoundingThem() {
        val error=rejected(valid().put("history_ids",JSONArray().put(9007199254740993L)).toString(),
            ContextFailureReason.INVALID_TYPE,"$.history_ids[0]")
        assertEquals("STRING",error.expectedType); assertEquals("NUMBER",error.actualType)
    }
    @Test fun largeDecimalStringIdsRemainExactAndFactsKeepTheirSources() {
        val id=9007199254740993L
        val conversation=input.copy(history=listOf(message(id)))
        val raw=valid().put("history_ids",JSONArray(listOf("m1")))
            .put("facts",JSONArray().put(fact(sources=listOf("m1")))).toString()
        val decision=ContextDecision.parse(raw,conversation,ContextPlan.create(conversation,8))
        assertEquals(setOf(id),decision.historyIds); assertEquals(setOf(id),decision.evidenceIds)
        assertTrue(decision.state.contains(id.toString()))
    }
    @Test fun emptyAndMissingFactSourcesAreNotDiscardedOrInvented() {
        rejected(valid().put("facts",JSONArray().put(fact(sources=emptyList()))).toString(),
            ContextFailureReason.EMPTY_VALUE,"$.facts[0].source_ids")
        val missing=fact().also { it.remove("source_ids") }
        rejected(valid().put("facts",JSONArray().put(missing)).toString(),
            ContextFailureReason.MISSING_FIELD,"$.facts[0].source_ids")
    }
    @Test fun rawMessageIdsAndAmbiguousHandlesAreNeverAcceptedAsEvidenceHandles() {
        for(value in listOf("1","9007199254740993","m01","m-1","m1 ","user-1")) {
            rejected(valid().put("history_ids",JSONArray(listOf(value))).toString(),
                ContextFailureReason.INVALID_MESSAGE_ID,"$.history_ids[0]")
        }
    }
    @Test fun extraMembersAreNotUsedAsDecisionsOrPersistedFacts() {
        val base=valid().put("history_ids",JSONArray(listOf("m1"))).put("facts",JSONArray().put(fact()))
        val expected=ContextDecision.parse(base.toString(),input,ContextPlan.create(input,8))
        // Deliberately conflict with the actual request: these members cannot change its authority.
        val extra=JSONObject().put("history_ids",JSONArray(listOf("m999"))).put("target_id","private-target")
            .put("source_ids",JSONArray(listOf("m999"))).put("private-secret","private-value")
        base.put("reply_perspective",extra).put("target_id","private-target").put("extra_array",JSONArray().put(extra))
            .put("extra_null",JSONObject.NULL).put("extra_boolean",true).put("extra_number",42)
        base.getJSONArray("facts").getJSONObject(0).put("dialogue",extra).put("explanation","private-explanation")
        for(stage in ContextDecisionStage.values()) {
            val actual=ContextDecision.parse(base.toString(),input,ContextPlan.create(input,8),stage)
            assertEquals(expected,actual)
            assertFalse(actual.state.contains("private-target")); assertFalse(actual.state.contains("private-value"))
            assertFalse(actual.state.contains("private-explanation"))
        }
    }
    @Test fun extraMembersCannotSupplyMissingFieldsOrAuthorizeUnknownIds() {
        val extra=JSONObject().put("focus","private-focus").put("history_ids",JSONArray(listOf("m999")))
            .put("source_ids",JSONArray(listOf("m999")))
        val missing=valid().put("analysis",extra).also { it.remove("focus") }
        rejected(missing.toString(),ContextFailureReason.MISSING_FIELD,"$.focus")
        rejected(valid().put("allowed_ids",extra).put("history_ids",JSONArray(listOf("m999"))).toString(),
            ContextFailureReason.UNAVAILABLE_HISTORY_ID,"$.history_ids[0]")
        val missingSource=fact().put("analysis",extra).also { it.remove("source_ids") }
        rejected(valid().put("facts",JSONArray().put(missingSource)).toString(),
            ContextFailureReason.MISSING_FIELD,"$.facts[0].source_ids")
        val invalidSource=fact(sources=listOf("m999")).put("allowed_ids",extra)
        rejected(valid().put("facts",JSONArray().put(invalidSource)).toString(),
            ContextFailureReason.UNAVAILABLE_SOURCE_ID,"$.facts[0].source_ids[0]")
    }
    @Test fun malformedExtraValuesAndTrailingContentRemainInvalidJson() {
        for(value in listOf("[1,]","{\"nested\":}","NaN","{\"nested\":1")) {
            rejected(valid().toString().dropLast(1)+",\"private-key\":"+value+"}",
                ContextFailureReason.INVALID_JSON,"$.unknown")
        }
        val raw=valid().put("private-key",JSONArray().put(JSONObject().put("nested",true))).toString()
        rejected(raw+" {}",ContextFailureReason.INVALID_JSON,"$")
    }
    @Test fun unknownProviderKeysAndValuesNeverBecomeDiagnostics() {
        val raw=valid().toString().dropLast(1)+",\"private-secret-key\":1,\"private-secret-key\":\"private-model-text\"}"
        val error=rejected(raw,ContextFailureReason.DUPLICATE_FIELD,"$.unknown",ContextDecisionStage.REFINEMENT)
        assertFalse(error.diagnostic.contains("private")); assertFalse(error.message!!.contains("private"))
        assertTrue(error.diagnostic.contains("stage=REFINEMENT"))
        val nested=valid().put("facts",JSONArray().put(fact())).toString()
            .replace("\"kind\":\"fact\"","\"kind\":\"fact\",\"private-secret-key\":1,\"private-secret-key\":2")
        val nestedError=rejected(nested,ContextFailureReason.DUPLICATE_FIELD,"$.facts[0].unknown")
        assertFalse(nestedError.diagnostic.contains("private")); assertFalse(nestedError.message!!.contains("private"))
    }
}
