package io.github.meiyongai.qai.data.settings

import android.content.Context
import android.content.SharedPreferences
import io.github.meiyongai.qai.data.settings.Role
import io.github.meiyongai.qai.data.settings.PresetRegistry
import io.github.meiyongai.qai.data.settings.UrlNormalizer
import org.json.JSONArray
import org.json.JSONObject
import io.github.meiyongai.qai.domain.Endpoint
import io.github.meiyongai.qai.domain.ReplyOptions
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object SettingsRepository {
    private const val PREF_NAME = "qai_settings"

    private const val KEY_PRESET = "qai_provider_preset"
    private const val KEY_CUSTOM_BASE_URL = "qai_custom_base_url"
    private const val KEY_CUSTOM_ENDPOINTS = "qai_custom_endpoints"
    private val customEndpointLock = Any()
    private const val KEY_TEMPERATURE = "qai_temperature"
    private const val KEY_REASONING_EFFORT = "qai_reasoning_effort"

    // 角色管理配置项
    private const val KEY_SELECTED_ROLE_ID = "qai_selected_role_id"
    private const val KEY_CUSTOM_ROLES = "qai_custom_roles_json"

    // 引用发送配置项
    private const val KEY_QUOTE_ON_SEND = "qai_quote_on_send"

    // 上下文消息条数与排除项配置
    private const val KEY_CONTEXT_COUNT = "qai_context_count"
    private const val KEY_EXCLUDE_IMAGE = "qai_exclude_image"
    private const val KEY_EXCLUDE_EMOJI = "qai_exclude_emoji"
    private const val KEY_EXCLUDE_CARD = "qai_exclude_card"
    private const val KEY_EXCLUDE_VOICE = "qai_exclude_voice"

    // 在线模型缓存
    private const val KEY_CACHED_MODELS_PREFIX = "qai_cached_models_"

    const val DEFAULT_CONTEXT_COUNT = 5
    const val MAX_CONTEXT_COUNT = 1000

    // 会话记忆与上下文压缩配置项
    private const val KEY_SESSION_MEMORY_ENABLED = "qai_session_memory_enabled"
    private const val KEY_CONTEXT_COMPRESS_ENABLED = "qai_context_compress_enabled"
    private const val KEY_CONTEXT_COMPRESS_THRESHOLD = "qai_context_compress_threshold"
    private const val KEY_CONTEXT_COMPRESS_KEEP_TURNS = "qai_context_compress_keep_turns"

    // 独立视觉/图片理解（Image Captioning）配置项
    private const val KEY_VISION_CAPTION_ENABLED = "qai_vision_caption_enabled"
    private const val KEY_VISION_BASE_URL = "qai_vision_base_url"
    private const val KEY_VISION_API_KEY = "qai_vision_api_key"
    private const val KEY_VISION_API_KEYS = "qai_vision_api_keys"
    private const val KEY_VISION_MODEL = "qai_vision_model"

    const val DEFAULT_COMPRESS_THRESHOLD = 4000
    const val MIN_COMPRESS_THRESHOLD = 500
    const val MAX_COMPRESS_THRESHOLD = 30000

    const val DEFAULT_COMPRESS_KEEP_TURNS = 5
    const val MIN_COMPRESS_KEEP_TURNS = 1
    const val MAX_COMPRESS_KEEP_TURNS = 20

    const val REASONING_OFF = 0
    const val REASONING_LOW = 1
    const val REASONING_MEDIUM = 2
    const val REASONING_HIGH = 3

    private const val KEY_MULTI_CHOICE_ENABLED = "qai_multi_choice_enabled"

    val BUILTIN_ROLES = listOf(
        Role(
            id = "assistant",
            name = "默认助手",
            prompt = "以当前 QQ 账号的表达立场起草自然、简洁的聊天回复，保持原对话的人物和事实归属，直接输出回复正文。",
            isBuiltIn = true
        )
    )

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    fun getSelectedPreset(context: Context): Int {
        val p = getPrefs(context).getInt(KEY_PRESET, PresetRegistry.DEEPSEEK)
        require(p in PresetRegistry.GEMINI..PresetRegistry.CUSTOM) { "服务商配置损坏，请重新选择" }
        return p
    }

    fun setSelectedPreset(context: Context, preset: Int) {
        require(preset in PresetRegistry.GEMINI..PresetRegistry.CUSTOM)
        getPrefs(context).edit().putInt(KEY_PRESET, preset).apply()
    }

    fun getEffectiveBaseUrl(context: Context, preset: Int): String {
        require(preset in PresetRegistry.GEMINI..PresetRegistry.CUSTOM)
        return if (preset == PresetRegistry.CUSTOM) {
            UrlNormalizer.normalizeBaseUrl(getCustomEndpoint(context)?.baseUrl)
        } else {
            PresetRegistry.getPresetBaseUrl(preset)
        }
    }

    fun isValidBaseUrl(url: String): Boolean {
        return url.trim().toHttpUrlOrNull() != null
    }

    fun setCustomBaseUrl(context: Context, url: String) {
        changeCustomEndpoint(context) { it.edit(it.name, url) }
    }

    fun getCustomBaseUrl(context: Context): String {
        return getCustomEndpoint(context)?.baseUrl.orEmpty()
    }

    fun getCustomEndpoints(context: Context): CustomEndpointsConfig = synchronized(customEndpointLock) {
        val prefs = getPrefs(context)
        prefs.getString(KEY_CUSTOM_ENDPOINTS, null)?.let { return@synchronized CustomEndpointsConfig.decode(it) }
        val cached = prefs.getString(KEY_CACHED_MODELS_PREFIX + PresetRegistry.CUSTOM, "").orEmpty()
        val models = if (cached.isBlank()) emptyList() else JSONArray(cached).let { array ->
            (0 until array.length()).map { array.getString(it) }
        }
        CustomEndpointsConfig.fromLegacy(prefs.getString(KEY_CUSTOM_BASE_URL, "").orEmpty(),
            readApiKeys(context, "qai_api_keys_4", "qai_api_key_4"), prefs.getString("qai_model_4", "").orEmpty(), models)
    }

    fun getSelectedCustomEndpointId(context: Context): String? = getCustomEndpoints(context).selectedId

    fun getCustomEndpoint(context: Context, id: String? = null): CustomEndpointProfile? {
        val config = getCustomEndpoints(context)
        return config.profile(id ?: config.selectedId)
    }

    private fun updateCustomEndpoints(context: Context, update: (CustomEndpointsConfig) -> CustomEndpointsConfig) = synchronized(customEndpointLock) {
        val updated = update(getCustomEndpoints(context))
        getPrefs(context).edit().putString(KEY_CUSTOM_ENDPOINTS, updated.encode())
            .remove(KEY_CUSTOM_BASE_URL).remove("qai_api_keys_4").remove("qai_api_key_4").remove("qai_model_4")
            .remove(KEY_CACHED_MODELS_PREFIX + PresetRegistry.CUSTOM).apply()
    }

    private fun changeCustomEndpoint(context: Context, id: String? = null, update: (CustomEndpointProfile) -> CustomEndpointProfile) {
        updateCustomEndpoints(context) { config ->
            val profile = requireNotNull(config.profile(id ?: config.selectedId)) { "请先添加自定义接口" }
            config.change(profile.id, update)
        }
    }

    fun addCustomEndpoint(context: Context, name: String, baseUrl: String) {
        updateCustomEndpoints(context) { it.add(name, baseUrl) }
    }

    fun editCustomEndpoint(context: Context, id: String, name: String, baseUrl: String) {
        changeCustomEndpoint(context, id) { it.edit(name, baseUrl) }
    }

    fun selectCustomEndpoint(context: Context, id: String) {
        updateCustomEndpoints(context) { it.select(id) }
    }

    fun removeCustomEndpoint(context: Context, id: String) {
        updateCustomEndpoints(context) { it.remove(id) }
    }

    private fun readApiKeys(context: Context, name: String, legacyName: String): ApiKeyConfig {
        val prefs = getPrefs(context)
        val raw = prefs.getString(name, null)
        val legacy = if (raw == null) prefs.getString(legacyName, "").orEmpty() else ""
        return ApiKeyConfig.decode(raw, legacy)
    }

    private fun saveApiKeys(context: Context, name: String, legacyName: String, config: ApiKeyConfig) {
        getPrefs(context).edit().putString(name, config.encode()).remove(legacyName).apply()
    }

    fun getApiKeys(context: Context, preset: Int, customId: String? = null): ApiKeyConfig {
        require(preset in PresetRegistry.GEMINI..PresetRegistry.CUSTOM)
        if (preset == PresetRegistry.CUSTOM) return getCustomEndpoint(context, customId)?.apiKeys ?: ApiKeyConfig()
        return readApiKeys(context, "qai_api_keys_$preset", "qai_api_key_$preset")
    }

    fun setApiKeys(context: Context, preset: Int, config: ApiKeyConfig, customId: String? = null) {
        require(preset in PresetRegistry.GEMINI..PresetRegistry.CUSTOM)
        if (preset == PresetRegistry.CUSTOM) {
            changeCustomEndpoint(context, customId) { it.copy(apiKeys = config) }
            return
        }
        saveApiKeys(context, "qai_api_keys_$preset", "qai_api_key_$preset", config)
    }

    fun getApiKey(context: Context, preset: Int, customId: String? = null): String = getApiKeys(context, preset, customId).activeKey

    fun getEndpoint(context: Context, preset: Int, customId: String? = null): Endpoint {
        if (preset == PresetRegistry.CUSTOM) return requireNotNull(getCustomEndpoint(context, customId)) { "请先添加自定义接口" }.endpoint()
        val keys = getApiKeys(context, preset).requestKeys
        return Endpoint(getEffectiveBaseUrl(context, preset), keys.firstOrNull().orEmpty(), getModel(context, preset), keys.drop(1))
    }

    // GET /models needs credentials and an address, not an already configured chat model.
    fun getModelCatalogEndpoint(context: Context, preset: Int, customId: String? = null): Endpoint {
        if (preset == PresetRegistry.CUSTOM) return requireNotNull(getCustomEndpoint(context, customId)) { "请先添加自定义接口" }.endpoint("models")
        val keys = getApiKeys(context, preset).requestKeys
        return Endpoint(getEffectiveBaseUrl(context, preset), keys.firstOrNull().orEmpty(), "models", keys.drop(1))
    }

    fun getModel(context: Context, preset: Int, customId: String? = null): String {
        if (preset == PresetRegistry.CUSTOM) return getCustomEndpoint(context, customId)?.model.orEmpty()
        val keyName = "qai_model_$preset"
        val saved = getPrefs(context).getString(keyName, "")?.trim() ?: ""
        return if (saved.isNotBlank()) saved else PresetRegistry.getDefaultModel(preset)
    }

    fun setModel(context: Context, preset: Int, model: String, customId: String? = null) {
        if (preset == PresetRegistry.CUSTOM) {
            changeCustomEndpoint(context, customId) { it.copy(model = model.trim()) }
            return
        }
        val keyName = "qai_model_$preset"
        getPrefs(context).edit().putString(keyName, model.trim()).apply()
    }

    // 缓存拉取到的在线模型列表
    fun getCachedModels(context: Context, preset: Int, customId: String? = null): List<String> {
        if (preset == PresetRegistry.CUSTOM) return getCustomEndpoint(context, customId)?.cachedModels ?: emptyList()
        val key = KEY_CACHED_MODELS_PREFIX + preset
        val raw = getPrefs(context).getString(key, "") ?: ""
        if (raw.isBlank()) return emptyList()
        val arr = JSONArray(raw)
        return (0 until arr.length()).map { arr.getString(it) }
    }

    fun setCachedModels(context: Context, preset: Int, models: List<String>, customId: String? = null, expectedBaseUrl: String? = null) {
        if (preset == PresetRegistry.CUSTOM) {
            updateCustomEndpoints(context) { config ->
                val id = customId ?: config.selectedId
                val profile = config.items.find { it.id == id }
                if (profile == null) config else config.change(profile.id) { it.cacheModels(models, expectedBaseUrl) }
            }
            return
        }
        val key = KEY_CACHED_MODELS_PREFIX + preset
        val arr = JSONArray(models)
        getPrefs(context).edit().putString(key, arr.toString()).apply()
    }

    // 角色管理
    fun getAllRoles(context: Context): List<Role> {
        return BUILTIN_ROLES + getCustomRoles(context)
    }

    fun getCustomRoles(context: Context): List<Role> {
        val raw = getPrefs(context).getString(KEY_CUSTOM_ROLES, "") ?: ""
        if (raw.isBlank()) return emptyList()
        val arr = JSONArray(raw)
        return (0 until arr.length()).map { Role.fromJson(arr.getJSONObject(it)) }
    }

    private fun saveCustomRoles(context: Context, list: List<Role>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        getPrefs(context).edit().putString(KEY_CUSTOM_ROLES, arr.toString()).apply()
    }

    fun getSelectedRole(context: Context): Role {
        val selectedId = getPrefs(context).getString(KEY_SELECTED_ROLE_ID, "assistant") ?: "assistant"
        val all = getAllRoles(context)
        return checkNotNull(all.find { it.id == selectedId }) { "选中的角色不存在，请重新选择" }
    }

    fun setSelectedRoleId(context: Context, roleId: String) {
        getPrefs(context).edit().putString(KEY_SELECTED_ROLE_ID, roleId).apply()
    }

    fun saveCustomRole(context: Context, role: Role) {
        val list = getCustomRoles(context).toMutableList()
        val index = list.indexOfFirst { it.id == role.id }
        if (index >= 0) {
            list[index] = role
        } else {
            list.add(role)
        }
        saveCustomRoles(context, list)
    }

    fun deleteCustomRole(context: Context, roleId: String) {
        val selected = getSelectedRole(context).id
        val list = getCustomRoles(context).toMutableList()
        list.removeAll { it.id == roleId }
        saveCustomRoles(context, list)
        if (selected == roleId) {
            setSelectedRoleId(context, "assistant")
        }
    }

    fun getEffectiveSystemPrompt(context: Context): String {
        return getSelectedRole(context).prompt
    }

    fun getTemperature(context: Context): Float {
        return getPrefs(context).getFloat(KEY_TEMPERATURE, 0.7f)
    }

    fun setTemperature(context: Context, temp: Float) {
        getPrefs(context).edit().putFloat(KEY_TEMPERATURE, temp).apply()
    }

    fun getReasoningEffort(context: Context): Int {
        return getPrefs(context).getInt(KEY_REASONING_EFFORT, REASONING_OFF)
    }

    fun setReasoningEffort(context: Context, effort: Int) {
        getPrefs(context).edit().putInt(KEY_REASONING_EFFORT, effort).apply()
    }

    fun getReasoningEffortString(context: Context): String {
        return when (getReasoningEffort(context)) {
            REASONING_LOW -> "low"
            REASONING_MEDIUM -> "medium"
            REASONING_HIGH -> "high"
            else -> "off"
        }
    }

    fun isQuoteOnSend(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_QUOTE_ON_SEND, false)
    }

    fun setQuoteOnSend(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_QUOTE_ON_SEND, enabled).apply()
    }

    fun getContextCount(context: Context): Int {
        val count = getPrefs(context).getInt(KEY_CONTEXT_COUNT, DEFAULT_CONTEXT_COUNT)
        require(count in 0..MAX_CONTEXT_COUNT) { "上下文数量配置无效" }
        return count
    }

    fun setContextCount(context: Context, count: Int) {
        require(count in 0..MAX_CONTEXT_COUNT)
        getPrefs(context).edit().putInt(KEY_CONTEXT_COUNT, count).apply()
    }

    fun isExcludeImage(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_EXCLUDE_IMAGE, false)
    }

    fun setExcludeImage(context: Context, exclude: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_EXCLUDE_IMAGE, exclude).apply()
    }

    fun isExcludeEmoji(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_EXCLUDE_EMOJI, false)
    }

    fun setExcludeEmoji(context: Context, exclude: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_EXCLUDE_EMOJI, exclude).apply()
    }

    fun isExcludeCard(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_EXCLUDE_CARD, false)
    }

    fun setExcludeCard(context: Context, exclude: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_EXCLUDE_CARD, exclude).apply()
    }

    fun isExcludeVoice(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_EXCLUDE_VOICE, false)
    }

    fun setExcludeVoice(context: Context, exclude: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_EXCLUDE_VOICE, exclude).apply()
    }

    fun isMultiChoiceEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_MULTI_CHOICE_ENABLED, false)
    }

    fun setMultiChoiceEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_MULTI_CHOICE_ENABLED, enabled).apply()
    }

    fun isSessionMemoryEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_SESSION_MEMORY_ENABLED, false)
    }

    fun setSessionMemoryEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_SESSION_MEMORY_ENABLED, enabled).apply()
    }

    fun isContextCompressEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_CONTEXT_COMPRESS_ENABLED, false)
    }

    fun setContextCompressEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_CONTEXT_COMPRESS_ENABLED, enabled).apply()
    }

    fun getContextCompressThreshold(context: Context): Int {
        val t = getPrefs(context).getInt(KEY_CONTEXT_COMPRESS_THRESHOLD, DEFAULT_COMPRESS_THRESHOLD)
        require(t in MIN_COMPRESS_THRESHOLD..MAX_COMPRESS_THRESHOLD) { "压缩阈值配置无效" }
        return t
    }

    fun setContextCompressThreshold(context: Context, threshold: Int) {
        require(threshold in MIN_COMPRESS_THRESHOLD..MAX_COMPRESS_THRESHOLD)
        val safe = threshold
        getPrefs(context).edit().putInt(KEY_CONTEXT_COMPRESS_THRESHOLD, safe).apply()
    }

    fun getContextCompressKeepTurns(context: Context): Int {
        val turns = getPrefs(context).getInt(KEY_CONTEXT_COMPRESS_KEEP_TURNS, DEFAULT_COMPRESS_KEEP_TURNS)
        require(turns in MIN_COMPRESS_KEEP_TURNS..MAX_COMPRESS_KEEP_TURNS) { "保留轮数配置无效" }
        return turns
    }

    fun setContextCompressKeepTurns(context: Context, turns: Int) {
        require(turns in MIN_COMPRESS_KEEP_TURNS..MAX_COMPRESS_KEEP_TURNS)
        val safe = turns
        getPrefs(context).edit().putInt(KEY_CONTEXT_COMPRESS_KEEP_TURNS, safe).apply()
    }

    fun isVisionCaptionEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_VISION_CAPTION_ENABLED, false)
    }

    fun setVisionCaptionEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_VISION_CAPTION_ENABLED, enabled).apply()
    }

    fun getVisionBaseUrl(context: Context): String {
        return getPrefs(context).getString(KEY_VISION_BASE_URL, "") ?: ""
    }

    fun setVisionBaseUrl(context: Context, url: String) {
        val normalized = UrlNormalizer.normalizeBaseUrl(url)
        getPrefs(context).edit().putString(KEY_VISION_BASE_URL, normalized).apply()
    }

    fun getVisionApiKeys(context: Context): ApiKeyConfig =
        readApiKeys(context, KEY_VISION_API_KEYS, KEY_VISION_API_KEY)

    fun setVisionApiKeys(context: Context, config: ApiKeyConfig) {
        saveApiKeys(context, KEY_VISION_API_KEYS, KEY_VISION_API_KEY, config)
    }

    fun getVisionApiKey(context: Context): String = getVisionApiKeys(context).activeKey

    fun getVisionModel(context: Context): String {
        return getPrefs(context).getString(KEY_VISION_MODEL, "")?.trim() ?: ""
    }

    fun getEffectiveVisionModel(context: Context): String {
        val custom = getVisionModel(context)
        if (custom.isNotBlank()) return custom
        val preset = getSelectedPreset(context)
        return getModel(context, preset)
    }

    fun setVisionModel(context: Context, model: String) {
        getPrefs(context).edit().putString(KEY_VISION_MODEL, model.trim()).apply()
    }

    fun replyOptions(context: Context): ReplyOptions {
        val preset = getSelectedPreset(context)
        val main = getEndpoint(context, preset)
        require(isValidBaseUrl(main.baseUrl)) { "接口地址无效" }
        val vision = if (isVisionCaptionEnabled(context)) {
            val keys = getVisionApiKeys(context).requestKeys.ifEmpty { main.apiKeys }
            Endpoint(getVisionBaseUrl(context).ifBlank { main.baseUrl }, keys.first(),
                getVisionModel(context).ifBlank { main.model }, keys.drop(1))
        } else null
        if (vision != null) require(isValidBaseUrl(vision.baseUrl)) { "视觉接口地址无效" }
        val role = getSelectedRole(context)
        return ReplyOptions(main, role.prompt, getTemperature(context), getReasoningEffort(context),
            isMultiChoiceEnabled(context), vision, isSessionMemoryEnabled(context), isContextCompressEnabled(context),
            getContextCompressThreshold(context), getContextCompressKeepTurns(context),
            history = io.github.meiyongai.qai.domain.HistoryPolicy(getContextCount(context), isExcludeImage(context),
                isExcludeVoice(context), isExcludeCard(context), isExcludeEmoji(context)),
            quoteOnSend = isQuoteOnSend(context), roleName = role.name)
    }
}
