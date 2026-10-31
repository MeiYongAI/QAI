package io.github.meiyongai.qai.host.qq15900

import io.github.meiyongai.qai.domain.*
import org.junit.Assert.*
import org.junit.Test

class MessageTextReaderTest {
    private data class TextElement(val content: String, val atType: Int, val atNtUid: String?, val atUid: Long)
    private val reader = MessageTextReader { value, name ->
        val element = value as TextElement
        when(name) {
            "content" -> element.content
            "atType" -> element.atType
            "atNtUid" -> element.atNtUid
            "atUid" -> element.atUid
            else -> error(name)
        }
    }

    @Test fun nativeMentionKeepsRecipientAndVisibleTextAcrossSnapshotDecode() {
        val native=TextElement("@同名 ",2,"uid-B",200)
        val restored=com.google.gson.Gson().fromJson(com.google.gson.Gson().toJson(native),TextElement::class.java)
        val text=reader.read(restored)
        assertEquals("@同名 ",text.value)
        assertEquals(MessageMention(2,ChatIdentity("uid-B","200")),text.mention)
    }

    @Test fun manuallyTypedAtSignDoesNotAcquireARecipient() {
        assertNull(reader.read(TextElement("@同名 我找你",0,null,0)).mention)
    }

    @Test fun legacyNumericMentionKeepsUinWithoutInventingUid() {
        val mention=reader.read(TextElement("@同名 ",2,null,200)).mention!!
        assertEquals("",mention.target.userId)
        assertEquals("200",mention.target.uin)
    }

    @Test fun everyoneAndUnknownKindsRemainDistinctFromIndividualMentions() {
        assertEquals(1,reader.read(TextElement("@全体成员",1,null,0)).mention!!.type)
        val other=reader.read(TextElement("@角色",7,null,0)).mention!!
        assertEquals(7,other.type)
        assertEquals(ChatIdentity(),other.target)
    }
}
