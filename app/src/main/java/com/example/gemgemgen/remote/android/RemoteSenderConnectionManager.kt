// 역할: 송신(SENDER) 모드의 상시 관찰 스트림(ObserveRequest) 유지, mDNS 탐색·오탐 방어, Wi-Fi 변동·포그라운드 복귀 자동 복구 및 진행 중 작업 상태 이어받기를 전담합니다.
package com.example.gemgemgen.remote.android

import android.content.Context
import android.os.SystemClock
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.isTerminal
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

internal class RemoteSenderConnectionManager(
    context: Context,
    private val scope: CoroutineScope,
    private val store: RemoteAutomationStore,
    private val onAbortActiveRequest: () -> Unit
) {
    private val appContext = context.applicationContext
    private val discovery = RemoteServiceDiscovery(
        context = appContext,
        onResolved = ::onServiceResolved,
        onLost = ::onServiceLost,
        onError = ::onDiscoveryError
    )
    private val wifiMonitor = RemoteWifiMonitor(
        context = appContext,
        onWifiChanged = { handleWifiChanged() },
        onWifiLost = ::handleWifiLost
    )

    private val observeSocketLock = Any()
    @Volatile private var observeSocket: Socket? = null
    @Volatile private var isObserveStreamAlive: Boolean = false
    @Volatile private var pendingReconnect: Boolean = false
    @Volatile private var isManualRetryInProgress: Boolean = false
    @Volatile private var lastAutoRecoverElapsedMs: Long = 0L
    private val manualRetryMutex = Mutex()

    private var connectionLoopJob: Job? = null
    private var autoRecoverJob: Job? = null
    private val wakeUpSignal = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    var currentEndpoint: RemoteEndpoint? = null
        private set

    @Volatile
    var observedRequestId: String? = null
        private set

    fun isWifiConnected(): Boolean = wifiMonitor.isWifiConnected()

    fun start() {
        store.saveUserDisconnected(false)
        pendingReconnect = true
        wifiMonitor.start()
        discovery.start()
        startConnectionLoop()
        if (wifiMonitor.isWifiConnected()) {
            scope.launch(Dispatchers.IO) {
                val saved = store.lastEndpoint()?.toRemoteEndpointOrNull()
                if (saved != null) {
                    probeEndpointOrDefaultPort(saved.address, saved.port, reconnect = true)
                }
            }
        }
    }

    fun stop() {
        wifiMonitor.stop()
        stopConnectionLoop()
        autoRecoverJob?.cancel()
        autoRecoverJob = null
        pendingReconnect = false
        discovery.stop()
        currentEndpoint = null
        observedRequestId = null
    }

    fun close() {
        stop()
        discovery.close()
    }

    fun onUserDisconnected() {
        closeObserveSocket()
        pendingReconnect = false
        observedRequestId = null
    }

    fun onForegroundResumed() {
        val current = RemoteAutomationStateHub.status.value
        if (current.mode != AutomationMode.SENDER) return
        if (store.isUserDisconnected()) return
        if (isManualRetryInProgress || !wifiMonitor.isWifiConnected()) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastAutoRecoverElapsedMs < FOREGROUND_RECOVER_COOLDOWN_MS) return
        lastAutoRecoverElapsedMs = now

        autoRecoverJob?.cancel()
        autoRecoverJob = scope.launch(Dispatchers.IO) {
            val activeEndpoint = currentEndpoint
            if (current.canSend && activeEndpoint != null) {
                val alive = probeEndpointOrDefaultPort(
                    host = activeEndpoint.address,
                    port = activeEndpoint.port,
                    reconnect = false
                )
                if (!alive) {
                    closeObserveSocket()
                    triggerFastRecoverAndRestart()
                }
            } else {
                triggerFastRecoverAndRestart()
            }
        }
    }

    suspend fun retryConnection(): Boolean {
        // 빠른 연타로 수동 재연결이 중복 진입해 상태를 덮어쓰지 않도록 단일 실행으로 직렬화합니다.
        if (!manualRetryMutex.tryLock()) {
            return RemoteAutomationStateHub.status.value.canSend
        }
        isManualRetryInProgress = true
        autoRecoverJob?.cancel()
        try {
            val candidate = currentEndpoint ?: store.lastEndpoint()?.toRemoteEndpointOrNull()
            onAbortActiveRequest()
            closeObserveSocket()
            store.saveUserDisconnected(false)
            pendingReconnect = true
            currentEndpoint = null
            observedRequestId = null
            RemoteAutomationStateHub.update {
                it.copy(
                    isPaired = false,
                    discoveredDeviceName = "",
                    automationState = AutomationRunState.Idle,
                    connectionMessage = "S25 FE를 찾는 중..."
                )
            }

            coroutineScope {
                val probeJob = candidate?.let { target ->
                    launch {
                        probeEndpointOrDefaultPort(
                            host = target.address,
                            port = target.port,
                            reconnect = true
                        )
                    }
                }
                launch { discovery.restart() }
                withTimeoutOrNull(SENDER_RETRY_TIMEOUT_MS) {
                    RemoteAutomationStateHub.status.first {
                        it.canSend || it.mode != AutomationMode.SENDER
                    }
                }
                probeJob?.cancel()
            }

            val connected = RemoteAutomationStateHub.status.value.canSend
            if (connected) {
                pendingReconnect = false
                wakeUpLoop()
            } else {
                RemoteAutomationStateHub.update {
                    if (!it.canSend && it.mode == AutomationMode.SENDER) {
                        it.copy(connectionMessage = "S25 FE를 찾지 못했습니다.")
                    } else {
                        it
                    }
                }
            }
            return connected
        } finally {
            isManualRetryInProgress = false
            manualRetryMutex.unlock()
        }
    }

    fun trackActiveRequest(requestId: String) {
        if (requestId.isNotBlank()) {
            observedRequestId = requestId
        }
    }

    /** 이미 연결된 엔드포인트를 반환하고, 끊겨 있는 경우 Wi-Fi가 살아있다면 1회 즉시 복구를 시도합니다. */
    suspend fun resolveOrRecoverEndpoint(): RemoteEndpoint? {
        val existing = currentEndpoint
        if (existing != null && RemoteAutomationStateHub.status.value.isPaired) {
            return existing
        }
        if (store.isUserDisconnected() || !wifiMonitor.isWifiConnected()) {
            return null
        }
        val candidate = existing ?: store.lastEndpoint()?.toRemoteEndpointOrNull()
        if (candidate != null) {
            return recoverEndpointQuickly(candidate)
        }
        discovery.restart()
        val resolved = withTimeoutOrNull(QUICK_RECOVER_DISCOVERY_WAIT_MS) {
            RemoteAutomationStateHub.status.first {
                it.mode != AutomationMode.SENDER || (it.canSend && currentEndpoint != null)
            }
        }
        return if (resolved?.canSend == true) currentEndpoint else null
    }

    /** 소켓 연결 단계에서 실패한 경우 1회 즉시 엔드포인트를 복구한 뒤 재연결합니다. */
    suspend fun openSocketWithRecovery(
        initialTarget: RemoteEndpoint,
        timeoutMillis: Int
    ): Socket {
        val firstAttempt = runCatching {
            RemoteSocketTransport.openSocket(initialTarget, readTimeoutMillis = timeoutMillis)
        }
        if (firstAttempt.isSuccess) return firstAttempt.getOrThrow()
        val initialError = firstAttempt.exceptionOrNull()
        if (initialError !is IOException || !wifiMonitor.isWifiConnected()) {
            throw initialError ?: IOException("수신 기기에 연결하지 못했습니다.")
        }
        val recovered = recoverEndpointQuickly(initialTarget) ?: throw initialError
        return RemoteSocketTransport.openSocket(recovered, readTimeoutMillis = timeoutMillis)
    }

    suspend fun requestOnceWithRecovery(
        target: RemoteEndpoint,
        request: RemoteProtocolMessage,
        timeoutMillis: Int = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
        readResponse: Boolean = true
    ): Result<String?> = runCatching {
        openSocketWithRecovery(initialTarget = target, timeoutMillis = timeoutMillis).use { socket ->
            RemoteSocketTransport.sendMessage(socket, request)
            if (readResponse) {
                RemoteSocketTransport.readLine(socket)
            } else {
                null
            }
        }
    }

    private fun startConnectionLoop() {
        connectionLoopJob?.cancel()
        connectionLoopJob = scope.launch(Dispatchers.IO) {
            var reconnectAttempt = 0
            while (isActive) {
                val status = RemoteAutomationStateHub.status.value
                if (status.mode != AutomationMode.SENDER) break
                if (store.isUserDisconnected() || !wifiMonitor.isWifiConnected() || isManualRetryInProgress) {
                    reconnectAttempt = 0
                    waitOrWakeUp(IDLE_POLL_MS)
                    continue
                }

                val target = currentEndpoint
                if (target != null && status.isPaired) {
                    val droppedAfterConnected = runObserveStream(target)
                    if (!isActive || RemoteAutomationStateHub.status.value.mode != AutomationMode.SENDER) break
                    if (store.isUserDisconnected() || isManualRetryInProgress) continue

                    // 스트림이 끊겼을 때 2회 단계적으로 재검증하여 일시적 네트워크 흔들림/핫스팟 지연을 흡수합니다.
                    if (droppedAfterConnected && wifiMonitor.isWifiConnected()) {
                        var reconnected = false
                        for (retryDelayMs in QUICK_RECONNECT_DELAYS_MS) {
                            delay(retryDelayMs)
                            if (!isActive || store.isUserDisconnected() || !wifiMonitor.isWifiConnected() || isManualRetryInProgress) {
                                break
                            }
                            if (probeEndpointOrDefaultPort(
                                    host = target.address,
                                    port = target.port,
                                    reconnect = true,
                                    timeoutMillis = RECOVER_PROBE_TIMEOUT_MS
                                )
                            ) {
                                reconnected = true
                                break
                            }
                        }
                        if (reconnected) {
                            reconnectAttempt = 0
                            continue
                        }
                    }
                    if (wifiMonitor.isWifiConnected() && !store.isUserDisconnected()) {
                        markConnectionLost()
                    }
                    reconnectAttempt = 0
                    continue
                }

                // 미연결 상태: 점진적 백오프로 저장된 주소·고정 포트 프로브 및 NSD 재탐색 수행
                val backoffMs = when (reconnectAttempt) {
                    0 -> RECONNECT_INITIAL_MS
                    1 -> RECONNECT_SECOND_MS
                    else -> RECONNECT_MAX_MS
                }
                waitOrWakeUp(backoffMs)
                val latest = RemoteAutomationStateHub.status.value
                if (latest.mode != AutomationMode.SENDER || latest.canSend || store.isUserDisconnected() || !wifiMonitor.isWifiConnected() || isManualRetryInProgress) {
                    continue
                }
                reconnectAttempt += 1
                val candidate = currentEndpoint ?: store.lastEndpoint()?.toRemoteEndpointOrNull()
                val probed = candidate != null &&
                    probeEndpointOrDefaultPort(candidate.address, candidate.port, reconnect = true)
                if (!probed && reconnectAttempt % DISCOVERY_RESTART_EVERY == 1) {
                    discovery.restart()
                }
            }
        }
    }

    private fun stopConnectionLoop() {
        connectionLoopJob?.cancel()
        connectionLoopJob = null
        closeObserveSocket()
    }

    /**
     * 수신 기기에 상시 관찰 스트림(ObserveRequest)을 연결해 실시간 상태 업데이트와 15초 하트비트를 수신합니다.
     * 반환값: 스트림 연결에 한 번이라도 성공한 뒤 종료되었는지 여부
     */
    private fun runObserveStream(target: RemoteEndpoint): Boolean {
        var connectedOnce = false
        try {
            val socket = RemoteSocketTransport.openSocket(
                target = target,
                connectTimeoutMillis = OBSERVE_CONNECT_TIMEOUT_MS,
                readTimeoutMillis = RemoteAutomationProtocol.STREAM_SOCKET_TIMEOUT_MS
            )
            synchronized(observeSocketLock) {
                observeSocket = socket
                isObserveStreamAlive = true
            }
            socket.use { active ->
                RemoteSocketTransport.sendMessage(
                    active,
                    RemoteProtocolMessage.ObserveRequest(senderId = store.installationId())
                )
                val reader = RemoteSocketTransport.newReader(active)
                while (true) {
                    val line = reader.readLine() ?: break
                    connectedOnce = true
                    when (val message = RemoteAutomationProtocol.decode(line)) {
                        is RemoteProtocolMessage.StateUpdate -> applyObservedState(message)
                        is RemoteProtocolMessage.PingResult -> applyObservedHeartbeat(target, message)
                        else -> Unit
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // 소켓 타임아웃/EOF/연결 재설정 시 루프에서 자동 복구합니다.
        } finally {
            synchronized(observeSocketLock) {
                isObserveStreamAlive = false
                observeSocket = null
            }
        }
        return connectedOnce
    }

    private fun applyObservedState(update: RemoteProtocolMessage.StateUpdate) {
        if (RemoteAutomationStateHub.status.value.mode != AutomationMode.SENDER) return
        val previousObservedRequestId = observedRequestId
        if (update.state is AutomationRunState.Running && update.requestId.isNotBlank()) {
            observedRequestId = update.requestId
        } else if (update.state.isTerminal() || update.state is AutomationRunState.Idle) {
            if (update.requestId.isBlank() || observedRequestId == update.requestId) {
                observedRequestId = null
            }
        }
        RemoteAutomationStateHub.update { current ->
            if (current.mode != AutomationMode.SENDER) return@update current
            val shouldApplyState = RemoteObservedStatePolicy.shouldApply(
                currentState = current.automationState,
                observedRequestId = previousObservedRequestId,
                update = update
            )
            if (shouldApplyState) {
                current.copy(automationState = update.state)
            } else {
                current
            }
        }
    }

    private fun applyObservedHeartbeat(target: RemoteEndpoint, heartbeat: RemoteProtocolMessage.PingResult) {
        if (RemoteAutomationStateHub.status.value.mode != AutomationMode.SENDER) return
        if (heartbeat.activeState is AutomationRunState.Running && !heartbeat.activeRequestId.isNullOrBlank()) {
            observedRequestId = heartbeat.activeRequestId
        }
        val deviceName = heartbeat.deviceName.ifBlank { target.name }
        RemoteAutomationStateHub.update { current ->
            if (current.mode != AutomationMode.SENDER) return@update current
            if (!current.isPaired || current.discoveredDeviceName != deviceName) {
                current.copy(
                    discoveredDeviceName = deviceName,
                    isPaired = true,
                    connectionMessage = "$deviceName 연결됨"
                )
            } else {
                current
            }
        }
    }

    private fun closeObserveSocket() {
        val socket = synchronized(observeSocketLock) {
            isObserveStreamAlive = false
            val current = observeSocket
            observeSocket = null
            current
        }
        socket?.let { runCatching { it.close() } }
    }

    private fun onServiceResolved(resolved: RemoteEndpoint) {
        if (resolved.receiverId == store.installationId()) return
        if (RemoteAutomationStateHub.status.value.mode != AutomationMode.SENDER) return
        resolved.address.hostAddress?.let { host ->
            store.saveLastEndpoint(
                SavedRemoteEndpoint(
                    receiverId = resolved.receiverId,
                    name = resolved.name,
                    host = host,
                    port = resolved.port
                )
            )
        }
        val previous = currentEndpoint
        currentEndpoint = resolved
        if (previous != null && (previous.address != resolved.address || previous.port != resolved.port)) {
            closeObserveSocket()
        }
        val isUserDisconnected = store.isUserDisconnected()
        val wantsReconnect = pendingReconnect && !isUserDisconnected
        if (!resolved.isPaired && wantsReconnect) {
            RemoteAutomationStateHub.update {
                if (it.mode == AutomationMode.SENDER) {
                    it.copy(
                        discoveredDeviceName = resolved.name,
                        isPaired = false,
                        connectionMessage = "${resolved.name} 연결 중..."
                    )
                } else {
                    it
                }
            }
            scope.launch(Dispatchers.IO) {
                probeEndpointOrDefaultPort(resolved.address, resolved.port, reconnect = true)
            }
            return
        }

        val isPaired = !isUserDisconnected && resolved.isPaired
        if (isPaired) {
            pendingReconnect = false
        }
        RemoteAutomationStateHub.update {
            if (it.mode == AutomationMode.SENDER) {
                it.copy(
                    discoveredDeviceName = resolved.name,
                    isPaired = isPaired,
                    connectionMessage = if (isPaired) {
                        "${resolved.name} 연결됨"
                    } else {
                        "${resolved.name} 발견됨 · 재연결을 눌러주세요."
                    }
                )
            } else {
                it
            }
        }
        if (isPaired) {
            wakeUpLoop()
        }
    }

    private fun onServiceLost(serviceName: String) {
        if (RemoteAutomationStateHub.status.value.mode != AutomationMode.SENDER) return
        // 상시 TCP 관찰 스트림이 살아있다면 mDNS onServiceLost는 절전·패킷 유실 오탐이므로 무시합니다.
        if (isObserveStreamAlive) return
        val current = currentEndpoint ?: return
        if (current.name != serviceName) return
        scope.launch(Dispatchers.IO) {
            if (RemoteAutomationStateHub.status.value.mode != AutomationMode.SENDER) return@launch
            if (wifiMonitor.isWifiConnected() &&
                probeEndpointOrDefaultPort(current.address, current.port, reconnect = false)
            ) {
                return@launch
            }
            if (currentEndpoint?.receiverId == current.receiverId && !isObserveStreamAlive) {
                markConnectionLost()
            }
        }
    }

    private fun onDiscoveryError(message: String) {
        RemoteAutomationStateHub.update {
            if (it.mode == AutomationMode.SENDER && !it.canSend) {
                it.copy(connectionMessage = message)
            } else {
                it
            }
        }
    }

    private fun handleWifiChanged() {
        val current = RemoteAutomationStateHub.status.value
        if (current.mode != AutomationMode.SENDER || store.isUserDisconnected()) return
        autoRecoverJob?.cancel()
        autoRecoverJob = scope.launch(Dispatchers.IO) {
            delay(WIFI_RECOVER_DEBOUNCE_MS)
            if (!isManualRetryInProgress &&
                RemoteAutomationStateHub.status.value.mode == AutomationMode.SENDER &&
                !store.isUserDisconnected() &&
                wifiMonitor.isWifiConnected()
            ) {
                lastAutoRecoverElapsedMs = SystemClock.elapsedRealtime()
                closeObserveSocket()
                triggerFastRecoverAndRestart()
            }
        }
    }

    private fun handleWifiLost() {
        closeObserveSocket()
        currentEndpoint = null
        autoRecoverJob?.cancel()
        RemoteAutomationStateHub.update {
            if (it.mode == AutomationMode.SENDER) {
                it.copy(
                    discoveredDeviceName = "",
                    isPaired = false,
                    connectionMessage = "Wi-Fi에 연결되어 있지 않습니다."
                )
            } else {
                it
            }
        }
    }

    private fun markConnectionLost() {
        currentEndpoint = null
        RemoteAutomationStateHub.update {
            if (it.mode == AutomationMode.SENDER) {
                it.copy(
                    discoveredDeviceName = "",
                    isPaired = false,
                    connectionMessage = if (wifiMonitor.isWifiConnected()) {
                        "S25 FE를 찾지 못했습니다. 수신 모드와 Wi-Fi를 확인해주세요."
                    } else {
                        "Wi-Fi에 연결되어 있지 않습니다."
                    }
                )
            } else {
                it
            }
        }
    }

    private suspend fun triggerFastRecoverAndRestart() {
        if (!wifiMonitor.isWifiConnected() || store.isUserDisconnected()) return
        val candidate = currentEndpoint ?: store.lastEndpoint()?.toRemoteEndpointOrNull()
        coroutineScope {
            if (candidate != null) {
                launch {
                    probeEndpointOrDefaultPort(
                        host = candidate.address,
                        port = candidate.port,
                        reconnect = true
                    )
                }
            }
            launch { discovery.restart() }
        }
        wakeUpLoop()
    }

    private suspend fun recoverEndpointQuickly(failedTarget: RemoteEndpoint): RemoteEndpoint? {
        if (probeEndpointOrDefaultPort(
                host = failedTarget.address,
                port = failedTarget.port,
                reconnect = true,
                timeoutMillis = RECOVER_PROBE_TIMEOUT_MS
            )
        ) {
            return currentEndpoint
        }
        val saved = store.lastEndpoint()?.toRemoteEndpointOrNull()
        if (saved != null &&
            (saved.address != failedTarget.address || saved.port != failedTarget.port) &&
            probeEndpointOrDefaultPort(
                host = saved.address,
                port = saved.port,
                reconnect = true,
                timeoutMillis = RECOVER_PROBE_TIMEOUT_MS
            )
        ) {
            return currentEndpoint
        }
        discovery.restart()
        val resolved = withTimeoutOrNull(QUICK_RECOVER_DISCOVERY_WAIT_MS) {
            RemoteAutomationStateHub.status.first {
                it.mode != AutomationMode.SENDER || (it.canSend && currentEndpoint != null)
            }
        }
        return if (resolved?.canSend == true) currentEndpoint else null
    }

    private fun probeEndpointOrDefaultPort(
        host: InetAddress,
        port: Int,
        reconnect: Boolean,
        timeoutMillis: Int = RemoteAutomationProtocol.FAST_PROBE_TIMEOUT_MS
    ): Boolean {
        val (resolvedPort, pingResult) = RemoteSocketTransport.pingOrDefaultPort(
            host = host,
            port = port,
            senderId = store.installationId(),
            reconnect = reconnect,
            timeoutMillis = timeoutMillis
        ) ?: return false
        if (!pingResult.ready || pingResult.receiverId.isBlank() || pingResult.receiverId == store.installationId()) {
            return false
        }

        val resolvedName = pingResult.deviceName.ifBlank { "S25 FE" }
        val resolved = RemoteEndpoint(
            receiverId = pingResult.receiverId,
            name = resolvedName,
            address = host,
            port = resolvedPort,
            isPaired = true
        )
        currentEndpoint = resolved
        pendingReconnect = false
        host.hostAddress?.let { ip ->
            store.saveLastEndpoint(
                SavedRemoteEndpoint(
                    receiverId = resolved.receiverId,
                    name = resolved.name,
                    host = ip,
                    port = resolved.port
                )
            )
        }
        RemoteAutomationStateHub.update {
            if (it.mode == AutomationMode.SENDER) {
                it.copy(
                    discoveredDeviceName = resolved.name,
                    isPaired = true,
                    connectionMessage = "${resolved.name} 연결됨"
                )
            } else {
                it
            }
        }
        wakeUpLoop()
        return true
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
        private const val SENDER_RETRY_TIMEOUT_MS = 3_500L
        private const val WIFI_RECOVER_DEBOUNCE_MS = 400L
        private const val FOREGROUND_RECOVER_COOLDOWN_MS = 3_000L
        private const val QUICK_RECOVER_DISCOVERY_WAIT_MS = 2_000L
        private const val OBSERVE_CONNECT_TIMEOUT_MS = 3_000
        private const val RECOVER_PROBE_TIMEOUT_MS = 2_500
        private val QUICK_RECONNECT_DELAYS_MS = longArrayOf(600L, 1_200L)
        private const val IDLE_POLL_MS = 3_000L
        private const val RECONNECT_INITIAL_MS = 2_000L
        private const val RECONNECT_SECOND_MS = 4_000L
        private const val RECONNECT_MAX_MS = 8_000L
        private const val DISCOVERY_RESTART_EVERY = 2
    }
}

internal object RemoteObservedStatePolicy {
    /**
     * 상시 관찰 스트림이 수신한 상태를 현재 UI 상태에 반영할지 판별합니다.
     * - Idle 스냅샷은 현재 실행 중(Running)일 때만 반영해 기존 완료/중지/실패 표시를 보호합니다.
     * - 종료 상태(Success/Stopped/Failure)는 실행 중이거나 요청 ID가 일치할 때만 반영해
     *   유휴 상태에서 새로 붙은 송신기에 오래된 최근 종료 스냅샷이 덮어씌워지는 현상을 막습니다.
     */
    fun shouldApply(
        currentState: AutomationRunState,
        observedRequestId: String?,
        update: RemoteProtocolMessage.StateUpdate
    ): Boolean {
        return when {
            update.state is AutomationRunState.Idle -> currentState is AutomationRunState.Running
            update.state.isTerminal() -> {
                currentState is AutomationRunState.Running ||
                    update.requestId.isBlank() ||
                    (observedRequestId != null && update.requestId == observedRequestId)
            }
            else -> true
        }
    }
}
