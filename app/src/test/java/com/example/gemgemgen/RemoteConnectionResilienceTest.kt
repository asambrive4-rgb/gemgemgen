// 역할: 원격 수신 서버의 최근 종료 스냅샷 TTL, 양방향 관찰 Ping/Pong·제어 명령 ActionAck 루프백 동작 및 송신 관찰 스트림 상태 반영 정책을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.usecase.ExecuteAutomationLoopUseCase
import com.example.gemgemgen.automation.usecase.ImeSettings
import com.example.gemgemgen.automation.usecase.ManageImeUseCase
import com.example.gemgemgen.automation.usecase.PromptAutomationGatewayProvider
import com.example.gemgemgen.automation.usecase.TargetAppLauncher
import com.example.gemgemgen.automation.usecase.MemoryCleanupResult
import com.example.gemgemgen.automation.usecase.SwitchGeminiAccountResult
import com.example.gemgemgen.remote.android.RemoteReceiverServer
import com.example.gemgemgen.remote.android.RemoteSocketTransport
import com.example.gemgemgen.remote.domain.RemoteExecutionConditions
import com.example.gemgemgen.remote.domain.RemoteObservedStatePolicy
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import com.example.gemgemgen.remote.usecase.ExecuteRemoteAutomationUseCase
import java.net.InetAddress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

    @Test
    fun receiverServer_observeStreamRespondsToPing_andControlCommandsReturnActionAck() = runBlocking {
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val listeningPort = CompletableDeferred<Int>()
        val server = createTestServer(
            elapsedTimeProvider = { 10_000L },
            scope = serverScope,
            onServerListening = { listeningPort.complete(it) }
        )

        try {
            server.start()
            val port = withTimeout(3_000L) { listeningPort.await() }
            val loopback = InetAddress.getLoopbackAddress()

            // 1. 양방향 관찰 스트림: ObserveRequest 후 PingRequest를 보내면 PingResult 응답이 돌아와야 함
            RemoteSocketTransport.openSocket(
                host = loopback,
                port = port,
                connectTimeoutMillis = 2_000,
                readTimeoutMillis = 3_000
            ).use { socket ->
                RemoteSocketTransport.writeLineStrict(
                    socket,
                    RemoteProtocolMessage.ObserveRequest(senderId = "tablet-test")
                )
                val reader = RemoteSocketTransport.newReader(socket)
                val initial = RemoteAutomationProtocol.decode(reader.readLine()!!)
                assertTrue(initial is RemoteProtocolMessage.StateUpdate)

                RemoteSocketTransport.writeLineStrict(
                    socket,
                    RemoteProtocolMessage.PingRequest(senderId = "tablet-test", reconnect = false)
                )
                val pong = RemoteAutomationProtocol.decode(reader.readLine()!!)
                assertTrue(pong is RemoteProtocolMessage.PingResult)
                assertEquals("receiver-test", (pong as RemoteProtocolMessage.PingResult).receiverId)
            }

            // 2. CancelRequest -> ActionAck(ok = true)
            RemoteSocketTransport.openSocket(
                host = loopback,
                port = port,
                connectTimeoutMillis = 2_000,
                readTimeoutMillis = 3_000
            ).use { socket ->
                RemoteSocketTransport.writeLineStrict(
                    socket,
                    RemoteProtocolMessage.CancelRequest(senderId = "tablet-test", requestId = "req-x")
                )
                val ack = RemoteAutomationProtocol.decode(RemoteSocketTransport.readLine(socket)!!)
                assertEquals(RemoteProtocolMessage.ActionAck(ok = true), ack)
            }

            // 3. UpdateRepeatCountRequest -> ActionAck(ok = true)
            RemoteSocketTransport.openSocket(
                host = loopback,
                port = port,
                connectTimeoutMillis = 2_000,
                readTimeoutMillis = 3_000
            ).use { socket ->
                RemoteSocketTransport.writeLineStrict(
                    socket,
                    RemoteProtocolMessage.UpdateRepeatCountRequest(
                        senderId = "tablet-test",
                        requestId = "req-x",
                        repeatCount = 12
                    )
                )
                val ack = RemoteAutomationProtocol.decode(RemoteSocketTransport.readLine(socket)!!)
                assertEquals(RemoteProtocolMessage.ActionAck(ok = true), ack)
            }
        } finally {
            server.stop()
            serverScope.cancel()
        }
    }

    private fun createTestServer(
        elapsedTimeProvider: () -> Long,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        onServerListening: (Int) -> Unit = {}
    ): RemoteReceiverServer {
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
            scope = scope,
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
            onServerListening = onServerListening,
            onSenderConnected = {},
            onSenderDisconnected = {},
            onCleanMemory = { MemoryCleanupResult.Success },
            onSwitchAccount = { _, _ -> SwitchGeminiAccountResult.Success },
            stateMessageFormatter = { "" },
            elapsedTimeProvider = elapsedTimeProvider,
            mainDispatcher = Dispatchers.Unconfined
        )
    }
}
