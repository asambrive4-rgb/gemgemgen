// 역할: 원격 통신 네트워크 채널 자동 연결·새로고침, 일반 모드 피어 탐색·계정 전환, 자원 회수, 자동화 요청, 메모리 정리 및 Gemini 계정 전환 송수신 인터페이스를 정의합니다.
package com.example.gemgemgen.remote.usecase

import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.remote.domain.RemoteAutomationRequest
import com.example.gemgemgen.remote.domain.RemoteAutomationStatus
import kotlinx.coroutines.flow.StateFlow

interface RemoteAutomationGateway : AutoCloseable {
    val status: StateFlow<RemoteAutomationStatus>

    fun selectMode(mode: AutomationMode)
    fun onForegroundResumed() {}
    suspend fun disconnect(): RemoteActionResult
    suspend fun retryConnection(): RemoteActionResult = RemoteActionResult.Success
    suspend fun send(request: RemoteAutomationRequest)
    fun forceStop(requestId: String?)
    fun updateRepeatCount(requestId: String, repeatCount: Int)
    suspend fun cleanMemory(): RemoteActionResult
    suspend fun switchGeminiAccount(email: String, alias: String): RemoteActionResult = RemoteActionResult.Success
    fun refreshNormalPeerDiscovery() {}
    suspend fun switchNormalPeerGeminiAccount(email: String, alias: String): RemoteActionResult =
        RemoteActionResult.Failure("연결된 상대 기기를 찾지 못했습니다.")
    override fun close() {}
}
