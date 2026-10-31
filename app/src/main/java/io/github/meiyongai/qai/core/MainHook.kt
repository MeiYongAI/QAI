package io.github.meiyongai.qai.core

import android.app.Activity
import android.os.Build
import android.util.Log
import android.widget.Toast
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.meiyongai.qai.host.HostVersion
import io.github.meiyongai.qai.host.qq15900.QqAdapter

class MainHook : XposedModule() {
    private var entryInstalled=false
    private var attempted=false
    private var adapter: QqAdapter?=null
    override fun onPackageReady(param: PackageReadyParam) {
        if(param.packageName!=HostVersion.PACKAGE || entryInstalled) return
        entryInstalled=true
        hook(Activity::class.java.getDeclaredMethod("onResume")).intercept { chain ->
            val result=chain.proceed()
            val activity=chain.thisObject as Activity
            if(activity.packageName==HostVersion.PACKAGE && !attempted) {
                attempted=true
                try {
                    val info=activity.packageManager.getPackageInfo(HostVersion.PACKAGE,0)
                    @Suppress("DEPRECATION")
                    val code=if(Build.VERSION.SDK_INT>=28) info.longVersionCode else info.versionCode.toLong()
                    check(HostVersion.supported(info.versionName,code)) {
                        "不支持 QQ ${info.versionName} ($code)，当前适配 ${HostVersion.NAME} (${HostVersion.CODE})"
                    }
                    val candidate=QqAdapter(this,param.classLoader,activity.applicationContext)
                    candidate.install()
                    adapter=candidate
                    Log.i("QAI","QQ ${HostVersion.NAME}/${HostVersion.CODE} adapter ready")
                } catch(e: Exception) {
                    Log.e("QAI","QQ 适配初始化失败",e)
                    Toast.makeText(activity,"QAI: ${e.message}",Toast.LENGTH_LONG).show()
                }
            }
            result
        }
    }
}
