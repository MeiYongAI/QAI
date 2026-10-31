package io.github.meiyongai.qai.host.qq15900

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicLong

/** Read-only content operations, verified against QQ 15900's own callers. */
internal class KernelContent(private val contract: Contract) {
    private val cache = PictureCache(contract::get)
    private fun service() = checkNotNull(contract.service.invoke(null)) { "QQ 消息服务尚未就绪" }

    suspend fun messagesByIds(contact: Any, ids: List<Long>): List<Any> =
        messages(ContentQueryOperation.BY_ID) { callback -> contract.getMsgsByMsgId.invoke(service(), contact, ArrayList(ids), callback) }

    suspend fun replySource(contact: Any, replyMessageId: Long, sourceSequence: Long): List<Any> =
        messages(ContentQueryOperation.REFERENCE) { callback -> contract.getSourceOfReplyMsg.invoke(service(), contact, replyMessageId, sourceSequence, callback) }

    suspend fun forwardReplySource(contact: Any, rootId: Long, replyMessageId: Long): List<Any> =
        messages(ContentQueryOperation.FORWARD_REFERENCE) { callback ->
            contract.getSourceOfReplyMsgV2.invoke(service(), contact, rootId, replyMessageId, callback)
        }

    suspend fun legacyReplySource(contact: Any, clientSequence: Long, time: Long): List<Any> =
        messages(ContentQueryOperation.LEGACY_REFERENCE) { callback ->
            contract.getMsgByClientSeqAndTime.invoke(service(), contact, clientSequence, time, callback)
        }

    suspend fun quotedForward(contact: Any, reply: Any): List<Any> =
        messages(ContentQueryOperation.QUOTED_FORWARD) { callback ->
            contract.getReplyMultiFwdReferenceMsg.invoke(service(), contact, reply, callback)
        }

    private suspend fun messages(operation: ContentQueryOperation, callbackType: Class<*> = contract.msgCallback,
        submit: (Any) -> Unit): List<Any> = withContext(Dispatchers.IO) {
        val request = nextRequest.incrementAndGet()
        fun event(value: String) { Log.i("QAI", "ContentRead request=$request route=$operation $value") }
        event("event=submit")
        try {
            val records = awaitMessageQuery<Any>(timeoutFailure = { ContentQueryTimeout(operation, request) }) { complete ->
                val callback = Proxy.newProxyInstance(contract.loader, arrayOf(callbackType)) { proxy, method, args ->
                    when (method.name) {
                        "equals" -> proxy === args?.get(0)
                        "hashCode" -> System.identityHashCode(proxy)
                        "toString" -> "QAI ContentCallback"
                        "onResult" -> {
                            complete(runCatching {
                                val code = args!![0] as Int
                                event("event=callback resultCode=$code count=${(args[2] as? List<*>)?.size ?: 0}")
                                if(code != 0) throw ContentQueryFailure(operation,code,request)
                                (args[2] as List<*>).map { value -> checkNotNull(value).also {
                                    check(contract.record.isInstance(it)) { "QQ 内容查询返回了非消息记录" }
                                } }
                            })
                            null
                        }
                        else -> error("未知内容回调: " + method.name)
                    }
                }
                submit(callback)
            }
            event("event=complete count=${records.size}")
            records
        } catch (error: Exception) {
            event("event=${if(error is CancellationException) "cancelled" else "failed"} exception=${error.javaClass.simpleName}")
            throw error
        }
    }

    suspend fun picture(source: MediaSource, pic: Any): String = withContext(Dispatchers.IO) {
        val trace = MediaTrace { Log.i("QAI", it) }
        trace.event("event=resolve origin=${source.location.origin} chatType=${source.address.chatType} " +
            "rootDiffers=${source.address.msgId != source.contentMessageId}")
        try {
            resolvePicture(source, pic, trace)
        } catch (error: Exception) {
            trace.event("event=resolve_failed exception=${error.javaClass.simpleName}")
            throw error
        }
    }

    private suspend fun resolvePicture(source: MediaSource, pic: Any, trace: MediaTrace): String {
        cache.path(pic)?.let {
            trace.event("event=cache_hit cache=element")
            return it
        }
        val service = service()
        // sourcePath may be null even when QQ has a file under its native cache path.
        for ((downloadType, size) in listOf(1 to 0, 2 to 720, 2 to 0, 2 to 198)) {
            val info = contract.mediaPathInfo.getConstructor().newInstance()
            contract.set(info, "elementType", 2)
            contract.set(info, "elementSubType", contract.int(pic, "picSubType"))
            for (name in listOf("md5HexStr", "fileName", "fileUuid", "isInApplicationDataPath"))
                contract.set(info, name, contract.get(pic, name))
            contract.set(info, "importRichMediaContext", if (downloadType == 2) contract.get(pic, "importRichMediaContext") else null)
            contract.set(info, "downloadType", downloadType)
            contract.set(info, "thumbSize", size)
            contract.set(info, "needCreate", false)
            val path = contract.assembleMediaPath.invoke(service, info) as String?
            if (readableImage(path)) {
                trace.event("event=cache_hit cache=native downloadType=$downloadType thumbSize=$size")
                return checkNotNull(path)
            }
        }

        trace.event("event=cache_miss")
        return MediaDownload(KernelMediaTransport(contract, service), trace).read(source)
    }

    suspend fun forwarded(contact: Any, rootId: Long, parentId: Long): List<Any> =
        messages(ContentQueryOperation.FORWARD, contract.multiCallback) { callback ->
            contract.getMultiMsg.invoke(service(), contact, rootId, parentId, callback)
        }.also { check(it.isNotEmpty()) { "QQ 未返回聊天记录正文，不能用卡片预览替代" } }

    private companion object { val nextRequest = AtomicLong() }

}
