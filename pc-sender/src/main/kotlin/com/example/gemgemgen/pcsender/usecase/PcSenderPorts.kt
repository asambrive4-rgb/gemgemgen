// 역할: PC 송신기 유스케이스가 의존하는 mDNS 탐색, TCP 원격 통신, 설정 저장 포트 인터페이스를 정의합니다.
package com.example.gemgemgen.pcsender.usecase

import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.pcsender.domain.PersistedPcState
import com.example.gemgemgen.remote.domain.RemoteAutomationRequest
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage

data class DiscoveredReceiverEndpoint(
    val receiverId: String,
    val rawName: String,
    val host: String,
    val port: Int,
    val isReady: Boolean = true
)

interface ReceiverDiscoveryGateway {
    fun start(
        onResolved: (DiscoveredReceiverEndpoint) -> Unit,
        onLost: (String) -> Unit
    )

    suspend fun refresh()
    fun stop()
}

interface ReceiverTransportGateway {
    suspend fun ping(
        host: String,
        port: Int,
        senderId: String,
        reconnect: Boolean
    ): RemoteProtocolMessage.PingResult?

    suspend fun observe(
        host: String,
        port: Int,
        senderId: String,
        onEvent: suspend (RemoteProtocolMessage) -> Unit
    ): Result<Unit>

    suspend fun sendRun(
        host: String,
        port: Int,
        senderId: String,
        request: RemoteAutomationRequest,
        detachOnDisconnect: Boolean = true,
        onStateUpdate: suspend (RemoteProtocolMessage.StateUpdate) -> Unit
    ): Result<Unit>

    suspend fun cancel(
        host: String,
        port: Int,
        senderId: String,
        requestId: String
    ): Result<Unit>

    suspend fun updateRepeatCount(
        host: String,
        port: Int,
        senderId: String,
        requestId: String,
        repeatCount: Int
    ): Result<Unit>

    // 원격 유지보수 (수신 기기 메모리 정리 · Gemini 계정 전환)
    suspend fun cleanMemory(
        host: String,
        port: Int,
        senderId: String
    ): RemoteActionResult = RemoteActionResult.Failure("아직 지원되지 않는 기능입니다.")

    suspend fun switchGeminiAccount(
        host: String,
        port: Int,
        senderId: String,
        email: String,
        alias: String
    ): RemoteActionResult = RemoteActionResult.Failure("아직 지원되지 않는 기능입니다.")
}

interface PcSenderConfigStore {
    fun load(): PersistedPcState
    fun save(state: PersistedPcState)
}
