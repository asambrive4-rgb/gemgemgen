// 역할: RemoteServiceDiscovery 탐색, 고속 TCP 핑 프로브, 주기적 연결 워치독·mDNS 오탐 검증·Wi-Fi 변동·포그라운드 복귀 자동 복구 및 소켓 통신을 통해 원격 수신 기기를 안정적으로 연결 유지하고, 새로고침 및 생명주기 종료 시 자원을 회수하며 진행 상태를 상태 허브로 전파합니다.
package com.example.gemgemgen.remote.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.automation.domain.isTerminal
import com.example.gemgemgen.core.SharedDefaults
import com.example.gemgemgen.remote.domain.RemoteAutomationRequest
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import com.example.gemgemgen.remote.usecase.RemoteAutomationGateway
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class AndroidRemoteAutomationGateway(context: Context) : RemoteAutomationGateway {
    private val appContext = context.applicationContext
    private val store = RemoteAutomationStore.getInstance(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val discovery = RemoteServiceDiscovery(
        context = appContext,
        onResolved = ::onServiceResolved,
        onLost = ::onServiceLost,
        onError = ::onDiscoveryError
    )
    private val activeRequestLock = Any()
    @Volatile private var endpoint: RemoteEndpoint? = null
    @Volatile private var activeRequestId: String? = null
    @Volatile private var activeSocket: Socket? = null
    @Volatile private var pendingReconnect: Boolean = false
    @Volatile private var isManualRetryInProgress: Boolean = false
    @Volatile private var lastAutoRecoverElapsedMs: Long = 0L
    private var wifiNetworkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var lastWifiIpv4: String? = null
    @Volatile private var wasWifiLost: Boolean = false
    private var autoRecoverJob: Job? = null
    private var serviceLostVerifyJob: Job? = null
    private var connectionWatchdogJob: Job? = null

    override val status = RemoteAutomationStateHub.status

    init {
        scope.launch {
            store.modeFlow.collect { savedMode ->
                if (RemoteAutomationStateHub.status.value.mode != savedMode) {
                    selectMode(savedMode)
                }
            }
        }
    }

    override fun selectMode(mode: AutomationMode) {
        store.saveMode(mode)
        val wifiReady = isWifiConnected()
        RemoteAutomationStateHub.update {
            it.copy(
                mode = mode,
                isReceiverRunning = false,
                discoveredDeviceName = "",
                isPaired = false,
                connectionMessage = when (mode) {
                    AutomationMode.NORMAL -> ""
                    AutomationMode.SENDER -> if (wifiReady) {
                        "S25 FE를 찾는 중입니다."
                    } else {
                        "Wi-Fi에 연결되어 있지 않습니다."
                    }
                    AutomationMode.RECEIVER -> ""
                },
                message = when (mode) {
                    AutomationMode.RECEIVER -> if (wifiReady) {
                        "수신 대기를 시작하는 중입니다."
                    } else {
                        "Wi-Fi에 연결되어 있지 않습니다."
                    }
                    else -> ""
                },
                automationState = AutomationRunState.Idle
            )
        }

        when (mode) {
            AutomationMode.NORMAL -> {
                unregisterWifiCallback()
                stopConnectionWatchdog()
                autoRecoverJob?.cancel()
                autoRecoverJob = null
                serviceLostVerifyJob?.cancel()
                serviceLostVerifyJob = null
                pendingReconnect = false
                discovery.stop()
                endpoint = null
                appContext.stopService(RemoteAutomationReceiverService.intent(appContext))
            }
            AutomationMode.SENDER -> {
                store.saveUserDisconnected(false)
                pendingReconnect = true
                appContext.stopService(RemoteAutomationReceiverService.intent(appContext))
                registerWifiCallback()
                discovery.start()
                startConnectionWatchdog()
                if (wifiReady) {
                    scope.launch(Dispatchers.IO) {
                        val saved = store.lastEndpoint()?.toRemoteEndpointOrNull()
                        if (saved != null) {
                            probeEndpointOrDefaultPort(saved.address, saved.port, reconnect = true)
                        }
                    }
                }
            }
            AutomationMode.RECEIVER -> {
                unregisterWifiCallback()
                stopConnectionWatchdog()
                autoRecoverJob?.cancel()
                autoRecoverJob = null
                serviceLostVerifyJob?.cancel()
                serviceLostVerifyJob = null
                pendingReconnect = false
                discovery.stop()
                endpoint = null
                ContextCompat.startForegroundService(
                    appContext,
                    RemoteAutomationReceiverService.intent(appContext)
                )
            }
        }
    }

    override fun onForegroundResumed() {
        val current = status.value
        if (current.mode != AutomationMode.SENDER) return
        if (store.isUserDisconnected()) return
        if (current.automationState is AutomationRunState.Running) return
        if (isManualRetryInProgress || !isWifiConnected()) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastAutoRecoverElapsedMs < FOREGROUND_RECOVER_COOLDOWN_MS) return
        lastAutoRecoverElapsedMs = now
        autoRecoverJob?.cancel()
        autoRecoverJob = scope.launch(Dispatchers.IO) {
            val activeEndpoint = endpoint
            if (current.canSend && activeEndpoint != null) {
                // 포그라운드 복귀 시 기존 연결이 실제로 살아있는지 즉시 핑 검증하여 유령 연결을 방지합니다.
                if (!probeEndpointOrDefaultPort(activeEndpoint.address, activeEndpoint.port, reconnect = false)) {
                    triggerFastRecoverAndRestart()
                }
            } else {
                triggerFastRecoverAndRestart()
            }
        }
    }

    override suspend fun disconnect(): RemoteActionResult = withContext(Dispatchers.IO) {
        val currentStatus = status.value
        when (currentStatus.mode) {
            AutomationMode.SENDER -> {
                val target = endpoint
                if (target == null || !currentStatus.isPaired) {
                    return@withContext RemoteActionResult.Failure("연결된 기기가 없습니다.")
                }
                val result = decodeOnce<RemoteProtocolMessage.DisconnectResult>(
                    target = target,
                    request = RemoteProtocolMessage.DisconnectRequest(
                        senderId = store.installationId()
                    )
                )

                if (result?.success == true) {
                    store.saveUserDisconnected(true)
                    RemoteAutomationStateHub.update {
                        it.copy(
                            isPaired = false,
                            connectionMessage = "원격 연결을 끊었습니다."
                        )
                    }
                    RemoteActionResult.Success
                } else {
                    val message = result?.message?.takeIf(String::isNotBlank)
                        ?: "수신 기기에 연결할 수 없어 연결을 끊지 못했습니다."
                    RemoteActionResult.Failure(message)
                }
            }
            AutomationMode.RECEIVER -> {
                if (!currentStatus.isPaired) {
                    return@withContext RemoteActionResult.Failure("연결된 기기가 없습니다.")
                }
                store.saveUserDisconnected(true)
                val intent = RemoteAutomationReceiverService.intent(appContext)
                    .setAction(RemoteAutomationReceiverService.ACTION_DISCONNECT)
                appContext.startService(intent)
                RemoteAutomationStateHub.update {
                    it.copy(
                        isPaired = false,
                        message = "원격 연결을 끊었습니다."
                    )
                }
                RemoteActionResult.Success
            }
            AutomationMode.NORMAL -> {
                RemoteActionResult.Failure("연결된 기기가 없습니다.")
            }
        }
    }

    override suspend fun retryConnection(): RemoteActionResult = withContext(Dispatchers.IO) {
        val currentStatus = status.value
        when (currentStatus.mode) {
            AutomationMode.SENDER -> {
                if (!isWifiConnected()) {
                    RemoteAutomationStateHub.update {
                        if (it.mode == AutomationMode.SENDER) {
                            it.copy(
                                isPaired = false,
                                discoveredDeviceName = "",
                                connectionMessage = "Wi-Fi에 연결되어 있지 않습니다."
                            )
                        } else {
                            it
                        }
                    }
                    return@withContext RemoteActionResult.Failure("Wi-Fi에 연결되어 있지 않습니다.")
                }

                isManualRetryInProgress = true
                autoRecoverJob?.cancel()
                try {
                    val candidate = endpoint ?: store.lastEndpoint()?.toRemoteEndpointOrNull()
                    abortActiveRequestForRefresh()
                    store.saveUserDisconnected(false)
                    pendingReconnect = true
                    endpoint = null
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
                        launch {
                            discovery.restart()
                        }
                        withTimeoutOrNull(SENDER_RETRY_TIMEOUT_MS) {
                            status.first { it.canSend || it.mode != AutomationMode.SENDER }
                        }
                        probeJob?.cancel()
                    }

                    if (status.value.canSend) {
                        pendingReconnect = false
                        RemoteActionResult.Success
                    } else {
                        RemoteAutomationStateHub.update {
                            if (!it.canSend && it.mode == AutomationMode.SENDER) {
                                it.copy(connectionMessage = "S25 FE를 찾지 못했습니다.")
                            } else {
                                it
                            }
                        }
                        RemoteActionResult.Failure(
                            "같은 Wi-Fi에서 S25 FE를 찾지 못했습니다. 수신 모드를 확인해주세요."
                        )
                    }
                } finally {
                    isManualRetryInProgress = false
                }
            }
            AutomationMode.RECEIVER -> {
                if (!isWifiConnected()) {
                    RemoteAutomationStateHub.update {
                        if (it.mode == AutomationMode.RECEIVER) {
                            it.copy(
                                isPaired = false,
                                message = "Wi-Fi에 연결되어 있지 않습니다."
                            )
                        } else {
                            it
                        }
                    }
                    return@withContext RemoteActionResult.Failure("Wi-Fi에 연결되어 있지 않습니다.")
                }

                isManualRetryInProgress = true
                try {
                    store.saveUserDisconnected(false)
                    RemoteAutomationStateHub.update {
                        it.copy(
                            isPaired = false,
                            automationState = AutomationRunState.Idle,
                            message = "Wi-Fi 수신 연결을 새로고침하는 중..."
                        )
                    }
                    val intent = RemoteAutomationReceiverService.intent(appContext)
                        .setAction(RemoteAutomationReceiverService.ACTION_REREGISTER)
                    ContextCompat.startForegroundService(appContext, intent)
                    withTimeoutOrNull(RECEIVER_RETRY_TIMEOUT_MS) {
                        status.first {
                            it.mode != AutomationMode.RECEIVER ||
                                (it.isReceiverRunning && it.isPaired)
                        }
                    }
                    val latest = status.value
                    if (latest.mode == AutomationMode.RECEIVER &&
                        latest.isReceiverRunning &&
                        latest.isPaired
                    ) {
                        RemoteActionResult.Success
                    } else {
                        RemoteActionResult.Failure(
                            "수신 대기 새로고침에 실패했습니다. Wi-Fi를 확인해주세요."
                        )
                    }
                } finally {
                    isManualRetryInProgress = false
                }
            }
            AutomationMode.NORMAL -> {
                RemoteActionResult.Failure("원격 모드가 아닙니다.")
            }
        }
    }

    override suspend fun send(
        request: RemoteAutomationRequest
    ) = withContext(Dispatchers.IO) {
        val target = endpoint
        if (target == null || !status.value.isPaired) {
            val failure = AutomationRunState.Failure("연결된 수신 기기를 찾지 못했습니다.")
            RemoteAutomationStateHub.update { it.copy(automationState = failure) }
            return@withContext
        }

        beginRequest(request.requestId)
        try {
            val socket = openSocketWithRecovery(
                initialTarget = target,
                timeoutMillis = RemoteAutomationProtocol.STREAM_SOCKET_TIMEOUT_MS
            )
            if (!attachSocket(request.requestId, socket)) {
                socket.close()
                return@withContext
            }
            socket.use {
                val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true)
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                writer.println(
                    RemoteAutomationProtocol.encode(
                        RemoteProtocolMessage.RunRequest(
                            senderId = store.installationId(),
                            request = request
                        )
                    )
                )

                var receivedTerminal = false
                while (true) {
                    val line = reader.readLine() ?: break
                    val update = RemoteAutomationProtocol.decode(line)
                        as? RemoteProtocolMessage.StateUpdate
                        ?: continue
                    if (update.requestId != request.requestId) continue
                    emitState(request.requestId, update.state)
                    if (update.state.isTerminal()) {
                        receivedTerminal = true
                        break
                    }
                }
                if (!receivedTerminal && isCurrentRequest(request.requestId)) {
                    emitState(
                        request.requestId,
                        AutomationRunState.Failure("S25 FE가 상태 전송을 종료했습니다.")
                    )
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (isCurrentRequest(request.requestId)) {
                emitState(
                    request.requestId,
                    AutomationRunState.Failure(
                        error.message?.let { "S25 FE 연결이 끊어졌습니다: $it" }
                            ?: "S25 FE 연결이 끊어졌습니다."
                    )
                )
            }
        } finally {
            finishRequest(request.requestId)
        }
    }

    override fun forceStop(requestId: String?) {
        val stoppedRequest = synchronized(activeRequestLock) {
            val currentRequestId = activeRequestId
            if (requestId != null && currentRequestId != requestId) {
                null
            } else {
                activeRequestId = null
                val socket = activeSocket
                activeSocket = null
                socket?.let { runCatching { it.close() } }
                currentRequestId ?: requestId
            }
        }
        RemoteAutomationStateHub.update {
            it.copy(automationState = AutomationRunState.Stopped)
        }
        val cancelRequestId = stoppedRequest ?: return
        val target = endpoint ?: return
        scope.launch(Dispatchers.IO) {
            requestOnce(
                target = target,
                request = RemoteProtocolMessage.CancelRequest(
                    senderId = store.installationId(),
                    requestId = cancelRequestId
                ),
                readResponse = false
            )
        }
    }

    override fun updateRepeatCount(requestId: String, repeatCount: Int) {
        if (!isCurrentRequest(requestId)) return
        val target = endpoint ?: return
        scope.launch(Dispatchers.IO) {
            requestOnce(
                target = target,
                request = RemoteProtocolMessage.UpdateRepeatCountRequest(
                    senderId = store.installationId(),
                    requestId = requestId,
                    repeatCount = repeatCount
                ),
                readResponse = false
            )
        }
    }

    override suspend fun cleanMemory(): RemoteActionResult = withContext(Dispatchers.IO) {
        val target = endpoint
        if (target == null || !status.value.isPaired) {
            return@withContext RemoteActionResult.Failure("연결할 수신 기기를 찾지 못했습니다.")
        }

        requestOnceWithRecovery(
            target = target,
            request = RemoteProtocolMessage.CleanMemoryRequest(
                senderId = store.installationId()
            ),
            timeoutMillis = 15_000
        ).fold(
            onSuccess = { responseLine ->
                val line = responseLine
                    ?: return@withContext RemoteActionResult.Failure("수신 기기 응답이 없습니다.")
                val message = RemoteAutomationProtocol.decode(line) as? RemoteProtocolMessage.CleanMemoryResult
                    ?: return@withContext RemoteActionResult.Failure("수신 기기 응답 형식이 올바르지 않습니다.")
                if (message.success) {
                    RemoteActionResult.Success
                } else {
                    RemoteActionResult.Failure(message.message.ifBlank { "수신 기기 메모리 정리에 실패했습니다." })
                }
            },
            onFailure = { error ->
                RemoteActionResult.Failure("수신 기기 통신 실패: ${error.message ?: "알 수 없는 오류"}")
            }
        )
    }

    override suspend fun switchGeminiAccount(
        email: String,
        alias: String
    ): RemoteActionResult = withContext(Dispatchers.IO) {
        val target = endpoint
        if (target == null || !status.value.isPaired) {
            return@withContext RemoteActionResult.Failure("연결할 수신 기기를 찾지 못했습니다.")
        }

        requestOnceWithRecovery(
            target = target,
            request = RemoteProtocolMessage.SwitchAccountRequest(
                senderId = store.installationId(),
                email = email,
                alias = alias
            ),
            timeoutMillis = SWITCH_ACCOUNT_SOCKET_TIMEOUT_MS
        ).fold(
            onSuccess = { responseLine ->
                val line = responseLine
                    ?: return@withContext RemoteActionResult.Failure("수신 기기 응답이 없습니다.")
                val message = RemoteAutomationProtocol.decode(line) as? RemoteProtocolMessage.SwitchAccountResult
                    ?: return@withContext RemoteActionResult.Failure("수신 기기 응답 형식이 올바르지 않습니다.")
                if (message.success) {
                    RemoteActionResult.Success
                } else {
                    RemoteActionResult.Failure(message.message.ifBlank { "수신 기기 계정 전환에 실패했습니다." })
                }
            },
            onFailure = { error ->
                RemoteActionResult.Failure("수신 기기 통신 실패: ${error.message ?: "알 수 없는 오류"}")
            }
        )
    }

    private fun abortActiveRequestForRefresh() {
        val socketToClose = synchronized(activeRequestLock) {
            activeRequestId = null
            val socket = activeSocket
            activeSocket = null
            socket
        }
        socketToClose?.let { runCatching { it.close() } }
    }

    private fun requestOnce(
        target: RemoteEndpoint,
        request: RemoteProtocolMessage,
        timeoutMillis: Int = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
        readResponse: Boolean = true
    ): Result<String?> = runCatching {
        openSocket(target, timeoutMillis = timeoutMillis).use { socket ->
            PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true).println(
                RemoteAutomationProtocol.encode(request)
            )
            if (readResponse) {
                BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8)).readLine()
            } else {
                null
            }
        }
    }

    /** 소켓 연결 단계에서 실패한 경우에만 엔드포인트를 1회 즉시 복구해 재시도합니다(이미 전송된 요청의 중복 실행 방지). */
    private suspend fun requestOnceWithRecovery(
        target: RemoteEndpoint,
        request: RemoteProtocolMessage,
        timeoutMillis: Int = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
        readResponse: Boolean = true
    ): Result<String?> = runCatching {
        openSocketWithRecovery(initialTarget = target, timeoutMillis = timeoutMillis).use { socket ->
            PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true).println(
                RemoteAutomationProtocol.encode(request)
            )
            if (readResponse) {
                BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8)).readLine()
            } else {
                null
            }
        }
    }

    private suspend fun openSocketWithRecovery(
        initialTarget: RemoteEndpoint,
        timeoutMillis: Int
    ): Socket {
        val firstAttempt = runCatching { openSocket(initialTarget, timeoutMillis = timeoutMillis) }
        if (firstAttempt.isSuccess) return firstAttempt.getOrThrow()
        val initialError = firstAttempt.exceptionOrNull()
        if (initialError !is IOException || !isWifiConnected()) {
            throw initialError ?: IOException("수신 기기에 연결하지 못했습니다.")
        }
        val recovered = recoverEndpointQuickly(initialTarget) ?: throw initialError
        return openSocket(recovered, timeoutMillis = timeoutMillis)
    }

    private suspend fun recoverEndpointQuickly(failedTarget: RemoteEndpoint): RemoteEndpoint? {
        if (probeEndpointOrDefaultPort(failedTarget.address, failedTarget.port, reconnect = true)) {
            return endpoint
        }
        val saved = store.lastEndpoint()?.toRemoteEndpointOrNull()
        if (saved != null &&
            (saved.address != failedTarget.address || saved.port != failedTarget.port) &&
            probeEndpointOrDefaultPort(saved.address, saved.port, reconnect = true)
        ) {
            return endpoint
        }
        discovery.restart()
        val resolved = withTimeoutOrNull(QUICK_RECOVER_DISCOVERY_WAIT_MS) {
            status.first { it.mode != AutomationMode.SENDER || (it.canSend && endpoint != null) }
        }
        return if (resolved?.canSend == true) endpoint else null
    }

    private inline fun <reified T : RemoteProtocolMessage> decodeOnce(
        target: RemoteEndpoint,
        request: RemoteProtocolMessage
    ): T? = requestOnce(target, request).getOrNull()?.let { RemoteAutomationProtocol.decode(it) as? T }

    private fun emitState(
        requestId: String,
        state: AutomationRunState
    ) {
        if (!isCurrentRequest(requestId)) return
        RemoteAutomationStateHub.update { current ->
            current.copy(automationState = state)
        }
    }

    private fun beginRequest(requestId: String) {
        val previousSocket = synchronized(activeRequestLock) {
            val socket = activeSocket
            activeRequestId = requestId
            activeSocket = null
            socket
        }
        previousSocket?.let { runCatching { it.close() } }
    }

    private fun attachSocket(requestId: String, socket: Socket): Boolean {
        return synchronized(activeRequestLock) {
            if (activeRequestId != requestId) {
                false
            } else {
                activeSocket = socket
                true
            }
        }
    }

    private fun isCurrentRequest(requestId: String): Boolean {
        return activeRequestId == requestId
    }

    private fun finishRequest(requestId: String) {
        synchronized(activeRequestLock) {
            if (activeRequestId == requestId) {
                activeRequestId = null
                activeSocket = null
            }
        }
    }

    private fun onServiceResolved(resolved: RemoteEndpoint) {
        if (resolved.receiverId == store.installationId()) return
        if (status.value.mode != AutomationMode.SENDER) return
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
        endpoint = resolved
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
                probeAndConnect(
                    host = resolved.address,
                    port = resolved.port,
                    reconnect = true
                )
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
                    connectionMessage = when {
                        isPaired -> "${resolved.name} 연결됨"
                        !resolved.isPaired -> "${resolved.name} 발견됨 · 재연결을 눌러주세요."
                        else -> "${resolved.name} 발견됨 · 재연결을 눌러주세요."
                    }
                )
            } else {
                it
            }
        }
    }

    private fun onServiceLost(serviceName: String) {
        if (status.value.mode != AutomationMode.SENDER) return
        val current = endpoint ?: return
        if (current.name != serviceName) return
        // Android NSD는 Wi-Fi 절전·멀티캐스트 드롭으로 onServiceLost를 빈번히 오탐하므로,
        // 즉시 연결을 끊지 않고 실제 TCP 핑으로 수신기 생존 여부를 먼저 검증합니다.
        serviceLostVerifyJob?.cancel()
        serviceLostVerifyJob = scope.launch(Dispatchers.IO) {
            if (status.value.mode != AutomationMode.SENDER) return@launch
            if (isWifiConnected() && probeEndpointOrDefaultPort(current.address, current.port, reconnect = false)) {
                return@launch
            }
            if (endpoint?.receiverId == current.receiverId) {
                markConnectionLost()
            }
        }
    }

    private fun markConnectionLost() {
        endpoint = null
        RemoteAutomationStateHub.update {
            if (it.mode == AutomationMode.SENDER) {
                it.copy(
                    discoveredDeviceName = "",
                    isPaired = false,
                    connectionMessage = if (isWifiConnected()) {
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

    private fun onDiscoveryError(message: String) {
        RemoteAutomationStateHub.update {
            if (it.mode == AutomationMode.SENDER) {
                it.copy(connectionMessage = message)
            } else {
                it
            }
        }
    }

    private fun startConnectionWatchdog() {
        connectionWatchdogJob?.cancel()
        connectionWatchdogJob = scope.launch(Dispatchers.IO) {
            var consecutiveHealthFailures = 0
            var reconnectAttempt = 0
            while (isActive) {
                val current = status.value
                if (current.mode != AutomationMode.SENDER) break
                if (store.isUserDisconnected() || !isWifiConnected() || isManualRetryInProgress) {
                    consecutiveHealthFailures = 0
                    reconnectAttempt = 0
                    delay(WATCHDOG_IDLE_POLL_MS)
                    continue
                }
                if (current.automationState is AutomationRunState.Running || activeRequestId != null) {
                    consecutiveHealthFailures = 0
                    reconnectAttempt = 0
                    delay(WATCHDOG_CONNECTED_INTERVAL_MS)
                    continue
                }

                if (current.canSend) {
                    reconnectAttempt = 0
                    delay(WATCHDOG_CONNECTED_INTERVAL_MS)
                    val latest = status.value
                    val target = endpoint
                    if (latest.mode != AutomationMode.SENDER || !latest.canSend || target == null) continue
                    if (latest.automationState is AutomationRunState.Running || activeRequestId != null || isManualRetryInProgress) continue

                    val alive = probeEndpointOrDefaultPort(target.address, target.port, reconnect = false)
                    if (alive) {
                        consecutiveHealthFailures = 0
                    } else {
                        delay(WATCHDOG_RECHECK_DELAY_MS)
                        val retryAlive = probeEndpointOrDefaultPort(target.address, target.port, reconnect = false)
                        if (retryAlive) {
                            consecutiveHealthFailures = 0
                        } else {
                            consecutiveHealthFailures += 1
                            if (consecutiveHealthFailures >= WATCHDOG_MAX_CONSECUTIVE_FAILURES) {
                                consecutiveHealthFailures = 0
                                markConnectionLost()
                                triggerFastRecoverAndRestart()
                            }
                        }
                    }
                } else {
                    consecutiveHealthFailures = 0
                    val backoffMs = when (reconnectAttempt) {
                        0 -> WATCHDOG_RECONNECT_INITIAL_MS
                        1 -> WATCHDOG_RECONNECT_SECOND_MS
                        else -> WATCHDOG_RECONNECT_MAX_MS
                    }
                    delay(backoffMs)
                    val latest = status.value
                    if (latest.mode != AutomationMode.SENDER || latest.canSend || store.isUserDisconnected() || !isWifiConnected() || isManualRetryInProgress) {
                        continue
                    }
                    reconnectAttempt += 1
                    val candidate = endpoint ?: store.lastEndpoint()?.toRemoteEndpointOrNull()
                    val probed = candidate != null &&
                        probeEndpointOrDefaultPort(candidate.address, candidate.port, reconnect = true)
                    if (!probed && reconnectAttempt % WATCHDOG_DISCOVERY_RESTART_EVERY == 1) {
                        discovery.restart()
                    }
                }
            }
        }
    }

    private fun stopConnectionWatchdog() {
        connectionWatchdogJob?.cancel()
        connectionWatchdogJob = null
    }

    private suspend fun triggerFastRecoverAndRestart() {
        if (!isWifiConnected() || store.isUserDisconnected()) return
        val candidate = endpoint ?: store.lastEndpoint()?.toRemoteEndpointOrNull()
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
            launch {
                discovery.restart()
            }
        }
    }

    private fun probeEndpointOrDefaultPort(
        host: InetAddress,
        port: Int,
        reconnect: Boolean
    ): Boolean {
        if (probeAndConnect(host = host, port = port, reconnect = reconnect)) {
            return true
        }
        if (port != SharedDefaults.DEFAULT_RECEIVER_PORT) {
            return probeAndConnect(
                host = host,
                port = SharedDefaults.DEFAULT_RECEIVER_PORT,
                reconnect = reconnect
            )
        }
        return false
    }

    private fun probeAndConnect(
        host: InetAddress,
        port: Int,
        reconnect: Boolean
    ): Boolean {
        val resultLine = runCatching {
            openSocket(
                host = host,
                port = port,
                connectTimeoutMillis = RemoteAutomationProtocol.FAST_PROBE_TIMEOUT_MS,
                readTimeoutMillis = RemoteAutomationProtocol.FAST_PROBE_TIMEOUT_MS
            ).use { socket ->
                PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true).println(
                    RemoteAutomationProtocol.encode(
                        RemoteProtocolMessage.PingRequest(
                            senderId = store.installationId(),
                            reconnect = reconnect
                        )
                    )
                )
                BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8)).readLine()
            }
        }.getOrNull() ?: return false

        val pingResult = RemoteAutomationProtocol.decode(resultLine) as? RemoteProtocolMessage.PingResult
            ?: return false
        if (!pingResult.ready || pingResult.receiverId.isBlank() || pingResult.receiverId == store.installationId()) {
            return false
        }

        val resolvedName = pingResult.deviceName.ifBlank { "S25 FE" }
        val resolved = RemoteEndpoint(
            receiverId = pingResult.receiverId,
            name = resolvedName,
            address = host,
            port = port,
            isPaired = true
        )
        endpoint = resolved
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
        return true
    }

    private fun isWifiConnected(): Boolean {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = connectivity.activeNetwork ?: return false
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun registerWifiCallback() {
        if (wifiNetworkCallback != null) return
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        lastWifiIpv4 = extractCurrentWifiIpv4(connectivity)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val ipv4 = extractIpv4FromLinkProperties(connectivity.getLinkProperties(network))
                handleWifiNetworkChanged(ipv4)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val ipv4 = extractIpv4FromLinkProperties(linkProperties)
                handleWifiNetworkChanged(ipv4)
            }

            override fun onLost(network: Network) {
                if (!isWifiConnected()) {
                    wasWifiLost = true
                    lastWifiIpv4 = null
                    endpoint = null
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
            }
        }
        wifiNetworkCallback = callback
        runCatching {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            connectivity.registerNetworkCallback(request, callback)
        }.onFailure {
            wifiNetworkCallback = null
        }
    }

    private fun unregisterWifiCallback() {
        val callback = wifiNetworkCallback ?: return
        wifiNetworkCallback = null
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { connectivity.unregisterNetworkCallback(callback) }
    }

    private fun handleWifiNetworkChanged(ipv4: String?) {
        val changed = wasWifiLost || (ipv4 != null && ipv4 != lastWifiIpv4)
        if (ipv4 != null) {
            lastWifiIpv4 = ipv4
        }
        if (!changed) return
        wasWifiLost = false
        val current = status.value
        if (current.mode != AutomationMode.SENDER || store.isUserDisconnected()) return
        if (current.automationState is AutomationRunState.Running) return
        autoRecoverJob?.cancel()
        autoRecoverJob = scope.launch(Dispatchers.IO) {
            delay(WIFI_RECOVER_DEBOUNCE_MS)
            if (!isManualRetryInProgress &&
                status.value.mode == AutomationMode.SENDER &&
                !store.isUserDisconnected() &&
                isWifiConnected()
            ) {
                lastAutoRecoverElapsedMs = SystemClock.elapsedRealtime()
                triggerFastRecoverAndRestart()
            }
        }
    }

    private fun extractCurrentWifiIpv4(connectivity: ConnectivityManager): String? {
        val network = connectivity.activeNetwork ?: return null
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return null
        if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
        return extractIpv4FromLinkProperties(connectivity.getLinkProperties(network))
    }

    private fun extractIpv4FromLinkProperties(linkProperties: LinkProperties?): String? {
        return linkProperties?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address }
            ?.address
            ?.hostAddress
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

    private fun openSocket(
        target: RemoteEndpoint,
        timeoutMillis: Int = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS
    ): Socket = openSocket(
        host = target.address,
        port = target.port,
        connectTimeoutMillis = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
        readTimeoutMillis = timeoutMillis
    )

    private fun openSocket(
        host: InetAddress,
        port: Int,
        connectTimeoutMillis: Int,
        readTimeoutMillis: Int
    ): Socket {
        return Socket().apply {
            keepAlive = true
            connect(
                InetSocketAddress(host, port),
                connectTimeoutMillis
            )
            soTimeout = readTimeoutMillis
        }
    }

    override fun close() {
        unregisterWifiCallback()
        stopConnectionWatchdog()
        autoRecoverJob?.cancel()
        autoRecoverJob = null
        serviceLostVerifyJob?.cancel()
        serviceLostVerifyJob = null
        discovery.close()
        endpoint = null
        scope.cancel()
        synchronized(activeRequestLock) {
            val socket = activeSocket
            activeSocket = null
            socket?.let { runCatching { it.close() } }
            activeRequestId = null
        }
    }

    companion object {
        private const val SENDER_RETRY_TIMEOUT_MS = 3_500L
        private const val RECEIVER_RETRY_TIMEOUT_MS = 3_000L
        private const val WIFI_RECOVER_DEBOUNCE_MS = 400L
        private const val FOREGROUND_RECOVER_COOLDOWN_MS = 3_000L
        private const val SWITCH_ACCOUNT_SOCKET_TIMEOUT_MS = 35_000
        private const val QUICK_RECOVER_DISCOVERY_WAIT_MS = 2_000L
        private const val WATCHDOG_CONNECTED_INTERVAL_MS = 12_000L
        private const val WATCHDOG_RECHECK_DELAY_MS = 1_000L
        private const val WATCHDOG_IDLE_POLL_MS = 3_000L
        private const val WATCHDOG_RECONNECT_INITIAL_MS = 3_000L
        private const val WATCHDOG_RECONNECT_SECOND_MS = 5_000L
        private const val WATCHDOG_RECONNECT_MAX_MS = 10_000L
        private const val WATCHDOG_MAX_CONSECUTIVE_FAILURES = 2
        private const val WATCHDOG_DISCOVERY_RESTART_EVERY = 2
    }
}

internal data class RemoteEndpoint(
    val receiverId: String,
    val name: String,
    val address: InetAddress,
    val port: Int,
    val isPaired: Boolean = true
)
