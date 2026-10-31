package io.github.meiyongai.qai.domain

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class PromptComposerTest {
    @Test fun quoteBeforeQuestionNeverMergesQuestionIntoQuotedAuthorsBody() {
        val original = message(1, "原作者说明", listOf("old-image"))
        val question = message(100, "").copy(parts = listOf(
            MessagePart.Reply(1, original, "[图片]", "author", includesImage = true),
            MessagePart.Text("图中的反代服务怎么收费？")))
        val plan = ContextPlan.create(conversation(question, listOf(message(99, "无关的新话题"))), 1)
        val prompt = compose(plan).prompt
        assertEquals(listOf("old-image"), plan.selected.map { it.source })
        assertTrue(prompt.indexOf("图中的反代服务怎么收费？") < prompt.indexOf("[引用消息 1,"))
        assertTrue(prompt.contains("[消息自身正文结束]\n[引用消息 1,"))
        assertTrue(prompt.contains("目标消息/引用/图片1，msg_id=1"))
        assertTrue(prompt.contains("[引用消息结束]"))
    }

    @Test fun missingQuotedImageStopsBeforeItCanBecomeAnOrdinaryTextPrompt() {
        val question = message(100, "怎么收费？").let { it.copy(parts = it.parts +
            MessagePart.Reply(1, null, "[图片]", "author", includesImage = true)) }
        val result = runCatching { ContextPlan.create(conversation(question), 8) }
        assertTrue(result.exceptionOrNull()!!.message!!.contains("目标引用的图片正文未能读取"))
    }

    @Test fun loadedTextPreviewIsNotMistakenForTheQuotedPicture() {
        val question = message(100, "怎么收费？").let { it.copy(parts = it.parts +
            MessagePart.Reply(1, message(1, "[图片]"), includesImage = true)) }
        assertTrue(runCatching { ContextPlan.create(conversation(question), 8) }.isFailure)
    }

    private fun message(id: Long, text: String, images: List<String> = emptyList()) = ChatMessage(
        id, "对方", buildList {
            if (text.isNotEmpty()) add(MessagePart.Text(text))
            images.forEach { add(MessagePart.Image(it)) }
        }, id, false, "peer"
    )
    private fun conversation(target: ChatMessage, history: List<ChatMessage> = emptyList()) =
        Conversation(SessionKey("10001", 1, "20002"), "对话", target, history)
    private fun compose(plan: ContextPlan) = PromptComposer.compose(plan, emptyMap(), null, 5, false)

    @Test fun canonicalPartsDoNotMixQuotedTextIntoOwnText() {
        val child = message(2, "别人的话")
        val target = message(1, "").copy(parts = listOf(MessagePart.Text("自己的话"),
            MessagePart.Image("one.jpg"), MessagePart.Reply(2, child), MessagePart.Forward(listOf(child))))
        assertEquals("自己的话", target.text)
        assertEquals(listOf("one.jpg"), target.images)
        assertEquals("改后的话", target.copy(parts = listOf(MessagePart.Text("改后的话"))).text)
    }

    @Test fun targetAndNestedReferenceImagesAreRankedAheadOfHistory() {
        val referenced = message(2, "错误截图", listOf("reply.jpg"))
        val target = message(1, "目标", listOf("target.jpg")).let {
            it.copy(parts = it.parts + MessagePart.Reply(2, referenced))
        }
        val plan = ContextPlan.create(conversation(target, listOf(message(3, "历史", listOf("history.jpg")))), 2)
        assertEquals(listOf("target.jpg", "reply.jpg"), plan.selected.map { it.source })
        assertTrue(compose(plan).prompt.contains("引用消息 2"))
    }

    @Test fun targetSelectionAndAccountOwnerAreExplicit() {
        val target = message(10, "我发的内容").copy(fromSelf = true, senderId = "10001")
        val prompt = compose(ContextPlan.create(conversation(target, listOf(message(2, "对方的话"))), 8)).prompt
        assertTrue(prompt.contains("本次明确选中的目标 msg_id=10"))
        assertTrue(prompt.contains("本人（当前QQ账号） [user_id=10001] [is_self_message=true]"))
        assertTrue(prompt.contains("发送者:对方 [user_id=peer] [is_self_message=false]"))
    }

    @Test fun sameNicknameDoesNotMergeDifferentUsersOrQuotedAuthors() {
        val author = message(1, "原作者的话").copy(sender = "同名", senderId = "uid-author")
        val asker = message(10, "提问内容").copy(sender = "同名", senderId = "uid-asker",
            parts = listOf(MessagePart.Text("提问内容"), MessagePart.Reply(1, author, senderId = "uid-author")))
        val history = listOf(author, author.copy(id = 2, sender = "改过的昵称"))
        val prompt = compose(ContextPlan.create(conversation(asker, history), 8)).prompt
        assertTrue(prompt.contains("发送者:同名 [user_id=uid-asker]"))
        assertTrue(prompt.contains("发送者:同名 [user_id=uid-author]"))
        assertTrue(prompt.contains("发送者:改过的昵称 [user_id=uid-author]"))
        assertTrue(prompt.contains("[引用消息 1, user_id=uid-author]"))
    }

    @Test fun onlySelectedImagesAreResolved() = runBlocking {
        val seen = mutableListOf<String>()
        val c = conversation(message(1, "目标", listOf("a.jpg", "b.jpg"))).copy(
            imageResolver = ImageResolver { seen += it; "/cache/" + it })
        val plan = ContextPlan.create(c, 1)
        assertEquals(listOf("/cache/a.jpg"), c.resolveImages(plan.selected.map { it.source }))
        assertEquals(listOf("a.jpg"), seen)
    }

    @Test fun unselectedImageKeepsItsMediaIdAndOccurrence() {
        val plan = ContextPlan.create(conversation(message(1, "目标", listOf("kept.png", "omitted.png"))), 1)
        val text = compose(plan).prompt
        assertTrue(text.contains("[媒体 img2]（未提供图像内容）"))
        assertTrue(text.contains("img2：未提供图像内容；目标消息/图片2，msg_id=1"))
        assertFalse(text.contains("omitted.png"))
    }

    @Test fun mediaIdentityDoesNotChangeWithUploadRanking() {
        val plan = ContextPlan.create(conversation(message(10, "目标"), listOf(
            message(1, "旧", listOf("old.jpg")), message(2, "新", listOf("new.jpg")))), 8)
            .let { it.copy(selected=it.media.asReversed()) }
        assertEquals(listOf("img2", "img1"), plan.selected.map { it.id })
        val text = compose(plan).prompt
        assertTrue(text.contains("旧 [媒体 img1]"))
        assertTrue(text.contains("新 [媒体 img2]"))
        assertTrue(text.contains("img1：附带图像；历史消息-1/图片1，msg_id=1"))
        assertTrue(text.contains("img2：附带图像；历史消息-2/图片1，msg_id=2"))
    }

    @Test fun unrelatedHistoryDoesNotFillUnusedImageBudget() {
        val plan=ContextPlan.create(conversation(message(10,"你好"),listOf(
            message(1,"风景",listOf("scene.jpg")),message(2,"别的话题",listOf("other.jpg")))),8)
        assertEquals(2,plan.media.size)
        assertTrue(plan.selected.isEmpty())
    }

    @Test fun olderChineseRelevantImageBeatsNewerUnrelatedImage() {
        val plan = ContextPlan.create(conversation(message(10, "请看看错误截图里的登录失败提示"), listOf(
            message(1, "这里是登录失败错误截图", listOf("relevant.jpg")),
            message(2, "普通聊天", listOf("unrelated.jpg")))), 1)
        assertEquals(listOf("relevant.jpg"), plan.selected.map { it.source })
    }

    @Test fun oneImageRetainsEveryMessageOccurrence() {
        val plan = ContextPlan.create(conversation(message(3, "目标", listOf("shared.jpg")),
            listOf(message(1, "历史", listOf("shared.jpg")))), 8)
        assertEquals(1, plan.media.size)
        assertEquals(2, plan.media.single().occurrences.size)
        assertTrue(compose(plan).prompt.contains("历史消息-1/图片1，msg_id=1"))
    }

    @Test fun eightImagesHaveDistinctStableIds() {
        val plan = ContextPlan.create(conversation(message(1, "全部图片", (1..8).map { "image-" + it })), 8)
        assertEquals((1..8).map { "img" + it }, plan.selected.map { it.id })
        plan.media.forEach { assertTrue(compose(plan).prompt.contains("[媒体 " + it.id + "]")) }
    }

    @Test fun deeplyNestedRecordsKeepBodyAndAllMediaMetadata() {
        var nested = message(20, "最深正文")
        for (id in 19 downTo 2) {
            val current = message(id.toLong(), "层级", listOf("level-" + id))
            nested = current.copy(parts = current.parts + MessagePart.Forward(listOf(nested)))
        }
        val target = message(1, "根").copy(parts = listOf(MessagePart.Forward(listOf(nested))))
        val plan = ContextPlan.create(conversation(target), 8)
        assertEquals(18, plan.media.size)
        assertEquals(8, plan.selected.size)
        assertEquals(19, plan.forwardedMessages)
        assertTrue(compose(plan).prompt.contains("最深正文"))
    }

    @Test(expected = IllegalStateException::class) fun cyclesFailExplicitly() {
        val children = mutableListOf<ChatMessage>()
        val root = message(1, "根").copy(parts = listOf(MessagePart.Forward(children)))
        children.add(root)
        ContextPlan.create(conversation(root), 8)
    }

    @Test fun missingReferencedRecordStillRetainsHostExcerptAndIdentity() {
        val target = message(1, "同意").let { it.copy(parts = it.parts + MessagePart.Reply(99, null, "明天十点见", "author")) }
        val text = compose(ContextPlan.create(conversation(target), 8)).prompt
        assertTrue(text.contains("引用消息 99, user_id=author"))
        assertTrue(text.contains("QQ 引用摘要：明天十点见"))
        assertTrue(text.contains("引用完整正文未加载"))
    }

    @Test fun unknownQuoteIdIsNotInvented() {
        val target = message(1, "目标").copy(parts = listOf(MessagePart.Reply(null, null, "原摘要")))
        assertTrue(compose(ContextPlan.create(conversation(target), 8)).prompt.contains("ID 未提供"))
    }

    @Test fun visionDescriptionsAreLabeledWithoutClaimingMainModelHasImages() {
        val plan = ContextPlan.create(conversation(message(1, "看图", listOf("a.jpg"))), 8)
        val text = PromptComposer.compose(plan, mapOf("img1" to "红色小车"), null, 5, true).prompt
        assertTrue(text.contains("红色小车"))
        assertTrue(text.contains("img1：由独立视觉接口描述"))
        assertFalse(text.contains("附带图像"))
    }

    @Test(expected = IllegalStateException::class) fun incompleteVisionDescriptionsFail() {
        val plan = ContextPlan.create(conversation(message(1, "目标", listOf("a.jpg"))), 8)
        PromptComposer.compose(plan, emptyMap(), null, 5, true)
    }

    @Test fun memoryDoesNotRepeatHistoryOrTaskInstructions() {
        val plan = ContextPlan.create(conversation(message(10, "目标内容"), listOf(message(1, "历史内容"))), 8)
        val prepared = compose(plan)
        assertTrue(prepared.memoryPrompt.contains("目标内容"))
        assertFalse(prepared.memoryPrompt.contains("历史内容"))
        assertFalse(prepared.memoryPrompt.contains("媒体索引"))
        assertFalse(prepared.memoryPrompt.contains("本次明确"))
    }

    @Test fun storedMemoryDoesNotContainRequestLocalImageIds() {
        val plan = ContextPlan.create(conversation(message(1, "看图", listOf("a.jpg"))), 8)
        val plain = compose(plan).memoryPrompt
        assertFalse(plain.contains("img1"))
        assertTrue(plain.contains("画面未存入记忆"))
        val described = PromptComposer.compose(plan, mapOf("img1" to "红色小车"), null, 5, true).memoryPrompt
        assertFalse(described.contains("img1"))
        assertTrue(described.contains("红色小车"))
    }

    @Test fun accountIsPartOfSessionIdentity() {
        assertNotEquals(SessionKey("1",1,"peer").storageId, SessionKey("2",1,"peer").storageId)
    }

    @Test fun referenceIndexKeepsForwardAndTimelineNamespacesSeparate() {
        val index = MessageReferenceIndex<ChatMessage> { it.id }
        index.register(null, listOf(message(7, "外部")))
        index.register(100, listOf(message(7, "内部"), message(8, "引用对象")))
        assertEquals("外部", index.resolve(null, listOf(7))!!.text)
        assertEquals("内部", index.resolve(100, listOf(7))!!.text)
        assertEquals("引用对象", index.resolve(100, listOf(99, 8))!!.text)
        assertNull(index.resolve(200, listOf(7)))
    }
}
