// 역할: 원격 자동화 동작 모드(일반·송신·수신) 전환, 일반 모드 양방향 피어 계정 전환 탐색·명령 전달, Wi-Fi 바인딩·ActionAck 기반 연결 매니저(RemoteSenderConnectionManager) 조율을 담당합니다.
package com.example.gemgemgen.remote.android

import android.content.Context
import androidx.core.content.ContextCompat
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.automation.domain.isTerminal
import com.example.gemgemgen.remote.domain.RemoteAutomationRequest
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import com.example.gemgemgen.remote.usecase.RemoteAutomationGateway
import java.net.InetAddress
import java.net.Socket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class AndroidRemoteAutomationGateway(context: Context) : RemoteAutomationGateway {
    private val appContext = context.applicationContext
    private val store = RemoteAutomationStore.getInstance(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val activeRequestLock = Any()
    @Volatile private var activeRequestId: String? = null
    @Volatile private var activeSocket: Socket? = null
    @Volatile private var isReceiverRetryInProgress: Boolean = false

    private val connectionManager = RemoteSenderConnectionManager(
        context = appContext,
        scope = scope,
        store = store,
        onAbortActiveRequest = ::abortActiveRequestForRefresh
    )
    private val normalPeerManager = NormalPeerConnectionManager(
        context = appContext,
        scope = scope,
        store = store
    )

    override val status = RemoteAutomationStateHub.status

    init {
        var hasAppliedInitialMode = false
        scope.launch {
            store.modeFlow.collect { savedMode ->
                if (!hasAppliedInitialMode || RemoteAutomationStateHub.status.value.mode != savedMode) {
                    hasAppliedInitialMode = true
                    applyMode(savedMode)
                }
            }
        }
    }

    override fun selectMode(mode: AutomationMode) {
        store.saveMode(mode)
        applyMode(mode)
    }

    private fun applyMode(mode: AutomationMode) {
        val wifiReady = connectionManager.isWifiConnected()
        RemoteAutomationStateHub.update {
            it.copy(
                mode = mode,
                isReceiverRunning = false,
                discoveredDeviceName = "",
                isPaired = false,
                isNormalPeerConnected = false,
                normalPeerDeviceName = "",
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
                connectionManager.stop()
                appContext.stopService(RemoteAutomationReceiverService.intent(appContext))
                normalPeerManager.start()
                startNormalPeerServiceSafely()
            }
            AutomationMode.SENDER -> {
                normalPeerManager.stop()
                appContext.stopService(NormalPeerAccountService.intent(appContext))
                appContext.stopService(RemoteAutomationReceiverService.intent(appContext))
                connectionManager.start()
            }
            AutomationMode.RECEIVER -> {
                normalPeerManager.stop()
                appContext.stopService(NormalPeerAccountService.intent(appContext))
                connectionManager.stop()
                ContextCompat.startForegroundService(
                    appContext,
                    RemoteAutomationReceiverService.intent(appContext)
                )
            }
        }
    }

    private fun startNormalPeerServiceSafely() {
        runCatching {
            ContextCompat.startForegroundService(
                appContext,
                NormalPeerAccountService.intent(appContext)
            )
        }
    }

    override fun onForegroundResumed() {
        connectionManager.onForegroundResumed()
        if (status.value.mode == AutomationMode.NORMAL) {
            if (!NormalPeerAccountService.isRunning) {
                startNormalPeerServiceSafely()
            }
            normalPeerManager.onForegroundResumed()
        }
    }

    override fun refreshNormalPeerDiscovery() {
        normalPeerManager.refreshIfDisconnected()
    }

    override suspend fun switchNormalPeerGeminiAccount(
        email: String,
        alias: String
    ): RemoteActionResult = normalPeerManager.switchPeerGeminiAccount(email = email, alias = alias)

    override suspend fun disconnect(): RemoteActionResult = withContext(Dispatchers.IO) {
        val currentStatus = status.value
        when (currentStatus.mode) {
            AutomationMode.SENDER -> {
                val target = connectionManager.currentEndpoint
                if (target == null || !currentStatus.isPaired) {
                    return@withContext RemoteActionResult.Failure("연결된 기기가 없습니다.")
                }
                val result = connectionManager.decodeOnceWithRecovery<RemoteProtocolMessage.DisconnectResult>(
                    target = target,
                    request = RemoteProtocolMessage.DisconnectRequest(senderId = store.installationId())
                )
                if (result?.success == true) {
                    store.saveUserDisconnected(true)
                    connectionManager.onUserDisconnected()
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
            AutomationMode.NORMAL -> RemoteActionResult.Failure("연결된 기기가 없습니다.")
        }
    }

    override suspend fun retryConnection(): RemoteActionResult = withContext(Dispatchers.IO) {
        when (status.value.mode) {
            AutomationMode.SENDER -> {
                if (!connectionManager.isWifiConnected()) {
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
                if (connectionManager.retryConnection()) {
                    RemoteActionResult.Success
                } else {
                    RemoteActionResult.Failure(
                        "같은 Wi-Fi에서 S25 FE를 찾지 못했습니다. 수신 모드를 확인해주세요."
                    )
                }
            }
            AutomationMode.RECEIVER -> {
                if (!connectionManager.isWifiConnected()) {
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
                if (isReceiverRetryInProgress) {
                    return@withContext RemoteActionResult.Failure("수신 대기 새로고침이 이미 진행 중입니다.")
                }
                isReceiverRetryInProgress = true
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
                        RemoteActionResult.Failure("수신 대기 새로고침에 실패했습니다. Wi-Fi를 확인해주세요.")
                    }
                } finally {
                    isReceiverRetryInProgress = false
                }
            }
            AutomationMode.NORMAL -> RemoteActionResult.Failure("원격 모드가 아닙니다.")
        }
    }

    override suspend fun send(request: RemoteAutomationRequest) = withContext(Dispatchers.IO) {
        val target = connectionManager.resolveOrRecoverEndpoint()
        if (target == null || !status.value.isPaired) {
            val failure = AutomationRunState.Failure("연결된 수신 기기를 찾지 못했습니다.")
            RemoteAutomationStateHub.update { it.copy(automationState = failure) }
            return@withContext
        }

        beginRequest(request.requestId)
        var requestDispatched = false
        try {
            val socket = connectionManager.openSocketWithRecovery(
                initialTarget = target,
                timeoutMillis = RemoteAutomationProtocol.STREAM_SOCKET_TIMEOUT_MS
            )
            if (!attachSocket(request.requestId, socket)) {
                socket.close()
                return@withContext
            }
            socket.use {
                RemoteSocketTransport.sendMessage(
                    it,
                    RemoteProtocolMessage.RunRequest(
                        senderId = store.installationId(),
                        request = request,
                        // 태블릿 화면 절전·일시적 Wi-Fi 흔들림에도 S25 FE가 자동화를 끝까지 완료하고,
                        // 상시 관찰 스트림이 재연결 시 진행 상태를 이어받도록 분리 실행을 활성화합니다.
                        detachOnDisconnect = true
                    )
                )
                requestDispatched = true
                connectionManager.trackActiveRequest(request.requestId)

                val reader = RemoteSocketTransport.newReader(it)
                while (true) {
                    val line = reader.readLine() ?: break
                    val update = RemoteAutomationProtocol.decode(line)
                        as? RemoteProtocolMessage.StateUpdate
                        ?: continue
                    if (update.requestId != request.requestId) continue
                    emitState(request.requestId, update.state)
                    if (update.state.isTerminal()) {
                        break
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // 요청 자체를 수신 기기에 전달하지 못한 경우에만 실패를 표시합니다.
            // 이미 전달된 뒤 스트림이 끊겼다면 S25 FE에서 계속 실행 중이며 상시 관찰 스트림이 상태를 이어받습니다.
            if (!requestDispatched && isCurrentRequest(request.requestId)) {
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
            if (requestId != null && currentRequestId != null && currentRequestId != requestId) {
                null
            } else {
                activeRequestId = null
                val socket = activeSocket
                activeSocket = null
                socket?.let { runCatching { it.close() } }
                currentRequestId ?: requestId ?: connectionManager.observedRequestId
            }
        }
        RemoteAutomationStateHub.update {
            it.copy(automationState = AutomationRunState.Stopped)
        }
        val cancelRequestId = stoppedRequest ?: return
        val target = connectionManager.currentEndpoint ?: return
        scope.launch(Dispatchers.IO) {
            connectionManager.requestOnceWithRecovery(
                target = target,
                request = RemoteProtocolMessage.CancelRequest(
                    senderId = store.installationId(),
                    requestId = cancelRequestId
                ),
                readResponse = true
            )
        }
    }

    override fun updateRepeatCount(requestId: String, repeatCount: Int) {
        val targetRequestId = when {
            isCurrentRequest(requestId) -> requestId
            connectionManager.observedRequestId == requestId -> requestId
            connectionManager.observedRequestId != null -> connectionManager.observedRequestId
            else -> return
        } ?: return
        val target = connectionManager.currentEndpoint ?: return
        scope.launch(Dispatchers.IO) {
            connectionManager.requestOnceWithRecovery(
                target = target,
                request = RemoteProtocolMessage.UpdateRepeatCountRequest(
                    senderId = store.installationId(),
                    requestId = targetRequestId,
                    repeatCount = repeatCount
                ),
                readResponse = true
            )
        }
    }

    override suspend fun cleanMemory(): RemoteActionResult = withContext(Dispatchers.IO) {
        val target = connectionManager.resolveOrRecoverEndpoint()
        if (target == null || !status.value.isPaired) {
            return@withContext RemoteActionResult.Failure("연결할 수신 기기를 찾지 못했습니다.")
        }
        connectionManager.requestOnceWithRecovery(
            target = target,
            request = RemoteProtocolMessage.CleanMemoryRequest(senderId = store.installationId()),
            timeoutMillis = CLEAN_MEMORY_SOCKET_TIMEOUT_MS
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
        val target = connectionManager.resolveOrRecoverEndpoint()
        if (target == null || !status.value.isPaired) {
            return@withContext RemoteActionResult.Failure("연결할 수신 기기를 찾지 못했습니다.")
        }
        connectionManager.requestOnceWithRecovery(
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

    override fun close() {
        normalPeerManager.close()
        connectionManager.close()
        scope.cancel()
        synchronized(activeRequestLock) {
            val socket = activeSocket
            activeSocket = null
            socket?.let { runCatching { it.close() } }
            activeRequestId = null
        }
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

    private fun emitState(requestId: String, state: AutomationRunState) {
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

    private fun isCurrentRequest(requestId: String): Boolean = activeRequestId == requestId

    private fun finishRequest(requestId: String) {
        synchronized(activeRequestLock) {
            if (activeRequestId == requestId) {
                activeRequestId = null
                activeSocket = null
            }
        }
    }

    companion object {
        private const val RECEIVER_RETRY_TIMEOUT_MS = 3_000L
        private const val CLEAN_MEMORY_SOCKET_TIMEOUT_MS = 15_000
        private const val SWITCH_ACCOUNT_SOCKET_TIMEOUT_MS = 45_000
    }
}

internal data class RemoteEndpoint(
    val receiverId: String,
    val name: String,
    val address: InetAddress,
    val port: Int,
    val isPaired: Boolean = true
)
