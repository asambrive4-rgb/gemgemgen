// 역할: Jetpack DataStore와 JSON을 활용하여 사용자의 프롬프트 실행 기록을 직전 백업 복구·쓰기 잠금·순서 역전 방지와 함께 영구 저장하고 불러옵니다.
package com.example.gemgemgen.automation.android

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.gemgemgen.automation.domain.PromptHistoryItem
import com.example.gemgemgen.automation.usecase.PromptHistoryRepository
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

private val Context.promptHistoryDataStore: DataStore<Preferences> by preferencesDataStore(
    name = DataStorePromptHistoryRepository.DATASTORE_NAME,
    corruptionHandler = defaultPreferencesCorruptionHandler()
)

class DataStorePromptHistoryRepository(
    private val dataStore: DataStore<Preferences>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val safetyNotifier: StorageSafetyNotifier? = null
) : PromptHistoryRepository {
    constructor(
        context: Context,
        safetyNotifier: StorageSafetyNotifier? = null
    ) : this(
        dataStore = context.applicationContext.promptHistoryDataStore,
        safetyNotifier = safetyNotifier
    )

    @Volatile
    private var cachedItems: List<PromptHistoryItem> = emptyList()

    @Volatile
    private var isWriteProtected: Boolean = false

    private val loadGate = DataStoreInitialLoadGate()
    private val writer = SerialDataStoreWriter(
        scope = scope,
        onWriteError = {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "프롬프트 기록 저장에 실패했습니다. 잠시 후 다시 시도해주세요."
            )
        }
    )

    val historyFlow: Flow<List<PromptHistoryItem>> = dataStore.safeData
        .map { preferences ->
            decodeHistoryItemsOrNull(preferences[KEY_HISTORY_ITEMS])
                ?: decodeHistoryItemsOrNull(preferences[KEY_HISTORY_ITEMS_BACKUP])
                ?: emptyList()
        }

    init {
        scope.launch {
            ensureLoadedSafelyAsync()
        }
    }

    private suspend fun loadInitialFromDataStore() {
        val preferences = dataStore.data.first()
        val raw = preferences[KEY_HISTORY_ITEMS]
        val parsed = decodeHistoryItemsOrNull(raw)
        cachedItems = when {
            raw.isNullOrBlank() -> {
                isWriteProtected = false
                emptyList()
            }
            parsed != null -> {
                isWriteProtected = false
                parsed
            }
            else -> {
                val backup = decodeHistoryItemsOrNull(preferences[KEY_HISTORY_ITEMS_BACKUP])
                if (backup != null) {
                    isWriteProtected = false
                    safetyNotifier?.notify(
                        storeName = DATASTORE_NAME,
                        message = "손상된 프롬프트 기록을 직전 백업본으로 자동 복구했습니다.",
                        severity = StorageSafetySeverity.INFO
                    )
                    backup
                } else {
                    isWriteProtected = true
                    safetyNotifier?.notify(
                        storeName = DATASTORE_NAME,
                        message = "프롬프트 기록 손상이 감지되어 기존 데이터 보호를 위해 저장을 차단했습니다."
                    )
                    emptyList()
                }
            }
        }
    }

    private suspend fun ensureLoadedSafelyAsync(): Boolean =
        loadGate.ensureLoadedSafely(
            loadBlock = ::loadInitialFromDataStore,
            onError = {
                isWriteProtected = true
                safetyNotifier?.notify(
                    storeName = DATASTORE_NAME,
                    message = "프롬프트 기록 저장소 읽기 오류로 기존 데이터 보호를 위해 저장을 차단했습니다."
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
                    message = "프롬프트 기록 저장소 읽기 오류로 기존 데이터 보호를 위해 저장을 차단했습니다."
                )
            }
        )

    override fun load(): List<PromptHistoryItem> {
        ensureLoadedSync()
        return cachedItems
    }

    override fun save(items: List<PromptHistoryItem>) {
        if (!ensureLoadedSync() || isWriteProtected) {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "프롬프트 기록 저장소 보호 상태여서 덮어쓰기를 차단했습니다."
            )
            return
        }
        cachedItems = items.toList()
        writer.enqueue {
            persistLatestItems()
        }
    }

    suspend fun saveAsync(items: List<PromptHistoryItem>) {
        if (!ensureLoadedSafelyAsync() || isWriteProtected) return
        cachedItems = items.toList()
        writer.writeNow {
            persistLatestItems()
        }
    }

    private suspend fun persistLatestItems() {
        val jsonString = serializeHistoryItems(cachedItems)
        dataStore.edit { preferences ->
            val previous = preferences[KEY_HISTORY_ITEMS]
            if (!previous.isNullOrBlank() && previous != jsonString && decodeHistoryItemsOrNull(previous) != null) {
                preferences[KEY_HISTORY_ITEMS_BACKUP] = previous
            }
            preferences[KEY_HISTORY_ITEMS] = jsonString
        }
    }

    private fun decodeHistoryItemsOrNull(jsonString: String?): List<PromptHistoryItem>? {
        if (jsonString.isNullOrBlank()) return null
        return runCatching {
            val jsonArray = Json.parseToJsonElement(jsonString).jsonArray
            jsonArray.mapNotNull { element ->
                val prompt = element.jsonPrimitive.content
                if (prompt.isNotBlank()) PromptHistoryItem(prompt = prompt) else null
            }
        }.getOrNull()
    }

    private fun serializeHistoryItems(items: List<PromptHistoryItem>): String {
        val array = buildJsonArray {
            items.forEach { item ->
                add(kotlinx.serialization.json.JsonPrimitive(item.prompt))
            }
        }
        return array.toString()
    }

    companion object {
        const val DATASTORE_NAME = "prompt_history"
        val KEY_HISTORY_ITEMS = stringPreferencesKey("history_items")
        val KEY_HISTORY_ITEMS_BACKUP = stringPreferencesKey("history_items_backup")
    }
}
