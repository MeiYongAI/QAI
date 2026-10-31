package io.github.meiyongai.qai.data.network

import io.github.meiyongai.qai.data.settings.ApiKeyConfig
import io.github.meiyongai.qai.domain.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class OpenAiTransportTest {
    private val server = MockWebServer()
    private val transport = OpenAiTransport(encode = { error("No images expected") })
    @After fun close() { server.shutdown() }

    private fun request() = ChatRequest(Endpoint(server.url("/v1").toString(), "test", "model"), "system", "hello")
    private fun enqueue(body: String) {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body))
    }
    private val chunk = "data: {\"choices\":[{\"delta\":{\"content\":\"回复\"}}]}\n\n"
    private val finished = "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"

    @Test fun contextUnderstandingUsesItsOwnJsonContractBeforeCandidateGeneration() = runBlocking {
        val result="{\"focus\":\"回答问题\",\"history_ids\":[],\"media_ids\":[],\"facts\":[]}"
        server.enqueue(MockResponse().setHeader("Content-Type","application/json").setBody(JSONObject().put("choices",
            org.json.JSONArray().put(JSONObject().put("finish_reason","stop").put("message",JSONObject().put("content",result)))).toString()))
        val received=transport.understand(request().copy(output=ChatOutput.CONTEXT))
        assertEquals(result,received)
        val body=JSONObject(server.takeRequest().body.readUtf8())
        assertFalse(body.getBoolean("stream"))
        assertEquals("json_object",body.getJSONObject("response_format").getString("type"))
        assertEquals(1,server.requestCount)
    }
    @Test fun failedUnderstandingIsNotRetriedOrConvertedToCandidateText() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400))
        assertTrue(runCatching { transport.understand(request().copy(output=ChatOutput.CONTEXT)) }.isFailure)
        assertEquals(1,server.requestCount)
    }
    @Test fun incompleteContextResponseCannotBeUsedForPlanning() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type","application/json").setBody(
            "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"{}\"}}]}"))
        assertTrue(runCatching { transport.understand(request().copy(output=ChatOutput.CONTEXT)) }.isFailure)
    }

    @Test fun doneCompletesStreamAndUsesConfiguredPath() = runBlocking {
        enqueue(chunk + finished)
        val output = withTimeout(5000) { transport.stream(request()).toList() }
        assertEquals(listOf(ChatDelta.Text("回复")), output)
        assertEquals("/v1/chat/completions", server.takeRequest().path)
    }

    @Test fun truncatedConnectionFailsInsteadOfCompleting() = runBlocking {
        enqueue(chunk)
        val result = runCatching { withTimeout(5000) { transport.stream(request()).toList() } }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("未收到完成标记"))
    }

    @Test fun malformedEventFailsInsteadOfBeingDropped() = runBlocking {
        enqueue("data: invalid-json\n\ndata: [DONE]\n\n")
        val result = runCatching { withTimeout(5000) { transport.stream(request()).toList() } }
        assertTrue(result.isFailure)
    }

    @Test fun tokenLimitDoesNotBecomeSuccessfulReply() = runBlocking {
        enqueue(chunk + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}]}\n\ndata: [DONE]\n\n")
        val result = runCatching { withTimeout(5000) { transport.stream(request()).toList() } }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("length"))
    }

    @Test fun actualImagePayloadIsSentAlongsideText() = runBlocking {
        val encoded = "data:image/jpeg;base64,AQID"
        val imageTransport = OpenAiTransport(encode = { path ->
            assertEquals("picture.jpg", path)
            encoded
        })
        enqueue(chunk + finished)
        withTimeout(5000) { imageTransport.stream(request().copy(images = listOf(ImageAttachment("img7", "picture.jpg")))).toList() }
        val body = JSONObject(server.takeRequest().body.readUtf8())
        val content = body.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertEquals("媒体 img7", content.getJSONObject(1).getString("text"))
        assertEquals("image_url", content.getJSONObject(2).getString("type"))
        assertEquals(encoded, content.getJSONObject(2).getJSONObject("image_url").getString("url"))
    }

    @Test fun everyImageIsIncludedInTheModelPayload() = runBlocking {
        val paths = (1..8).map { "nested-$it.jpg" }
        val encoded = paths.associateWith { path -> "data:image/jpeg;base64,$path" }
        val imageTransport = OpenAiTransport(encode = { path -> encoded.getValue(path) })
        enqueue(chunk + finished)

        withTimeout(5000) { imageTransport.stream(request().copy(images = paths.mapIndexed { index, path -> ImageAttachment("img" + (8-index), path) })).toList() }

        val body = JSONObject(server.takeRequest().body.readUtf8())
        val content = body.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertEquals(paths.size * 2 + 1, content.length())
        paths.forEachIndexed { index, path ->
            assertEquals("媒体 img" + (8-index), content.getJSONObject(index * 2 + 1).getString("text"))
            assertEquals(encoded.getValue(path), content.getJSONObject(index * 2 + 2).getJSONObject("image_url").getString("url"))
        }
    }
    @Test fun completedNonStreamingReplyIsAccepted() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"choices":[{"message":{"content":"完整描述"},"finish_reason":"stop"}]}"""))
        assertEquals("完整描述", transport.complete(request()))
    }

    @Test fun truncatedVisionResponseCannotBeUsedAsCompleteDescription() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"choices":[{"message":{"content":"截断的描述"},"finish_reason":"length"}]}"""))
        val result = runCatching { transport.complete(request()) }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("length"))
    }

    @Test fun doneWithoutModelFinishIsNotACompletedCandidate() = runBlocking {
        enqueue(chunk + "data: [DONE]\n\n")
        val result = runCatching { withTimeout(5000) { transport.stream(request()).toList() } }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("未确认完整完成"))
    }

    @Test fun refusalCannotBecomeAnEmptyCandidate() = runBlocking {
        enqueue("data: {\"choices\":[{\"delta\":{\"refusal\":\"cannot comply\"}}]}\n\n" + finished)
        val result = runCatching { withTimeout(5000) { transport.stream(request()).toList() } }
        assertTrue(result.exceptionOrNull()!!.message!!.contains("拒绝"))
    }

    @Test fun providerMustNotMixMultipleChoicesIntoOneResponse() = runBlocking {
        enqueue("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"甲\"}},{\"index\":1,\"delta\":{\"content\":\"乙\"}}]}\n\n" + finished)
        val result = runCatching { withTimeout(5000) { transport.stream(request()).toList() } }
        assertTrue(result.exceptionOrNull()!!.message!!.contains("多个 choice"))
    }

    private fun jsonChunk(content: String): String = "data: " + JSONObject()
        .put("choices", org.json.JSONArray().put(JSONObject().put("index", 0)
            .put("delta", JSONObject().put("content", content)))).toString() + "\n\n"

    private fun reasoningChunk(content: String): String = "data: " + JSONObject()
        .put("choices", org.json.JSONArray().put(JSONObject().put("index", 0)
            .put("delta", JSONObject().put("reasoning_content", content)))).toString() + "\n\n"

    @Test fun reasoningEndsAtFirstNonemptyContentBeforeCandidateJsonIsPublished() = runBlocking {
        enqueue(reasoningChunk("分析") + jsonChunk("") + reasoningChunk("语境") +
            jsonChunk("{") + jsonChunk("\"candidates\":[\"回复\"]}") + finished)
        val output = withTimeout(5000) { transport.stream(request().copy(output = ChatOutput.CANDIDATES)).toList() }
        assertEquals(listOf(ChatDelta.Reasoning("分析"), ChatDelta.Reasoning("语境"),
            ChatDelta.ReasoningFinished, ChatDelta.Candidates(listOf("回复"))), output)
        assertEquals(1, server.requestCount)
    }

    @Test fun malformedCandidateJsonDoesNotEraseTheObservedReasoningBoundary() = runBlocking {
        enqueue(reasoningChunk("分析") + jsonChunk("{") + finished)
        val output = mutableListOf<ChatDelta>()
        val error = runCatching { withTimeout(5000) {
            transport.stream(request().copy(output = ChatOutput.CANDIDATES)).toList(output)
        } }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(listOf(ChatDelta.Reasoning("分析"), ChatDelta.ReasoningFinished), output)
        assertEquals(1, server.requestCount)
    }

    @Test fun oneHttpRequestUsesJsonModeAndReturnsAllCandidatesAfterFragmentedJson() = runBlocking {
        val replies = listOf("答复一\n下一行", "答复二\"引号\"", "答复三", "答复四", "答复五😀")
        val json = JSONObject().put("candidates", org.json.JSONArray(replies)).toString()
            .replace("😀", "\\uD83D\\uDE00")
        // Split JSON keys, strings and escapes while keeping each SSE event valid UTF-8.
        enqueue(json.map { jsonChunk(it.toString()) }.joinToString("") + finished)
        val result = withTimeout(5000) { transport.stream(request().copy(output = ChatOutput.CANDIDATES)).toList() }
        assertEquals(listOf(ChatDelta.Candidates(replies)), result)
        assertEquals(1, server.requestCount)
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("json_object", body.getJSONObject("response_format").getString("type"))
        assertEquals(1, body.getJSONObject("response_format").length())
        assertFalse(body.has("n"))
    }

    @Test fun ordinaryTextDoesNotRequestStructuredOutput() = runBlocking {
        enqueue(chunk + finished)
        withTimeout(5000) { transport.stream(request()).toList() }
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertFalse(body.has("response_format"))
        assertEquals(1, server.requestCount)
    }

    @Test fun rejectedJsonRequestIsReportedWithoutRetryOrDowngrade() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("unsupported response_format"))
        val result = runCatching { withTimeout(5000) {
            transport.stream(request().copy(output = ChatOutput.CANDIDATES)).toList()
        } }
        assertTrue(result.exceptionOrNull()!!.message!!.contains("JSON Output"))
        assertEquals(400, (result.exceptionOrNull() as StreamRequestFailure).httpStatus)
        assertEquals(1, server.requestCount)
    }

    @Test fun authenticationFailureIsDistinctFromSchemaRejection() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("private provider body"))
        val keys = ApiKeyConfig(listOf("first-test-key", "selected-test-key"), 1)
        val selectedRequest = request().let { it.copy(endpoint = it.endpoint.copy(apiKey = keys.activeKey), output = ChatOutput.CANDIDATES) }
        val result = runCatching { withTimeout(5000) {
            transport.stream(selectedRequest).toList()
        } }
        val failure = result.exceptionOrNull() as StreamRequestFailure
        assertEquals(401, failure.httpStatus)
        assertTrue(failure.message!!.contains("认证失败"))
        assertFalse(failure.message!!.contains("json_schema"))
        assertFalse(failure.message!!.contains("private"))
        assertEquals(1, server.requestCount)
        assertEquals("Bearer selected-test-key", server.takeRequest().getHeader("Authorization"))
    }

    @Test fun truncatedJsonCannotPublishPartialCandidates() = runBlocking {
        enqueue(jsonChunk("{\"candidates\":[\"一\",\"二\"]}") +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}]}\n\ndata: [DONE]\n\n")
        val output = mutableListOf<ChatDelta>()
        val result = runCatching { withTimeout(5000) {
            transport.stream(request().copy(output = ChatOutput.CANDIDATES)).toList(output)
        } }
        assertTrue(result.isFailure)
        assertTrue(output.isEmpty())
        assertEquals(1, server.requestCount)
    }

    @Test fun jsonOnlyAppearsAsCandidatesAfterCompletion() = runBlocking {
        val content = JSONObject().put("candidates", org.json.JSONArray().put("一").put("二")).toString()
        enqueue(jsonChunk(content) + finished)
        val output = withTimeout(5000) { transport.stream(request().copy(output = ChatOutput.CANDIDATES)).toList() }
        assertTrue(output.none { it is ChatDelta.Text })
        assertEquals(listOf("一", "二"), (output.single() as ChatDelta.Candidates).values)
    }

    @Test fun invalidStructuredOutputIsReportedWithoutPublishingOrRetry() = runBlocking {
        enqueue(jsonChunk("```json\n{\"candidates\":[\"一\",\"二\"]}\n```") + finished)
        val output = mutableListOf<ChatDelta>()
        val result = runCatching { withTimeout(5000) {
            transport.stream(request().copy(output = ChatOutput.CANDIDATES)).toList(output)
        } }
        assertTrue(result.exceptionOrNull()!!.message!!.contains("JSON"))
        assertTrue(output.isEmpty())
        assertEquals(1, server.requestCount)
    }

    @Test fun providerDecidesPositiveCandidateCountIncludingOne() = runBlocking {
        for (replies in listOf(listOf("唯一回复"), listOf("关心对方", "询问细节", "交流感受", "提议行动"))) {
            enqueue(jsonChunk(JSONObject().put("candidates", org.json.JSONArray(replies)).toString()) + finished)
            val output = withTimeout(5000) {
                transport.stream(request().copy(output = ChatOutput.CANDIDATES)).toList()
            }
            assertEquals(listOf(ChatDelta.Candidates(replies)), output)
            val body = JSONObject(server.takeRequest().body.readUtf8())
            assertEquals("json_object", body.getJSONObject("response_format").getString("type"))
            assertEquals(1, body.getJSONObject("response_format").length())
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun completedEmptyContentAndEmptyArrayNeverPublishCandidates() = runBlocking {
        for ((content, reason) in listOf("" to CandidateFailureReason.EMPTY_RESPONSE,
            "{\"candidates\":[]}" to CandidateFailureReason.NO_CANDIDATES)) {
            enqueue(jsonChunk(content) + finished)
            val output = mutableListOf<ChatDelta>()
            val error = runCatching { withTimeout(5000) {
                transport.stream(request().copy(output = ChatOutput.CANDIDATES)).toList(output)
            } }.exceptionOrNull()
            assertEquals(reason, (error as CandidateResponseFailure).reason)
            assertTrue(output.isEmpty())
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun fullCandidateRequestInsertsTheSelectedReplyWithOneHttpCall() = runBlocking {
        val replies = listOf("先歇会儿，别太勉强自己", "是事情太多，还是没休息好？", "想聊聊今天发生了什么吗？", "现在有空休息一下吗？")
        enqueue(jsonChunk(JSONObject().put("candidates", org.json.JSONArray(replies)).toString()) + finished)
        val options = ReplyOptions(request().endpoint, "自然、有分寸；不要替我承诺做任何事情", 0.7f, 0, true, null, false, false, 1000, 5)
        val conversation = Conversation(SessionKey("self", 1, "peer"), "对话",
            ChatMessage(1, "对方", listOf(MessagePart.Text("今天有点累")), 1, false, "peer"), emptyList())
        var inserted: String? = null
        val sender = object : MessageSender {
            override suspend fun send(text: String, quote: Boolean) { error("Generation must not send") }
            override fun insert(text: String) { inserted = text }
        }
        val memory = object : MemoryRepository {
            override suspend fun read(key: SessionKey): MemorySnapshot? = error("Memory disabled")
            override suspend fun append(conversation: Conversation, prompt: String, reply: String) { error("Must not save unsent text") }
            override suspend fun compact(snapshot: MemorySnapshot, throughId: Long, summary: String): Boolean = error("Memory disabled")
        }
        val controller = ReplyController(this, { options }, { ReplySession(conversation, sender) },
            transport, VisionGateway { _, _ -> error("No vision expected") }, memory, { _, _ -> },
            contextPlanner=TargetContextPlanner(transport))
        controller.start()
        val ready = withTimeout(5000) { controller.state.first { it.phase in setOf(ReplyPhase.READY, ReplyPhase.ERROR) } }
        assertEquals(ReplyPhase.READY, ready.phase)
        assertEquals(replies, ready.candidates)
        assertFalse(ready.canSubmit)
        controller.select(3)
        assertEquals(replies[3], controller.state.value.selectedReply)
        controller.insert()
        assertEquals(replies[3], inserted)
        assertEquals(ReplyPhase.INSERTED, controller.state.value.phase)
        assertEquals(1, server.requestCount)
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("json_object", body.getJSONObject("response_format").getString("type"))
        val system = body.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(system.contains("非空")); assertTrue(system.contains("实质区别"))
        assertTrue(system.contains("不要替我承诺做任何事情"))
        assertFalse(body.has("n")); assertFalse(body.toString().contains("json_schema"))
    }
}
