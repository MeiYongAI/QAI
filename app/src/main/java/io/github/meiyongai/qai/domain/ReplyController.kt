package io.github.meiyongai.qai.domain

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class ReplyPhase { IDLE, PREPARING, GENERATING, READY, STOPPED, SENDING, SENT, INSERTED, SEND_UNCONFIRMED, ERROR }
enum class ReasoningPhase { NONE, THINKING, COMPLETED, STOPPED, FAILED }
data class ReplyState(
    val phase: ReplyPhase = ReplyPhase.IDLE,
    val text: String = "",
    val reasoning: String = "",
    val error: String? = null,
    val multiple: Boolean = false,
    val candidates: List<String> = emptyList(),
    val selectedIndex: Int? = null,
    val failedPhase: ReplyPhase? = null,
    val roleName: String = "",
    val modelName: String = "",
    val reasoningPhase: ReasoningPhase = ReasoningPhase.NONE,
    val reasoningDurationMillis: Long = 0,
) {
    init { require(phase != ReplyPhase.READY || candidates.isNotEmpty()) { "就绪状态必须包含可选择的回复" } }
    val selectedReply: String get() = selectedIndex?.let { candidates.getOrNull(it) }.orEmpty()
    val canSubmit: Boolean get() = phase in setOf(ReplyPhase.READY, ReplyPhase.STOPPED) && selectedReply.isNotBlank()
    val terminal: Boolean get() = phase in setOf(ReplyPhase.SENT, ReplyPhase.INSERTED, ReplyPhase.SEND_UNCONFIRMED)
}

data class ReplySession(val conversation: Conversation, val sender: MessageSender)

