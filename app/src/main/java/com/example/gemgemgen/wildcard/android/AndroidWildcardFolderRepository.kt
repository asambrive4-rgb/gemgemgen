// 역할: Jetpack DataStore를 통해 와일드카드 폴더 URI 경로, 상용구 연동 파일 목록 및 카테고리 매핑을 영구 저장하고 실시간 변경 Flow를 제공합니다.
package com.example.gemgemgen.wildcard.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.gemgemgen.core.android.DataStoreInitialLoadGate
import com.example.gemgemgen.core.android.safeData
import com.example.gemgemgen.wildcard.domain.WildcardCategoryDefaults
import com.example.gemgemgen.wildcard.domain.WildcardCategoryState
import com.example.gemgemgen.wildcard.usecase.FolderSelectionResult
import com.example.gemgemgen.wildcard.usecase.WildcardCategoryRepository
import com.example.gemgemgen.wildcard.usecase.WildcardFolderRepository
import com.example.gemgemgen.wildcard.usecase.WildcardLinkedFilesRepository
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val Context.wildcardFolderDataStore: DataStore<Preferences> by preferencesDataStore(
    name = AndroidWildcardFolderRepository.DATASTORE_NAME
)

class AndroidWildcardFolderRepository(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : WildcardFolderRepository, WildcardLinkedFilesRepository, WildcardCategoryRepository {
    @Volatile
    private var cachedLinkedFiles: Set<String>? = null
    private val linkedLoadGate = DataStoreInitialLoadGate()
    private val linkedWriteMutex = Mutex()
    private val categoryWriteMutex = Mutex()

    init {
        scope.launch {
            linkedLoadGate.ensureLoaded(::loadInitialLinkedFiles)
        }
        initCachedFolderUri(context)
    }

    private suspend fun loadInitialLinkedFiles() {
        cachedLinkedFiles = observeLinkedFileNames().first()
    }

    override fun save(folderUri: String): FolderSelectionResult {
        val normalized = folderUri.trim()
        if (normalized.isBlank()) {
            return FolderSelectionResult.Failure("폴더 경로가 비어 있습니다.")
        }
        return try {
            val uri = Uri.parse(normalized)
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
            saveFolderUri(context, uri)
            FolderSelectionResult.Success
        } catch (error: SecurityException) {
            FolderSelectionResult.Failure(error.message)
        }
    }

    override fun getFolderUri(): String? = getFolderUri(context)?.toString()

    override fun observeLinkedFileNames(): Flow<Set<String>> {
        return context.applicationContext.wildcardFolderDataStore.safeData
            .map { preferences ->
                preferences[KEY_LINKED_FILES].orEmpty()
            }
    }

    override fun getLinkedFileNames(): Set<String> {
        linkedLoadGate.awaitLoaded(::loadInitialLinkedFiles)
        return cachedLinkedFiles ?: emptySet()
    }

    override suspend fun saveLinkedFileNames(fileNames: Set<String>) {
        linkedLoadGate.ensureLoaded(::loadInitialLinkedFiles)
        val snapshot = fileNames.toSet()
        cachedLinkedFiles = snapshot
        linkedWriteMutex.withLock {
            context.applicationContext.wildcardFolderDataStore.edit { preferences ->
                preferences[KEY_LINKED_FILES] = snapshot
            }
        }
    }

    override fun observeCategoryState(): Flow<WildcardCategoryState> {
        return context.applicationContext.wildcardFolderDataStore.safeData
            .map { preferences ->
                val raw = preferences[KEY_CATEGORY_STATE]
                if (raw.isNullOrBlank()) {
                    WildcardCategoryDefaults.initialState()
                } else {
                    decodeCategoryState(raw) ?: WildcardCategoryDefaults.initialState()
                }
            }
    }

    override suspend fun saveCategoryState(state: WildcardCategoryState) {
        val encoded = encodeCategoryState(state)
        categoryWriteMutex.withLock {
            context.applicationContext.wildcardFolderDataStore.edit { preferences ->
                preferences[KEY_CATEGORY_STATE] = encoded
            }
        }
    }

    private fun encodeCategoryState(state: WildcardCategoryState): String {
        val root = JSONObject()
        val categoriesArray = JSONArray()
        state.categories.forEach { categoriesArray.put(it) }
        val mappingsObject = JSONObject()
        state.fileCategories.forEach { (fileName, category) ->
            mappingsObject.put(fileName, category)
        }
        root.put("categories", categoriesArray)
        root.put("fileCategories", mappingsObject)
        return root.toString()
    }

    private fun decodeCategoryState(raw: String): WildcardCategoryState? = runCatching {
        val root = JSONObject(raw)
        val categoriesArray = root.optJSONArray("categories") ?: JSONArray()
        val categories = buildList {
            for (i in 0 until categoriesArray.length()) {
                val name = categoriesArray.optString(i).trim()
                if (name.isNotBlank()) add(name)
            }
        }
        val mappingsObject = root.optJSONObject("fileCategories") ?: JSONObject()
        val fileCategories = buildMap {
            val keys = mappingsObject.keys()
            while (keys.hasNext()) {
                val fileName = keys.next()
                val category = mappingsObject.optString(fileName).trim()
                if (fileName.isNotBlank() && category.isNotBlank()) {
                    put(fileName, category)
                }
            }
        }
        WildcardCategoryState(categories = categories, fileCategories = fileCategories)
    }.getOrNull()

    companion object {
        const val DATASTORE_NAME = "wildcard_preferences"
        val KEY_FOLDER_URI = stringPreferencesKey("folder_uri")
        val KEY_LINKED_FILES = stringSetPreferencesKey("linked_autocomplete_files")
        val KEY_CATEGORY_STATE = stringPreferencesKey("wildcard_category_state")

        @Volatile
        private var cachedFolderUri: Uri? = null
        private val folderLoadGate = DataStoreInitialLoadGate()
        private val folderWriteMutex = Mutex()
        private val globalScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private suspend fun loadFolderUriFromDataStore(context: Context) {
            val preferences = context.applicationContext.wildcardFolderDataStore.safeData.first()
            cachedFolderUri = preferences[KEY_FOLDER_URI]?.let(Uri::parse)
        }

        internal fun initCachedFolderUri(context: Context) {
            val appContext = context.applicationContext
            globalScope.launch {
                folderLoadGate.ensureLoaded { loadFolderUriFromDataStore(appContext) }
            }
        }

        fun saveFolderUri(context: Context, uri: Uri) {
            val appContext = context.applicationContext
            folderLoadGate.awaitLoaded { loadFolderUriFromDataStore(appContext) }
            cachedFolderUri = uri
            globalScope.launch {
                folderWriteMutex.withLock {
                    appContext.wildcardFolderDataStore.edit { preferences ->
                        preferences[KEY_FOLDER_URI] = uri.toString()
                    }
                }
            }
        }

        fun getFolderUri(context: Context): Uri? {
            val appContext = context.applicationContext
            folderLoadGate.awaitLoaded { loadFolderUriFromDataStore(appContext) }
            return cachedFolderUri
        }
    }
}
