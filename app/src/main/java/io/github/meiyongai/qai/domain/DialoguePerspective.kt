package io.github.meiyongai.qai.domain

import org.json.JSONArray
import org.json.JSONObject

/** QQ UID and numeric UIN are distinct namespaces, never compared with each other or a nickname. */
data class ChatIdentity(val userId: String = "", val uin: String = "") {
    fun matches(other: ChatIdentity): Boolean = when {
        userId.isNotBlank() && other.userId.isNotBlank() -> userId == other.userId
        uin.isNotBlank() && other.uin.isNotBlank() -> uin == other.uin
        else -> false
    }
}

/** Native @ metadata accompanies the text at its original position. type=1: all, type=2: user. */
data class MessageMention(val type: Int, val target: ChatIdentity = ChatIdentity()) {
    init { require(type != 0) }
}

/** Shared factual perspective for planning, drafting and saved evidence; it does not guess an addressee. */
internal object DialoguePerspective {
    const val rules =
        "回复身份、原文说话人、原文交谈对象是三件事。用户主动选择消息，只表示希望参与回复，不证明原话是对本人说的。\n" +
        "原文中的“我/我的”默认以本条说话人为基准，文本明确转述或引语须按被转述者理解；引用摘要、引用正文、转发子消息各有自己的说话人，不能继承外层作者或回复身份。\n" +
        "原文中的“你/你的”须结合该条的 @ 对象、引用作者和对话承接判断；@ 和引用是关系证据，引用作者也可能只是讨论对象，不等于唯一收件人。\n" +
        "群聊中没有明确对象时保留未知，不默认“你”指本人。@全体是面向群体，不是单独对本人说；嵌套内容的 @ 不视为外层消息在 @ 本人。\n" +
        "若 A 正在对 B 说话，本人是参与讨论的第三人，可以自然接话，但不能冒充 B、认领 B 的经历、关系、承诺或把 A 的第一人称移给本人。\n" +
        "昵称相同不代表同一人；user_id 和 uin 分属两种标识，只在相同字段内比较。身份或对象不明时不编造对应关系。\n"

    const val factRules =
        "整理 focus、facts 或记忆时使用明确的说话人及交谈对象，以姓名和身份标识描述第三人称事实；" +
        "不要把原话中的我/你原样搬成无主语的事实，也不要把第三人的经历或约定写成本人的。" +
        "对象无法确认时保留不确定，不补成本人；历史摘要中的归属也须与本次原文核对。\n"

    private fun identity(value: ChatIdentity) = JSONObject()
        .put("user_id",value.userId).put("uin",value.uin)

    fun conversation(conversation: Conversation) = JSONObject()
        .put("chat_kind",if(conversation.key.chatType == 2) "group" else "private")
        .put("reply_as",identity(conversation.self))
        .put("selection_means","request_to_participate")
        .put("selection_proves_addressed_to_self",false)
        .put("target_is_self_message",conversation.target.fromSelf)

    fun mention(mention: MessageMention, self: ChatIdentity): JSONObject = identity(mention.target)
        .put("native_type",mention.type)
        .put("kind",when(mention.type) { 1 -> "everyone"; 2 -> "user"; else -> "other" })
        .put("is_self",if(mention.type == 2) knownSelf(mention.target,self) else JSONObject.NULL)

    private fun knownSelf(person: ChatIdentity, self: ChatIdentity): Any = when {
        person.userId.isNotBlank() && self.userId.isNotBlank() -> person.userId == self.userId
        person.uin.isNotBlank() && self.uin.isNotBlank() -> person.uin == self.uin
        else -> JSONObject.NULL
    }

    fun message(message: ChatMessage, self: ChatIdentity): JSONObject {
        val mentions = message.parts.filterIsInstance<MessagePart.Text>().mapNotNull { it.mention }
        val quotes = message.parts.filterIsInstance<MessagePart.Reply>().map { reply ->
            val author = reply.resolved?.let { ChatIdentity(it.senderId,it.senderUin) }
                ?: ChatIdentity(reply.senderId)
            identity(author).put("is_self",reply.resolved?.fromSelf ?: knownSelf(author,self))
                .put("relation","quoted_author")
        }
        return JSONObject().put("first_person_speaker",identity(ChatIdentity(message.senderId,message.senderUin)))
            .put("mentions",JSONArray(mentions.map { mention(it,self) }))
            .put("quoted_authors",JSONArray(quotes))
            .put("addressee_status",if(mentions.isEmpty() && quotes.isEmpty()) "not_explicit"
                else "infer_from_local_evidence")
    }
}
