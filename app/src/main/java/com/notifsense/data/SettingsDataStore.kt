package com.notifsense.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.notifsense.core.AIMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.IOException

private val Context.notifSenseSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "notifsense_settings"
)

data class AppSettings(
    val llmReasoningEnabled: Boolean = false,
    val llamaModelPath: String? = null,
    val llmConfidenceThreshold: Float = 0.75f,
    val aiMode: AIMode = AIMode.FULL,
    val benchmarkModeEnabled: Boolean = false,
    val benchmarkIncludeLlm: Boolean = false,
    val privacyModeEnabled: Boolean = true,
    val llmCooldownUntilMs: Long? = null,
    val llmPermanentlyDisabled: Boolean = false,
    val suggestionRuleFlags: Set<String> = emptySet(),
    val dismissedSuggestionIds: Set<String> = emptySet()
)

object SettingsDataStore {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var appContext: Context? = null

    private val _settingsFlow = MutableStateFlow(AppSettings())
    val settingsFlow: StateFlow<AppSettings> = _settingsFlow.asStateFlow()

    private object Keys {
        val enableLlmReasoning = booleanPreferencesKey("enable_llm_reasoning")
        val llamaModelPath = stringPreferencesKey("llama_model_path")
        val llmConfidenceThreshold = floatPreferencesKey("llm_confidence_threshold")
        val aiMode = stringPreferencesKey("ai_mode")
        val benchmarkModeEnabled = booleanPreferencesKey("benchmark_mode_enabled")
        val benchmarkIncludeLlm = booleanPreferencesKey("benchmark_include_llm")
        val privacyModeEnabled = booleanPreferencesKey("privacy_mode_enabled")
        val llmCooldownUntilMs = longPreferencesKey("llm_cooldown_until_ms")
        val llmPermanentlyDisabled = booleanPreferencesKey("llm_permanently_disabled")
        val suggestionRuleFlags = stringSetPreferencesKey("suggestion_rule_flags")
        val dismissedSuggestions = stringSetPreferencesKey("dismissed_suggestions")
    }

    fun initialize(context: Context) {
        if (appContext != null) return
        synchronized(this) {
            if (appContext == null) {
                appContext = context.applicationContext
                scope.launch {
                    dataStore().data
                        .catch { throwable ->
                            if (throwable is IOException) {
                                emit(emptyPreferences())
                            } else {
                                throw throwable
                            }
                        }
                        .map { preferences ->
                            val rawDismissed = preferences[Keys.dismissedSuggestions].orEmpty()
                            AppSettings(
                                llmReasoningEnabled = preferences[Keys.enableLlmReasoning] ?: false,
                                llamaModelPath = preferences[Keys.llamaModelPath],
                                llmConfidenceThreshold = preferences[Keys.llmConfidenceThreshold]
                                    ?: 0.75f,
                                aiMode = AIMode.fromStorage(preferences[Keys.aiMode]),
                                benchmarkModeEnabled = preferences[Keys.benchmarkModeEnabled]
                                    ?: false,
                                benchmarkIncludeLlm = preferences[Keys.benchmarkIncludeLlm]
                                    ?: false,
                                privacyModeEnabled = preferences[Keys.privacyModeEnabled] ?: true,
                                llmCooldownUntilMs = preferences[Keys.llmCooldownUntilMs],
                                llmPermanentlyDisabled = preferences[Keys.llmPermanentlyDisabled]
                                    ?: false,
                                suggestionRuleFlags = preferences[Keys.suggestionRuleFlags].orEmpty(),
                                dismissedSuggestionIds = parseActiveDismissedSuggestionIds(
                                    rawDismissed,
                                    nowMs = System.currentTimeMillis()
                                )
                            )
                        }
                        .collect { settings ->
                            _settingsFlow.value = settings
                        }
                }
            }
        }
    }

    fun currentSettings(): AppSettings = _settingsFlow.value

    suspend fun setLlmReasoningEnabled(enabled: Boolean) {
        dataStore().edit { preferences ->
            preferences[Keys.enableLlmReasoning] = enabled
            if (enabled) {
                preferences[Keys.llmPermanentlyDisabled] = false
                preferences.remove(Keys.llmCooldownUntilMs)
            }
        }
    }

    fun setLlmReasoningEnabledAsync(enabled: Boolean) {
        scope.launch {
            setLlmReasoningEnabled(enabled)
        }
    }

    suspend fun setLlamaModelPath(path: String?) {
        dataStore().edit { preferences ->
            if (path.isNullOrBlank()) {
                preferences.remove(Keys.llamaModelPath)
            } else {
                preferences[Keys.llamaModelPath] = path
            }
        }
    }

    suspend fun setLlmConfidenceThreshold(value: Float) {
        dataStore().edit { preferences ->
            preferences[Keys.llmConfidenceThreshold] = value.coerceIn(0.05f, 0.99f)
        }
    }

