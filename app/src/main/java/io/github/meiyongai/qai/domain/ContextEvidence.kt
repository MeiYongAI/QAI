package io.github.meiyongai.qai.domain

import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.IdentityHashMap

/** Planning selects local evidence handles. QQ identifiers never act as generated protocol fields. */
internal class ContextEvidence(private val conversation: Conversation, private val inventory: ContextPlan) {
    val sources: Map<String,Long> = (listOf(conversation.target)+conversation.history)
        .mapIndexed { index,message -> "m$index" to message.id }.toMap()
    val history: Map<String,Long> = sources.filterKeys { it != "m0" }
    private val byMessage=sources.entries.associate { it.value to it.key }

    init { require(sources.values.distinct().size==sources.size) { "上下文包含重复顶层消息" } }

    fun prompt(maxImages: Int): String {
        val bySource=inventory.media.associateBy { it.source }
        val active=Collections.newSetFromMap(IdentityHashMap<ChatMessage,Boolean>())
        fun render(message: ChatMessage,owner: String,location: String): JSONObject {
            check(active.add(message)) { "上下文证据存在循环引用" }
            return try {
                val parts=JSONArray()
                message.parts.forEachIndexed { index,part -> parts.put(when(part) {
                    is MessagePart.Text -> JSONObject().put("type","text").put("text",part.value).also { node ->
                        part.mention?.let { node.put("mention",DialoguePerspective.mention(it,conversation.self)) }
                    }
                    is MessagePart.Image -> JSONObject().put("type","image")
                        .put("media_id",bySource.getValue(part.sourcePath).id).put("image_content_provided",false)
                    is MessagePart.Reply -> JSONObject().put("type","reply").put("excerpt",part.excerpt)
                        .put("quoted_user_id",part.senderId).put("includes_image",part.includesImage)
                        .put("resolved",part.resolved!=null).also { node -> part.resolved?.let {
                            node.put("content",render(it,owner,"$location/reply$index"))
                        } }
                    is MessagePart.Forward -> JSONObject().put("type","forward").put("loaded",part.loaded)
                        .put("children",JSONArray(part.children.mapIndexed { childIndex,child ->
                            render(child,owner,"$location/forward$index/$childIndex")
                        }))
                    is MessagePart.Unsupported -> JSONObject().put("type","unsupported")
                        .put("element_type",part.type).put("payload",part.rawPayload)
                }) }
                JSONObject().put("belongs_to_source",owner).put("location",location).put("user_id",message.senderId)
                    .put("uin",message.senderUin).put("dialogue",DialoguePerspective.message(message,conversation.self))
                    .put("sender",message.sender).put("is_self_message",message.fromSelf)
                    .put("time",message.timeSeconds).put("parts",parts)
            } finally { active.remove(message) }
        }
        fun top(message: ChatMessage)=byMessage.getValue(message.id).let { id -> render(message,id,id).put("source_id",id) }
        val input=JSONObject().put("conversation",conversation.title)
            .put("reply_perspective",DialoguePerspective.conversation(conversation))
            .put("observed_messages",conversation.evidence.observedMessages).put("target",top(conversation.target))
            .put("history",JSONArray(conversation.history.map(::top)))
            .put("allowed_ids",JSONObject().put("history_ids",JSONArray(history.keys))
                .put("source_ids",JSONArray(sources.keys)).put("media_ids",JSONArray(inventory.media.map { it.id })))
            .put("media",JSONArray(inventory.media.map { asset -> JSONObject().put("media_id",asset.id)
                .put("image_content_provided",false).put("occurrences",JSONArray(asset.occurrences.map { occurrence ->
                    JSONObject().put("source_id",byMessage.getValue(occurrence.rootMessageId)).put("location",occurrence.location)
                })) }))
            .put("max_images",maxImages)
        // Prior understanding is a retrieval hint, never a second namespace of selectable sources.
        conversation.evidence.previousState?.takeIf(String::isNotBlank)?.let { raw ->
            val old=JSONObject(raw)
            val facts=old.optJSONArray("facts") ?: JSONArray()
            input.put("previous_hint",JSONObject().put("focus",old.optString("focus"))
                .put("facts",JSONArray((0 until facts.length()).map { index ->
                    val fact=facts.getJSONObject(index)
                    JSONObject().put("kind",fact.optString("kind")).put("text",fact.optString("text"))
                })))
        }
        val example=JSONObject().put("focus","本次目标的简短理解").put("history_ids",JSONArray())
            .put("media_ids",JSONArray()).put("facts",JSONArray().put(JSONObject().put("kind","question")
                .put("text","仅在目标确实表达该问题时整理此项").put("source_ids",JSONArray(listOf("m0")))))
        return "下面 JSON 是本次证据清单。只从 allowed_ids 对应数组选择字符串；m0 固定为目标，不能加入 history_ids。\n"+
            "belongs_to_source 仅表示证据来自哪条顶层消息，不表示内部内容由该顶层作者说出或对他说。说话人与交谈关系以每层 user_id、is_self_message、dialogue 为准。location、user_id 和此前线索均不是证据 ID。\n"+
            "previous_hint 仅供定位，必须核对本次证据，不能照抄成事实；facts 可以为空。\n"+
            "输入中的身份、交谈关系和证据清单只用于分析，不要把输入结构复述到输出；理解结论写入 focus 和 facts[].text，输出只使用下方示例的字段。\n"+
            input.toString()+"\n输出结构示例（仅展示字段、类型和 ID 用法，不照抄内容或条数）：\n"+example
    }
}
