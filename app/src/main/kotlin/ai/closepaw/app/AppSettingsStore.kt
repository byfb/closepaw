package ai.closepaw.app

import android.content.Context
import androidx.core.content.edit
import ai.closepaw.llm.ModelReasoning
import ai.closepaw.llm.ModelCatalog
import ai.closepaw.protocol.ApprovalMode
import ai.closepaw.protocol.AppTier
import ai.closepaw.protocol.LLMBackendType
import ai.closepaw.protocol.PlatformMode
import ai.closepaw.ui.settings.AVAILABLE_LOCAL_MODELS
import ai.closepaw.ui.settings.LocalModelOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

data class AppSettings(
        val selectedModel: String,
        val debugMode: Boolean,
        val perceptionMode: String,
        val llmBackend: LLMBackendType,
        val localModel: LocalModelOption,
        val platformMode: PlatformMode,
        val traceEnabled: Boolean,
        val browserScriptEnabled: Boolean,
        val termuxShellEnabled: Boolean,
        val openaiBaseUrl: String,
        val otherBaseUrl: String,
        val otherModelId: String,
        val approvalMode: ApprovalMode,
        val reasoningEfforts: Map<String, String> = emptyMap(),
        val coreInstructions: String = "",
        val liveVoice: ai.closepaw.voice.LiveVoicePreferences = ai.closepaw.voice.LiveVoicePreferences(),
        val chatHistoryEnabled: Boolean = AppSettingsStore.DEFAULT_CHAT_HISTORY_ENABLED,
        val fastModeModels: Set<String> = emptySet(),
)

class AppSettingsStore(private val context: Context) {
    companion object {
        private const val PREFS_NAME = "agent_prefs"

        private const val KEY_MODEL = "model"
        private const val KEY_REASONING_EFFORT_PREFIX = "reasoning_effort:"
        private const val KEY_FAST_MODE_MODELS = "fast_mode_models"
        private const val KEY_DEBUG_MODE = "debug_mode"
        private const val KEY_SCREENSHOT_INPUT = "screenshot_input"
        private const val KEY_PERCEPTION_MODE = "perception_mode"
        private const val KEY_LLM_BACKEND = "llm_backend"
        private const val KEY_LOCAL_MODEL_ID = "local_model_id"
        private const val KEY_PLATFORM_MODE = "platform_mode"
        private const val KEY_USER_APP_OVERRIDES = "user_app_overrides"
        private const val KEY_APP_ACCESS_FILTER = "app_access_filter"
        private const val KEY_TRACE_ENABLED = "trace_enabled"
        private const val KEY_BROWSER_SCRIPT_ENABLED = "browser_script_enabled"
        private const val KEY_TERMUX_SHELL_ENABLED = "termux_shell_enabled"
        private const val KEY_OPENAI_BASE_URL = "openai_base_url"
        private const val KEY_OTHER_BASE_URL = "other_base_url"
        private const val KEY_OTHER_MODEL_ID = "other_model_id"
        private const val KEY_DISABLED_AGENT_SKILLS = "disabled_agent_skills"
        private const val KEY_APPROVAL_MODE = "approval_mode"
        private const val KEY_ON_SCREEN_QUESTIONS = "on_screen_questions"
        private const val KEY_CHAT_HISTORY_ENABLED = "chat_history_enabled"

        const val DEFAULT_MODEL = ModelCatalog.DEFAULT_MODEL
        const val DEFAULT_DEBUG_MODE = false
        const val DEFAULT_PERCEPTION_MODE = "tree_first"
        val DEFAULT_LLM_BACKEND = LLMBackendType.OPENAI
        val DEFAULT_LOCAL_MODEL: LocalModelOption = AVAILABLE_LOCAL_MODELS.first()
        val DEFAULT_PLATFORM_MODE = PlatformMode.ACCESSIBILITY
        const val DEFAULT_TRACE_ENABLED = false
        const val DEFAULT_BROWSER_SCRIPT_ENABLED = false
        const val DEFAULT_TERMUX_SHELL_ENABLED = true
        const val DEFAULT_CHAT_HISTORY_ENABLED = true
        val DEFAULT_APPROVAL_MODE = ApprovalMode.SMART
    }

    private val _termuxShellEnabled = MutableStateFlow(loadTermuxShellEnabled())
    val termuxShellEnabled: StateFlow<Boolean> = _termuxShellEnabled.asStateFlow()

    private val _browserScriptEnabled = MutableStateFlow(loadBrowserScriptEnabled())
    val browserScriptEnabled: StateFlow<Boolean> = _browserScriptEnabled.asStateFlow()

