// 역할: 포그라운드 서비스(START_STICKY)로 상주하며 Wi-Fi·멀티캐스트 락, 고정 기본 포트(폴백 포함) 서버 자가 복구, NSD 수신 등록·백오프 재시도, Wi-Fi 변동 복구, PC 관찰 구독 및 연결 유지·선점 실행·취소·횟수 변경·메모리 정리·계정 전환을 무인증으로 수신·조율합니다.
package com.example.gemgemgen.remote.android

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.example.gemgemgen.R
import com.example.gemgemgen.automation.android.AndroidAutomationRuntimeProvider
import com.example.gemgemgen.automation.android.AndroidGeminiAccountSwitcher
import com.example.gemgemgen.automation.android.AndroidMemoryCleanupGateway
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.domain.RepeatCountParser
import com.example.gemgemgen.core.SharedDefaults
import com.example.gemgemgen.automation.domain.isTerminal
import com.example.gemgemgen.automation.usecase.MemoryCleanupResult
import com.example.gemgemgen.automation.usecase.SwitchGeminiAccountResult
import com.example.gemgemgen.environment.android.AndroidEnvironmentGateway
import com.example.gemgemgen.remote.domain.DEFAULT_RECEIVER_LABEL
import com.example.gemgemgen.remote.domain.RemoteExecutionConditions
import com.example.gemgemgen.remote.domain.RemoteStateReason
import com.example.gemgemgen.remote.domain.formatCompactRemoteDeviceName
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import com.example.gemgemgen.remote.usecase.ExecuteRemoteAutomationUseCase
import com.example.gemgemgen.ui.MainActivity
import com.example.gemgemgen.usage.android.DataStoreMultiGeminiUsageDataSource
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class RemoteAutomationReceiverService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var store: RemoteAutomationStore
    private lateinit var executeRemoteAutomation: ExecuteRemoteAutomationUseCase
    private lateinit var environmentGateway: AndroidEnvironmentGateway
    private val serverLock = Any()
    @Volatile private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private val nsdLock = Any()
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var isRegistering = false
    private var pendingRegisterPort: Int? = null
    private var nsdRetryJob: Job? = null
    private var nsdRegistrationFailureCount = 0
    @Volatile private var lastRegisteredServiceName: String = ""
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiNetworkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var lastWifiIpv4: String? = null
    @Volatile private var wasWifiLost: Boolean = false
    private val sessionMutex = Mutex()
    private val sessionLock = Any()
    private val observers = CopyOnWriteArrayList<ObserverClient>()
    @Volatile private var activeSession: ActiveSession? = null

    override fun onCreate() {
        super.onCreate()
        store = RemoteAutomationStore.getInstance(this)
        executeRemoteAutomation = ExecuteRemoteAutomationUseCase(
            automation = AndroidAutomationRuntimeProvider.get(this)
        )
        environmentGateway = AndroidEnvironmentGateway(this)

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        acquireNetworkLocks()
        val isReady = !store.isUserDisconnected()
        RemoteAutomationStateHub.update {
            it.copy(
                mode = AutomationMode.RECEIVER,
                isReceiverRunning = true,
                isPaired = isReady,
                message = receiverReadyMessage()
            )
        }
        registerWifiCallback()
        startServer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                store.saveMode(AutomationMode.NORMAL)
                stopSelf()
            }
            ACTION_DISCONNECT -> {
                store.saveUserDisconnected(true)
                RemoteAutomationStateHub.update {
                    it.copy(
                        isPaired = false,
                        message = "원격 연결을 끊었습니다."
                    )
                }
                serverSocket?.localPort?.takeIf { it > 0 }?.let(::reregisterService)
            }
            ACTION_REREGISTER -> {
                store.saveUserDisconnected(false)
                RemoteAutomationStateHub.update {
                    it.copy(
                        isReceiverRunning = true,
                        isPaired = false,
                        automationState = AutomationRunState.Idle,
                        message = "Wi-Fi 수신 연결을 새로고침하는 중..."
                    )
                }
                serviceScope.launch {
                    sessionMutex.withLock {
                        terminateActiveSessionLocked()
                    }
                    val port = synchronized(serverLock) { serverSocket?.localPort }
                    if (port != null && port > 0) {
                        reregisterService(port)
                    } else {
                        startServer()
                    }
                }
            }
            else -> {
                val port = synchronized(serverLock) { serverSocket?.localPort }
                if (port != null && port > 0) {
                    val isReady = !store.isUserDisconnected()
                    RemoteAutomationStateHub.update {
                        it.copy(
                            mode = AutomationMode.RECEIVER,
                            isReceiverRunning = true,
                            isPaired = isReady,
                            message = receiverReadyMessage()
                        )
                    }
                }
            }
        }
        return if (intent?.action != ACTION_STOP && store.mode() == AutomationMode.RECEIVER) {
            START_STICKY
        } else {
            START_NOT_STICKY
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        unregisterWifiCallback()
        releaseNetworkLocks()
        val runningSession = activeSession
        if (runningSession != null) {
            emitSessionState(runningSession, AutomationRunState.Stopped, RemoteStateReason.CANCELED)
            runningSession.executionJob?.cancel()
            runningSession.runStream.close()
        }
        observers.forEach { it.channel.close() }
        observers.clear()
        executeRemoteAutomation.cancel()
        unregisterService()
        val socketToClose = synchronized(serverLock) {
            val current = serverSocket
            serverSocket = null
            serverJob?.cancel()
            serverJob = null
            current
        }
        if (socketToClose != null) {
            Thread { runCatching { socketToClose.close() } }.start()
        }
        serviceScope.cancel()
        RemoteAutomationStateHub.update {
            it.copy(
                mode = store.mode(),
                isReceiverRunning = false,
                isPaired = false,
                automationState = AutomationRunState.Idle,
                receiverEndpointAddress = "",
                message = if (store.mode() == AutomationMode.RECEIVER) {
                    "수신 대기가 중단되었습니다."
                } else {
                    ""
                }
            )
        }
        super.onDestroy()
    }

    private fun startServer() {
        synchronized(serverLock) {
            if (serverJob?.isActive == true) return
            serverJob = serviceScope.launch(Dispatchers.IO) {
                try {
                    val server = openReceiverServerSocket().also {
                        it.reuseAddress = true
                        synchronized(serverLock) {
                            serverSocket = it
                        }
                    }
                    withContext(Dispatchers.Main.immediate) {
                        registerService(server.localPort)
                        publishEndpointAddress(server.localPort)
                    }
                    while (!server.isClosed) {
                        val socket = server.accept()
                        serviceScope.launch(Dispatchers.IO) {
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
                    if (store.mode() == AutomationMode.RECEIVER) {
                        startServer()
                    }
                }
            }
        }
    }

    private suspend fun handleClient(socket: Socket) {
        runCatching {
            socket.use {
                socket.soTimeout = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS
                if (!isLocalAddress(socket)) return
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true)
                val line = reader.readLine() ?: return
                when (val message = RemoteAutomationProtocol.decode(line)) {
                    is RemoteProtocolMessage.PingRequest -> handlePing(message, writer)
                    is RemoteProtocolMessage.DisconnectRequest -> handleDisconnect(writer)
                    is RemoteProtocolMessage.RunRequest -> handleRun(message, writer, socket)
                    is RemoteProtocolMessage.ObserveRequest -> handleObserve(writer, socket)
                    is RemoteProtocolMessage.CancelRequest -> handleCancel(message)
                    is RemoteProtocolMessage.UpdateRepeatCountRequest -> handleUpdateRepeatCount(message)
                    is RemoteProtocolMessage.CleanMemoryRequest -> handleCleanMemory(writer)
                    is RemoteProtocolMessage.SwitchAccountRequest -> handleSwitchAccount(message, writer)
                    else -> Unit
                }
            }
        }.onFailure { error ->
            if (error is CancellationException) throw error
        }
    }

    private fun handlePing(
        message: RemoteProtocolMessage.PingRequest,
        writer: PrintWriter
    ) {
        if (message.reconnect) {
            markConnectedFromSender()
        }
        writer.println(RemoteAutomationProtocol.encode(buildPingResult()))
    }

    /** 현재 수신 기기 정보와 진행 중인 작업 스냅샷을 담은 핑 응답을 만듭니다. */
    private fun buildPingResult(): RemoteProtocolMessage.PingResult {
        val registeredName = lastRegisteredServiceName.ifBlank { "GemGemGen ${deviceName()}" }
        val session = activeSession
        return RemoteProtocolMessage.PingResult(
            receiverId = store.installationId(),
            deviceName = registeredName,
            ready = true,
            activeRequestId = session?.requestId,
            activeState = session?.latestState ?: AutomationRunState.Idle,
            activeTargetApp = session?.targetApp,
            activeRepeatCount = session?.repeatCount,
            activeFlowImageCount = session?.flowImageCount
        )
    }

    private fun markConnectedFromSender() {
        val wasDisconnected = store.isUserDisconnected()
        if (wasDisconnected) {
            store.saveUserDisconnected(false)
            serverSocket?.localPort?.let(::reregisterService)
        }
        if (!RemoteAutomationStateHub.status.value.isPaired) {
            RemoteAutomationStateHub.update {
                it.copy(isPaired = true, message = receiverReadyMessage())
            }
        }
    }

    private fun handleDisconnect(writer: PrintWriter) {
        store.saveUserDisconnected(true)
        RemoteAutomationStateHub.update {
            it.copy(isPaired = false, message = "송신 기기와의 연결이 끊어졌습니다.")
        }
        writer.println(
            RemoteAutomationProtocol.encode(
                RemoteProtocolMessage.DisconnectResult(success = true)
            )
        )
        serverSocket?.localPort?.let(::reregisterService)
    }

    private suspend fun handleRun(
        message: RemoteProtocolMessage.RunRequest,
        writer: PrintWriter,
        socket: Socket
    ) {
        markConnectedFromSender()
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
            // 기존 작업이 있으면 선점: 지켜보던 송신기들에 '선점됨'을 알리고 새 요청을 우선 실행합니다.
            terminateActiveSessionLocked(RemoteStateReason.PREEMPTED)

            RemoteAutomationStateHub.update {
                it.copy(
                    isPaired = true,
                    automationState = AutomationRunState.Running("새 요청을 수락하는 중"),
                    message = "새 요청을 수락하는 중"
                )
            }

            val job = serviceScope.launch(
                context = Dispatchers.Main.immediate,
                start = CoroutineStart.LAZY
            ) {
                try {
                    val conditions = withContext(Dispatchers.IO) {
                        executionConditions(request.targetApp)
                    }
                    executeRemoteAutomation.execute(
                        request = request,
                        conditions = conditions,
                        receiverName = compactDeviceName(),
                        onStateChange = { emitSessionState(session, it) }
                    )
                    // execute()는 콜백 기반으로 즉시 반환되므로 activeSession 정리와 runStream 종료는 emitSessionState()가 담당합니다.
                } catch (_: CancellationException) {
                    emitSessionState(session, AutomationRunState.Stopped)
                } catch (error: Exception) {
                    emitSessionState(
                        session,
                        AutomationRunState.Failure(
                            error.message ?: "${compactDeviceName()}에서 자동화를 시작하지 못했습니다."
                        )
                    )
                }
            }
            session.executionJob = job
            synchronized(sessionLock) { activeSession = session }
            job.start()
        }
        val disconnectJob = serviceScope.launch(Dispatchers.IO) {
            try {
                val input = socket.getInputStream()
                while (true) {
                    val byte = input.read()
                    if (byte == -1) break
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
                    if (!writeHeartbeat(writer)) {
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
                if (!writeUpdate(writer, update)) {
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
                    // 기존 모바일 송신기: 송신 연결이 끊기면 수신 자동화도 함께 중단합니다.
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

    /** PC 송신기용 관찰 구독: 현재 진행 상태 스냅샷과 이후 상태 변화를 계속 전달하며, 작업을 중단시키지 않습니다. */
    private suspend fun handleObserve(writer: PrintWriter, socket: Socket) {
        markConnectedFromSender()
        socket.soTimeout = 0
        val channel = Channel<RemoteProtocolMessage>(Channel.UNLIMITED)
        val observer = ObserverClient(channel)
        observers.add(observer)
        val disconnectJob = serviceScope.launch(Dispatchers.IO) {
            try {
                val input = socket.getInputStream()
                while (input.read() != -1) {
                    // 송신 측이 닫힐 때까지 대기
                }
            } catch (_: Exception) {
            } finally {
                channel.close()
            }
        }
        try {
            channel.trySend(currentSnapshotUpdate())
            while (true) {
                val next = withTimeoutOrNull(OBSERVER_HEARTBEAT_MS) { channel.receiveCatching() }
                val outgoing = when {
                    next == null -> buildPingResult()
                    next.isClosed -> break
                    else -> next.getOrNull() ?: break
                }
                writer.println(RemoteAutomationProtocol.encode(outgoing))
                if (writer.checkError()) break
            }
        } finally {
            disconnectJob.cancel()
            observers.remove(observer)
            channel.close()
        }
    }

    private suspend fun handleCancel(message: RemoteProtocolMessage.CancelRequest) {
        markConnectedFromSender()
        sessionMutex.withLock {
            val session = activeSession
            if (session != null &&
                message.requestId.isNotBlank() &&
                message.requestId != session.requestId
            ) {
                // 이미 다른 요청으로 교체된 이전 작업에 대한 오래된 중지 요청은 무시합니다.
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
    }

    private suspend fun handleUpdateRepeatCount(message: RemoteProtocolMessage.UpdateRepeatCountRequest) {
        markConnectedFromSender()
        val session = activeSession ?: return
        if (message.requestId.isNotBlank() && session.requestId != message.requestId) return
        val applied = withContext(Dispatchers.Main.immediate) {
            executeRemoteAutomation.updateRepeatCount(message.repeatCount)
        } ?: return
        val base = session.latestState as? AutomationRunState.Running
            ?: AutomationRunState.Running("실행 중")
        // 실행 루프는 횟수 변경 시 콜백을 호출하지 않으므로, 관찰 중인 송신기들에 직접 알립니다.
        emitSessionState(session, base.copy(totalCount = applied))
    }

    /** 세션 상태를 기록하고 실행 연결·관찰자 모두에게 전달합니다. 종료 상태는 세션당 한 번만 전달됩니다. */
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
                it.copy(automationState = state, message = stateMessage(state))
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
            synchronized(sessionLock) {
                if (activeSession === session) activeSession = null
            }
            session.runStream.close()
        }
    }

    /** sessionMutex를 잡은 상태에서 진행 중 작업을 종료(사유 포함 전파)하고 실행 루프를 정리합니다. */
    private suspend fun terminateActiveSessionLocked(reason: String = "") {
        val session = activeSession
        if (session != null) {
            emitSessionState(session, AutomationRunState.Stopped, reason)
        }
        session?.executionJob?.cancelAndJoin()
        withContext(Dispatchers.Main.immediate) {
            executeRemoteAutomation.cancelAndAwait()
        }
    }

    private fun currentSnapshotUpdate(): RemoteProtocolMessage.StateUpdate {
        val session = activeSession
        return if (session != null) {
            RemoteProtocolMessage.StateUpdate(
                requestId = session.requestId,
                state = session.latestState,
                targetApp = session.targetApp,
                repeatCount = session.repeatCount,
                flowImageCount = session.flowImageCount
            )
        } else {
            RemoteProtocolMessage.StateUpdate(requestId = "", state = AutomationRunState.Idle)
        }
    }

    private suspend fun handleCleanMemory(
        writer: PrintWriter
    ) {
        markConnectedFromSender()
        sessionMutex.withLock {
            terminateActiveSessionLocked()
        }

        val memoryGateway = AndroidMemoryCleanupGateway(this)
        val result = memoryGateway.cleanMemory()
        when (result) {
            MemoryCleanupResult.Success -> {
                RemoteAutomationStateHub.update {
                    it.copy(message = "원격 요청으로 메모리를 정리했습니다.")
                }
                writer.println(
                    RemoteAutomationProtocol.encode(
                        RemoteProtocolMessage.CleanMemoryResult(
                            success = true,
                            message = "수신 기기 메모리를 정리했습니다."
                        )
                    )
                )
            }
            MemoryCleanupResult.AccessibilityUnavailable -> {
                writer.println(
                    RemoteAutomationProtocol.encode(
                        RemoteProtocolMessage.CleanMemoryResult(
                            success = false,
                            message = "수신 기기의 접근성 서비스가 꺼져 있습니다."
                        )
                    )
                )
            }
            MemoryCleanupResult.InProgress -> {
                writer.println(
                    RemoteAutomationProtocol.encode(
                        RemoteProtocolMessage.CleanMemoryResult(
                            success = false,
                            message = "수신 기기에서 메모리 정리가 이미 진행 중입니다."
                        )
                    )
                )
            }
            is MemoryCleanupResult.Failure -> {
                writer.println(
                    RemoteAutomationProtocol.encode(
                        RemoteProtocolMessage.CleanMemoryResult(
                            success = false,
                            message = "수신 기기 메모리 정리 실패: ${result.message}"
                        )
                    )
                )
            }
        }
    }

    private suspend fun handleSwitchAccount(
        message: RemoteProtocolMessage.SwitchAccountRequest,
        writer: PrintWriter
    ) {
        markConnectedFromSender()
        sessionMutex.withLock {
            terminateActiveSessionLocked()
        }

        val displayLabel = message.alias.trim().ifBlank { message.email.trim().ifBlank { "선택한 계정" } }
        runCatching {
            DataStoreMultiGeminiUsageDataSource(this)
                .selectAccountByEmailOrAlias(email = message.email, alias = message.alias)
        }
        val switcher = AndroidGeminiAccountSwitcher(this)
        val result = switcher.switchAccount(
            email = message.email,
            alias = message.alias,
            // 취지: 수신 기기(S25 FE 등)에서는 원격 계정 전환 요청을 처리한 후 GemGemGen으로 복귀하지 않고
            // Gemini 앱 화면에 그대로 잔류시킵니다. 이를 통해 사용자가 보조 기기 화면을 직접 보며
            // 실제로 제미나이 앱에서 대상 Google 계정으로 정상 전환되었는지 육안으로 즉시 확인할 수 있습니다.
            returnToHostApp = false
        )
        when (result) {
            SwitchGeminiAccountResult.Success -> {
                RemoteAutomationStateHub.update {
                    it.copy(message = "원격 요청으로 Gemini 계정을 '$displayLabel'(으)로 전환했습니다.")
                }
                writer.println(
                    RemoteAutomationProtocol.encode(
                        RemoteProtocolMessage.SwitchAccountResult(
                            success = true,
                            message = "수신 기기 Gemini 계정을 '$displayLabel'(으)로 전환했습니다."
                        )
                    )
                )
            }
            SwitchGeminiAccountResult.AccessibilityUnavailable -> {
                writer.println(
                    RemoteAutomationProtocol.encode(
                        RemoteProtocolMessage.SwitchAccountResult(
                            success = false,
                            message = "수신 기기의 접근성 서비스가 꺼져 있습니다."
                        )
                    )
                )
            }
            SwitchGeminiAccountResult.InProgress -> {
                writer.println(
                    RemoteAutomationProtocol.encode(
                        RemoteProtocolMessage.SwitchAccountResult(
                            success = false,
                            message = "수신 기기에서 계정 전환이 이미 진행 중입니다."
                        )
                    )
                )
            }
            is SwitchGeminiAccountResult.Failure -> {
                writer.println(
                    RemoteAutomationProtocol.encode(
                        RemoteProtocolMessage.SwitchAccountResult(
                            success = false,
                            message = result.message
                        )
                    )
                )
            }
        }
    }

    private fun executionConditions(
        targetApp: com.example.gemgemgen.automation.domain.AutomationTargetApp
    ): RemoteExecutionConditions {
        val report = environmentGateway.check()
        val powerManager = getSystemService(PowerManager::class.java)
        val keyguardManager = getSystemService(KeyguardManager::class.java)
        val runState = AndroidAutomationRuntimeProvider.get(this).runState.value
        return RemoteExecutionConditions(
            isWifiConnected = isWifiConnected(),
            isScreenInteractive = powerManager.isInteractive,
            isDeviceLocked = keyguardManager.isDeviceLocked,
            isTargetAppInstalled = report.status.isTargetAppInstalled(targetApp),
            isAccessibilityServiceEnabled = report.status.isAccessibilityServiceEnabled,
            hasWriteSecureSettingsPermission = report.status.hasWriteSecureSettingsPermission,
            isWildcardDirectoryAccessible = report.status.isWildcardDirectoryAccessible,
            hasOverlayPermission = report.status.hasOverlayPermission,
            isAutomationBusy = runState is AutomationRunState.Running
        )
    }

    private fun isWifiConnected(): Boolean {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val network = connectivity.activeNetwork ?: return false
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun isLocalAddress(socket: Socket): Boolean {
        val address = socket.inetAddress
        return address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress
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

    private fun publishEndpointAddress(port: Int?) {
        val address = if (port != null && port > 0) {
            val connectivity = getSystemService(ConnectivityManager::class.java)
            val ipv4 = lastWifiIpv4?.takeIf(String::isNotBlank)
                ?: connectivity?.let(::extractCurrentWifiIpv4)
            if (!ipv4.isNullOrBlank()) "$ipv4:$port" else ""
        } else {
            ""
        }
        RemoteAutomationStateHub.update { it.copy(receiverEndpointAddress = address) }
    }

    private fun compactDeviceName(): String {
        return formatCompactRemoteDeviceName(deviceName(), fallback = DEFAULT_RECEIVER_LABEL)
    }

    private fun writeUpdate(
        writer: PrintWriter,
        update: RemoteProtocolMessage.StateUpdate
    ): Boolean {
        writer.println(RemoteAutomationProtocol.encode(update))
        return !writer.checkError()
    }

    private fun writeHeartbeat(writer: PrintWriter): Boolean {
        writer.println(RemoteAutomationProtocol.encode(buildPingResult()))
        return !writer.checkError()
    }

    private fun registerService(port: Int) {
        synchronized(nsdLock) {
            registerServiceLocked(port)
        }
    }

    private fun registerServiceLocked(port: Int) {
        val nsdManager = getSystemService(NsdManager::class.java)
        if (isRegistering) {
            pendingRegisterPort = port
            return
        }
        if (registrationListener != null) {
            pendingRegisterPort = port
            unregisterServiceLocked()
            return
        }
        val isReady = !store.isUserDisconnected()
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "GemGemGen ${deviceName()}".take(55)
            serviceType = RemoteAutomationProtocol.SERVICE_TYPE
            this.port = port
            setAttribute("receiverId", store.installationId())
            setAttribute("isPaired", isReady.toString())
        }
        nsdRetryJob?.cancel()
        nsdRetryJob = null
        isRegistering = true
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                lastRegisteredServiceName = serviceInfo.serviceName
                val nextPort = synchronized(nsdLock) {
                    isRegistering = false
                    nsdRegistrationFailureCount = 0
                    val pending = pendingRegisterPort
                    if (pending != null) {
                        pendingRegisterPort = null
                        unregisterServiceLocked()
                    }
                    pending
                }
                if (nextPort == null) {
                    val isPairedNow = !store.isUserDisconnected()
                    RemoteAutomationStateHub.update {
                        it.copy(
                            isReceiverRunning = true,
                            isPaired = isPairedNow,
                            message = receiverReadyMessage(serviceInfo.serviceName)
                        )
                    }
                }
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                val retryAttempt: Int
                val nextPort = synchronized(nsdLock) {
                    isRegistering = false
                    registrationListener = null
                    val pending = pendingRegisterPort
                    pendingRegisterPort = null
                    nsdRegistrationFailureCount += 1
                    retryAttempt = nsdRegistrationFailureCount
                    pending
                }
                if (nextPort != null) {
                    registerService(nextPort)
                } else if (retryAttempt <= MAX_NSD_REGISTER_RETRIES) {
                    scheduleNsdRegisterRetry(port = port, attempt = retryAttempt)
                } else {
                    RemoteAutomationStateHub.update {
                        it.copy(
                            isPaired = false,
                            message = "Wi-Fi 수신 서비스를 알리지 못했습니다. ($errorCode)"
                        )
                    }
                }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                val nextPort = synchronized(nsdLock) {
                    registrationListener = null
                    isRegistering = false
                    val pending = pendingRegisterPort
                    pendingRegisterPort = null
                    pending
                }
                if (nextPort != null) {
                    registerService(nextPort)
                }
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                val nextPort = synchronized(nsdLock) {
                    registrationListener = null
                    isRegistering = false
                    val pending = pendingRegisterPort
                    pendingRegisterPort = null
                    pending
                }
                if (nextPort != null) {
                    registerService(nextPort)
                }
            }
        }
        registrationListener = listener
        runCatching {
            nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { error ->
            val retryAttempt = synchronized(nsdLock) {
                isRegistering = false
                registrationListener = null
                nsdRegistrationFailureCount += 1
                nsdRegistrationFailureCount
            }
            if (retryAttempt <= MAX_NSD_REGISTER_RETRIES) {
                scheduleNsdRegisterRetry(port = port, attempt = retryAttempt)
            } else {
                RemoteAutomationStateHub.update {
                    it.copy(message = "Wi-Fi 수신 서비스 등록 실패: ${error.message ?: "알 수 없는 오류"}")
                }
            }
        }
    }

    private fun scheduleNsdRegisterRetry(port: Int, attempt: Int) {
        val delayMs = NSD_REGISTER_RETRY_BASE_MS * (1L shl (attempt - 1).coerceAtMost(3))
        synchronized(nsdLock) {
            nsdRetryJob?.cancel()
            nsdRetryJob = serviceScope.launch {
                delay(delayMs)
                val activePort = synchronized(serverLock) { serverSocket?.takeIf { !it.isClosed }?.localPort }
                    ?: port
                if (activePort > 0 && isWifiConnected()) {
                    registerService(activePort)
                }
            }
        }
    }

    private fun unregisterService() {
        synchronized(nsdLock) {
            nsdRetryJob?.cancel()
            nsdRetryJob = null
            pendingRegisterPort = null
            unregisterServiceLocked()
        }
    }

    private fun unregisterServiceLocked() {
        val listener = registrationListener ?: return
        runCatching {
            getSystemService(NsdManager::class.java).unregisterService(listener)
        }
    }

    private fun reregisterService(port: Int) {
        synchronized(nsdLock) {
            registerServiceLocked(port)
        }
    }

    private fun registerWifiCallback() {
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: return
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
                    RemoteAutomationStateHub.update {
                        it.copy(
                            isPaired = false,
                            receiverEndpointAddress = "",
                            message = "Wi-Fi 연결이 끊어졌습니다."
                        )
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
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { connectivity.unregisterNetworkCallback(callback) }
    }

    private fun handleWifiNetworkChanged(ipv4: String?) {
        val changed = wasWifiLost || (ipv4 != null && ipv4 != lastWifiIpv4)
        if (ipv4 != null) {
            lastWifiIpv4 = ipv4
        }
        if (changed) {
            wasWifiLost = false
            val port = synchronized(serverLock) { serverSocket?.takeIf { !it.isClosed }?.localPort }
            publishEndpointAddress(port)
            if (port != null && port > 0) {
                synchronized(nsdLock) { nsdRegistrationFailureCount = 0 }
                reregisterService(port)
            } else {
                startServer()
            }
        }
    }

    private fun acquireNetworkLocks() {
        val wifiManager = getSystemService(WifiManager::class.java) ?: return
        runCatching {
            val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wifiManager.createWifiLock(lockMode, WIFI_LOCK_TAG).apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        runCatching {
            multicastLock = wifiManager.createMulticastLock(MULTICAST_LOCK_TAG).apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseNetworkLocks() {
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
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

    private fun receiverReadyMessage(registeredName: String = deviceName()): String {
        return if (store.isUserDisconnected()) {
            "$registeredName 연결 해제됨 · 새로고침을 눌러 다시 연결하세요."
        } else {
            "$registeredName 수신 대기 중 · 자동 연결 활성화됨"
        }
    }

    private fun stateMessage(state: AutomationRunState): String {
        return when (state) {
            AutomationRunState.Idle -> receiverReadyMessage()
            is AutomationRunState.Running -> state.step
            AutomationRunState.Success -> "자동화가 완료되었습니다."
            AutomationRunState.Stopped -> "자동화를 중지했습니다."
            is AutomationRunState.Failure -> state.message
        }
    }

    private fun deviceName(): String {
        val configured = Settings.Global.getString(contentResolver, "device_name")
        return configured?.takeIf(String::isNotBlank) ?: Build.MODEL
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "원격 자동화 수신",
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    private fun buildNotification(): android.app.Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            intent(this).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("원격 자동화 수신 대기 중")
            .setContentText("같은 Wi-Fi의 요청을 기다리고 있습니다.")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, "수신 중지", stopIntent)
            .build()
    }

    companion object {
        private const val NOTIFICATION_CHANNEL_ID = "remote_automation_receiver"
        private const val NOTIFICATION_ID = 4102
        private const val OBSERVER_HEARTBEAT_MS = 15_000L
        private const val SERVER_RESTART_DELAY_MS = 1_500L
        private const val NSD_REGISTER_RETRY_BASE_MS = 1_000L
        private const val MAX_NSD_REGISTER_RETRIES = 3
        private const val WIFI_LOCK_TAG = "gemgemgen:receiver_wifi"
        private const val MULTICAST_LOCK_TAG = "gemgemgen:receiver_multicast"
        private const val ACTION_STOP = "com.example.gemgemgen.remote.STOP_RECEIVER"
        const val ACTION_DISCONNECT = "com.example.gemgemgen.remote.DISCONNECT_RECEIVER"
        const val ACTION_REREGISTER = "com.example.gemgemgen.remote.REREGISTER_RECEIVER"

        fun intent(context: Context): Intent {
            return Intent(context, RemoteAutomationReceiverService::class.java)
        }
    }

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
