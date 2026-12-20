// 역할: 원격 수신 서버의 최근 종료 스냅샷 TTL 유지 동작과 송신 관찰 스트림 상태 반영 정책(유휴 UI 오염 방지 및 진행 중 작업 완료 이어받기)을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.usecase.ExecuteAutomationLoopUseCase
import com.example.gemgemgen.automation.usecase.ImeSettings
import com.example.gemgemgen.automation.usecase.ManageImeUseCase
import com.example.gemgemgen.automation.usecase.PromptAutomationGatewayProvider
import com.example.gemgemgen.automation.usecase.TargetAppLauncher
import com.example.gemgemgen.automation.usecase.MemoryCleanupResult
import com.example.gemgemgen.automation.usecase.SwitchGeminiAccountResult
import com.example.gemgemgen.remote.android.RemoteObservedStatePolicy
import com.example.gemgemgen.remote.android.RemoteReceiverServer
import com.example.gemgemgen.remote.domain.RemoteExecutionConditions
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import com.example.gemgemgen.remote.usecase.ExecuteRemoteAutomationUseCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteConnectionResilienceTest {

    @Test
    fun buildInitialObserveUpdate_returnsCompletedSnapshotWithinTtl_andIdleAfterExpiry() {
        var fakeNowMs = 10_000L
        val server = createTestServer(elapsedTimeProvider = { fakeNowMs })
        val completed = RemoteProtocolMessage.StateUpdate(
            requestId = "req-42",
            state = AutomationRunState.Success
        )

        server.recordCompletedSnapshotForTesting(completed)

        assertEquals(completed, server.buildInitialObserveUpdate())

        fakeNowMs += RemoteReceiverServer.LAST_COMPLETED_TTL_MS
        assertEquals(completed, server.buildInitialObserveUpdate())

        fakeNowMs += 1L
        val expired = server.buildInitialObserveUpdate()
        assertEquals("", expired.requestId)
        assertEquals(AutomationRunState.Idle, expired.state)
    }

    @Test
    fun observedStatePolicy_whenRunning_appliesTerminalAndIdleUpdates() {
        val running = AutomationRunState.Running("실행 중")
        assertTrue(
            RemoteObservedStatePolicy.shouldApply(
                currentState = running,
                observedRequestId = "req-1",
                update = RemoteProtocolMessage.StateUpdate("req-1", AutomationRunState.Success)
            )
        )
        assertTrue(
            RemoteObservedStatePolicy.shouldApply(
                currentState = running,
                observedRequestId = "req-1",
                update = RemoteProtocolMessage.StateUpdate("req-1", AutomationRunState.Failure("실패"))
            )
        )
        assertTrue(
            RemoteObservedStatePolicy.shouldApply(
                currentState = running,
                observedRequestId = "req-1",
                update = RemoteProtocolMessage.StateUpdate("", AutomationRunState.Idle)
            )
        )
    }

    @Test
    fun observedStatePolicy_whenIdle_ignoresUnmatchedPastTerminalSnapshot() {
        assertFalse(
            RemoteObservedStatePolicy.shouldApply(
                currentState = AutomationRunState.Idle,
                observedRequestId = null,
                update = RemoteProtocolMessage.StateUpdate("old-req", AutomationRunState.Failure("이전 오류"))
            )
        )
        assertFalse(
            RemoteObservedStatePolicy.shouldApply(
                currentState = AutomationRunState.Idle,
                observedRequestId = "req-2",
                update = RemoteProtocolMessage.StateUpdate("old-req", AutomationRunState.Success)
            )
        )
        assertFalse(
            RemoteObservedStatePolicy.shouldApply(
                currentState = AutomationRunState.Success,
                observedRequestId = null,
                update = RemoteProtocolMessage.StateUpdate("", AutomationRunState.Idle)
            )
        )
    }

    @Test
    fun observedStatePolicy_whenIdleWithMatchingObservedRequestId_appliesTerminalSnapshot() {
        assertTrue(
            RemoteObservedStatePolicy.shouldApply(
                currentState = AutomationRunState.Idle,
                observedRequestId = "req-9",
                update = RemoteProtocolMessage.StateUpdate("req-9", AutomationRunState.Success)
            )
        )
        assertTrue(
            RemoteObservedStatePolicy.shouldApply(
                currentState = AutomationRunState.Idle,
                observedRequestId = null,
                update = RemoteProtocolMessage.StateUpdate("", AutomationRunState.Stopped)
            )
        )
    }

    private fun createTestServer(elapsedTimeProvider: () -> Long): RemoteReceiverServer {
        val fakeImeSettings = object : ImeSettings {
            override fun getDefaultInputMethod(): String? = null
            override fun setDefaultInputMethod(imeId: String): Boolean = false
        }
        val loopUseCase = ExecuteAutomationLoopUseCase(
            manageImeUseCase = ManageImeUseCase(fakeImeSettings),
            wildcardSetRepository = { emptyList() },
            promptGatewayProvider = PromptAutomationGatewayProvider { null },
            targetAppLauncher = TargetAppLauncher { false }
        )
        return RemoteReceiverServer(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            executeRemoteAutomation = ExecuteRemoteAutomationUseCase(loopUseCase),
            receiverIdProvider = { "receiver-test" },
            registeredServiceNameProvider = { "Test Receiver" },
            compactDeviceNameProvider = { "Test" },
            isReceiverModeActive = { false },
            executionConditionsProvider = {
                RemoteExecutionConditions(
                    isWifiConnected = true,
                    isScreenInteractive = true,
                    isDeviceLocked = false,
                    isTargetAppInstalled = true,
                    isAccessibilityServiceEnabled = true,
                    hasWriteSecureSettingsPermission = true,
                    isWildcardDirectoryAccessible = true,
                    hasOverlayPermission = true,
                    isAutomationBusy = false
                )
            },
            onServerListening = {},
            onSenderConnected = {},
            onSenderDisconnected = {},
            onCleanMemory = { MemoryCleanupResult.Success },
            onSwitchAccount = { _, _ -> SwitchGeminiAccountResult.Success },
            stateMessageFormatter = { "" },
            elapsedTimeProvider = elapsedTimeProvider
        )
    }
}
