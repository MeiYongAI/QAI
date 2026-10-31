package io.github.meiyongai.qai.host.qq15900

import com.google.gson.Gson
import org.json.JSONObject
import io.github.meiyongai.qai.data.conversation.RecordedMessage

/** Copy at the host boundary so updates cannot mutate an in-flight or persisted snapshot. */
internal class RecordCodec(private val contract: Contract) {
    private val gson = Gson()
    fun locationOfItem(item: Any): MediaLocation {
        val record=checkNotNull(contract.getRecord.invoke(item))
        val origin=when {
            contract.forwardRoot.invoke(item)!=null -> MediaOrigin.FORWARD
            contract.replySource.invoke(item)!=null -> MediaOrigin.REPLY
            else -> MediaOrigin.MESSAGE
        }
        return MediaLocation(MediaAddress(contract.mediaChatType.invoke(item) as Int,contract.mediaPeerUid.invoke(item) as String,
            contract.mediaMsgId.invoke(item) as Long,contract.string(record,"guildId")),origin)
    }
    fun encodeItem(item: Any): RecordedMessage = encode(checkNotNull(contract.getRecord.invoke(item)),locationOfItem(item),
        if(contract.replyItem.isInstance(item)) contract.getReplyRecord.invoke(item) else null)
    fun encode(record: Any, location: MediaLocation? = null, cachedReply: Any? = null): RecordedMessage {
        check(contract.record.isInstance(record))
        val elements = (contract.get(record,"elements") as List<*>).filterNotNull()
        fun has(name: String) = elements.any { contract.get(it,name) != null }
        val text = elements.joinToString(" ") { e ->
            val plain = contract.get(e,"textElement")
            val quote = contract.get(e,"replyElement")
            when {
                plain != null -> contract.string(plain,"content")
                quote != null -> (contract.get(quote,"sourceMsgText") as String?).orEmpty()
                else -> ""
            }
        }
        val flags = (if(has("picElement")) 1 else 0) or (if(has("pttElement")) 2 else 0) or
            (if(listOf("arkElement","structMsgElement","structLongMsgElement","multiForwardMsgElement").any(::has)) 4 else 0) or
            (if(elements.isNotEmpty() && elements.all { contract.get(it,"faceElement") != null || contract.get(it,"marketFaceElement") != null }) 8 else 0)
        val payload=JSONObject().put("record",JSONObject(gson.toJson(record,contract.record)))
        if(location != null) payload.put("media",JSONObject(gson.toJson(location)))
        if(cachedReply != null) payload.put("reply_record",JSONObject(gson.toJson(cachedReply,contract.record)))
        return RecordedMessage(contract.long(record,"msgId"),contract.long(record,"msgSeq"),contract.long(record,"msgTime"),
            contract.string(record,"senderUid"),text,payload.toString(),flags)
    }
    fun decode(record: RecordedMessage): Any = gson.fromJson(JSONObject(record.payload).getJSONObject("record").toString(),contract.record)
    fun location(record: RecordedMessage): MediaLocation? = JSONObject(record.payload).optJSONObject("media")?.let {
        gson.fromJson(it.toString(),MediaLocation::class.java)
    }
    fun cachedReply(record: RecordedMessage): Any? = JSONObject(record.payload).optJSONObject("reply_record")?.let {
        gson.fromJson(it.toString(),contract.record)
    }
    fun encodeRecords(records: List<Any>): String = org.json.JSONArray(records.map { JSONObject(gson.toJson(it,contract.record)) }).toString()
    fun decodeRecords(payload: String): List<Any> {
        val records=org.json.JSONArray(payload)
        return (0 until records.length()).map { gson.fromJson(records.getJSONObject(it).toString(),contract.record) }
    }
}
