// 역할: 앱 전역 DataStore의 IOException 안전 처리 확장과 동시성 레이스를 방지하는 초기 로드 게이트를 제공합니다.
package com.example.gemgemgen.core.android

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

val DataStore<Preferences>.safeData: Flow<Preferences>
    get() = data.catch { exception ->
        if (exception is IOException) {
            emit(emptyPreferences())
        } else {
            throw exception
        }
    }

internal class DataStoreInitialLoadGate {
    private val initMutex = Mutex()

    @Volatile
    private var isInitialized: Boolean = false

    suspend fun ensureLoaded(loadBlock: suspend () -> Unit) {
        if (isInitialized) return
        initMutex.withLock {
            if (!isInitialized) {
                try {
                    loadBlock()
                } finally {
                    isInitialized = true
                }
            }
        }
    }

    fun awaitLoaded(loadBlock: suspend () -> Unit) {
        if (isInitialized) return
        runBlocking {
            ensureLoaded(loadBlock)
        }
    }
}
