// 역할: PC 송신기 코디네이터의 다중 기기 탐색·선택·전환, 실행·중지·실시간 횟수 변경, 선점 알림, 재접속 상태 복구 및 오류 전달을 검증합니다.
package com.example.gemgemgen.pcsender

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.pcsender.domain.DeviceConnectionStatus
import com.example.gemgemgen.pcsender.domain.NoticeKind
import com.example.gemgemgen.pcsender.domain.PersistedPcState
import com.example.gemgemgen.pcsender.usecase.DiscoveredReceiverEndpoint
import com.example.gemgemgen.pcsender.usecase.PcSenderConfigStore
import com.example.gemgemgen.pcsender.usecase.PcSenderCoordinator
import com.example.gemgemgen.pcsender.usecase.ReceiverDiscoveryGateway
import com.example.gemgemgen.pcsender.usecase.ReceiverTransportGateway
import com.example.gemgemgen.remote.domain.RemoteAutomationRequest
import com.example.gemgemgen.remote.domain.RemoteStateReason
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcSenderCoordinatorTest {
    @Test
    fun discoveryAndSwitch_selectsDeviceAndNeverSendsDisconnect() = runBlocking {
        val discovery = FakeDiscoveryGateway()
        val transport = FakeTransportGateway()
        val store = InMemoryConfigStore()
        transport.pings["192.168.0.10:18423"] = RemoteProtocolMessage.PingResult(
            receiverId = "dev-1",
            deviceName = "GemGemGen Galaxy S25 FE"
        )
        transport.pings["192.168.0.20:18423"] = RemoteProtocolMessage.PingResult(
            receiverId = "dev-2",
            deviceName = "GemGemGen Galaxy Tab S9"
        )

        val coordinator = PcSenderCoordinator(discovery, transport, store)
        try {
            coordinator.start()
            discovery.emitResolved(
                DiscoveredReceiverEndpoint("dev-1", "GemGemGen Galaxy S25 FE", "192.168.0.10", 18423)
            )
            val firstConnected = withTimeout(3_000) {
                coordinator.snapshot.first { it.selectedDeviceId == "dev-1" && it.connectionStatus == DeviceConnectionStatus.CONNECTED }
            }
            assertEquals("S25 FE", firstConnected.devices.first { it.id == "dev-1" }.displayName)

            discovery.emitResolved(
                DiscoveredReceiverEndpoint("dev-2", "GemGemGen Galaxy Tab S9", "192.168.0.20", 18423)
            )
            val withSecond = withTimeout(3_000) {
                coordinator.snapshot.first { snap -> snap.devices.any { it.id == "dev-2" } }
            }
            assertEquals("dev-1", withSecond.selectedDeviceId)
            assertEquals("Tab S9", withSecond.devices.first { it.id == "dev-2" }.displayName)

            assertEquals(RemoteActionResult.Success, coordinator.selectDevice("dev-2"))
            val switched = withTimeout(3_000) {
                coordinator.snapshot.first { it.selectedDeviceId == "dev-2" && it.connectionStatus == DeviceConnectionStatus.CONNECTED }
            }
            assertEquals("Tab S9 연결됨", switched.connectionMessage)
            assertEquals(0, transport.disconnectCalls)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun startLiveRepeatUpdateAndStop_syncsReceiverUpdates() = runBlocking {
        val discovery = FakeDiscoveryGateway()
        val transport = FakeTransportGateway()
        val store = InMemoryConfigStore()
        transport.pings["192.168.0.10:18423"] = RemoteProtocolMessage.PingResult(
            receiverId = "dev-1",
            deviceName = "GemGemGen Galaxy S25 FE"
        )

        var seq = 0
        val coordinator = PcSenderCoordinator(discovery, transport, store, idGenerator = { "req-${++seq}" })
        try {
            coordinator.start()
            discovery.emitResolved(DiscoveredReceiverEndpoint("dev-1", "GemGemGen Galaxy S25 FE", "192.168.0.10", 18423))
            withTimeout(3_000) {
                coordinator.snapshot.first { it.connectionStatus == DeviceConnectionStatus.CONNECTED }
            }

            val startResult = coordinator.startAutomation(
                promptTemplate = "고양이 그림",
                repeatCountText = "5",
                targetAppStorageValue = "flow",
                flowImageCount = 2
            )
            assertEquals(RemoteActionResult.Success, startResult)
            val sent = withTimeout(3_000) { transport.runStarted.await() }
            assertEquals(AutomationTargetApp.FLOW, sent.targetApp)
            assertEquals(2, sent.flowImageCount)
            assertEquals("5", sent.repeatCountText)

            transport.emitObserve(
                "192.168.0.10:18423",
                RemoteProtocolMessage.StateUpdate(
                    requestId = sent.requestId,
                    state = AutomationRunState.Running("프롬프트 전송 중", 1, 5),
                    targetApp = AutomationTargetApp.FLOW,
                    repeatCount = 5,
                    flowImageCount = 2
                )
            )
            val runningSnap = withTimeout(3_000) {
                coordinator.snapshot.first { it.automationState.kind == "running" && it.automationState.currentIndex == 1 }
            }
            assertEquals(5, runningSnap.automationState.totalCount)

            assertEquals(RemoteActionResult.Success, coordinator.updateRepeatCount(8))
            assertEquals(sent.requestId to 8, transport.lastRepeatUpdate)
            transport.emitObserve(
                "192.168.0.10:18423",
                RemoteProtocolMessage.StateUpdate(
                    requestId = sent.requestId,
                    state = AutomationRunState.Running("프롬프트 전송 중", 1, 8),
                    targetApp = AutomationTargetApp.FLOW,
                    repeatCount = 8,
                    flowImageCount = 2
                )
            )
            withTimeout(3_000) {
                coordinator.snapshot.first { it.automationState.totalCount == 8 }
            }

            assertEquals(RemoteActionResult.Success, coordinator.stopAutomation())
            assertEquals(sent.requestId, transport.lastCanceledRequestId)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun preemptionByAnotherSender_setsPreemptedNoticeAndSwitchesToNewRun() = runBlocking {
        val discovery = FakeDiscoveryGateway()
        val transport = FakeTransportGateway()
        val store = InMemoryConfigStore()
        transport.pings["192.168.0.10:18423"] = RemoteProtocolMessage.PingResult(
            receiverId = "dev-1",
            deviceName = "GemGemGen Phone"
        )
        val coordinator = PcSenderCoordinator(discovery, transport, store, idGenerator = { "pc-req-1" })
        try {
            coordinator.start()
            discovery.emitResolved(DiscoveredReceiverEndpoint("dev-1", "GemGemGen Phone", "192.168.0.10", 18423))
            withTimeout(3_000) {
                coordinator.snapshot.first { it.connectionStatus == DeviceConnectionStatus.CONNECTED }
            }

            coordinator.startAutomation("hello", "3", "gemini", 4)
            withTimeout(3_000) { transport.runStarted.await() }

            transport.emitObserve(
                "192.168.0.10:18423",
                RemoteProtocolMessage.StateUpdate(
                    requestId = "pc-req-1",
                    state = AutomationRunState.Stopped,
                    reason = RemoteStateReason.PREEMPTED
                )
            )
            val afterPreempt = withTimeout(3_000) {
                coordinator.snapshot.first { it.notice?.kind == NoticeKind.PREEMPTED }
            }
            assertNotNull(afterPreempt.notice)

            transport.emitObserve(
                "192.168.0.10:18423",
                RemoteProtocolMessage.StateUpdate(
                    requestId = "tablet-req-9",
                    state = AutomationRunState.Running("새 요청 실행 중", 1, 4),
                    targetApp = AutomationTargetApp.GEMINI,
                    repeatCount = 4
                )
            )
            val observingTablet = withTimeout(3_000) {
                coordinator.snapshot.first { it.activeRequestId == "tablet-req-9" }
            }
            assertEquals("running", observingTablet.automationState.kind)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun reconnectOrManualAdd_restoresActiveRunningStateAndRejections() = runBlocking {
        val discovery = FakeDiscoveryGateway()
        val transport = FakeTransportGateway()
        val store = InMemoryConfigStore()
        transport.pings["192.168.0.55:18423"] = RemoteProtocolMessage.PingResult(
            receiverId = "dev-manual",
            deviceName = "GemGemGen Tab",
            ready = true,
            activeRequestId = "ongoing-42",
            activeState = AutomationRunState.Running("응답 대기 중", 4, 10),
            activeTargetApp = AutomationTargetApp.CHATGPT,
            activeRepeatCount = 10
        )

        val coordinator = PcSenderCoordinator(discovery, transport, store)
        try {
            coordinator.start()
            assertEquals(RemoteActionResult.Success, coordinator.addManualDevice("192.168.0.55"))

            val attached = withTimeout(3_000) {
                coordinator.snapshot.first { it.activeRequestId == "ongoing-42" && it.connectionStatus == DeviceConnectionStatus.CONNECTED }
            }
            assertEquals(4, attached.automationState.currentIndex)
            assertEquals(10, attached.automationState.totalCount)
            assertEquals("chatgpt", attached.activeTargetApp)

            transport.emitObserve(
                "192.168.0.55:18423",
                RemoteProtocolMessage.StateUpdate(
                    requestId = "ongoing-42",
                    state = AutomationRunState.Failure("Tab의 화면이 꺼져 있거나 잠겨 있습니다.")
                )
            )
            val failed = withTimeout(3_000) {
                coordinator.snapshot.first { it.automationState.kind == "failure" }
            }
            assertTrue(failed.automationState.message.contains("잠겨 있습니다"))
            assertNull(failed.activeRequestId)
        } finally {
            coordinator.close()
        }
    }

    private class FakeDiscoveryGateway : ReceiverDiscoveryGateway {
        private var onResolved: ((DiscoveredReceiverEndpoint) -> Unit)? = null
        private var onLost: ((String) -> Unit)? = null

        override fun start(onResolved: (DiscoveredReceiverEndpoint) -> Unit, onLost: (String) -> Unit) {
            this.onResolved = onResolved
            this.onLost = onLost
        }

        fun emitResolved(endpoint: DiscoveredReceiverEndpoint) {
            onResolved?.invoke(endpoint)
        }

        override suspend fun refresh() = Unit
        override fun stop() = Unit
    }

    private class FakeTransportGateway : ReceiverTransportGateway {
        val pings = ConcurrentHashMap<String, RemoteProtocolMessage.PingResult>()
        val observeChannels = ConcurrentHashMap<String, Channel<RemoteProtocolMessage>>()
        val runStarted = CompletableDeferred<RemoteAutomationRequest>()
        var lastRepeatUpdate: Pair<String, Int>? = null
        var lastCanceledRequestId: String? = null
        var disconnectCalls = 0

        suspend fun emitObserve(key: String, msg: RemoteProtocolMessage) {
            observeChannels.computeIfAbsent(key) { Channel(Channel.UNLIMITED) }.send(msg)
        }

        override suspend fun ping(host: String, port: Int, senderId: String, reconnect: Boolean): RemoteProtocolMessage.PingResult? {
            return pings["$host:$port"]
        }

        override suspend fun observe(host: String, port: Int, senderId: String, onEvent: suspend (RemoteProtocolMessage) -> Unit): Result<Unit> {
            val ch = observeChannels.computeIfAbsent("$host:$port") { Channel(Channel.UNLIMITED) }
            for (event in ch) {
                onEvent(event)
            }
            return Result.success(Unit)
        }

        override suspend fun sendRun(
            host: String,
            port: Int,
            senderId: String,
            request: RemoteAutomationRequest,
            detachOnDisconnect: Boolean,
            onStateUpdate: suspend (RemoteProtocolMessage.StateUpdate) -> Unit
        ): Result<Unit> {
            runStarted.complete(request)
            return Result.success(Unit)
        }

        override suspend fun cancel(host: String, port: Int, senderId: String, requestId: String): Result<Unit> {
            lastCanceledRequestId = requestId
            return Result.success(Unit)
        }

        override suspend fun updateRepeatCount(host: String, port: Int, senderId: String, requestId: String, repeatCount: Int): Result<Unit> {
            lastRepeatUpdate = requestId to repeatCount
            return Result.success(Unit)
        }
    }

    private class InMemoryConfigStore : PcSenderConfigStore {
        private var state = PersistedPcState()
        override fun load(): PersistedPcState = state
        override fun save(state: PersistedPcState) {
            this.state = state
        }
    }
}
