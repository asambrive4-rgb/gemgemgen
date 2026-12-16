// 역할: Jetpack DataStore를 통해 마지막 자동화 실행 스냅샷과 작성 중 프롬프트 임시 저장(Draft)을 순서 역전 방지·손상 방어와 함께 영구 저장하고 불러옵니다.
package com.example.gemgemgen.automation.android

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.usecase.LastRunSnapshot
import com.example.gemgemgen.automation.usecase.LastRunSnapshotRepository
import com.example.gemgemgen.core.AppDefaults
import com.example.gemgemgen.core.StorageSafetyNotifier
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

private val Context.lastRunSnapshotDataStore: DataStore<Preferences> by preferencesDataStore(
    name = DataStoreLastRunSnapshotRepository.DATASTORE_NAME,
    corruptionHandler = defaultPreferencesCorruptionHandler()
)

class DataStoreLastRunSnapshotRepository(
    private val dataStore: DataStore<Preferences>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val safetyNotifier: StorageSafetyNotifier? = null
) : LastRunSnapshotRepository {
    constructor(
        context: Context,
        safetyNotifier: StorageSafetyNotifier? = null
    ) : this(
        dataStore = context.applicationContext.lastRunSnapshotDataStore,
        safetyNotifier = safetyNotifier
    )

    @Volatile
    private var cachedSnapshot: LastRunSnapshot? = null

    @Volatile
    private var cachedDraft: String? = null

    @Volatile
    private var isWriteProtected: Boolean = false

    private val loadGate = DataStoreInitialLoadGate()
    private val writer = SerialDataStoreWriter(
        scope = scope,
        onWriteError = {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "마지막 프롬프트 스냅샷 저장에 실패했습니다. 잠시 후 다시 시도해주세요."
            )
        }
    )

    val snapshotFlow: Flow<LastRunSnapshot> = dataStore.safeData
        .map(::toSnapshot)

    init {
        scope.launch {
            ensureLoadedSafelyAsync()
        }
    }

    private fun toSnapshot(preferences: Preferences): LastRunSnapshot = LastRunSnapshot(
        promptTemplate = preferences[KEY_PROMPT_TEMPLATE].orEmpty(),
        repeatCountText = preferences[KEY_REPEAT_COUNT_TEXT].orEmpty(),
        targetApp = AutomationTargetApp.fromStorageValue(preferences[KEY_TARGET_APP].orEmpty()),
        flowImageCount = preferences[KEY_FLOW_IMAGE_COUNT] ?: AppDefaults.DEFAULT_FLOW_IMAGE_COUNT
    )

    private suspend fun loadInitialFromDataStore() {
        val preferences = dataStore.data.first()
        cachedSnapshot = toSnapshot(preferences)
        cachedDraft = preferences[KEY_DRAFT_PROMPT]?.takeIf { it.isNotBlank() }
        isWriteProtected = false
    }

    private suspend fun ensureLoadedSafelyAsync(): Boolean =
        loadGate.ensureLoadedSafely(
            loadBlock = ::loadInitialFromDataStore,
            onError = {
                isWriteProtected = true
                safetyNotifier?.notify(
                    storeName = DATASTORE_NAME,
                    message = "스냅샷 저장소 읽기 오류로 기존 데이터 보호를 위해 저장을 일시 차단했습니다."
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
                    message = "스냅샷 저장소 읽기 오류로 기존 데이터 보호를 위해 저장을 일시 차단했습니다."
                )
            }
        )

    override fun load(): LastRunSnapshot? {
        ensureLoadedSync()
        return cachedSnapshot
    }

    override fun save(snapshot: LastRunSnapshot) {
        if (!ensureLoadedSync() || isWriteProtected) {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "스냅샷 저장소 보호 상태여서 덮어쓰기를 차단했습니다."
            )
            return
        }
        cachedSnapshot = snapshot
        writer.enqueue {
            val latestSnapshot = cachedSnapshot ?: return@enqueue
            val latestDraft = cachedDraft
            dataStore.edit { preferences ->
                preferences[KEY_PROMPT_TEMPLATE] = latestSnapshot.promptTemplate
                preferences[KEY_REPEAT_COUNT_TEXT] = latestSnapshot.repeatCountText
                preferences[KEY_TARGET_APP] = latestSnapshot.targetApp.storageValue
                preferences[KEY_FLOW_IMAGE_COUNT] = latestSnapshot.flowImageCount
                if (latestDraft.isNullOrBlank()) {
                    preferences.remove(KEY_DRAFT_PROMPT)
                } else {
                    preferences[KEY_DRAFT_PROMPT] = latestDraft
                }
            }
        }
    }

    suspend fun saveAsync(snapshot: LastRunSnapshot) {
        if (!ensureLoadedSafelyAsync() || isWriteProtected) return
        cachedSnapshot = snapshot
        writer.writeNow {
            val latestSnapshot = cachedSnapshot ?: return@writeNow
            dataStore.edit { preferences ->
                preferences[KEY_PROMPT_TEMPLATE] = latestSnapshot.promptTemplate
                preferences[KEY_REPEAT_COUNT_TEXT] = latestSnapshot.repeatCountText
                preferences[KEY_TARGET_APP] = latestSnapshot.targetApp.storageValue
                preferences[KEY_FLOW_IMAGE_COUNT] = latestSnapshot.flowImageCount
            }
        }
    }

    override fun loadDraft(): String? {
        ensureLoadedSync()
        return cachedDraft
    }

    override fun saveDraft(draft: String) {
        if (!ensureLoadedSync() || isWriteProtected) return
        val normalized = draft.takeIf { it.isNotBlank() }
        if (cachedDraft == normalized) return
        cachedDraft = normalized
        enqueueDraftWrite()
    }

    override fun clearDraft() {
        if (!ensureLoadedSync() || isWriteProtected) return
        if (cachedDraft == null) return
        cachedDraft = null
        enqueueDraftWrite()
    }

    private fun enqueueDraftWrite() {
        writer.enqueue {
            val latestDraft = cachedDraft
            dataStore.edit { preferences ->
                if (latestDraft.isNullOrBlank()) {
                    preferences.remove(KEY_DRAFT_PROMPT)
                } else {
                    preferences[KEY_DRAFT_PROMPT] = latestDraft
                }
            }
        }
    }

    companion object {
        const val DATASTORE_NAME = "last_run_snapshot"
        val KEY_PROMPT_TEMPLATE = stringPreferencesKey("prompt_template")
        val KEY_REPEAT_COUNT_TEXT = stringPreferencesKey("repeat_count_text")
        val KEY_TARGET_APP = stringPreferencesKey("target_app")
        val KEY_FLOW_IMAGE_COUNT = intPreferencesKey("flow_image_count")
        val KEY_DRAFT_PROMPT = stringPreferencesKey("draft_prompt")
    }
}
