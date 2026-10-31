package io.github.meiyongai.qai.domain

import java.util.Collections
import java.util.IdentityHashMap

/** One request-scoped media inventory shared by ranking, prompt rendering and HTTP attachments. */
data class MediaOccurrence(val messageId: Long, val sender: String, val location: String, val rootMessageId: Long = messageId)
data class MediaAsset(val id: String, val source: String, val occurrences: List<MediaOccurrence>,val identity: String = source)
data class ContextPlan(
    val conversation: Conversation,
    val media: List<MediaAsset>,
    val selected: List<MediaAsset>,
    val forwardedMessages: Int,
) {
    fun select(ids: Set<String>, maxImages: Int): ContextPlan {
        require(ids.all { id -> media.any { it.id == id } }) { "理解规划选择了不存在的媒体" }
        val required = media.filter { asset -> asset.occurrences.any {
            it.location.startsWith("目标消息") && !it.location.contains("/转发")
        } }
        val chosen = (required + media.filter { it.id in ids }).distinctBy { it.id }
        check(chosen.size <= maxImages) { "本次目标需要的图片超过视觉预算，请调整单次图片预算" }
        return copy(selected=chosen)
    }
    companion object {
        fun create(conversation: Conversation, maxImages: Int): ContextPlan {
            require(maxImages in 1..32)
            data class Ranked(val source: String, val identity: String, val occurrence: MediaOccurrence,
                val priority: Int, val relevance: Int, val recency: Int, val order: Int)
            val targetTerms = TextRelevance.terms(MessageTree.text(conversation.target))
            val entries = mutableListOf<Ranked>()
            var forwards = 0
            val active = Collections.newSetFromMap(IdentityHashMap<ChatMessage, Boolean>())
            fun containsImage(message: ChatMessage): Boolean = message.parts.any { part -> when (part) {
                is MessagePart.Image -> true
                is MessagePart.Reply -> part.resolved?.let(::containsImage) == true
                is MessagePart.Forward -> part.children.any(::containsImage)
                else -> false
            } }
            fun visit(message: ChatMessage, location: String, priority: Int, recency: Int, rootMessageId: Long) {
                check(active.add(message)) { "聊天记录存在循环引用，无法读取" }
                try {
                    val terms = TextRelevance.terms(message.text)
                    val relevance = terms.count(targetTerms::contains)
                    var imageIndex = 0
                    message.parts.forEach { part -> when (part) {
                        is MessagePart.Image -> entries += Ranked(part.sourcePath,part.hash?.let { "content/"+it } ?: part.sourcePath,
                            MediaOccurrence(message.id, message.sender, location + "/图片" + ++imageIndex,rootMessageId),
                            priority, relevance, recency, entries.size)
                        is MessagePart.Reply -> {
                            part.resolved?.let { visit(it, location + "/引用", if (priority > 1) 2 else 1, recency,rootMessageId) }
                            if (priority > 1 && part.includesImage) check(part.resolved?.let(::containsImage) == true) {
                                "目标引用的图片正文未能读取，不能仅用 QQ 的图片摘要生成回复。请打开被引用消息确认图片仍可读取后重试"
                            }
                        }
                        is MessagePart.Forward -> part.children.forEachIndexed { index, child ->
                            forwards++
                            visit(child, location + "/转发" + (index + 1), if (priority > 1) 2 else 1, recency,rootMessageId)
                        }
                        else -> Unit
                    } }
                } finally { active.remove(message) }
            }
            visit(conversation.target, "目标消息", 3, conversation.history.size,conversation.target.id)
            conversation.history.forEachIndexed { index, message -> visit(message, "历史消息-" + (index + 1), 1, index,message.id) }
            val grouped = entries.groupBy { it.source }
            val media = grouped.entries.mapIndexed { index, entry ->
                MediaAsset("img" + (index + 1), entry.key, entry.value.map { it.occurrence },entry.value.first().identity)
            }
            val rank = compareByDescending<Ranked> { it.priority }
                .thenByDescending { it.relevance }.thenByDescending { it.recency }.thenBy { it.order }
            val ranked = grouped.mapValues { (_, occurrences) -> occurrences.sortedWith(rank).first() }
            val selected = media.filter { asset -> ranked.getValue(asset.source).let { it.priority > 1 || it.relevance > 0 } }
                .sortedWith { a, b -> rank.compare(ranked.getValue(a.source), ranked.getValue(b.source)) }
                .take(maxImages)
            return ContextPlan(conversation, media, selected, forwards)
        }
    }
}

internal object TextRelevance {
    // Chinese has no spaces: overlapping 2/3-character terms retain phrases across different sentences.
    fun terms(text: String): Set<String> = buildSet {
        Regex("[\\p{IsHan}]+|[a-z0-9_]{2,}").findAll(text.lowercase()).forEach { match ->
            val token = match.value
            if (Character.UnicodeScript.of(token.codePointAt(0)) == Character.UnicodeScript.HAN) {
                for (size in 2..3) if (token.length >= size) addAll(token.windowed(size))
            } else add(token)
        }
        removeAll(setOf("这个", "那个", "刚才", "一下"))
    }
}

internal object MessageTree {
    fun text(message: ChatMessage): String = buildString {
        val active = Collections.newSetFromMap(IdentityHashMap<ChatMessage, Boolean>())
        fun visit(node: ChatMessage) {
            check(active.add(node)) { "聊天记录存在循环引用，无法读取" }
            try {
                node.parts.forEach { part -> when (part) {
                    is MessagePart.Text -> append(part.value).append(' ')
                    is MessagePart.Reply -> {
                        append(part.excerpt).append(' ')
                        part.resolved?.let(::visit)
                    }
                    is MessagePart.Forward -> part.children.forEach(::visit)
                    else -> Unit
                } }
            } finally { active.remove(node) }
        }
        visit(message)
    }
}
