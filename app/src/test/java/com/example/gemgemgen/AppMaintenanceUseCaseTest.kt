// 역할: DeX 창 정렬, 모드별 메모리 확보 및 Gemini 계정 전환(로컬/원격 동시) 유스케이스 동작을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.usecase.AppMaintenanceUseCase
import com.example.gemgemgen.automation.usecase.DexWindowArrangeResult
import com.example.gemgemgen.automation.usecase.DexWindowArranger
import com.example.gemgemgen.automation.usecase.GeminiAccountSwitchGateway
import com.example.gemgemgen.automation.usecase.MaintenanceResult
import com.example.gemgemgen.automation.usecase.MemoryCleanupGateway
import com.example.gemgemgen.automation.usecase.MemoryCleanupResult
import com.example.gemgemgen.automation.usecase.SwitchGeminiAccountResult
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.remote.domain.RemoteAutomationRequest
import com.example.gemgemgen.remote.domain.RemoteAutomationStatus
import com.example.gemgemgen.remote.usecase.ManageRemoteAutomationUseCase
import com.example.gemgemgen.remote.usecase.RemoteAutomationGateway
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppMaintenanceUseCaseTest {

    @Test
    fun arrangeDexWindow_success_returnsSuccessMessage() = runBlocking {
        val arranger = FakeDexWindowArranger(DexWindowArrangeResult.Success(alreadyAligned = false))
        val useCase = AppMaintenanceUseCase(
            dexWindowArranger = arranger,
            memoryCleanupGateway = FakeMemoryGateway(MemoryCleanupResult.Success)
        )

        val result = useCase.arrangeDexWindow()

        assertTrue(result is MaintenanceResult.Success)
        assertEquals("DeX 창을 지정된 위치로 정렬했습니다.", (result as MaintenanceResult.Success).message)
        assertEquals(1, arranger.callCount)
    }

    @Test
    fun arrangeDexWindow_alreadyAligned_returnsAlignedMessage() = runBlocking {
        val arranger = FakeDexWindowArranger(DexWindowArrangeResult.Success(alreadyAligned = true))
        val useCase = AppMaintenanceUseCase(
            dexWindowArranger = arranger,
            memoryCleanupGateway = FakeMemoryGateway(MemoryCleanupResult.Success)
        )

        val result = useCase.arrangeDexWindow()

        assertTrue(result is MaintenanceResult.Success)
        assertEquals("이미 지정된 위치에 정렬되어 있습니다.", (result as MaintenanceResult.Success).message)
    }

    @Test
    fun arrangeDexWindow_notFreeform_returnsFailure() = runBlocking {
        val arranger = FakeDexWindowArranger(DexWindowArrangeResult.NotFreeform)
        val useCase = AppMaintenanceUseCase(
            dexWindowArranger = arranger,
            memoryCleanupGateway = FakeMemoryGateway(MemoryCleanupResult.Success)
        )

        val result = useCase.arrangeDexWindow()

        assertTrue(result is MaintenanceResult.Failure)
        assertEquals("DeX 자유형 창 모드에서만 사용할 수 있습니다.", (result as MaintenanceResult.Failure).message)
    }

    @Test
    fun cleanMemory_success_returnsSuccessMessage() = runBlocking {
        val gateway = FakeMemoryGateway(MemoryCleanupResult.Success)
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = gateway
        )

        val result = useCase.cleanMemory()

        assertTrue(result is MaintenanceResult.Success)
        assertEquals("메모리 정리를 완료했습니다.", (result as MaintenanceResult.Success).message)
        assertEquals(1, gateway.callCount)
    }

    @Test
    fun cleanMemory_accessibilityUnavailable_returnsUnavailable() = runBlocking {
        val gateway = FakeMemoryGateway(MemoryCleanupResult.AccessibilityUnavailable)
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = gateway
        )

        val result = useCase.cleanMemory()

        assertEquals(MaintenanceResult.Unavailable, result)
    }

    @Test
    fun cleanMemory_inProgress_returnsFailure() = runBlocking {
        val gateway = FakeMemoryGateway(MemoryCleanupResult.InProgress)
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = gateway
        )

        val result = useCase.cleanMemory()

        assertTrue(result is MaintenanceResult.Failure)
        assertEquals("메모리 정리가 이미 진행 중입니다.", (result as MaintenanceResult.Failure).message)
    }

    @Test
    fun cleanMemory_failure_returnsFailureWithMessage() = runBlocking {
        val gateway = FakeMemoryGateway(MemoryCleanupResult.Failure("timeout"))
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = gateway
        )

        val result = useCase.cleanMemory()

        assertTrue(result is MaintenanceResult.Failure)
        assertEquals("메모리 정리 실패: timeout", (result as MaintenanceResult.Failure).message)
    }

    @Test
    fun cleanMemory_senderMode_withoutRemoteManager_returnsFailure() = runBlocking {
        val gateway = FakeMemoryGateway(MemoryCleanupResult.Success)
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = gateway
        )

        val result = useCase.cleanMemory(AutomationMode.SENDER)

        assertTrue(result is MaintenanceResult.Failure)
        assertEquals("원격 메모리 정리를 수행할 수 없습니다.", (result as MaintenanceResult.Failure).message)
        assertEquals(0, gateway.callCount)
    }

    @Test
    fun cleanMemory_receiverMode_cleansLocalMemory() = runBlocking {
        val gateway = FakeMemoryGateway(MemoryCleanupResult.Success)
        val remoteGateway = FakeRemoteGateway(cleanMemoryResult = RemoteActionResult.Success, canSend = true)
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = gateway,
            remoteSenderGateway = ManageRemoteAutomationUseCase(remoteGateway)
        )

        val result = useCase.cleanMemory(AutomationMode.RECEIVER)

        assertTrue(result is MaintenanceResult.Success)
        assertEquals("메모리 정리를 완료했습니다.", (result as MaintenanceResult.Success).message)
        assertEquals(1, gateway.callCount)
        assertEquals(0, remoteGateway.cleanCount)
    }

    @Test
    fun cleanMemory_senderMode_withManageRemoteAutomation_success() = runBlocking {
        val memoryGateway = FakeMemoryGateway(MemoryCleanupResult.Success)
        val remoteGateway = FakeRemoteGateway(cleanMemoryResult = RemoteActionResult.Success, canSend = true)
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = memoryGateway,
            remoteSenderGateway = manageRemote
        )

        val result = useCase.cleanMemory(AutomationMode.SENDER)

        assertTrue(result is MaintenanceResult.Success)
        assertEquals("수신 기기 메모리를 정리했습니다.", (result as MaintenanceResult.Success).message)
        assertEquals(0, memoryGateway.callCount)
        assertEquals(1, remoteGateway.cleanCount)
    }

    @Test
    fun cleanMemory_senderMode_withManageRemoteAutomation_failure() = runBlocking {
        val memoryGateway = FakeMemoryGateway(MemoryCleanupResult.Success)
        val remoteGateway = FakeRemoteGateway(
            cleanMemoryResult = RemoteActionResult.Failure("연결 시간 초과"),
            canSend = true
        )
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = memoryGateway,
            remoteSenderGateway = manageRemote
        )

        val result = useCase.cleanMemory(AutomationMode.SENDER)

        assertTrue(result is MaintenanceResult.Failure)
        assertEquals("연결 시간 초과", (result as MaintenanceResult.Failure).message)
        assertEquals(0, memoryGateway.callCount)
        assertEquals(1, remoteGateway.cleanCount)
    }

    @Test
    fun cleanLocalMemory_invokesGatewayDirectly() = runBlocking {
        val memoryGateway = FakeMemoryGateway(MemoryCleanupResult.Success)
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = memoryGateway
        )

        val result = useCase.cleanLocalMemory()

        assertTrue(result is MaintenanceResult.Success)
        assertEquals("메모리 정리를 완료했습니다.", (result as MaintenanceResult.Success).message)
        assertEquals(1, memoryGateway.callCount)
    }

    @Test
    fun cleanRemoteMemory_withManageRemoteAutomation_invokesRemoteDirectly() = runBlocking {
        val memoryGateway = FakeMemoryGateway(MemoryCleanupResult.Success)
        val remoteGateway = FakeRemoteGateway(cleanMemoryResult = RemoteActionResult.Success, canSend = true)
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = memoryGateway,
            remoteSenderGateway = manageRemote
        )

        val result = useCase.cleanRemoteMemory()

        assertTrue(result is MaintenanceResult.Success)
        assertEquals("수신 기기 메모리를 정리했습니다.", (result as MaintenanceResult.Success).message)
        assertEquals(1, remoteGateway.cleanCount)
    }

    @Test
    fun cleanRemoteMemory_withoutRemoteManager_returnsFailure() = runBlocking {
        val memoryGateway = FakeMemoryGateway(MemoryCleanupResult.Success)
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = memoryGateway
        )

        val result = useCase.cleanRemoteMemory()

        assertTrue(result is MaintenanceResult.Failure)
        assertEquals("원격 메모리 정리를 수행할 수 없습니다.", (result as MaintenanceResult.Failure).message)
    }

    @Test
    fun switchGeminiAccount_normalMode_switchesLocalAccountOnly() = runBlocking {
        val accountGateway = FakeAccountSwitchGateway(
            SwitchGeminiAccountResult.Success
        )
        val remoteGateway = FakeRemoteGateway(canSend = true)
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = FakeMemoryGateway(MemoryCleanupResult.Success),
            remoteSenderGateway = ManageRemoteAutomationUseCase(remoteGateway),
            geminiAccountSwitchGateway = accountGateway
        )

        val result = useCase.switchGeminiAccount(
            email = "joajoajoa31@gmail.com",
            alias = "계정 1",
            mode = AutomationMode.NORMAL
        )

        assertTrue(result is MaintenanceResult.Success)
        assertEquals(
            "Gemini 계정을 '계정 1'(으)로 전환했습니다.",
            (result as MaintenanceResult.Success).message
        )
        assertEquals(1, accountGateway.callCount)
        assertEquals(true, accountGateway.lastReturnToHostApp)
        assertEquals(0, remoteGateway.switchAccountCount)
    }

    @Test
    fun switchGeminiAccount_receiverMode_switchesLocalAccountWithoutReturningToHost() = runBlocking {
        val accountGateway = FakeAccountSwitchGateway(
            SwitchGeminiAccountResult.Success
        )
        val useCase = AppMaintenanceUseCase(
            geminiAccountSwitchGateway = accountGateway
        )

        val result = useCase.switchGeminiAccount(
            email = "receiver@gmail.com",
            alias = "수신 계정",
            mode = AutomationMode.RECEIVER
        )

        assertTrue(result is MaintenanceResult.Success)
        assertEquals(
            "Gemini 계정을 '수신 계정'(으)로 전환했습니다.",
            (result as MaintenanceResult.Success).message
        )
        assertEquals(1, accountGateway.callCount)
        assertEquals(false, accountGateway.lastReturnToHostApp)
    }

    @Test
    fun switchGeminiAccount_senderMode_bothSucceed_returnsCombinedSuccessMessage() = runBlocking {
        val accountGateway = FakeAccountSwitchGateway(
            SwitchGeminiAccountResult.Success
        )
        val remoteGateway = FakeRemoteGateway(
            switchAccountResult = RemoteActionResult.Success,
            canSend = true
        )
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = FakeMemoryGateway(MemoryCleanupResult.Success),
            remoteSenderGateway = ManageRemoteAutomationUseCase(remoteGateway),
            geminiAccountSwitchGateway = accountGateway
        )

        val result = useCase.switchGeminiAccount(
            email = "jjoajjoajjoa31@gmail.com",
            alias = "계정 2",
            mode = AutomationMode.SENDER
        )

        assertTrue(result is MaintenanceResult.Success)
        assertEquals(
            "송신·수신 기기의 Gemini 계정을 '계정 2'(으)로 전환했습니다.",
            (result as MaintenanceResult.Success).message
        )
        assertEquals(1, accountGateway.callCount)
        assertEquals(1, remoteGateway.switchAccountCount)
        assertEquals("jjoajjoajjoa31@gmail.com", remoteGateway.lastSwitchedEmail)
        assertEquals("계정 2", remoteGateway.lastSwitchedAlias)
    }

    @Test
    fun switchGeminiAccount_senderMode_localSuccessAndRemoteFailure_keepsLocalAndReportsPartialFailure() = runBlocking {
        val accountGateway = FakeAccountSwitchGateway(
            SwitchGeminiAccountResult.Success
        )
        val remoteGateway = FakeRemoteGateway(
            switchAccountResult = RemoteActionResult.Failure("수신 기기 연결 시간 초과"),
            canSend = true
        )
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = FakeMemoryGateway(MemoryCleanupResult.Success),
            remoteSenderGateway = ManageRemoteAutomationUseCase(remoteGateway),
            geminiAccountSwitchGateway = accountGateway
        )

        val result = useCase.switchGeminiAccount(
            email = "jjoajjoajjoa31@gmail.com",
            alias = "계정 2",
            mode = AutomationMode.SENDER
        )

        assertTrue(result is MaintenanceResult.Failure)
        assertEquals(
            "송신 기기는 '계정 2'(으)로 전환했으나 수신 기기 전환 실패: 수신 기기 연결 시간 초과",
            (result as MaintenanceResult.Failure).message
        )
        assertEquals(1, accountGateway.callCount)
        assertEquals(1, remoteGateway.switchAccountCount)
    }

    @Test
    fun switchGeminiAccount_senderMode_bothFail_returnsCombinedFailureMessage() = runBlocking {
        val accountGateway = FakeAccountSwitchGateway(
            SwitchGeminiAccountResult.AccessibilityUnavailable
        )
        val remoteGateway = FakeRemoteGateway(
            switchAccountResult = RemoteActionResult.Failure("수신 기기와 먼저 페어링해 주세요."),
            canSend = false
        )
        val useCase = AppMaintenanceUseCase(
            memoryCleanupGateway = FakeMemoryGateway(MemoryCleanupResult.Success),
            remoteSenderGateway = ManageRemoteAutomationUseCase(remoteGateway),
            geminiAccountSwitchGateway = accountGateway
        )

        val result = useCase.switchGeminiAccount(
            email = "jjoajjoajjoa31@gmail.com",
            alias = "계정 2",
            mode = AutomationMode.SENDER
        )

        assertTrue(result is MaintenanceResult.Failure)
        assertEquals(
            "송신·수신 기기 계정 전환 실패 (송신: 접근성 서비스가 켜져 있지 않습니다. / 수신: 연결된 수신 기기를 찾지 못했습니다.)",
            (result as MaintenanceResult.Failure).message
        )
    }

    private class FakeDexWindowArranger(val result: DexWindowArrangeResult) : DexWindowArranger {
        var callCount = 0
        override suspend fun arrangeWindow(): DexWindowArrangeResult {
            callCount++
            return result
        }
    }

    private class FakeMemoryGateway(val result: MemoryCleanupResult) : MemoryCleanupGateway {
        var callCount = 0
        override suspend fun cleanMemory(): MemoryCleanupResult {
            callCount++
            return result
        }
    }

    private class FakeAccountSwitchGateway(
        val result: SwitchGeminiAccountResult
    ) : GeminiAccountSwitchGateway {
        var callCount = 0
        var lastReturnToHostApp: Boolean? = null
        override suspend fun switchAccount(
            email: String,
            alias: String,
            returnToHostApp: Boolean
        ): SwitchGeminiAccountResult {
            callCount++
            lastReturnToHostApp = returnToHostApp
            return result
        }
    }

    private class FakeRemoteGateway(
        var cleanMemoryResult: RemoteActionResult = RemoteActionResult.Success,
        var switchAccountResult: RemoteActionResult = RemoteActionResult.Success,
        canSend: Boolean = true
    ) : RemoteAutomationGateway {
        var cleanCount = 0
        var switchAccountCount = 0
        var lastSwitchedEmail: String = ""
        var lastSwitchedAlias: String = ""
        private val _status = MutableStateFlow(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = if (canSend) "Test Device" else "",
                isPaired = canSend
            )
        )
        override val status: StateFlow<RemoteAutomationStatus> = _status

        override fun selectMode(mode: AutomationMode) = Unit
        override suspend fun disconnect(): RemoteActionResult = RemoteActionResult.Success
        override suspend fun send(request: RemoteAutomationRequest) = Unit
        override fun updateRepeatCount(requestId: String, repeatCount: Int) = Unit
        override fun forceStop(requestId: String?) = Unit

        override suspend fun cleanMemory(): RemoteActionResult {
            cleanCount++
            return cleanMemoryResult
        }

        override suspend fun switchGeminiAccount(email: String, alias: String): RemoteActionResult {
            switchAccountCount++
            lastSwitchedEmail = email
            lastSwitchedAlias = alias
            return switchAccountResult
        }
    }
}

