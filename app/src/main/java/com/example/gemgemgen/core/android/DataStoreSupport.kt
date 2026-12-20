// 역할: 앱 전역 DataStore의 IOException/파일 손상(CorruptionException) 안전 처리, 재시도 가능한 초기 로드 게이트 및 순서 역전 방지 직렬 쓰기 실행기를 제공합니다.
package com.example.gemgemgen.core.android

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

fun defaultPreferencesCorruptionHandler(
    onCorrupted: (() -> Unit)? = null
): ReplaceFileCorruptionHandler<Preferences> = ReplaceFileCorruptionHandler {
    onCorrupted?.invoke()
    emptyPreferences()
}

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

    @Volatile
    private var lastLoadFailed: Boolean = false

    val isLoadedSuccessfully: Boolean
        get() = isInitialized && !lastLoadFailed

    fun markInitialized() {
        lastLoadFailed = false
        isInitialized = true
    }

    suspend fun ensureLoaded(loadBlock: suspend () -> Unit) {
        if (isInitialized) return
        initMutex.withLock {
            if (!isInitialized) {
                try {
                    loadBlock()
                    lastLoadFailed = false
                    isInitialized = true
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    lastLoadFailed = true
                    throw error
                }
            }
        }
    }

    fun awaitLoaded(loadBlock: suspend () -> Unit) {
        if (isInitialized) return
        runBlocking(Dispatchers.IO) {
            ensureLoaded(loadBlock)
        }
    }

    suspend fun ensureLoadedSafely(
        loadBlock: suspend () -> Unit,
        onError: (Exception) -> Unit
    ): Boolean {
        return try {
            ensureLoaded(loadBlock)
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onError(error)
            false
        }
    }

    fun awaitLoadedSafely(
        loadBlock: suspend () -> Unit,
        onError: (Exception) -> Unit
    ): Boolean {
        if (isInitialized) return true
        return runBlocking(Dispatchers.IO) {
            ensureLoadedSafely(loadBlock, onError)
        }
    }
}

/**
 * 빠른 연속 저장 시 이전 스냅샷이 최신 스냅샷을 덮어쓰는 순서 역전(Out-of-order write)을 막고,
 * 쓰기 도중 발생한 오류를 호출 측에 안전하게 전달하는 직렬 쓰기 실행기입니다.
 */
internal class SerialDataStoreWriter(
    private val scope: CoroutineScope,
    private val writeMutex: Mutex = Mutex(),
    private val onWriteError: ((Throwable) -> Unit)? = null
) {
    private val hasPendingWrite = AtomicBoolean(false)
    private val isDraining = AtomicBoolean(false)
    private val latestWriteAction = java.util.concurrent.atomic.AtomicReference<(suspend () -> Unit)?>(null)

    fun enqueue(writeLatest: suspend () -> Unit) {
        latestWriteAction.set(writeLatest)
        hasPendingWrite.set(true)
        if (!isDraining.compareAndSet(false, true)) return

        scope.launch {
            try {
                while (true) {
                    while (hasPendingWrite.getAndSet(false)) {
                        val action = latestWriteAction.get() ?: continue
                        writeMutex.withLock {
                            try {
                                action()
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Throwable) {
                                onWriteError?.invoke(error)
                            }
                        }
                    }
                    isDraining.set(false)
                    // 드레인 종료 직전 새 쓰기 요청이 들어왔으면 한 번 더 처리
                    if (!hasPendingWrite.get() || !isDraining.compareAndSet(false, true)) {
                        break
                    }
                }
            } catch (error: CancellationException) {
                isDraining.set(false)
                throw error
            }
        }
    }

    suspend fun writeNow(writeAction: suspend () -> Unit) {
        writeMutex.withLock {
            try {
                writeAction()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                onWriteError?.invoke(error)
                throw error
            }
        }
    }
}
