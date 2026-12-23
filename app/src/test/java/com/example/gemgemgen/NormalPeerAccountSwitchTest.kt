// 역할: 일반 모드 피어 계정 전환 정책, 전용 TCP 서버(Ping·실행 중 거절·전환 수락·중복 차단), 유스케이스·뷰모델 연동(대표 계정 유지·모달 유지·소진 계정 허용·미연결 재탐색 호출)을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.domain.AutomationExecutionPolicy
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.automation.ui.AutomationViewModel
import com.example.gemgemgen.automation.usecase.AppMaintenanceUseCase
import com.example.gemgemgen.automation.usecase.CoordinateAutomationExecutionUseCase
import com.example.gemgemgen.automation.usecase.ExecuteAutomationLoopUseCase
import com.example.gemgemgen.automation.usecase.ImeSettings
import com.example.gemgemgen.automation.usecase.LastRunSnapshot
import com.example.gemgemgen.automation.usecase.LastRunSnapshotRepository
import com.example.gemgemgen.automation.usecase.LastRunSnapshotStore
import com.example.gemgemgen.automation.usecase.MaintenanceResult
import com.example.gemgemgen.automation.usecase.ManageImeUseCase
import com.example.gemgemgen.automation.usecase.OverlayPermissionGateway
import com.example.gemgemgen.automation.usecase.PromptAutomationGatewayProvider
import com.example.gemgemgen.automation.usecase.RecordAutomationHistoryUseCase
import com.example.gemgemgen.automation.usecase.SwitchGeminiAccountResult
import com.example.gemgemgen.automation.usecase.TargetAppLauncher
import com.example.gemgemgen.core.AppDispatchers
import com.example.gemgemgen.core.ClipboardGateway
import com.example.gemgemgen.environment.domain.EnvironmentReport
import com.example.gemgemgen.environment.usecase.EnvironmentGateway
import com.example.gemgemgen.remote.android.NormalPeerServer
import com.example.gemgemgen.remote.android.RemoteSocketTransport
import com.example.gemgemgen.remote.domain.NormalPeerReceiverConditions
import com.example.gemgemgen.remote.domain.NormalPeerSwitchDecision
import com.example.gemgemgen.remote.domain.NormalPeerSwitchPolicy
import com.example.gemgemgen.remote.domain.RemoteAutomationRequest
import com.example.gemgemgen.remote.domain.RemoteAutomationStatus
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import com.example.gemgemgen.remote.usecase.ManageRemoteAutomationUseCase
import com.example.gemgemgen.remote.usecase.RemoteAutomationGateway
import com.example.gemgemgen.usage.domain.GeminiAccountGroup
import com.example.gemgemgen.usage.domain.GeminiAccountProfile
import com.example.gemgemgen.usage.domain.GeminiUsageState
import com.example.gemgemgen.usage.usecase.GeminiUsageFetchResult
import com.example.gemgemgen.usage.usecase.MultiGeminiUsageLocalDataSource
import com.example.gemgemgen.usage.usecase.MultiGeminiUsageRepository
import com.example.gemgemgen.usage.usecase.MultiProfileGeminiUsageRemoteDataSource
import com.example.gemgemgen.usage.usecase.PersistedMultiGeminiUsageSnapshot
import com.example.gemgemgen.wildcard.usecase.WildcardSetRepository
import java.net.InetAddress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NormalPeerAccountSwitchTest {

    @Test
    fun normalPeerSwitchPolicy_rejectsEachUnsafeConditionInOrder_andAllowsWhenReady() {
        val base = NormalPeerReceiverConditions(
            isNormalMode = true,
            isLocalAutomationRunning = false,
            isAccessibilityBusy = false,
            isScreenInteractive = true,
            isDeviceLocked = false,
            isGeminiInstalled = true,
            isAccessibilityServiceEnabled = true
        )

        assertEquals(NormalPeerSwitchDecision.Allowed, NormalPeerSwitchPolicy.decide(base))
        assertEquals(
            NormalPeerSwitchDecision.Rejected("상대 기기가 일반 모드가 아닙니다."),
            NormalPeerSwitchPolicy.decide(base.copy(isNormalMode = false))
        )
        assertEquals(
            NormalPeerSwitchDecision.Rejected("상대 기기에서 자동화가 실행 중입니다."),
            NormalPeerSwitchPolicy.decide(base.copy(isLocalAutomationRunning = true))
        )
        assertEquals(
            NormalPeerSwitchDecision.Rejected("상대 기기에서 다른 작업이 실행 중입니다."),
            NormalPeerSwitchPolicy.decide(base.copy(isAccessibilityBusy = true))
        )
        assertEquals(
            NormalPeerSwitchDecision.Rejected("상대 기기의 화면이 꺼져 있거나 잠겨 있습니다."),
            NormalPeerSwitchPolicy.decide(base.copy(isScreenInteractive = false))
        )
        assertEquals(
            NormalPeerSwitchDecision.Rejected("상대 기기의 화면이 꺼져 있거나 잠겨 있습니다."),
            NormalPeerSwitchPolicy.decide(base.copy(isDeviceLocked = true))
        )
        assertEquals(
            NormalPeerSwitchDecision.Rejected("상대 기기에 Gemini 앱이 설치되어 있지 않습니다."),
            NormalPeerSwitchPolicy.decide(base.copy(isGeminiInstalled = false))
        )
        assertEquals(
            NormalPeerSwitchDecision.Rejected("상대 기기의 접근성 서비스가 꺼져 있습니다."),
            NormalPeerSwitchPolicy.decide(base.copy(isAccessibilityServiceEnabled = false))
        )
    }

    @Test
    fun peerAccountSwitchUnavailableReason_allowsNormalIdle_andBlocksOtherModesOrInProgress() {
        assertNull(
            AutomationExecutionPolicy.peerAccountSwitchUnavailableReason(
                mode = AutomationMode.NORMAL,
                isPeerSwitchInProgress = false
            )
        )
        assertEquals(
            "일반 모드에서만 원격 계정 전환을 사용할 수 있습니다.",
            AutomationExecutionPolicy.peerAccountSwitchUnavailableReason(
                mode = AutomationMode.SENDER,
                isPeerSwitchInProgress = false
            )
        )
        assertEquals(
            "일반 모드에서만 원격 계정 전환을 사용할 수 있습니다.",
            AutomationExecutionPolicy.peerAccountSwitchUnavailableReason(
                mode = AutomationMode.RECEIVER,
                isPeerSwitchInProgress = false
            )
        )
        assertEquals(
            "상대 기기 계정 전환이 이미 진행 중입니다.",
            AutomationExecutionPolicy.peerAccountSwitchUnavailableReason(
                mode = AutomationMode.NORMAL,
                isPeerSwitchInProgress = true
            )
        )
    }

    @Test
    fun normalPeerServer_pingReturnsReadyTrue() = runBlocking {
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val listeningPort = CompletableDeferred<Int>()
        val server = NormalPeerServer(
            scope = serverScope,
            receiverIdProvider = { "peer-id-1" },
            registeredServiceNameProvider = { "GemGemGen Galaxy S25 FE" },
            isNormalModeActive = { true },
            conditionsProvider = { readyConditions() },
            onServerListening = { listeningPort.complete(it) },
            onSwitchAccount = { _, _ -> SwitchGeminiAccountResult.Success },
            preferredPort = 0
        )

        try {
            server.start()
            val port = withTimeout(3_000L) { listeningPort.await() }
            val result = RemoteSocketTransport.ping(
                host = InetAddress.getLoopbackAddress(),
                port = port,
                senderId = "sender-1",
                reconnect = false
            )
            assertEquals("peer-id-1", result?.receiverId)
            assertEquals("GemGemGen Galaxy S25 FE", result?.deviceName)
            assertEquals(true, result?.ready)
        } finally {
            server.stop()
            serverScope.cancel()
        }
    }

    @Test
    fun normalPeerServer_rejectsSwitchWhenLocalAutomationRunning_withoutCallingSwitcher() = runBlocking {
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val listeningPort = CompletableDeferred<Int>()
        var switchCalls = 0
        val server = NormalPeerServer(
            scope = serverScope,
            receiverIdProvider = { "peer-id-2" },
            registeredServiceNameProvider = { "Peer" },
            isNormalModeActive = { true },
            conditionsProvider = { readyConditions(isLocalAutomationRunning = true) },
            onServerListening = { listeningPort.complete(it) },
            onSwitchAccount = { _, _ ->
                switchCalls += 1
                SwitchGeminiAccountResult.Success
            },
            preferredPort = 0
        )

        try {
            server.start()
            val port = withTimeout(3_000L) { listeningPort.await() }
            val response = sendSwitchRequest(port, email = "user@gmail.com", alias = "본계정")
            assertEquals(0, switchCalls)
            assertEquals(false, response?.success)
            assertEquals("상대 기기에서 자동화가 실행 중입니다.", response?.message)
        } finally {
            server.stop()
            serverScope.cancel()
        }
    }

    @Test
    fun normalPeerServer_acceptsSwitchWhenIdle_andRejectsConcurrentSecondRequest() = runBlocking {
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val listeningPort = CompletableDeferred<Int>()
        val firstStarted = CompletableDeferred<Unit>()
        val allowFirstFinish = CompletableDeferred<Unit>()
        val received = mutableListOf<Pair<String, String>>()
        val server = NormalPeerServer(
            scope = serverScope,
            receiverIdProvider = { "peer-id-3" },
            registeredServiceNameProvider = { "Peer" },
            isNormalModeActive = { true },
            conditionsProvider = { readyConditions() },
            onServerListening = { listeningPort.complete(it) },
            onSwitchAccount = { email, alias ->
                received += email to alias
                firstStarted.complete(Unit)
                allowFirstFinish.await()
                SwitchGeminiAccountResult.Success
            },
            preferredPort = 0
        )

        try {
            server.start()
            val port = withTimeout(3_000L) { listeningPort.await() }
            val firstDeferred = async(Dispatchers.IO) {
                sendSwitchRequest(port, email = "a@gmail.com", alias = "계정A")
            }
            withTimeout(3_000L) { firstStarted.await() }

            val secondResponse = sendSwitchRequest(port, email = "b@gmail.com", alias = "계정B")
            assertEquals(false, secondResponse?.success)
            assertEquals("상대 기기에서 계정 전환이 이미 진행 중입니다.", secondResponse?.message)

            allowFirstFinish.complete(Unit)
            val firstResponse = withTimeout(3_000L) { firstDeferred.await() }
            assertEquals(true, firstResponse?.success)
            assertEquals("상대 기기 Gemini 계정을 '계정A'(으)로 전환했습니다.", firstResponse?.message)
            assertEquals(listOf("a@gmail.com" to "계정A"), received)
        } finally {
            server.stop()
            serverScope.cancel()
        }
    }

    @Test
    fun manageRemoteAndMaintenance_delegateNormalPeerSwitchEvenWhenDisconnected_andBlockSenderMode() = runBlocking {
        val gateway = FakePeerRemoteGateway(
            initialStatus = RemoteAutomationStatus(
                mode = AutomationMode.NORMAL,
                isNormalPeerConnected = false
            )
        )
        val manageRemote = ManageRemoteAutomationUseCase(gateway)
        val maintenance = AppMaintenanceUseCase(remoteSenderGateway = manageRemote)

        val normalResult = maintenance.switchNormalPeerGeminiAccount(
            email = "peer@gmail.com",
            alias = "피어계정"
        )
        assertTrue(normalResult is MaintenanceResult.Success)
        assertEquals("상대 기기 Gemini 계정을 '피어계정'(으)로 전환했습니다.", normalResult.displayMessage)
        assertEquals(listOf("peer@gmail.com" to "피어계정"), gateway.switchedPeerAccounts)

        gateway.status.value = RemoteAutomationStatus(mode = AutomationMode.SENDER)
        val senderResult = maintenance.switchNormalPeerGeminiAccount(
            email = "peer@gmail.com",
            alias = "피어계정"
        )
        assertTrue(senderResult is MaintenanceResult.Failure)
        assertEquals("일반 모드에서만 원격 계정 전환을 사용할 수 있습니다.", senderResult.displayMessage)
        assertEquals(1, gateway.switchedPeerAccounts.size)
    }

    @Test
    fun viewModel_openDialogInNormalModeDisconnected_triggersPeerDiscovery_andPeerSwitchKeepsModalAndRepresentative() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val switchStarted = CompletableDeferred<Unit>()
        val finishSwitch = CompletableDeferred<RemoteActionResult>()
        val gateway = FakePeerRemoteGateway(
            initialStatus = RemoteAutomationStatus(
                mode = AutomationMode.NORMAL,
                isNormalPeerConnected = false
            ),
            onSwitchNormalPeer = { _, _ ->
                switchStarted.complete(Unit)
                finishSwitch.await()
            }
        )
        val usageRepo = createMultiUsageRepository(
            scope = testScope,
            profiles = listOf(
                GeminiAccountProfile(id = "acc_1", alias = "대표계정", email = "rep@gmail.com", sortOrder = 0),
                GeminiAccountProfile(
                    id = "acc_2",
                    alias = "소진계정",
                    email = "exhausted@gmail.com",
                    sortOrder = 1,
                    isSuspended = true
                )
            ),
            selectedAccountId = "acc_1"
        )
        val viewModel = createTestViewModel(
            scope = testScope,
            gateway = gateway,
            usageRepository = usageRepo
        )

        try {
            viewModel.openMultiGeminiUsageDialog()
            assertTrue(viewModel.uiState.value.showMultiGeminiUsageDialog)
            assertEquals(1, gateway.refreshDiscoveryCalls)

            // 소진/사용금지 상태인 계정(acc_2)으로도 [원격] 전환 가능
            viewModel.switchNormalPeerGeminiAccount("acc_2")
            switchStarted.await()

            assertTrue(viewModel.uiState.value.isNormalPeerAccountSwitching)
            assertEquals("acc_2", viewModel.uiState.value.normalPeerSwitchingAccountId)
            assertFalse(viewModel.uiState.value.maintenanceState.isBusy)
            assertTrue(viewModel.uiState.value.showMultiGeminiUsageDialog)
            assertEquals("acc_1", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)
            assertEquals("상대 기기를 찾는 중...", viewModel.uiState.value.snackbarMessage?.text)

            // 중복 [원격] 연타 차단
            viewModel.switchNormalPeerGeminiAccount("acc_1")
            assertEquals("상대 기기 계정 전환이 이미 진행 중입니다.", viewModel.uiState.value.snackbarMessage?.text)
            assertEquals(1, gateway.switchedPeerAccounts.size)

            finishSwitch.complete(RemoteActionResult.Success)
            assertFalse(viewModel.uiState.value.isNormalPeerAccountSwitching)
            assertNull(viewModel.uiState.value.normalPeerSwitchingAccountId)
            assertTrue(viewModel.uiState.value.showMultiGeminiUsageDialog)
            assertEquals("acc_1", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)
            assertEquals(
                "상대 기기 Gemini 계정을 '소진계정'(으)로 전환했습니다.",
                viewModel.uiState.value.snackbarMessage?.text
            )
            assertEquals(listOf("exhausted@gmail.com" to "소진계정"), gateway.switchedPeerAccounts)

            // 실패 결과도 모달 유지 + 스낵바 표시 확인
            val nextStarted = CompletableDeferred<Unit>()
            val nextFinish = CompletableDeferred<RemoteActionResult>()
            val failGateway = FakePeerRemoteGateway(
                initialStatus = RemoteAutomationStatus(
                    mode = AutomationMode.NORMAL,
                    isNormalPeerConnected = true,
                    normalPeerDeviceName = "S25 FE"
                ),
                onSwitchNormalPeer = { _, _ ->
                    nextStarted.complete(Unit)
                    nextFinish.await()
                }
            )
            val failVm = createTestViewModel(
                scope = testScope,
                gateway = failGateway,
                usageRepository = usageRepo
            )
            failVm.openMultiGeminiUsageDialog()
            assertEquals(0, failGateway.refreshDiscoveryCalls)

            failVm.switchNormalPeerGeminiAccount("acc_2")
            nextStarted.await()
            assertEquals(
                "상대 기기 계정을 '소진계정'(으)로 전환하는 중...",
                failVm.uiState.value.snackbarMessage?.text
            )
            nextFinish.complete(RemoteActionResult.Failure("상대 기기에서 자동화가 실행 중입니다."))
            assertFalse(failVm.uiState.value.isNormalPeerAccountSwitching)
            assertTrue(failVm.uiState.value.showMultiGeminiUsageDialog)
            assertEquals("상대 기기에서 자동화가 실행 중입니다.", failVm.uiState.value.snackbarMessage?.text)
        } finally {
            testScope.cancel()
        }
    }

    private fun readyConditions(
        isNormalMode: Boolean = true,
        isLocalAutomationRunning: Boolean = false,
        isAccessibilityBusy: Boolean = false
    ) = NormalPeerReceiverConditions(
        isNormalMode = isNormalMode,
        isLocalAutomationRunning = isLocalAutomationRunning,
        isAccessibilityBusy = isAccessibilityBusy,
        isScreenInteractive = true,
        isDeviceLocked = false,
        isGeminiInstalled = true,
        isAccessibilityServiceEnabled = true
    )

    private fun sendSwitchRequest(
        port: Int,
        email: String,
        alias: String
    ): RemoteProtocolMessage.SwitchAccountResult? {
        return RemoteSocketTransport.openSocket(
            host = InetAddress.getLoopbackAddress(),
            port = port,
            connectTimeoutMillis = 2_000,
            readTimeoutMillis = 5_000
        ).use { socket ->
            RemoteSocketTransport.sendMessage(
                socket,
                RemoteProtocolMessage.SwitchAccountRequest(
                    senderId = "sender-test",
                    email = email,
                    alias = alias
                )
            )
            val line = RemoteSocketTransport.readLine(socket) ?: return@use null
            RemoteAutomationProtocol.decode(line) as? RemoteProtocolMessage.SwitchAccountResult
        }
    }

    private fun createMultiUsageRepository(
        scope: CoroutineScope,
        profiles: List<GeminiAccountProfile>,
        selectedAccountId: String
    ): MultiGeminiUsageRepository {
        val dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined)
        val localDataSource = object : MultiGeminiUsageLocalDataSource {
            override suspend fun loadSnapshot() = PersistedMultiGeminiUsageSnapshot(
                profiles = profiles,
                cachedUsageByAccountId = emptyMap(),
                selectedAccountId = selectedAccountId
            )

            override suspend fun saveProfiles(
                profiles: List<GeminiAccountProfile>,
                selectedAccountId: String?
            ) = Unit

            override suspend fun saveAccountSuccess(accountId: String, state: GeminiUsageState.Success) = Unit
            override suspend fun removeAccountData(accountId: String) = Unit
            override suspend fun saveSelectedAccountId(accountId: String?) = Unit
        }
        val remoteDataSource = MultiProfileGeminiUsageRemoteDataSource {
            GeminiUsageFetchResult(usageState = GeminiUsageState.Loading)
        }
        return MultiGeminiUsageRepository(
            remoteDataSource = remoteDataSource,
            localDataSource = localDataSource,
            scope = scope,
            dispatchers = dispatchers,
            autoRefreshOnInit = false
        )
    }

    private fun createTestViewModel(
        scope: CoroutineScope,
        gateway: FakePeerRemoteGateway,
        usageRepository: MultiGeminiUsageRepository
    ): AutomationViewModel {
        val dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined)
        val lastRunSnapshotStore = LastRunSnapshotStore(
            object : LastRunSnapshotRepository {
                override fun load(): LastRunSnapshot? = null
                override fun save(snapshot: LastRunSnapshot) = Unit
            }
        )
        val manageRemote = ManageRemoteAutomationUseCase(gateway)
        val automationLoop = ExecuteAutomationLoopUseCase(
            manageImeUseCase = ManageImeUseCase(
                object : ImeSettings {
                    override fun getDefaultInputMethod(): String? = null
                    override fun setDefaultInputMethod(imeId: String): Boolean = true
                }
            ),
            wildcardSetRepository = WildcardSetRepository { emptyList() },
            promptGatewayProvider = PromptAutomationGatewayProvider { null },
            targetAppLauncher = TargetAppLauncher { true }
        )
        val executeAutomation = CoordinateAutomationExecutionUseCase(
            overlayPermissionGateway = OverlayPermissionGateway { true },
            automationHistoryRecorder = RecordAutomationHistoryUseCase(
                lastRunSnapshotStore = lastRunSnapshotStore,
                dispatchers = dispatchers
            ),
            automation = automationLoop,
            remoteAutomationSenderGateway = manageRemote
        )
        return AutomationViewModel(
            checkEnvironmentStatus = object : EnvironmentGateway {
                override fun check(): EnvironmentReport = EnvironmentReport()
            },
            clipboardGateway = object : ClipboardGateway {
                override fun readText(): String = ""
                override fun writeText(text: String) = Unit
            },
            lastRunSnapshotStore = lastRunSnapshotStore,
            automation = automationLoop,
            appMaintenance = AppMaintenanceUseCase(remoteSenderGateway = manageRemote),
            manageRemoteAutomation = manageRemote,
            dispatchers = dispatchers,
            executeAutomation = executeAutomation,
            multiGeminiUsageRepository = usageRepository,
            coroutineScope = scope,
            draftAutoSaveDelayMillis = 0L
        )
    }

    private class FakePeerRemoteGateway(
        initialStatus: RemoteAutomationStatus,
        private val onSwitchNormalPeer: suspend (String, String) -> RemoteActionResult = { _, _ ->
            RemoteActionResult.Success
        }
    ) : RemoteAutomationGateway {
        override val status = MutableStateFlow(initialStatus)
        var refreshDiscoveryCalls: Int = 0
        val switchedPeerAccounts = mutableListOf<Pair<String, String>>()

        override fun selectMode(mode: AutomationMode) {
            status.value = status.value.copy(mode = mode)
        }

        override suspend fun disconnect(): RemoteActionResult = RemoteActionResult.Success
        override suspend fun send(request: RemoteAutomationRequest) = Unit
        override fun forceStop(requestId: String?) = Unit
        override fun updateRepeatCount(requestId: String, repeatCount: Int) = Unit
        override suspend fun cleanMemory(): RemoteActionResult = RemoteActionResult.Success

        override fun refreshNormalPeerDiscovery() {
            refreshDiscoveryCalls += 1
        }

        override suspend fun switchNormalPeerGeminiAccount(
            email: String,
            alias: String
        ): RemoteActionResult {
            switchedPeerAccounts += email to alias
            return onSwitchNormalPeer(email, alias)
        }
    }
}
