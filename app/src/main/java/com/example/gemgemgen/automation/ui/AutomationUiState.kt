// 역할: 자동화 메인 화면의 프롬프트 편집, 실험(연금술) 모드·프리셋 상태, 실행 및 종료 후 시작 예약 상태, 다중 제미나이 계정 사용량 한도·자동화 후 반영 수렴 추적·추천 전환 확인/진행 상태 및 모달 가시성, CoT 디버깅 지침 및 설정 모달, 일반 모드 피어 계정 전환 상태, 송신 기기 대기 계정 전환 상태·일시 알림(Snackbar), 상용구·카테고리 목록 및 직행 수정 대상, 추천 후보, 자동/예약 메모리 정리 등 UI 상태를 정의합니다.
package com.example.gemgemgen.automation.ui

import com.example.gemgemgen.automation.domain.AutomationExecutionPolicy
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.domain.CotDebugPromptConfig
import com.example.gemgemgen.automation.domain.GeminiAutoMemoryCleanupPolicy
import com.example.gemgemgen.automation.domain.PromptExperimentItem
import com.example.gemgemgen.automation.domain.PromptExperimentPolicy
import com.example.gemgemgen.automation.domain.PromptExperimentPreset
import com.example.gemgemgen.automation.domain.PromptParagraphRange
import com.example.gemgemgen.automation.domain.RepeatCountParser
import com.example.gemgemgen.automation.domain.DexWindowArrangeBlockReason
import com.example.gemgemgen.automation.domain.VariationPromptConfig
import com.example.gemgemgen.automation.domain.WildcardTokenAutocomplete
import com.example.gemgemgen.core.AppDefaults
import com.example.gemgemgen.environment.domain.EnvironmentSetupInfo
import com.example.gemgemgen.environment.domain.EnvironmentStatus
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.remote.domain.RemoteAutomationStatus
import com.example.gemgemgen.usage.domain.GeminiAccountUsageEntry
import com.example.gemgemgen.usage.domain.GeminiQuotaExhaustionReason
import com.example.gemgemgen.usage.domain.MultiGeminiUsageState

