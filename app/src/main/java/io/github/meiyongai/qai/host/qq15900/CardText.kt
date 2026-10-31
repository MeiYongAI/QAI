package io.github.meiyongai.qai.host.qq15900

import org.json.JSONArray
import org.json.JSONObject

internal object CardText {
    fun json(card: JSONObject): String {
        val texts = linkedSetOf<String>()
        fun walk(value: Any) {
            when (value) {
                is JSONObject -> for (key in value.keys()) {
                    val child = value.get(key)
                    if (child is JSONObject || child is JSONArray) walk(child)
                    else if (child is String && child.isNotBlank() && isHumanText(key, child)) texts.add(child)
                }
                is JSONArray -> for (index in 0 until value.length()) walk(value.get(index))
            }
        }
        walk(card)
        check(texts.isNotEmpty()) { "卡片没有可读取的文字，未向 AI 提交空卡片" }
        return "[卡片: ${texts.joinToString(" / ")}]"
    }

    private fun isHumanText(key: String, value: String): Boolean {
        val normalized = key.lowercase()
        if (normalized in setOf("id", "resid", "appid", "appidstr", "md5", "uuid", "token", "checksum")) return false
        return value.length <= 16_384
    }
}
