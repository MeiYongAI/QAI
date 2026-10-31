package io.github.meiyongai.qai.host.qq15900

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import android.view.View
import android.widget.Toast
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.meiyongai.qai.core.Services
import io.github.meiyongai.qai.host.SettingsLauncher
import io.github.meiyongai.qai.ui.ReplyDialog
import net.bytebuddy.ByteBuddy
import net.bytebuddy.android.AndroidClassLoadingStrategy
import net.bytebuddy.description.modifier.Visibility
import net.bytebuddy.implementation.FixedValue
import net.bytebuddy.implementation.MethodCall
import net.bytebuddy.matcher.ElementMatchers.named
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap

class QqAdapter(private val module: XposedModule, loader: ClassLoader, private val context: Context) {
    private val contract=Contract(loader)
    private val services=Services(context)
    private val observer=MessageObserver(module,contract,services.conversations)
    private val reader=MessageReader(contract,services.conversations,services.media,observer::flush)
    private val replyTheme by lazy { ReplyTheme(contract) }
    private val handles=mutableListOf<HookHandle>()
    private val hooked=ConcurrentHashMap.newKeySet<Method>()
    private val menuId=0x7F0B8888
    private val dynamicMenu by lazy {
        val icon=context.resources.getIdentifier("qui_ai_summarize","drawable",context.packageName)
        check(icon!=0) { "缺少 QQ AI 菜单图标" }
        val dex=File(context.codeCacheDir,"qai_v2_dex")
        check(dex.isDirectory || dex.mkdirs()) { "无法创建菜单 DEX 缓存目录" }
        ByteBuddy().subclass(contract.menu)
            .defineField("qaiAction",Runnable::class.java,Visibility.PUBLIC)
            .method(named("b")).intercept(FixedValue.value(icon))
            .method(named("c")).intercept(FixedValue.value(menuId))
            .method(named("g")).intercept(FixedValue.value("QAI"))
            .method(named("h")).intercept(FixedValue.value("QAI"))
            .method(named("k")).intercept(MethodCall.invoke(Runnable::class.java.getMethod("run")).onField("qaiAction"))
            .make().load(contract.loader,AndroidClassLoadingStrategy.Wrapping(dex)).loaded
    }

    fun install() {
        try {
            dynamicMenu.getConstructor(contract.item)
            observer.install()
            installSettings()
            handles.add(SettingsLauncher.install(module,context))
            handles.add(module.hook(contract.component.getConstructor()).intercept { chain ->
                val result=chain.proceed()
                try {
                    val obj=checkNotNull(chain.thisObject)
                    val method=obj.javaClass.getMethod("d2")
                    if(hooked.add(method)) {
                        handles.add(module.hook(method).intercept { menuChain ->
                            val original=menuChain.proceed()
                            try {
                                val component=checkNotNull(menuChain.thisObject)
                                val item=checkNotNull(contract.getItem.invoke(component))
                                val entries=(original as List<*>).filterNotNull()
                                if(entries.any { contract.menuIdentifier.invoke(it)==menuId }) original
                                else {
                                    val entry=dynamicMenu.getConstructor(contract.item).newInstance(item)
                                    dynamicMenu.getField("qaiAction").set(entry,Runnable { openReply(component,item) })
                                    arrayListOf(entry).apply { addAll(entries) }
                                }
                            } catch(e: Exception) {
                                report(e)
                                // Host boundary: preserve QQ's menu and report that QAI failed.
                                original
                            }
                        })
                    }
                } catch (e: Exception) { report(e) }
                result
            })
        } catch(e: Exception) {
            observer.close()
            handles.asReversed().forEach { it.unhook() }
            handles.clear()
            throw e
        }
    }

    private fun openReply(component: Any, item: Any) {
        try {
            val view=contract.getView.invoke(component) as View
            val activity=activity(view.context)
            val selected = reader.selection(item)
            ReplyDialog(activity, { policy -> reader.read(selected,policy,component,item) },
                { conversation -> KernelSender(contract,activity,conversation,item) },services,replyTheme.palette(activity)).show()
        } catch(e: Exception) { report(e) }
    }

    private fun installSettings() {
        val provider=contract.type("com.tencent.mobileqq.setting.main.b").getDeclaredMethod("f",Context::class.java)
        val processor=contract.type("com.tencent.mobileqq.setting.processor.i")
        val group=contract.type("com.tencent.mobileqq.setting.processor.b")
        val function=contract.type("kotlin.jvm.functions.Function0")
        val unit=contract.type("kotlin.Unit").getField("INSTANCE").get(null)
        val itemCtor=processor.getConstructor(Context::class.java,Int::class.javaPrimitiveType,CharSequence::class.java,Int::class.javaPrimitiveType,String::class.java)
        val groupCtor=group.getConstructor(List::class.java,CharSequence::class.java,CharSequence::class.java,Int::class.javaPrimitiveType,contract.type("kotlin.jvm.internal.DefaultConstructorMarker"))
        val click=processor.getMethod("B",function)
        handles.add(module.hook(provider).intercept { chain ->
            val original=chain.proceed()
            try {
                val ctx=chain.getArg(0) as Context
                val icon=ctx.resources.getIdentifier("qui_tuning","drawable",ctx.packageName)
                check(icon!=0) { "缺少设置图标" }
                val item=itemCtor.newInstance(ctx,menuId,"QAI",icon,null)
                val callback=Proxy.newProxyInstance(contract.loader,arrayOf(function)) { proxy,method,args ->
                    when(method.name) {
                        "invoke" -> { try { SettingsLauncher.open(ctx) } catch(e: Exception) { report(e) }; unit }
                        "equals" -> proxy===args?.get(0)
                        "hashCode" -> System.identityHashCode(proxy)
                        "toString" -> "QAI SettingsAction"
                        else -> error("不支持的设置回调: ${method.name}")
                    }
                }
                click.invoke(item,callback)
                val entries=ArrayList(original as List<*>)
                entries.add(minOf(2,entries.size),groupCtor.newInstance(listOf(item),"","",0,null))
                entries
            } catch(e: Exception) {
                report(e)
                original
            }
        })
    }
    private fun activity(context: Context): Activity {
        var current=context
        while(current is ContextWrapper) {
            if(current is Activity) return current
            current=current.baseContext
        }
        error("消息视图未关联 Activity")
    }
    private fun report(error: Exception) {
        Log.e("QAI","QQ 15900 适配操作失败",error)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            Toast.makeText(context,"QAI: ${error.cause?.message ?: error.message}",Toast.LENGTH_LONG).show()
        }
    }
}
