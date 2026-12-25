// 역할: 자동화 화면과 플로팅 바에 표시되는 상태 메시지, 예약·송신 단독 계정 전환 안내 문구 및 버튼 문구를 제공합니다.
package com.example.gemgemgen.automation.ui

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.PromptParagraphMessageKey
import com.example.gemgemgen.automation.domain.DexWindowArrangeBlockReason
import com.example.gemgemgen.automation.domain.AutomationMode

object AutomationUiText {
    const val DEX_WINDOW_ARRANGE_STARTING_TEXT: String = "DeX 창 정렬 중..."
    const val DEX_WINDOW_ARRANGE_CANCELED_TEXT: String = "DeX 창 정렬을 취소했습니다."
    const val MEMORY_CLEANUP_SCHEDULED_TEXT: String = "자동화 종료 후 메모리 정리가 예약되었습니다."
    const val MEMORY_CLEANUP_SCHEDULE_CANCELED_TEXT: String = "메모리 정리 예약이 취소되었습니다."
    const val START_SCHEDULE_EMPTY_PROMPT_TEXT: String = "프롬프트가 비어 있어 시작 예약을 취소했습니다."
    const val START_SCHEDULE_CANCELED_TEXT: String = "조건이 충족되지 않아 시작 예약을 취소했습니다."

    fun paragraphMessage(key: PromptParagraphMessageKey): String {
        return when (key) {
            PromptParagraphMessageKey.None -> ""
            PromptParagraphMessageKey.Selected ->
                "문단이 선택되었습니다. 가져오기 또는 삭제키를 사용하세요."
            PromptParagraphMessageKey.EmptyParagraph ->
                "빈 줄은 선택할 수 없습니다. 텍스트가 있는 문단을 터치하세요."
            PromptParagraphMessageKey.SelectFirst ->
                "먼저 바꿀 문단을 선택하세요."
            PromptParagraphMessageKey.EmptyClipboard ->
                "클립보드가 비어 있어 선택한 문단을 바꾸지 않았습니다."
        }
    }

    fun statusText(automationState: AutomationRunState): String {
        return when (automationState) {
            AutomationRunState.Idle -> "자동화 대기 중"
            is AutomationRunState.Running -> automationState.step
            AutomationRunState.Success -> "자동화 성공"
            AutomationRunState.Stopped -> "자동화 중지"
            is AutomationRunState.Failure -> "자동화 실패: ${automationState.message}"
        }
    }

    fun memoryCleanupStartingText(mode: AutomationMode = AutomationMode.NORMAL): String {
        return if (mode == AutomationMode.SENDER) "수신 기기 메모리 정리 중..." else "메모리 정리 중..."
    }

    fun memoryCleanupCanceledText(mode: AutomationMode = AutomationMode.NORMAL): String {
        return if (mode == AutomationMode.SENDER) "수신 기기 메모리 정리를 취소했습니다." else "메모리 정리를 취소했습니다."
    }

    fun memoryCleanupUnavailableMessage(state: AutomationUiState): String {
        return when {
            state.isMaintenanceBusy -> "유지보수 작업이 이미 진행 중입니다."
            state.automationMode == AutomationMode.SENDER && !state.remoteAutomationStatus.canSend ->
                "연결된 수신 기기를 찾지 못했습니다."
            state.automationMode == AutomationMode.RECEIVER ->
                "수신 모드에서는 메모리를 직접 정리할 수 없습니다."
            !state.environmentStatus.isAccessibilityServiceEnabled ->
                "접근성 서비스를 먼저 켜주세요."
            else -> "메모리 정리를 지금 실행할 수 없습니다."
        }
    }

    fun dexWindowArrangeUnavailableMessage(state: AutomationUiState): String {
        return dexWindowArrangeUnavailableMessage(state.dexWindowArrangeBlockReason)
    }

    fun dexWindowArrangeUnavailableMessage(reason: DexWindowArrangeBlockReason?): String {
        return when (reason) {
            DexWindowArrangeBlockReason.AccessibilityUnavailable ->
                "접근성 서비스를 먼저 켜주세요."
            DexWindowArrangeBlockReason.LocalAutomationRunning ->
                "자동화 중에는 창을 정렬할 수 없습니다."
            DexWindowArrangeBlockReason.AlreadyInProgress ->
                "유지보수 작업이 이미 진행 중입니다."
            null -> "DeX 창 정렬을 지금 실행할 수 없습니다."
        }
    }

    fun geminiAccountSwitchStartingText(
        aliasOrEmail: String,
        mode: AutomationMode = AutomationMode.NORMAL
    ): String {
        val label = aliasOrEmail.trim().ifBlank { "선택한 계정" }
        return if (mode == AutomationMode.SENDER) {
            "송신·수신 기기 Gemini 계정을 '$label'(으)로 전환 중..."
        } else {
            "Gemini 계정을 '$label'(으)로 전환 중..."
        }
    }

    fun geminiAccountSwitchCanceledText(
        mode: AutomationMode = AutomationMode.NORMAL
    ): String {
        return if (mode == AutomationMode.SENDER) {
            "송신·수신 기기 Gemini 계정 전환을 취소했습니다."
        } else {
            "Gemini 계정 전환을 취소했습니다."
        }
    }

    fun geminiAccountSwitchUnavailableMessage(state: AutomationUiState): String {
        return when {
            state.isRunning || state.isVariationRunning ->
                "자동화 실행 중에는 Gemini 계정을 전환할 수 없습니다."
            state.isMaintenanceBusy ->
                "유지보수 작업이 이미 진행 중입니다."
            !state.environmentStatus.isGeminiInstalled ->
                "Gemini 앱이 설치되어 있지 않습니다."
            !state.environmentStatus.isAccessibilityServiceEnabled ->
                "접근성 서비스를 먼저 켜주세요."
            state.automationMode == AutomationMode.SENDER && !state.remoteAutomationStatus.canSend ->
                "연결된 수신 기기를 찾지 못했습니다."
            else -> "Gemini 계정 전환을 지금 실행할 수 없습니다."
        }
    }

    fun senderLocalAccountSwitchStartingText(aliasOrEmail: String): String {
        val label = aliasOrEmail.trim().ifBlank { "선택한 계정" }
        return "송신 기기 Gemini 계정을 '$label'(으)로 전환 중..."
    }

    fun senderLocalAccountSwitchCanceledText(): String =
        "송신 기기 Gemini 계정 전환을 취소했습니다."

    fun receiverAccountSwitchPreparingText(aliasOrEmail: String): String {
        val label = aliasOrEmail.trim().ifBlank { "선택한 계정" }
        return "수신 기기 계정을 '$label'(으)로 전환 중"
    }

    fun geminiAccountSwitchPreparingText(
        aliasOrEmail: String,
        mode: AutomationMode
    ): String {
        val label = aliasOrEmail.trim().ifBlank { "선택한 계정" }
        return if (mode == AutomationMode.SENDER) {
            "송신·수신 기기 계정을 '$label'(으)로 전환 중"
        } else {
            "계정을 '$label'(으)로 전환 중"
        }
    }

    fun senderLocalAccountSwitchUnavailableMessage(state: AutomationUiState): String =
        state.senderLocalSwitchUnavailableReason
            ?: "송신 기기 Gemini 계정 전환을 지금 실행할 수 없습니다."
}
