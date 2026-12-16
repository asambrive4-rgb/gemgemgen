// 역할: Jetpack DataStore와 kotlinx.serialization을 활용하여 프롬프트 실험(연금술) 프리셋을 직전 정상본 백업·자동 복구·쓰기 잠금·순서 역전 방지와 함께 영구 저장합니다.
package com.example.gemgemgen.automation.android

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.gemgemgen.automation.domain.PromptExperimentPolicy
import com.example.gemgemgen.automation.domain.PromptExperimentPreset
import com.example.gemgemgen.automation.usecase.PromptExperimentRepository
import com.example.gemgemgen.core.StorageSafetyNotifier
import com.example.gemgemgen.core.StorageSafetySeverity
import com.example.gemgemgen.core.android.DataStoreInitialLoadGate
import com.example.gemgemgen.core.android.SerialDataStoreWriter
import com.example.gemgemgen.core.android.defaultPreferencesCorruptionHandler
import com.example.gemgemgen.core.android.safeData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.promptExperimentDataStore: DataStore<Preferences> by preferencesDataStore(
    name = PromptExperimentStore.DATASTORE_NAME,
    corruptionHandler = defaultPreferencesCorruptionHandler()
)

private val experimentJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    encodeDefaults = true
}

class PromptExperimentStore(
    private val dataStore: DataStore<Preferences>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val safetyNotifier: StorageSafetyNotifier? = null
) : PromptExperimentRepository {
    constructor(
        context: Context,
        safetyNotifier: StorageSafetyNotifier? = null
    ) : this(
        dataStore = context.applicationContext.promptExperimentDataStore,
        safetyNotifier = safetyNotifier
    )

    @Volatile
    private var cachedPresets: List<PromptExperimentPreset>? = null

    @Volatile
    private var cachedActivePresetId: String? = null

    @Volatile
    private var isWriteProtected: Boolean = false

    private val loadGate = DataStoreInitialLoadGate()
    private val writer = SerialDataStoreWriter(
        scope = scope,
        onWriteError = {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "실험 프리셋 저장에 실패했습니다. 잠시 후 다시 시도해주세요."
            )
        }
    )

    val presets: Flow<List<PromptExperimentPreset>> = dataStore.safeData
        .map { preferences ->
            decodePresetsOrNull(preferences[KEY_EXPERIMENT_PRESETS])
                ?: decodePresetsOrNull(preferences[KEY_EXPERIMENT_PRESETS_BACKUP])
                ?: listOf(PromptExperimentPolicy.defaultPreset())
        }

    init {
        scope.launch {
            ensureLoadedSafelyAsync()
        }
    }

    private suspend fun loadInitialFromDataStore() {
        val preferences = dataStore.data.first()
        val rawPresets = preferences[KEY_EXPERIMENT_PRESETS]
        val parsed = decodePresetsOrNull(rawPresets)

        cachedPresets = when {
            rawPresets.isNullOrBlank() -> listOf(PromptExperimentPolicy.defaultPreset())
            parsed != null -> {
                isWriteProtected = false
                parsed
            }
            else -> {
                val backup = decodePresetsOrNull(preferences[KEY_EXPERIMENT_PRESETS_BACKUP])
                if (backup != null) {
                    isWriteProtected = false
                    safetyNotifier?.notify(
                        storeName = DATASTORE_NAME,
                        message = "손상된 실험 프리셋을 직전 백업본으로 자동 복구했습니다.",
                        severity = StorageSafetySeverity.INFO
                    )
                    backup
                } else {
                    isWriteProtected = true
                    safetyNotifier?.notify(
                        storeName = DATASTORE_NAME,
                        message = "실험 프리셋 데이터 손상이 감지되어 기존 데이터 보호를 위해 저장을 차단했습니다."
                    )
                    listOf(PromptExperimentPolicy.defaultPreset())
                }
            }
        }
        cachedActivePresetId = preferences[KEY_ACTIVE_PRESET_ID]
    }

    private suspend fun ensureLoadedSafelyAsync(): Boolean =
        loadGate.ensureLoadedSafely(
            loadBlock = ::loadInitialFromDataStore,
            onError = {
                isWriteProtected = true
                safetyNotifier?.notify(
                    storeName = DATASTORE_NAME,
                    message = "실험 프리셋 저장소 읽기 오류로 기존 데이터 보호를 위해 저장을 차단했습니다."
                )
            }
        )

    private fun ensureLoadedSync(): Boolean =
        loadGate.awaitLoadedSafely(
            loadBlock = ::loadInitialFromDataStore,
            onError = {
                isWriteProtected = true
                safetyNotifier?.notify(
                    storeName = DATASTORE_NAME,
                    message = "실험 프리셋 저장소 읽기 오류로 기존 데이터 보호를 위해 저장을 차단했습니다."
                )
            }
        )

    override fun loadPresets(): List<PromptExperimentPreset> {
        ensureLoadedSync()
        return cachedPresets ?: listOf(PromptExperimentPolicy.defaultPreset())
    }

    override fun savePresets(presets: List<PromptExperimentPreset>) {
        if (!ensureLoadedSync() || isWriteProtected) {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "실험 프리셋 저장소 보호 상태여서 덮어쓰기를 차단했습니다."
            )
            return
        }
        cachedPresets = presets.ifEmpty { listOf(PromptExperimentPolicy.defaultPreset()) }
        writer.enqueue {
            persistLatestState()
        }
    }

    suspend fun savePresetsAsync(presets: List<PromptExperimentPreset>) {
        if (!ensureLoadedSafelyAsync() || isWriteProtected) {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "실험 프리셋 저장소 보호 상태여서 덮어쓰기를 차단했습니다."
            )
            return
        }
        cachedPresets = presets.ifEmpty { listOf(PromptExperimentPolicy.defaultPreset()) }
        writer.writeNow {
            persistLatestState()
        }
    }

    override fun loadActivePresetId(): String? {
        ensureLoadedSync()
        return cachedActivePresetId
    }

    override fun saveActivePresetId(presetId: String?) {
        if (!ensureLoadedSync() || isWriteProtected) return
        cachedActivePresetId = presetId
        writer.enqueue {
            persistLatestState()
        }
    }

    private suspend fun persistLatestState() {
        val latestPresets = cachedPresets
        val latestActiveId = cachedActivePresetId
        val presetsJson = latestPresets?.let(::serializePresets)
        dataStore.edit { preferences ->
            if (presetsJson != null) {
                val previous = preferences[KEY_EXPERIMENT_PRESETS]
                if (!previous.isNullOrBlank() && previous != presetsJson && decodePresetsOrNull(previous) != null) {
                    preferences[KEY_EXPERIMENT_PRESETS_BACKUP] = previous
                }
                preferences[KEY_EXPERIMENT_PRESETS] = presetsJson
            }
            if (latestActiveId.isNullOrBlank()) {
                preferences.remove(KEY_ACTIVE_PRESET_ID)
            } else {
                preferences[KEY_ACTIVE_PRESET_ID] = latestActiveId
            }
        }
    }

    private fun decodePresetsOrNull(jsonString: String?): List<PromptExperimentPreset>? {
        if (jsonString.isNullOrBlank()) return null
        return runCatching {
            val parsed = experimentJson.decodeFromString<List<PromptExperimentPreset>>(jsonString)
            val normalized = parsed.map { preset ->
                if (preset.id == PromptExperimentPolicy.DEFAULT_PRESET_ID && preset.items.isEmpty()) {
                    PromptExperimentPolicy.defaultPreset()
                } else {
                    preset
                }
            }
            normalized.ifEmpty { listOf(PromptExperimentPolicy.defaultPreset()) }
        }.getOrNull()
    }

    private fun serializePresets(presets: List<PromptExperimentPreset>): String {
        return experimentJson.encodeToString(presets)
    }

    companion object {
        const val DATASTORE_NAME = "prompt_experiments"
        val KEY_EXPERIMENT_PRESETS = stringPreferencesKey("experiment_presets")
        val KEY_EXPERIMENT_PRESETS_BACKUP = stringPreferencesKey("experiment_presets_backup")
        val KEY_ACTIVE_PRESET_ID = stringPreferencesKey("active_preset_id")
    }
}
