// 역할: 수신 기기의 TCP 서버 소켓 수락 루프, 자가 재시작, 엄격한 쓰기·제어 ACK 응답, 자동화 실행 세션 선점·활성 콜백·상태 전파 및 PC·모바일 양방향 관찰자(ObserveRequest) 구독을 전담합니다.
package com.example.gemgemgen.remote.android

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.domain.RepeatCountParser
import com.example.gemgemgen.automation.domain.isTerminal
import com.example.gemgemgen.automation.usecase.MemoryCleanupResult
import com.example.gemgemgen.automation.usecase.SwitchGeminiAccountResult
import com.example.gemgemgen.core.SharedDefaults
import com.example.gemgemgen.remote.domain.RemoteExecutionConditions
import com.example.gemgemgen.remote.domain.RemoteStateReason
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import com.example.gemgemgen.remote.usecase.ExecuteRemoteAutomationUseCase
import java.io.BufferedReader
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class RemoteReceiverServer(
    private val scope: CoroutineScope,
    private val executeRemoteAutomation: ExecuteRemoteAutomationUseCase,
    private val receiverIdProvider: () -> String,
    private val registeredServiceNameProvider: () -> String,
    private val compactDeviceNameProvider: () -> String,
    private val isReceiverModeActive: () -> Boolean,
    private val executionConditionsProvider: (AutomationTargetApp) -> RemoteExecutionConditions,
    private val onServerListening: (port: Int) -> Unit,
    private val onSenderConnected: () -> Unit,
    private val onSenderDisconnected: () -> Unit,
    private val onCleanMemory: suspend () -> MemoryCleanupResult,
    private val onSwitchAccount: suspend (email: String, alias: String) -> SwitchGeminiAccountResult,
    private val stateMessageFormatter: (AutomationRunState) -> String,
    private val elapsedTimeProvider: () -> Long = { System.nanoTime() / 1_000_000L },
    private val onActiveSessionChanged: (Boolean) -> Unit = {},
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) {
    private val serverLock = Any()
    @Volatile private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private val sessionMutex = Mutex()
    private val sessionLock = Any()
    private val observers = CopyOnWriteArrayList<ObserverClient>()
    @Volatile private var activeSession: ActiveSession? = null
    @Volatile private var lastCompletedUpdate: CompletedSessionSnapshot? = null

    fun activePort(): Int? = synchronized(serverLock) {
        serverSocket?.takeIf { !it.isClosed }?.localPort
    }

    fun start() {
        synchronized(serverLock) {
            if (serverJob?.isActive == true) return
            serverJob = scope.launch(Dispatchers.IO) {
                try {
                    val server = openReceiverServerSocket().also {
                        it.reuseAddress = true
                        synchronized(serverLock) {
                            serverSocket = it
                        }
                    }
                    withContext(mainDispatcher) {
                        onServerListening(server.localPort)
                    }
                    while (!server.isClosed) {
                        val socket = server.accept()
                        scope.launch(Dispatchers.IO) {
                            runCatching { handleClient(socket) }
                        }
                    }
                } catch (_: CancellationException) {
                    return@launch
                } catch (error: Exception) {
                    val closedServer = synchronized(serverLock) {
                        val current = serverSocket
                        serverSocket = null
                        serverJob = null
                        current
                    }
                    if (closedServer?.isClosed == true) return@launch
                    runCatching { closedServer?.close() }
                    RemoteAutomationStateHub.update {
                        it.copy(
                            isPaired = false,
                            message = "수신 연결이 흔들려 다시 시작하는 중입니다: ${error.message ?: "네트워크 오류"}"
                        )
                    }
                    delay(SERVER_RESTART_DELAY_MS)
                    if (isReceiverModeActive()) {
                        start()
                    }
                }
            }
        }
    }

    suspend fun terminateActiveSession() {
        sessionMutex.withLock {
            terminateActiveSessionLocked()
        }
    }

    fun stop() {
        val runningSession = activeSession
        val hadActiveSession = runningSession != null
        if (runningSession != null) {
            emitSessionState(runningSession, AutomationRunState.Stopped, RemoteStateReason.CANCELED)
            runningSession.executionJob?.cancel()
            runningSession.runStream.close()
        }
        if (hadActiveSession) {
            onActiveSessionChanged(false)
        }
        observers.forEach { it.channel.close() }
        observers.clear()
        executeRemoteAutomation.cancel()
        val socketToClose = synchronized(serverLock) {
            val current = serverSocket
            serverSocket = null
            serverJob?.cancel()
            serverJob = null
            current
        }
        if (socketToClose != null) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                runCatching { socketToClose.close() }
            }
        }
    }

    private suspend fun handleClient(socket: Socket) {
        runCatching {
            socket.use {
                socket.soTimeout = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS
                if (!RemoteSocketTransport.isLocalAddress(socket)) return
                val reader = RemoteSocketTransport.newReader(socket)
                val line = reader.readLine() ?: return
                when (val message = RemoteAutomationProtocol.decode(line)) {
                    is RemoteProtocolMessage.PingRequest -> handlePing(message, socket)
                    is RemoteProtocolMessage.DisconnectRequest -> handleDisconnect(socket)
                    is RemoteProtocolMessage.RunRequest -> handleRun(message, reader, socket)
                    is RemoteProtocolMessage.ObserveRequest -> handleObserve(reader, socket)
                    is RemoteProtocolMessage.CancelRequest -> handleCancel(message, socket)
                    is RemoteProtocolMessage.UpdateRepeatCountRequest -> handleUpdateRepeatCount(message, socket)
                    is RemoteProtocolMessage.CleanMemoryRequest -> handleCleanMemory(socket)
                    is RemoteProtocolMessage.SwitchAccountRequest -> handleSwitchAccount(message, socket)
                    else -> Unit
                }
            }
        }.onFailure { error ->
            if (error is CancellationException) throw error
        }
    }

    private fun handlePing(message: RemoteProtocolMessage.PingRequest, socket: Socket) {
        if (message.reconnect) {
            onSenderConnected()
        }
        runCatching { RemoteSocketTransport.writeLineStrict(socket, buildPingResult()) }
    }

    private fun handleDisconnect(socket: Socket) {
        onSenderDisconnected()
        runCatching {
            RemoteSocketTransport.writeLineStrict(
                socket,
                RemoteProtocolMessage.DisconnectResult(success = true)
            )
        }
    }

    private suspend fun handleRun(
        message: RemoteProtocolMessage.RunRequest,
        reader: BufferedReader,
        socket: Socket
    ) {
        onSenderConnected()
        val request = message.request
        socket.soTimeout = 0
        val session = ActiveSession(
            requestId = request.requestId,
            targetApp = request.targetApp,
            flowImageCount = request.flowImageCount,
            detachOnDisconnect = message.detachOnDisconnect,
            repeatCount = RepeatCountParser.parse(request.repeatCountText)
        )
        sessionMutex.withLock {
            terminateActiveSessionLocked(RemoteStateReason.PREEMPTED)
            RemoteAutomationStateHub.update {
                it.copy(
                    isPaired = true,
                    automationState = AutomationRunState.Running("새 요청을 수락하는 중"),
                    message = "새 요청을 수락하는 중"
                )
            }

            val job = scope.launch(
                context = mainDispatcher,
                start = CoroutineStart.LAZY
            ) {
                try {
                    val conditions = withContext(Dispatchers.IO) {
                        executionConditionsProvider(request.targetApp)
                    }
                    executeRemoteAutomation.execute(
                        request = request,
                        conditions = conditions,
                        receiverName = compactDeviceNameProvider(),
                        onStateChange = { emitSessionState(session, it) }
                    )
                } catch (_: CancellationException) {
                    emitSessionState(session, AutomationRunState.Stopped)
                } catch (error: Exception) {
                    emitSessionState(
                        session,
                        AutomationRunState.Failure(
                            error.message ?: "${compactDeviceNameProvider()}에서 자동화를 시작하지 못했습니다."
                        )
                    )
                }
            }
            session.executionJob = job
            synchronized(sessionLock) {
                lastCompletedUpdate = null
                activeSession = session
            }
            onActiveSessionChanged(true)
            job.start()
        }

        val disconnectJob = scope.launch(Dispatchers.IO) {
            try {
                while (reader.readLine() != null) {
                    // 송신 측 종료 감지 대기
                }
            } catch (_: Exception) {
            } finally {
                session.runStream.close()
            }
        }
        try {
            while (true) {
                val result = withTimeoutOrNull(OBSERVER_HEARTBEAT_MS) {
                    session.runStream.receiveCatching()
                }
                if (result == null) {
                    if (!writeHeartbeat(socket)) {
                        if (!session.detachOnDisconnect) {
                            RemoteAutomationStateHub.update {
                                it.copy(message = "송신 기기와의 연결이 끊겨 자동화를 중단했습니다.")
                            }
                        }
                        break
                    }
                    continue
                }
                if (result.isClosed) break
                val update = result.getOrNull() ?: break
                if (!writeUpdate(socket, update)) {
                    if (!session.detachOnDisconnect) {
                        RemoteAutomationStateHub.update {
                            it.copy(message = "송신 기기와의 연결이 끊겨 자동화를 중단했습니다.")
                        }
                    }
                    break
                }
                if (update.state.isTerminal()) break
            }
        } finally {
            disconnectJob.cancel()
            withContext(NonCancellable) {
                if (!session.detachOnDisconnect) {
                    sessionMutex.withLock {
                        if (activeSession === session) {
                            terminateActiveSessionLocked()
                        }
                    }
                }
                session.runStream.close()
            }
        }
    }

    /** PC·모바일 송신기용 상시 관찰 구독: 초기 스냅샷, 상태 변화, 양방향 Ping/Pong 및 6초 하트비트를 전달합니다. */
    private suspend fun handleObserve(reader: BufferedReader, socket: Socket) {
        onSenderConnected()
        socket.soTimeout = 0
        val channel = Channel<RemoteProtocolMessage>(Channel.UNLIMITED)
        val observer = ObserverClient(channel)
        observers.add(observer)
        val disconnectJob = scope.launch(Dispatchers.IO) {
            try {
                while (true) {
                    val line = reader.readLine() ?: break
                    val decoded = RemoteAutomationProtocol.decode(line) ?: continue
                    if (decoded is RemoteProtocolMessage.PingRequest) {
                        if (decoded.reconnect) {
                            onSenderConnected()
                        }
                        channel.trySend(buildPingResult())
                    }
                }
            } catch (_: Exception) {
            } finally {
                channel.close()
            }
        }
        try {
            channel.trySend(buildInitialObserveUpdate())
            while (true) {
                val next = withTimeoutOrNull(OBSERVER_HEARTBEAT_MS) { channel.receiveCatching() }
                val outgoing = when {
                    next == null -> buildPingResult()
                    next.isClosed -> break
                    else -> next.getOrNull() ?: break
                }
                try {
                    RemoteSocketTransport.writeLineStrict(socket, outgoing)
                } catch (_: IOException) {
                    break
                }
            }
        } finally {
            disconnectJob.cancel()
            observers.remove(observer)
            channel.close()
        }
    }

    private suspend fun handleCancel(message: RemoteProtocolMessage.CancelRequest, socket: Socket) {
        onSenderConnected()
        sessionMutex.withLock {
            val session = activeSession
            if (session != null &&
                message.requestId.isNotBlank() &&
                message.requestId != session.requestId
            ) {
                sendActionAck(socket, ok = true)
                return
            }
            terminateActiveSessionLocked(RemoteStateReason.CANCELED)
            RemoteAutomationStateHub.update {
                it.copy(
                    automationState = AutomationRunState.Stopped,
                    message = "송신 기기 요청으로 자동화를 중지했습니다."
                )
            }
        }
        sendActionAck(socket, ok = true)
    }

    private suspend fun handleUpdateRepeatCount(
        message: RemoteProtocolMessage.UpdateRepeatCountRequest,
        socket: Socket
    ) {
        onSenderConnected()
        val session = activeSession
        if (session == null || (message.requestId.isNotBlank() && session.requestId != message.requestId)) {
            sendActionAck(socket, ok = true)
            return
        }
        val applied = withContext(mainDispatcher) {
            executeRemoteAutomation.updateRepeatCount(message.repeatCount)
        }
        if (applied != null) {
            val base = session.latestState as? AutomationRunState.Running
                ?: AutomationRunState.Running("실행 중")
            emitSessionState(session, base.copy(totalCount = applied))
        }
        sendActionAck(socket, ok = true)
    }

    private suspend fun handleCleanMemory(socket: Socket) {
        onSenderConnected()
        sessionMutex.withLock {
            terminateActiveSessionLocked()
        }
        val response = when (val result = onCleanMemory()) {
            MemoryCleanupResult.Success -> {
                RemoteAutomationStateHub.update {
                    it.copy(message = "원격 요청으로 메모리를 정리했습니다.")
                }
                RemoteProtocolMessage.CleanMemoryResult(
                    success = true,
                    message = "수신 기기 메모리를 정리했습니다."
                )
            }
            MemoryCleanupResult.AccessibilityUnavailable -> RemoteProtocolMessage.CleanMemoryResult(
                success = false,
                message = "수신 기기의 접근성 서비스가 꺼져 있습니다."
            )
            MemoryCleanupResult.InProgress -> RemoteProtocolMessage.CleanMemoryResult(
                success = false,
                message = "수신 기기에서 메모리 정리가 이미 진행 중입니다."
            )
            is MemoryCleanupResult.Failure -> RemoteProtocolMessage.CleanMemoryResult(
                success = false,
                message = "수신 기기 메모리 정리 실패: ${result.message}"
            )
        }
        runCatching { RemoteSocketTransport.writeLineStrict(socket, response) }
    }

    private suspend fun handleSwitchAccount(
        message: RemoteProtocolMessage.SwitchAccountRequest,
        socket: Socket
    ) {
        onSenderConnected()
        sessionMutex.withLock {
            terminateActiveSessionLocked()
        }
        val displayLabel = message.alias.trim().ifBlank { message.email.trim().ifBlank { "선택한 계정" } }
        val response = when (val result = onSwitchAccount(message.email, message.alias)) {
            SwitchGeminiAccountResult.Success -> {
                RemoteAutomationStateHub.update {
                    it.copy(message = "원격 요청으로 Gemini 계정을 '$displayLabel'(으)로 전환했습니다.")
                }
                RemoteProtocolMessage.SwitchAccountResult(
                    success = true,
                    message = "수신 기기 Gemini 계정을 '$displayLabel'(으)로 전환했습니다."
                )
            }
            SwitchGeminiAccountResult.AccessibilityUnavailable -> RemoteProtocolMessage.SwitchAccountResult(
                success = false,
                message = "수신 기기의 접근성 서비스가 꺼져 있습니다."
            )
            SwitchGeminiAccountResult.InProgress -> RemoteProtocolMessage.SwitchAccountResult(
                success = false,
                message = "수신 기기에서 계정 전환이 이미 진행 중입니다."
            )
            is SwitchGeminiAccountResult.Failure -> RemoteProtocolMessage.SwitchAccountResult(
                success = false,
                message = result.message
            )
        }
        runCatching { RemoteSocketTransport.writeLineStrict(socket, response) }
    }

    private fun buildPingResult(): RemoteProtocolMessage.PingResult {
        val session = activeSession
        return RemoteProtocolMessage.PingResult(
            receiverId = receiverIdProvider(),
            deviceName = registeredServiceNameProvider(),
            ready = true,
            activeRequestId = session?.requestId,
            activeState = session?.latestState ?: AutomationRunState.Idle,
            activeTargetApp = session?.targetApp,
            activeRepeatCount = session?.repeatCount,
            activeFlowImageCount = session?.flowImageCount
        )
    }

    private fun emitSessionState(
        session: ActiveSession,
        state: AutomationRunState,
        reason: String = ""
    ) {
        if (state.isTerminal()) {
            if (session.terminalEmitted.getAndSet(true)) return
        } else if (session.terminalEmitted.get()) {
            return
        }
        session.latestState = state
        (state as? AutomationRunState.Running)?.totalCount?.let { session.repeatCount = it }
        if (activeSession === session) {
            RemoteAutomationStateHub.update {
                it.copy(automationState = state, message = stateMessageFormatter(state))
            }
        }
        val update = RemoteProtocolMessage.StateUpdate(
            requestId = session.requestId,
            state = state,
            reason = reason,
            targetApp = session.targetApp,
            repeatCount = session.repeatCount,
            flowImageCount = session.flowImageCount
        )
        session.runStream.trySend(update)
        observers.forEach { it.channel.trySend(update) }
        if (state.isTerminal()) {
            val becameIdle = synchronized(sessionLock) {
                lastCompletedUpdate = CompletedSessionSnapshot(
                    update = update,
                    completedAtMs = elapsedTimeProvider()
                )
                if (activeSession === session) {
                    activeSession = null
                    true
                } else {
                    false
                }
            }
            if (becameIdle) {
                onActiveSessionChanged(false)
            }
            session.runStream.close()
        }
    }

    private suspend fun terminateActiveSessionLocked(reason: String = "") {
        val session = activeSession
        if (session != null) {
            emitSessionState(session, AutomationRunState.Stopped, reason)
        }
        session?.executionJob?.cancelAndJoin()
        withContext(mainDispatcher) {
            executeRemoteAutomation.cancelAndAwait()
        }
    }

    internal fun buildInitialObserveUpdate(): RemoteProtocolMessage.StateUpdate {
        val session = activeSession
        if (session != null) {
            return RemoteProtocolMessage.StateUpdate(
                requestId = session.requestId,
                state = session.latestState,
                targetApp = session.targetApp,
                repeatCount = session.repeatCount,
                flowImageCount = session.flowImageCount
            )
        }
        val completed = synchronized(sessionLock) { lastCompletedUpdate }
        if (completed != null && elapsedTimeProvider() - completed.completedAtMs <= LAST_COMPLETED_TTL_MS) {
            return completed.update
        }
        return RemoteProtocolMessage.StateUpdate(requestId = "", state = AutomationRunState.Idle)
    }

    internal fun recordCompletedSnapshotForTesting(update: RemoteProtocolMessage.StateUpdate) {
        synchronized(sessionLock) {
            lastCompletedUpdate = CompletedSessionSnapshot(
                update = update,
                completedAtMs = elapsedTimeProvider()
            )
        }
    }

    private fun openReceiverServerSocket(): ServerSocket {
        return try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(SharedDefaults.DEFAULT_RECEIVER_PORT))
            }
        } catch (_: IOException) {
            ServerSocket(0).apply { reuseAddress = true }
        }
    }

    private fun sendActionAck(socket: Socket, ok: Boolean, message: String = "") {
        runCatching {
            RemoteSocketTransport.writeLineStrict(
                socket,
                RemoteProtocolMessage.ActionAck(ok = ok, message = message)
            )
        }
    }

    private fun writeUpdate(socket: Socket, update: RemoteProtocolMessage.StateUpdate): Boolean {
        return runCatching { RemoteSocketTransport.writeLineStrict(socket, update) }.isSuccess
    }

    private fun writeHeartbeat(socket: Socket): Boolean {
        return runCatching { RemoteSocketTransport.writeLineStrict(socket, buildPingResult()) }.isSuccess
    }

    companion object {
        private const val OBSERVER_HEARTBEAT_MS = RemoteAutomationProtocol.OBSERVE_HEARTBEAT_INTERVAL_MS
        private const val SERVER_RESTART_DELAY_MS = 1_500L
        internal const val LAST_COMPLETED_TTL_MS = 60_000L
    }

    private data class CompletedSessionSnapshot(
        val update: RemoteProtocolMessage.StateUpdate,
        val completedAtMs: Long
    )

    private class ActiveSession(
        val requestId: String,
        val targetApp: AutomationTargetApp,
        val flowImageCount: Int,
        val detachOnDisconnect: Boolean,
        @Volatile var repeatCount: Int
    ) {
        @Volatile var latestState: AutomationRunState = AutomationRunState.Running("새 요청을 수락하는 중")
        @Volatile var executionJob: Job? = null
        val runStream = Channel<RemoteProtocolMessage.StateUpdate>(Channel.UNLIMITED)
        val terminalEmitted = AtomicBoolean(false)
    }

    private class ObserverClient(
        val channel: Channel<RemoteProtocolMessage>
    )
}
