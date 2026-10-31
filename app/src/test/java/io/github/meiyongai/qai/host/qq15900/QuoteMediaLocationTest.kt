package io.github.meiyongai.qai.host.qq15900

import org.junit.Assert.*
import org.junit.Test

class QuoteMediaLocationTest {
    @Test fun quotedCardLookupUsesCardIdentityAndLeavesQuoteImageAddressIntact() {
        val quote=MediaLocation(MediaAddress(2,"group",100),MediaOrigin.MESSAGE).quoted()
        val card=ContentLocation.fromAio(quote).forward(7)
        assertEquals(7L,card.rootId)
        assertEquals(100L,quote.image(7,42).address.msgId)
        assertEquals(7L,card.location.forwardRoot)
        assertEquals(7L,card.location.media(9).image(9,42).address.msgId)
    }
    @Test fun nestedQuotedCardKeepsTheActualForwardRoot() {
        val root=MediaLocation(MediaAddress(2,"group",100),MediaOrigin.FORWARD)
        val content = ContentLocation.fromAio(root).forward(7)
        assertEquals(100L,content.rootId)
        assertEquals(7L,content.parentId)
        assertEquals(100L,content.location.media(9).image(9,42).address.msgId)
    }
    @Test fun twoQuotesOfSameCardShareContentRootButNotImageOccurrences() {
        val a=MediaLocation(MediaAddress(2,"group",100),MediaOrigin.REPLY)
        val b=a.copy(address=a.address.copy(msgId=200))
        assertEquals(ContentLocation.fromAio(a).forward(7),ContentLocation.fromAio(b).forward(7))
        assertNotEquals(a.image(7,42).key,b.image(7,42).key)
    }
    @Test fun quoteDownloadsThroughOccurrenceWithoutChangingOriginalContentId() {
        val occurrence=MediaLocation(MediaAddress(2,"group",100),MediaOrigin.MESSAGE)
        val source=occurrence.quoted().image(7,42)
        assertEquals(100L,source.address.msgId)
        assertEquals(7L,source.contentMessageId)
        assertEquals(42L,source.elementId)
        assertEquals(MediaOrigin.REPLY,source.location.origin)
        assertEquals(MediaOrigin.MESSAGE,occurrence.origin)
    }
    @Test fun sameOriginalInTwoQuotesHasTwoDownloadOccurrences() {
        val a=MediaLocation(MediaAddress(2,"group",100),MediaOrigin.MESSAGE).quoted().image(7,42)
        val b=MediaLocation(MediaAddress(2,"group",200),MediaOrigin.MESSAGE).quoted().image(7,42)
        assertNotEquals(a.key,b.key); assertEquals(a.contentMessageId,b.contentMessageId)
    }
    @Test fun nestedForwardQuoteRetainsOuterRootAndScope() {
        val location=MediaLocation(MediaAddress(2,"group",100),MediaOrigin.FORWARD)
        assertEquals(location,location.quoted())
        assertEquals(100L,location.quoted().scope)
        assertEquals(100L,location.quoted().image(7,42).address.msgId)
    }
}
