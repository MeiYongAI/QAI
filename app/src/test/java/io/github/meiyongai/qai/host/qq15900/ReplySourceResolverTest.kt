package io.github.meiyongai.qai.host.qq15900

import io.github.meiyongai.qai.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

@OptIn(ExperimentalCoroutinesApi::class)
class ReplySourceResolverTest {
    private data class Record(val id: Long, val seq: Long = id, val forward: Boolean = false,
        val sender: String = "author", val peer: String = "chat")
    private data class Token(val reference: ReplyReference, val opaqueNativeData: Any = Any())
    private val chat = ContentLocation(2,"chat")
    private val quoted = ReplyReference(listOf(7),30,"author")

    private class Fixture {
        val index = MessageReferenceIndex<Record> { it.id }
        val nativeRoutes = mutableListOf<String>()
        val tokens = mutableListOf<Token>()
        var cardResult: suspend (ContentLocation, Token) -> Record = { _,_ -> Record(900,forward=true) }
        var sourceResult: suspend () -> List<Record> = { emptyList() }
        var forwardSourceResult: suspend () -> List<Record> = { emptyList() }
        val references = ReferenceResolver(index,Record::id,Record::seq,Record::sender,{ it.peer=="chat" },
            { nativeRoutes += "ids"; emptyList() },
            { _,_ -> nativeRoutes += "source"; sourceResult() },
            { _,_ -> nativeRoutes += "forward-source"; forwardSourceResult() },
            { nativeRoutes += "legacy"; emptyList() },{ 0L },{ 0L },{ emptyList() })
        val resolver = ReplySourceResolver(references,Record::forward) { location: ContentLocation, token: Token ->
            nativeRoutes += "quoted-forward"; tokens += token; cardResult(location,token)
        }
    }

    @Test fun chooseEQuoteResolvesNativeCardBeforeExpandingNestedContentIntoEvidence() = runTest {
        val f = Fixture()
        f.index.register(null,listOf(Record(7,30,forward=true)))
        val token = Token(quoted)
        val card = f.resolver.resolve(chat,100,0,quoted,token,true)!!
        assertEquals(listOf("quoted-forward"),f.nativeRoutes)
        assertSame(token,f.tokens.single()) // Full native ReplyElement survives until the dedicated call.
        assertEquals(900L,card.id) // The display ID must not be reused as the root.
        val address = chat.forward(card.id)
        assertEquals(900L,address.rootId); assertEquals(900L,address.parentId)
        val nested = address.location.forward(70)
        assertEquals(900L,nested.rootId); assertEquals(70L,nested.parentId)
        val image = nested.location.media(71).image(71,42)
        assertEquals(900L,image.address.msgId)
        val child = ChatMessage(71,"author",listOf(MessagePart.Text("E：共同讨论")),1,false)
        val nestedMessage = ChatMessage(70,"author",listOf(MessagePart.Forward(listOf(child))),1,false)
        val original = ChatMessage(card.id,"author",listOf(MessagePart.Forward(listOf(nestedMessage))),1,false)
        val target = ChatMessage(100,"answerer",listOf(MessagePart.Reply(card.id,original),MessagePart.Text("选E")),2,false)
        val conversation = Conversation(SessionKey("me",2,"chat"),"群聊",target,emptyList())
        val evidence = ContextEvidence(conversation,ContextPlan.create(conversation,8))
        val json = JSONObject(evidence.prompt(8).lineSequence().first { it.startsWith("{") })
        val reply = json.getJSONObject("target").getJSONArray("parts").getJSONObject(0)
        assertTrue(reply.getBoolean("resolved"))
        assertEquals("m0",reply.getJSONObject("content").getString("belongs_to_source"))
        assertTrue(reply.toString().contains("E：共同讨论"))
        assertTrue(MessageTree.text(target).contains("E：共同讨论"))
        assertTrue(MessageTree.text(target).contains("选E"))
        assertNull(f.index.resolve(null,listOf(900))) // Native card is not ordinary timeline history.
        assertEquals(7L,f.index.resolve(null,listOf(7))!!.id)
        assertSame(card,f.resolver.resolve(chat,100,0,quoted,token,true))
        assertEquals(1,f.tokens.size)
    }

    @Test fun ordinaryTextQuoteSkipsQuotedForwardOperation() = runTest {
        val f = Fixture()
        f.index.register(null,listOf(Record(7,30)))
        assertEquals(7L,f.resolver.resolve(chat,100,0,quoted,Token(quoted),true)!!.id)
        assertTrue(f.nativeRoutes.isEmpty())
    }

    @Test fun unloadedCardFirstResolvesSourceThenCanonicalForward() = runTest {
        val f = Fixture().apply { sourceResult = { listOf(Record(7,30,forward=true)) } }
        assertEquals(900L,f.resolver.resolve(chat,100,0,quoted,Token(quoted),true)!!.id)
        assertEquals(listOf("source","quoted-forward"),f.nativeRoutes)
    }

