package io.github.meiyongai.qai.host.qq15900

import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test

class CardTextTest {
    @Test fun arrayEntriesAreRead() {
        val text = CardText.json(JSONObject("""{"meta":{"detail":{"news":[{"text":"实际内容"},{"text":"第二行"}]}}}"""))
        assertTrue(text.contains("实际内容"))
        assertTrue(text.contains("第二行"))
    }

    @Test fun arbitraryHumanTextFieldsAreReadRecursively() {
        val text = CardText.json(JSONObject("""{"body":{"caption":"任意字段正文","note":"嵌套文字"}}"""))
        assertTrue(text.contains("任意字段正文"))
        assertTrue(text.contains("嵌套文字"))
    }

    @Test(expected = IllegalStateException::class)
    fun emptyCardIsNotAcceptedAsContent() {
        CardText.json(JSONObject("""{"meta":{"detail":{"resid":"opaque-id"}}}"""))
    }
}
