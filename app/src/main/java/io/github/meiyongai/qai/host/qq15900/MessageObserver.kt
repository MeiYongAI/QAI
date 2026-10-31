package io.github.meiyongai.qai.host.qq15900

import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.meiyongai.qai.data.conversation.ConversationStore
import io.github.meiyongai.qai.data.conversation.RecordedMessage
import io.github.meiyongai.qai.data.memory.SessionMemoryManager
import io.github.meiyongai.qai.domain.SessionKey
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.lang.reflect.Proxy
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/** Receive only. No AI request or send action is reachable from this observer. */
internal class MessageObserver(private val module: XposedModule, private val contract: Contract,
    private val store: ConversationStore) : AutoCloseable {
    private sealed interface Event {
        data class Messages(val key: SessionKey,val title: String,val records: List<RecordedMessage>) : Event
        data class Recall(val key: SessionKey,val id: Long) : Event
        data class Barrier(val complete: CompletableDeferred<Unit>) : Event
    }
    private val codec=RecordCodec(contract)
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val events=Channel<Event>(Channel.UNLIMITED)
    private val handler=Handler(Looper.getMainLooper())
    private val hooks=java.util.concurrent.CopyOnWriteArrayList<HookHandle>()
    private val aioMethods=ConcurrentHashMap.newKeySet<Method>()
    private data class AioIdentity(val session: SessionKey,val messageId: Long,val location: MediaLocation)
    private val imported=ConcurrentHashMap.newKeySet<AioIdentity>()
    private var clearSubscription: AutoCloseable?=null
    private val base=contract.type("com.tencent.qqnt.kernel.api.impl.BaseService")
    private val native=base.getMethod("getService")
    private val listeners=base.getDeclaredMethod("getListenersMap").apply { isAccessible=true }
    private val content=base.getDeclaredMethod("getContent").apply { isAccessible=true }
    private val sessionContent=contract.type("com.tencent.qqnt.kernel.api.impl.sg")
    private val sessionId=sessionContent.getMethod("d")
    private val serviceAccount=sessionContent.getDeclaredField("b").apply { isAccessible=true }
    @Volatile private var binding: Binding?=null
    @Volatile private var closed=false
    private data class Binding(val service: Any,val native: Any,val account: String,val proxy: Any)

    fun install() {
        scope.launch {
            var persistenceFailure: Exception?=null
            for(event in events) try { when(event) {
                is Event.Messages -> store.upsert(event.key,event.title,event.records)
                is Event.Recall -> store.recall(event.key,event.id)
                is Event.Barrier -> {
                    val failure=persistenceFailure
                    if(failure==null) event.complete.complete(Unit) else event.complete.completeExceptionally(
                        IllegalStateException("会话消息保存失败，不能使用不完整资料生成回复",failure))
                    persistenceFailure=null
                    Unit
                }
            } } catch(e: CancellationException) { throw e }
            catch(e: Exception) {
                persistenceFailure=e
                if(event is Event.Messages) imported.removeAll { identity ->
                    identity.session==event.key && event.records.any { it.id==identity.messageId }
                }
                Log.e("QAI","Conversation event persistence failed",e)
            }
        }
        try {
            clearSubscription=SessionMemoryManager.onCleared { imported.clear() }
            hooks += module.hook(contract.getListApi).intercept { chain ->
                val result=chain.proceed()
                if(result != null) try {
                    val method=result.javaClass.getMethod("u")
                    if(aioMethods.add(method)) {
                        hooks += module.hook(method).intercept { listChain ->
                            val value=listChain.proceed()
                            try { captureAio((value as List<*>).filterNotNull()) } catch(e: Exception) { report(e) }
                            value
                        }
                    }
                } catch(e: Exception) { report(e) }
                result
            }
            hooks += module.hook(contract.type("com.tencent.qqnt.kernel.api.impl.KernelServiceImpl").getMethod("getMsgService")).intercept { chain ->
                val result=chain.proceed()
                if(result != null) schedule(result)
                result
            }
            hooks += module.hook(contract.type("com.tencent.qqnt.kernel.api.impl.KernelServiceImpl").getDeclaredMethod("initService")).intercept { chain ->
                val result=chain.proceed()
                handler.post { try { reconcileCurrent() } catch(e: Exception) { report(e) } }
                result
            }
            hooks += module.hook(base.getMethod("setService",Any::class.java)).intercept { chain ->
                if(chain.thisObject === binding?.service) detach()
                val result=chain.proceed()
                chain.thisObject?.takeIf(contract.msgService::isInstance)?.let(::schedule)
                result
            }
            hooks += module.hook(base.getMethod("clear")).intercept { chain ->
                if(chain.thisObject === binding?.service) detach()
                chain.proceed()
            }
            hooks += module.hook(sessionContent.getMethod("f",String::class.java)).intercept { chain ->
                try {
                    val old=binding
                    if(old != null && content.invoke(old.service) === chain.thisObject) detach()
                } catch(e: Exception) { report(e) }
                val result=chain.proceed()
                handler.post { try { reconcileCurrent() } catch(e: Exception) { report(e) } }
                result
            }
            reconcileCurrent()
        } catch(e: Exception) { close(); throw e }
    }
    private fun reconcileCurrent() {
        if(closed) return
        val service=contract.service.invoke(null)
        if(service == null) { detach(); Log.i("QAI","Conversation observer awaiting QQ service lifecycle") }
        else bind(service)
    }
    private fun schedule(service: Any) {
        if(closed) return
        handler.post { if(!closed) try { bind(service) } catch(e: Exception) { report(e) } }
    }
    @Synchronized private fun bind(service: Any) {
        if(closed) return
        val backend=native.invoke(service)
        val ctx=checkNotNull(content.invoke(service))
        val owner=serviceAccount.get(ctx) as String?
        if(backend == null || sessionId.invoke(ctx) == null || owner.isNullOrBlank() || owner != contract.account()) {
            if(binding?.service === service) detach()
            return
        }
        val old=binding
        if(old?.service === service && old.native === backend && old.account == owner &&
            (listeners.invoke(service) as Map<*,*>).containsKey(old.proxy)) return
        detach()
        val proxy=Proxy.newProxyInstance(contract.loader,arrayOf(contract.msgListener)) { self,method,args ->
            when(method.name) {
                "equals" -> self === args?.get(0)
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "QAI ConversationObserver"
                else -> {
                    try {
                        if(binding?.proxy === self && contract.account() == owner && native.invoke(service) === backend) {
                            when(method.name) {
                                "onRecvMsg","onMsgInfoListUpdate" -> capture(owner,(args!![0] as List<*>).filterNotNull())
                                "onMsgRecall" -> {
                                    val type=args!![0] as Int
                                    if(type in 1..2) enqueue(Event.Recall(SessionKey(owner,type,args[1] as String),args[2] as Long))
                                }
                            }
                        }
                    } catch(e: Exception) { report(e) }
                    null
                }
            }
        }
        val next=Binding(service,backend,owner,proxy)
        binding=next
        try {
            contract.addListener.invoke(service,proxy)
            check((listeners.invoke(service) as Map<*,*>).containsKey(proxy)) { "QQ 未注册会话监听，消息服务尚未就绪" }
            Log.i("QAI","Conversation observer registered with native QQ service")
        } catch(e: Exception) { detach(); throw e }
    }
    private fun capture(account: String, records: List<Any>) {
        records.filter { contract.int(it,"chatType") in 1..2 && contract.long(it,"msgId") != 0L }.groupBy {
            SessionKey(account,contract.int(it,"chatType"),contract.string(it,"peerUid"),contract.string(it,"guildId"))
        }.forEach { (key,values) -> enqueue(Event.Messages(key,contract.string(values.last(),"peerName").ifBlank { key.peer },values.map(codec::encode))) }
    }
    private fun captureAio(items: List<Any>) {
        val account=contract.account()
        val batches=linkedMapOf<SessionKey,MutableList<RecordedMessage>>()
        val titles=mutableMapOf<SessionKey,String>()
        for(item in items.filter(contract.item::isInstance)) {
            val record=checkNotNull(contract.getRecord.invoke(item))
            if(contract.int(record,"chatType") !in 1..2 || contract.long(record,"msgId")==0L) continue
            val location=codec.locationOfItem(item)
            // A forward's children are not ordinary timeline records, even if IDs collide.
            if(location.scope != null) continue
            val key=SessionKey(account,contract.int(record,"chatType"),contract.string(record,"peerUid"),contract.string(record,"guildId"))
            val identity=AioIdentity(key,contract.long(record,"msgId"),location)
            if(identity in imported) continue
            val snapshot=codec.encodeItem(item)
            if(imported.add(identity)) {
                batches.getOrPut(key) { mutableListOf() } += snapshot
                titles[key]=contract.string(record,"peerName").ifBlank { key.peer }
            }
        }
        batches.forEach { (key,records) -> enqueue(Event.Messages(key,titles.getValue(key),records)) }
    }
    suspend fun flush() {
        val complete=CompletableDeferred<Unit>()
        events.send(Event.Barrier(complete)); complete.await()
    }
    private fun enqueue(event: Event) { check(events.trySend(event).isSuccess) { "会话事件队列已关闭" } }
    @Synchronized private fun detach() {
        val old=binding ?: return
        binding=null
        try { contract.removeListener.invoke(old.service,old.proxy) } catch(e: Exception) { report(e) }
    }
    override fun close() {
        closed=true
        clearSubscription?.close(); clearSubscription=null
        hooks.asReversed().forEach { it.unhook() }; hooks.clear()
        detach(); events.close(); scope.cancel()
    }
    private fun report(e: Exception) { Log.e("QAI","Conversation observer failed",e) }
}