    private val _disabledAgentSkills = MutableStateFlow(loadDisabledAgentSkills())
    val disabledAgentSkills: StateFlow<Set<String>> = _disabledAgentSkills.asStateFlow()

    // Serializes setSkillDisabled so concurrent toggles from the UI cannot lose entries
    // via the read-modify-write between _disabledAgentSkills.value and the prefs commit.
    private val disabledSkillsMutex = Mutex()

    /** Plain prefs for non-secret settings only (model, turns, mode, etc.). */
    private fun prefs() = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): AppSettings {
        val prefs = prefs()

        val storedModel = prefs.getString(KEY_MODEL, DEFAULT_MODEL) ?: DEFAULT_MODEL
        val selectedModel = ModelCatalog.migrateRetiredModel(storedModel)
        if (selectedModel != storedModel) {
            prefs.edit().putString(KEY_MODEL, selectedModel)
                .remove(KEY_REASONING_EFFORT_PREFIX + storedModel).apply()
        }
        val debugMode = prefs.getBoolean(KEY_DEBUG_MODE, DEFAULT_DEBUG_MODE)
        val perceptionMode =
                prefs.getString(KEY_PERCEPTION_MODE, null)
                        ?: when {
                            !prefs.contains(KEY_SCREENSHOT_INPUT) -> DEFAULT_PERCEPTION_MODE
                            prefs.getBoolean(KEY_SCREENSHOT_INPUT, false) -> "hybrid"
                            else -> "accessibility_only"
                        }

        val backendName =
                prefs.getString(KEY_LLM_BACKEND, DEFAULT_LLM_BACKEND.name)
                        ?: DEFAULT_LLM_BACKEND.name
        val llmBackend =
                try {
                    LLMBackendType.valueOf(backendName)
                } catch (e: Exception) {
                    DEFAULT_LLM_BACKEND
                }

        val localModelId = prefs.getString(KEY_LOCAL_MODEL_ID, null)
        val localModel = localModelId?.let { id ->
            AVAILABLE_LOCAL_MODELS.find { it.id == id }
        } ?: DEFAULT_LOCAL_MODEL
        val platformModeName = prefs.getString(KEY_PLATFORM_MODE, DEFAULT_PLATFORM_MODE.name)
                ?: DEFAULT_PLATFORM_MODE.name
        val platformMode = try {
            PlatformMode.valueOf(platformModeName)
        } catch (_: Exception) {
            DEFAULT_PLATFORM_MODE
        }
        val traceEnabled = prefs.getBoolean(KEY_TRACE_ENABLED, DEFAULT_TRACE_ENABLED)
        val browserScriptEnabled =
                prefs.getBoolean(KEY_BROWSER_SCRIPT_ENABLED, DEFAULT_BROWSER_SCRIPT_ENABLED)
        val termuxShellEnabled = prefs.getBoolean(
                KEY_TERMUX_SHELL_ENABLED,
                DEFAULT_TERMUX_SHELL_ENABLED
        )
        val openaiBaseUrl = prefs.getString(KEY_OPENAI_BASE_URL, "") ?: ""
        val otherBaseUrl = prefs.getString(KEY_OTHER_BASE_URL, "") ?: ""
        val otherModelId = prefs.getString(KEY_OTHER_MODEL_ID, "") ?: ""
        val approvalModeName = prefs.getString(KEY_APPROVAL_MODE, DEFAULT_APPROVAL_MODE.name)
                ?: DEFAULT_APPROVAL_MODE.name
        val approvalMode = try {
            val parsed = ApprovalMode.valueOf(approvalModeName)
            if (parsed == ApprovalMode.ALWAYS_ASK) DEFAULT_APPROVAL_MODE else parsed
        } catch (_: Exception) {
            DEFAULT_APPROVAL_MODE
        }

        return AppSettings(
                chatHistoryEnabled = loadChatHistoryEnabled(),
                selectedModel = selectedModel,
                debugMode = debugMode,
                perceptionMode = perceptionMode,
                llmBackend = llmBackend,
                localModel = localModel,
                platformMode = platformMode,
                traceEnabled = traceEnabled,
                browserScriptEnabled = browserScriptEnabled,
                termuxShellEnabled = termuxShellEnabled,
                openaiBaseUrl = openaiBaseUrl,
                otherBaseUrl = otherBaseUrl,
                otherModelId = otherModelId,
                approvalMode = approvalMode,
                fastModeModels = prefs.getStringSet(KEY_FAST_MODE_MODELS, emptySet()).orEmpty().toSet(),
                reasoningEfforts = prefs.all.mapNotNull { (key, value) ->
                    if (key.startsWith(KEY_REASONING_EFFORT_PREFIX) && value is String && ModelReasoning.isValid(value)) {
                        key.removePrefix(KEY_REASONING_EFFORT_PREFIX) to value
                    } else null
                }.toMap(),
                liveVoice = loadLiveVoice(),
                coreInstructions = loadCoreInstructions(),
        )
    }

    fun loadLiveVoice(): ai.closepaw.voice.LiveVoicePreferences {
        val saved = prefs()
        return ai.closepaw.voice.LiveVoicePreferences(
            onScreenQuestions = loadOnScreenQuestions(),
            voice = ai.closepaw.voice.LiveVoice.entries.firstOrNull { it.id == saved.getString("live_voice", null) }
                ?: ai.closepaw.voice.LiveVoice.COVE,
            language = ai.closepaw.voice.LiveLanguage.entries.firstOrNull { it.name == saved.getString("live_language", null) }
                ?: ai.closepaw.voice.LiveLanguage.AUTO,
            customInstructions = saved.getString("live_instructions", "").orEmpty().take(ai.closepaw.protocol.CustomInstructions.MAX_LENGTH),
            tone = ai.closepaw.voice.LiveTone.entries.firstOrNull { it.name == saved.getString("live_tone", null) }
                ?: ai.closepaw.voice.LiveTone.NATURAL,
        )
    }

    fun saveLiveVoice(value: ai.closepaw.voice.LiveVoicePreferences) {
        prefs().edit().putString("live_voice", value.voice.id)
            .putBoolean(KEY_ON_SCREEN_QUESTIONS, value.onScreenQuestions)
            .putString("live_language", value.language.name).putString("live_tone", value.tone.name)
            .putString("live_instructions", value.customInstructions.take(ai.closepaw.protocol.CustomInstructions.MAX_LENGTH)).apply()
    }

    fun loadOnScreenQuestions(): Boolean = prefs().getBoolean(KEY_ON_SCREEN_QUESTIONS, true)

    fun loadChatHistoryEnabled(): Boolean = prefs().getBoolean(KEY_CHAT_HISTORY_ENABLED, DEFAULT_CHAT_HISTORY_ENABLED)

    fun saveChatHistoryEnabled(value: Boolean) {
        prefs().edit { putBoolean(KEY_CHAT_HISTORY_ENABLED, value) }
    }

    fun onScreenQuestionChanges() = kotlinx.coroutines.flow.callbackFlow {
        val settings = prefs()
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_ON_SCREEN_QUESTIONS || key == null) trySend(loadOnScreenQuestions())
        }
        settings.registerOnSharedPreferenceChangeListener(listener)
        trySend(loadOnScreenQuestions())
        awaitClose { settings.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun loadCoreInstructions(): String =
        prefs().getString("core_instructions", "").orEmpty().take(ai.closepaw.protocol.CustomInstructions.MAX_LENGTH)

    fun saveCoreInstructions(value: String) {
        prefs().edit().putString("core_instructions", value.take(ai.closepaw.protocol.CustomInstructions.MAX_LENGTH)).apply()
    }

    fun loadTermuxShellEnabled(): Boolean =
        prefs().getBoolean(KEY_TERMUX_SHELL_ENABLED, DEFAULT_TERMUX_SHELL_ENABLED)

    suspend fun setTermuxShellEnabled(value: Boolean) {
        withContext(Dispatchers.IO) {
            prefs().edit().putBoolean(KEY_TERMUX_SHELL_ENABLED, value).apply()
        }
        _termuxShellEnabled.value = value
    }

    fun loadBrowserScriptEnabled(): Boolean =
        prefs().getBoolean(KEY_BROWSER_SCRIPT_ENABLED, DEFAULT_BROWSER_SCRIPT_ENABLED)

    suspend fun setBrowserScriptEnabled(value: Boolean) {
        withContext(Dispatchers.IO) {
            prefs().edit().putBoolean(KEY_BROWSER_SCRIPT_ENABLED, value).apply()
        }
        _browserScriptEnabled.value = value
    }

    fun saveModel(value: String) {
        prefs().edit().putString(KEY_MODEL, value).apply()
    }

    fun saveFastModeModels(models: Set<String>) {
        prefs().edit { putStringSet(KEY_FAST_MODE_MODELS, models) }
    }

    fun saveReasoningEffort(model: String, value: String?) {
        require(value == null || ModelReasoning.isValid(value)) { "Invalid reasoning effort" }
        val editor = prefs().edit()
        val key = KEY_REASONING_EFFORT_PREFIX + model
        if (value == null) editor.remove(key) else editor.putString(key, value)
        editor.apply()
    }

    fun saveDebugMode(value: Boolean) {
        prefs().edit().putBoolean(KEY_DEBUG_MODE, value).apply()
    }

    fun saveTraceEnabled(value: Boolean) {
        prefs().edit().putBoolean(KEY_TRACE_ENABLED, value).apply()
    }

    fun saveBrowserScriptEnabled(value: Boolean) {
        prefs().edit().putBoolean(KEY_BROWSER_SCRIPT_ENABLED, value).apply()
        _browserScriptEnabled.value = value
    }

    fun savePerceptionMode(value: String) {
        prefs().edit().putString(KEY_PERCEPTION_MODE, value).apply()
    }

    fun saveOpenaiBaseUrl(value: String) {
        if (value.isBlank()) {
            prefs().edit().remove(KEY_OPENAI_BASE_URL).apply()
        } else {
            prefs().edit().putString(KEY_OPENAI_BASE_URL, value).apply()
        }
    }

    fun saveOtherBaseUrl(value: String) {
        if (value.isBlank()) {
            prefs().edit().remove(KEY_OTHER_BASE_URL).apply()
        } else {
            prefs().edit().putString(KEY_OTHER_BASE_URL, value).apply()
        }
    }

    fun saveOtherModelId(value: String) {
        if (value.isBlank()) {
            prefs().edit().remove(KEY_OTHER_MODEL_ID).apply()
        } else {
            prefs().edit().putString(KEY_OTHER_MODEL_ID, value).apply()
        }
    }


    fun saveBackend(value: LLMBackendType) {
        prefs().edit().putString(KEY_LLM_BACKEND, value.name).apply()
    }

    fun savePlatformMode(value: PlatformMode) {
        prefs().edit().putString(KEY_PLATFORM_MODE, value.name).apply()
    }

    fun saveApprovalMode(value: ApprovalMode) {
        prefs().edit().putString(KEY_APPROVAL_MODE, value.name).apply()
    }

    fun saveLocalModel(model: LocalModelOption) {
        prefs().edit().putString(KEY_LOCAL_MODEL_ID, model.id).apply()
    }

    // ===== User app overrides =====

    fun loadAppAccessFilter(): AppTier? =
        prefs().getString(KEY_APP_ACCESS_FILTER, null)?.let(AppTier::fromString)

    fun saveAppAccessFilter(tier: AppTier?) {
        prefs().edit().putString(KEY_APP_ACCESS_FILTER, tier?.name).apply()
    }

    fun loadUserAppOverrides(): Map<String, AppTier> {
        val raw = prefs().getString(KEY_USER_APP_OVERRIDES, null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            buildMap {
                for (key in obj.keys()) {
                    val tier = AppTier.fromString(obj.optString(key))
                    if (tier != null) put(key, tier)
                }
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    /** Returns after the snapshot reaches disk, or throws if the write failed. */
    suspend fun saveUserAppOverrides(overrides: Map<String, AppTier>) {
        withContext(Dispatchers.IO) {
            val editor = prefs().edit()
            if (overrides.isEmpty()) {
                editor.remove(KEY_USER_APP_OVERRIDES)
            } else {
                val obj = JSONObject()
                for ((pkg, tier) in overrides) obj.put(pkg, tier.name)
                editor.putString(KEY_USER_APP_OVERRIDES, obj.toString())
            }
            if (!editor.commit()) throw IOException("Could not save app access rules")
        }
    }

    // ===== Disabled agent skills =====

    fun loadDisabledAgentSkills(): Set<String> {
        val raw = prefs().getString(KEY_DISABLED_AGENT_SKILLS, null) ?: return emptySet()
        return try {
            val arr = JSONArray(raw)
            buildSet {
                for (i in 0 until arr.length()) {
                    val name = arr.optString(i)
                    if (name.isNotEmpty()) add(name)
                }
            }
        } catch (_: Exception) {
            emptySet()
        }
    }

    suspend fun setSkillDisabled(name: String, disabled: Boolean) = disabledSkillsMutex.withLock {
        val current = _disabledAgentSkills.value
        val next = if (disabled) current + name else current - name
        if (next == current) return@withLock
        withContext(Dispatchers.IO) {
            val editor = prefs().edit()
            if (next.isEmpty()) {
                editor.remove(KEY_DISABLED_AGENT_SKILLS).apply()
            } else {
                val arr = JSONArray()
                next.forEach { arr.put(it) }
                editor.putString(KEY_DISABLED_AGENT_SKILLS, arr.toString()).apply()
            }
        }
        _disabledAgentSkills.value = next
    }
}
