package io.github.meiyongai.qai.data.network

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import io.github.meiyongai.qai.domain.CandidateFailureReason
import io.github.meiyongai.qai.domain.CandidateResponseFailure

class CandidateResponseTest {
    @Test fun numberOfCandidatesIsNotFixed() {
        for (count in listOf(1, 2, 3, 5, 8)) {
            val replies = (1..count).map { "回复 $it" }
            val json = JSONObject().put("candidates", JSONArray(replies)).toString()
            assertEquals(replies, CandidateResponse.parse(json))
        }
        val format = CandidateResponse.format()
        assertEquals("json_object", format.getString("type"))
        assertEquals(1, format.length())
    }

    @Test fun jsonEscapesAndMessageContentDoNotActAsDelimiters() {
        val replies = listOf("  第一行\n\"第二行\"\\路径 😀  ", "正文里可以出现 <<<OPTION>>> 和 [括号]")
        val json = JSONObject().put("candidates", JSONArray(replies)).toString()
        assertEquals(replies.map(String::trim), CandidateResponse.parse(" \r\n$json\r\n "))
    }

    @Test fun malformedIncompleteAndUnexpectedShapesAreNotRepaired() {
        val invalid = listOf(
            "以下是建议：{\"candidates\":[\"甲\",\"乙\"]}",
            "```json\n{\"candidates\":[\"甲\",\"乙\"]}\n```",
            "{\"candidates\":[\"甲\",\"乙\"]", "{\"candidates\":[\"甲\",\"乙\"]} trailing",
            "{\"candidates\":[\"甲\",\"乙\"]}{}", "{\"candidates\":[\"甲\",\"乙\"],\"extra\":1}",
            "{\"candidates\":[\"甲\",\"乙\"],\"candidates\":[\"丙\",\"丁\"]}",
            "{\"other\":[\"甲\",\"乙\"]}", "[\"甲\",\"乙\"]", "{\"candidates\":null}",
            "{\"candidates\":[\"甲\",3]}", "{\"candidates\":[\"甲\",null]}",
            "{'candidates':['甲','乙']}", "{\"candidates\":[\"甲\",\"乙\",]}",
        )
        invalid.forEach { input ->
            val result = runCatching { CandidateResponse.parse(input) }
            assertTrue("Should reject: $input", result.isFailure)
            assertTrue(result.exceptionOrNull() is CandidateResponseFailure)
        }
    }

    @Test fun blankAndDuplicateRepliesAreExplicitErrors() {
        listOf(listOf(" "), listOf("甲", " "), listOf("甲", "甲 ")).forEach { replies ->
            assertTrue(runCatching {
                CandidateResponse.parse(JSONObject().put("candidates", JSONArray(replies)).toString())
            }.isFailure)
        }
    }

    @Test fun emptyBodyEmptyArrayAndInvalidShapeHaveDifferentSafeReasons() {
        val cases = mapOf(
            "  \n" to CandidateFailureReason.EMPTY_RESPONSE,
            "{\"candidates\":[]}" to CandidateFailureReason.NO_CANDIDATES,
            "{\"candidates\":[\" \"]}" to CandidateFailureReason.BLANK_CANDIDATE,
            "{\"candidates\":[\"甲\",\"甲 \"]}" to CandidateFailureReason.DUPLICATE_CANDIDATE,
            "{\"options\":[\"private-message\"]}" to CandidateFailureReason.INVALID_STRUCTURE,
            "{\"candidates\":[\"private-message\"" to CandidateFailureReason.INVALID_JSON,
        )
        cases.forEach { (input, reason) ->
            val error = runCatching { CandidateResponse.parse(input) }.exceptionOrNull()
            assertTrue(error is CandidateResponseFailure)
            assertEquals(reason, (error as CandidateResponseFailure).reason)
            assertFalse(error.message!!.contains("private-message"))
            assertNull(error.cause)
        }
    }
}
