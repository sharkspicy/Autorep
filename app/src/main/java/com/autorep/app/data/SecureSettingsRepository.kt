package com.autorep.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AppSettings(
    val companyName: String = "我们公司",
    val hrName: String = "HR",
    val minDelayMs: Long = 1500L,
    val maxDelayMs: Long = 3200L,
    val autoClickSend: Boolean = true,
    val alwaysShowOverlay: Boolean = false,
    val aiBaseUrl: String = "https://api.deepseek.com/v1",
    val aiModel: String = "deepseek-chat",
    val aiApiKey: String = ""
)

class SecureSettingsRepository(context: Context) {

    private val prefs: SharedPreferences = createEncryptedPrefsOrFallback(context.applicationContext)

    private val _settingsFlow = MutableStateFlow(readSettings())
    val settingsFlow: StateFlow<AppSettings> = _settingsFlow.asStateFlow()

    val current: AppSettings
        get() = _settingsFlow.value

    fun update(transform: (AppSettings) -> AppSettings) {
        val updated = transform(_settingsFlow.value)
        val safeMin = updated.minDelayMs.coerceIn(500L, 10_000L)
        val safeMax = updated.maxDelayMs.coerceIn(safeMin, 15_000L)
        val normalized = updated.copy(
            minDelayMs = safeMin,
            maxDelayMs = safeMax,
            aiBaseUrl = updated.aiBaseUrl.trim().trimEnd('/'),
            aiModel = updated.aiModel.trim(),
            aiApiKey = updated.aiApiKey.trim()
        )
        prefs.edit()
            .putString(KEY_COMPANY_NAME, normalized.companyName)
            .putString(KEY_HR_NAME, normalized.hrName)
            .putLong(KEY_MIN_DELAY, normalized.minDelayMs)
            .putLong(KEY_MAX_DELAY, normalized.maxDelayMs)
            .putBoolean(KEY_AUTO_CLICK_SEND, normalized.autoClickSend)
            .putBoolean(KEY_ALWAYS_SHOW_OVERLAY, normalized.alwaysShowOverlay)
            .putString(KEY_AI_BASE_URL, normalized.aiBaseUrl)
            .putString(KEY_AI_MODEL, normalized.aiModel)
            .putString(KEY_AI_API_KEY, normalized.aiApiKey)
            .apply()
        _settingsFlow.value = normalized
    }

    private fun readSettings(): AppSettings {
        return AppSettings(
            companyName = prefs.getString(KEY_COMPANY_NAME, "我们公司") ?: "我们公司",
            hrName = prefs.getString(KEY_HR_NAME, "HR") ?: "HR",
            minDelayMs = prefs.getLong(KEY_MIN_DELAY, 1500L),
            maxDelayMs = prefs.getLong(KEY_MAX_DELAY, 3200L),
            autoClickSend = prefs.getBoolean(KEY_AUTO_CLICK_SEND, true),
            alwaysShowOverlay = prefs.getBoolean(KEY_ALWAYS_SHOW_OVERLAY, false),
            aiBaseUrl = prefs.getString(KEY_AI_BASE_URL, "https://api.deepseek.com/v1")
                ?: "https://api.deepseek.com/v1",
            aiModel = prefs.getString(KEY_AI_MODEL, "deepseek-chat") ?: "deepseek-chat",
            aiApiKey = prefs.getString(KEY_AI_API_KEY, "") ?: ""
        )
    }

    private fun createEncryptedPrefsOrFallback(appContext: Context): SharedPreferences {
        return runCatching {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                appContext,
                "autorep_secure_settings",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }.getOrElse {
            appContext.getSharedPreferences("autorep_fallback_settings", Context.MODE_PRIVATE)
        }
    }

    companion object {
        private const val KEY_COMPANY_NAME = "company_name"
        private const val KEY_HR_NAME = "hr_name"
        private const val KEY_MIN_DELAY = "min_delay_ms"
        private const val KEY_MAX_DELAY = "max_delay_ms"
        private const val KEY_AUTO_CLICK_SEND = "auto_click_send"
        private const val KEY_ALWAYS_SHOW_OVERLAY = "always_show_overlay"
        private const val KEY_AI_BASE_URL = "ai_base_url"
        private const val KEY_AI_MODEL = "ai_model"
        private const val KEY_AI_API_KEY = "ai_api_key"
    }
}
