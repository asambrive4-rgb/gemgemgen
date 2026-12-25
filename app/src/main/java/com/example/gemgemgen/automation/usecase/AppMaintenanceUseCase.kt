// 역할: DeX 창 정렬, 모드별 로컬·원격 메모리 정리 및 제미나이 구글 계정 자동 전환(일반 모드 피어 원격 전환 포함) 오케스트레이션을 수행하는 유스케이스입니다.
package com.example.gemgemgen.automation.usecase

import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.RemoteActionResult
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

sealed interface DexWindowArrangeResult {
    data class Success(val alreadyAligned: Boolean = false) : DexWindowArrangeResult
    data object AccessibilityUnavailable : DexWindowArrangeResult
    data object WindowNotFound : DexWindowArrangeResult
    data object NotFreeform : DexWindowArrangeResult
    data class Failure(val message: String) : DexWindowArrangeResult
}

fun interface DexWindowArranger {
    suspend fun arrangeWindow(): DexWindowArrangeResult
}

sealed interface MemoryCleanupResult {
    data object Success : MemoryCleanupResult
    data object AccessibilityUnavailable : MemoryCleanupResult
    data object InProgress : MemoryCleanupResult
    data class Failure(val message: String) : MemoryCleanupResult
}

fun interface MemoryCleanupGateway {
    suspend fun cleanMemory(): MemoryCleanupResult
}

sealed interface SwitchGeminiAccountResult {
    data object Success : SwitchGeminiAccountResult
    data object AccessibilityUnavailable : SwitchGeminiAccountResult
    data object InProgress : SwitchGeminiAccountResult
    data class Failure(val message: String) : SwitchGeminiAccountResult
}

fun interface GeminiAccountSwitchGateway {
    suspend fun switchAccount(
        email: String,
        alias: String,
        returnToHostApp: Boolean
    ): SwitchGeminiAccountResult
}

sealed interface MaintenanceResult {
    val displayMessage: String
    data class Success(val message: String = "") : MaintenanceResult {
        override val displayMessage: String get() = message
    }
    data object Unavailable : MaintenanceResult {
        override val displayMessage: String get() = "접근성 서비스가 켜져 있지 않습니다."
    }
    data class Failure(val message: String) : MaintenanceResult {
        override val displayMessage: String get() = message
    }
}

