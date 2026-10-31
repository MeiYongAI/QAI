package io.github.meiyongai.qai.domain

import org.junit.Assert.*
import org.junit.Test

class ContextMemoryTest {
    private val key = SessionKey("account", 2, "chat")
    private fun message(id: Long, text: String, self: Boolean = false) =
        ChatMessage(id, "昵称", listOf(MessagePart.Text(text)), id, self, if (self) "account" else "peer")
    private fun plan(target: ChatMessage, history: List<ChatMessage> = emptyList()) =
        ContextPlan.create(Conversation(key, "群聊", target, history), 8)
    private fun evidence(message: ChatMessage) = PromptComposer.compose(plan(message), emptyMap(), null, 2, false).memoryPrompt
    private fun memory(vararg turns: MemoryTurn) = MemorySnapshot(key.storageId, "revision", "", turns.toList())

    @Test fun visibleEvidenceAndConfirmedReplyAreReferencedWithoutDuplicatingTheirText() {
        val question = message(1, "反代截图中的计费规则")
        val reply = message(2, "这部分需要看服务商的说明", true)
        val saved = memory(MemoryTurn(1, evidence(question), reply.text, 1))
        val composed = PromptComposer.compose(plan(message(3, "接着讨论"), listOf(question, reply)), emptyMap(), saved, 2, false)
        assertEquals(1, composed.usage.reusedEvidence)
        assertEquals(1, composed.usage.reusedReplies)
        assertEquals(1, Regex("反代截图中的计费规则").findAll(composed.prompt).count())
        assertEquals(1, Regex("这部分需要看服务商的说明").findAll(composed.prompt).count())
        assertTrue(composed.prompt.contains("原文见聊天背景 msg_id=1"))
        assertTrue(composed.prompt.contains("本人已确认发送的回复"))
    }

    @Test fun recentTurnsRemainAndOnlyRelevantOlderTurnsAreRecalledInChronology() {
        val saved = memory(
            MemoryTurn(1, "反代服务套餐计费规则", "套餐说明在图片里", 1),
            MemoryTurn(2, "周末的晚饭", "吃面", 2),
            MemoryTurn(3, "今天的天气", "下雨", 3),
            MemoryTurn(4, "最近的闲聊甲", "最近回复甲", 4),
            MemoryTurn(5, "最近的闲聊乙", "最近回复乙", 5))
        val composed = PromptComposer.compose(plan(message(10, "反代服务计费规则是什么")), emptyMap(), saved, 2, false)
        assertEquals(3, composed.usage.memoryTurns)
        assertEquals(1, composed.usage.recalledTurns)
        assertTrue(composed.prompt.contains("套餐说明在图片里"))
        assertFalse(composed.prompt.contains("周末的晚饭"))
        assertFalse(composed.prompt.contains("今天的天气"))
        assertTrue(composed.prompt.indexOf("套餐说明") < composed.prompt.indexOf("最近回复甲"))
        assertTrue(composed.prompt.indexOf("最近回复甲") < composed.prompt.indexOf("最近回复乙"))
    }

    @Test fun sameWordsWithDifferentAuthorAreNotTreatedAsVisibleEvidenceOrOwnReply() {
        val old = message(1, "相同的话")
        val changed = old.copy(senderId = "other")
        val saved = memory(MemoryTurn(1, evidence(old), "别人的回复", 1))
        val composed = PromptComposer.compose(plan(message(10, "新问题"), listOf(changed, message(2, "别人的回复"))), emptyMap(), saved, 2, false)
        assertEquals(0, composed.usage.reusedEvidence)
        assertEquals(0, composed.usage.reusedReplies)
    }

    @Test(expected = IllegalArgumentException::class) fun memoryCannotCrossAccountOrConversation() {
        PromptComposer.compose(plan(message(1, "问题")), emptyMap(),
            MemorySnapshot(SessionKey("other", 2, "chat").storageId, "revision", "其他账号摘要", emptyList()), 2, false)
    }

    @Test fun targetMetadataFollowsBackgroundAndMemoryPromptContainsOnlyTargetEvidence() {
        val composed = PromptComposer.compose(plan(message(2, "新目标"), listOf(message(1, "背景原文"))), emptyMap(), null, 2, false)
        assertTrue(composed.prompt.indexOf("背景原文") < composed.prompt.indexOf("本次明确选中的目标"))
        assertFalse(composed.memoryPrompt.contains("背景原文"))
        assertTrue(composed.memoryPrompt.contains("新目标"))
        assertEquals(1, composed.usage.historyMessages)
    }
}
