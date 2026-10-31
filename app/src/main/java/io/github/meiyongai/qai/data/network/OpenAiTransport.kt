package io.github.meiyongai.qai.data.network

import io.github.meiyongai.qai.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.sse.*
import org.json.*
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class OpenAiTransport(private val client: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build(),
    private val encode: (String) -> String = ImageEncoder::encode) : ChatGateway, VisionGateway, ContextGateway {

    override fun stream(request: ChatRequest): Flow<ChatDelta> = flow {
        require(request.output != ChatOutput.CONTEXT) { "上下文理解必须使用独立的结构化通道" }
        val body = body(request, true)
        var emitted = false
        withAvailableKey(request.endpoint, canRetry = { !emitted }) { endpoint ->
            streamOnce(request.copy(endpoint = endpoint), body).collect { delta ->
                emitted = true
                emit(delta)
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun streamOnce(request: ChatRequest, body: JSONObject): Flow<ChatDelta> = flow {
        val httpRequest = request(request.endpoint, "chat/completions", body)
        val structured = request.output == ChatOutput.CANDIDATES
        val candidateJson = StringBuilder()
        val deltas = callbackFlow {
            val terminal = AtomicBoolean(false)
            var finishReceived = false
            var reasoningActive = false
            val source = EventSources.createFactory(client).newEventSource(httpRequest, object : EventSourceListener() {
                override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                    if (terminal.get()) return
                    try {
                        if (data == "[DONE]") {
                            if (terminal.compareAndSet(false, true)) {
                                if (finishReceived) close() else close(IOException("回复流结束，但模型未确认完整完成"))
                            }
                            return
                        }
                        val json = JSONObject(data)
                        if (json.has("error")) throw IOException(json.get("error").toString())
                        val choices = json.getJSONArray("choices")
                        // OpenAI's final usage-only event has an empty choices array.
                        if (choices.length() == 0) return
                        check(choices.length() == 1) { "单条回复请求返回了多个 choice" }
                        val choice = choices.getJSONObject(0)
                        check(choice.optInt("index", 0) == 0) { "单条回复请求返回了错误的 choice index" }
                        if (!choice.isNull("finish_reason")) {
                            val reason = choice.getString("finish_reason")
                            check(reason == "stop") { "模型未正常完成: $reason" }
                            finishReceived = true
                        }
                        val delta = choice.getJSONObject("delta")
                        check(delta.isNull("refusal") || delta.optString("refusal").isBlank()) { "模型拒绝生成此回复" }
                        check(delta.isNull("tool_calls") && delta.isNull("function_call")) { "模型返回了工具调用，未生成回复正文" }
                        for (key in listOf("reasoning_content", "reasoning", "thinking")) {
                            if (!delta.isNull(key)) {
                                val value = delta.getString(key)
                                if (value.isNotEmpty()) {
                                    reasoningActive = true
                                    check(trySend(ChatDelta.Reasoning(value)).isSuccess) { "推理流处理过慢" }
                                }
                                break
                            }
                        }
                        if (!delta.isNull("content")) {
                            val content = delta.getString("content")
                            if (content.isNotEmpty()) {
                                if (reasoningActive) {
                                    reasoningActive = false
                                    check(trySend(ChatDelta.ReasoningFinished).isSuccess) { "推理流处理过慢" }
                                }
                                check(trySend(ChatDelta.Text(content)).isSuccess) { "回复流处理过慢" }
                            }
                        }
                    } catch (e: Exception) {
                        if (terminal.compareAndSet(false, true)) close(e)
                    }
                }
                override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                    if (terminal.compareAndSet(false, true)) {
                        close(StreamRequestFailure(response?.code, structured, t))
                    }
                }
                override fun onClosed(eventSource: EventSource) {
                    if (terminal.compareAndSet(false, true)) {
                        if (finishReceived) close() else close(IOException("连接关闭，但未收到完成标记"))
                    }
                }
            })
            awaitClose { terminal.set(true); source.cancel() }
        }
        deltas.collect { delta ->
            if (structured && delta is ChatDelta.Text) candidateJson.append(delta.value)
            else emit(delta)
        }
        if (structured) emit(ChatDelta.Candidates(CandidateResponse.parse(candidateJson.toString())))
    }

    override suspend fun describe(endpoint: Endpoint, paths: List<String>): Map<String, String> = withContext(Dispatchers.IO) {
        // Describe every image that was read. Sequential calls keep cancellation and
        // provider concurrency predictable without dropping any content.
        val captions = linkedMapOf<String, String>()
        for (path in paths) {
            ensureActive()
            val req = ChatRequest(endpoint, "用一句话客观描述图片内容和主要文字，只输出描述。", "描述这张图片", listOf(ImageAttachment("image", path)), 0.2f)
            captions[path] = complete(req)
        }
        captions
    }

    suspend fun complete(request: ChatRequest): String = withContext(Dispatchers.IO) {
        require(request.output == ChatOutput.TEXT) { "候选回复必须通过结构化响应通道读取" }
        val body = body(request, false)
        val json = withAvailableKey(request.endpoint) { endpoint -> execute(request(endpoint, "chat/completions", body),request.output) }
        val choice = json.getJSONArray("choices").getJSONObject(0)
        check(choice.getString("finish_reason") == "stop") { "模型未正常完成: " + choice.getString("finish_reason") }
        val text = choice.getJSONObject("message").getString("content")
        check(text.isNotBlank()) { "接口返回空正文" }
        text.trim()
    }

    override suspend fun understand(request: ChatRequest): String = withContext(Dispatchers.IO) {
        require(request.output == ChatOutput.CONTEXT && request.images.isEmpty())
        val body = body(request,false)
        val json = withAvailableKey(request.endpoint) { endpoint -> execute(request(endpoint, "chat/completions", body),request.output) }
        val choices = json.getJSONArray("choices")
        check(choices.length() == 1) { "上下文理解返回了多个 choice" }
        val choice = choices.getJSONObject(0)
        check(choice.getString("finish_reason") == "stop") { "上下文理解未完整完成" }
        choice.getJSONObject("message").getString("content").also { check(it.isNotBlank()) { "上下文理解返回空正文" } }
    }

    suspend fun models(endpoint: Endpoint): List<String> = withContext(Dispatchers.IO) {
        val response = withAvailableKey(endpoint) { selected -> execute(request(selected, "models", null)) }
        val data = response.getJSONArray("data")
        (0 until data.length()).map { data.getJSONObject(it).getString("id") }.distinct().sorted()
    }

    private suspend fun <T> withAvailableKey(endpoint: Endpoint, canRetry: () -> Boolean = { true }, action: suspend (Endpoint) -> T): T {
        val keys = endpoint.apiKeys
        var index = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                return action(endpoint.copy(apiKey = keys[index], fallbackKeys = emptyList()))
            } catch (failure: StreamRequestFailure) {
                currentCoroutineContext().ensureActive()
                if (!failure.canRotateKey || !canRetry()) throw failure
                if (index == keys.lastIndex) {
                    if (index == 0) throw failure
                    throw StreamRequestFailure(failure.httpStatus, failure.structured, failure, index + 1,failure.context)
                }
                index++
            }
        }
    }

    private fun body(request: ChatRequest, stream: Boolean): JSONObject {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", request.system))
        val content: Any = if (request.images.isEmpty()) request.prompt else JSONArray().apply {
            put(JSONObject().put("type", "text").put("text", request.prompt))
            request.images.forEach { attachment ->
                put(JSONObject().put("type", "text").put("text", "媒体 " + attachment.mediaId))
                put(JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", encode(attachment.path))))
            }
        }
        messages.put(JSONObject().put("role", "user").put("content", content))
        return JSONObject().apply {
            put("model", request.endpoint.model); put("messages", messages); put("stream", stream)
            if (request.output != ChatOutput.TEXT) put("response_format", CandidateResponse.format())
            val model = request.endpoint.model.substringAfterLast('/').lowercase()
            if (!model.startsWith("o1") && !model.startsWith("o3") && !model.startsWith("o4") && !model.startsWith("gpt-5"))
                put("temperature", request.temperature)
            if (request.reasoning > 0) {
                val effort = listOf("", "low", "medium", "high")[request.reasoning]
                if (request.endpoint.baseUrl.toHttpUrl().host == "openrouter.ai") put("reasoning", JSONObject().put("effort", effort))
                else put("reasoning_effort", effort)
            }
        }
    }

    private fun request(endpoint: Endpoint, path: String, body: JSONObject?): Request {
        val url = endpoint.baseUrl.trimEnd('/').toHttpUrl().newBuilder().addPathSegments(path).build()
        return Request.Builder().url(url).header("Authorization", "Bearer ${endpoint.apiKey}").apply {
            if (body != null) post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        }.build()
    }

    private suspend fun execute(request: Request, output: ChatOutput = ChatOutput.TEXT): JSONObject = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { continuation.resumeWith(Result.failure(e)) }
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!it.isSuccessful) throw StreamRequestFailure(it.code, output != ChatOutput.TEXT, null,context=output == ChatOutput.CONTEXT)
                        JSONObject(checkNotNull(it.body).string())
                    }
                }
                continuation.resumeWith(result)
            }
        })
    }
}