class AppMaintenanceUseCase(
    private val dexWindowArranger: DexWindowArranger = DexWindowArranger { DexWindowArrangeResult.AccessibilityUnavailable },
    private val memoryCleanupGateway: MemoryCleanupGateway = MemoryCleanupGateway { MemoryCleanupResult.AccessibilityUnavailable },
    private val geminiAccountSwitchGateway: GeminiAccountSwitchGateway = GeminiAccountSwitchGateway { _, _, _ ->
        SwitchGeminiAccountResult.AccessibilityUnavailable
    },
    private val remoteSenderGateway: RemoteAutomationSenderGateway? = null
) {
    suspend fun arrangeDexWindow(): MaintenanceResult = when (val result = dexWindowArranger.arrangeWindow()) {
        is DexWindowArrangeResult.Success -> MaintenanceResult.Success(
            if (result.alreadyAligned) "이미 지정된 위치에 정렬되어 있습니다." else "DeX 창을 지정된 위치로 정렬했습니다."
        )
        DexWindowArrangeResult.AccessibilityUnavailable -> MaintenanceResult.Unavailable
        DexWindowArrangeResult.WindowNotFound -> MaintenanceResult.Failure("현재 앱 창 영역을 찾지 못했습니다.")
        DexWindowArrangeResult.NotFreeform -> MaintenanceResult.Failure("DeX 자유형 창 모드에서만 사용할 수 있습니다.")
        is DexWindowArrangeResult.Failure -> MaintenanceResult.Failure("창 정렬 실패: ${result.message}")
    }

    suspend fun cleanMemory(
        mode: AutomationMode = AutomationMode.NORMAL
    ): MaintenanceResult = when (mode) {
        AutomationMode.SENDER -> cleanRemoteMemory()
        AutomationMode.NORMAL,
        AutomationMode.RECEIVER -> cleanLocalMemory()
    }

    suspend fun cleanLocalMemory(): MaintenanceResult =
        when (val result = memoryCleanupGateway.cleanMemory()) {
            MemoryCleanupResult.Success -> MaintenanceResult.Success("메모리 정리를 완료했습니다.")
            MemoryCleanupResult.AccessibilityUnavailable -> MaintenanceResult.Unavailable
            MemoryCleanupResult.InProgress -> MaintenanceResult.Failure("메모리 정리가 이미 진행 중입니다.")
            is MemoryCleanupResult.Failure -> MaintenanceResult.Failure("메모리 정리 실패: ${result.message}")
        }

    suspend fun cleanRemoteMemory(): MaintenanceResult =
        if (remoteSenderGateway != null) {
            when (val result = remoteSenderGateway.cleanMemory()) {
                RemoteActionResult.Success -> MaintenanceResult.Success("수신 기기 메모리를 정리했습니다.")
                is RemoteActionResult.Failure -> MaintenanceResult.Failure(result.message)
            }
        } else {
            MaintenanceResult.Failure("원격 메모리 정리를 수행할 수 없습니다.")
        }

    suspend fun switchGeminiAccount(
        email: String,
        alias: String,
        mode: AutomationMode = AutomationMode.NORMAL
    ): MaintenanceResult {
        val displayLabel = alias.trim().ifBlank { email.trim().ifBlank { "선택한 계정" } }
        return when (mode) {
            AutomationMode.NORMAL -> switchLocalGeminiAccount(
                email = email,
                alias = alias,
                returnToHostApp = true
            )
            AutomationMode.RECEIVER -> {
                // 취지: 수신 모드(RECEIVER) 기기(예: S25 FE 보조 기기)에서는 계정 전환 완료 후 GemGemGen으로 복귀하지 않고
                // Gemini 앱 화면에 그대로 잔류시킵니다. 이를 통해 사용자가 보조 기기 화면을 직접 보며
                // 실제로 제미나이 앱에서 대상 Google 계정으로 정상 전환되었는지 육안으로 즉시 확인할 수 있습니다.
                switchLocalGeminiAccount(
                    email = email,
                    alias = alias,
                    returnToHostApp = false
                )
            }
            AutomationMode.SENDER -> coroutineScope {
                val remoteDeferred = async {
                    switchRemoteGeminiAccount(email = email, alias = alias)
                }
                val localResult = switchLocalGeminiAccount(
                    email = email,
                    alias = alias,
                    returnToHostApp = true
                )
                val remoteResult = remoteDeferred.await()
                combineSenderSwitchResults(
                    displayLabel = displayLabel,
                    localResult = localResult,
                    remoteResult = remoteResult
                )
            }
        }
    }

    suspend fun switchLocalGeminiAccount(
        email: String,
        alias: String,
        returnToHostApp: Boolean = true
    ): MaintenanceResult {
        val displayLabel = alias.trim().ifBlank { email.trim().ifBlank { "선택한 계정" } }
        return when (val result = geminiAccountSwitchGateway.switchAccount(email, alias, returnToHostApp)) {
            SwitchGeminiAccountResult.Success ->
                MaintenanceResult.Success("Gemini 계정을 '$displayLabel'(으)로 전환했습니다.")
            SwitchGeminiAccountResult.AccessibilityUnavailable ->
                MaintenanceResult.Unavailable
            SwitchGeminiAccountResult.InProgress ->
                MaintenanceResult.Failure("Gemini 계정 전환이 이미 진행 중입니다.")
            is SwitchGeminiAccountResult.Failure ->
                MaintenanceResult.Failure("Gemini 계정 전환 실패: ${result.message}")
        }
    }

    suspend fun switchRemoteGeminiAccount(
        email: String,
        alias: String
    ): MaintenanceResult {
        val displayLabel = alias.trim().ifBlank { email.trim().ifBlank { "선택한 계정" } }
        return if (remoteSenderGateway != null) {
            when (val result = remoteSenderGateway.switchGeminiAccount(email = email, alias = alias)) {
                RemoteActionResult.Success ->
                    MaintenanceResult.Success("수신 기기 Gemini 계정을 '$displayLabel'(으)로 전환했습니다.")
                is RemoteActionResult.Failure ->
                    MaintenanceResult.Failure(result.message)
            }
        } else {
            MaintenanceResult.Failure("원격 계정 전환을 수행할 수 없습니다.")
        }
    }

    suspend fun switchNormalPeerGeminiAccount(
        email: String,
        alias: String
    ): MaintenanceResult {
        val displayLabel = alias.trim().ifBlank { email.trim().ifBlank { "선택한 계정" } }
        return if (remoteSenderGateway != null) {
            when (val result = remoteSenderGateway.switchNormalPeerGeminiAccount(email = email, alias = alias)) {
                RemoteActionResult.Success ->
                    MaintenanceResult.Success("상대 기기 Gemini 계정을 '$displayLabel'(으)로 전환했습니다.")
                is RemoteActionResult.Failure ->
                    MaintenanceResult.Failure(result.message)
            }
        } else {
            MaintenanceResult.Failure("원격 계정 전환을 수행할 수 없습니다.")
        }
    }

    private fun combineSenderSwitchResults(
        displayLabel: String,
        localResult: MaintenanceResult,
        remoteResult: MaintenanceResult
    ): MaintenanceResult {
        val localSuccess = localResult is MaintenanceResult.Success
        val remoteSuccess = remoteResult is MaintenanceResult.Success
        return when {
            localSuccess && remoteSuccess ->
                MaintenanceResult.Success("송신·수신 기기의 Gemini 계정을 '$displayLabel'(으)로 전환했습니다.")
            localSuccess && !remoteSuccess ->
                MaintenanceResult.Failure(
                    "송신 기기는 '$displayLabel'(으)로 전환했으나 수신 기기 전환 실패: ${remoteResult.displayMessage}"
                )
            !localSuccess && remoteSuccess ->
                MaintenanceResult.Failure(
                    "수신 기기는 '$displayLabel'(으)로 전환했으나 송신 기기 전환 실패: ${localResult.displayMessage}"
                )
            else ->
                MaintenanceResult.Failure(
                    "송신·수신 기기 계정 전환 실패 (송신: ${localResult.displayMessage} / 수신: ${remoteResult.displayMessage})"
                )
        }
    }
}
