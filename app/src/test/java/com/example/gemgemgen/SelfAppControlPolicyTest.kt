// 역할: 자기 앱 닫기 및 숨기기 제어 정책 판단을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.domain.AutomationExecutionPolicy
import com.example.gemgemgen.automation.domain.SelfAppControlBlockReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfAppControlPolicyTest {
    @Test
    fun canClose_whenIdleWithoutRequiringAccessibility() {
        assertTrue(
            AutomationExecutionPolicy.canCloseSelfApp(
                isAutomationRunning = false,
                isClosingInProgress = false
            )
        )
        assertNull(
            AutomationExecutionPolicy.selfAppBlockReason(
                isAutomationRunning = false,
                isClosingInProgress = false
            )
        )
    }

    @Test
    fun blockReason_prefersAutomationRunningFirst() {
        assertEquals(
            SelfAppControlBlockReason.AutomationRunning,
            AutomationExecutionPolicy.selfAppBlockReason(
                isAutomationRunning = true,
                isClosingInProgress = true
            )
        )
    }

    @Test
    fun blockReason_coversEachCondition() {
        assertEquals(
            SelfAppControlBlockReason.AlreadyInProgress,
            AutomationExecutionPolicy.selfAppBlockReason(
                isAutomationRunning = false,
                isClosingInProgress = true
            )
        )
        assertFalse(
            AutomationExecutionPolicy.canCloseSelfApp(
                isAutomationRunning = false,
                isClosingInProgress = true
            )
        )
    }
}
