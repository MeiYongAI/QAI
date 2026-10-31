package io.github.meiyongai.qai.core

import android.content.Context
import android.util.Log
import io.github.meiyongai.qai.data.memory.*
import io.github.meiyongai.qai.data.network.OpenAiTransport
import io.github.meiyongai.qai.data.conversation.ConversationStore
import io.github.meiyongai.qai.data.conversation.MediaLibrary
import io.github.meiyongai.qai.domain.*
import kotlinx.coroutines.*

class Services(context: Context) {
    val transport = OpenAiTransport()
    val memory = SqliteMemoryRepository(SessionMemoryManager.database(context))
    val conversations = ConversationStore(SessionMemoryManager.database(context))
    val media = MediaLibrary(SessionMemoryManager.database(context), java.io.File(context.filesDir, "qai_media"))
    val planner = TargetContextPlanner(transport) { conversation,state ->
        if(conversation.evidence.forwardScope==null)
            conversations.saveState(conversation.key,conversation.evidence.revision,conversation.target.id,state)
    }
    suspend fun describeImages(conversation: Conversation, options: ReplyOptions, assets: List<MediaAsset>, paths: List<String>): Map<String,String> {
        val endpoint=checkNotNull(options.vision)
        return assets.mapIndexed { index,asset ->
            val path=paths[index]
            path to media.caption(conversation.key,asset.identity,endpoint) {
                checkNotNull(transport.describe(endpoint,listOf(path))[path]) { "视觉接口未返回所需图片描述" }
            }
        }.toMap()
    }
    private val compressor = MemoryCompressor(memory, transport)
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // QQ acknowledgement and persistence outlive the reply window.
    val sendScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    fun compress(key: SessionKey, options: ReplyOptions) {
        background.launch {
            try { compressor.compress(key, options) }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) { Log.e("QAI", "记忆压缩失败，原始轮次已保留", e) }
        }
    }
}
