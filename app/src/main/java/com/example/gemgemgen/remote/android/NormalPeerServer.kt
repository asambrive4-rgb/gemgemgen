// 역할: 일반 모드 피어 기기의 TCP 서버 소켓을 열어 핑 응답과 실행 중 보호 정책 기반 원격 Gemini 계정 전환 명령 수신을 처리합니다.
package com.example.gemgemgen.remote.android

import com.example.gemgemgen.automation.usecase.SwitchGeminiAccountResult
import com.example.gemgemgen.core.SharedDefaults
import com.example.gemgemgen.remote.domain.NormalPeerReceiverConditions
import com.example.gemgemgen.remote.domain.NormalPeerSwitchDecision
import com.example.gemgemgen.remote.domain.NormalPeerSwitchPolicy
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import java.io.IOException
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

internal class NormalPeerServer(
    private val scope: CoroutineScope,
    private val receiverIdProvider: () -> String,
    private val registeredServiceNameProvider: () -> String,
    private val isNormalModeActive: () -> Boolean,
    private val conditionsProvider: () -> NormalPeerReceiverConditions,
    private val onServerListening: (port: Int) -> Unit = {},
    private val onSwitchAccount: suspend (email: String, alias: String) -> SwitchGeminiAccountResult,
    private val preferredPort: Int = SharedDefaults.DEFAULT_NORMAL_PEER_PORT
) {
    private val serverLock = Any()
    private val switchMutex = Mutex()
    @Volatile private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null

    fun activePort(): Int? = synchronized(serverLock) {
        serverSocket?.takeIf { !it.isClosed }?.localPort
    }

    fun start() {
        synchronized(serverLock) {
            if (serverJob?.isActive == true) return
            serverJob = scope.launch(Dispatchers.IO) {
                try {
                    val server = openPeerServerSocket().also {
                        it.reuseAddress = true
                        synchronized(serverLock) {
                            serverSocket = it
                        }
                    }
                    onServerListening(server.localPort)
                    while (!server.isClosed) {
                        val socket = server.accept()
                        scope.launch(Dispatchers.IO) {
                            runCatching { handleClient(socket) }
                        }
                    }
                } catch (_: CancellationException) {
                    return@launch
                } catch (_: Exception) {
                    val closedServer = synchronized(serverLock) {
                        val current = serverSocket
                        serverSocket = null
                        serverJob = null
                        current
                    }
                    if (closedServer?.isClosed == true) return@launch
                    runCatching { closedServer?.close() }
                    delay(SERVER_RESTART_DELAY_MS)
                    if (isNormalModeActive()) {
                        start()
                    }
                }
            }
        }
    }

    fun stop() {
        val socketToClose = synchronized(serverLock) {
            val current = serverSocket
            serverSocket = null
            serverJob?.cancel()
            serverJob = null
            current
        }
        if (socketToClose != null) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { socketToClose.close() }
            }
        }
    }

    private suspend fun handleClient(socket: Socket) {
        runCatching {
            socket.use {
                socket.soTimeout = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS
                if (!isLocalAddress(socket)) return
                val reader = RemoteSocketTransport.newReader(socket)
                val writer = RemoteSocketTransport.newWriter(socket)
                val line = reader.readLine() ?: return
                when (val message = RemoteAutomationProtocol.decode(line)) {
                    is RemoteProtocolMessage.PingRequest -> handlePing(writer)
                    is RemoteProtocolMessage.SwitchAccountRequest -> handleSwitchAccount(message, writer)
                    else -> Unit
                }
            }
        }.onFailure { error ->
            if (error is CancellationException) throw error
        }
    }

    private fun handlePing(writer: PrintWriter) {
        writer.println(
            RemoteAutomationProtocol.encode(
                RemoteProtocolMessage.PingResult(
                    receiverId = receiverIdProvider(),
                    deviceName = registeredServiceNameProvider(),
                    ready = isNormalModeActive()
                )
            )
        )
    }

    private suspend fun handleSwitchAccount(
        message: RemoteProtocolMessage.SwitchAccountRequest,
        writer: PrintWriter
    ) {
        if (!switchMutex.tryLock()) {
            writer.println(
                RemoteAutomationProtocol.encode(
                    RemoteProtocolMessage.SwitchAccountResult(
                        success = false,
                        message = "상대 기기에서 계정 전환이 이미 진행 중입니다."
                    )
                )
            )
            return
        }
        try {
            val decision = NormalPeerSwitchPolicy.decide(conditionsProvider())
            if (decision is NormalPeerSwitchDecision.Rejected) {
                writer.println(
                    RemoteAutomationProtocol.encode(
                        RemoteProtocolMessage.SwitchAccountResult(
                            success = false,
                            message = decision.message
                        )
                    )
                )
                return
            }

            val displayLabel = message.alias.trim().ifBlank {
                message.email.trim().ifBlank { "선택한 계정" }
            }
            val response = when (val result = onSwitchAccount(message.email, message.alias)) {
                SwitchGeminiAccountResult.Success -> RemoteProtocolMessage.SwitchAccountResult(
                    success = true,
                    message = "상대 기기 Gemini 계정을 '$displayLabel'(으)로 전환했습니다."
                )
                SwitchGeminiAccountResult.AccessibilityUnavailable -> RemoteProtocolMessage.SwitchAccountResult(
                    success = false,
                    message = "상대 기기의 접근성 서비스가 꺼져 있습니다."
                )
                SwitchGeminiAccountResult.InProgress -> RemoteProtocolMessage.SwitchAccountResult(
                    success = false,
                    message = "상대 기기에서 다른 작업이 실행 중입니다."
                )
                is SwitchGeminiAccountResult.Failure -> RemoteProtocolMessage.SwitchAccountResult(
                    success = false,
                    message = result.message
                )
            }
            writer.println(RemoteAutomationProtocol.encode(response))
        } finally {
            switchMutex.unlock()
        }
    }

    private fun openPeerServerSocket(): ServerSocket {
        if (preferredPort > 0) {
            try {
                return ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(preferredPort))
                }
            } catch (_: IOException) {
                // 기본 포트가 이미 점유된 경우 동적 포트로 폴백합니다.
            }
        }
        return ServerSocket(0).apply { reuseAddress = true }
    }

    private fun isLocalAddress(socket: Socket): Boolean {
        val address = socket.inetAddress
        return address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress
    }

    companion object {
        private const val SERVER_RESTART_DELAY_MS = 1_500L
    }
}
