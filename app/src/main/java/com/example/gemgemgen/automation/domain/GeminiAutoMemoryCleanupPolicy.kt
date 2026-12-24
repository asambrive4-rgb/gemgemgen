// 역할: 제미나이 자동화 시작 전·예약 시 자동 메모리 정리 발동 조건(임계치, 예상 누적 안전 상한, 비정상 실패 후 연쇄 킬 방어)을 판정하는 순수 도메인 정책입니다.
package com.example.gemgemgen.automation.domain

import com.example.gemgemgen.core.AppDefaults

object GeminiAutoMemoryCleanupPolicy {
    const val DEFAULT_THRESHOLD: Int = AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_THRESHOLD
    const val LOOKAHEAD_SAFETY_CEILING: Int = 110

    fun shouldCleanBeforeStart(
        autoMemoryCleanupEnabled: Boolean,
        targetApp: AutomationTargetApp,
        cumulativeCount: Int,
        nextRunCount: Int,
        threshold: Int,
        requiresCleanupAfterFailure: Boolean
    ): Boolean {
        if (!autoMemoryCleanupEnabled || targetApp != AutomationTargetApp.GEMINI) {
            return false
        }
        if (requiresCleanupAfterFailure) {
            return true
        }
        val safeCumulative = cumulativeCount.coerceAtLeast(0)
        val safeNextRun = nextRunCount.coerceAtLeast(0)
        val safeThreshold = threshold.coerceAtLeast(1)
        if (safeCumulative >= safeThreshold) {
            return true
        }
        return safeCumulative > 0 && safeCumulative + safeNextRun >= LOOKAHEAD_SAFETY_CEILING
    }

    fun hasCleanupOnScheduledStart(
        isMemoryCleanupScheduled: Boolean,
        isRunning: Boolean,
        autoMemoryCleanupEnabled: Boolean,
        targetApp: AutomationTargetApp,
        isPreStartCleanupInProgress: Boolean,
        cumulativeCount: Int,
        currentRunCount: Int,
        nextRunCount: Int,
        threshold: Int
    ): Boolean {
        if (isMemoryCleanupScheduled) {
            return true
        }
        if (!isRunning || !autoMemoryCleanupEnabled || targetApp != AutomationTargetApp.GEMINI) {
            return false
        }
        val projectedCumulativeAfterCurrentRun =
            (if (isPreStartCleanupInProgress) 0 else cumulativeCount.coerceAtLeast(0)) +
                currentRunCount.coerceAtLeast(0)
        return shouldCleanBeforeStart(
            autoMemoryCleanupEnabled = true,
            targetApp = AutomationTargetApp.GEMINI,
            cumulativeCount = projectedCumulativeAfterCurrentRun,
            nextRunCount = nextRunCount,
            threshold = threshold,
            requiresCleanupAfterFailure = false
        )
    }
}
