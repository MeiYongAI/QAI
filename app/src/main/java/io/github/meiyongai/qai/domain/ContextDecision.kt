package io.github.meiyongai.qai.domain

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.json.JSONObject
import java.io.StringReader

/** Validate consumed fields and evidence; unconsumed JSON members never enter the plan or memory. */
data class ContextDecision(val focus: String,val historyIds: Set<Long>,val mediaIds: Set<String>,val state: String,
    val evidenceIds: Set<Long>) {
    companion object {
        fun parse(raw: String, conversation: Conversation, inventory: ContextPlan,
            stage: ContextDecisionStage = ContextDecisionStage.INITIAL): ContextDecision {
            val evidence=ContextEvidence(conversation,inventory)
            var path="$"
            fun fail(reason: ContextFailureReason): Nothing = throw ContextDecisionFailure(reason,path,stage)
            fun expect(reader: JsonReader, type: JsonToken) {
                val actual=reader.peek()
                if(actual!=type) throw ContextDecisionFailure(ContextFailureReason.INVALID_TYPE,path,stage,type.name,actual.name)
            }
            fun required(present: Boolean, field: String) {
                path=field
                if(!present) fail(ContextFailureReason.MISSING_FIELD)
            }
            var focus: String?=null
            var history: List<String>?=null
            var media: List<String>?=null
            data class Fact(val kind: String,val text: String,val sources: List<String>)
            var facts: List<Fact>?=null
            fun strings(reader: JsonReader): List<String> {
                val base=path
                expect(reader,JsonToken.BEGIN_ARRAY)
                reader.beginArray()
                val result=mutableListOf<String>()
                val seen=mutableSetOf<String>()
                while(reader.hasNext()) {
                    path="$base[${result.size}]"
                    expect(reader,JsonToken.STRING)
                    val value=reader.nextString()
                    if(!seen.add(value)) fail(ContextFailureReason.DUPLICATE_ID)
                    result+=value
                }
                reader.endArray()
                path=base
                return result
            }
            try {
                JsonReader(StringReader(raw)).use { reader ->
                    reader.isLenient=false
                    expect(reader,JsonToken.BEGIN_OBJECT)
                    reader.beginObject()
                    val keys=mutableSetOf<String>()
                    while(reader.hasNext()) {
                        val name=reader.nextName()
                        path=if(name in setOf("focus","history_ids","media_ids","facts")) "$.$name" else "$.unknown"
                        if(!keys.add(name)) fail(ContextFailureReason.DUPLICATE_FIELD)
                        when(name) {
                            "focus" -> { expect(reader,JsonToken.STRING); focus=reader.nextString().trim() }
                            "history_ids" -> history=strings(reader)
                            "media_ids" -> media=strings(reader)
                            "facts" -> {
                                expect(reader,JsonToken.BEGIN_ARRAY)
                                reader.beginArray()
                                facts=buildList { while(reader.hasNext()) {
                                    val base="$.facts[$size]"
                                    path=base; expect(reader,JsonToken.BEGIN_OBJECT)
                                    reader.beginObject()
                                    var kind: String?=null; var text: String?=null; var sources: List<String>?=null
                                    val names=mutableSetOf<String>()
                                    while(reader.hasNext()) {
                                        val field=reader.nextName()
                                        path=if(field in setOf("kind","text","source_ids")) "$base.$field" else "$base.unknown"
                                        if(!names.add(field)) fail(ContextFailureReason.DUPLICATE_FIELD)
                                        when(field) {
                                            "kind" -> { expect(reader,JsonToken.STRING); kind=reader.nextString() }
                                            "text" -> { expect(reader,JsonToken.STRING); text=reader.nextString().trim() }
                                            "source_ids" -> sources=strings(reader)
                                            else -> reader.skipValue()
                                        }
                                    }
                                    reader.endObject()
                                    required(kind!=null,"$base.kind")
                                    if(kind !in setOf("topic","fact","question","agreement")) fail(ContextFailureReason.INVALID_KIND)
                                    required(text!=null,"$base.text")
                                    if(text.isNullOrBlank()) fail(ContextFailureReason.EMPTY_VALUE)
                                    required(sources!=null,"$base.source_ids")
                                    val ids=checkNotNull(sources)
                                    if(ids.isEmpty()) fail(ContextFailureReason.EMPTY_VALUE)
                                    ids.forEachIndexed { index,value ->
                                        path="$base.source_ids[$index]"
                                        if(!value.matches(Regex("m(?:0|[1-9][0-9]*)"))) fail(ContextFailureReason.INVALID_MESSAGE_ID)
                                        if(value !in evidence.sources) fail(ContextFailureReason.UNAVAILABLE_SOURCE_ID)
                                    }
                                    add(Fact(checkNotNull(kind),checkNotNull(text),ids))
                                } }
                                reader.endArray()
                            }
                            else -> reader.skipValue()
                        }
                    }
                    reader.endObject(); path="$"; expect(reader,JsonToken.END_DOCUMENT)
                }
                required(focus!=null,"$.focus")
                if(focus.isNullOrBlank()) fail(ContextFailureReason.EMPTY_VALUE)
                required(facts!=null,"$.facts")
                required(history!=null,"$.history_ids")
                val background=checkNotNull(history).mapIndexed { index,value ->
                    path="$.history_ids[$index]"
                    if(!value.matches(Regex("m(?:0|[1-9][0-9]*)"))) fail(ContextFailureReason.INVALID_MESSAGE_ID)
                    evidence.history[value] ?: fail(ContextFailureReason.UNAVAILABLE_HISTORY_ID)
                }.toSet()
                required(media!=null,"$.media_ids")
                val images=checkNotNull(media).toSet()
                images.forEachIndexed { index,id ->
                    path="$.media_ids[$index]"
                    if(inventory.media.none { it.id==id }) fail(ContextFailureReason.UNAVAILABLE_MEDIA_ID)
                }
                val state=JSONObject().put("focus",focus).put("target_id",conversation.target.id.toString()).put("facts",
                    org.json.JSONArray(checkNotNull(facts).map { fact -> JSONObject().put("kind",fact.kind).put("text",fact.text)
                        .put("source_ids",org.json.JSONArray(fact.sources.map { evidence.sources.getValue(it).toString() })) })).toString()
                return ContextDecision(checkNotNull(focus),background,images,state,
                    checkNotNull(facts).flatMap { it.sources }.map { evidence.sources.getValue(it) }.toSet())
            } catch(error: ContextDecisionFailure) { throw error }
            catch(_: Exception) { fail(ContextFailureReason.INVALID_JSON) }
        }
    }
}
