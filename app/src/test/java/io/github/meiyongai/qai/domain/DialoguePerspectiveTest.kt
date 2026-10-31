package io.github.meiyongai.qai.domain

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DialoguePerspectiveTest {
    private val self=ChatIdentity("uid-me","100")
    private val options=ReplyOptions(Endpoint("https://example.test","key","model"),"自然",0.7f,0,true,null,false,false,1000,5)
    private fun message(id: Long,uid: String,parts: List<MessagePart>,isSelf: Boolean=false)=
        ChatMessage(id,"同名",parts,id,isSelf,uid)
    private fun conversation(target: ChatMessage,history: List<ChatMessage> = emptyList())=
        Conversation(SessionKey("100",2,"group"),"群",target,history,self=self)
    private fun payload(input: Conversation)=JSONObject(
        ContextEvidence(input,ContextPlan.create(input,8)).prompt(8).lineSequence().first { it.startsWith("{") })
    private fun relation(message: ChatMessage)=DialoguePerspective.message(message,self)

    @Test fun selectedAtoBMessageKeepsAFirstPersonBRecipientAndSeparateReplyOwner() {
        val target=message(3,"uid-A",listOf(MessagePart.Text("@同名 ",MessageMention(2,ChatIdentity("uid-B","200"))),
            MessagePart.Text("我明天请你吃饭")))
        val input=conversation(target)
        val json=payload(input)
        val owner=json.getJSONObject("reply_perspective")
        assertEquals("uid-me",owner.getJSONObject("reply_as").getString("user_id"))
        assertFalse(owner.getBoolean("selection_proves_addressed_to_self"))
        val dialogue=json.getJSONObject("target").getJSONObject("dialogue")
        assertEquals("uid-A",dialogue.getJSONObject("first_person_speaker").getString("user_id"))
        val mention=dialogue.getJSONArray("mentions").getJSONObject(0)
        assertEquals("uid-B",mention.getString("user_id")); assertFalse(mention.getBoolean("is_self"))
        val textPart=json.getJSONObject("target").getJSONArray("parts").getJSONObject(0)
        assertEquals("uid-B",textPart.getJSONObject("mention").getString("user_id"))
        val prepared=PromptComposer.compose(ContextPlan.create(input,8),emptyMap(),null,5,false)
        val savedRelations=JSONObject(prepared.memoryPrompt.lineSequence().first { it.startsWith("交谈关系") }.substringAfter('：'))
        assertEquals(dialogue.toString(),savedRelations.toString())
        assertTrue(prepared.prompt.contains("uid-me")); assertTrue(prepared.prompt.contains("uid-B"))
        assertEquals("@同名 我明天请你吃饭",target.text)
    }

    @Test fun noAddressInGroupStaysUnknownEvenWhenUserManuallyChoosesIt() {
        val target=message(3,"uid-A",listOf(MessagePart.Text("你什么时候过来")))
        assertEquals("not_explicit",relation(target).getString("addressee_status"))
        assertEquals(0,relation(target).getJSONArray("mentions").length())
        assertEquals(0,relation(target).getJSONArray("quoted_authors").length())
        assertFalse(payload(conversation(target)).getJSONObject("reply_perspective")
            .getBoolean("selection_proves_addressed_to_self"))
    }

    @Test fun quotedSpeakerDoesNotReplaceTargetSpeakerOrTurnQuoteIntoSelfAddress() {
        val original=message(1,"uid-B",listOf(MessagePart.Text("我明天有空")))
        val target=message(2,"uid-A",listOf(MessagePart.Reply(1,original,senderId="uid-B"),
            MessagePart.Text("那我明天找你")))
        val data=payload(conversation(target)).getJSONObject("target")
        val top=data.getJSONObject("dialogue")
        assertEquals("uid-A",top.getJSONObject("first_person_speaker").getString("user_id"))
        assertFalse(top.getJSONArray("quoted_authors").getJSONObject(0).getBoolean("is_self"))
        val nested=data.getJSONArray("parts").getJSONObject(0).getJSONObject("content").getJSONObject("dialogue")
        assertEquals("uid-B",nested.getJSONObject("first_person_speaker").getString("user_id"))
        assertEquals("not_explicit",nested.getString("addressee_status"))
    }

    @Test fun quoteAndForwardMentionsOfSelfCannotLeakToOuterMessage() {
        val inner=message(1,"uid-B",listOf(MessagePart.Text("@同名",MessageMention(2,self))))
        for(part in listOf(MessagePart.Reply(1,inner,senderId="uid-B"),MessagePart.Forward(listOf(inner)))) {
            val outer=message(2,"uid-A",listOf(part,MessagePart.Text("看这段")))
            assertEquals(0,relation(outer).getJSONArray("mentions").length())
            assertTrue(relation(inner).getJSONArray("mentions").getJSONObject(0).getBoolean("is_self"))
        }
    }

    @Test fun directSelfMentionEveryoneAndUnknownIdentityHaveDifferentEvidence() {
        assertTrue(DialoguePerspective.mention(MessageMention(2,self),self).getBoolean("is_self"))
        val everyone=DialoguePerspective.mention(MessageMention(1),self)
        assertEquals("everyone",everyone.getString("kind")); assertTrue(everyone.isNull("is_self"))
        val unknown=DialoguePerspective.mention(MessageMention(2),self)
        assertEquals("user",unknown.getString("kind")); assertTrue(unknown.isNull("is_self"))
        assertTrue(DialoguePerspective.mention(MessageMention(7),self).isNull("is_self"))
    }

    @Test fun identityUsesMatchingNamespacesAndDoesNotLetUinOverrideConflictingUid() {
        assertTrue(self.matches(ChatIdentity("uid-me")))
        assertTrue(self.matches(ChatIdentity(uin="100")))
        assertFalse(self.matches(ChatIdentity("100")))
        assertFalse(self.matches(ChatIdentity("uid-B","100")))
        assertFalse(self.matches(ChatIdentity()))
    }

    @Test fun unresolvedQuotedAuthorIsRetainedWithoutInventingItsSelfStatus() {
        val known=message(2,"uid-A",listOf(MessagePart.Reply(1,null,senderId="uid-B")))
        assertEquals("uid-B",relation(known).getJSONArray("quoted_authors").getJSONObject(0).getString("user_id"))
        val unknown=message(3,"uid-A",listOf(MessagePart.Reply(null,null)))
        assertTrue(relation(unknown).getJSONArray("quoted_authors").getJSONObject(0).isNull("is_self"))
    }

    @Test fun selfSelectedMessageRetainsSupplementRoleAndCandidateRequirement() {
        val own=message(3,"uid-me",listOf(MessagePart.Text("我补充一点")),true)
        assertTrue(payload(conversation(own)).getJSONObject("reply_perspective").getBoolean("target_is_self_message"))
        val system=PromptComposer.system(options)
        assertTrue(system.contains(DialoguePerspective.rules))
        assertTrue(system.contains("起草后续补充"))
        assertTrue(system.contains("非空的 candidates"))
    }
}
