// 역할: Jetpack DataStore를 통해 원격 자동화 동작 모드, 기기 설치 식별자, 연결 해제 플래그 및 마지막 연결 엔드포인트(송수신/일반 모드 피어 분리)를 프로세스 단일 인스턴스로 보관하는 저장소입니다.
package com.example.gemgemgen.remote.android

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.core.android.DataStoreInitialLoadGate
import com.example.gemgemgen.core.android.defaultPreferencesCorruptionHandler
import com.example.gemgemgen.core.android.safeData
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class SavedRemoteEndpoint(
    val receiverId: String,
    val name: String,
    val host: String,
    val port: Int
)

private val Context.remoteAutomationDataStore: DataStore<Preferences> by preferencesDataStore(
    name = RemoteAutomationStore.DATASTORE_NAME,
    corruptionHandler = defaultPreferencesCorruptionHandler()
)

internal class RemoteAutomationStore(
    private val dataStore: DataStore<Preferences>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    constructor(context: Context) : this(context.applicationContext.remoteAutomationDataStore)

    private val stateLock = Any()
    private val loadGate = DataStoreInitialLoadGate()
    private val writeMutex = Mutex()
    private var pendingModeWrites: Int = 0
    private var pendingUserDisconnectedWrites: Int = 0
    private var pendingEndpointWrites: Int = 0
    private var pendingPeerEndpointWrites: Int = 0

    @Volatile
    private var cachedMode: AutomationMode = AutomationMode.NORMAL
    @Volatile
    private var cachedInstallationId: String? = null
    @Volatile
    private var cachedUserDisconnected: Boolean = false
    @Volatile
    private var cachedLastEndpoint: SavedRemoteEndpoint? = null
    @Volatile
    private var cachedLastPeerEndpoint: SavedRemoteEndpoint? = null

    init {
        scope.launch {
            loadGate.ensureLoaded(::loadInitialFromDataStore)
            dataStore.safeData.drop(1).collect { prefs ->
                synchronized(stateLock) {
                    if (pendingModeWrites == 0) {
                        cachedMode = AutomationMode.fromStorageValue(prefs[KEY_MODE])
                    }
                    val savedInstId = prefs[KEY_INSTALLATION_ID]
                    if (!savedInstId.isNullOrBlank()) {
                        cachedInstallationId = savedInstId
                    }
                    if (pendingUserDisconnectedWrites == 0) {
                        cachedUserDisconnected = prefs[KEY_USER_DISCONNECTED] ?: false
                    }
                    if (pendingEndpointWrites == 0) {
                        cachedLastEndpoint = readEndpointFromPrefs(prefs)
                    }
                    if (pendingPeerEndpointWrites == 0) {
                        cachedLastPeerEndpoint = readPeerEndpointFromPrefs(prefs)
                    }
                }
            }
        }
    }

    private suspend fun loadInitialFromDataStore() {
        val prefs = dataStore.safeData.first()
        synchronized(stateLock) {
            cachedMode = AutomationMode.fromStorageValue(prefs[KEY_MODE])
            val savedInstId = prefs[KEY_INSTALLATION_ID]
            if (!savedInstId.isNullOrBlank()) {
                cachedInstallationId = savedInstId
            }
            cachedUserDisconnected = prefs[KEY_USER_DISCONNECTED] ?: false
            cachedLastEndpoint = readEndpointFromPrefs(prefs)
            cachedLastPeerEndpoint = readPeerEndpointFromPrefs(prefs)
        }
    }

    private fun readEndpointFromPrefs(prefs: Preferences): SavedRemoteEndpoint? {
        return readEndpointByKeys(
            prefs = prefs,
            receiverIdKey = KEY_LAST_ENDPOINT_RECEIVER_ID,
            nameKey = KEY_LAST_ENDPOINT_NAME,
            hostKey = KEY_LAST_ENDPOINT_HOST,
            portKey = KEY_LAST_ENDPOINT_PORT
        )
    }

    private fun readPeerEndpointFromPrefs(prefs: Preferences): SavedRemoteEndpoint? {
        return readEndpointByKeys(
            prefs = prefs,
            receiverIdKey = KEY_LAST_PEER_ENDPOINT_RECEIVER_ID,
            nameKey = KEY_LAST_PEER_ENDPOINT_NAME,
            hostKey = KEY_LAST_PEER_ENDPOINT_HOST,
            portKey = KEY_LAST_PEER_ENDPOINT_PORT
        )
    }

    private fun readEndpointByKeys(
        prefs: Preferences,
        receiverIdKey: Preferences.Key<String>,
        nameKey: Preferences.Key<String>,
        hostKey: Preferences.Key<String>,
        portKey: Preferences.Key<Int>
    ): SavedRemoteEndpoint? {
        val receiverId = prefs[receiverIdKey]?.takeIf(String::isNotBlank) ?: return null
        val host = prefs[hostKey]?.takeIf(String::isNotBlank) ?: return null
        val port = prefs[portKey]?.takeIf { it > 0 } ?: return null
        val name = prefs[nameKey].orEmpty()
        return SavedRemoteEndpoint(
            receiverId = receiverId,
            name = name,
            host = host,
            port = port
        )
    }

    private fun ensureLoadedSync() {
        loadGate.awaitLoaded(::loadInitialFromDataStore)
    }

    val modeFlow: Flow<AutomationMode> = dataStore.safeData
        .map { AutomationMode.fromStorageValue(it[KEY_MODE]) }

    fun mode(): AutomationMode {
        ensureLoadedSync()
        return cachedMode
    }

    fun saveMode(mode: AutomationMode) {
        ensureLoadedSync()
        synchronized(stateLock) {
            cachedMode = mode
            pendingModeWrites++
        }
        scope.launch {
            try {
                writeMutex.withLock {
                    dataStore.edit { preferences ->
                        preferences[KEY_MODE] = mode.storageValue
                    }
                }
            } finally {
                synchronized(stateLock) {
                    pendingModeWrites = (pendingModeWrites - 1).coerceAtLeast(0)
                }
            }
        }
    }

    fun installationId(): String {
        ensureLoadedSync()
        val existing = synchronized(stateLock) { cachedInstallationId }
        if (existing != null) return existing
        val generated = synchronized(stateLock) {
            cachedInstallationId ?: UUID.randomUUID().toString().also { cachedInstallationId = it }
        }
        scope.launch {
            writeMutex.withLock {
                dataStore.edit { preferences ->
                    val current = preferences[KEY_INSTALLATION_ID]
                    if (current.isNullOrBlank()) {
                        preferences[KEY_INSTALLATION_ID] = generated
                    } else {
                        synchronized(stateLock) { cachedInstallationId = current }
                    }
                }
            }
        }
        return generated
    }

    fun isUserDisconnected(): Boolean {
        ensureLoadedSync()
        return cachedUserDisconnected
    }

    fun saveUserDisconnected(disconnected: Boolean) {
        ensureLoadedSync()
        synchronized(stateLock) {
            cachedUserDisconnected = disconnected
            pendingUserDisconnectedWrites++
        }
        scope.launch {
            try {
                writeMutex.withLock {
                    dataStore.edit { preferences ->
                        preferences[KEY_USER_DISCONNECTED] = disconnected
                    }
                }
            } finally {
                synchronized(stateLock) {
                    pendingUserDisconnectedWrites = (pendingUserDisconnectedWrites - 1).coerceAtLeast(0)
                }
            }
        }
    }

    fun lastEndpoint(): SavedRemoteEndpoint? {
        ensureLoadedSync()
        return cachedLastEndpoint
    }

    fun saveLastEndpoint(endpoint: SavedRemoteEndpoint) {
        ensureLoadedSync()
        synchronized(stateLock) {
            if (cachedLastEndpoint == endpoint) return
            cachedLastEndpoint = endpoint
            pendingEndpointWrites++
        }
        scope.launch {
            try {
                writeMutex.withLock {
                    dataStore.edit { preferences ->
                        preferences[KEY_LAST_ENDPOINT_RECEIVER_ID] = endpoint.receiverId
                        preferences[KEY_LAST_ENDPOINT_NAME] = endpoint.name
                        preferences[KEY_LAST_ENDPOINT_HOST] = endpoint.host
                        preferences[KEY_LAST_ENDPOINT_PORT] = endpoint.port
                    }
                }
            } finally {
                synchronized(stateLock) {
                    pendingEndpointWrites = (pendingEndpointWrites - 1).coerceAtLeast(0)
                }
            }
        }
    }

    fun lastPeerEndpoint(): SavedRemoteEndpoint? {
        ensureLoadedSync()
        return cachedLastPeerEndpoint
    }

    fun saveLastPeerEndpoint(endpoint: SavedRemoteEndpoint) {
        ensureLoadedSync()
        synchronized(stateLock) {
            if (cachedLastPeerEndpoint == endpoint) return
            cachedLastPeerEndpoint = endpoint
            pendingPeerEndpointWrites++
        }
        scope.launch {
            try {
                writeMutex.withLock {
                    dataStore.edit { preferences ->
                        preferences[KEY_LAST_PEER_ENDPOINT_RECEIVER_ID] = endpoint.receiverId
                        preferences[KEY_LAST_PEER_ENDPOINT_NAME] = endpoint.name
                        preferences[KEY_LAST_PEER_ENDPOINT_HOST] = endpoint.host
                        preferences[KEY_LAST_PEER_ENDPOINT_PORT] = endpoint.port
                    }
                }
            } finally {
                synchronized(stateLock) {
                    pendingPeerEndpointWrites = (pendingPeerEndpointWrites - 1).coerceAtLeast(0)
                }
            }
        }
    }

    companion object {
        const val DATASTORE_NAME = "remote_automation"
        val KEY_MODE = stringPreferencesKey("mode")
        val KEY_INSTALLATION_ID = stringPreferencesKey("installation_id")
        val KEY_USER_DISCONNECTED = booleanPreferencesKey("user_disconnected")
        val KEY_LAST_ENDPOINT_RECEIVER_ID = stringPreferencesKey("last_endpoint_receiver_id")
        val KEY_LAST_ENDPOINT_NAME = stringPreferencesKey("last_endpoint_name")
        val KEY_LAST_ENDPOINT_HOST = stringPreferencesKey("last_endpoint_host")
        val KEY_LAST_ENDPOINT_PORT = intPreferencesKey("last_endpoint_port")
        val KEY_LAST_PEER_ENDPOINT_RECEIVER_ID = stringPreferencesKey("last_peer_endpoint_receiver_id")
        val KEY_LAST_PEER_ENDPOINT_NAME = stringPreferencesKey("last_peer_endpoint_name")
        val KEY_LAST_PEER_ENDPOINT_HOST = stringPreferencesKey("last_peer_endpoint_host")
        val KEY_LAST_PEER_ENDPOINT_PORT = intPreferencesKey("last_peer_endpoint_port")

        @Volatile
        private var sharedInstance: RemoteAutomationStore? = null

        fun getInstance(context: Context): RemoteAutomationStore =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: RemoteAutomationStore(context.applicationContext).also {
                    sharedInstance = it
                }
            }
    }
}