    @Test fun forwardInternalQuoteUsesV2AndRetainsOuterRootWithoutChatCardLookup() = runTest {
        val f = Fixture().apply { forwardSourceResult = { listOf(Record(7,30,true,peer="original")) } }
        val location = chat.copy(forwardRoot=500)
        val card = f.resolver.resolve(location,100,0,quoted,Token(quoted),true)!!
        assertEquals(listOf("forward-source"),f.nativeRoutes)
        assertEquals(500L,location.forward(card.id).rootId)
        assertEquals(7L,location.forward(card.id).parentId)
    }

    @Test fun shallowHistoryDoesNotResolveCardOrCachePreviewAsReadableSource() = runTest {
        val f = Fixture()
        f.index.register(null,listOf(Record(7,30,true)))
        assertEquals(7L,f.resolver.resolve(chat,100,0,quoted,Token(quoted),false)!!.id)
        assertTrue(f.nativeRoutes.isEmpty())
        assertEquals(900L,f.resolver.resolve(chat,100,0,quoted,Token(quoted),true)!!.id)
    }

    @Test fun twoQuoteEdgesAndDifferentRootsCannotReuseEachOthersResolution() = runTest {
        val f = Fixture()
        f.index.register(null,listOf(Record(7,30,true)))
        f.cardResult = { _,_ -> Record(900L + f.tokens.size,forward=true) }
        val a=f.resolver.resolve(chat,100,0,quoted,Token(quoted),true)!!
        val b=f.resolver.resolve(chat,200,0,quoted,Token(quoted),true)!!
        assertNotEquals(a.id,b.id)
        f.index.register(500,listOf(Record(7,30,true)))
        assertEquals(7L,f.resolver.resolve(chat.copy(forwardRoot=500),100,0,quoted,Token(quoted),true)!!.id)
        assertEquals(2,f.tokens.size)
    }

    @Test fun quotedForwardFailureDoesNotExposePreviewAsResolvedContent() = runTest {
        val f = Fixture()
        f.index.register(null,listOf(Record(7,30,true)))
        val failure = ContentQueryFailure(ContentQueryOperation.QUOTED_FORWARD,4,3)
        f.cardResult = { _,_ -> throw failure }
        assertSame(failure,runCatching { f.resolver.resolve(chat,100,0,quoted,Token(quoted),true) }.exceptionOrNull())
        assertEquals(listOf("quoted-forward"),f.nativeRoutes)
    }

    @Test fun cancelledNativeResolutionCannotPopulateEdgeCache() = runTest {
        val f = Fixture()
        f.index.register(null,listOf(Record(7,30,true)))
        val gate=CompletableDeferred<Unit>()
        f.cardResult={ _,_ -> withContext(NonCancellable) { gate.await() }; Record(900,forward=true) }
        val job=launch { f.resolver.resolve(chat,100,0,quoted,Token(quoted),true) }
        runCurrent(); job.cancel(); gate.complete(Unit); advanceUntilIdle()
        f.cardResult={ _,_ -> Record(901,forward=true) }
        assertEquals(901L,f.resolver.resolve(chat,100,0,quoted,Token(quoted),true)!!.id)
        assertEquals(2,f.tokens.size)
    }

    @Test fun attachedQuoteWithOriginalPeerNeverBecomesOtherQuotesHistory() = runTest {
        val f = Fixture()
        val attached = Record(7,30,peer="original-chat")
        assertSame(attached,f.resolver.resolve(chat,100,0,quoted,Token(quoted),true,listOf(attached)))
        assertTrue(f.nativeRoutes.isEmpty())
        assertNull(f.index.resolve(null,listOf(7)))
        assertNull(f.resolver.resolve(chat,200,0,quoted,Token(quoted),true))
        assertEquals(listOf("source"),f.nativeRoutes)
    }

    @Test fun twoAttachedCardsWithSameDisplayIdResolveUsingTheirOwnFullTokens() = runTest {
        val f = Fixture()
        val a=Token(quoted); val b=Token(quoted)
        f.cardResult = { _,token -> Record(if (token === a) 900 else 901,forward=true) }
        val preview = listOf(Record(7,30,true,peer="original-chat"))
        assertEquals(900L,f.resolver.resolve(chat,100,0,quoted,a,true,preview)!!.id)
        assertEquals(901L,f.resolver.resolve(chat,200,0,quoted,b,true,preview)!!.id)
        assertSame(a,f.tokens[0]); assertSame(b,f.tokens[1])
        assertNull(f.index.resolve(null,listOf(7)))
    }

    @Test fun attachedNeighborCannotStandInForRequestedSource() = runTest {
        val f=Fixture()
        assertNull(f.resolver.resolve(chat,100,0,quoted,Token(quoted),true,
            listOf(Record(8,31),Record(7,30,sender="other-author"))))
        assertEquals(listOf("source"),f.nativeRoutes)
    }
}
