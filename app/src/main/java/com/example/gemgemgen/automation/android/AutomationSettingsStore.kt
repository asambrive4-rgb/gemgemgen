// 역할: Jetpack DataStore를 통해 자동화 설정(클립보드 복사, 사이드바 열림 모드, 인스트럭션, 변주 프롬프트, CoT 디버깅 프롬프트, 자동 메모리 정리·누적 횟수·실패 후 정리 플래그 및 기본 임계값 마이그레이션)을 영구 저장하고 AutomationSettingsRepository 인터페이스를 구현합니다.
package com.example.gemgemgen.automation.android

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.gemgemgen.automation.domain.CotDebugPromptConfig
import com.example.gemgemgen.automation.domain.PromptInstructionConfig
import com.example.gemgemgen.automation.domain.SystemInstructionPrompt
import com.example.gemgemgen.automation.domain.VariationPromptConfig
import com.example.gemgemgen.automation.domain.replaceContent
import com.example.gemgemgen.automation.usecase.AutomationSettingsRepository
import com.example.gemgemgen.core.AppDefaults
import com.example.gemgemgen.core.android.defaultPreferencesCorruptionHandler
import com.example.gemgemgen.core.android.safeData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val Context.automationDataStore: DataStore<Preferences> by preferencesDataStore(
    name = AutomationSettingsStore.DATASTORE_NAME,
    corruptionHandler = defaultPreferencesCorruptionHandler()
)

/**
 * =========================================================================================
 * [주의: 사용자 명시적 요구 기능 - 임의 삭제 절대 금지]
 * - 기능: 자동화 시작 시 사용자의 원본 프롬프트 템플릿을 시스템 클립보드에 1회 백업할지 여부 제어
 * - 목적: 자동화 오류 발생 시 수동 복구 및 타 앱 수동 붙여넣기 편의성 제공
 * - 규칙: 성능 최적화, 클립보드 오염 방지, 미사용 코드 정리 등의 이유로 이 설정을
 *         삭제하거나 기본값을 false로 임의 변경하지 마세요.
 * =========================================================================================
 */
