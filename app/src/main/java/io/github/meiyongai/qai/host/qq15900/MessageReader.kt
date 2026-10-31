package io.github.meiyongai.qai.host.qq15900

import android.util.Log
import io.github.meiyongai.qai.data.conversation.ConversationStore
import io.github.meiyongai.qai.data.conversation.MediaLibrary
import io.github.meiyongai.qai.data.conversation.RecordedMessage
import io.github.meiyongai.qai.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import kotlin.coroutines.coroutineContext

class MessageReader(private val contract: Contract, private val store: ConversationStore, private val media: MediaLibrary,
    private val awaitObserved: suspend () -> Unit) {
    private val content = KernelContent(contract)
    private val codec = RecordCodec(contract)
    private val textReader = MessageTextReader(contract::get)
    private data class PendingImage(val source: MediaSource, val picture: Any)
    private data class LocatedRecord(val record: Any, val location: MediaLocation, val cachedReply: Any? = null,
        val contentLocation: ContentLocation = ContentLocation.fromAio(location))

    private fun located(item: Any): LocatedRecord {
        val snapshot=codec.encodeItem(item)
        return LocatedRecord(codec.decode(snapshot),checkNotNull(codec.location(snapshot)),codec.cachedReply(snapshot))
    }

    private fun contact(location: ContentLocation): Any = contract.contact.getConstructor(
        Int::class.javaPrimitiveType, String::class.java, String::class.java,
    ).newInstance(location.chatType, location.peerUid, location.guildId)

    fun selection(item: Any): MessageSelection {
        val record = checkNotNull(contract.getRecord.invoke(item))
        return MessageSelection(SessionKey(contract.account(), contract.int(record, "chatType"),
            contract.string(record, "peerUid"), contract.string(record, "guildId")), contract.long(record, "msgId"))
    }

    suspend fun read(selected: MessageSelection, policy: HistoryPolicy, component: Any, item: Any): Conversation {
        check(selection(item) == selected) { "用户选定的消息或账号已变化，请重新选择消息" }
        val record = checkNotNull(contract.getRecord.invoke(item))
        val key = selected.key
        val self = contract.currentIdentity()
        check(self.uin == key.account) { "QQ 账号已切换，请重新选择消息" }
        val runtime = checkNotNull(contract.getContext.invoke(component)) { "当前会话环境不可用" }
        val listApi = checkNotNull(contract.getListApi.invoke(runtime))
        val all = (contract.getMessages.invoke(listApi) as List<*>).map { checkNotNull(it) }.filter { contract.item.isInstance(it) }
        val index = all.indexOfFirst { contract.long(checkNotNull(contract.getRecord.invoke(it)),"msgId") == contract.long(record,"msgId") }
        check(index >= 0) { "目标消息已不在当前会话列表" }
        val targetRecord = located(item)
        val targetRoot = targetRecord.contentLocation.forwardRoot
        val forwardedWindow=if(targetRoot != null) all.map(::located)
            .filter { it.contentLocation == targetRecord.contentLocation } else emptyList()
        val targetSnapshot = codec.encode(targetRecord.record,targetRecord.location,targetRecord.cachedReply)
        val title = contract.string(record,"peerName").ifBlank { key.peer }
        val displaySender = (contract.getSender.invoke(item) as CharSequence).toString()
        val fromSelf = contract.isFromSelf.invoke(item) as Boolean
        return withContext(Dispatchers.IO) {
            awaitObserved()
            check(contract.account()==key.account) { "QQ 账号已切换，请重新选择消息" }
            store.upsert(key,title,if(targetRoot==null) listOf(targetSnapshot) else emptyList())
            check(!store.isRecalled(key,targetRoot ?: selected.messageId)) { "目标消息已撤回，请重新选择消息" }
            val window = store.window(key,targetSnapshot,policy)
            val backgroundRecords = (window.recalled + window.recent).distinctBy { it.id }
                .sortedWith(compareBy<RecordedMessage> { it.time }.thenBy { it.sequence })
                .map { saved -> storedRecord(key,saved) }.let { records ->
                    if(targetRoot==null) records else forwardedWindow.takeWhile { contract.long(it.record,"msgId")!=selected.messageId }.takeLast(policy.count)
                }
            val reader = ReadSession(key, self, listOf(targetRecord) + forwardedWindow + backgroundRecords)
            val target = reader.parse(targetRecord,emptySet()).copy(sender=displaySender,fromSelf=fromSelf)
            val background = backgroundRecords.map { reader.parse(it,emptySet(),expand=false) }
            check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
            Log.i("QAI", "Content indexed: imageOccurrences=${reader.indexedImageCount}, uniqueImages=${reader.uniqueImageCount}, forwardedRecords=${reader.forwardedCount}")
            reader.reportReferences()
            Conversation(
                key,
                title,
                target,
                background,
                ImageResolver { sourcePath -> reader.resolveImage(sourcePath) },
                evidence = ConversationEvidence(window.revision,window.observedCount,window.recalled.map { it.id }.toSet(),
                    window.state.takeIf { targetRoot==null },forwardScope=targetRoot),
                expandHistory = { ids ->
                    backgroundRecords.filter { contract.long(it.record,"msgId") in ids }.map { reader.parse(it,emptySet()) }
                },
                self = self,
            )
        }
    }
    private fun storedRecord(key: SessionKey, saved: RecordedMessage): LocatedRecord {
        val record=codec.decode(saved)
        return LocatedRecord(record,codec.location(saved) ?: MediaLocation(
            MediaAddress(key.chatType,key.peer,contract.long(record,"msgId"),key.guild),MediaOrigin.MESSAGE),codec.cachedReply(saved))
    }

    private fun elements(record: Any): List<Any> =
        (contract.get(record,"elements") as List<*>).map { checkNotNull(it) }

    private fun isForward(element: Any): Boolean {
        if (contract.get(element,"multiForwardMsgElement") != null) return true
        val ark = contract.get(element,"arkElement")
        if (ark != null && JSONObject(contract.string(ark,"bytesData")).optString("app") == "com.tencent.multimsg") return true
        val struct = contract.get(element,"structMsgElement") ?: return false
        val xml = contract.get(struct,"xmlContent") as String? ?: return false
        return Regex("""serviceID\s*=\s*["']35["']""").containsMatchIn(xml)
    }

    private fun hasForwardType(record: Any) =
        contract.int(record,"msgType") == 11 && contract.int(record,"subMsgType") == 7

    private fun isForwardRecord(located: LocatedRecord) =
        hasForwardType(located.record) || elements(located.record).any(::isForward)

    private inner class ReadSession(val key: SessionKey, val self: ChatIdentity, records: List<LocatedRecord>) {
        private val index = MessageReferenceIndex<LocatedRecord> { contract.long(it.record, "msgId") }.apply {
            records.groupBy { it.contentLocation.forwardRoot }.forEach { (scope, values) -> register(scope, values) }
        }
        private val forwardLocations = records.map { it.contentLocation }.filter { it.forwardRoot != null }
            .associateBy { checkNotNull(it.forwardRoot) }.toMutableMap()
        private val nativeContact = contract.contact.getConstructor(
            Int::class.javaPrimitiveType, String::class.java, String::class.java,
        ).newInstance(key.chatType, key.peer, key.guild)
        private fun nativeRecord(record: Any) = storedRecord(key,codec.encode(record))
        private fun sameConversation(located: LocatedRecord): Boolean = with(located.record) {
            contract.int(this, "chatType") == key.chatType && contract.string(this, "peerUid") == key.peer &&
                contract.string(this, "guildId") == key.guild
        }
        private val references = ReferenceResolver(index,
            idOf = { contract.long(it.record, "msgId") },
            sequenceOf = { contract.long(it.record, "msgSeq") },
            senderOf = { contract.string(it.record, "senderUid") },
            inConversation = ::sameConversation,
            byIds = { ids ->
                check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
                content.messagesByIds(nativeContact, ids).map(::nativeRecord).also {
                    check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
                }
            },
            bySource = { replyId, seq ->
                check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
                content.replySource(nativeContact, replyId, seq).map(::nativeRecord).also {
                    check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
                }
            },
            byForward = { root, replyId ->
                check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
                val location = forwardLocations.getValue(root)
                content.forwardReplySource(contact(location),root,replyId).map {
                    LocatedRecord(it,location.media(contract.long(it,"msgId")),contentLocation=location)
                }.also { check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" } }
            },
            byLegacy = { legacy ->
                check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
                content.legacyReplySource(nativeContact,legacy.clientSequence,legacy.time).map(::nativeRecord).also {
                    check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
                }
            },
            clientSequenceOf = { contract.long(it.record,"clientSeq") },
            timeOf = { contract.long(it.record,"msgTime") },
            stored = { reference -> store.find(key,reference.ids,reference.sequence).map { storedRecord(key,it) } },
        )
        private val replySources = ReplySourceResolver(references, ::isForwardRecord) { location: ContentLocation, reply: Any ->
            check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
            val returned = content.quotedForward(contact(location),reply)
            check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
            // This API resolves the exact ReplyElement into an openable card. QQ uses the first result.
            // Bind this result to the submitted quote, not to the preview's local ID or the timeline.
            val card = checkNotNull(returned.firstOrNull()) { "QQ 未返回被引用的聊天记录卡片" }
            LocatedRecord(card,location.media(contract.long(card,"msgId")),contentLocation=location).also {
                check(isForwardRecord(it)) { "QQ 引用聊天记录定位返回了非卡片内容" }
            }
        }
        // QQ's U2()/records are quote-local display sources, not ordinary history or forward children.
        private fun attachedSources(parent: LocatedRecord) =
            (listOfNotNull(parent.cachedReply) + (contract.get(parent.record,"records") as List<*>).filterNotNull())
                .map { LocatedRecord(it,parent.location.quoted(),contentLocation=parent.contentLocation) }
        var indexedImageCount = 0
        var forwardedCount = 0
        private val loadedImages = mutableMapOf<String, String>()
        private val pendingImages = mutableMapOf<String, PendingImage>()
        val uniqueImageCount: Int get() = pendingImages.size

        fun reportReferences() {
            Log.i("QAI", "References ready: loaded=" + references.loaded + ", fetched=" + references.fetched +
                ", missing=" + references.missing)
        }

        suspend fun resolveImage(sourcePath: String): String {
            check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
            loadedImages[sourcePath]?.let { return it }
            val pending = checkNotNull(pendingImages[sourcePath]) { "图片不属于本次消息快照" }
            val identity = imageHash(pending.picture)?.let { "content/"+it } ?: pending.source.key
            val path = media.resolve(key,identity) { content.picture(pending.source, pending.picture) }
            check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
            loadedImages[sourcePath] = path
            return path
        }

        private fun image(located: LocatedRecord, element: Any, pic: Any): MessagePart.Image {
            indexedImageCount++
            val source = located.location.image(contract.long(located.record, "msgId"), contract.long(element, "elementId"))
            pendingImages.putIfAbsent(source.key, PendingImage(source, pic))
            return MessagePart.Image(source.key, imageHash(pic))
        }

        private fun imageHash(pic: Any): String? =
            listOf("md5HexStr", "fileUuid")
                .firstNotNullOfOrNull { name -> (contract.get(pic, name) as String?)?.takeIf(String::isNotBlank)?.let { name+"/"+it } }

        private fun replyReference(reply: Any) = ReplyReference(listOf(
            (contract.get(reply, "sourceMsgIdInRecords") as Long?) ?: 0L,
            contract.long(reply, "replayMsgId"),
        ).filter { it != 0L }.distinct(),
            (contract.get(reply, "replayMsgSeq") as Long?)?.takeIf { it > 0 },
            (contract.get(reply, "senderUidStr") as String?).orEmpty(),
            if ((contract.get(reply,"replayMsgSeq") as Long?) == 0L) {
                val clientSeq = contract.get(reply,"replyMsgClientSeq") as Long?
                val time = contract.get(reply,"replyMsgTime") as Long?
                if (clientSeq != null && time != null) LegacyReply(clientSeq,time) else null
            } else null)

        private fun replyHasImage(reply: Any): Boolean = contract.get(reply, "sourceMsgIsIncPic") == true ||
            (contract.get(reply, "sourceMsgTextElems") as List<*>?)?.any { it != null && contract.get(it, "picElem") != null } == true

        private fun rawPayload(element: Any): String = element.toString()

        private suspend fun readForward(located: LocatedRecord, ancestors: Set<Pair<Long?,Long>>,
            expand: Boolean): MessagePart.Forward {
            coroutineContext.ensureActive()
            check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
            val address = located.contentLocation.forward(contract.long(located.record,"msgId"))
            val root = address.rootId
            forwardLocations[root] = address.location
            // MsgRecord.records is also a quote cache; it is not proof of loaded forward content.
            val children = (if(expand) codec.decodeRecords(store.forward(key,root,address.parentId) {
                val records = content.forwarded(contact(address.location),root,address.parentId)
                check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
                codec.encodeRecords(records)
            }) else emptyList()).map {
                LocatedRecord(it,address.location.media(contract.long(it,"msgId")),contentLocation=address.location)
            }
            coroutineContext.ensureActive()
            check(contract.account() == key.account) { "QQ 账号已切换，请重新选择消息" }
            forwardedCount += children.size
            index.register(root,children)
            return MessagePart.Forward(children.map { parse(it,ancestors,expand) },loaded=expand)
        }

        suspend fun parse(located: LocatedRecord, ancestors: Set<Pair<Long?, Long>>, expand: Boolean = true): ChatMessage {
            coroutineContext.ensureActive()
            val record = located.record
            val location = located.location
            val scope = located.contentLocation.forwardRoot
            val id = contract.long(record,"msgId")
            check((scope to id) !in ancestors) { "聊天记录存在循环引用，无法完整读取" }
            val parts = mutableListOf<MessagePart>()
            if (hasForwardType(record)) {
                parts += readForward(located,ancestors + (scope to id),expand)
            } else for ((elementIndex, e) in elements(record).withIndex()) {
                val plain = contract.get(e,"textElement")
                val pic = contract.get(e,"picElement")
                val voice = contract.get(e,"pttElement")
                val face = contract.get(e,"faceElement")
                val market = contract.get(e,"marketFaceElement")
                val reply = contract.get(e,"replyElement")
                val ark = contract.get(e,"arkElement")
                val struct = contract.get(e,"structMsgElement")
                val longMsg = contract.get(e,"structLongMsgElement")
                val file = contract.get(e,"fileElement")
                val arkData = if (ark != null) JSONObject(contract.string(ark,"bytesData")) else null
                val xml = if (struct != null) contract.get(struct,"xmlContent") as String? else null
                when {
                    isForward(e) -> parts += readForward(located,ancestors + (scope to id),expand)
                    plain != null -> parts += textReader.read(plain)
                    pic != null -> parts += image(located, e, pic)
                    voice != null -> {
                        val transcript = (contract.get(voice,"text") as String?).orEmpty()
                        if (transcript.isNotBlank()) parts += MessagePart.Text(transcript)
                        else parts += MessagePart.Unsupported(contract.int(e,"elementType"), rawPayload(e))
                    }
                    face != null -> parts += MessagePart.Text((contract.get(face,"faceText") as String?).orEmpty().ifBlank { "[表情]" })
                    market != null -> parts += MessagePart.Text("[表情包: ${contract.get(market,"faceName")}]")
                    reply != null -> {
                        val reference = replyReference(reply)
                        val referenced = replySources.resolve(located.contentLocation,id,elementIndex,reference,reply,expand,
                            attachedSources(located))
                        val targetId = referenced?.let { contract.long(it.record, "msgId") } ?: reference.ids.firstOrNull()
                        val resolved = referenced?.takeUnless { scope == null && store.isRecalled(key,contract.long(it.record,"msgId")) }?.let {
                            // QQ downloads a quoted image using the quoting occurrence's effective address.
                            // Do not mutate the canonical original record or leak this edge into other quotes.
                            val edgeLocation = location.quoted()
                            parse(it.copy(location=edgeLocation), ancestors + (scope to id),expand)
                        }
                        parts += MessagePart.Reply(targetId, resolved,
                            (contract.get(reply, "sourceMsgText") as String?).orEmpty(),
                            reference.sender, includesImage = replyHasImage(reply))
                    }
                    arkData != null -> parts += MessagePart.Text(CardText.json(arkData))
                    struct != null -> parts += MessagePart.Text(cardXml(checkNotNull(xml) { "QQ 结构卡片正文为空" }))
                    longMsg != null -> parts += MessagePart.Text(cardXml(
                        checkNotNull(contract.get(longMsg, "xmlContent") as String?) { "QQ 长消息正文为空" }))
                    file != null -> parts += MessagePart.Text("[文件: ${contract.string(file,"fileName")}]")
                    contract.get(e,"videoElement") != null -> parts += MessagePart.Unsupported(contract.int(e,"elementType"), rawPayload(e))
                    else -> parts += MessagePart.Unsupported(contract.int(e,"elementType"), rawPayload(e))
                }
            }
            val sender = listOf("sendMemberName","sendRemarkName","sendNickName").map { contract.get(record,it) as String? }
                .firstOrNull { !it.isNullOrBlank() } ?: contract.string(record,"senderUid")
            return ChatMessage(id, sender, parts, contract.long(record,"msgTime"),
                self.matches(ChatIdentity(contract.string(record,"senderUid"),
                    contract.long(record,"senderUin").takeIf { it > 0 }?.toString().orEmpty())),
                senderId = contract.string(record,"senderUid"),
                senderUin = contract.long(record,"senderUin").takeIf { it > 0 }?.toString().orEmpty())
        }
    }
    private fun cardXml(raw: String): String {
        check(raw.isNotBlank()) { "卡片正文为空，未向 AI 提交占位符" }
        val parser=XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(raw))
        val texts=linkedSetOf<String>()
        while(parser.eventType!=XmlPullParser.END_DOCUMENT) {
            if(parser.eventType==XmlPullParser.DOCDECL) error("卡片包含不支持的 DTD")
            if(parser.eventType==XmlPullParser.START_TAG) {
                for (index in 0 until parser.attributeCount) {
                    parser.getAttributeValue(index)?.trim()?.takeIf(String::isNotBlank)?.let(texts::add)
                }
            }
            if(parser.eventType==XmlPullParser.TEXT && !parser.text.isBlank()) texts.add(parser.text.trim())
            parser.nextToken()
        }
        check(texts.isNotEmpty()) { "卡片没有可读取的文字" }
        return "[卡片: ${texts.joinToString(" / ")}]"
    }
}
