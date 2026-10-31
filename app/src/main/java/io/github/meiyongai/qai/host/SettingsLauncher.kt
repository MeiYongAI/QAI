package io.github.meiyongai.qai.host

import android.app.Activity
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.meiyongai.qai.ui.AiSettingsActivity

object SettingsLauncher {
    private const val STUB="com.tencent.mobileqq.activity.photo.CameraPreviewActivity"
    private const val EXTRA="qai_settings"
    fun install(module: XposedModule, context: Context): HookHandle {
        context.packageManager.getActivityInfo(ComponentName(HostVersion.PACKAGE,STUB),0)
        val method=Instrumentation::class.java.getDeclaredMethod("newActivity",ClassLoader::class.java,String::class.java,Intent::class.java)
        return module.hook(method).intercept { chain ->
            val intent=chain.getArg(2) as Intent
            if(chain.getArg(1)==STUB && intent.component==ComponentName(HostVersion.PACKAGE,STUB) && intent.getBooleanExtra(EXTRA,false))
                AiSettingsActivity()
            else chain.proceed()
        }
    }
    fun open(context: Context) {
        context.startActivity(Intent().setComponent(ComponentName(HostVersion.PACKAGE,STUB)).putExtra(EXTRA,true).apply {
            if(context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}
