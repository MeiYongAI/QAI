package io.github.meiyongai.qai.data.network

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.github.meiyongai.qai.domain.CandidateFailureReason
import io.github.meiyongai.qai.domain.CandidateReplies
import io.github.meiyongai.qai.domain.CandidateResponseFailure
import org.json.JSONObject
import java.io.StringReader

/** JSON mode constrains syntax; the application validates the candidate contract. */
internal object CandidateResponse {
    fun format(): JSONObject = JSONObject().put("type", "json_object")

    fun parse(raw: String): List<String> {
        if (raw.isBlank()) throw CandidateResponseFailure(CandidateFailureReason.EMPTY_RESPONSE)
        fun expect(condition: Boolean) {
            if (!condition) throw CandidateResponseFailure(CandidateFailureReason.INVALID_STRUCTURE)
        }
        val candidates = try {
            JsonReader(StringReader(raw)).use { reader ->
                reader.isLenient = false
                expect(reader.peek() == JsonToken.BEGIN_OBJECT)
                reader.beginObject()
                expect(reader.hasNext() && reader.nextName() == "candidates")
                expect(reader.peek() == JsonToken.BEGIN_ARRAY)
                reader.beginArray()
                val values = buildList {
                    while (reader.hasNext()) {
                        expect(reader.peek() == JsonToken.STRING)
                        add(reader.nextString().trim())
                    }
                }
                reader.endArray()
                expect(!reader.hasNext())
                reader.endObject()
                expect(reader.peek() == JsonToken.END_DOCUMENT)
                values
            }
        } catch (error: CandidateResponseFailure) {
            throw error
        } catch (_: Exception) {
            // Do not include provider output in errors or logs.
            throw CandidateResponseFailure(CandidateFailureReason.INVALID_JSON)
        }
        CandidateReplies.validate(candidates)
        return candidates
    }
}
