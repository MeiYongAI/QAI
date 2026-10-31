package io.github.meiyongai.qai.data.settings

import org.json.JSONObject

data class Role(
    var id: String,
    var name: String,
    var prompt: String,
    var isBuiltIn: Boolean = false
) {
    fun toJson(): JSONObject {
        return JSONObject().apply {
            put("id", id)
            put("name", name)
            put("prompt", prompt)
            put("isBuiltIn", isBuiltIn)
        }
    }

    companion object {
        fun fromJson(json: JSONObject): Role {
            val id = json.getString("id").trim()
            val name = json.getString("name").trim()
            val prompt = json.getString("prompt").trim()
            require(id.isNotEmpty() && name.isNotEmpty() && prompt.isNotEmpty()) { "角色配置损坏，请删除后重新创建" }
            return Role(id, name, prompt, json.getBoolean("isBuiltIn"))
        }
    }
}
