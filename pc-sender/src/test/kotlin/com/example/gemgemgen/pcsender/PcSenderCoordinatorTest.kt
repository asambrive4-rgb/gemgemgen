// 역할: PC 송신기 코디네이터의 다중 기기 탐색·선택·전환, 실행·중지·실시간 횟수 변경, 원격 메모리 정리(예약 포함), 원격 계정 전환, PC 계정 저장·내보내기/가져오기 및 오류 전달을 검증합니다.
package com.example.gemgemgen.pcsender

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.pcsender.domain.AccountImportMode
import com.example.gemgemgen.pcsender.domain.DeviceConnectionStatus
import com.example.gemgemgen.pcsender.domain.MaintenanceOperation
import com.example.gemgemgen.pcsender.domain.MaintenanceOutcome
import com.example.gemgemgen.pcsender.domain.NoticeKind
import com.example.gemgemgen.pcsender.domain.PcGeminiAccountGroup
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

    @Test
    fun cleanMemory_reportsRunningSuccessFailureAndBlocksDuplicates() = runBlocking {
        val discovery = FakeDiscoveryGateway()
        val transport = FakeTransportGateway()
        val store = InMemoryConfigStore()
        transport.pings["192.168.0.10:18423"] = RemoteProtocolMessage.PingResult(
            receiverId = "dev-1",
            deviceName = "GemGemGen S25 FE"
        )
        val cleanGate = CompletableDeferred<RemoteActionResult>()
        transport.cleanMemoryGate = cleanGate

        val coordinator = PcSenderCoordinator(discovery, transport, store)
        try {
            coordinator.start()
            assertTrue(coordinator.requestCleanMemory() is RemoteActionResult.Failure)

            discovery.emitResolved(DiscoveredReceiverEndpoint("dev-1", "GemGemGen S25 FE", "192.168.0.10", 18423))
            withTimeout(3_000) {
                coordinator.snapshot.first { it.connectionStatus == DeviceConnectionStatus.CONNECTED }
            }

            assertEquals(RemoteActionResult.Success, coordinator.requestCleanMemory())
            val busySnap = withTimeout(3_000) {
                coordinator.snapshot.first {
                    it.maintenance.isBusy && it.maintenance.operation == MaintenanceOperation.CLEAN_MEMORY
                }
            }
            assertEquals(MaintenanceOutcome.RUNNING, busySnap.maintenance.outcome)

            val dup = coordinator.requestCleanMemory()
            assertTrue(dup is RemoteActionResult.Failure)

            cleanGate.complete(RemoteActionResult.Success)
            val doneSnap = withTimeout(3_000) {
                coordinator.snapshot.first { !it.maintenance.isBusy && it.maintenance.outcome == MaintenanceOutcome.SUCCESS }
            }
            assertTrue(doneSnap.maintenance.message.contains("정리했습니다"))
            assertEquals(listOf("192.168.0.10:18423"), transport.cleanMemoryTargets)

            transport.cleanMemoryGate = null
            transport.cleanMemoryResult = RemoteActionResult.Failure("수신 기기의 접근성 서비스가 꺼져 있습니다.")
            assertEquals(RemoteActionResult.Success, coordinator.requestCleanMemory())
            val failSnap = withTimeout(3_000) {
                coordinator.snapshot.first { !it.maintenance.isBusy && it.maintenance.outcome == MaintenanceOutcome.FAILURE }
            }
            assertEquals("수신 기기의 접근성 서비스가 꺼져 있습니다.", failSnap.maintenance.message)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun cleanMemoryDuringRun_togglesScheduleAndRunsOnSuccessOrClearsOnStop() = runBlocking {
        val discovery = FakeDiscoveryGateway()
        val transport = FakeTransportGateway()
        val store = InMemoryConfigStore()
        transport.pings["192.168.0.10:18423"] = RemoteProtocolMessage.PingResult(
            receiverId = "dev-1",
            deviceName = "GemGemGen S25 FE"
        )
        var seq = 0
        val coordinator = PcSenderCoordinator(discovery, transport, store, idGenerator = { "req-${++seq}" })
        try {
            coordinator.start()
            discovery.emitResolved(DiscoveredReceiverEndpoint("dev-1", "GemGemGen S25 FE", "192.168.0.10", 18423))
            withTimeout(3_000) {
                coordinator.snapshot.first { it.connectionStatus == DeviceConnectionStatus.CONNECTED }
            }

            assertEquals(RemoteActionResult.Success, coordinator.startAutomation("테스트", "2", "gemini", 4))
            val firstReq = withTimeout(3_000) { transport.runStarted.await() }
            transport.emitObserve(
                "192.168.0.10:18423",
                RemoteProtocolMessage.StateUpdate(
                    requestId = firstReq.requestId,
                    state = AutomationRunState.Running("실행 중", 1, 2)
                )
            )
            withTimeout(3_000) {
                coordinator.snapshot.first { it.automationState.kind == "running" }
            }

            // 예약 -> 취소 -> 재예약
            assertEquals(RemoteActionResult.Success, coordinator.requestCleanMemory())
            assertTrue(coordinator.snapshot.value.maintenance.isMemoryCleanupScheduled)
            assertEquals(0, transport.cleanMemoryTargets.size)

            assertEquals(RemoteActionResult.Success, coordinator.requestCleanMemory())
            assertTrue(!coordinator.snapshot.value.maintenance.isMemoryCleanupScheduled)

            assertEquals(RemoteActionResult.Success, coordinator.requestCleanMemory())
            assertTrue(coordinator.snapshot.value.maintenance.isMemoryCleanupScheduled)

            // 완료 시 자동 정리 실행
            transport.emitObserve(
                "192.168.0.10:18423",
                RemoteProtocolMessage.StateUpdate(
                    requestId = firstReq.requestId,
                    state = AutomationRunState.Success
                )
            )
            val afterAutoClean = withTimeout(3_000) {
                coordinator.snapshot.first {
                    it.maintenance.outcome == MaintenanceOutcome.SUCCESS && !it.maintenance.isMemoryCleanupScheduled
                }
            }
            assertEquals(1, transport.cleanMemoryTargets.size)
            assertTrue(afterAutoClean.maintenance.message.contains("정리했습니다"))

            // 수동 중지 시에는 예약만 해제되고 실행되지 않아야 함
            transport.runStarted = CompletableDeferred()
            assertEquals(RemoteActionResult.Success, coordinator.startAutomation("두번째", "2", "gemini", 4))
            val secondReq = withTimeout(3_000) { transport.runStarted.await() }
            transport.emitObserve(
                "192.168.0.10:18423",
                RemoteProtocolMessage.StateUpdate(
                    requestId = secondReq.requestId,
                    state = AutomationRunState.Running("실행 중", 1, 2)
                )
            )
            withTimeout(3_000) {
                coordinator.snapshot.first { it.automationState.kind == "running" && it.activeRequestId == secondReq.requestId }
            }
            assertEquals(RemoteActionResult.Success, coordinator.requestCleanMemory())
            assertTrue(coordinator.snapshot.value.maintenance.isMemoryCleanupScheduled)

            transport.emitObserve(
                "192.168.0.10:18423",
                RemoteProtocolMessage.StateUpdate(
                    requestId = secondReq.requestId,
                    state = AutomationRunState.Stopped
                )
            )
            withTimeout(3_000) {
                coordinator.snapshot.first {
                    it.automationState.kind == "stopped" && !it.maintenance.isMemoryCleanupScheduled
                }
            }
            assertEquals(1, transport.cleanMemoryTargets.size)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun switchGeminiAccount_targetsSelectedDeviceBlocksWhileRunningAndPreservesActivePerDevice() = runBlocking {
        val discovery = FakeDiscoveryGateway()
        val transport = FakeTransportGateway()
        val store = InMemoryConfigStore()
        transport.pings["192.168.0.10:18423"] = RemoteProtocolMessage.PingResult("dev-1", "GemGemGen S25 FE")
        transport.pings["192.168.0.20:18423"] = RemoteProtocolMessage.PingResult("dev-2", "GemGemGen Tab S9")

        var seq = 0
        val coordinator = PcSenderCoordinator(discovery, transport, store, idGenerator = { "id-${++seq}" })
        try {
            coordinator.start()
            assertEquals(
                RemoteActionResult.Success,
                coordinator.addGeminiAccount("본계정", "main@gmail.com", PcGeminiAccountGroup.MAIN)
            )
            assertEquals(
                RemoteActionResult.Success,
                coordinator.addGeminiAccount("서브계정", "sub@gmail.com", PcGeminiAccountGroup.SUB)
            )
            val mainAcc = coordinator.snapshot.value.geminiAccounts[0]
            val subAcc = coordinator.snapshot.value.geminiAccounts[1]

            discovery.emitResolved(DiscoveredReceiverEndpoint("dev-1", "GemGemGen S25 FE", "192.168.0.10", 18423))
            discovery.emitResolved(DiscoveredReceiverEndpoint("dev-2", "GemGemGen Tab S9", "192.168.0.20", 18423))
            withTimeout(3_000) {
                coordinator.snapshot.first { it.selectedDeviceId == "dev-1" && it.connectionStatus == DeviceConnectionStatus.CONNECTED }
            }

            // 성공 전환은 선택 기기(dev-1)에만 전송됨
            assertEquals(RemoteActionResult.Success, coordinator.requestSwitchGeminiAccount(mainAcc.id))
            val switched = withTimeout(3_000) {
                coordinator.snapshot.first {
                    it.maintenance.outcome == MaintenanceOutcome.SUCCESS &&
                        it.maintenance.operation == MaintenanceOperation.SWITCH_ACCOUNT
                }
            }
            assertEquals(mainAcc.id, switched.activeGeminiAccountId)
            assertEquals(listOf("192.168.0.10:18423|main@gmail.com|본계정"), transport.switchAccountCalls)

            // 실패 시 기존 활성 계정 유지
            transport.switchAccountResult = RemoteActionResult.Failure("수신 기기에서 'sub@gmail.com' 계정을 찾지 못했습니다.")
            assertEquals(RemoteActionResult.Success, coordinator.requestSwitchGeminiAccount(subAcc.id))
            val failedSwitch = withTimeout(3_000) {
                coordinator.snapshot.first { it.maintenance.outcome == MaintenanceOutcome.FAILURE }
            }
            assertEquals(mainAcc.id, failedSwitch.activeGeminiAccountId)
            assertTrue(failedSwitch.maintenance.message.contains("찾지 못했습니다"))

            // 다른 기기(dev-2)로 전환 시 dev-2의 활성 계정은 아직 null
            assertEquals(RemoteActionResult.Success, coordinator.selectDevice("dev-2"))
            val dev2Snap = withTimeout(3_000) {
                coordinator.snapshot.first { it.selectedDeviceId == "dev-2" && it.connectionStatus == DeviceConnectionStatus.CONNECTED }
            }
            assertNull(dev2Snap.activeGeminiAccountId)

            // 실행 중에는 계정 전환 차단
            assertEquals(RemoteActionResult.Success, coordinator.startAutomation("프롬프트", "3", "gemini", 4))
            val runReq = withTimeout(3_000) { transport.runStarted.await() }
            transport.emitObserve(
                "192.168.0.20:18423",
                RemoteProtocolMessage.StateUpdate(runReq.requestId, AutomationRunState.Running("진행 중", 1, 3))
            )
            withTimeout(3_000) {
                coordinator.snapshot.first { it.automationState.kind == "running" }
            }
            val blocked = coordinator.requestSwitchGeminiAccount(subAcc.id)
            assertTrue(blocked is RemoteActionResult.Failure)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun geminiAccountsCrudExportImport_persistsAndProtectsAgainstCorruptedJson() = runBlocking {
        val store = InMemoryConfigStore()
        var seq = 0
        val first = PcSenderCoordinator(FakeDiscoveryGateway(), FakeTransportGateway(), store, idGenerator = { "id-${++seq}" })
        try {
            first.start()
            assertEquals(
                RemoteActionResult.Success,
                first.addGeminiAccount("작업1", "work1@gmail.com", PcGeminiAccountGroup.MAIN)
            )
            val createdId = first.snapshot.value.geminiAccounts.first().id
            assertEquals(RemoteActionResult.Success, first.toggleGeminiAccountExhausted(createdId, true))
            assertEquals(RemoteActionResult.Success, first.moveGeminiAccountGroup(createdId, PcGeminiAccountGroup.SUB))
        } finally {
            first.close()
        }

        val second = PcSenderCoordinator(FakeDiscoveryGateway(), FakeTransportGateway(), store, idGenerator = { "id-${++seq}" })
        try {
            second.start()
            val restored = second.snapshot.value.geminiAccounts
            assertEquals(1, restored.size)
            assertEquals("작업1", restored[0].alias)
            assertTrue(restored[0].isExhausted)
            assertEquals(PcGeminiAccountGroup.SUB, restored[0].group)

            val exported = second.exportGeminiAccountsJson()
            assertTrue(exported.contains("work1@gmail.com"))

            val badImport = second.importGeminiAccountsJson("{ invalid", AccountImportMode.REPLACE)
            assertTrue(!badImport.first)
            assertEquals(1, second.snapshot.value.geminiAccounts.size)

            val mergeImport = second.importGeminiAccountsJson(
                """{"accounts":[{"alias":"작업1(갱신)","email":"work1@gmail.com","group":"MAIN"},{"alias":"신규","email":"new@gmail.com","group":"SUB"}]}""",
                AccountImportMode.MERGE
            )
            assertTrue(mergeImport.first)
            assertEquals(2, second.snapshot.value.geminiAccounts.size)
            assertEquals("작업1(갱신)", second.snapshot.value.geminiAccounts[0].alias)
            assertEquals(PcGeminiAccountGroup.MAIN, second.snapshot.value.geminiAccounts[0].group)
        } finally {
            second.close()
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
        var runStarted = CompletableDeferred<RemoteAutomationRequest>()
        var lastRepeatUpdate: Pair<String, Int>? = null
        var lastCanceledRequestId: String? = null
        var disconnectCalls = 0
        var cleanMemoryResult: RemoteActionResult = RemoteActionResult.Success
        var cleanMemoryGate: CompletableDeferred<RemoteActionResult>? = null
        val cleanMemoryTargets = mutableListOf<String>()
        var switchAccountResult: RemoteActionResult = RemoteActionResult.Success
        val switchAccountCalls = mutableListOf<String>()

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

        override suspend fun cleanMemory(host: String, port: Int, senderId: String): RemoteActionResult {
            cleanMemoryTargets.add("$host:$port")
            return cleanMemoryGate?.await() ?: cleanMemoryResult
        }

        override suspend fun switchGeminiAccount(
            host: String,
            port: Int,
            senderId: String,
            email: String,
            alias: String
        ): RemoteActionResult {
            switchAccountCalls.add("$host:$port|$email|$alias")
            return switchAccountResult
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
