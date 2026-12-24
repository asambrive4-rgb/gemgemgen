// 역할: 제미나이 자동화 시작 전·예약 시 자동 메모리 정리 정책(기본 임계치 60, 안전 상한 110, 실패 후 연쇄 킬 방어)의 경계값을 검증합니다.
package com.example.gemgemgen.automation.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiAutoMemoryCleanupPolicyTest {

    @Test
    fun constants_matchLatestReportRecommendations() {
        assertEquals(60, GeminiAutoMemoryCleanupPolicy.DEFAULT_THRESHOLD)
        assertEquals(110, GeminiAutoMemoryCleanupPolicy.LOOKAHEAD_SAFETY_CEILING)
    }

    @Test
    fun shouldCleanBeforeStart_fortyRunSessions_cleansEveryTwoSessions() {
        assertFalse(
            GeminiAutoMemoryCleanupPolicy.shouldCleanBeforeStart(
                autoMemoryCleanupEnabled = true,
                targetApp = AutomationTargetApp.GEMINI,
                cumulativeCount = 0,
                nextRunCount = 40,
                threshold = 60,
                requiresCleanupAfterFailure = false
            )
        )
        assertFalse(
            GeminiAutoMemoryCleanupPolicy.shouldCleanBeforeStart(
                autoMemoryCleanupEnabled = true,
                targetApp = AutomationTargetApp.GEMINI,
                cumulativeCount = 40,
                nextRunCount = 40,
                threshold = 60,
                requiresCleanupAfterFailure = false
            )
        )
        assertTrue(
            GeminiAutoMemoryCleanupPolicy.shouldCleanBeforeStart(
                autoMemoryCleanupEnabled = true,
                targetApp = AutomationTargetApp.GEMINI,
                cumulativeCount = 80,
                nextRunCount = 40,
                threshold = 60,
                requiresCleanupAfterFailure = false
            )
        )
    }

    @Test
    fun shouldCleanBeforeStart_lookaheadCeiling_triggersOnlyWhenCumulativePositive() {
        assertTrue(
            GeminiAutoMemoryCleanupPolicy.shouldCleanBeforeStart(
                autoMemoryCleanupEnabled = true,
                targetApp = AutomationTargetApp.GEMINI,
                cumulativeCount = 50,
                nextRunCount = 60,
                threshold = 60,
                requiresCleanupAfterFailure = false
            )
        )
        assertFalse(
            GeminiAutoMemoryCleanupPolicy.shouldCleanBeforeStart(
                autoMemoryCleanupEnabled = true,
                targetApp = AutomationTargetApp.GEMINI,
                cumulativeCount = 55,
                nextRunCount = 40,
                threshold = 60,
                requiresCleanupAfterFailure = false
            )
        )
        assertFalse(
            GeminiAutoMemoryCleanupPolicy.shouldCleanBeforeStart(
                autoMemoryCleanupEnabled = true,
                targetApp = AutomationTargetApp.GEMINI,
                cumulativeCount = 0,
                nextRunCount = 150,
                threshold = 60,
                requiresCleanupAfterFailure = false
            )
        )
    }

    @Test
    fun shouldCleanBeforeStart_requiresCleanupAfterFailure_forcesOnlyWhenEnabledGemini() {
        assertTrue(
            GeminiAutoMemoryCleanupPolicy.shouldCleanBeforeStart(
                autoMemoryCleanupEnabled = true,
                targetApp = AutomationTargetApp.GEMINI,
                cumulativeCount = 0,
                nextRunCount = 1,
                threshold = 60,
                requiresCleanupAfterFailure = true
            )
        )
        assertFalse(
            GeminiAutoMemoryCleanupPolicy.shouldCleanBeforeStart(
                autoMemoryCleanupEnabled = false,
                targetApp = AutomationTargetApp.GEMINI,
                cumulativeCount = 0,
                nextRunCount = 1,
                threshold = 60,
                requiresCleanupAfterFailure = true
            )
        )
        assertFalse(
            GeminiAutoMemoryCleanupPolicy.shouldCleanBeforeStart(
                autoMemoryCleanupEnabled = true,
                targetApp = AutomationTargetApp.CHATGPT,
                cumulativeCount = 0,
                nextRunCount = 1,
                threshold = 60,
                requiresCleanupAfterFailure = true
            )
        )
    }

    @Test
    fun hasCleanupOnScheduledStart_respectsManualSchedulePreStartResetAndLookahead() {
        assertTrue(
            GeminiAutoMemoryCleanupPolicy.hasCleanupOnScheduledStart(
                isMemoryCleanupScheduled = true,
                isRunning = true,
                autoMemoryCleanupEnabled = false,
                targetApp = AutomationTargetApp.CHATGPT,
                isPreStartCleanupInProgress = false,
                cumulativeCount = 0,
                currentRunCount = 1,
                nextRunCount = 1,
                threshold = 60
            )
        )
        assertFalse(
            GeminiAutoMemoryCleanupPolicy.hasCleanupOnScheduledStart(
                isMemoryCleanupScheduled = false,
                isRunning = true,
                autoMemoryCleanupEnabled = true,
                targetApp = AutomationTargetApp.GEMINI,
                isPreStartCleanupInProgress = true,
                cumulativeCount = 60,
                currentRunCount = 10,
                nextRunCount = 10,
                threshold = 60
            )
        )
        assertTrue(
            GeminiAutoMemoryCleanupPolicy.hasCleanupOnScheduledStart(
                isMemoryCleanupScheduled = false,
                isRunning = true,
                autoMemoryCleanupEnabled = true,
                targetApp = AutomationTargetApp.GEMINI,
                isPreStartCleanupInProgress = false,
                cumulativeCount = 40,
                currentRunCount = 20,
                nextRunCount = 20,
                threshold = 60
            )
        )
        assertTrue(
            GeminiAutoMemoryCleanupPolicy.hasCleanupOnScheduledStart(
                isMemoryCleanupScheduled = false,
                isRunning = true,
                autoMemoryCleanupEnabled = true,
                targetApp = AutomationTargetApp.GEMINI,
                isPreStartCleanupInProgress = false,
                cumulativeCount = 0,
                currentRunCount = 55,
                nextRunCount = 55,
                threshold = 60
            )
        )
    }
}
