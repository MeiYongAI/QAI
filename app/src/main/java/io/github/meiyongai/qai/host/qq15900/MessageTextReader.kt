package io.github.meiyongai.qai.host.qq15900

import io.github.meiyongai.qai.domain.ChatIdentity
import io.github.meiyongai.qai.domain.MessageMention
import io.github.meiyongai.qai.domain.MessagePart

/** Preserve native mention identity; a typed @nickname is not an authenticated QQ mention. */
internal class MessageTextReader(private val field: (Any,String) -> Any?) {
    fun read(element: Any): MessagePart.Text {
        val type = field(element,"atType") as Int
        val mention = if(type == 0) null else MessageMention(type,ChatIdentity(
            (field(element,"atNtUid") as String?).orEmpty(),
            (field(element,"atUid") as Long).takeIf { it > 0 }?.toString().orEmpty(),
        ))
        return MessagePart.Text(field(element,"content") as String,mention)
    }
}
