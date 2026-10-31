package io.github.meiyongai.qai.domain

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TargetContextPlannerTest {
    private val options=ReplyOptions(Endpoint("https://example.test/v1","key","model"),"自然",0.7f,0,true,null,true,false,1000,5)
    private fun message(id: Long,text: String,parts: List<MessagePart> = emptyList())=
        ChatMessage(id,"用户",listOf(MessagePart.Text(text))+parts,id,false,"uid-"+id)
    private fun conversation(target: ChatMessage=message(10,"这是什么？"),history: List<ChatMessage> = emptyList())=
        Conversation(SessionKey("100",2,"group"),"群",target,history)
    private fun decision(history: List<String> = emptyList(),media: List<String> = emptyList(),facts: JSONArray=JSONArray())=
        JSONObject().put("focus","回答选中的提问").put("history_ids",JSONArray(history)).put("media_ids",JSONArray(media)).put("facts",facts).toString()

    @Test fun unrelatedBrokenImageIsInventoriedButNeverRead()=runBlocking {
        var requests=0
        var reads=0
        val input=conversation(history=listOf(message(1,"旧话题",listOf(MessagePart.Image("broken"))))).copy(
            imageResolver=ImageResolver { reads++; error("must not read unrelated media") })
        val planner=TargetContextPlanner(ContextGateway { request ->
            requests++; assertEquals(ChatOutput.CONTEXT,request.output); assertTrue(request.images.isEmpty())
            assertTrue(request.prompt.contains("\"image_content_provided\":false")); decision()
        })
        val plan=planner.prepare(input,options)
        input.resolveImages(plan.selected.map { it.source })
        assertEquals(1,requests); assertEquals(0,reads); assertTrue(plan.selected.isEmpty()); assertTrue(plan.conversation.history.isEmpty())
    }
    @Test fun explicitQuotedImageCannotBeDroppedByPlanner()=runBlocking {
        val original=message(1,"图片资料",listOf(MessagePart.Image("quote-image")))
        val input=conversation(message(10,"如何收费",listOf(MessagePart.Reply(1,original,includesImage=true))))
        val plan=TargetContextPlanner(ContextGateway { decision() }).prepare(input,options)
        assertEquals(listOf("quote-image"),plan.selected.map { it.source })
        assertEquals(input.target,plan.conversation.target)
    }
    @Test fun selectedOldImageKeepsSourceWhenIdsChangeAfterFiltering()=runBlocking {
        val input=conversation(history=listOf(message(1,"无关",listOf(MessagePart.Image("first"))),
            message(2,"所指的服务截图",listOf(MessagePart.Image("second")))))
        val plan=TargetContextPlanner(ContextGateway { decision(media=listOf("img2")) }).prepare(input,options)
        assertEquals(listOf(2L),plan.conversation.history.map { it.id })
        assertEquals(listOf("second"),plan.selected.map { it.source })
    }
    @Test fun onlyChosenHistoryIsExpandedAndNewQuotedMediaBecomesEvidence()=runBlocking {
        var expanded: Set<Long>?=null
        val history=message(2,"说明见所引图片",listOf(MessagePart.Reply(1,null,"[图片]",includesImage=true)))
        val input=conversation(history=listOf(history,message(3,"无关合并转发"))).copy(expandHistory={ ids ->
            expanded=ids
            listOf(history.copy(parts=listOf(MessagePart.Text(history.text),MessagePart.Reply(1,
                message(1,"服务原图",listOf(MessagePart.Image("original"))),includesImage=true))))
        })
        var requests=0
        val plan=TargetContextPlanner(ContextGateway { requests++; decision(history=listOf("m1"),media=if(requests==1) emptyList() else listOf("img1")) }).prepare(input,options)
        assertEquals(setOf(2L),expanded); assertEquals(listOf("original"),plan.selected.map { it.source })
        assertEquals(2,requests)
    }
    @Test fun hallucinatedIdsAndInvalidStructuresStopBeforeExpansion()=runBlocking {
        var expanded=false
        val input=conversation(history=listOf(message(1,"背景"))).copy(expandHistory={ expanded=true; emptyList() })
        val invalid=listOf(decision(history=listOf("m999")),decision(media=listOf("img99")),
            "{\"focus\":\"a\",\"focus\":\"b\",\"history_ids\":[],\"media_ids\":[],\"facts\":[]}",
            "{\"focus\":\"a\",\"history_ids\":[1],\"media_ids\":[],\"facts\":[]}",
            "{\"focus\":\"a\",\"history_ids\":[],\"media_ids\":[]}",decision()+" trailing")
        for(raw in invalid) assertTrue(runCatching { TargetContextPlanner(ContextGateway { raw }).prepare(input,options) }.isFailure)
        assertFalse(expanded)
    }
    @Test fun refinementFailureIsIdentifiedAndNeverSavesPartialState()=runBlocking {
        val original=message(2,"引用",listOf(MessagePart.Reply(1,null)))
        val input=conversation(history=listOf(original)).copy(expandHistory={
            listOf(original.copy(parts=listOf(MessagePart.Text(original.text),MessagePart.Reply(1,message(1,"新证据")))))
        })
        var requests=0; var saved=false
        val planner=TargetContextPlanner(ContextGateway {
            requests++
            if(requests==1) decision(history=listOf("m1")) else "{\"history_ids\":[2]}"
        }) { _,_ -> saved=true }
        val error=runCatching { planner.prepare(input,options) }.exceptionOrNull() as ContextDecisionFailure
        assertEquals(ContextDecisionStage.REFINEMENT,error.stage)
        assertEquals(ContextFailureReason.INVALID_TYPE,error.reason)
        assertEquals("$.history_ids[0]",error.fieldPath)
        assertEquals(2,requests); assertFalse(saved)
    }
    @Test fun refinementHandlesRemapToRemainingHistoryAndPersistCanonicalSources()=runBlocking {
        val selected=message(3,"引用",listOf(MessagePart.Reply(1,null)))
        val input=conversation(history=listOf(message(2,"不相关"),selected)).copy(expandHistory={ ids ->
            assertEquals(setOf(3L),ids)
            listOf(selected.copy(parts=listOf(MessagePart.Text(selected.text),MessagePart.Reply(1,message(1,"新证据")))))
        })
        var requests=0
        val planner=TargetContextPlanner(ContextGateway { request ->
            requests++
            if(requests==1) decision(history=listOf("m2")) else {
                val payload=JSONObject(request.prompt.lineSequence().first { it.startsWith("{") })
                assertEquals(2,payload.getJSONObject("allowed_ids").getJSONArray("source_ids").length())
                decision(history=listOf("m1"),facts=JSONArray().put(JSONObject().put("kind","fact")
                    .put("text","引用已核对").put("source_ids",JSONArray(listOf("m1")))))
            }
        })
        val plan=planner.prepare(input,options)
        assertEquals(2,requests); assertEquals(listOf(3L),plan.conversation.history.map { it.id })
        val sources=JSONObject(plan.conversation.evidence.understanding).getJSONArray("facts").getJSONObject(0).getJSONArray("source_ids")
        assertEquals("3",sources.getString(0))
    }
    @Test fun stateFactsRequireKnownSourcesAndRetainLargeMessageIds()=runBlocking {
        val id=9007199254740993L
        val fact=JSONObject().put("kind","fact").put("text","原作者说明了费用").put("source_ids",JSONArray(listOf("m1")))
        val input=conversation(history=listOf(message(id,"费用说明")))
        var saved=""
        val plan=TargetContextPlanner(ContextGateway { decision(listOf("m1"),facts=JSONArray().put(fact)) }) { _,state -> saved=state }.prepare(input,options)
        assertTrue(saved.contains(id.toString())); assertEquals(saved,plan.conversation.evidence.understanding)
        fact.put("source_ids",JSONArray(listOf("m999")))
        assertTrue(runCatching { TargetContextPlanner(ContextGateway { decision(facts=JSONArray().put(fact)) }).prepare(input,options) }.isFailure)
    }
    @Test fun unknownOrNestedFactSourceCannotMasqueradeAsTopLevelTimelineEvidence()=runBlocking {
        val original=message(1,"转发内部原文")
        val input=conversation(history=listOf(message(2,"转发",listOf(MessagePart.Forward(listOf(original))))))
        val fact=JSONObject().put("kind","fact").put("text","内容").put("source_ids",JSONArray(listOf("m2")))
        assertTrue(runCatching { TargetContextPlanner(ContextGateway { decision(facts=JSONArray().put(fact)) }).prepare(input,options) }.isFailure)
    }
    @Test fun requiredMediaOverBudgetIsExplicitAndDoesNotSilentlyDropEvidence()=runBlocking {
        val input=conversation(message(10,"比较图片",listOf(MessagePart.Image("one"),MessagePart.Image("two"))))
        val result=runCatching { TargetContextPlanner(ContextGateway { decision() }).prepare(input,options.copy(maxImages=1)) }
        assertTrue(result.exceptionOrNull()!!.message!!.contains("超过视觉预算"))
    }
    @Test fun cancellationNeverSavesPartialState()=runBlocking {
        var saved=false
        val planner=TargetContextPlanner(ContextGateway { throw CancellationException() }) { _,_ -> saved=true }
        val result=runCatching { planner.prepare(conversation(history=listOf(message(1,"背景"))),options) }
        assertTrue(result.exceptionOrNull() is CancellationException); assertFalse(saved)
    }
    @Test fun simpleTextWithoutBackgroundNeedsNoPlanningRequest()=runBlocking {
        val plan=TargetContextPlanner(ContextGateway { error("unnecessary request") }).prepare(conversation(),options)
        assertTrue(plan.selected.isEmpty()); assertEquals(10L,plan.conversation.target.id)
    }
    @Test fun mentionRecipientMustSurviveHistoryExpansionEvenIfDisplayTextIsUnchanged()=runBlocking {
        val original=message(2,"",listOf(MessagePart.Text("@同名",MessageMention(2,ChatIdentity("uid-B")))))
        val input=conversation(history=listOf(original)).copy(expandHistory={
            listOf(original.copy(parts=listOf(MessagePart.Text(""),MessagePart.Text("@同名",MessageMention(2,ChatIdentity("uid-me"))))))
        })
        val error=runCatching { TargetContextPlanner(ContextGateway { decision(history=listOf("m1")) }).prepare(input,options) }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("改变了背景消息的身份或正文"))
    }
    @Test fun newQuotedAuthorTriggersRefinementEvenWhenQuotedWordsHaveNotChanged()=runBlocking {
        val before=message(1,"我来找你").copy(senderId="")
        val original=message(2,"好的",listOf(MessagePart.Reply(1,before)))
        val expanded=original.copy(parts=listOf(MessagePart.Text("好的"),
            MessagePart.Reply(1,before.copy(senderId="uid-B"))))
        assertEquals(MessageTree.text(original),MessageTree.text(expanded))
        val input=conversation(history=listOf(original)).copy(expandHistory={ listOf(expanded) })
        var calls=0
        val planner=TargetContextPlanner(ContextGateway { request ->
            calls++
            if(calls==2) {
                val json=JSONObject(request.prompt.lineSequence().first { it.startsWith("{") })
                val author=json.getJSONArray("history").getJSONObject(0).getJSONObject("dialogue")
                    .getJSONArray("quoted_authors").getJSONObject(0)
                assertEquals("uid-B",author.getString("user_id"))
            }
            decision(history=listOf("m1"))
        })
        planner.prepare(input,options)
        assertEquals(2,calls)
    }
    @Test fun planningAndDraftingShareReplyOwnerAndThirdPartyAddressEvidence()=runBlocking {
        val target=message(10,"我明天找你",listOf(MessagePart.Text("@同名",MessageMention(2,ChatIdentity("uid-B")))))
        val input=conversation(target,listOf(message(1,"前文"))).copy(self=ChatIdentity("uid-me","100"))
        var observed: JSONObject?=null
        val plan=TargetContextPlanner(ContextGateway { request ->
            assertTrue(request.system.contains(DialoguePerspective.rules))
            assertTrue(request.system.contains(DialoguePerspective.factRules))
            val json=JSONObject(request.prompt.lineSequence().first { it.startsWith("{") })
            assertEquals("uid-me",json.getJSONObject("reply_perspective").getJSONObject("reply_as").getString("user_id"))
            observed=json.getJSONObject("target").getJSONObject("dialogue")
            decision()
        }).prepare(input,options)
        val finalPrompt=PromptComposer.compose(plan,emptyMap(),null,5,false).prompt
        assertTrue(finalPrompt.contains(observed.toString()))
        assertFalse(observed!!.getJSONArray("mentions").getJSONObject(0).getBoolean("is_self"))
        assertEquals(input.self,plan.conversation.self)
    }
    @Test fun selectedNestedMediaRetainsItsTopLevelHistoryOwner()=runBlocking {
        val original=message(1,"原图",listOf(MessagePart.Image("original-image")))
        val history=message(2,"历史引用",listOf(MessagePart.Reply(1,original)))
        val plan=TargetContextPlanner(ContextGateway { decision(media=listOf("img1")) }).prepare(conversation(history=listOf(history)),options)
        assertEquals(listOf(2L),plan.conversation.history.map { it.id })
        assertEquals(listOf("original-image"),plan.selected.map { it.source })
    }
    @Test fun expandedForwardDoesNotAutomaticallyDownloadAllDiscoveredImages()=runBlocking {
        val history=message(2,"聊天记录",listOf(MessagePart.Forward(emptyList())))
        val input=conversation(history=listOf(history)).copy(expandHistory={
            listOf(history.copy(parts=listOf(MessagePart.Text(history.text),MessagePart.Forward(listOf(
                message(3,"无关图片",listOf(MessagePart.Image("unrelated"))),
                message(4,"服务说明",listOf(MessagePart.Image("needed"))))))))
        })
        var requests=0
        val plan=TargetContextPlanner(ContextGateway { requests++; decision(listOf("m1"),if(requests==1) emptyList() else listOf("img2")) }).prepare(input,options)
        assertEquals(2,requests); assertEquals(listOf("needed"),plan.selected.map { it.source })
    }
    @Test fun controllerIgnoresExtraPlanningMembersAndReachesCandidatesWithoutRetryOrAutonomousSend()=runBlocking {
        val input=conversation(history=listOf(message(1,"无关图片",listOf(MessagePart.Image("must-not-read"))))).copy(
            imageResolver=ImageResolver { error("unrelated image read") })
        val stages=mutableListOf<String>()
        var sent=0
        val planner=TargetContextPlanner(ContextGateway {
            stages+="plan"
            JSONObject(decision()).put("analysis",JSONObject().put("media_ids",JSONArray(listOf("img1")))
                .put("note","private-extra")).toString()
        })
        val memory=object: MemoryRepository {
            override suspend fun read(key: SessionKey): MemorySnapshot?=null
            override suspend fun append(conversation: Conversation,prompt: String,reply: String) { error("no send requested") }
            override suspend fun compact(snapshot: MemorySnapshot,throughId: Long,summary: String)=false
        }
        val sender=object: MessageSender {
            override suspend fun send(text: String,quote: Boolean) { sent++ }
            override fun insert(text: String) { error("not requested") }
        }
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Unconfined)
        try {
            val controller=ReplyController(scope,{options},{ReplySession(input,sender)},ChatGateway { request ->
                stages+="candidates"; assertEquals(ChatOutput.CANDIDATES,request.output); assertTrue(request.images.isEmpty())
                assertFalse(request.prompt.contains("private-extra"))
                flowOf(ChatDelta.Candidates(listOf("自然回应","进一步询问")))
            },VisionGateway { _,_ -> emptyMap() },memory,{ _,_ -> },computation=Dispatchers.Unconfined,contextPlanner=planner)
            controller.start()
            val ready=withTimeout(2000) { controller.state.first { it.phase in setOf(ReplyPhase.READY,ReplyPhase.ERROR) } }
            assertEquals(ReplyPhase.READY,ready.phase); assertEquals(listOf("plan","candidates"),stages)
            assertEquals(2,ready.candidates.size); assertNull(ready.selectedIndex); assertEquals(0,sent)
        } finally { scope.cancel() }
    }
}
