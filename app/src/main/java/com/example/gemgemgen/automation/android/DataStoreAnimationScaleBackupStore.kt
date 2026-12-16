// 역할: Jetpack DataStore를 통해 자동화 실행 전 시스템 애니메이션 배율 백업 데이터를 손상 방어·직렬 쓰기와 함께 영구 저장하고 복구합니다.
package com.example.gemgemgen.automation.android

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.gemgemgen.automation.usecase.AnimationScaleBackupStore
import com.example.gemgemgen.automation.usecase.AnimationScales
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

private val Context.animationScaleBackupDataStore: DataStore<Preferences> by preferencesDataStore(
    name = DataStoreAnimationScaleBackupStore.DATASTORE_NAME,
    corruptionHandler = defaultPreferencesCorruptionHandler()
)

class DataStoreAnimationScaleBackupStore(
    private val dataStore: DataStore<Preferences>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : AnimationScaleBackupStore {
    constructor(context: Context) : this(context.applicationContext.animationScaleBackupDataStore)

    @Volatile
    private var cachedScales: AnimationScales? = null
    private val loadGate = DataStoreInitialLoadGate()
    private val writer = SerialDataStoreWriter(scope = scope)

    val scalesFlow: Flow<AnimationScales?> = dataStore.safeData
        .map { preferences ->
            if (preferences[KEY_HAS_BACKUP] != true) {
                null
            } else {
                AnimationScales(
                    windowScale = preferences[KEY_WINDOW_SCALE] ?: AnimationScales.DEFAULT_SCALE,
                    transitionScale = preferences[KEY_TRANSITION_SCALE] ?: AnimationScales.DEFAULT_SCALE,
                    animatorScale = preferences[KEY_ANIMATOR_SCALE] ?: AnimationScales.DEFAULT_SCALE
                )
            }
        }

    init {
        scope.launch {
            loadGate.ensureLoadedSafely(::loadInitialFromDataStore) {}
        }
    }

    private suspend fun loadInitialFromDataStore() {
        cachedScales = scalesFlow.first()
    }

    private fun ensureLoadedSync() {
        loadGate.awaitLoadedSafely(::loadInitialFromDataStore) {}
    }

    override fun load(): AnimationScales? {
        ensureLoadedSync()
        return cachedScales
    }

    override fun save(scales: AnimationScales) {
        ensureLoadedSync()
        cachedScales = scales
        writer.enqueue {
            persistLatestScales()
        }
    }

    suspend fun saveAsync(scales: AnimationScales) {
        loadGate.ensureLoadedSafely(::loadInitialFromDataStore) {}
        cachedScales = scales
        writer.writeNow {
            persistLatestScales()
        }
    }

    override fun clear() {
        ensureLoadedSync()
        cachedScales = null
        writer.enqueue {
            persistLatestScales()
        }
    }

    suspend fun clearAsync() {
        loadGate.ensureLoadedSafely(::loadInitialFromDataStore) {}
        cachedScales = null
        writer.writeNow {
            persistLatestScales()
        }
    }

    private suspend fun persistLatestScales() {
        val latest = cachedScales
        dataStore.edit { preferences ->
            if (latest == null) {
                preferences.clear()
            } else {
                preferences[KEY_HAS_BACKUP] = true
                preferences[KEY_WINDOW_SCALE] = latest.windowScale
                preferences[KEY_TRANSITION_SCALE] = latest.transitionScale
                preferences[KEY_ANIMATOR_SCALE] = latest.animatorScale
            }
        }
    }

    companion object {
        const val DATASTORE_NAME = "animation_scale_backup"
        val KEY_HAS_BACKUP = booleanPreferencesKey("has_backup")
        val KEY_WINDOW_SCALE = floatPreferencesKey("window_scale")
        val KEY_TRANSITION_SCALE = floatPreferencesKey("transition_scale")
        val KEY_ANIMATOR_SCALE = floatPreferencesKey("animator_scale")
    }
}
