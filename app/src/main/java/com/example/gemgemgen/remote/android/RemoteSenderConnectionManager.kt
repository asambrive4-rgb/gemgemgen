// 역할: 송신(SENDER) 모드의 단일 상태 머신(8초 유예)·후보 주소부(mDNS 분리)·Wi-Fi 바인딩 양방향 상시 관찰 스트림·자동 복구 및 진행 중 작업 이어받기를 전담합니다.
package com.example.gemgemgen.remote.android

import android.content.Context
import android.net.Network
import android.os.SystemClock
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.isTerminal
import com.example.gemgemgen.remote.domain.ConnectedEndpointInfo
import com.example.gemgemgen.remote.domain.EndpointCandidate
import com.example.gemgemgen.remote.domain.EndpointCandidateBook
import com.example.gemgemgen.remote.domain.RemoteObservedStatePolicy
import com.example.gemgemgen.remote.domain.SenderConnectionEvent
import com.example.gemgemgen.remote.domain.SenderConnectionPhase
import com.example.gemgemgen.remote.domain.SenderConnectionStateMachine
import com.example.gemgemgen.remote.domain.toUiProjection
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import java.io.IOException
import java.net.Inet4Address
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

    private val stateLock = Any()
    private val stateMachine = SenderConnectionStateMachine()
    private val candidateBook = EndpointCandidateBook()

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

    fun currentWifiNetwork(): Network? = wifiMonitor.currentWifiNetwork()

    fun start() {
        store.saveUserDisconnected(false)
        pendingReconnect = true
        wifiMonitor.start()
        val saved = store.lastEndpoint()?.toRemoteEndpointOrNull()
        if (saved != null) {
            candidateBook.seedSaved(saved.toCandidate())
        }
        applyStateEvent(
            SenderConnectionEvent.Reset(
                wifiConnected = wifiMonitor.isWifiConnected(),
                userDisconnected = false
            )
        )
        discovery.start()
        startConnectionLoop()
        if (wifiMonitor.isWifiConnected() && saved != null) {
            scope.launch(Dispatchers.IO) {
                probeEndpointOrDefaultPort(saved.address, saved.port, reconnect = true)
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
        candidateBook.clearConfirmed()
        currentEndpoint = null
        observedRequestId = null
        synchronized(stateLock) {
            stateMachine.onEvent(
                SenderConnectionEvent.Reset(
                    wifiConnected = false,
                    userDisconnected = false
                )
            )
        }
    }

    fun close() {
        stop()
        discovery.close()
    }

    fun onUserDisconnected() {
        closeObserveSocket()
        pendingReconnect = false
        observedRequestId = null
        candidateBook.clearConfirmed()
        currentEndpoint = null
        applyStateEvent(SenderConnectionEvent.UserDisconnected)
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
            val phase = currentPhase()
            if ((phase is SenderConnectionPhase.Connected || phase is SenderConnectionPhase.Reconnecting) &&
                activeEndpoint != null
            ) {
                val alive = probeEndpointOrDefaultPort(
                    host = activeEndpoint.address,
                    port = activeEndpoint.port,
                    reconnect = false
                )
                if (!alive) {
                    closeObserveSocket()
                    wakeUpLoop()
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
            if (candidate != null) {
                candidateBook.seedSaved(candidate.toCandidate())
            }
            onAbortActiveRequest()
            closeObserveSocket()
            store.saveUserDisconnected(false)
            pendingReconnect = true
            candidateBook.clearConfirmed()
            currentEndpoint = null
            observedRequestId = null
            RemoteAutomationStateHub.update {
                it.copy(automationState = AutomationRunState.Idle)
            }
            applyStateEvent(SenderConnectionEvent.ManualRetryStarted)

            coroutineScope {
                val probeJob = launch {
                    tryProbeOrderedCandidates(
                        reconnect = true,
                        timeoutMillis = RemoteAutomationProtocol.FAST_PROBE_TIMEOUT_MS
                    )
                }
                launch { discovery.restart() }
                withTimeoutOrNull(SENDER_RETRY_TIMEOUT_MS) {
                    RemoteAutomationStateHub.status.first {
                        it.canSend || it.mode != AutomationMode.SENDER
                    }
                }
                probeJob.cancel()
            }

            val connected = RemoteAutomationStateHub.status.value.canSend
            if (connected) {
                pendingReconnect = false
                wakeUpLoop()
            } else {
                applyStateEvent(SenderConnectionEvent.ManualRetryFailed(wifiMonitor.isWifiConnected()))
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

    /** 소켓 연결 단계에서 실패한 경우 Wi-Fi 바인딩과 함께 1회 즉시 엔드포인트를 복구한 뒤 재연결합니다. */
    suspend fun openSocketWithRecovery(
        initialTarget: RemoteEndpoint,
        timeoutMillis: Int
    ): Socket {
        val wifiNetwork = wifiMonitor.currentWifiNetwork()
        val firstAttempt = runCatching {
            RemoteSocketTransport.openSocket(
                target = initialTarget,
                readTimeoutMillis = timeoutMillis,
                wifiNetwork = wifiNetwork
            )
        }
        if (firstAttempt.isSuccess) return firstAttempt.getOrThrow()
        val initialError = firstAttempt.exceptionOrNull()
        if (initialError !is IOException || !wifiMonitor.isWifiConnected()) {
            throw initialError ?: IOException("수신 기기에 연결하지 못했습니다.")
        }
        val recovered = recoverEndpointQuickly(initialTarget) ?: throw initialError
        return RemoteSocketTransport.openSocket(
            target = recovered,
            readTimeoutMillis = timeoutMillis,
            wifiNetwork = wifiMonitor.currentWifiNetwork()
        )
    }

    suspend fun requestOnceWithRecovery(
        target: RemoteEndpoint,
        request: RemoteProtocolMessage,
        timeoutMillis: Int = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
        readResponse: Boolean = true
    ): Result<String?> {
        val firstAttempt = runCatching {
            RemoteSocketTransport.openSocket(
                target = target,
                readTimeoutMillis = timeoutMillis,
                wifiNetwork = wifiMonitor.currentWifiNetwork()
            ).use { socket ->
                RemoteSocketTransport.writeLineStrict(socket, request)
                if (readResponse) {
                    RemoteSocketTransport.readLine(socket)
                } else {
                    null
                }
            }
        }
        val needsRetry = (firstAttempt.isFailure && firstAttempt.exceptionOrNull() is IOException) ||
            (readResponse && firstAttempt.isSuccess && firstAttempt.getOrNull() == null)
        if (!needsRetry || !wifiMonitor.isWifiConnected()) {
            return firstAttempt
        }
        val recovered = recoverEndpointQuickly(target) ?: return firstAttempt
        return runCatching {
            RemoteSocketTransport.openSocket(
                target = recovered,
                readTimeoutMillis = timeoutMillis,
                wifiNetwork = wifiMonitor.currentWifiNetwork()
            ).use { socket ->
                RemoteSocketTransport.writeLineStrict(socket, request)
                if (readResponse) {
                    RemoteSocketTransport.readLine(socket)
                } else {
                    null
                }
            }
        }
    }

    suspend inline fun <reified T : RemoteProtocolMessage> decodeOnceWithRecovery(
        target: RemoteEndpoint,
        request: RemoteProtocolMessage,
        timeoutMillis: Int = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS
    ): T? = requestOnceWithRecovery(
        target = target,
        request = request,
        timeoutMillis = timeoutMillis,
        readResponse = true
    ).getOrNull()?.let { RemoteAutomationProtocol.decode(it) as? T }

    private fun startConnectionLoop() {
        connectionLoopJob?.cancel()
        connectionLoopJob = scope.launch(Dispatchers.IO) {
            var reconnectAttempt = 0
            var graceAttempt = 0
            while (isActive) {
                val status = RemoteAutomationStateHub.status.value
                if (status.mode != AutomationMode.SENDER) break
                if (store.isUserDisconnected() || isManualRetryInProgress) {
                    reconnectAttempt = 0
                    graceAttempt = 0
                    waitOrWakeUp(IDLE_POLL_MS)
                    continue
                }

                when (currentPhase()) {
                    is SenderConnectionPhase.Connected -> {
                        val target = currentEndpoint
                        if (target == null) {
                            applyStateEvent(SenderConnectionEvent.SessionDropped(SystemClock.elapsedRealtime()))
                            graceAttempt = 0
                            continue
                        }
                        runObserveStream(target)
                        if (!isActive || RemoteAutomationStateHub.status.value.mode != AutomationMode.SENDER) break
                        if (store.isUserDisconnected() || isManualRetryInProgress) continue
                        applyStateEvent(SenderConnectionEvent.SessionDropped(SystemClock.elapsedRealtime()))
                        graceAttempt = 0
                    }

                    is SenderConnectionPhase.Reconnecting -> {
                        val now = SystemClock.elapsedRealtime()
                        val remaining = synchronized(stateLock) { stateMachine.remainingGraceMs(now) }
                        if (remaining <= 0L) {
                            val next = applyStateEvent(
                                SenderConnectionEvent.GraceTick(
                                    nowMs = now,
                                    wifiConnected = wifiMonitor.isWifiConnected()
                                )
                            )
                            if (next is SenderConnectionPhase.Disconnected) {
                                candidateBook.clearConfirmed()
                                currentEndpoint = null
                                reconnectAttempt = 0
                            }
                            graceAttempt = 0
                            continue
                        }

                        if (!wifiMonitor.isWifiConnected()) {
                            waitOrWakeUp(minOf(WIFI_TEMP_WAIT_MS, remaining))
                            continue
                        }

                        val recovered = tryProbeOrderedCandidates(
                            reconnect = true,
                            timeoutMillis = RECOVER_PROBE_TIMEOUT_MS
                        )
                        if (recovered) {
                            graceAttempt = 0
                            reconnectAttempt = 0
                            continue
                        }
                        if (graceAttempt == 1) {
                            discovery.restart()
                        }
                        val retryDelayMs = GRACE_RETRY_DELAYS_MS
                            .getOrElse(graceAttempt) { GRACE_RETRY_DELAYS_MS.last() }
                            .coerceAtMost(remaining)
                        graceAttempt += 1
                        waitOrWakeUp(retryDelayMs)
                    }

                    is SenderConnectionPhase.Disconnected,
                    is SenderConnectionPhase.Connecting -> {
                        graceAttempt = 0
                        if (!wifiMonitor.isWifiConnected()) {
                            reconnectAttempt = 0
                            waitOrWakeUp(IDLE_POLL_MS)
                            continue
                        }
                        val backoffMs = when (reconnectAttempt) {
                            0 -> RECONNECT_INITIAL_MS
                            1 -> RECONNECT_SECOND_MS
                            else -> RECONNECT_MAX_MS
                        }
                        waitOrWakeUp(backoffMs)
                        val latest = RemoteAutomationStateHub.status.value
                        if (latest.mode != AutomationMode.SENDER ||
                            store.isUserDisconnected() ||
                            !wifiMonitor.isWifiConnected() ||
                            isManualRetryInProgress ||
                            currentPhase() is SenderConnectionPhase.Connected
                        ) {
                            continue
                        }
                        reconnectAttempt += 1
                        val probed = tryProbeOrderedCandidates(
                            reconnect = true,
                            timeoutMillis = RemoteAutomationProtocol.FAST_PROBE_TIMEOUT_MS
                        )
                        if (!probed && reconnectAttempt % DISCOVERY_RESTART_EVERY == 1) {
                            discovery.restart()
                        }
                    }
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
     * 수신 기기에 양방향 상시 관찰 스트림(ObserveRequest)을 연결해 실시간 상태 업데이트와
     * 6초 주기 Ping/Pong 하트비트를 주고받습니다.
     */
    private suspend fun runObserveStream(target: RemoteEndpoint): Boolean {
        var connectedOnce = false
        var activeSocket: Socket? = null
        try {
            val socket = RemoteSocketTransport.openSocket(
                target = target,
                connectTimeoutMillis = OBSERVE_CONNECT_TIMEOUT_MS,
                readTimeoutMillis = RemoteAutomationProtocol.OBSERVE_READ_TIMEOUT_MS,
                wifiNetwork = wifiMonitor.currentWifiNetwork()
            )
            activeSocket = socket
            synchronized(observeSocketLock) {
                observeSocket = socket
                isObserveStreamAlive = true
            }
            socket.use { active ->
                RemoteSocketTransport.writeLineStrict(
                    active,
                    RemoteProtocolMessage.ObserveRequest(senderId = store.installationId())
                )
                coroutineScope {
                    val heartbeatJob = launch(Dispatchers.IO) {
                        while (isActive) {
                            delay(RemoteAutomationProtocol.OBSERVE_HEARTBEAT_INTERVAL_MS)
                            try {
                                RemoteSocketTransport.writeLineStrict(
                                    active,
                                    RemoteProtocolMessage.PingRequest(
                                        senderId = store.installationId(),
                                        reconnect = false
                                    )
                                )
                            } catch (_: Exception) {
                                runCatching { active.close() }
                                break
                            }
                        }
                    }
                    try {
                        val reader = RemoteSocketTransport.newReader(active)
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            if (!connectedOnce) {
                                connectedOnce = true
                                confirmEndpointSession(target, target.name)
                            }
                            when (val message = RemoteAutomationProtocol.decode(line)) {
                                is RemoteProtocolMessage.StateUpdate -> applyObservedState(message)
                                is RemoteProtocolMessage.PingResult -> applyObservedHeartbeat(target, message)
                                else -> Unit
                            }
                        }
                    } finally {
                        heartbeatJob.cancel()
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // 소켓 타임아웃/EOF/연결 재설정 시 유예 기반 자동 복구로 넘어갑니다.
        } finally {
            synchronized(observeSocketLock) {
                if (observeSocket === activeSocket) {
                    isObserveStreamAlive = false
                    observeSocket = null
                }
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
        val host = target.address.hostAddress.orEmpty()
        applyStateEvent(
            SenderConnectionEvent.SessionHeartbeat(
                endpoint = ConnectedEndpointInfo(
                    receiverId = target.receiverId,
                    host = host,
                    port = target.port
                ),
                deviceName = deviceName
            )
        )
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
        val candidate = resolved.toCandidate()
        val addressChanged = candidateBook.recordDiscovered(candidate)
        if (candidate.host.isNotBlank() && (candidate.isIpv4 || store.lastEndpoint() == null)) {
            store.saveLastEndpoint(
                SavedRemoteEndpoint(
                    receiverId = resolved.receiverId,
                    name = resolved.name,
                    host = candidate.host,
                    port = resolved.port
                )
            )
        }

        val isUserDisconnected = store.isUserDisconnected()
        val wantsReconnect = pendingReconnect && !isUserDisconnected
        val phase = applyStateEvent(
            SenderConnectionEvent.CandidateDiscovered(
                deviceName = resolved.name,
                isReceiverPaired = resolved.isPaired,
                wantsAutoReconnect = wantsReconnect
            )
        )

        if (phase is SenderConnectionPhase.Connected && phase.endpoint.receiverId == resolved.receiverId) {
            val endpointChanged = phase.endpoint.host != candidate.host || phase.endpoint.port != resolved.port
            if (addressChanged && endpointChanged && wifiMonitor.isWifiConnected()) {
                scope.launch(Dispatchers.IO) {
                    val moved = probeEndpointOrDefaultPort(
                        host = resolved.address,
                        port = resolved.port,
                        reconnect = true
                    )
                    if (moved) {
                        closeObserveSocket()
                        wakeUpLoop()
                    }
                }
            }
            return
        }

        if (!isUserDisconnected) {
            if (!resolved.isPaired && wantsReconnect) {
                scope.launch(Dispatchers.IO) {
                    probeEndpointOrDefaultPort(resolved.address, resolved.port, reconnect = true)
                }
            } else if (resolved.isPaired) {
                wakeUpLoop()
            }
        }
    }

    /** mDNS onServiceLost는 탐색 후보 목록에서만 제거하며 실제 연결 상태를 절대 끊지 않습니다. */
    private fun onServiceLost(serviceName: String) {
        candidateBook.markDiscoveryLost(serviceName)
    }

    private fun onDiscoveryError(message: String) {
        applyStateEvent(SenderConnectionEvent.DiscoveryError(message))
    }

    private fun handleWifiChanged() {
        val current = RemoteAutomationStateHub.status.value
        if (current.mode != AutomationMode.SENDER || store.isUserDisconnected()) return
        autoRecoverJob?.cancel()
        autoRecoverJob = scope.launch(Dispatchers.IO) {
            delay(WIFI_RECOVER_DEBOUNCE_MS)
            if (isManualRetryInProgress ||
                RemoteAutomationStateHub.status.value.mode != AutomationMode.SENDER ||
                store.isUserDisconnected() ||
                !wifiMonitor.isWifiConnected()
            ) {
                return@launch
            }
            lastAutoRecoverElapsedMs = SystemClock.elapsedRealtime()
            applyStateEvent(SenderConnectionEvent.WifiAvailable)
            val activeEndpoint = currentEndpoint
            if (isObserveStreamAlive && activeEndpoint != null) {
                val alive = probeEndpointOrDefaultPort(
                    host = activeEndpoint.address,
                    port = activeEndpoint.port,
                    reconnect = false
                )
                if (alive) {
                    return@launch
                }
            }
            closeObserveSocket()
            triggerFastRecoverAndRestart()
        }
    }

    private fun handleWifiLost() {
        closeObserveSocket()
        autoRecoverJob?.cancel()
        val next = applyStateEvent(SenderConnectionEvent.WifiLost(SystemClock.elapsedRealtime()))
        if (next is SenderConnectionPhase.Disconnected) {
            candidateBook.clearConfirmed()
            currentEndpoint = null
        }
        wakeUpLoop()
    }

    private suspend fun triggerFastRecoverAndRestart() {
        if (!wifiMonitor.isWifiConnected() || store.isUserDisconnected()) return
        coroutineScope {
            launch {
                tryProbeOrderedCandidates(
                    reconnect = true,
                    timeoutMillis = RemoteAutomationProtocol.FAST_PROBE_TIMEOUT_MS
                )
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
        val candidates = candidateBook.orderedCandidates()
        for (candidate in candidates) {
            val addr = runCatching { InetAddress.getByName(candidate.host) }.getOrNull() ?: continue
            if (addr == failedTarget.address && candidate.port == failedTarget.port) continue
            if (probeEndpointOrDefaultPort(
                    host = addr,
                    port = candidate.port,
                    reconnect = true,
                    timeoutMillis = RECOVER_PROBE_TIMEOUT_MS
                )
            ) {
                return currentEndpoint
            }
        }
        discovery.restart()
        val resolved = withTimeoutOrNull(QUICK_RECOVER_DISCOVERY_WAIT_MS) {
            RemoteAutomationStateHub.status.first {
                it.mode != AutomationMode.SENDER || (it.canSend && currentEndpoint != null)
            }
        }
        return if (resolved?.canSend == true) currentEndpoint else null
    }

    private fun tryProbeOrderedCandidates(
        reconnect: Boolean,
        timeoutMillis: Int
    ): Boolean {
        val candidates = buildList {
            addAll(candidateBook.orderedCandidates())
            if (isEmpty()) {
                store.lastEndpoint()?.toRemoteEndpointOrNull()?.toCandidate()?.let {
                    candidateBook.seedSaved(it)
                    add(it)
                }
            }
        }
        for (candidate in candidates) {
            val addr = runCatching { InetAddress.getByName(candidate.host) }.getOrNull() ?: continue
            if (probeEndpointOrDefaultPort(addr, candidate.port, reconnect, timeoutMillis)) {
                return true
            }
        }
        return false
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
            timeoutMillis = timeoutMillis,
            wifiNetwork = wifiMonitor.currentWifiNetwork()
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
        confirmEndpointSession(resolved, resolvedName)
        wakeUpLoop()
        return true
    }

    private fun confirmEndpointSession(endpoint: RemoteEndpoint, deviceName: String) {
        val candidate = endpoint.toCandidate().copy(name = deviceName, isReceiverPaired = true)
        candidateBook.recordConfirmed(candidate)
        currentEndpoint = endpoint.copy(name = deviceName, isPaired = true)
        pendingReconnect = false
        if (candidate.host.isNotBlank()) {
            store.saveLastEndpoint(
                SavedRemoteEndpoint(
                    receiverId = candidate.receiverId,
                    name = deviceName,
                    host = candidate.host,
                    port = candidate.port
                )
            )
        }
        applyStateEvent(
            SenderConnectionEvent.SessionEstablished(
                endpoint = ConnectedEndpointInfo(
                    receiverId = candidate.receiverId,
                    host = candidate.host,
                    port = candidate.port
                ),
                deviceName = deviceName
            )
        )
    }

    private fun currentPhase(): SenderConnectionPhase = synchronized(stateLock) { stateMachine.phase }

    private fun applyStateEvent(event: SenderConnectionEvent): SenderConnectionPhase {
        val next = synchronized(stateLock) { stateMachine.onEvent(event) }
        publishProjection(next)
        return next
    }

    private fun publishProjection(phase: SenderConnectionPhase) {
        val projection = phase.toUiProjection()
        RemoteAutomationStateHub.update { current ->
            if (current.mode != AutomationMode.SENDER) return@update current
            if (current.isPaired == projection.isPaired &&
                current.discoveredDeviceName == projection.discoveredDeviceName &&
                current.connectionMessage == projection.connectionMessage
            ) {
                current
            } else {
                current.copy(
                    isPaired = projection.isPaired,
                    discoveredDeviceName = projection.discoveredDeviceName,
                    connectionMessage = projection.connectionMessage
                )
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

    private fun RemoteEndpoint.toCandidate(): EndpointCandidate = EndpointCandidate(
        receiverId = receiverId,
        name = name,
        host = address.hostAddress.orEmpty(),
        port = port,
        isIpv4 = address is Inet4Address,
        isReceiverPaired = isPaired
    )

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
        private const val WIFI_TEMP_WAIT_MS = 500L
        private val GRACE_RETRY_DELAYS_MS = longArrayOf(300L, 700L, 1_200L, 1_800L)
        private const val IDLE_POLL_MS = 3_000L
        private const val RECONNECT_INITIAL_MS = 2_000L
        private const val RECONNECT_SECOND_MS = 4_000L
        private const val RECONNECT_MAX_MS = 8_000L
        private const val DISCOVERY_RESTART_EVERY = 2
    }
}
