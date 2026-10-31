package io.github.meiyongai.qai.host.qq15900

import java.lang.reflect.Field
import java.util.concurrent.ConcurrentHashMap

/** All names here are from QQ 9.3.55/15900. Missing members are errors, never searched by position. */
class Contract(val loader: ClassLoader) {
    val item = type("com.tencent.mobileqq.aio.msg.AIOMsgItem")
    val component = type("com.tencent.mobileqq.aio.msglist.holder.component.BaseContentComponent")
    val menu = type("com.tencent.qqnt.aio.menu.ui.e")
    val contact = type("com.tencent.qqnt.kernelpublic.nativeinterface.Contact")
    val record = type("com.tencent.qqnt.kernel.nativeinterface.MsgRecord")
    val element = type("com.tencent.qqnt.kernel.nativeinterface.MsgElement")
    val text = type("com.tencent.qqnt.kernel.nativeinterface.TextElement")
    val reply = type("com.tencent.qqnt.kernel.nativeinterface.ReplyElement")
    val callback = type("com.tencent.qqnt.kernel.nativeinterface.IOperateCallback")
    val msgService = type("com.tencent.qqnt.kernel.api.ad")
    val mobileQQ = type("mqq.app.MobileQQ")
    val runtime = type("mqq.app.AppRuntime")
    val getRecord = item.getMethod("getMsgRecord")
    val replyItem = type("com.tencent.mobileqq.aio.msg.ae")
    val getReplyRecord = replyItem.getMethod("U2")
    val mediaChatType = item.getMethod("B0")
    val mediaMsgId = item.getMethod("C0")
    val mediaPeerUid = item.getMethod("D0")
    val forwardRoot = item.getMethod("E0")
    val replySource = item.getMethod("w0")
    val getContact = item.getMethod("D")
    val getSender = item.getMethod("H0")
    val isFromSelf = item.getMethod("X0")
    val input = type("com.tencent.mobileqq.aio.input.edit.AIOEditText")
    val menuIdentifier = menu.getMethod("c")
    val getItem = component.getMethod("l2")
    val getView = component.getMethod("R1")
    val getContext = component.getMethod("getMAIOContext\$sdk_debug")
    val getListApi = type("com.tencent.aio.runtime.AIOContextImpl").getMethod("p")
    val getMessages = type("com.tencent.aio.api.list.IListUIOperationApi").getMethod("u")
    val service = type("com.tencent.qqnt.msg.f").getMethod("f")
    val uniqueId = msgService.getMethod("generateMsgUniqueId", Int::class.javaPrimitiveType)
    val send = msgService.getMethod("sendMsg", Long::class.javaPrimitiveType, contact, ArrayList::class.java,
        HashMap::class.java, callback)
    val multiCallback = type("com.tencent.qqnt.kernel.nativeinterface.IGetMultiMsgCallback")
    val msgCallback = type("com.tencent.qqnt.kernel.nativeinterface.IMsgOperateCallback")
    val getMsgsByMsgId = msgService.getMethod("getMsgsByMsgId", contact, ArrayList::class.java, msgCallback)
    val getSourceOfReplyMsg = msgService.getMethod("getSourceOfReplyMsg", contact,
        Long::class.javaPrimitiveType, Long::class.javaPrimitiveType, msgCallback)
    val getSourceOfReplyMsgV2 = msgService.getMethod("getSourceOfReplyMsgV2", contact,
        Long::class.javaPrimitiveType, Long::class.javaPrimitiveType, msgCallback)
    val getMsgByClientSeqAndTime = msgService.getMethod("getMsgByClientSeqAndTime", contact,
        Long::class.javaPrimitiveType, Long::class.javaPrimitiveType, msgCallback)
    val getReplyMultiFwdReferenceMsg = msgService.getMethod("getReplyMultiFwdReferenceMsg", contact, reply, msgCallback)
    val getMultiMsg = msgService.getMethod("getMultiMsg", contact, Long::class.javaPrimitiveType,
        Long::class.javaPrimitiveType, multiCallback)
    val mediaRequest = type("com.tencent.qqnt.kernel.nativeinterface.RichMediaElementGetReq")
    val mediaPathInfo = type("com.tencent.qqnt.kernel.nativeinterface.RichMediaFilePathInfo")
    val msgListener = type("com.tencent.qqnt.kernel.nativeinterface.IKernelMsgListener")
    val assembleMediaPath = msgService.getMethod("assembleMobileQQRichMediaFilePath", mediaPathInfo)
    val getMedia = msgService.getMethod("getRichMediaElement", mediaRequest)
    val addListener = msgService.getMethod("addMsgListener", msgListener)
    val removeListener = msgService.getMethod("removeMsgListener", msgListener)
    private val fields = ConcurrentHashMap<Pair<Class<*>, String>, Field>()

    init {
        for (name in listOf("msgId","msgSeq","msgTime","senderUin")) check(record.getField(name).type == Long::class.javaPrimitiveType)
        for (name in listOf("chatType","sendType")) check(record.getField(name).type == Int::class.javaPrimitiveType)
        for (name in listOf("peerUid","peerName","guildId","senderUid")) check(record.getField(name).type == String::class.java)
        check(text.getField("atUid").type == Long::class.javaPrimitiveType)
        check(contact.getField("peerUid").type == String::class.java)
        check(contact.getField("guildId").type == String::class.java)
        check(contact.getField("chatType").type == Int::class.javaPrimitiveType)
        for (name in listOf("b","c","g","h","k")) menu.getMethod(name)
        component.getMethod("d2")
    }
    fun type(name: String): Class<*> = loader.loadClass(name)
    fun field(obj: Any, name: String): Field = fields.getOrPut(obj.javaClass to name) { obj.javaClass.getField(name) }
    fun get(obj: Any, name: String): Any? = field(obj,name).get(obj)
    fun string(obj: Any, name: String): String = field(obj,name).get(obj) as String
    fun long(obj: Any, name: String): Long = field(obj,name).getLong(obj)
    fun int(obj: Any, name: String): Int = field(obj,name).getInt(obj)
    fun set(obj: Any, name: String, value: Any?) { field(obj,name).set(obj,value) }
    fun account(): String {
        val app = checkNotNull(mobileQQ.getMethod("getMobileQQ").invoke(null))
        val rt = checkNotNull(mobileQQ.getMethod("peekAppRuntime").invoke(app))
        return (runtime.getMethod("getCurrentAccountUin").invoke(rt) as String).also {
            check(it.isNotBlank() && it != "0") { "QQ 尚未登录" }
        }
    }

    fun currentIdentity(): io.github.meiyongai.qai.domain.ChatIdentity {
        val app = checkNotNull(mobileQQ.getMethod("getMobileQQ").invoke(null))
        val rt = checkNotNull(mobileQQ.getMethod("peekAppRuntime").invoke(app))
        val uin = runtime.getMethod("getCurrentAccountUin").invoke(rt) as String
        check(uin.isNotBlank() && uin != "0") { "QQ 尚未登录" }
        val uid = (runtime.getMethod("getCurrentUid").invoke(rt) as String?).orEmpty()
        return io.github.meiyongai.qai.domain.ChatIdentity(uid,uin)
    }
}
