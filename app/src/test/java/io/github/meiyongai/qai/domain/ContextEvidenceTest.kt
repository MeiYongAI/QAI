package io.github.meiyongai.qai.domain

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ContextEvidenceTest {
    private fun message(id: Long,text: String,parts: List<MessagePart> = emptyList())=
        ChatMessage(id,"用户",listOf(MessagePart.Text(text))+parts,1,false,"user-$id")
    private fun input(target: ChatMessage,history: List<ChatMessage> = emptyList())=
        Conversation(SessionKey("account",2,"group"),"群",target,history)
    private fun payload(evidence: ContextEvidence)=JSONObject(evidence.prompt(8).lineSequence().first { it.startsWith("{") })

    @Test fun allowedHandlesMapLargeIdsExactlyWithoutMakingTheModelCopyThem() {
        val target=message(9007199254740993L,"目标")
        val conversation=input(target,listOf(message(8000000000000000001L,"背景")))
        val evidence=ContextEvidence(conversation,ContextPlan.create(conversation,8))
        val json=payload(evidence)
        val allowed=json.getJSONObject("allowed_ids")
        assertEquals(listOf("m1"),allowed.getJSONArray("history_ids").let { array -> (0 until array.length()).map(array::getString) })
        assertEquals(setOf("m0","m1"),allowed.getJSONArray("source_ids").let { array -> (0 until array.length()).map(array::getString).toSet() })
        assertEquals(target.id,evidence.sources.getValue("m0"))
        assertEquals(8000000000000000001L,evidence.history.getValue("m1"))
        assertEquals("m0",json.getJSONObject("target").getString("source_id"))
        assertFalse(json.has("target_id"))
    }
    @Test fun quotedForwardAndImageExplicitlyBelongToContainingSource() {
        val nested=message(7,"原文",listOf(MessagePart.Image("image-file")))
        val card=message(8,"卡片",listOf(MessagePart.Forward(listOf(nested))))
        val target=message(10,"选E",listOf(MessagePart.Reply(8,card,"卡片摘要","quoted-author")))
        val conversation=input(target)
        val json=payload(ContextEvidence(conversation,ContextPlan.create(conversation,8)))
        val reply=json.getJSONObject("target").getJSONArray("parts").getJSONObject(1)
        val resolved=reply.getJSONObject("content")
        val child=resolved.getJSONArray("parts").getJSONObject(1).getJSONArray("children").getJSONObject(0)
        assertEquals("选E",json.getJSONObject("target").getJSONArray("parts").getJSONObject(0).getString("text"))
        assertEquals("quoted-author",reply.getString("quoted_user_id"))
        assertEquals("m0",resolved.getString("belongs_to_source"))
        assertEquals("m0",child.getString("belongs_to_source"))
        assertFalse(resolved.has("source_id")); assertFalse(child.has("source_id"))
        assertEquals("m0",json.getJSONArray("media").getJSONObject(0).getJSONArray("occurrences")
            .getJSONObject(0).getString("source_id"))
    }
    @Test fun previousStateCannotAdvertiseOldIdsAsCurrentEvidence() {
        val oldId=8999999999999999999L
        val old=JSONObject().put("target_id",oldId.toString()).put("focus","旧话题")
            .put("facts",JSONArray().put(JSONObject().put("kind","fact").put("text","旧信息")
                .put("source_ids",JSONArray(listOf(oldId.toString())))))
        val conversation=input(message(10,"目标")).copy(evidence=ConversationEvidence(previousState=old.toString()))
        val json=payload(ContextEvidence(conversation,ContextPlan.create(conversation,8)))
        val hint=json.getJSONObject("previous_hint")
        assertEquals("旧话题",hint.getString("focus"))
        assertEquals("旧信息",hint.getJSONArray("facts").getJSONObject(0).getString("text"))
        assertFalse(hint.has("target_id"))
        assertFalse(hint.getJSONArray("facts").getJSONObject(0).has("source_ids"))
        assertFalse(json.toString().contains(oldId.toString()))
    }
    @Test fun emptyPreviousStateNeedsNoHintOrParsing() {
        val conversation=input(message(10,"目标")).copy(evidence=ConversationEvidence(previousState=""))
        assertFalse(payload(ContextEvidence(conversation,ContextPlan.create(conversation,8))).has("previous_hint"))
    }
}
