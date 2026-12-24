// 역할: DataStore에 사용자가 만든 추천 방향 칩을 JSON으로 저장하고 불러옵니다.
package com.example.gemgemgen.analysis.android

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.gemgemgen.analysis.domain.AnalysisDirection
import com.example.gemgemgen.analysis.usecase.AnalysisCustomDirectionRepository
import com.example.gemgemgen.core.android.DataStoreInitialLoadGate
import com.example.gemgemgen.core.android.safeData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val Context.customDirectionDataStore: DataStore<Preferences> by preferencesDataStore(
    name = AndroidAnalysisCustomDirectionRepository.DATASTORE_NAME
)

class AndroidAnalysisCustomDirectionRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : AnalysisCustomDirectionRepository {
    constructor(
        context: Context,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    ) : this(context.applicationContext.customDirectionDataStore, scope)

    @Volatile
    private var cachedDirections: List<AnalysisDirection> = emptyList()
    private val loadGate = DataStoreInitialLoadGate()
    private val writeMutex = Mutex()

    init {
        scope.launch {
            loadGate.ensureLoaded(::loadInitialFromDataStore)
        }
    }

    private suspend fun loadInitialFromDataStore() {
        val preferences = dataStore.safeData.first()
        val raw = preferences[KEY_DIRECTIONS]
        if (!raw.isNullOrBlank()) {
            cachedDirections = runCatching {
                analysisJson.parseToJsonElement(raw).jsonArray.map { element ->
                    val item = element.jsonObject
                    AnalysisDirection(
                        id = item.getValue("id").jsonPrimitive.content,
                        title = item.getValue("title").jsonPrimitive.content,
                        hint = item.getValue("hint").jsonPrimitive.content
                    )
                }
            }.getOrDefault(emptyList())
        }
    }

    private fun ensureLoadedSync() {
        loadGate.awaitLoaded(::loadInitialFromDataStore)
    }

    override fun load(): List<AnalysisDirection> {
        ensureLoadedSync()
        return cachedDirections
    }

    override fun save(directions: List<AnalysisDirection>) {
        ensureLoadedSync()
        val snapshot = directions.toList()
        cachedDirections = snapshot
        val payload = JsonArray(snapshot.map { it.toJson() }).toString()
        scope.launch {
            writeMutex.withLock {
                dataStore.edit { it[KEY_DIRECTIONS] = payload }
            }
        }
    }

    private fun AnalysisDirection.toJson(): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("title", JsonPrimitive(title))
        put("hint", JsonPrimitive(hint))
    }

    companion object {
        const val DATASTORE_NAME = "gemgemgen_analysis_custom_directions"
        val KEY_DIRECTIONS = stringPreferencesKey("directions")
    }
}
