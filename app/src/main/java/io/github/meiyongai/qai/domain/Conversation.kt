package io.github.meiyongai.qai.domain

data class SessionKey(val account: String, val chatType: Int, val peer: String, val guild: String = "") {
    init {
        require(account.isNotBlank() && peer.isNotBlank()) { "缺少账号或会话标识" }
        require(chatType in setOf(1, 2)) { "当前仅支持好友私聊和群聊" }
    }
    val storageId: String get() = listOf(account, chatType.toString(), peer, guild)
        .joinToString("") { "${it.length}:$it" }
}

data class MessageSelection(val key: SessionKey, val messageId: Long) {
    init { require(messageId != 0L) }
}

/** QQ content has one source of truth. Projections are derived, never independently stored. */
sealed interface MessagePart {
    data class Text(val value: String, val mention: MessageMention? = null) : MessagePart
    data class Image(val sourcePath: String, val hash: String? = null) : MessagePart {
        init { require(sourcePath.isNotBlank()) { "图片源路径为空" } }
    }

    /** A host quote excerpt is evidence, not a fabricated full message. */
    data class Reply(
        val targetMessageId: Long?,
        val resolved: ChatMessage?,
        val excerpt: String = "",
        val senderId: String = "",
        val includesImage: Boolean = false,
    ) : MessagePart {
        init { require(targetMessageId == null || targetMessageId != 0L) }
    }
    data class Forward(val children: List<ChatMessage>, val loaded: Boolean = true) : MessagePart
    data class Unsupported(val type: Int, val rawPayload: String) : MessagePart
}

data class ChatMessage(
    val id: Long,
    val sender: String,
    val parts: List<MessagePart>,
    val timeSeconds: Long,
    val fromSelf: Boolean,
    val senderId: String = "",
    val senderUin: String = "",
) {
    init { require(id != 0L) { "消息 ID 无效" } }
    fun contentParts(): List<MessagePart> = parts
    fun hasReadableContent(): Boolean = parts.isNotEmpty()
    // QQ quote metadata uses this message's own text, not its quoted author's text.
    val text: String get() = parts.filterIsInstance<MessagePart.Text>().joinToString("") { it.value }
    val images: List<String> get() = parts.filterIsInstance<MessagePart.Image>().map { it.sourcePath }
}

data class HistoryPolicy(
    val count: Int = 5,
    val excludeImages: Boolean = false,
    val excludeVoice: Boolean = false,
    val excludeCards: Boolean = false,
    val excludeEmoji: Boolean = false,
) {
    init { require(count in 0..1000) { "上下文数量配置无效" } }
}

fun interface ImageResolver {
    suspend fun resolve(sourcePath: String): String
}

data class Conversation(
    val key: SessionKey,
    val title: String,
    val target: ChatMessage,
    val history: List<ChatMessage>,
    val imageResolver: ImageResolver? = null,
    val evidence: ConversationEvidence = ConversationEvidence(),
    val expandHistory: (suspend (Set<Long>) -> List<ChatMessage>)? = null,
    val self: ChatIdentity = ChatIdentity(uin = key.account),
) {
    init {
        require(target.hasReadableContent()) { "目标消息没有可读取的内容" }
        require(self.uin == key.account) { "回复身份不属于当前账号" }
    }

    suspend fun resolveImages(sourcePaths: List<String>): List<String> =
        sourcePaths.map { imageResolver?.resolve(it) ?: it }
}

data class ConversationEvidence(val revision: Long = 0, val observedMessages: Int = 0,
    val recalledIds: Set<Long> = emptySet(), val previousState: String? = null, val understanding: String = "",
    val forwardScope: Long? = null)

data class Endpoint(val baseUrl: String, val apiKey: String, val model: String, val fallbackKeys: List<String> = emptyList()) {
    init {
        require(baseUrl.isNotBlank() && apiKey.isNotBlank() && model.isNotBlank()) { "请完整配置接口地址、API Key 和模型" }
        require((listOf(apiKey) + fallbackKeys).all { key -> key.isNotBlank() && key.none { it == ',' || it.isWhitespace() || it.isISOControl() } }) {
            "每次请求只能使用一条完整密钥，请在密钥列表中单独添加并选择"
        }
        require(fallbackKeys.distinct().size == fallbackKeys.size && apiKey !in fallbackKeys) { "密钥列表存在重复项" }
    }

    val apiKeys: List<String> get() = listOf(apiKey) + fallbackKeys

    override fun toString(): String = "Endpoint(baseUrl=$baseUrl, model=$model, keyCount=${fallbackKeys.size + 1})"
}

data class ReplyOptions(
    val endpoint: Endpoint,
    val systemPrompt: String,
    val temperature: Float,
    val reasoning: Int,
    val multiple: Boolean,
    val vision: Endpoint?,
    val memory: Boolean,
    val compress: Boolean,
    val compressThreshold: Int,
    val keepTurns: Int,
    val maxImages: Int = 8,
    val history: HistoryPolicy = HistoryPolicy(),
    val quoteOnSend: Boolean = false,
    val roleName: String = "",
) {
    init {
        require(temperature.isFinite() && temperature in 0f..2f) { "温度必须在 0 到 2 之间" }
        require(reasoning in 0..3) { "推理强度配置无效" }
        require(keepTurns > 0 && compressThreshold > 0) { "记忆压缩配置无效" }
        require(maxImages in 1..32) { "单次视觉图片预算必须在 1 到 32 之间" }
    }
}

data class ImageAttachment(val mediaId: String, val path: String)

enum class ChatOutput { TEXT, CANDIDATES, CONTEXT }

data class ChatRequest(val endpoint: Endpoint, val system: String, val prompt: String,
    val images: List<ImageAttachment> = emptyList(), val temperature: Float = 0.7f, val reasoning: Int = 0,
    val output: ChatOutput = ChatOutput.TEXT)

sealed interface ChatDelta {
    data class Text(val value: String) : ChatDelta
    data class Reasoning(val value: String) : ChatDelta
    /** The first reply-content chunk ends reasoning, even while candidate JSON is still buffering. */
    data object ReasoningFinished : ChatDelta
    /** A complete, validated response from one structured request. Never a partial JSON fragment. */
    data class Candidates(val values: List<String>) : ChatDelta {
        init { CandidateReplies.validate(values) }
    }
}

fun interface ChatGateway { fun stream(request: ChatRequest): kotlinx.coroutines.flow.Flow<ChatDelta> }
fun interface ContextGateway { suspend fun understand(request: ChatRequest): String }
fun interface ContextPlanner { suspend fun prepare(conversation: Conversation, options: ReplyOptions): ContextPlan }
fun interface VisionGateway { suspend fun describe(endpoint: Endpoint, paths: List<String>): Map<String, String> }

data class MemoryTurn(val id: Long, val userPrompt: String, val assistantReply: String, val timestamp: Long)
data class MemorySnapshot(val sessionId: String, val revision: String, val summary: String, val turns: List<MemoryTurn>)
interface MemoryRepository {
    suspend fun read(key: SessionKey): MemorySnapshot?
    suspend fun append(conversation: Conversation, prompt: String, reply: String)
    suspend fun compact(snapshot: MemorySnapshot, throughId: Long, summary: String): Boolean
}

interface MessageSender {
    /** Returns only after QQ's operation callback acknowledges the submission. */
    suspend fun send(text: String, quote: Boolean)
    fun insert(text: String)
}

class SendUnconfirmed : Exception("QQ 已接收发送调用，但未返回确认；请在聊天中检查结果，避免重复发送")
