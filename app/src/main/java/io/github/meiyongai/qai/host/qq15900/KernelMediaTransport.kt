package io.github.meiyongai.qai.host.qq15900

import java.lang.reflect.Proxy

/** Reflection is limited to the QQ 15900 wire DTOs; routing and completion policy live outside it. */
internal class KernelMediaTransport(private val contract: Contract, private val service: Any) : MediaTransport {
    override fun subscribe(listener: (Result<MediaDownloadEvent>) -> Unit): AutoCloseable {
        val base=contract.type("com.tencent.qqnt.kernel.api.impl.BaseService")
        check(base.getMethod("getService").invoke(service) != null) { "QQ 原生图片服务尚未就绪" }
        val proxy = Proxy.newProxyInstance(contract.loader, arrayOf(contract.msgListener)) { self, method, args ->
            when (method.name) {
                "equals" -> self === args?.get(0)
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "QAI MediaDownloadListener"
                "onRichMediaDownloadComplete" -> {
                    // QQ declares this notification nullable and ignores null itself.
                    args?.get(0)?.let { info ->
                        listener(runCatching {
                            MediaDownloadEvent(
                                contract.long(info, "msgId"), contract.long(info, "msgElementId"),
                                contract.int(info, "fileDownType"), contract.int(info, "trasferStatus"),
                                contract.get(info, "filePath") as String?, contract.long(info, "fileErrCode"),
                                contract.long(info, "fileSrvErrCode"),
                            )
                        })
                    }
                    null
                }
                else -> null
            }
        }
        contract.addListener.invoke(service, proxy)
        val registered=base.getDeclaredMethod("getListenersMap").apply { isAccessible=true }.invoke(service) as Map<*,*>
        check(registered.containsKey(proxy)) { "QQ 图片监听未注册，消息服务尚未就绪" }
        return AutoCloseable { contract.removeListener.invoke(service, proxy) }
    }

    override fun request(source: MediaSource) {
        val request = contract.mediaRequest.getConstructor().newInstance()
        contract.set(request, "msgId", source.address.msgId)
        contract.set(request, "elementId", source.elementId)
        contract.set(request, "peerUid", source.address.peerUid)
        contract.set(request, "chatType", source.address.chatType)
        contract.set(request, "downloadType", 1)
        contract.set(request, "thumbSize", 0)
        contract.getMedia.invoke(service, request)
    }
}
