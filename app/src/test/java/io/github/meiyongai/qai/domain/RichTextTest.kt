package io.github.meiyongai.qai.domain

import org.junit.Assert.*
import org.junit.Test

class RichTextTest {
    @Test fun pronounsRemainOrdinaryText() {
        assertEquals(listOf(QQRichTextParser.RichSegment.Text("@他 你好")),
            QQRichTextParser.parseRichText("@他 你好", "uid", 123, "小明"))
    }
    @Test(expected = IllegalArgumentException::class)
    fun overflowingAccountCannotBecomeZero() {
        QQRichTextParser.parseRichText("[CQ:at,qq=9999999999999999999999999]")
    }
    @Test fun inputConversionPreservesMentionIdentity() {
        assertEquals("@123 @456 ", QQRichTextParser.normalizeForInputBox("[CQ:at,qq=123][CQ:at,qq=456]"))
    }
}
