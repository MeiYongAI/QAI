package io.github.meiyongai.qai.data.network

import io.github.meiyongai.qai.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class ApiKeyRotationTest {
    private val server = MockWebServer()
    private val transport = OpenAiTransport(encode = { error("No images expected") })
    private fun endpoint() = Endpoint(server.url("/v1").toString(), "first-test-key", "model", listOf("second-test-key"))
    private fun request() = ChatRequest(endpoint(), "system", "hello")
    private fun nextRequest() = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
    @After fun close() { server.shutdown() }

    private fun enqueueReply(value: String) {
        val choice = JSONObject().put("delta", JSONObject().put("content", value)).put("finish_reason", "stop")
        val event = JSONObject().put("choices", JSONArray().put(choice)).toString()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody("data: " + event + "\n\ndata: [DONE]\n\n"))
    }

    @Test fun streamRotatesCredentialRejectionsAndReusesTheSameStructuredImageRequest() = runBlocking {
        var encodings = 0
        val imageTransport = OpenAiTransport(encode = { encodings++; "data:image/jpeg;base64,dummy" })
        for ((index, status) in listOf(401, 402, 403, 429).withIndex()) {
            server.enqueue(MockResponse().setResponseCode(status))
            enqueueReply("""{"candidates":["答复一","答复二"]}""")
            val req = request().copy(output = ChatOutput.CANDIDATES, images = listOf(ImageAttachment("image-1", "dummy-image")))
            val output = withTimeout(5000) { imageTransport.stream(req).toList() }
            assertEquals(listOf(ChatDelta.Candidates(listOf("答复一", "答复二"))), output)
            assertEquals((index + 1) * 2, server.requestCount)
            val first = nextRequest()
            val second = nextRequest()
            assertEquals("Bearer first-test-key", first.getHeader("Authorization"))
            assertEquals("Bearer second-test-key", second.getHeader("Authorization"))
            val body = first.body.readUtf8()
            assertEquals(body, second.body.readUtf8())
            assertEquals("json_object", JSONObject(body).getJSONObject("response_format").getString("type"))
            assertEquals(index + 1, encodings)
        }
    }

    @Test fun exhaustionTriesEveryKeyOnceAndReportsAttemptCountWithoutCredentials() = runBlocking {
        for (status in listOf(401, 402, 429)) server.enqueue(MockResponse().setResponseCode(status))
        val req = request().copy(endpoint = endpoint().copy(fallbackKeys = listOf("second-test-key", "third-test-key")))
        val result = runCatching { withTimeout(5000) { transport.stream(req).toList() } }
        val failure = result.exceptionOrNull() as StreamRequestFailure
        assertEquals(3, server.requestCount)
        assertEquals(3, failure.attemptedKeys)
        assertEquals(429, failure.httpStatus)
        assertTrue(failure.message!!.contains("已尝试 3 条密钥"))
        for (key in listOf("first-test-key", "second-test-key", "third-test-key")) {
            assertEquals("Bearer " + key, nextRequest().getHeader("Authorization"))
            assertFalse(failure.message!!.contains(key))
            assertFalse(req.endpoint.toString().contains(key))
        }
    }

    @Test fun ordinaryHttpFailuresDoNotRotateKeys() = runBlocking {
        for ((index, status) in listOf(400, 404, 422, 500).withIndex()) {
            server.enqueue(MockResponse().setResponseCode(status))
            val result = runCatching { withTimeout(5000) { transport.stream(request()).toList() } }
            assertEquals(status, (result.exceptionOrNull() as StreamRequestFailure).httpStatus)
            assertEquals(index + 1, server.requestCount)
            assertEquals("Bearer first-test-key", nextRequest().getHeader("Authorization"))
        }
    }

    @Test fun invalidCandidatesDoNotTriggerASecondGeneration() = runBlocking {
        enqueueReply("""{"candidates":[]}""")
        val result = runCatching { withTimeout(5000) { transport.stream(request().copy(output = ChatOutput.CANDIDATES)).toList() } }
        assertTrue(result.exceptionOrNull() is CandidateResponseFailure)
        assertEquals(1, server.requestCount)
    }

    @Test fun interruptionAfterReasoningOrTextDoesNotRotate() = runBlocking {
        for ((index, field) in listOf("reasoning_content", "content").withIndex()) {
            val delta = JSONObject().put(field, "partial")
            val event = JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", delta)))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: " + event + "\n\n"))
            val output = mutableListOf<ChatDelta>()
            val result = runCatching { withTimeout(5000) { transport.stream(request()).toList(output) } }
            assertTrue(result.isFailure)
            assertEquals(1, output.size)
            assertEquals(index + 1, server.requestCount)
            nextRequest()
        }
    }

    @Test fun cancellingAnAttemptNeverContinuesWithAnotherKey() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(Dispatchers.Default) { transport.stream(request()).toList() }
        nextRequest()
        withTimeout(5000) { job.cancelAndJoin() }
        assertEquals(1, server.requestCount)
    }

    @Test fun completionsAndModelListingShareTheRotationPolicy() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(402))
        server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"stop","message":{"content":"OK"}}]}"""))
        assertEquals("OK", withTimeout(5000) { transport.complete(request()) })
        assertEquals("Bearer first-test-key", nextRequest().getHeader("Authorization"))
        assertEquals("Bearer second-test-key", nextRequest().getHeader("Authorization"))
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"model-b"},{"id":"model-a"}]}"""))
        assertEquals(listOf("model-a", "model-b"), withTimeout(5000) { transport.models(endpoint()) })
        assertEquals("/v1/models", nextRequest().path)
        assertEquals("Bearer second-test-key", nextRequest().getHeader("Authorization"))
        assertEquals(4, server.requestCount)
    }
}
