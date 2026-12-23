// 역할: Jetpack DataStore와 kotlinx.serialization을 활용하여 프롬프트 상용구(스니펫)와 카테고리를 직전 정상본 백업·자동 복구·쓰기 잠금·순서 역전 방지와 함께 영구 저장합니다.
package com.example.gemgemgen.automation.android

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.gemgemgen.automation.domain.PromptSnippet
import com.example.gemgemgen.automation.domain.replaceContent
import com.example.gemgemgen.automation.usecase.PromptSnippetRepository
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.promptSnippetDataStore: DataStore<Preferences> by preferencesDataStore(
    name = PromptSnippetStore.DATASTORE_NAME,
    corruptionHandler = defaultPreferencesCorruptionHandler()
)

private val snippetJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    encodeDefaults = true
}

class PromptSnippetStore(
    private val dataStore: DataStore<Preferences>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val safetyNotifier: StorageSafetyNotifier? = null
) : PromptSnippetRepository {
    constructor(
        context: Context,
        safetyNotifier: StorageSafetyNotifier? = null
    ) : this(
        dataStore = context.applicationContext.promptSnippetDataStore,
        safetyNotifier = safetyNotifier
    )

    @Volatile
    private var cachedSnippets: List<PromptSnippet>? = null

    @Volatile
    private var cachedCategories: List<String>? = null

    @Volatile
    private var isWriteProtected: Boolean = false

    private val loadGate = DataStoreInitialLoadGate()
    private val externalMutationMutex = Mutex()
    private val writer = SerialDataStoreWriter(
        scope = scope,
        onWriteError = {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "상용구 저장에 실패했습니다. 잠시 후 다시 시도해주세요."
            )
        }
    )

    val snippets: Flow<List<PromptSnippet>> = dataStore.safeData
        .map { preferences ->
            decodeSnippetsOrNull(preferences[KEY_SNIPPET_ITEMS])
                ?: decodeSnippetsOrNull(preferences[KEY_SNIPPET_ITEMS_BACKUP])
                ?: emptyList()
        }

    val categories: Flow<List<String>> = dataStore.safeData
        .map { preferences ->
            decodeCategoriesOrNull(preferences[KEY_SNIPPET_CATEGORIES])
                ?: decodeCategoriesOrNull(preferences[KEY_SNIPPET_CATEGORIES_BACKUP])
                ?: emptyList()
        }

    init {
        scope.launch {
            ensureLoadedSafelyAsync()
        }
    }

    private suspend fun loadInitialFromDataStore() {
        val preferences = dataStore.data.first()
        var writeProtectNeeded = false
        var recoveredFromBackup = false

        val rawSnippets = preferences[KEY_SNIPPET_ITEMS]
        val parsedSnippets = decodeSnippetsOrNull(rawSnippets)
        cachedSnippets = when {
            rawSnippets.isNullOrBlank() -> emptyList()
            parsedSnippets != null -> parsedSnippets
            else -> {
                val backupSnippets = decodeSnippetsOrNull(preferences[KEY_SNIPPET_ITEMS_BACKUP])
                if (backupSnippets != null) {
                    recoveredFromBackup = true
                    backupSnippets
                } else {
                    writeProtectNeeded = true
                    emptyList()
                }
            }
        }

        val rawCategories = preferences[KEY_SNIPPET_CATEGORIES]
        val parsedCategories = decodeCategoriesOrNull(rawCategories)
        cachedCategories = when {
            rawCategories.isNullOrBlank() -> emptyList()
            parsedCategories != null -> parsedCategories
            else -> {
                val backupCategories = decodeCategoriesOrNull(preferences[KEY_SNIPPET_CATEGORIES_BACKUP])
                if (backupCategories != null) {
                    recoveredFromBackup = true
                    backupCategories
                } else {
                    writeProtectNeeded = true
                    emptyList()
                }
            }
        }

        isWriteProtected = writeProtectNeeded
        if (recoveredFromBackup && !writeProtectNeeded) {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "손상된 상용구 데이터를 직전 백업본으로 자동 복구했습니다.",
                severity = StorageSafetySeverity.INFO
            )
        } else if (writeProtectNeeded) {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "상용구 데이터 손상이 감지되어 기존 데이터 보호를 위해 저장을 차단했습니다."
            )
        }
    }

    private suspend fun ensureLoadedSafelyAsync(): Boolean =
        loadGate.ensureLoadedSafely(
            loadBlock = ::loadInitialFromDataStore,
            onError = {
                isWriteProtected = true
                safetyNotifier?.notify(
                    storeName = DATASTORE_NAME,
                    message = "상용구 저장소 읽기 오류로 기존 데이터 보호를 위해 저장을 차단했습니다."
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
                    message = "상용구 저장소 읽기 오류로 기존 데이터 보호를 위해 저장을 차단했습니다."
                )
            }
        )

    override fun observeSnippets(): Flow<List<PromptSnippet>> = snippets

    override fun load(): List<PromptSnippet> {
        ensureLoadedSync()
        return cachedSnippets ?: emptyList()
    }

    suspend fun loadAsyncOrThrow(): List<PromptSnippet> {
        if (!ensureLoadedSafelyAsync() || isWriteProtected) {
            throw IllegalStateException("상용구 저장소가 보호 상태이거나 읽기에 실패했습니다.")
        }
        return cachedSnippets.orEmpty()
    }

    suspend fun replaceContentAtomically(
        searchText: String,
        replacementText: String,
        ignoreCase: Boolean = false
    ): Int = externalMutationMutex.withLock {
        val current = loadAsyncOrThrow()
        val (updated, changedCount) = current.replaceContent(
            searchText = searchText,
            replacementText = replacementText,
            ignoreCase = ignoreCase
        )
        if (changedCount > 0) {
            val previous = cachedSnippets
            cachedSnippets = updated.toList()
            try {
                writer.writeNow {
                    persistLatestState()
                }
            } catch (error: Throwable) {
                cachedSnippets = previous
                throw error
            }
        }
        changedCount
    }

    override fun save(snippets: List<PromptSnippet>) {
        if (!ensureLoadedSync() || isWriteProtected) {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "상용구 저장소 보호 상태여서 덮어쓰기를 차단했습니다."
            )
            return
        }
        cachedSnippets = snippets.toList()
        writer.enqueue {
            persistLatestState()
        }
    }

    suspend fun saveAsync(snippets: List<PromptSnippet>) {
        if (!ensureLoadedSafelyAsync() || isWriteProtected) {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "상용구 저장소 보호 상태여서 덮어쓰기를 차단했습니다."
            )
            return
        }
        cachedSnippets = snippets.toList()
        writer.writeNow {
            persistLatestState()
        }
    }

    override fun loadCategories(): List<String> {
        ensureLoadedSync()
        return cachedCategories ?: emptyList()
    }

    override fun saveCategories(categories: List<String>) {
        if (!ensureLoadedSync() || isWriteProtected) {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "상용구 저장소 보호 상태여서 덮어쓰기를 차단했습니다."
            )
            return
        }
        cachedCategories = sanitizeCategories(categories)
        writer.enqueue {
            persistLatestState()
        }
    }

    suspend fun saveCategoriesAsync(categories: List<String>) {
        if (!ensureLoadedSafelyAsync() || isWriteProtected) {
            safetyNotifier?.notify(
                storeName = DATASTORE_NAME,
                message = "상용구 저장소 보호 상태여서 덮어쓰기를 차단했습니다."
            )
            return
        }
        cachedCategories = sanitizeCategories(categories)
        writer.writeNow {
            persistLatestState()
        }
    }

    private suspend fun persistLatestState() {
        val latestSnippets = cachedSnippets
        val latestCategories = cachedCategories
        val snippetsJson = latestSnippets?.let(::serializeSnippets)
        val categoriesJson = latestCategories?.let(::serializeCategories)
        dataStore.edit { preferences ->
            if (snippetsJson != null) {
                val previous = preferences[KEY_SNIPPET_ITEMS]
                if (!previous.isNullOrBlank() && previous != snippetsJson && decodeSnippetsOrNull(previous) != null) {
                    preferences[KEY_SNIPPET_ITEMS_BACKUP] = previous
                }
                preferences[KEY_SNIPPET_ITEMS] = snippetsJson
            }
            if (categoriesJson != null) {
                val previousCat = preferences[KEY_SNIPPET_CATEGORIES]
                if (!previousCat.isNullOrBlank() && previousCat != categoriesJson && decodeCategoriesOrNull(previousCat) != null) {
                    preferences[KEY_SNIPPET_CATEGORIES_BACKUP] = previousCat
                }
                preferences[KEY_SNIPPET_CATEGORIES] = categoriesJson
            }
        }
    }

    private fun sanitizeCategories(categories: List<String>): List<String> {
        return categories
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
    }

    private fun decodeSnippetsOrNull(jsonString: String?): List<PromptSnippet>? {
        if (jsonString.isNullOrBlank()) return null
        return runCatching {
            snippetJson.decodeFromString<List<PromptSnippet>>(jsonString)
        }.getOrNull()
    }

    private fun serializeSnippets(snippets: List<PromptSnippet>): String {
        return snippetJson.encodeToString(snippets)
    }

    private fun decodeCategoriesOrNull(jsonString: String?): List<String>? {
        if (jsonString.isNullOrBlank()) return null
        return runCatching {
            sanitizeCategories(snippetJson.decodeFromString<List<String>>(jsonString))
        }.getOrNull()
    }

    private fun serializeCategories(categories: List<String>): String {
        return snippetJson.encodeToString(categories.map { it.trim() })
    }

    companion object {
        const val DATASTORE_NAME = "prompt_snippets"
        val KEY_SNIPPET_ITEMS = stringPreferencesKey("snippet_items")
        val KEY_SNIPPET_ITEMS_BACKUP = stringPreferencesKey("snippet_items_backup")
        val KEY_SNIPPET_CATEGORIES = stringPreferencesKey("snippet_categories")
        val KEY_SNIPPET_CATEGORIES_BACKUP = stringPreferencesKey("snippet_categories_backup")
    }
}