/** The entire user-triggered request belongs to one controller, including configuration and loading. */
class ReplyController(
    private val scope: CoroutineScope,
    private val loadOptions: () -> ReplyOptions,
    private val loadSession: suspend (HistoryPolicy) -> ReplySession,
    private val chat: ChatGateway,
    private val vision: VisionGateway,
    private val memory: MemoryRepository,
    private val afterSent: (Conversation, ReplyOptions) -> Unit,
    private val sendScope: CoroutineScope = scope,
    private val computation: CoroutineDispatcher = Dispatchers.Default,
    private val reportFailure: (ReplyPhase, Exception) -> Unit = { _, _ -> },
    private val reportCandidates: (Long, Int) -> Unit = { _, _ -> },
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val reportMemoryWarning: (String) -> Unit = { _ -> },
    private val reportContext: (ContextUsage) -> Unit = { _ -> },
    private val onSendStarted: () -> Unit = {},
    private val reportSendFailure: (String) -> Unit = { _ -> },
    private val contextPlanner: ContextPlanner,
    private val reportPlan: (ContextPlan) -> Unit = {},
    private val describeImages: suspend (Conversation,ReplyOptions,List<MediaAsset>,List<String>) -> Map<String,String> = { _,options,_,paths ->
        options.vision?.let { vision.describe(it,paths) }.orEmpty()
    },
) {
    private val mutable = MutableStateFlow(ReplyState())
    val state: StateFlow<ReplyState> = mutable.asStateFlow()
    private var generation: Job? = null
    private var sending: Job? = null
    private var epoch = 0L
    private var reasoningStartedAt: Long? = null
    private data class Prepared(val session: ReplySession, val options: ReplyOptions, val memoryPrompt: String)
    private var prepared: Prepared? = null
    private var selection: Pair<SessionKey, Long>? = null

    fun start() {
        if (mutable.value.phase == ReplyPhase.SENDING || sending?.isActive == true || mutable.value.terminal) return
        val requestEpoch = ++epoch
        generation?.cancel()
        prepared = null
        reasoningStartedAt = null
        mutable.value = ReplyState(phase = ReplyPhase.PREPARING)
        generation = scope.launch {
            try {
                val options = loadOptions()
                mutable.value = mutable.value.copy(multiple = options.multiple,
                    roleName = options.roleName, modelName = options.endpoint.model)
                val session = loadSession(options.history)
                ensureActive()
                val identity = session.conversation.key to session.conversation.target.id
                check(selection == null || selection == identity) { "选定消息或 QQ 账号已变化，请重新打开面板" }
                selection = identity
                val plan = withContext(computation) { contextPlanner.prepare(session.conversation,options) }
                check(plan.conversation.key == session.conversation.key && plan.conversation.target == session.conversation.target) {
                    "上下文理解改变了用户选定的消息"
                }
                reportPlan(plan)
                val paths = session.conversation.resolveImages(plan.selected.map { it.source })
                val descriptions = options.vision?.let { describeImages(plan.conversation,options,plan.selected,paths) }
                val captions = if (descriptions == null) emptyMap() else plan.selected.mapIndexed { index, media ->
                    media.id to checkNotNull(descriptions[paths[index]]) { "视觉接口缺少图片描述：" + media.id }
                }.toMap()
                val history = if (options.memory) memory.read(session.conversation.key) else null
                val context = withContext(computation) {
                    PromptComposer.compose(plan, captions, history, options.keepTurns, options.vision != null)
                }
                ensureActive()
                if (requestEpoch != epoch) return@launch
                reportContext(context.usage)
                val attachments = if (options.vision == null) plan.selected.mapIndexed { index, media ->
                    ImageAttachment(media.id, paths[index])
                } else emptyList()
                prepared = Prepared(session, options, context.memoryPrompt)
                mutable.value = mutable.value.copy(phase = ReplyPhase.GENERATING)
                val text = StringBuilder()
                val reasoning = StringBuilder()
                var responseCandidates: List<String>? = null
                val requestStartedAt = monotonicMillis()
                chat.stream(ChatRequest(options.endpoint, PromptComposer.system(options), context.prompt,
                    attachments, options.temperature, options.reasoning,
                    if (options.multiple) ChatOutput.CANDIDATES else ChatOutput.TEXT)).collect { delta ->
                    ensureActive()
                    if (requestEpoch != epoch) return@collect
                    when (delta) {
                        is ChatDelta.Text -> {
                            finishReasoning()
                            check(!options.multiple) { "候选请求返回了未结构化的正文" }
                            text.append(delta.value)
                        }
                        is ChatDelta.Reasoning -> if (options.reasoning > 0 && delta.value.isNotEmpty()) {
                            if (reasoningStartedAt == null) reasoningStartedAt = requestStartedAt
                            reasoning.append(delta.value)
                            mutable.value = mutable.value.copy(reasoningPhase = ReasoningPhase.THINKING)
                        }
                        ChatDelta.ReasoningFinished -> finishReasoning()
                        is ChatDelta.Candidates -> {
                            finishReasoning()
                            check(options.multiple && responseCandidates == null) { "接口返回了不匹配的候选响应" }
                            responseCandidates = delta.values.toList()
                        }
                    }
                    mutable.value = mutable.value.copy(text = text.toString(), reasoning = reasoning.toString())
                }
                ensureActive()
                finishReasoning()
                val candidates = if (options.multiple) checkNotNull(responseCandidates) { "接口未返回完整候选回复" }
                else listOf(text.toString().trim().also { check(it.isNotEmpty()) { "模型未返回回复正文" } })
                if (requestEpoch == epoch) {
                    mutable.value = mutable.value.copy(phase = ReplyPhase.READY, candidates = candidates,
                        selectedIndex = if (options.multiple) null else 0)
                    reportCandidates(requestEpoch, candidates.size)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (epoch == requestEpoch) fail(e) }
        }
    }

    fun stop() {
        if (mutable.value.phase !in setOf(ReplyPhase.PREPARING, ReplyPhase.GENERATING)) return
        epoch++
        generation?.cancel()
        finishReasoning(ReasoningPhase.STOPPED)
        val state = mutable.value
        val partial = !state.multiple && state.text.isNotBlank() && prepared != null
        mutable.value = state.copy(phase = ReplyPhase.STOPPED,
            candidates = if (partial) listOf(state.text) else emptyList(),
            selectedIndex = if (partial) 0 else null)
    }

    fun select(index: Int) {
        val state = mutable.value
        if (state.phase != ReplyPhase.READY || index !in state.candidates.indices) return
        mutable.value = state.copy(selectedIndex = index, error = null)
    }

    fun insert() {
        if (!mutable.value.canSubmit) return
        val request = prepared ?: return
        stop()
        try {
            request.session.sender.insert(mutable.value.selectedReply)
            mutable.value = mutable.value.copy(phase = ReplyPhase.INSERTED)
        } catch (e: Exception) { mutable.value = mutable.value.copy(error = e.message ?: e.javaClass.simpleName) }
    }

    fun send() {
        if (!mutable.value.canSubmit) return
        val request = prepared ?: return
        stop()
        val text = mutable.value.selectedReply
        mutable.value = mutable.value.copy(phase = ReplyPhase.SENDING, error = null)
        val submission = sendScope.launch(start = CoroutineStart.LAZY) {
            try { request.session.sender.send(text, request.options.quoteOnSend) }
            catch (e: SendUnconfirmed) {
                mutable.value = mutable.value.copy(phase = ReplyPhase.SEND_UNCONFIRMED, error = e.message)
                reportFailure(ReplyPhase.SENDING, e)
                reportSendFailure(checkNotNull(e.message))
                return@launch
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                fail(e)
                reportSendFailure("QQ 发送失败：" + (e.message ?: e.javaClass.simpleName))
                return@launch
            }
            // Closing the sheet accepts the action; only QQ acknowledgement confirms submission.
            mutable.value = mutable.value.copy(phase = ReplyPhase.SENT, error = null)
            if (request.options.memory) {
                try {
                    memory.append(request.session.conversation, request.memoryPrompt, text)
                    afterSent(request.session.conversation, request.options)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    val warning = "消息已提交，但记忆保存失败: " + e.message
                    mutable.value = mutable.value.copy(error = warning)
                    reportFailure(ReplyPhase.SENT, e)
                    reportMemoryWarning(warning)
                }
            }
        }
        sending = submission
        // Notify before even a synchronous host send can block the caller or finish.
        onSendStarted()
        submission.start()
    }

    private fun finishReasoning(phase: ReasoningPhase = ReasoningPhase.COMPLETED) {
        if (mutable.value.reasoningPhase != ReasoningPhase.THINKING) return
        val startedAt = checkNotNull(reasoningStartedAt)
        mutable.value = mutable.value.copy(reasoningPhase = phase,
            reasoningDurationMillis = (monotonicMillis() - startedAt).coerceAtLeast(0))
    }

    private fun fail(error: Exception) {
        finishReasoning(ReasoningPhase.FAILED)
        reportFailure(mutable.value.phase, error)
        mutable.value = mutable.value.copy(phase = ReplyPhase.ERROR, failedPhase = mutable.value.phase,
            error = error.message ?: error.javaClass.simpleName)
    }
}

class MemoryCompressor(private val memory: MemoryRepository, private val chat: ChatGateway) {
    private val mutex = Mutex()
    suspend fun compress(key: SessionKey, options: ReplyOptions) = mutex.withLock {
        if (!options.memory || !options.compress) return@withLock
        val snapshot = memory.read(key) ?: return@withLock
        if (snapshot.turns.size <= options.keepTurns) return@withLock
        if (snapshot.turns.sumOf { it.userPrompt.length + it.assistantReply.length } < options.compressThreshold) return@withLock
        val early = snapshot.turns.dropLast(options.keepTurns)
        val prompt = buildString {
            append("已有摘要:\n").append(snapshot.summary).append("\n聊天记录:\n")
            early.forEach { append("选定消息: ${it.userPrompt}\n本人发送: ${it.assistantReply}\n") }
        }
        val summary = StringBuilder()
        chat.stream(ChatRequest(options.endpoint, "将聊天记录合并为300字以内的客观事实摘要。"+
            DialoguePerspective.rules + DialoguePerspective.factRules + "仅输出摘要。", prompt,
            temperature = 0.3f)).collect { if (it is ChatDelta.Text) summary.append(it.value) }
        check(summary.isNotBlank()) { "压缩接口返回空摘要" }
        memory.compact(snapshot, early.last().id, summary.toString().trim())
    }
}
