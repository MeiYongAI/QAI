package io.github.meiyongai.qai.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MemoryCompressorTest {
    @Test fun compressionReceivesOriginalSpeakerAndRecipientInsteadOfTreatingThemAsOwner() = runTest {
        val key=SessionKey("100",2,"group")
        val target=ChatMessage(1,"A",listOf(MessagePart.Text("@B ",MessageMention(2,ChatIdentity("uid-B"))),
            MessagePart.Text("我明天请你吃饭")),1,false,"uid-A")
        val input=Conversation(key,"群",target,emptyList(),self=ChatIdentity("uid-me","100"))
        val prepared=PromptComposer.compose(ContextPlan.create(input,8),emptyMap(),null,5,false)
        val snapshot=MemorySnapshot(key.storageId,"v1","",listOf(
            MemoryTurn(1,prepared.memoryPrompt,"你们定好地方了吗",1),MemoryTurn(2,"后续","收到",2)))
        var request: ChatRequest?=null
        val memory=object: MemoryRepository {
            override suspend fun read(key: SessionKey)=snapshot
            override suspend fun append(conversation: Conversation,prompt: String,reply: String)=Unit
            override suspend fun compact(snapshot: MemorySnapshot,throughId: Long,summary: String)=true
        }
        val compressor=MemoryCompressor(memory,ChatGateway { value ->
            request=value
            flow { emit(ChatDelta.Text("A 邀请 B 吃饭，当前账号询问他们的安排。")) }
        })
        compressor.compress(key,ReplyOptions(Endpoint("https://example.test","key","model"),"",0.7f,0,true,null,true,true,1,1))
        assertTrue(request!!.system.contains(DialoguePerspective.rules))
        assertTrue(request!!.system.contains(DialoguePerspective.factRules))
        assertTrue(request!!.prompt.contains("uid-A")); assertTrue(request!!.prompt.contains("uid-B"))
        assertTrue(request!!.prompt.contains(prepared.memoryPrompt))
    }
    @Test fun compressionCommitsOriginalRevisionAndOnlyOldTurnBoundary() = runTest {
        val key = SessionKey("account", 1, "peer")
        val turns = (1L..3L).map { MemoryTurn(it, "question", "answer", it) }
        val captured = MemorySnapshot(key.storageId, "revision-before-request", "", turns)
        val finish = CompletableDeferred<Unit>()
        var committed: MemorySnapshot? = null
        var through: Long? = null
        val repository = object : MemoryRepository {
            override suspend fun read(key: SessionKey) = captured
            override suspend fun append(conversation: Conversation, prompt: String, reply: String) = Unit
            override suspend fun compact(snapshot: MemorySnapshot, throughId: Long, summary: String): Boolean {
                committed = snapshot
                through = throughId
                return false // A concurrently changed summary rejects this revision.
            }
        }
        val compressor = MemoryCompressor(repository, ChatGateway { flow { finish.await(); emit(ChatDelta.Text("summary")) } })
        val options = ReplyOptions(Endpoint("https://example.test", "key", "model"), "", 0.7f, 0, false, null, true, true, 1, 1)
        val work = launch { compressor.compress(key, options) }
        runCurrent()
        assertNull(committed)
        finish.complete(Unit)
        work.join()
        assertEquals(captured, committed)
        assertEquals(2L, through)
    }
}