data class AutomationUiState(
    val promptTemplate: String = "",
    val editor: PromptEditorUiState = PromptEditorUiState(promptTemplate = promptTemplate),
    val selectedTargetApp: AutomationTargetApp = AutomationTargetApp.GEMINI,
    val flowImageCount: Int = AppDefaults.DEFAULT_FLOW_IMAGE_COUNT,
    val repeatCountText: String = AppDefaults.DEFAULT_REPEAT_COUNT.toString(),
    val environmentStatus: EnvironmentStatus = EnvironmentStatus(),
    val environmentSetupInfo: EnvironmentSetupInfo = EnvironmentSetupInfo(),
    val automationState: AutomationRunState = AutomationRunState.Idle,
    val automationMode: AutomationMode = AutomationMode.NORMAL,
    val remoteAutomationStatus: RemoteAutomationStatus = RemoteAutomationStatus(),
    val showSettings: Boolean = false,
    val isDisconnectingRemote: Boolean = false,
    val isRetryingRemote: Boolean = false,
    val remoteDisconnectMessage: String = "",
    val remoteFeedbackIsError: Boolean = false,
    val maintenanceState: MaintenanceState = MaintenanceState(),
    /** 프롬프트 실험(연금술) 모드 활성화 여부 */
    val isExperimentMode: Boolean = false,
    /** 등록된 프롬프트 실험 프리셋(세트) 목록 */
    val experimentPresets: List<PromptExperimentPreset> = listOf(PromptExperimentPolicy.defaultPreset()),
    /** 현재 선택된 실험 프리셋(세트) ID */
    val activeExperimentPresetId: String = PromptExperimentPolicy.DEFAULT_PRESET_ID,
    /** 현재 실험 모드에서 선택된 실험 항목(번호) ID (단일 선택, 미선택 시 null) */
    val selectedExperimentItemId: String? = null,
    /** 실험(연금술) 프리셋 및 항목 관리 다이얼로그 표시 여부 */
    val showExperimentDialog: Boolean = false,
    /** 등록된 프롬프트 상용구(스니펫) 목록 */
    val promptSnippets: List<com.example.gemgemgen.automation.domain.PromptSnippet> = emptyList(),
    /** 등록된 프롬프트 상용구 카테고리 이름 및 순서 목록 */
    val promptSnippetCategories: List<String> = emptyList(),
    /** 상용구(텍스트 대치) 관리 다이얼로그 표시 여부 */
    val showPromptSnippetDialog: Boolean = false,
    /** 자동완성 칩 롱프레스 등으로 상용구 수정 폼을 곧바로 열 때 대상 상용구 ID */
    val initialEditingSnippetId: String? = null,
    val promptInstructionConfig: com.example.gemgemgen.automation.domain.PromptInstructionConfig =
        com.example.gemgemgen.automation.domain.PromptInstructionConfig.DEFAULT,
    val showInstructionConfigDialog: Boolean = false,
    val instructionConfigDialogInitialTab: com.example.gemgemgen.automation.domain.InstructionTab =
        com.example.gemgemgen.automation.domain.InstructionTab.TOP,
    val variationPromptConfig: VariationPromptConfig = VariationPromptConfig.DEFAULT,
    val variationAutomationState: AutomationRunState = AutomationRunState.Idle,
    val cotDebugPromptConfig: CotDebugPromptConfig = CotDebugPromptConfig.DEFAULT,
    val showAiToolPromptConfigDialog: Boolean = false,
    val aiToolPromptConfigDialogInitialTab: AiToolPromptTab = AiToolPromptTab.VARIATION,
    val isCopyingCot: Boolean = false,
    val isStartScheduled: Boolean = false,
    val isPreStartCleanupInProgress: Boolean = false,
    val isMemoryCleanupScheduled: Boolean = false,
    val autoMemoryCleanupEnabled: Boolean = AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_ENABLED,
    val autoMemoryCleanupThresholdText: String = AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_THRESHOLD.toString(),
    val cumulativeGeminiGenerationCount: Int = 0,
    val requiresGeminiMemoryCleanupAfterFailure: Boolean = false,
    /** 다중 계정(5개 이상) Google AI Pro 제미나이 사용량 모니터링 상태 */
    val multiGeminiUsageState: MultiGeminiUsageState = MultiGeminiUsageState(),
    /** 자동화 종료 후 서버 반영 지연 수렴을 추적(폴링) 중인 계정 ID 집합 */
    val pendingPostRunSyncAccountIds: Set<String> = emptySet(),
    /** 다중 계정 사용량 수직 목록 모달 다이얼로그 표시 여부 */
    val showMultiGeminiUsageDialog: Boolean = false,
    /** 요약 바 추천 전환 캡슐 탭 시 확인 팝업으로 띄울 추천 계정 ID */
    val confirmingRecommendedSwitchAccountId: String? = null,
    /** 현재 전환 작업이 진행 중인 Gemini 계정 ID */
    val switchingGeminiAccountId: String? = null,
    /** 현재 진행 중인 전환이 요약 바 추천 전환 캡슐에서 시작됐는지 여부 */
    val isSwitchingFromRecommendation: Boolean = false,
    /** 일반(NORMAL) 모드에서 상대 기기 원격 Gemini 계정 전환 명령 진행 여부 */
    val isNormalPeerAccountSwitching: Boolean = false,
    /** 일반(NORMAL) 모드에서 현재 원격 전환 요청 중인 계정 ID */
    val normalPeerSwitchingAccountId: String? = null,
    /** 송신(SENDER) 모드에서 수신 기기 선행(예약) 생성을 시작한 뒤 송신 기기가 나중에 따라 전환할 수 있는 대기 계정 정보 */
    val pendingSenderAccountSwitch: PendingSenderAccountSwitch? = null,
    /** 화면 또는 모달 내부에 한 번 표시할 스낵바 안내 메시지 */
    val snackbarMessage: AutomationSnackbarMessage? = null,
    /**
     * =========================================================================================
     * [주의: 사용자 명시적 요구 기능 - 임의 삭제 절대 금지]
     * - 기능: 자동화 시작 시 사용자의 원본 프롬프트 템플릿을 시스템 클립보드에 1회 백업할지 여부
     * =========================================================================================
     */
    val copyPromptOnStart: Boolean = true,
    /** 태블릿 가로 화면 등 Gemini 사이드바가 열려 있는 상태에서 자동화를 진행할지 여부 (기본값 OFF) */
    val geminiSidebarOpenMode: Boolean = AppDefaults.DEFAULT_GEMINI_SIDEBAR_OPEN_MODE
) {
    val initialEditingSnippet: com.example.gemgemgen.automation.domain.PromptSnippet?
        get() = initialEditingSnippetId?.let { targetId ->
            promptSnippets.firstOrNull { it.id == targetId }
        }

    val activeExperimentPreset: PromptExperimentPreset
        get() = experimentPresets.firstOrNull { it.id == activeExperimentPresetId }
            ?: experimentPresets.firstOrNull()
            ?: PromptExperimentPolicy.defaultPreset()

    val selectedExperimentItem: PromptExperimentItem?
        get() = activeExperimentPreset.items.firstOrNull { it.id == selectedExperimentItemId }

    val hasExperimentTagInPrompt: Boolean
        get() = PromptExperimentPolicy.hasExperimentTag(promptTemplate)

    val experimentBlockReason: String?
        get() = PromptExperimentPolicy.validateExperimentReady(
            isExperimentMode = isExperimentMode,
            promptTemplate = promptTemplate,
            selectedItem = selectedExperimentItem
        )

    val hasPromptTemplate: Boolean
        get() = promptTemplate.isNotBlank()

    val isRunning: Boolean
        get() = automationState is AutomationRunState.Running

    val canRun: Boolean
        get() = AutomationExecutionPolicy.canRun(
            mode = automationMode,
            environmentStatus = environmentStatus,
            targetApp = selectedTargetApp,
            promptTemplate = promptTemplate,
            isRunning = isRunning,
            remoteAutomationStatus = remoteAutomationStatus,
            isVariationRunning = isVariationRunning,
            isMaintenanceBusy = isMaintenanceBusy,
            isExperimentMode = isExperimentMode,
            selectedExperimentItem = selectedExperimentItem
        )

    val isVariationRunning: Boolean
        get() = variationAutomationState is AutomationRunState.Running

    val canCopyCot: Boolean
        get() = automationMode != AutomationMode.RECEIVER &&
            !isCopyingCot &&
            !isVariationRunning &&
            !isMaintenanceBusy &&
            (automationMode == AutomationMode.SENDER || !isRunning)

    val canRunVariation: Boolean
        get() = AutomationExecutionPolicy.canRunVariation(
            mode = automationMode,
            environmentStatus = environmentStatus,
            isRunning = isRunning,
            isMaintenanceBusy = isMaintenanceBusy,
            isVariationRunning = isVariationRunning
        )

    val canInteractWithVariation: Boolean
        get() = AutomationExecutionPolicy.canInteractWithVariation(
            mode = automationMode,
            isRunning = isRunning,
            isMaintenanceBusy = isMaintenanceBusy,
            isVariationRunning = isVariationRunning
        )

    val variationUnavailableReason: String?
        get() = AutomationExecutionPolicy.variationUnavailableReason(
            mode = automationMode,
            environmentStatus = environmentStatus,
            isRunning = isRunning,
            isMaintenanceBusy = isMaintenanceBusy,
            isVariationRunning = isVariationRunning
        )

    val isMaintenanceBusy: Boolean
        get() = maintenanceState.isBusy

    val maintenanceMessage: String
        get() = maintenanceState.message

    val dexWindowArrangeBlockReason: DexWindowArrangeBlockReason?
        get() = AutomationExecutionPolicy.dexWindowArrangeBlockReason(
            mode = automationMode,
            environmentStatus = environmentStatus,
            isAutomationRunning = isRunning || isVariationRunning,
            isMaintenanceBusy = isMaintenanceBusy
        )

    val canArrangeDexWindow: Boolean
        get() = dexWindowArrangeBlockReason == null

    val canCleanMemory: Boolean
        get() = AutomationExecutionPolicy.canCleanMemory(
            mode = automationMode,
            environmentStatus = environmentStatus,
            remoteAutomationStatus = remoteAutomationStatus,
            isMaintenanceBusy = isMaintenanceBusy
        )

    val canSwitchGeminiAccount: Boolean
        get() = AutomationExecutionPolicy.canSwitchGeminiAccount(
            mode = automationMode,
            environmentStatus = environmentStatus,
            remoteAutomationStatus = remoteAutomationStatus,
            isRunning = isRunning,
            isVariationRunning = isVariationRunning,
            isMaintenanceBusy = isMaintenanceBusy
        )

    val isRecommendedSwitchSupportedMode: Boolean
        get() = automationMode == AutomationMode.SENDER || automationMode == AutomationMode.NORMAL

    val confirmingRecommendedSwitchEntry: GeminiAccountUsageEntry?
        get() = confirmingRecommendedSwitchAccountId?.let { targetId ->
            multiGeminiUsageState.accounts.firstOrNull { it.profile.id == targetId }
        }

    val switchingRecommendedAccountId: String?
        get() = if (isSwitchingFromRecommendation) switchingGeminiAccountId else null

    val switchGeminiAccountUnavailableReason: String?
        get() = if (canSwitchGeminiAccount) {
            null
        } else {
            AutomationUiText.geminiAccountSwitchUnavailableMessage(this)
        }

    fun reserveAccountBlockReason(
        exhaustionReason: GeminiQuotaExhaustionReason?,
        isStartInProgress: Boolean = false
    ): String? = AutomationExecutionPolicy.reservePreGenerationUnavailableReason(
        mode = automationMode,
        targetApp = selectedTargetApp,
        remoteAutomationStatus = remoteAutomationStatus,
        promptTemplate = promptTemplate,
        isRunning = isRunning,
        isVariationRunning = isVariationRunning,
        isMaintenanceBusy = isMaintenanceBusy,
        isStartInProgress = isStartInProgress,
        isExperimentMode = isExperimentMode,
        selectedExperimentItem = selectedExperimentItem,
        exhaustionReason = exhaustionReason
    )

    fun reserveAccountBlockReason(
        entry: GeminiAccountUsageEntry,
        nowMillis: Long,
        isStartInProgress: Boolean = false
    ): String? = reserveAccountBlockReason(
        exhaustionReason = entry.quotaExhaustionReason(nowMillis),
        isStartInProgress = isStartInProgress
    )

    fun switchAndStartAccountBlockReason(
        exhaustionReason: GeminiQuotaExhaustionReason?,
        isStartInProgress: Boolean = false
    ): String? = AutomationExecutionPolicy.switchAndStartAutomationUnavailableReason(
        mode = automationMode,
        environmentStatus = environmentStatus,
        targetApp = selectedTargetApp,
        remoteAutomationStatus = remoteAutomationStatus,
        promptTemplate = promptTemplate,
        isRunning = isRunning,
        isVariationRunning = isVariationRunning,
        isMaintenanceBusy = isMaintenanceBusy,
        isStartInProgress = isStartInProgress,
        isExperimentMode = isExperimentMode,
        selectedExperimentItem = selectedExperimentItem,
        exhaustionReason = exhaustionReason
    )

    fun switchAndStartAccountBlockReason(
        entry: GeminiAccountUsageEntry,
        nowMillis: Long,
        isStartInProgress: Boolean = false
    ): String? = switchAndStartAccountBlockReason(
        exhaustionReason = entry.quotaExhaustionReason(nowMillis),
        isStartInProgress = isStartInProgress
    )

    val senderLocalSwitchUnavailableReason: String?
        get() = AutomationExecutionPolicy.senderLocalSwitchUnavailableReason(
            mode = automationMode,
            environmentStatus = environmentStatus,
            isVariationRunning = isVariationRunning,
            isMaintenanceBusy = isMaintenanceBusy
        )

    val canSwitchPendingSenderAccount: Boolean
        get() = pendingSenderAccountSwitch != null && senderLocalSwitchUnavailableReason == null

    val isNormalPeerConnected: Boolean
        get() = remoteAutomationStatus.canSwitchNormalPeerAccount

    val autoMemoryCleanupThreshold: Int
        get() = RepeatCountParser.parse(
            autoMemoryCleanupThresholdText.ifBlank {
                AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_THRESHOLD.toString()
            }
        )

    val shouldAutoCleanMemoryBeforeStart: Boolean
        get() = GeminiAutoMemoryCleanupPolicy.shouldCleanBeforeStart(
            autoMemoryCleanupEnabled = autoMemoryCleanupEnabled,
            targetApp = selectedTargetApp,
            cumulativeCount = cumulativeGeminiGenerationCount,
            nextRunCount = RepeatCountParser.parse(repeatCountText),
            threshold = autoMemoryCleanupThreshold,
            requiresCleanupAfterFailure = requiresGeminiMemoryCleanupAfterFailure
        )

    val hasMemoryCleanupOnScheduledStart: Boolean
        get() {
            val runCount = RepeatCountParser.parse(repeatCountText)
            return GeminiAutoMemoryCleanupPolicy.hasCleanupOnScheduledStart(
                isMemoryCleanupScheduled = isMemoryCleanupScheduled,
                isRunning = isRunning,
                autoMemoryCleanupEnabled = autoMemoryCleanupEnabled,
                targetApp = selectedTargetApp,
                isPreStartCleanupInProgress = isPreStartCleanupInProgress,
                cumulativeCount = cumulativeGeminiGenerationCount,
                currentRunCount = runCount,
                nextRunCount = runCount,
                threshold = autoMemoryCleanupThreshold
            )
        }

    val isRepresentativePendingUsageSync: Boolean
        get() {
            val repId = multiGeminiUsageState.representativeAccount?.profile?.id ?: return false
            return repId in pendingPostRunSyncAccountIds
        }
}

data class MaintenanceState(
    val isBusy: Boolean = false,
    val message: String = ""
)

data class PendingSenderAccountSwitch(
    val accountId: String,
    val email: String,
    val alias: String
) {
    val displayLabel: String
        get() = alias.trim().ifBlank { email.trim().ifBlank { "예약 계정" } }
}

data class AutomationSnackbarMessage(
    val id: Long,
    val text: String
)
