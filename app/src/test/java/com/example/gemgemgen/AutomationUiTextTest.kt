// 역할: 자동화 화면의 안내 문구, 예약·송신 단독 계정 전환 안내 메시지 변환 로직을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.DexWindowArrangeBlockReason
import com.example.gemgemgen.automation.ui.AutomationUiState
import com.example.gemgemgen.automation.ui.AutomationUiText
import com.example.gemgemgen.environment.domain.EnvironmentStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationUiTextTest {
    @Test
    fun statusText_showsStoppedState() {
        assertEquals(
            "자동화 중지",
            AutomationUiText.statusText(AutomationRunState.Stopped)
        )
    }

    @Test
    fun dexWindowArrangeUnavailableMessages_mapBlockReasons() {
        assertEquals(
            "접근성 서비스를 먼저 켜주세요.",
            AutomationUiText.dexWindowArrangeUnavailableMessage(
                DexWindowArrangeBlockReason.AccessibilityUnavailable
            )
        )
        assertEquals(
            "자동화 중에는 창을 정렬할 수 없습니다.",
            AutomationUiText.dexWindowArrangeUnavailableMessage(
                DexWindowArrangeBlockReason.LocalAutomationRunning
            )
        )
        assertEquals(
            "유지보수 작업이 이미 진행 중입니다.",
            AutomationUiText.dexWindowArrangeUnavailableMessage(
                DexWindowArrangeBlockReason.AlreadyInProgress
            )
        )
    }

    @Test
    fun unavailableMessages_withUiState_blocksWhenVariationIsRunning() {
        val runningState = AutomationUiState(
            environmentStatus = EnvironmentStatus(
                isAccessibilityServiceEnabled = true,
                isGeminiInstalled = true
            ),
            variationAutomationState = AutomationRunState.Running("변주 중")
        )
        assertEquals(
            "자동화 중에는 창을 정렬할 수 없습니다.",
            AutomationUiText.dexWindowArrangeUnavailableMessage(runningState)
        )
    }

    @Test
    fun memoryCleanupScheduled_messagesIncludeScheduleKeywords() {
        assertTrue(
            AutomationUiText.MEMORY_CLEANUP_SCHEDULED_TEXT.contains("예약")
        )
        assertTrue(
            AutomationUiText.MEMORY_CLEANUP_SCHEDULE_CANCELED_TEXT.contains("취소")
        )
    }

    @Test
    fun senderLocalAndReceiverPrepareTexts_formatAliasAndBlockReason() {
        assertEquals(
            "송신 기기 Gemini 계정을 '서브2'(으)로 전환 중...",
            AutomationUiText.senderLocalAccountSwitchStartingText("서브2")
        )
        assertEquals(
            "송신 기기 Gemini 계정 전환을 취소했습니다.",
            AutomationUiText.senderLocalAccountSwitchCanceledText()
        )
        assertEquals(
            "수신 기기 계정을 '서브2'(으)로 전환 중",
            AutomationUiText.receiverAccountSwitchPreparingText("서브2")
        )
        assertEquals(
            "접근성 서비스를 먼저 켜주세요.",
            AutomationUiText.senderLocalAccountSwitchUnavailableMessage(
                AutomationUiState(
                    automationMode = AutomationMode.SENDER,
                    environmentStatus = EnvironmentStatus(
                        isGeminiInstalled = true,
                        isAccessibilityServiceEnabled = false
                    )
                )
            )
        )
    }
}
