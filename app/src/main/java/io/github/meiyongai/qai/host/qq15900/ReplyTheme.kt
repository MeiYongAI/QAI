package io.github.meiyongai.qai.host.qq15900

import android.content.Context
import io.github.meiyongai.qai.ui.ReplyPalette

/** QQ 9.3.55: resolve QUI tokens through QQ's active skin, including custom/night themes. */
internal class ReplyTheme(contract: Contract) {
    private val skin = contract.type("com.tencent.theme.SkinEngine")
    private val instance = skin.getMethod("getInstances")
    private val getColor = skin.getMethod("getColor", Int::class.javaPrimitiveType)

    fun palette(context: Context): ReplyPalette {
        val engine = checkNotNull(instance.invoke(null)) { "QQ 主题引擎未就绪" }
        fun color(id: Int, name: String): Int {
            check(context.resources.getResourceEntryName(id) == name) { "QQ 15900 主题资源不匹配：$name" }
            return getColor.invoke(engine, id) as Int
        }
        // IDs and names are paired and verified against the supported 15900 APK.
        return ReplyPalette(
            surface = color(0x7f0612c3, "qui_common_bg_top_light"),
            card = color(0x7f0612b5, "qui_common_bg_bottom_standard"),
            text = color(0x7f061323, "qui_common_text_primary"),
            secondaryText = color(0x7f06132c, "qui_common_text_secondary"),
            hint = color(0x7f061334, "qui_common_text_tertiary"),
            border = color(0x7f0612c8, "qui_common_border_standard"),
            accent = color(0x7f0612cb, "qui_common_brand_standard"),
            selected = color(0x7f0612ca, "qui_common_brand_light"),
            primaryButton = color(0x7f061279, "qui_button_bg_primary_default"),
            primaryDisabled = color(0x7f06127a, "qui_button_bg_primary_disable"),
            onPrimary = color(0x7f0612a1, "qui_button_text_primary_default"),
            onPrimaryDisabled = color(0x7f0612a2, "qui_button_text_primary_disable"),
            onSecondary = color(0x7f0612a9, "qui_button_text_secondary_default"),
            onSecondaryDisabled = color(0x7f0612aa, "qui_button_text_secondary_disable"),
            error = color(0x7f061295, "qui_button_text_error_default"),
        )
    }
}