    suspend fun setAiMode(mode: AIMode) {
        dataStore().edit { preferences ->
            preferences[Keys.aiMode] = mode.storageValue
        }
    }

    fun setAiModeAsync(mode: AIMode) {
        scope.launch {
            setAiMode(mode)
        }
    }

    suspend fun setBenchmarkModeEnabled(enabled: Boolean) {
        dataStore().edit { preferences ->
            preferences[Keys.benchmarkModeEnabled] = enabled
        }
    }

    fun setBenchmarkModeEnabledAsync(enabled: Boolean) {
        scope.launch {
            setBenchmarkModeEnabled(enabled)
        }
    }

    suspend fun setBenchmarkIncludeLlm(enabled: Boolean) {
        dataStore().edit { preferences ->
            preferences[Keys.benchmarkIncludeLlm] = enabled
        }
    }

    fun setBenchmarkIncludeLlmAsync(enabled: Boolean) {
        scope.launch {
            setBenchmarkIncludeLlm(enabled)
        }
    }

    suspend fun setPrivacyModeEnabled(enabled: Boolean) {
        dataStore().edit { preferences ->
            preferences[Keys.privacyModeEnabled] = enabled
        }
    }

    fun setPrivacyModeEnabledAsync(enabled: Boolean) {
        scope.launch {
            setPrivacyModeEnabled(enabled)
        }
    }

    suspend fun setLlmCooldownUntilMs(value: Long?) {
        dataStore().edit { preferences ->
            if (value == null || value <= 0L) {
                preferences.remove(Keys.llmCooldownUntilMs)
            } else {
                preferences[Keys.llmCooldownUntilMs] = value
            }
        }
    }

    suspend fun setLlmPermanentlyDisabled(disabled: Boolean) {
        dataStore().edit { preferences ->
            preferences[Keys.llmPermanentlyDisabled] = disabled
        }
    }

    suspend fun clearLlmFailSafeState() {
        dataStore().edit { preferences ->
            preferences[Keys.llmPermanentlyDisabled] = false
            preferences.remove(Keys.llmCooldownUntilMs)
        }
    }

    suspend fun acceptSuggestionAction(actionType: String) {
        if (actionType.isBlank()) return
        dataStore().edit { preferences ->
            val current = preferences[Keys.suggestionRuleFlags].orEmpty().toMutableSet()
            current += actionType.trim()
            preferences[Keys.suggestionRuleFlags] = current
        }
    }

    fun acceptSuggestionActionAsync(actionType: String) {
        scope.launch {
            acceptSuggestionAction(actionType)
        }
    }

    suspend fun dismissSuggestionFor7Days(
        suggestionId: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (suggestionId.isBlank()) return
        val expiresAt = nowMs + DISMISS_DURATION_MS
        dataStore().edit { preferences ->
            val existing = preferences[Keys.dismissedSuggestions].orEmpty()
            val filtered = existing.filterNot { entry ->
                entry.substringBefore(DISMISS_SEPARATOR) == suggestionId
            }.toMutableSet()
            filtered += encodeDismissedSuggestion(
                suggestionId = suggestionId.trim(),
                expiresAtMs = expiresAt
            )
            preferences[Keys.dismissedSuggestions] = filtered
        }
    }

    fun dismissSuggestionFor7DaysAsync(suggestionId: String) {
        scope.launch {
            dismissSuggestionFor7Days(suggestionId)
        }
    }

    suspend fun isSuggestionDismissed(
        suggestionId: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val raw = dataStore().data.map { preferences ->
            preferences[Keys.dismissedSuggestions].orEmpty()
        }.first()
        return parseActiveDismissedSuggestionIds(raw, nowMs).contains(suggestionId)
    }

    private fun dataStore(): DataStore<Preferences> {
        val context = appContext
            ?: error("SettingsDataStore.initialize(context) must be called before use.")
        return context.notifSenseSettingsDataStore
    }

    private fun parseActiveDismissedSuggestionIds(
        entries: Set<String>,
        nowMs: Long
    ): Set<String> {
        return entries.mapNotNull { entry ->
            val id = entry.substringBefore(DISMISS_SEPARATOR, missingDelimiterValue = "")
            val expiresText = entry.substringAfter(DISMISS_SEPARATOR, missingDelimiterValue = "")
            val expiresAt = expiresText.toLongOrNull()
            if (id.isBlank() || expiresAt == null || expiresAt <= nowMs) null else id
        }.toSet()
    }

    private fun encodeDismissedSuggestion(
        suggestionId: String,
        expiresAtMs: Long
    ): String {
        return "$suggestionId$DISMISS_SEPARATOR$expiresAtMs"
    }

    private const val DISMISS_SEPARATOR = "|"
    private const val DISMISS_DURATION_MS = 7L * 24L * 60L * 60L * 1000L
}