class AutomationSettingsStore(
    private val dataStore: DataStore<Preferences>,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : AutomationSettingsRepository {
    constructor(context: Context) : this(context.applicationContext.automationDataStore)

    override val copyPromptOnStart: Flow<Boolean> = dataStore.safeData
        .map { preferences ->
            preferences[KEY_COPY_PROMPT_ON_START] ?: DEFAULT_COPY_PROMPT_ON_START
        }

    @Volatile
    var isCopyPromptOnStartCached: Boolean = DEFAULT_COPY_PROMPT_ON_START
        private set

    init {
        scope.launch {
            runCatching {
                dataStore.edit { preferences ->
                    if (preferences[KEY_AUTO_MEMORY_CLEANUP_THRESHOLD_V2_MIGRATED] != true) {
                        if (preferences[KEY_AUTO_MEMORY_CLEANUP_THRESHOLD] == LEGACY_AUTO_MEMORY_CLEANUP_THRESHOLD) {
                            preferences[KEY_AUTO_MEMORY_CLEANUP_THRESHOLD] = DEFAULT_AUTO_MEMORY_CLEANUP_THRESHOLD
                        }
                        preferences[KEY_AUTO_MEMORY_CLEANUP_THRESHOLD_V2_MIGRATED] = true
                    }
                }
            }
        }
        scope.launch {
            copyPromptOnStart.collect { isCopyPromptOnStartCached = it }
        }
    }

    override suspend fun setCopyPromptOnStart(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[KEY_COPY_PROMPT_ON_START] = enabled
        }
    }

    override val geminiSidebarOpenMode: Flow<Boolean> = dataStore.safeData
        .map { preferences ->
            preferences[KEY_GEMINI_SIDEBAR_OPEN_MODE] ?: DEFAULT_GEMINI_SIDEBAR_OPEN_MODE
        }

    override suspend fun setGeminiSidebarOpenMode(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[KEY_GEMINI_SIDEBAR_OPEN_MODE] = enabled
        }
    }

    override val autoMemoryCleanupEnabled: Flow<Boolean> = dataStore.safeData
        .map { preferences ->
            preferences[KEY_AUTO_MEMORY_CLEANUP_ENABLED] ?: DEFAULT_AUTO_MEMORY_CLEANUP_ENABLED
        }

    override suspend fun setAutoMemoryCleanupEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[KEY_AUTO_MEMORY_CLEANUP_ENABLED] = enabled
        }
    }

    override val autoMemoryCleanupThreshold: Flow<Int> = dataStore.safeData
        .map { preferences ->
            val stored = preferences[KEY_AUTO_MEMORY_CLEANUP_THRESHOLD]
            val migrated = preferences[KEY_AUTO_MEMORY_CLEANUP_THRESHOLD_V2_MIGRATED] == true
            val resolved = when {
                !migrated && stored == LEGACY_AUTO_MEMORY_CLEANUP_THRESHOLD -> DEFAULT_AUTO_MEMORY_CLEANUP_THRESHOLD
                stored != null -> stored
                else -> DEFAULT_AUTO_MEMORY_CLEANUP_THRESHOLD
            }
            resolved.coerceIn(1, 999)
        }

    override suspend fun setAutoMemoryCleanupThreshold(threshold: Int) {
        val coerced = threshold.coerceIn(1, 999)
        dataStore.edit { preferences ->
            preferences[KEY_AUTO_MEMORY_CLEANUP_THRESHOLD] = coerced
            preferences[KEY_AUTO_MEMORY_CLEANUP_THRESHOLD_V2_MIGRATED] = true
        }
    }

    override val geminiGenerationCountSinceCleanup: Flow<Int> = dataStore.safeData
        .map { preferences ->
            (preferences[KEY_GEMINI_GENERATION_COUNT_SINCE_CLEANUP] ?: 0).coerceAtLeast(0)
        }

    override suspend fun setGeminiGenerationCountSinceCleanup(count: Int) {
        val coerced = count.coerceAtLeast(0)
        dataStore.edit { preferences ->
            preferences[KEY_GEMINI_GENERATION_COUNT_SINCE_CLEANUP] = coerced
        }
    }

    override val geminiMemoryCleanupRequiredAfterFailure: Flow<Boolean> = dataStore.safeData
        .map { preferences ->
            preferences[KEY_GEMINI_CLEANUP_REQUIRED_AFTER_FAILURE] ?: false
        }

    override suspend fun setGeminiMemoryCleanupRequiredAfterFailure(required: Boolean) {
        dataStore.edit { preferences ->
            preferences[KEY_GEMINI_CLEANUP_REQUIRED_AFTER_FAILURE] = required
        }
    }

    override val promptInstructionConfig: Flow<PromptInstructionConfig> = dataStore.safeData
        .map { preferences ->
            val top = preferences[KEY_TOP_INSTRUCTION] ?: SystemInstructionPrompt.text
            val bottom = preferences[KEY_BOTTOM_INSTRUCTION]
            PromptInstructionConfig(
                topInstruction = top,
                bottomInstruction = bottom
            )
        }

    override suspend fun setPromptInstructionConfig(config: PromptInstructionConfig) {
        dataStore.edit { preferences ->
            preferences[KEY_TOP_INSTRUCTION] = config.topInstruction
            if (config.bottomInstruction != null) {
                preferences[KEY_BOTTOM_INSTRUCTION] = config.bottomInstruction
            } else {
                preferences.remove(KEY_BOTTOM_INSTRUCTION)
            }
        }
    }

    suspend fun readPromptInstructionConfigOrThrow(): PromptInstructionConfig {
        val preferences = dataStore.data.first()
        return PromptInstructionConfig(
            topInstruction = preferences[KEY_TOP_INSTRUCTION] ?: SystemInstructionPrompt.text,
            bottomInstruction = preferences[KEY_BOTTOM_INSTRUCTION]
        )
    }

    suspend fun replaceInstructionText(
        searchText: String,
        replacementText: String,
        ignoreCase: Boolean = false
    ): Int {
        var changedCount = 0
        dataStore.edit { preferences ->
            val current = PromptInstructionConfig(
                topInstruction = preferences[KEY_TOP_INSTRUCTION] ?: SystemInstructionPrompt.text,
                bottomInstruction = preferences[KEY_BOTTOM_INSTRUCTION]
            )
            val (updated, count) = current.replaceContent(
                searchText = searchText,
                replacementText = replacementText,
                ignoreCase = ignoreCase
            )
            changedCount = count
            if (count > 0) {
                preferences[KEY_TOP_INSTRUCTION] = updated.topInstruction
                if (updated.bottomInstruction != null) {
                    preferences[KEY_BOTTOM_INSTRUCTION] = updated.bottomInstruction
                } else {
                    preferences.remove(KEY_BOTTOM_INSTRUCTION)
                }
            }
        }
        return changedCount
    }

    override val variationPromptConfig: Flow<VariationPromptConfig> = dataStore.safeData
        .map { preferences ->
            val prompt = preferences[KEY_VARIATION_PROMPT] ?: VariationPromptConfig.DEFAULT_VARIATION_PROMPT
            VariationPromptConfig(prompt = prompt)
        }

    override suspend fun setVariationPromptConfig(config: VariationPromptConfig) {
        dataStore.edit { preferences ->
            preferences[KEY_VARIATION_PROMPT] = config.prompt
        }
    }

    override val cotDebugPromptConfig: Flow<CotDebugPromptConfig> = dataStore.safeData
        .map { preferences ->
            val prompt = preferences[KEY_COT_DEBUG_PROMPT] ?: CotDebugPromptConfig.DEFAULT_COT_DEBUG_PROMPT
            CotDebugPromptConfig(prompt = prompt)
        }

    override suspend fun setCotDebugPromptConfig(config: CotDebugPromptConfig) {
        dataStore.edit { preferences ->
            preferences[KEY_COT_DEBUG_PROMPT] = config.prompt
        }
    }

    companion object {
        const val DATASTORE_NAME = "automation_settings"

        val KEY_COPY_PROMPT_ON_START = booleanPreferencesKey("copy_prompt_on_start")
        val KEY_GEMINI_SIDEBAR_OPEN_MODE = booleanPreferencesKey("gemini_sidebar_open_mode")
        val KEY_AUTO_MEMORY_CLEANUP_ENABLED = booleanPreferencesKey("auto_memory_cleanup_enabled")
        val KEY_AUTO_MEMORY_CLEANUP_THRESHOLD = intPreferencesKey("auto_memory_cleanup_threshold")
        val KEY_AUTO_MEMORY_CLEANUP_THRESHOLD_V2_MIGRATED = booleanPreferencesKey("auto_memory_cleanup_threshold_v2_migrated")
        val KEY_GEMINI_GENERATION_COUNT_SINCE_CLEANUP = intPreferencesKey("gemini_generation_count_since_cleanup")
        val KEY_GEMINI_CLEANUP_REQUIRED_AFTER_FAILURE = booleanPreferencesKey("gemini_cleanup_required_after_failure")
        val KEY_TOP_INSTRUCTION = stringPreferencesKey("top_instruction")
        val KEY_BOTTOM_INSTRUCTION = stringPreferencesKey("bottom_instruction")
        val KEY_VARIATION_PROMPT = stringPreferencesKey("variation_prompt")
        val KEY_COT_DEBUG_PROMPT = stringPreferencesKey("cot_debug_prompt")

        const val DEFAULT_COPY_PROMPT_ON_START = true
        const val DEFAULT_GEMINI_SIDEBAR_OPEN_MODE = AppDefaults.DEFAULT_GEMINI_SIDEBAR_OPEN_MODE
        const val DEFAULT_AUTO_MEMORY_CLEANUP_ENABLED = AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_ENABLED
        const val DEFAULT_AUTO_MEMORY_CLEANUP_THRESHOLD = AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_THRESHOLD
        const val LEGACY_AUTO_MEMORY_CLEANUP_THRESHOLD = 25

        @Volatile
        private var instance: AutomationSettingsStore? = null

        fun getInstance(context: Context): AutomationSettingsStore {
            return instance ?: synchronized(this) {
                instance ?: AutomationSettingsStore(context.applicationContext).also { instance = it }
            }
        }
    }
}
