package io.github.meiyongai.qai.domain

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReplyControllerTest {
    private val options = ReplyOptions(Endpoint("https://example.test/v1", "key", "model"), "简洁自然", 0.7f,
        0, false, null, true, false, 1000, 5)
    private fun conversation(id: Long = 1) = Conversation(SessionKey("10001", 1, "20002"), "对话",
        ChatMessage(id, "对方", listOf(MessagePart.Text("你好")), 1, false, "peer"), emptyList())
    private class Memory : MemoryRepository {
        val saved = mutableListOf<Pair<String, String>>()
        var appendError: Exception? = null
        var appendGate: CompletableDeferred<Unit>? = null
        override suspend fun read(key: SessionKey): MemorySnapshot? = null
        override suspend fun append(conversation: Conversation, prompt: String, reply: String) {
            appendGate?.await()
            appendError?.let { throw it }
            saved += prompt to reply
        }
        override suspend fun compact(snapshot: MemorySnapshot, throughId: Long, summary: String) = false
    }
    private class Sender : MessageSender {
        val sent = mutableListOf<Pair<String, Boolean>>()
        val inserted = mutableListOf<String>()
        var ack: CompletableDeferred<Unit>? = null
        var failure: Exception? = null
        override suspend fun send(text: String, quote: Boolean) {
            sent += text to quote
            failure?.let { throw it }
            ack?.await()
        }
        override fun insert(text: String) { inserted += text }
    }
    private fun TestScope.controller(
        loadOptions: () -> ReplyOptions = { options },
        load: suspend (HistoryPolicy) -> ReplySession,
        chat: ChatGateway = ChatGateway { flowOf(ChatDelta.Text("回复")) },
        memory: Memory = Memory(),
        ui: CoroutineScope = this,
        sendScope: CoroutineScope = this,
        vision: VisionGateway = VisionGateway { _, _ -> emptyMap() },
        reportFailure: (ReplyPhase, Exception) -> Unit = { _, _ -> },
        reportMemoryWarning: (String) -> Unit = { _ -> },
        onSendStarted: () -> Unit = {},
        reportSendFailure: (String) -> Unit = { _ -> },
        contextPlanner: ContextPlanner = ContextPlanner { conversation, options -> ContextPlan.create(conversation,options.maxImages) },
    ) = ReplyController(ui, loadOptions, load, chat, vision, memory,
        { _, _ -> }, sendScope, StandardTestDispatcher(testScheduler), reportFailure,
        monotonicMillis = { testScheduler.currentTime }, reportMemoryWarning = reportMemoryWarning,
        contextPlanner = contextPlanner,
        onSendStarted = onSendStarted, reportSendFailure = reportSendFailure)

    @Test fun planningCannotSwitchTheUsersSelectedTarget() = runTest {
        var generated=false
        val controller=controller(load={ ReplySession(conversation(),Sender()) },
            chat=ChatGateway { generated=true; flowOf(ChatDelta.Text("不应生成")) },
            contextPlanner=ContextPlanner { original,options -> ContextPlan.create(original.copy(target=original.target.copy(id=999)),options.maxImages) })
        controller.start(); advanceUntilIdle()
        assertEquals(ReplyPhase.ERROR,controller.state.value.phase)
        assertEquals(ReplyPhase.PREPARING,controller.state.value.failedPhase)
        assertFalse(generated)
    }

    @Test fun thinkingFinishesBeforeCandidateBufferingAndExcludesHostPreparationTime() = runTest {
        val controller = controller(loadOptions = { options.copy(multiple = true, reasoning = 1) },
            load = { delay(4000); ReplySession(conversation(), Sender()) }, chat = ChatGateway { flow {
                delay(2000)
                emit(ChatDelta.Reasoning("分析选定消息"))
                delay(3000)
                emit(ChatDelta.ReasoningFinished)
                delay(7000)
                emit(ChatDelta.Candidates(listOf("回应一", "回应二")))
            } })
        controller.start(); advanceTimeBy(6000); runCurrent()
        assertEquals(ReasoningPhase.THINKING, controller.state.value.reasoningPhase)
        advanceTimeBy(3000); runCurrent()
        assertEquals(ReplyPhase.GENERATING, controller.state.value.phase)
        assertEquals(ReasoningPhase.COMPLETED, controller.state.value.reasoningPhase)
        assertEquals(5000L, controller.state.value.reasoningDurationMillis)
        assertTrue(controller.state.value.candidates.isEmpty())
        advanceUntilIdle()
        assertEquals(ReplyPhase.READY, controller.state.value.phase)
        assertEquals(5000L, controller.state.value.reasoningDurationMillis)
    }

    @Test fun ordinaryReplyTextEndsReasoningBeforeTheRestOfTheReplyArrives() = runTest {
        val controller = controller(loadOptions = { options.copy(reasoning = 1) },
            load = { ReplySession(conversation(), Sender()) }, chat = ChatGateway { flow {
                emit(ChatDelta.Reasoning("思考"))
                delay(1250)
                emit(ChatDelta.Text("第一句"))
                delay(4000)
                emit(ChatDelta.Text("，第二句"))
            } })
        controller.start(); advanceTimeBy(1250); runCurrent()
        assertEquals(ReplyPhase.GENERATING, controller.state.value.phase)
        assertEquals(ReasoningPhase.COMPLETED, controller.state.value.reasoningPhase)
        assertEquals(1250L, controller.state.value.reasoningDurationMillis)
        advanceUntilIdle()
        assertEquals("第一句，第二句", controller.state.value.selectedReply)
        assertEquals(1250L, controller.state.value.reasoningDurationMillis)
    }

    @Test fun cancellationRecordsAStoppedThoughtAndRegenerationResetsItsTime() = runTest {
        val controller = controller(loadOptions = { options.copy(reasoning = 1) },
            load = { ReplySession(conversation(), Sender()) }, chat = ChatGateway { flow {
                emit(ChatDelta.Reasoning("思考")); awaitCancellation()
            } })
        controller.start(); runCurrent(); advanceTimeBy(2500)
        controller.stop(); runCurrent()
        assertEquals(ReasoningPhase.STOPPED, controller.state.value.reasoningPhase)
        assertEquals(2500L, controller.state.value.reasoningDurationMillis)
        controller.start()
        assertEquals(ReasoningPhase.NONE, controller.state.value.reasoningPhase)
        assertEquals(0L, controller.state.value.reasoningDurationMillis)
        runCurrent(); advanceTimeBy(500); controller.stop(); runCurrent()
        assertEquals(500L, controller.state.value.reasoningDurationMillis)
    }

    @Test fun aFailedThoughtIsDistinctFromACompletedThoughtFollowedByAReplyFailure() = runTest {
        for (thoughtCompleted in listOf(false, true)) {
            val controller = controller(loadOptions = { options.copy(reasoning = 1) },
                load = { ReplySession(conversation(), Sender()) }, chat = ChatGateway { flow {
                    emit(ChatDelta.Reasoning("思考"))
                    delay(1000)
                    if (thoughtCompleted) emit(ChatDelta.ReasoningFinished)
                    delay(500)
                    error("连接中断")
                } })
            controller.start(); advanceUntilIdle()
            assertEquals(ReplyPhase.ERROR, controller.state.value.phase)
            assertEquals(if (thoughtCompleted) ReasoningPhase.COMPLETED else ReasoningPhase.FAILED,
                controller.state.value.reasoningPhase)
            assertEquals(if (thoughtCompleted) 1000L else 1500L, controller.state.value.reasoningDurationMillis)
        }
    }

    @Test fun requestsWithoutDisplayedReasoningDoNotInventAThinkingTimer() = runTest {
        val controller = controller(load = { ReplySession(conversation(), Sender()) }, chat = ChatGateway { flow {
            emit(ChatDelta.Reasoning("不展示的思考"))
            delay(2000)
            emit(ChatDelta.ReasoningFinished)
            emit(ChatDelta.Text("回复"))
        } })
        controller.start(); advanceUntilIdle()
        assertEquals(ReplyPhase.READY, controller.state.value.phase)
        assertEquals(ReasoningPhase.NONE, controller.state.value.reasoningPhase)
        assertEquals(0L, controller.state.value.reasoningDurationMillis)
        assertTrue(controller.state.value.reasoning.isEmpty())
    }

    @Test fun imageFailureStopsBeforeEitherModelAndReportsPreparationPhase() = runTest {
        var modelCalls = 0
        var failImage = true
        val failures = mutableListOf<Pair<ReplyPhase, String?>>()
        val withImage = conversation().copy(
            target = conversation().target.copy(parts = listOf(MessagePart.Image("host-image"))),
            imageResolver = ImageResolver { if (failImage) error("QQ 图片下载失败：错误码 2006021") else "image.jpg" },
        )
        val sender = Sender()
        val controller = controller(loadOptions = { options.copy(vision = options.endpoint) },
            load = { ReplySession(withImage, sender) },
            chat = ChatGateway { modelCalls++; flowOf(ChatDelta.Text("回复")) },
            vision = VisionGateway { _, paths -> modelCalls++; paths.associateWith { "图片描述" } },
            reportFailure = { phase, error -> failures += phase to error.message })
        controller.start(); advanceUntilIdle()
        assertEquals(ReplyPhase.ERROR, controller.state.value.phase)
        assertEquals(0, modelCalls)
        assertEquals(listOf(ReplyPhase.PREPARING to "QQ 图片下载失败：错误码 2006021"), failures)
        assertEquals(ReplyPhase.PREPARING, controller.state.value.failedPhase)
        assertTrue(sender.sent.isEmpty())
        failImage = false
        controller.start(); advanceUntilIdle()
        assertEquals(ReplyPhase.READY, controller.state.value.phase)
        assertEquals(2, modelCalls)
        assertTrue(sender.sent.isEmpty())
    }

    @Test fun oldQuotedPictureIsAttachedOnceWithoutIndependentVisionEvenWithUnrelatedRecentHistory() = runTest {
        val original = ChatMessage(7, "原图发送者", listOf(MessagePart.Image("old-picture")), 7, false, "author")
        val question = conversation(100).target.copy(parts = listOf(
            MessagePart.Reply(7, original, "[图片]", "author", includesImage = true),
            MessagePart.Text("图里的反代服务怎么收费？")))
        val resolved = mutableListOf<String>()
        val c = conversation().copy(target = question, history = listOf(
            ChatMessage(99, "另一人", listOf(MessagePart.Text("今晚吃什么")), 99, false, "other")),
            imageResolver = ImageResolver { resolved += it; "old-picture.jpg" })
        val requests = mutableListOf<ChatRequest>()
        var visionCalls = 0
        val controller = controller(loadOptions = { options.copy(multiple = true, memory = false) },
            load = { ReplySession(c, Sender()) },
            chat = ChatGateway { requests += it; flowOf(ChatDelta.Candidates(listOf("看图上的套餐说明"))) },
            vision = VisionGateway { _, _ -> visionCalls++; error("未启用独立视觉") })
        controller.start(); advanceUntilIdle()
        assertEquals(ReplyPhase.READY, controller.state.value.phase)
        assertEquals(listOf("old-picture"), resolved)
        assertEquals(0, visionCalls)
        val request = requests.single()
        assertEquals(listOf(ImageAttachment("img1", "old-picture.jpg")), request.images)
        assertEquals(ChatOutput.CANDIDATES, request.output)
        assertTrue(request.prompt.contains("目标消息/引用/图片1，msg_id=7"))
        val target = request.prompt.substringAfter("待回复的目标消息：")
        assertTrue(target.indexOf("图里的反代服务怎么收费？") < target.indexOf("[引用消息 7,"))
        assertEquals(listOf("看图上的套餐说明"), controller.state.value.candidates)
    }

    @Test fun oldQuotedPictureDescriptionKeepsItsQuestionAndAuthorshipInOneMainRequest() = runTest {
        val original = conversation(7).target.copy(parts = listOf(MessagePart.Image("old-picture")))
        val c = conversation(100).copy(target = conversation(100).target.copy(parts = listOf(
            MessagePart.Reply(7, original, "[图片]", includesImage = true), MessagePart.Text("这个多少钱？"))),
            imageResolver = ImageResolver { "old-picture.jpg" })
        val requests = mutableListOf<ChatRequest>()
        val seenPaths = mutableListOf<String>()
        val controller = controller(loadOptions = { options.copy(vision = options.endpoint, memory = false) },
            load = { ReplySession(c, Sender()) },
            vision = VisionGateway { _, paths -> seenPaths += paths; paths.associateWith { "反代服务每月20元" } },
            chat = ChatGateway { requests += it; flowOf(ChatDelta.Text("图上写的是每月20元")) })
        controller.start(); advanceUntilIdle()
        assertEquals(ReplyPhase.READY, controller.state.value.phase)
        assertEquals(listOf("old-picture.jpg"), seenPaths)
        val request = requests.single()
        assertTrue(request.images.isEmpty())
        assertTrue(request.prompt.contains("反代服务每月20元"))
        assertTrue(request.prompt.contains("这个多少钱？"))
    }

    @Test fun missingImageQuoteNeverInvokesModelsOrDownloadsUnrelatedHistoryPictures() = runTest {
        var calls = 0
        val c = conversation(100).copy(target = conversation(100).target.copy(parts = listOf(
            MessagePart.Text("这个多少钱？"), MessagePart.Reply(7, null, "[图片]", includesImage = true))),
            history = listOf(conversation(99).target.copy(parts = listOf(MessagePart.Image("unrelated")))),
            imageResolver = ImageResolver { calls++; "unrelated.jpg" })
        val controller = controller(loadOptions = { options.copy(multiple = true) },
            load = { ReplySession(c, Sender()) },
            chat = ChatGateway { calls++; flowOf(ChatDelta.Candidates(listOf("不应生成"))) },
            vision = VisionGateway { _, _ -> calls++; emptyMap() })
        controller.start(); advanceUntilIdle()
        assertEquals(ReplyPhase.ERROR, controller.state.value.phase)
        assertEquals(ReplyPhase.PREPARING, controller.state.value.failedPhase)
        assertTrue(controller.state.value.error!!.contains("目标引用的图片正文未能读取"))
        assertEquals(0, calls)
        assertTrue(controller.state.value.candidates.isEmpty())
    }

    @Test fun initialAndRetryConfigurationErrorsAreStateErrors() = runTest {
        val sender = Sender()
        var bad = true
        var loads = 0
        val controller = controller(loadOptions = { if (bad) error("Key 未配置") else options },
            load = { loads++; ReplySession(conversation(), sender) })
        controller.start(); advanceUntilIdle()
        assertEquals(ReplyPhase.ERROR, controller.state.value.phase)
        assertEquals(0, loads)
        bad = false
        controller.start(); advanceUntilIdle()
        assertEquals(ReplyPhase.READY, controller.state.value.phase)
        bad = true
        controller.start(); advanceUntilIdle()
        assertEquals("Key 未配置", controller.state.value.error)
        assertFalse(controller.state.value.canSubmit)
        assertEquals(1, loads)
    }

    @Test fun retryRebuildsConversationFromFreshSettings() = runTest {
        var current = options
        val policies = mutableListOf<HistoryPolicy>()
        val controller = controller(loadOptions = { current }, load = {
            policies += it; ReplySession(conversation(), Sender())
        })
        controller.start(); advanceUntilIdle()
        current = options.copy(history = HistoryPolicy(count = 23, excludeCards = true))
        controller.start(); advanceUntilIdle()
        assertEquals(listOf(options.history, current.history), policies)
    }

    @Test fun roleModelTitleAndRequestShareTheGenerationSnapshotUntilExplicitRetry() = runTest {
        var current = options.copy(roleName = "小夏", systemPrompt = "温和自然地交流",
            endpoint = options.endpoint.copy(model = "deepseek-chat", apiKey = "first-test-key", fallbackKeys = listOf("old-alternate-test-key")))
        val original = current
        val ready = CompletableDeferred<Unit>()
        val requests = mutableListOf<ChatRequest>()
        val controller = controller(loadOptions = { current }, load = {
            ready.await()
            ReplySession(conversation(), Sender())
        }, chat = ChatGateway { requests += it; flowOf(ChatDelta.Text("回复")) })
        controller.start(); runCurrent()
        assertEquals(ReplyPhase.PREPARING, controller.state.value.phase)
        assertEquals(original.roleName, controller.state.value.roleName)
        assertEquals(original.endpoint.model, controller.state.value.modelName)
        current = options.copy(roleName = "小秋", systemPrompt = "理性直接地交流",
            endpoint = options.endpoint.copy(model = "deepseek-reasoner", apiKey = "second-test-key", fallbackKeys = listOf("new-alternate-test-key")))
        ready.complete(Unit); advanceUntilIdle()
        assertEquals(ReplyPhase.READY, controller.state.value.phase)
        assertEquals(original.roleName, controller.state.value.roleName)
        assertEquals(original.endpoint.model, controller.state.value.modelName)
        assertEquals(original.endpoint, requests.single().endpoint)
        assertTrue(requests.single().system.contains(original.systemPrompt))
        assertFalse(requests.single().system.contains(current.systemPrompt))
        controller.start(); advanceUntilIdle()
        assertEquals(current.roleName, controller.state.value.roleName)
        assertEquals(current.endpoint.model, controller.state.value.modelName)
        assertEquals(2, requests.size)
        assertEquals(current.endpoint, requests.last().endpoint)
        assertTrue(requests.last().system.contains(current.systemPrompt))
        assertFalse(requests.last().system.contains(original.systemPrompt))
    }

    @Test fun selectedTargetCannotChangeDuringRetry() = runTest {
        var id = 1L
        val controller = controller(load = { ReplySession(conversation(id), Sender()) })
        controller.start(); advanceUntilIdle()
        id = 2L
        controller.start(); advanceUntilIdle()
        assertEquals(ReplyPhase.ERROR, controller.state.value.phase)
        assertTrue(controller.state.value.error!!.contains("选定消息"))
    }

    @Test fun generationNeverSendsWithoutAnExplicitUserAction() = runTest {
        val sender = Sender()
        val memory = Memory()
        val controller = controller(load = { ReplySession(conversation(), sender) }, memory = memory)
        controller.start(); advanceUntilIdle()
        assertEquals(ReplyPhase.READY, controller.state.value.phase)
        assertTrue(sender.sent.isEmpty())
        assertTrue(memory.saved.isEmpty())
    }

    @Test fun selectedReplyAndQuoteSnapshotAreWhatGetSentAndStored() = runTest {
        val sender = Sender()
        val memory = Memory()
        var current = options.copy(quoteOnSend = true)
        val controller = controller(loadOptions = { current }, load = { ReplySession(conversation(), sender) }, memory = memory)
        controller.start(); advanceUntilIdle()
        current = options.copy(quoteOnSend = false)
        controller.send(); advanceUntilIdle()
        assertEquals(listOf("回复" to true), sender.sent)
        assertEquals("回复", memory.saved.single().second)
        assertFalse(memory.saved.single().first.contains("媒体索引"))
        assertEquals(ReplyPhase.SENT, controller.state.value.phase)
        controller.start(); controller.send(); advanceUntilIdle()
        assertEquals(1, sender.sent.size)
    }

    @Test fun oneRequestReturnsVariableCandidateCountsAndRequiresSelection() = runTest {
        for (count in listOf(1, 2, 4, 7)) {
            val sender = Sender()
            val requests = mutableListOf<ChatRequest>()
            val expected = (1..count).map { "候选 $it" }
            val controller = controller(loadOptions = { options.copy(multiple = true) },
                load = { ReplySession(conversation(), sender) }, chat = ChatGateway {
                    requests += it
                    flowOf(ChatDelta.Candidates(expected))
                })
            controller.start(); advanceUntilIdle()
            assertEquals(1, requests.size)
            assertEquals(ChatOutput.CANDIDATES, requests.single().output)
            assertTrue(requests.single().system.contains("根据这次消息决定合适的数量"))
            assertEquals(expected, controller.state.value.candidates)
            assertEquals(ReplyPhase.READY, controller.state.value.phase)
            assertNull(controller.state.value.selectedIndex)
            controller.send(); controller.insert(); advanceUntilIdle()
            assertTrue(sender.sent.isEmpty()); assertTrue(sender.inserted.isEmpty())
            controller.select(count - 1); controller.send(); advanceUntilIdle()
            assertEquals(expected.last(), sender.sent.single().first)
            assertEquals(1, requests.size)
        }
    }

    @Test fun selectionChangesBeforeSendButSubmittedReplyStaysFixedUntilAcknowledged() = runTest {
        val sender = Sender().apply { ack = CompletableDeferred() }
        val memory = Memory()
        val replies = listOf("表达理解", "询问原因", "提出建议")
        val controller = controller(loadOptions = { options.copy(multiple = true) },
            load = { ReplySession(conversation(), sender) }, memory = memory,
            chat = ChatGateway { flowOf(ChatDelta.Candidates(replies)) })
        controller.start(); advanceUntilIdle()
        controller.select(0)
        assertEquals(replies[0], controller.state.value.selectedReply)
        controller.select(2); controller.select(-1)
        assertEquals(replies[2], controller.state.value.selectedReply)
        controller.send(); runCurrent()
        controller.select(1)
        assertEquals(replies[2], controller.state.value.selectedReply)
        sender.ack!!.complete(Unit); advanceUntilIdle()
        assertEquals(replies[2], sender.sent.single().first)
        assertEquals(replies[2], memory.saved.single().second)
    }

    @Test fun unstructuredCandidateResponseFailsWithoutHiddenRetryOrSingleReplyConversion() = runTest {
        var requests = 0
        val sender = Sender()
        val controller = controller(loadOptions = { options.copy(multiple = true) },
            load = { ReplySession(conversation(), sender) }, chat = ChatGateway {
                requests++; flowOf(ChatDelta.Text("无结构正文"))
            })
        controller.start(); advanceUntilIdle()
        assertEquals(1, requests)
        assertEquals(ReplyPhase.ERROR, controller.state.value.phase)
        assertTrue(controller.state.value.candidates.isEmpty())
        controller.send(); advanceUntilIdle()
        assertTrue(sender.sent.isEmpty())
    }

    @Test fun stoppedSingleReplyCanBeSubmittedButIncompleteCandidateResponseCannotBeSent() = runTest {
        val sender = Sender()
        val chat = ChatGateway { flow { emit(ChatDelta.Text("部分")); awaitCancellation() } }
        val controller = controller(load = { ReplySession(conversation(), sender) }, chat = chat)
        controller.start(); runCurrent(); controller.stop(); runCurrent()
        assertEquals(ReplyPhase.STOPPED, controller.state.value.phase)
        assertTrue(controller.state.value.canSubmit)
        controller.send(); advanceUntilIdle()
        assertEquals("部分", sender.sent.single().first)
        var cancelled = false
        var calls = 0
        val multi = controller(loadOptions = { options.copy(multiple = true, reasoning = 1) },
            load = { ReplySession(conversation(), sender) }, chat = ChatGateway {
                calls++
                flow {
                    emit(ChatDelta.Reasoning("正在思考"))
                    try { awaitCancellation() } finally { cancelled = true }
                }
            })
        multi.start(); runCurrent()
        assertTrue(multi.state.value.candidates.isEmpty())
        assertEquals("正在思考", multi.state.value.reasoning)
        multi.stop(); runCurrent()
        assertEquals(1, calls)
        assertTrue(cancelled)
        assertEquals(ReplyPhase.STOPPED, multi.state.value.phase)
        assertFalse(multi.state.value.canSubmit)
        assertTrue(multi.state.value.candidates.isEmpty())
    }

    @Test fun candidatesArePublishedOnlyAfterSuccessfulStreamCompletion() = runTest {
        val finish = CompletableDeferred<Unit>()
        val controller = controller(loadOptions = { options.copy(multiple = true) },
            load = { ReplySession(conversation(), Sender()) }, chat = ChatGateway {
                flow {
                    emit(ChatDelta.Candidates(listOf("一", "二")))
                    finish.await()
                }
            })
        controller.start(); runCurrent()
        assertTrue(controller.state.value.candidates.isEmpty())
        controller.select(0); assertFalse(controller.state.value.canSubmit)
        finish.complete(Unit); advanceUntilIdle()
        assertEquals(listOf("一", "二"), controller.state.value.candidates)
        controller.select(1)
        assertEquals("二", controller.state.value.selectedReply)
    }

    @Test fun failedStreamCannotPublishPreviouslyEmittedCandidates() = runTest {
        var calls = 0
        val controller = controller(loadOptions = { options.copy(multiple = true) },
            load = { ReplySession(conversation(), Sender()) }, chat = ChatGateway {
                calls++
                flow {
                    emit(ChatDelta.Candidates(listOf("一", "二")))
                    error("连接中断")
                }
            })
        controller.start(); advanceUntilIdle()
        assertEquals(1, calls)
        assertEquals(ReplyPhase.ERROR, controller.state.value.phase)
        assertTrue(controller.state.value.candidates.isEmpty())
        assertFalse(controller.state.value.canSubmit)
    }

    @Test fun candidateRequestPreparesImagesAndVisionOnlyOnce() = runTest {
        var imageReads = 0
        var visionCalls = 0
        var sessionLoads = 0
        val requests = mutableListOf<ChatRequest>()
        val c = conversation().copy(
            target = conversation().target.copy(parts = listOf(MessagePart.Image("selected-image"))),
            imageResolver = ImageResolver { imageReads++; "cached.jpg" },
        )
        val controller = controller(loadOptions = { options.copy(multiple = true, vision = options.endpoint) },
            load = { sessionLoads++; ReplySession(c, Sender()) },
            vision = VisionGateway { _, paths -> visionCalls++; paths.associateWith { "真实图片描述" } },
            chat = ChatGateway { requests += it; flowOf(ChatDelta.Candidates(listOf("回复一", "回复二"))) })
        controller.start(); advanceUntilIdle()
        assertEquals(1, imageReads)
        assertEquals(1, visionCalls)
        assertEquals(1, sessionLoads)
        assertEquals(1, requests.size)
        assertTrue(requests.single().images.isEmpty())
        assertTrue("真实图片描述" in requests.single().prompt)
    }

    @Test fun explicitRetryCancelsOldRequestAndStartsExactlyOneNewRequest() = runTest {
        var requests = 0
        var cancelled = false
        val controller = controller(loadOptions = { options.copy(multiple = true) },
            load = { ReplySession(conversation(), Sender()) }, chat = ChatGateway {
                val call = ++requests
                flow {
                    if (call == 1) {
                        emit(ChatDelta.Candidates(listOf("旧一", "旧二")))
                        try { awaitCancellation() } finally { cancelled = true }
                    } else emit(ChatDelta.Candidates(listOf("新一", "新二", "新三", "新四")))
                }
            })
        controller.start(); runCurrent()
        controller.start(); advanceUntilIdle()
        assertEquals(2, requests)
        assertTrue(cancelled)
        assertEquals(listOf("新一", "新二", "新三", "新四"), controller.state.value.candidates)
        assertNull(controller.state.value.selectedIndex)
    }

    @Test fun emptyCandidateArrayCannotBeACompletedResultOrTriggerRetry() = runTest {
        var calls = 0
        val sender = Sender()
        val controller = controller(loadOptions = { options.copy(multiple = true) },
            load = { ReplySession(conversation(), sender) }, chat = ChatGateway {
                calls++; flowOf(ChatDelta.Candidates(emptyList()))
            })
        controller.start(); advanceUntilIdle()
        assertEquals(1, calls)
        assertEquals(ReplyPhase.ERROR, controller.state.value.phase)
        assertEquals(ReplyPhase.GENERATING, controller.state.value.failedPhase)
        assertEquals(CandidateFailureReason.NO_CANDIDATES.description, controller.state.value.error)
        assertTrue(controller.state.value.candidates.isEmpty())
        assertFalse(controller.state.value.canSubmit)
        controller.select(0); controller.send(); controller.insert(); advanceUntilIdle()
        assertTrue(sender.sent.isEmpty()); assertTrue(sender.inserted.isEmpty())
    }

    @Test fun readyStateCannotExistWithoutSelectableContent() {
        assertTrue(runCatching { ReplyState(phase = ReplyPhase.READY, multiple = true) }.isFailure)
        assertEquals(listOf("唯一合理回复"), ReplyState(phase = ReplyPhase.READY, multiple = true,
            candidates = listOf("唯一合理回复")).candidates)
    }

    @Test fun missingCandidateResultIsAnErrorWithoutAutomaticRetry() = runTest {
        var calls = 0
        val controller = controller(loadOptions = { options.copy(multiple = true) },
            load = { ReplySession(conversation(), Sender()) }, chat = ChatGateway { calls++; emptyFlow() })
        controller.start(); advanceUntilIdle()
        assertEquals(1, calls)
        assertEquals(ReplyPhase.ERROR, controller.state.value.phase)
        assertTrue(controller.state.value.candidates.isEmpty())
    }

    @Test fun stopDuringHostReadCancelsItBeforeNetworkStarts() = runTest {
        var cancelled = false
        var requests = 0
        val controller = controller(load = {
            try { awaitCancellation() } finally { cancelled = true }
        }, chat = ChatGateway { requests++; flowOf(ChatDelta.Text("不该出现")) })
        controller.start(); runCurrent(); controller.stop(); runCurrent()
        assertTrue(cancelled)
        assertEquals(0, requests)
        assertEquals(ReplyPhase.STOPPED, controller.state.value.phase)
    }

    @Test fun retryCancelsOldGenerationAndDoesNotMixResponses() = runTest {
        var requests = 0
        var cancelled = false
        val controller = controller(load = { ReplySession(conversation(), Sender()) }, chat = ChatGateway {
            if (++requests == 1) flow {
                try { emit(ChatDelta.Text("旧")); awaitCancellation() } finally { cancelled = true }
            } else flowOf(ChatDelta.Text("新回复"))
        })
        controller.start(); runCurrent()
        controller.start(); advanceUntilIdle()
        assertTrue(cancelled)
        assertEquals("新回复", controller.state.value.selectedReply)
    }

    @Test fun configuredRoleStyleIsIncludedInTheGenerationRequest() = runTest {
        var request: ChatRequest? = null
        val style = "礼貌拒绝，不要编理由"
        val controller = controller(loadOptions = { options.copy(systemPrompt = style) },
            load = { ReplySession(conversation(), Sender()) }, chat = ChatGateway {
            request = it; flowOf(ChatDelta.Text("回复"))
        })
        controller.start(); advanceUntilIdle()
        assertTrue(request!!.system.contains(style))
        assertFalse(request!!.system.contains("用户对本次回复的要求"))
        assertTrue(request!!.system.contains("只回应用户选定的目标消息"))
    }

    @Test fun closingUiDoesNotCancelAcknowledgementAndPersistence() = runTest {
        val sender = Sender().apply { ack = CompletableDeferred() }
        val memory = Memory()
        val ui = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val controller = controller(load = { ReplySession(conversation(), sender) }, memory = memory, ui = ui)
        controller.start(); runCurrent()
        controller.send(); controller.send(); runCurrent()
        assertEquals(ReplyPhase.SENDING, controller.state.value.phase)
        assertTrue(memory.saved.isEmpty())
        ui.cancel(); sender.ack!!.complete(Unit); advanceUntilIdle()
        assertEquals(1, sender.sent.size)
        assertEquals(1, memory.saved.size)
        assertEquals(ReplyPhase.SENT, controller.state.value.phase)
    }

    @Test fun acceptedSendClosesImmediatelyBeforeHostWorkAndKeepsAwaitingConfirmationOutsideUi() = runTest {
        val sender = Sender().apply { ack = CompletableDeferred() }
        val memory = Memory()
        val ui = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val independentSend = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        var closes = 0
        lateinit var controller: ReplyController
        controller = controller(load = { ReplySession(conversation(), sender) }, memory = memory, ui = ui,
            sendScope = independentSend, onSendStarted = {
                closes++
                assertEquals(ReplyPhase.SENDING, controller.state.value.phase)
                assertTrue(sender.sent.isEmpty())
                assertTrue(memory.saved.isEmpty())
                // Closing also blocks reentrant button taps and regeneration before the host call starts.
                controller.stop(); controller.start(); controller.send(); controller.insert()
                ui.cancel()
            })
        controller.start(); runCurrent()
        controller.send()
        assertEquals(1, closes)
        assertFalse(ui.isActive)
        assertEquals(1, sender.sent.size)
        assertEquals(ReplyPhase.SENDING, controller.state.value.phase)
        assertTrue(memory.saved.isEmpty())
        sender.ack!!.complete(Unit); advanceUntilIdle()
        assertEquals(ReplyPhase.SENT, controller.state.value.phase)
        assertEquals(1, memory.saved.size)
        assertEquals(1, closes)
        independentSend.cancel()
    }

    @Test fun sendWithoutSelectedCandidateDoesNotCloseOrSubmit() = runTest {
        val sender = Sender()
        var closes = 0
        val controller = controller(loadOptions = { options.copy(multiple = true) },
            load = { ReplySession(conversation(), sender) },
            chat = ChatGateway { flowOf(ChatDelta.Candidates(listOf("候选一", "候选二"))) },
            onSendStarted = { closes++ })
        controller.send()
        controller.start(); advanceUntilIdle(); controller.send(); runCurrent()
        assertEquals(ReplyPhase.READY, controller.state.value.phase)
        assertEquals(0, closes)
        assertTrue(sender.sent.isEmpty())
        controller.select(1); controller.send(); advanceUntilIdle()
        assertEquals(1, closes)
        assertEquals(listOf("候选二" to options.quoteOnSend), sender.sent)
    }

    @Test fun failedOrUnconfirmedSendReportsOnceAfterTheSheetClosesWithoutSavingOrResending() = runTest {
        for (error in listOf(IllegalStateException("QQ 拒绝"), SendUnconfirmed())) {
            val sender = Sender().apply { ack = CompletableDeferred() }
            val memory = Memory()
            val ui = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
            val warnings = mutableListOf<String>()
            val failures = mutableListOf<ReplyPhase>()
            var closes = 0
            val controller = controller(load = { ReplySession(conversation(), sender) }, memory = memory, ui = ui,
                onSendStarted = { closes++; ui.cancel() }, reportSendFailure = { warnings += it },
                reportFailure = { phase, _ -> failures += phase })
            controller.start(); runCurrent(); controller.send(); runCurrent()
            assertEquals(1, closes)
            assertFalse(ui.isActive)
            sender.ack!!.completeExceptionally(error); advanceUntilIdle()
            assertEquals(if (error is SendUnconfirmed) ReplyPhase.SEND_UNCONFIRMED else ReplyPhase.ERROR,
                controller.state.value.phase)
            assertEquals(1, warnings.size)
            assertTrue(warnings.single().contains(checkNotNull(error.message)))
            assertEquals(listOf(ReplyPhase.SENDING), failures)
            assertTrue(memory.saved.isEmpty())
            assertEquals(1, sender.sent.size)
        }
    }

    @Test fun unconfirmedSendDoesNotWriteMemoryOrAllowAnotherSend() = runTest {
        val sender = Sender().apply { failure = SendUnconfirmed() }
        val memory = Memory()
        val controller = controller(load = { ReplySession(conversation(), sender) }, memory = memory)
        controller.start(); advanceUntilIdle(); controller.send(); advanceUntilIdle()
        assertEquals(ReplyPhase.SEND_UNCONFIRMED, controller.state.value.phase)
        controller.stop(); controller.start(); controller.send(); advanceUntilIdle()
        assertEquals(1, sender.sent.size); assertTrue(memory.saved.isEmpty())
    }

    @Test fun failedSendDoesNotWriteMemory() = runTest {
        val sender = Sender().apply { failure = IllegalStateException("QQ 拒绝") }
        val memory = Memory()
        val controller = controller(load = { ReplySession(conversation(), sender) }, memory = memory)
        controller.start(); advanceUntilIdle(); controller.send(); advanceUntilIdle()
        assertEquals(ReplyPhase.ERROR, controller.state.value.phase)
        assertEquals(ReplyPhase.SENDING, controller.state.value.failedPhase)
        assertTrue(memory.saved.isEmpty())
    }

    @Test fun acknowledgementCompletesBeforeSlowMemoryWriteAndUiClosureDoesNotCancelIt() = runTest {
        val sender = Sender().apply { ack = CompletableDeferred() }
        val memory = Memory().apply { appendGate = CompletableDeferred() }
        val ui = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val controller = controller(load = { ReplySession(conversation(), sender) }, memory = memory, ui = ui)
        controller.start(); runCurrent()
        controller.send(); runCurrent()
        assertEquals(ReplyPhase.SENDING, controller.state.value.phase)
        assertTrue(memory.saved.isEmpty())
        sender.ack!!.complete(Unit); runCurrent()
        assertEquals(ReplyPhase.SENT, controller.state.value.phase)
        assertTrue(memory.saved.isEmpty())
        ui.cancel()
        controller.stop(); controller.start(); controller.send(); runCurrent()
        assertEquals(1, sender.sent.size)
        memory.appendGate!!.complete(Unit); advanceUntilIdle()
        assertEquals(listOf("回复"), memory.saved.map { it.second })
        assertEquals(ReplyPhase.SENT, controller.state.value.phase)
    }

    @Test fun persistenceFailureAfterAcknowledgementCannotReenableSend() = runTest {
        val sender = Sender()
        val memory = Memory().apply {
            appendGate = CompletableDeferred()
            appendError = IllegalStateException("磁盘已满")
        }
        val warnings = mutableListOf<String>()
        val failures = mutableListOf<ReplyPhase>()
        val ui = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val controller = controller(load = { ReplySession(conversation(), sender) }, memory = memory, ui = ui,
            reportFailure = { phase, _ -> failures += phase }, reportMemoryWarning = { warnings += it })
        controller.start(); runCurrent(); controller.send(); runCurrent()
        assertEquals(ReplyPhase.SENT, controller.state.value.phase)
        assertNull(controller.state.value.error)
        ui.cancel(); memory.appendGate!!.complete(Unit); advanceUntilIdle()
        assertEquals(ReplyPhase.SENT, controller.state.value.phase)
        assertTrue(controller.state.value.error!!.contains("记忆保存失败"))
        assertEquals(listOf(controller.state.value.error), warnings)
        assertEquals(listOf(ReplyPhase.SENT), failures)
        controller.stop(); controller.start(); controller.send(); advanceUntilIdle()
        assertEquals(1, sender.sent.size)
    }

    @Test fun insertingSelectedReplyDoesNotPretendItWasSent() = runTest {
        val sender = Sender()
        val memory = Memory()
        val controller = controller(load = { ReplySession(conversation(), sender) }, memory = memory)
        controller.start(); advanceUntilIdle()
        controller.insert()
        assertEquals(ReplyPhase.INSERTED, controller.state.value.phase)
        assertEquals(listOf("回复"), sender.inserted)
        assertTrue(sender.sent.isEmpty()); assertTrue(memory.saved.isEmpty())
    }
}
