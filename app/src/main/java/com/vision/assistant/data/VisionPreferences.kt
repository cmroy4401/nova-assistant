package com.vision.assistant.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages user settings and stores the Gemini API key exclusively in EncryptedSharedPreferences.
 */
class VisionPreferences(context: Context) {

    private val appContext = context.applicationContext

    private val securePrefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            SECURE_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(SETTINGS_PREFS_NAME, Context.MODE_PRIVATE)

    private val _maskedApiKeyFlow = MutableStateFlow(computeMaskedKey())
    val maskedApiKeyFlow: StateFlow<String> = _maskedApiKeyFlow.asStateFlow()

    private val _hasApiKeyFlow = MutableStateFlow(!getApiKey().isNullOrBlank())
    val hasApiKeyFlow: StateFlow<Boolean> = _hasApiKeyFlow.asStateFlow()

    private val _maskedGithubTokenFlow = MutableStateFlow(computeMaskedGithubToken())
    val maskedGithubTokenFlow: StateFlow<String> = _maskedGithubTokenFlow.asStateFlow()

    private val _mcpDisplayFlow = MutableStateFlow(computeUrlDisplay(getMcpServerUrl()))
    val mcpDisplayFlow: StateFlow<String> = _mcpDisplayFlow.asStateFlow()

    private val _rulesDisplayFlow = MutableStateFlow(computeUrlDisplay(getCloudRulesUrl()))
    val rulesDisplayFlow: StateFlow<String> = _rulesDisplayFlow.asStateFlow()

    private val _voiceFlow = MutableStateFlow(getVoice())
    val voiceFlow: StateFlow<String> = _voiceFlow.asStateFlow()

    private val _wakeWordEnabledFlow = MutableStateFlow(isWakeWordEnabled())
    val wakeWordEnabledFlow: StateFlow<Boolean> = _wakeWordEnabledFlow.asStateFlow()

    private val _isDarkThemeFlow = MutableStateFlow(isDarkTheme())
    val isDarkThemeFlow: StateFlow<Boolean> = _isDarkThemeFlow.asStateFlow()

    private val _deepThinkingEnabledFlow = MutableStateFlow(isDeepThinkingEnabled())
    val deepThinkingEnabledFlow: StateFlow<Boolean> = _deepThinkingEnabledFlow.asStateFlow()

    fun getApiKey(): String? = securePrefs.getString(KEY_API_KEY, null)?.trim()?.ifBlank { null }

