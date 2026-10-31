package io.github.meiyongai.qai.data.settings

import io.github.meiyongai.qai.domain.Endpoint
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class CustomEndpointProfile(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiKeys: ApiKeyConfig = ApiKeyConfig(),
    val model: String = "",
    val cachedModels: List<String> = emptyList(),
) {
    init {
        require(id.isNotBlank() && name.isNotBlank()) { "自定义接口标识或名称无效" }
    }

    fun edit(name: String, baseUrl: String): CustomEndpointProfile {
        val label = name.trim()
        val url = UrlNormalizer.normalizeBaseUrl(baseUrl)
        require(label.isNotEmpty()) { "请输入接口名称" }
        require(url.toHttpUrlOrNull() != null) { "请输入有效的 HTTP 或 HTTPS 接口地址" }
        return copy(name = label, baseUrl = url, cachedModels = if (url == this.baseUrl) cachedModels else emptyList())
    }

    fun cacheModels(models: List<String>, expectedBaseUrl: String? = null): CustomEndpointProfile =
        if (expectedBaseUrl != null && UrlNormalizer.normalizeBaseUrl(baseUrl) != UrlNormalizer.normalizeBaseUrl(expectedBaseUrl)) this
        else copy(cachedModels = models)

    fun endpoint(model: String = this.model): Endpoint {
        val keys = apiKeys.requestKeys
        return Endpoint(UrlNormalizer.normalizeBaseUrl(baseUrl), keys.firstOrNull().orEmpty(), model, keys.drop(1))
    }
}

data class CustomEndpointsConfig(
    val items: List<CustomEndpointProfile> = emptyList(),
    val selectedId: String? = items.firstOrNull()?.id,
) {
    init {
        require(items.map { it.id }.distinct().size == items.size) { "自定义接口标识重复" }
        require(if (items.isEmpty()) selectedId == null else items.any { it.id == selectedId }) { "当前自定义接口选择无效" }
    }

    fun profile(id: String? = selectedId): CustomEndpointProfile? =
        if (id == null) null else requireNotNull(items.find { it.id == id }) { "该自定义接口已删除，请重新选择" }

    fun select(id: String): CustomEndpointsConfig {
        profile(id)
        return copy(selectedId = id)
    }

    fun add(name: String, baseUrl: String, id: String = UUID.randomUUID().toString()): CustomEndpointsConfig {
        require(items.none { it.id == id }) { "自定义接口标识重复" }
        require(name.isNotBlank()) { "请输入接口名称" }
        val profile = CustomEndpointProfile(id, name.trim(), "").edit(name, baseUrl)
        return CustomEndpointsConfig(items + profile, id)
    }

    fun change(id: String, update: (CustomEndpointProfile) -> CustomEndpointProfile): CustomEndpointsConfig {
        val previous = requireNotNull(profile(id))
        val updated = update(previous)
        require(updated.id == id) { "不能修改自定义接口标识" }
        return copy(items = items.map { if (it.id == id) updated else it })
    }

    fun remove(id: String): CustomEndpointsConfig {
        profile(id)
        val remaining = items.filterNot { it.id == id }
        return CustomEndpointsConfig(remaining, if (selectedId == id) remaining.firstOrNull()?.id else selectedId)
    }

    fun encode(): String = JSONObject().apply {
        put("selectedId", selectedId ?: JSONObject.NULL)
        put("items", JSONArray().apply {
            items.forEach { profile -> put(JSONObject().apply {
                put("id", profile.id); put("name", profile.name); put("baseUrl", profile.baseUrl)
                put("apiKeys", JSONObject(profile.apiKeys.encode())); put("model", profile.model)
                put("cachedModels", JSONArray(profile.cachedModels))
            }) }
        })
    }.toString()

    companion object {
        fun decode(raw: String): CustomEndpointsConfig {
            val root = JSONObject(raw)
            val selected = root.get("selectedId")
            require(selected == JSONObject.NULL || selected is String) { "当前自定义接口选择无效" }
            val array = root.getJSONArray("items")
            val items = (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val cached = item.getJSONArray("cachedModels")
                CustomEndpointProfile(string(item.get("id")), string(item.get("name")), string(item.get("baseUrl")),
                    ApiKeyConfig.decode(item.getJSONObject("apiKeys").toString()), string(item.get("model")),
                    (0 until cached.length()).map { string(cached.get(it)) })
            }
            return CustomEndpointsConfig(items, if (selected == JSONObject.NULL) null else selected as String)
        }

        fun fromLegacy(baseUrl: String, apiKeys: ApiKeyConfig, model: String, cachedModels: List<String>): CustomEndpointsConfig {
            if (baseUrl.isBlank() && apiKeys.keys.isEmpty() && model.isBlank() && cachedModels.isEmpty()) return CustomEndpointsConfig()
            return CustomEndpointsConfig(listOf(CustomEndpointProfile("legacy", "原自定义接口", baseUrl.trim(), apiKeys, model.trim(), cachedModels)))
        }

        private fun string(value: Any): String {
            require(value is String) { "自定义接口配置无效" }
            return value
        }
    }
}
