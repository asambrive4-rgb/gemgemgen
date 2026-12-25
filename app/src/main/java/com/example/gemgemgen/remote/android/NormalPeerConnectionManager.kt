// 역할: 일반 모드에서 같은 Wi-Fi의 상대 일반 모드 기기를 Wi-Fi 바인딩된 전용 mDNS·고속 프로브로 자동 탐색·유지(유실 재확인 포함)하고 원격 Gemini 계정 전환 명령을 전송합니다.
package com.example.gemgemgen.remote.android

import android.content.Context
import android.os.SystemClock
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.core.SharedDefaults
import com.example.gemgemgen.remote.domain.formatCompactRemoteDeviceName
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import java.io.IOException
import java.net.InetAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class NormalPeerConnectionManager(
    context: Context,
    private val scope: CoroutineScope,
    private val store: RemoteAutomationStore
) {
    private val appContext = context.applicationContext
    private val discovery = RemoteServiceDiscovery(
        context = appContext,
        onResolved = ::onServiceResolved,
        onLost = ::onServiceLost,
        onError = {},
        serviceType = RemoteAutomationProtocol.NORMAL_PEER_SERVICE_TYPE
    )
    private val wifiMonitor = RemoteWifiMonitor(
        context = appContext,
        onWifiChanged = { handleWifiChanged() },
        onWifiLost = ::handleWifiLost
    )

    private var connectionLoopJob: Job? = null
    private var autoRecoverJob: Job? = null
    private val wakeUpSignal = Channel<Unit>(Channel.CONFLATED)

    @Volatile private var currentEndpoint: RemoteEndpoint? = null
    @Volatile private var isStarted: Boolean = false
    @Volatile private var lastRefreshElapsedMs: Long = 0L

    fun start() {
        if (isStarted) return
        isStarted = true
        wifiMonitor.start()
        discovery.start()
        startConnectionLoop()
        if (wifiMonitor.isWifiConnected()) {
            scope.launch(Dispatchers.IO) {
                val saved = store.lastPeerEndpoint()?.toRemoteEndpointOrNull()
                if (saved != null) {
                    probePeerEndpoint(saved.address, saved.port)
                }
            }
        }
    }

    fun stop() {
        isStarted = false
        wifiMonitor.stop()
        connectionLoopJob?.cancel()
        connectionLoopJob = null
        autoRecoverJob?.cancel()
        autoRecoverJob = null
        discovery.stop()
        currentEndpoint = null
        clearPeerConnectedState()
    }

    fun close() {
        stop()
        discovery.close()
    }

    fun onForegroundResumed() {
        if (!isStarted || store.mode() != AutomationMode.NORMAL) return
        if (!wifiMonitor.isWifiConnected()) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRefreshElapsedMs < REFRESH_COOLDOWN_MS) return
        lastRefreshElapsedMs = now

        autoRecoverJob?.cancel()
        autoRecoverJob = scope.launch(Dispatchers.IO) {
            val active = currentEndpoint
            if (active != null && RemoteAutomationStateHub.status.value.isNormalPeerConnected) {
                val alive = probePeerEndpoint(active.address, active.port)
                if (!alive) {
                    markPeerDisconnected()
                    triggerFastDiscoverAndProbe()
                }
            } else {
                triggerFastDiscoverAndProbe()
            }
        }
    }

    fun refreshIfDisconnected() {
        if (!isStarted || store.mode() != AutomationMode.NORMAL) return
        if (RemoteAutomationStateHub.status.value.isNormalPeerConnected) return
        if (!wifiMonitor.isWifiConnected()) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRefreshElapsedMs < REFRESH_COOLDOWN_MS) return
        lastRefreshElapsedMs = now

        autoRecoverJob?.cancel()
        autoRecoverJob = scope.launch(Dispatchers.IO) {
            triggerFastDiscoverAndProbe()
        }
    }

    suspend fun switchPeerGeminiAccount(
        email: String,
        alias: String
    ): RemoteActionResult = withContext(Dispatchers.IO) {
        if (!wifiMonitor.isWifiConnected()) {
            markPeerDisconnected()
            return@withContext RemoteActionResult.Failure("Wi-Fi에 연결되어 있지 않습니다.")
        }
        val target = resolveOrRecoverPeerEndpoint()
            ?: return@withContext RemoteActionResult.Failure(
                "같은 Wi-Fi에서 일반 모드 상대 기기를 찾지 못했습니다."
            )

        val request = RemoteProtocolMessage.SwitchAccountRequest(
            senderId = store.installationId(),
            email = email,
            alias = alias
        )
        val responseResult = requestSwitchOnceWithRecovery(target, request)
        responseResult.fold(
            onSuccess = { line ->
                val raw = line
                    ?: return@withContext RemoteActionResult.Failure("상대 기기 응답이 없습니다.")
                val message = RemoteAutomationProtocol.decode(raw)
                    as? RemoteProtocolMessage.SwitchAccountResult
                    ?: return@withContext RemoteActionResult.Failure("상대 기기 응답 형식이 올바르지 않습니다.")
                if (message.success) {
                    RemoteActionResult.Success
                } else {
                    RemoteActionResult.Failure(
                        message.message.ifBlank { "상대 기기 계정 전환에 실패했습니다." }
                    )
                }
            },
            onFailure = { error ->
                markPeerDisconnected()
                RemoteActionResult.Failure(
                    "상대 기기 통신 실패: ${error.message ?: "알 수 없는 오류"}"
                )
            }
        )
    }

    private suspend fun requestSwitchOnceWithRecovery(
        initialTarget: RemoteEndpoint,
        request: RemoteProtocolMessage.SwitchAccountRequest
    ): Result<String?> {
        val firstAttempt = RemoteSocketTransport.requestOnce(
            target = initialTarget,
            request = request,
            timeoutMillis = SWITCH_ACCOUNT_SOCKET_TIMEOUT_MS,
            wifiNetwork = wifiMonitor.currentWifiNetwork()
        )
        if (firstAttempt.isSuccess) return firstAttempt
        val error = firstAttempt.exceptionOrNull()
        if (error !is IOException || !wifiMonitor.isWifiConnected()) {
            return firstAttempt
        }
        val recovered = recoverEndpointQuickly(initialTarget) ?: return firstAttempt
        return RemoteSocketTransport.requestOnce(
            target = recovered,
            request = request,
            timeoutMillis = SWITCH_ACCOUNT_SOCKET_TIMEOUT_MS,
            wifiNetwork = wifiMonitor.currentWifiNetwork()
        )
    }

    private suspend fun resolveOrRecoverPeerEndpoint(): RemoteEndpoint? {
        val existing = currentEndpoint
        if (existing != null && RemoteAutomationStateHub.status.value.isNormalPeerConnected) {
            return existing
        }
        if (!wifiMonitor.isWifiConnected()) return null

        val candidate = existing ?: store.lastPeerEndpoint()?.toRemoteEndpointOrNull()
        coroutineScope {
            val probeJob = candidate?.let { target ->
                launch {
                    probePeerEndpoint(
                        host = target.address,
                        port = target.port,
                        timeoutMillis = RECOVER_PROBE_TIMEOUT_MS
                    )
                }
            }
            launch { discovery.restart() }
            withTimeoutOrNull(QUICK_RECOVER_WAIT_MS) {
                RemoteAutomationStateHub.status.first {
                    it.mode != AutomationMode.NORMAL ||
                        (it.isNormalPeerConnected && currentEndpoint != null)
                }
            }
            probeJob?.cancel()
        }
        val latest = RemoteAutomationStateHub.status.value
        return if (latest.mode == AutomationMode.NORMAL && latest.isNormalPeerConnected) {
            currentEndpoint
        } else {
            null
        }
    }

    private suspend fun recoverEndpointQuickly(failedTarget: RemoteEndpoint): RemoteEndpoint? {
        if (probePeerEndpoint(
                host = failedTarget.address,
                port = failedTarget.port,
                timeoutMillis = RECOVER_PROBE_TIMEOUT_MS
            )
        ) {
            return currentEndpoint
        }
        val saved = store.lastPeerEndpoint()?.toRemoteEndpointOrNull()
        if (saved != null &&
            (saved.address != failedTarget.address || saved.port != failedTarget.port) &&
            probePeerEndpoint(
                host = saved.address,
                port = saved.port,
                timeoutMillis = RECOVER_PROBE_TIMEOUT_MS
            )
        ) {
            return currentEndpoint
        }
        discovery.restart()
        val resolved = withTimeoutOrNull(QUICK_RECOVER_WAIT_MS) {
            RemoteAutomationStateHub.status.first {
                it.mode != AutomationMode.NORMAL ||
                    (it.isNormalPeerConnected && currentEndpoint != null)
            }
        }
        return if (resolved?.isNormalPeerConnected == true) currentEndpoint else null
    }

    private fun startConnectionLoop() {
        connectionLoopJob?.cancel()
        connectionLoopJob = scope.launch(Dispatchers.IO) {
            var reconnectAttempt = 0
            while (isActive && isStarted) {
                val status = RemoteAutomationStateHub.status.value
                if (status.mode != AutomationMode.NORMAL) break
                if (!wifiMonitor.isWifiConnected()) {
                    reconnectAttempt = 0
                    waitOrWakeUp(IDLE_POLL_MS)
                    continue
                }

                val target = currentEndpoint
                if (target != null && status.isNormalPeerConnected) {
                    waitOrWakeUp(CONNECTED_HEALTH_PING_INTERVAL_MS)
                    if (!isActive || !isStarted || RemoteAutomationStateHub.status.value.mode != AutomationMode.NORMAL) {
                        break
                    }
                    if (!wifiMonitor.isWifiConnected()) continue
                    val latestTarget = currentEndpoint ?: continue
                    val alive = probePeerEndpoint(
                        host = latestTarget.address,
                        port = latestTarget.port,
                        timeoutMillis = RECOVER_PROBE_TIMEOUT_MS
                    )
                    if (!alive && currentEndpoint?.receiverId == latestTarget.receiverId) {
                        markPeerDisconnected()
                        reconnectAttempt = 0
                    }
                    continue
                }

                val backoffMs = when (reconnectAttempt) {
                    0 -> RECONNECT_INITIAL_MS
                    1 -> RECONNECT_SECOND_MS
                    else -> RECONNECT_MAX_MS
                }
                waitOrWakeUp(backoffMs)
                val latest = RemoteAutomationStateHub.status.value
                if (!isActive || !isStarted || latest.mode != AutomationMode.NORMAL || latest.isNormalPeerConnected || !wifiMonitor.isWifiConnected()) {
                    continue
                }
                reconnectAttempt += 1
                val candidate = currentEndpoint ?: store.lastPeerEndpoint()?.toRemoteEndpointOrNull()
                val probed = candidate != null && probePeerEndpoint(candidate.address, candidate.port)
                if (!probed && reconnectAttempt % DISCOVERY_RESTART_EVERY == 1) {
                    discovery.restart()
                }
            }
        }
    }

    private fun onServiceResolved(resolved: RemoteEndpoint) {
        if (!isStarted || store.mode() != AutomationMode.NORMAL) return
        if (resolved.receiverId == store.installationId()) return
        scope.launch(Dispatchers.IO) {
            if (!isStarted || store.mode() != AutomationMode.NORMAL) return@launch
            probePeerEndpoint(resolved.address, resolved.port)
        }
    }

    private fun onServiceLost(serviceName: String) {
        if (!isStarted || store.mode() != AutomationMode.NORMAL) return
        val current = currentEndpoint ?: return
        if (current.name != serviceName) return
        scope.launch(Dispatchers.IO) {
            if (!isStarted || store.mode() != AutomationMode.NORMAL) return@launch
            if (wifiMonitor.isWifiConnected() &&
                probePeerEndpoint(current.address, current.port, timeoutMillis = RECOVER_PROBE_TIMEOUT_MS)
            ) {
                return@launch
            }
            // 일시적 mDNS 오탐·순간 흔들림을 흡수하기 위해 1회 더 확인한 뒤에만 연결 해제 처리합니다.
            delay(SERVICE_LOST_RECHECK_DELAY_MS)
            if (!isStarted || store.mode() != AutomationMode.NORMAL) return@launch
            if (wifiMonitor.isWifiConnected() &&
                probePeerEndpoint(current.address, current.port, timeoutMillis = RECOVER_PROBE_TIMEOUT_MS)
            ) {
                return@launch
            }
            if (currentEndpoint?.receiverId == current.receiverId) {
                markPeerDisconnected()
            }
        }
    }

    private fun handleWifiChanged() {
        if (!isStarted || store.mode() != AutomationMode.NORMAL) return
        autoRecoverJob?.cancel()
        autoRecoverJob = scope.launch(Dispatchers.IO) {
            delay(WIFI_RECOVER_DEBOUNCE_MS)
            if (isStarted && store.mode() == AutomationMode.NORMAL && wifiMonitor.isWifiConnected()) {
                lastRefreshElapsedMs = SystemClock.elapsedRealtime()
                triggerFastDiscoverAndProbe()
            }
        }
    }

    private fun handleWifiLost() {
        autoRecoverJob?.cancel()
        currentEndpoint = null
        clearPeerConnectedState()
    }

    private suspend fun triggerFastDiscoverAndProbe() {
        if (!wifiMonitor.isWifiConnected()) return
        val candidate = currentEndpoint ?: store.lastPeerEndpoint()?.toRemoteEndpointOrNull()
        coroutineScope {
            if (candidate != null) {
                launch { probePeerEndpoint(candidate.address, candidate.port) }
            }
            launch { discovery.restart() }
        }
        wakeUpLoop()
    }

    private fun probePeerEndpoint(
        host: InetAddress,
        port: Int,
        timeoutMillis: Int = RemoteAutomationProtocol.FAST_PROBE_TIMEOUT_MS
    ): Boolean {
        val (resolvedPort, pingResult) = RemoteSocketTransport.pingOrDefaultPort(
            host = host,
            port = port,
            senderId = store.installationId(),
            reconnect = false,
            timeoutMillis = timeoutMillis,
            defaultPort = SharedDefaults.DEFAULT_NORMAL_PEER_PORT,
            wifiNetwork = wifiMonitor.currentWifiNetwork()
        ) ?: return false
        if (!pingResult.ready || pingResult.receiverId.isBlank() || pingResult.receiverId == store.installationId()) {
            return false
        }

        val resolvedName = pingResult.deviceName.ifBlank { "상대 기기" }
        val resolved = RemoteEndpoint(
            receiverId = pingResult.receiverId,
            name = resolvedName,
            address = host,
            port = resolvedPort,
            isPaired = true
        )
        currentEndpoint = resolved
        host.hostAddress?.let { ip ->
            store.saveLastPeerEndpoint(
                SavedRemoteEndpoint(
                    receiverId = resolved.receiverId,
                    name = resolved.name,
                    host = ip,
                    port = resolved.port
                )
            )
        }
        val compactName = formatCompactRemoteDeviceName(resolved.name, fallback = "상대 기기")
        RemoteAutomationStateHub.update { current ->
            if (current.mode == AutomationMode.NORMAL) {
                current.copy(
                    isNormalPeerConnected = true,
                    normalPeerDeviceName = compactName
                )
            } else {
                current
            }
        }
        wakeUpLoop()
        return true
    }

    private fun markPeerDisconnected() {
        currentEndpoint = null
        clearPeerConnectedState()
    }

    private fun clearPeerConnectedState() {
        RemoteAutomationStateHub.update { current ->
            if (current.isNormalPeerConnected || current.normalPeerDeviceName.isNotEmpty()) {
                current.copy(
                    isNormalPeerConnected = false,
                    normalPeerDeviceName = ""
                )
            } else {
                current
            }
        }
    }

    private suspend fun waitOrWakeUp(timeoutMillis: Long) {
        withTimeoutOrNull(timeoutMillis) {
            wakeUpSignal.receive()
        }
    }

    private fun wakeUpLoop() {
        wakeUpSignal.trySend(Unit)
    }

    private fun SavedRemoteEndpoint.toRemoteEndpointOrNull(): RemoteEndpoint? {
        val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return null
        return RemoteEndpoint(
            receiverId = receiverId,
            name = name,
            address = addr,
            port = port,
            isPaired = true
        )
    }

    companion object {
        private const val REFRESH_COOLDOWN_MS = 3_000L
        private const val WIFI_RECOVER_DEBOUNCE_MS = 400L
        private const val SERVICE_LOST_RECHECK_DELAY_MS = 800L
        private const val QUICK_RECOVER_WAIT_MS = 2_500L
        private const val RECOVER_PROBE_TIMEOUT_MS = 2_500
        private const val SWITCH_ACCOUNT_SOCKET_TIMEOUT_MS = 45_000
        private const val CONNECTED_HEALTH_PING_INTERVAL_MS = 20_000L
        private const val IDLE_POLL_MS = 3_000L
        private const val RECONNECT_INITIAL_MS = 2_000L
        private const val RECONNECT_SECOND_MS = 4_000L
        private const val RECONNECT_MAX_MS = 8_000L
        private const val DISCOVERY_RESTART_EVERY = 2
    }
}
