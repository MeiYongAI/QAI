package io.github.meiyongai.qai.host.qq15900

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import io.github.meiyongai.qai.domain.*
import kotlinx.coroutines.*
import java.lang.reflect.Proxy
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class KernelSender(private val contract: Contract, private val activity: Activity,
    private val conversation: Conversation, private val targetItem: Any) : MessageSender {
    override suspend fun send(text: String, quote: Boolean) {
        check(contract.account() == conversation.key.account) { "QQ 账号已切换，请重新打开回复面板" }
        val contact = checkNotNull(contract.getContact.invoke(targetItem))
        val record = checkNotNull(contract.getRecord.invoke(targetItem))
        check(contract.long(record, "msgId") == conversation.target.id) { "选定消息已变化，请重新打开回复面板" }
        check(contract.string(contact,"peerUid") == conversation.key.peer && contract.int(contact,"chatType") == conversation.key.chatType)
        val service=checkNotNull(contract.service.invoke(null)) { "QQ 消息服务尚未就绪" }
        val elements=ArrayList<Any>()
        if(quote) {
            val reply=contract.reply.getConstructor().newInstance()
            contract.set(reply,"replayMsgId",conversation.target.id)
            contract.set(reply,"replayMsgSeq",contract.long(record,"msgSeq"))
            contract.set(reply,"senderUidStr",contract.string(record,"senderUid"))
            contract.set(reply,"sourceMsgText",conversation.target.text)
            contract.set(reply,"sourceMsgIdInRecords",conversation.target.id)
            contract.set(reply,"sourceMsgIsIncPic",conversation.target.images.isNotEmpty())
            elements.add(element(7,"replyElement",reply))
        }
        val segments=QQRichTextParser.parseRichText(text,contract.string(record,"senderUid"),
            contract.long(record,"senderUin"),conversation.target.sender)
        for(segment in segments) {
            val data=contract.text.getConstructor().newInstance()
            when(segment) {
                is QQRichTextParser.RichSegment.Text -> contract.set(data,"content",segment.text)
                is QQRichTextParser.RichSegment.At -> {
                    contract.set(data,"content",segment.displayContent); contract.set(data,"atType",segment.atType)
                    contract.set(data,"atNtUid",segment.uid); contract.set(data,"atUid",segment.uin)
                }
            }
            elements.add(element(1,"textElement",data))
        }
        val id=contract.uniqueId.invoke(service,conversation.key.chatType) as Long
        check(id!=0L) { "QQ 未生成有效消息 ID" }
        try {
            withTimeout(30_000) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val completed = AtomicBoolean(false)
                    continuation.invokeOnCancellation { completed.set(true) }
                    val callback=Proxy.newProxyInstance(contract.loader,arrayOf(contract.callback)) { proxy,method,args ->
                        when(method.name) {
                            "onResult" -> {
                                if(completed.compareAndSet(false, true)) {
                                    val code=args!![0] as Int
                                    if(code==0) continuation.resume(Unit)
                                    else continuation.resumeWithException(IllegalStateException("QQ 发送失败 ($code): ${args[1]}"))
                                }
                                null
                            }
                            "hashCode" -> System.identityHashCode(proxy)
                            "equals" -> proxy===args?.get(0)
                            "toString" -> "QAI SendCallback"
                            else -> error("不支持的回调方法: ${method.name}")
                        }
                    }
                    // No UI fallback: a transport failure never triggers a second send path.
                    try {
                        contract.send.invoke(service,id,contact,elements,HashMap<Int,Any>(),callback)
                    } catch (e: InvocationTargetException) {
                        // The invoked host method may have submitted before throwing.
                        if (completed.compareAndSet(false, true)) continuation.resumeWithException(SendUnconfirmed().also { it.initCause(e.cause) })
                    }
                }
            }
        } catch(e: TimeoutCancellationException) { throw SendUnconfirmed() }
    }
    private fun element(type: Int, field: String, data: Any): Any = contract.element.getConstructor().newInstance().also {
        contract.set(it,"elementType",type); contract.set(it,field,data)
    }
    override fun insert(text: String) {
        check(!activity.isFinishing && !activity.isDestroyed) { "聊天窗口已关闭" }
        check(contract.account()==conversation.key.account) { "QQ 账号已切换" }
        val inputs=mutableListOf<EditText>()
        fun visit(view: View) {
            if(contract.input.isInstance(view) && view is EditText && view.isShown) inputs.add(view)
            if(view is ViewGroup) for(i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        visit(activity.window.decorView)
        check(inputs.size==1) { "无法唯一确定聊天输入框" }
        val input=inputs.single()
        val normalized=QQRichTextParser.normalizeForInputBox(text)
        input.append(if(input.text.isEmpty()) normalized else " $normalized")
        input.setSelection(input.text.length)
    }
}
