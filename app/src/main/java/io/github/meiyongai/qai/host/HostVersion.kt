package io.github.meiyongai.qai.host

object HostVersion {
    const val PACKAGE = "com.tencent.mobileqq"
    const val NAME = "9.3.55"
    const val CODE = 15900L
    fun supported(name: String?, code: Long): Boolean = name == NAME && code == CODE
}