    fun setApiKey(rawKey: String) {
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) {
            clearApiKey()
            return
        }
        securePrefs.edit().putString(KEY_API_KEY, cleaned).apply()
        refreshKeyFlows()
    }

    fun clearApiKey() {
        securePrefs.edit().remove(KEY_API_KEY).apply()
        refreshKeyFlows()
    }

    fun getGithubToken(): String? = securePrefs.getString(KEY_GITHUB_TOKEN, null)?.trim()?.ifBlank { null }

    fun setGithubToken(rawToken: String) {
        val cleaned = rawToken.trim()
        if (cleaned.isEmpty()) {
            clearGithubToken()
            return
        }
        securePrefs.edit().putString(KEY_GITHUB_TOKEN, cleaned).apply()
        refreshGithubFlows()
    }

    fun clearGithubToken() {
        securePrefs.edit().remove(KEY_GITHUB_TOKEN).apply()
        refreshGithubFlows()
    }

    fun getMcpServerUrl(): String? = securePrefs.getString(KEY_MCP_SERVER_URL, null)?.trim()?.ifBlank { null }

    fun setMcpServerUrl(rawUrl: String) {
        val cleaned = rawUrl.trim()
        if (cleaned.isEmpty()) {
            clearMcpServerUrl()
            return
        }
        securePrefs.edit().putString(KEY_MCP_SERVER_URL, cleaned).apply()
        _mcpDisplayFlow.value = computeUrlDisplay(cleaned)
    }

    fun clearMcpServerUrl() {
        securePrefs.edit().remove(KEY_MCP_SERVER_URL).apply()
        _mcpDisplayFlow.value = "not set"
    }

    fun getCloudRulesUrl(): String? = prefs.getString(KEY_CLOUD_RULES_URL, null)?.trim()?.ifBlank { null }

    fun setCloudRulesUrl(rawUrl: String) {
        val cleaned = rawUrl.trim()
        if (cleaned.isEmpty()) {
            clearCloudRulesUrl()
            return
        }
        prefs.edit().putString(KEY_CLOUD_RULES_URL, cleaned).apply()
        _rulesDisplayFlow.value = computeUrlDisplay(cleaned)
    }

    fun clearCloudRulesUrl() {
        prefs.edit().remove(KEY_CLOUD_RULES_URL).remove(KEY_CLOUD_RULES_CACHE).apply()
        _rulesDisplayFlow.value = "not set"
    }

    fun getCachedCloudRules(): String = prefs.getString(KEY_CLOUD_RULES_CACHE, "")?.trim().orEmpty()

    fun setCachedCloudRules(text: String) {
        prefs.edit().putString(KEY_CLOUD_RULES_CACHE, text.trim().take(MAX_CLOUD_RULES_CHARS)).apply()
    }

    fun getVoice(): String {
        val saved = prefs.getString(KEY_VOICE, VisionConstants.DEFAULT_VOICE)
        return if (saved != null && saved in VisionConstants.ALL_VOICES) {
            saved
        } else {
            VisionConstants.DEFAULT_VOICE
        }
    }

    fun setVoice(voiceName: String) {
        if (voiceName !in VisionConstants.ALL_VOICES) return
        prefs.edit().putString(KEY_VOICE, voiceName).apply()
        _voiceFlow.value = voiceName
    }

    fun isWakeWordEnabled(): Boolean = prefs.getBoolean(KEY_WAKE_WORD, true)

    fun setWakeWordEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WAKE_WORD, enabled).apply()
        _wakeWordEnabledFlow.value = enabled
    }

    fun isDarkTheme(): Boolean = prefs.getBoolean(KEY_DARK_THEME, true)

    fun setDarkTheme(isDark: Boolean) {
        prefs.edit().putBoolean(KEY_DARK_THEME, isDark).apply()
        _isDarkThemeFlow.value = isDark
    }

    fun isDeepThinkingEnabled(): Boolean = prefs.getBoolean(KEY_DEEP_THINKING, true)

    fun setDeepThinkingEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEEP_THINKING, enabled).apply()
        _deepThinkingEnabledFlow.value = enabled
    }

    fun getUserName(): String = prefs.getString(KEY_USER_NAME, "")?.trim().orEmpty()

    fun getLanguage(): String = prefs.getString(KEY_LANGUAGE, "auto")?.trim().orEmpty().ifBlank { "auto" }

    fun hasShownBatteryPrompt(): Boolean = prefs.getBoolean(KEY_BATTERY_PROMPT_SHOWN, false)

    fun markBatteryPromptShown() {
        prefs.edit().putBoolean(KEY_BATTERY_PROMPT_SHOWN, true).apply()
    }

    private fun refreshKeyFlows() {
        _maskedApiKeyFlow.value = computeMaskedKey()
        _hasApiKeyFlow.value = !getApiKey().isNullOrBlank()
    }

    private fun refreshGithubFlows() {
        _maskedGithubTokenFlow.value = computeMaskedGithubToken()
    }

    private fun computeMaskedKey(): String {
        val key = getApiKey() ?: return "not set"
        return if (key.length <= 4) {
            "........"
        } else {
            "........" + key.takeLast(4)
        }
    }

    private fun computeMaskedGithubToken(): String {
        val tok = getGithubToken() ?: return "not set"
        return if (tok.length <= 4) {
            "........"
        } else {
            "........" + tok.takeLast(4)
        }
    }

    private fun computeUrlDisplay(raw: String?): String {
        val cleaned = raw?.substringBefore('|')?.trim().orEmpty()
        if (cleaned.isEmpty()) return "not set"
        return cleaned
            .removePrefix("https://")
            .removePrefix("http://")
            .take(22)
    }

    companion object {
        const val MAX_CLOUD_RULES_CHARS = 12_000
        private const val SECURE_PREFS_NAME = "vision_secure_prefs"
        private const val SETTINGS_PREFS_NAME = "vision_settings"
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_GITHUB_TOKEN = "github_pat_token"
        private const val KEY_MCP_SERVER_URL = "mcp_server_url"
        private const val KEY_CLOUD_RULES_URL = "cloud_rules_url"
        private const val KEY_CLOUD_RULES_CACHE = "cloud_rules_cache"
        private const val KEY_VOICE = "selected_voice"
        private const val KEY_WAKE_WORD = "wake_word_enabled"
        private const val KEY_DARK_THEME = "dark_theme"
        private const val KEY_DEEP_THINKING = "deep_thinking_enabled"
        private const val KEY_USER_NAME = "user_name"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_BATTERY_PROMPT_SHOWN = "battery_prompt_shown"
    }
}
