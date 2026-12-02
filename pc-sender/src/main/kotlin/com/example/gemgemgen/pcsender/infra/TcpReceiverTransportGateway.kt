// 역할: TCP NDJSON 소켓으로 안드로이드 수신 기기와 핑, 지속 관찰 구독, 자동화 실행, 중지, 실시간 반복 횟수 변경, 메모리 정리 및 Gemini 계정 전환 메시지를 UTF-8로 주고받습니다.
package com.example.gemgemgen.pcsender.infra

import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.pcsender.usecase.ReceiverTransportGateway
import com.example.gemgemgen.remote.domain.RemoteAutomationRequest
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TcpReceiverTransportGateway : ReceiverTransportGateway {
    override suspend fun ping(
        host: String,
        port: Int,
        senderId: String,
        reconnect: Boolean
    ): RemoteProtocolMessage.PingResult? = withContext(Dispatchers.IO) {
        runCatching {
            openSocket(
                host = host,
                port = port,
                connectTimeoutMs = RemoteAutomationProtocol.FAST_PROBE_TIMEOUT_MS,
                readTimeoutMs = RemoteAutomationProtocol.FAST_PROBE_TIMEOUT_MS
            ).use { socket ->
                val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true)
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                writer.println(
                    RemoteAutomationProtocol.encode(
                        RemoteProtocolMessage.PingRequest(
                            senderId = senderId,
                            reconnect = reconnect
                        )
                    )
                )
                val line = reader.readLine() ?: return@use null
                RemoteAutomationProtocol.decode(line) as? RemoteProtocolMessage.PingResult
            }
        }.getOrNull()
    }

    override suspend fun observe(
        host: String,
        port: Int,
        senderId: String,
        onEvent: suspend (RemoteProtocolMessage) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val socket = try {
            openSocket(
                host = host,
                port = port,
                connectTimeoutMs = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
                readTimeoutMs = 0
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return@withContext Result.failure(error)
        }

        try {
            coroutineScope {
                val closeOnCancel = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        runCatching { socket.close() }
                    }
                }
                try {
                    socket.use {
                        val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true)
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                        writer.println(
                            RemoteAutomationProtocol.encode(
                                RemoteProtocolMessage.ObserveRequest(senderId = senderId)
                            )
                        )
                        if (writer.checkError()) {
                            return@coroutineScope Result.failure(IllegalStateException("수신 기기로 구독 요청을 보내지 못했습니다."))
                        }
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val line = reader.readLine() ?: break
                            val decoded = RemoteAutomationProtocol.decode(line) ?: continue
                            onEvent(decoded)
                        }
                    }
                    Result.success(Unit)
                } finally {
                    closeOnCancel.cancel()
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        } finally {
            runCatching { socket.close() }
        }
    }

    override suspend fun sendRun(
        host: String,
        port: Int,
        senderId: String,
        request: RemoteAutomationRequest,
        detachOnDisconnect: Boolean,
        onStateUpdate: suspend (RemoteProtocolMessage.StateUpdate) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            openSocket(
                host = host,
                port = port,
                connectTimeoutMs = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
                readTimeoutMs = RemoteAutomationProtocol.STREAM_SOCKET_TIMEOUT_MS
            ).use { socket ->
                val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true)
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                writer.println(
                    RemoteAutomationProtocol.encode(
                        RemoteProtocolMessage.RunRequest(
                            senderId = senderId,
                            request = request,
                            detachOnDisconnect = detachOnDisconnect
                        )
                    )
                )
                if (writer.checkError()) {
                    return@withContext Result.failure(IllegalStateException("수신 기기로 실행 요청을 보내지 못했습니다."))
                }
                while (true) {
                    val line = reader.readLine() ?: break
                    val update = RemoteAutomationProtocol.decode(line)
                        as? RemoteProtocolMessage.StateUpdate
                        ?: continue
                    if (update.requestId == request.requestId) {
                        onStateUpdate(update)
                        if (isTerminalPacket(update)) break
                    }
                }
            }
            Result.success(Unit)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    override suspend fun cancel(
        host: String,
        port: Int,
        senderId: String,
        requestId: String
    ): Result<Unit> = sendOneWay(
        host = host,
        port = port,
        message = RemoteProtocolMessage.CancelRequest(
            senderId = senderId,
            requestId = requestId
        )
    )

    override suspend fun updateRepeatCount(
        host: String,
        port: Int,
        senderId: String,
        requestId: String,
        repeatCount: Int
    ): Result<Unit> = sendOneWay(
        host = host,
        port = port,
        message = RemoteProtocolMessage.UpdateRepeatCountRequest(
            senderId = senderId,
            requestId = requestId,
            repeatCount = repeatCount
        )
    )

    override suspend fun cleanMemory(
        host: String,
        port: Int,
        senderId: String
    ): RemoteActionResult = sendMaintenanceRequest(
        host = host,
        port = port,
        request = RemoteProtocolMessage.CleanMemoryRequest(senderId = senderId),
        readTimeoutMs = CLEAN_MEMORY_READ_TIMEOUT_MS,
        timeoutMessage = "수신 기기 메모리 정리 응답 시간이 초과되었습니다."
    ) { message ->
        val result = message as? RemoteProtocolMessage.CleanMemoryResult ?: return@sendMaintenanceRequest null
        if (result.success) {
            RemoteActionResult.Success
        } else {
            RemoteActionResult.Failure(result.message.ifBlank { "수신 기기 메모리 정리에 실패했습니다." })
        }
    }

    override suspend fun switchGeminiAccount(
        host: String,
        port: Int,
        senderId: String,
        email: String,
        alias: String
    ): RemoteActionResult = sendMaintenanceRequest(
        host = host,
        port = port,
        request = RemoteProtocolMessage.SwitchAccountRequest(
            senderId = senderId,
            email = email,
            alias = alias
        ),
        readTimeoutMs = SWITCH_ACCOUNT_READ_TIMEOUT_MS,
        timeoutMessage = "수신 기기 계정 전환 응답 시간이 초과되었습니다."
    ) { message ->
        val result = message as? RemoteProtocolMessage.SwitchAccountResult ?: return@sendMaintenanceRequest null
        if (result.success) {
            RemoteActionResult.Success
        } else {
            RemoteActionResult.Failure(result.message.ifBlank { "수신 기기 Gemini 계정 전환에 실패했습니다." })
        }
    }

    private suspend fun sendMaintenanceRequest(
        host: String,
        port: Int,
        request: RemoteProtocolMessage,
        readTimeoutMs: Int,
        timeoutMessage: String,
        mapResponse: (RemoteProtocolMessage?) -> RemoteActionResult?
    ): RemoteActionResult = withContext(Dispatchers.IO) {
        try {
            openSocket(
                host = host,
                port = port,
                connectTimeoutMs = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
                readTimeoutMs = readTimeoutMs
            ).use { socket ->
                val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true)
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                writer.println(RemoteAutomationProtocol.encode(request))
                if (writer.checkError()) {
                    return@withContext RemoteActionResult.Failure("수신 기기로 요청을 보내지 못했습니다.")
                }
                val line = reader.readLine()
                    ?: return@withContext RemoteActionResult.Failure("수신 기기 응답이 없습니다.")
                val decoded = RemoteAutomationProtocol.decode(line)
                mapResponse(decoded)
                    ?: RemoteActionResult.Failure("수신 기기 응답 형식이 올바르지 않습니다.")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: SocketTimeoutException) {
            RemoteActionResult.Failure(timeoutMessage)
        } catch (error: Exception) {
            RemoteActionResult.Failure(
                "수신 기기 통신 실패: ${error.message?.takeIf(String::isNotBlank) ?: "연결 상태를 확인해주세요."}"
            )
        }
    }

    private suspend fun sendOneWay(
        host: String,
        port: Int,
        message: RemoteProtocolMessage
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            openSocket(
                host = host,
                port = port,
                connectTimeoutMs = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
                readTimeoutMs = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS
            ).use { socket ->
                val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true)
                writer.println(RemoteAutomationProtocol.encode(message))
                if (writer.checkError()) {
                    throw IllegalStateException("수신 기기 연결이 끊어졌습니다.")
                }
            }
        }
    }

    private fun openSocket(
        host: String,
        port: Int,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): Socket {
        return Socket().apply {
            keepAlive = true
            tcpNoDelay = true
            connect(InetSocketAddress(host, port), connectTimeoutMs)
            soTimeout = readTimeoutMs
        }
    }

    private fun isTerminalPacket(update: RemoteProtocolMessage.StateUpdate): Boolean {
        val s = update.state
        return s is com.example.gemgemgen.automation.domain.AutomationRunState.Success ||
            s is com.example.gemgemgen.automation.domain.AutomationRunState.Stopped ||
            s is com.example.gemgemgen.automation.domain.AutomationRunState.Failure
    }

    companion object {
        private const val CLEAN_MEMORY_READ_TIMEOUT_MS = 20_000
        private const val SWITCH_ACCOUNT_READ_TIMEOUT_MS = 25_000
    }
}
