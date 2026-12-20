// 역할: 원격 자동화 서비스 제어, 무인증 연결 및 새로고침(오류 탈출) 상태 관리 유스케이스를 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.usecase.AutomationHistoryRecorder
import com.example.gemgemgen.automation.usecase.AutomationRunRequest
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.remote.domain.RemoteAutomationRequest
import com.example.gemgemgen.remote.domain.RemoteAutomationStatus
import com.example.gemgemgen.remote.usecase.ManageRemoteAutomationUseCase
import com.example.gemgemgen.remote.usecase.RemoteAutomationGateway
import com.example.gemgemgen.wildcard.domain.WildcardSet
import com.example.gemgemgen.wildcard.usecase.WildcardSetRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ManageRemoteAutomationUseCaseTest {
    @Test
    fun start_buildsSharedRemoteRequestAndDelegatesTransport() = runBlocking {
        val gateway = FakeRemoteAutomationGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true
            )
        )
        val recordedRequests = mutableListOf<AutomationRunRequest>()
        val useCase = ManageRemoteAutomationUseCase(
            gateway = gateway,
            requestIdProvider = { "request-1" },
            automationHistoryRecorder = AutomationHistoryRecorder { recordedRequests += it }
        )

        assertEquals(
            RemoteActionResult.Success,
            useCase.start(
                AutomationRunRequest("prompt", "3", AutomationTargetApp.GEMINI)
            )
        )
        assertEquals(
            RemoteAutomationRequest("request-1", "prompt", "3", AutomationTargetApp.GEMINI),
            gateway.sentRequest
        )
        assertEquals(
            listOf(AutomationRunRequest("prompt", "3", AutomationTargetApp.GEMINI)),
            recordedRequests
        )
    }

    @Test
    fun start_bundlesMatchingWildcardsFromRepository() = runBlocking {
        val gateway = FakeRemoteAutomationGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true
            )
        )
        val expectedWildcard = WildcardSet(
            token = "__flower__",
            fileName = "flower.txt",
            items = listOf("rose", "tulip")
        )
        val useCase = ManageRemoteAutomationUseCase(
            gateway = gateway,
            wildcardSetRepository = WildcardSetRepository { listOf(expectedWildcard) },
            requestIdProvider = { "request-wildcard-1" }
        )

        assertEquals(
            RemoteActionResult.Success,
            useCase.start(
                AutomationRunRequest("draw a __flower__", "2", AutomationTargetApp.CHATGPT)
            )
        )
        assertEquals(
            listOf(expectedWildcard),
            gateway.sentRequest?.wildcards
        )
    }

    @Test
    fun forceStop_stopsActiveRequestAndUpdatesStatus() = runBlocking {
        val gateway = FakeRemoteAutomationGateway(
            initialStatus = RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true
            ),
            holdSend = true
        )
        val useCase = ManageRemoteAutomationUseCase(gateway) { "request-1" }
        val startJob = launch {
            useCase.start(
                AutomationRunRequest("prompt", "3", AutomationTargetApp.GEMINI)
            )
        }
        gateway.sendStarted.await()

        useCase.forceStop()

        assertEquals(AutomationRunState.Stopped, useCase.status.value.automationState)
        assertEquals("request-1", gateway.forceStoppedRequestId)
        startJob.cancelAndJoin()
    }

    @Test
    fun retryConnection_whileRunning_forceStopsActiveRequestAndRetries() = runBlocking {
        val gateway = FakeRemoteAutomationGateway(
            initialStatus = RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true
            ),
            holdSend = true
        )
        val useCase = ManageRemoteAutomationUseCase(gateway) { "stuck-request-1" }
        val startJob = launch {
            useCase.start(
                AutomationRunRequest("prompt", "3", AutomationTargetApp.GEMINI)
            )
        }
        gateway.sendStarted.await()

        val result = useCase.retryConnection()

        assertEquals(RemoteActionResult.Success, result)
        assertEquals("stuck-request-1", gateway.forceStoppedRequestId)
        assertEquals(true, gateway.retryConnectionCalled)
        startJob.cancelAndJoin()
    }

    @Test
    fun disconnect_whenAutomationIsRunning_returnsFailureWithoutCallingGateway() = runBlocking {
        val gateway = FakeRemoteAutomationGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true,
                automationState = AutomationRunState.Running("작업 진행 중")
            )
        )
        val useCase = ManageRemoteAutomationUseCase(gateway)

        val result = useCase.disconnect()

        assertEquals(
            RemoteActionResult.Failure("원격 자동화를 중지한 뒤 연결을 끊어주세요."),
            result
        )
        assertEquals(false, gateway.disconnectCalled)
    }

    @Test
    fun disconnect_whenIdle_delegatesToGateway() = runBlocking {
        val gateway = FakeRemoteAutomationGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true,
                automationState = AutomationRunState.Idle
            )
        )
        val useCase = ManageRemoteAutomationUseCase(gateway)

        val result = useCase.disconnect()

        assertEquals(RemoteActionResult.Success, result)
        assertEquals(true, gateway.disconnectCalled)
    }

    @Test
    fun retryConnection_delegatesToGateway() = runBlocking {
        val gateway = FakeRemoteAutomationGateway()
        val useCase = ManageRemoteAutomationUseCase(gateway)

        val result = useCase.retryConnection()

        assertEquals(RemoteActionResult.Success, result)
        assertEquals(true, gateway.retryConnectionCalled)
    }

    @Test
    fun close_delegatesToGateway() {
        val gateway = FakeRemoteAutomationGateway()
        val useCase = ManageRemoteAutomationUseCase(gateway)

        useCase.close()

        assertEquals(true, gateway.closeCalled)
    }

    @Test
    fun onForegroundResumed_delegatesToGateway() {
        val gateway = FakeRemoteAutomationGateway()
        val useCase = ManageRemoteAutomationUseCase(gateway)

        useCase.onForegroundResumed()

        assertEquals(true, gateway.foregroundResumedCalled)
    }

    @Test
    fun updateRepeatCount_whenObservedRunningWithoutLocalActiveRequest_delegatesToGateway() {
        val gateway = FakeRemoteAutomationGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true,
                automationState = AutomationRunState.Running("재연결 이어보기 중")
            )
        )
        val useCase = ManageRemoteAutomationUseCase(gateway)

        useCase.updateRepeatCount(7)

        assertEquals("" to 7, gateway.updatedRepeatCount)
    }

    private class FakeRemoteAutomationGateway(
        initialStatus: RemoteAutomationStatus = RemoteAutomationStatus(),
        private val holdSend: Boolean = false
    ) : RemoteAutomationGateway {
        override val status = MutableStateFlow(initialStatus)
        val sendStarted = CompletableDeferred<Unit>()
        var sentRequest: RemoteAutomationRequest? = null
        var forceStoppedRequestId: String? = null
        var updatedRepeatCount: Pair<String, Int>? = null
        var disconnectCalled = false
        var retryConnectionCalled = false
        var foregroundResumedCalled = false
        var closeCalled = false

        override fun selectMode(mode: AutomationMode) {
            status.value = status.value.copy(mode = mode)
        }

        override fun onForegroundResumed() {
            foregroundResumedCalled = true
        }

        override suspend fun disconnect(): RemoteActionResult {
            disconnectCalled = true
            return RemoteActionResult.Success
        }

        override suspend fun retryConnection(): RemoteActionResult {
            retryConnectionCalled = true
            return RemoteActionResult.Success
        }

        override suspend fun send(request: RemoteAutomationRequest) {
            sentRequest = request
            sendStarted.complete(Unit)
            if (holdSend) awaitCancellation()
        }

        override fun updateRepeatCount(requestId: String, repeatCount: Int) {
            updatedRepeatCount = requestId to repeatCount
        }

        override fun forceStop(requestId: String?) {
            forceStoppedRequestId = requestId
            status.value = status.value.copy(automationState = AutomationRunState.Stopped)
        }

        override suspend fun cleanMemory(): RemoteActionResult = RemoteActionResult.Success

        override fun close() {
            closeCalled = true
        }
    }
}
