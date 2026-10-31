package io.github.meiyongai.qai.data.network

import io.github.meiyongai.qai.domain.ChatRequest
import io.github.meiyongai.qai.domain.Endpoint
import kotlinx.coroutines.CancellationException

data class ApiResult<T>(val data: T?, val error: String?, val durationMs: Long) {
    val isSuccess: Boolean get() = error == null && data != null
}

object ModelCatalog {
    private val transport = OpenAiTransport()
    suspend fun fetchModels(endpoint: Endpoint): ApiResult<List<String>> = result {
        transport.models(endpoint)
    }
    suspend fun testChatCompletions(endpoint: Endpoint): ApiResult<String> = result {
        transport.complete(ChatRequest(endpoint, "Reply briefly.", "Reply OK."))
    }
    private suspend fun <T> result(block: suspend () -> T): ApiResult<T> {
        val start=System.currentTimeMillis()
        return try { ApiResult(block(),null,System.currentTimeMillis()-start) }
        catch(e: CancellationException) { throw e }
        catch(e: Exception) { ApiResult(null,e.message ?: e.javaClass.simpleName,System.currentTimeMillis()-start) }
    }
}
