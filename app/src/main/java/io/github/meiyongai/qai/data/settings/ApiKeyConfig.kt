package io.github.meiyongai.qai.data.settings

import org.json.JSONArray
import org.json.JSONObject

/** Saved credentials; requests start from the explicitly selected key. */
data class ApiKeyConfig(val keys: List<String> = emptyList(), val selectedIndex: Int = if (keys.isEmpty()) -1 else 0) {
    init {
        require(keys.all { it.isNotBlank() && it == it.trim() } && keys.distinct().size == keys.size) { "密钥列表配置无效" }
        require(if (keys.isEmpty()) selectedIndex == -1 else selectedIndex in keys.indices) { "当前密钥选择无效" }
    }

    val activeKey: String get() = if (keys.isEmpty()) "" else keys[selectedIndex]
    val requestKeys: List<String> get() = if (keys.isEmpty()) emptyList() else keys.drop(selectedIndex) + keys.take(selectedIndex)

    fun select(index: Int): ApiKeyConfig {
        require(index in keys.indices) { "请选择有效密钥" }
        return copy(selectedIndex = index)
    }

    fun add(value: String): ApiKeyConfig {
        val key = validateKey(value)
        require(key !in keys) { "该密钥已存在" }
        return ApiKeyConfig(keys + key, if (keys.isEmpty()) 0 else selectedIndex)
    }

    fun update(index: Int, value: String): ApiKeyConfig {
        require(index in keys.indices) { "密钥已不存在，请重新打开列表" }
        val key = validateKey(value)
        require(keys.withIndex().none { it.index != index && it.value == key }) { "该密钥已存在" }
        return copy(keys = keys.mapIndexed { i, old -> if (i == index) key else old })
    }

    fun remove(index: Int): ApiKeyConfig {
        require(index in keys.indices) { "密钥已不存在，请重新打开列表" }
        val remaining = keys.filterIndexed { i, _ -> i != index }
        val selected = when {
            remaining.isEmpty() -> -1
            index == selectedIndex -> 0
            index < selectedIndex -> selectedIndex - 1
            else -> selectedIndex
        }
        return ApiKeyConfig(remaining, selected)
    }

    fun encode(): String = JSONObject().put("keys", JSONArray(keys)).put("selected", selectedIndex).toString()

    // Never include credentials in incidental logging of configuration objects.
    override fun toString(): String = "ApiKeyConfig(count=${keys.size}, selectedIndex=$selectedIndex)"

    companion object {
        fun decode(raw: String?, legacyKey: String = ""): ApiKeyConfig {
            if (raw == null) {
                val legacy = legacyKey.trim()
                return if (legacy.isEmpty()) ApiKeyConfig() else ApiKeyConfig(listOf(legacy))
            }
            val json = JSONObject(raw)
            val array = json.getJSONArray("keys")
            val keys = (0 until array.length()).map { index ->
                val value = array.get(index)
                require(value is String) { "密钥列表配置无效" }
                value
            }
            val selected = json.get("selected")
            require(selected is Int) { "当前密钥选择无效" }
            return ApiKeyConfig(keys, selected)
        }

        private fun validateKey(value: String): String = value.trim().also { key ->
            require(key.isNotEmpty()) { "密钥不能为空" }
            require(key.none { it == ',' || it.isWhitespace() || it.isISOControl() }) { "请每次添加一条完整密钥，不要使用逗号、空格或换行分隔" }
        }
    }
}
