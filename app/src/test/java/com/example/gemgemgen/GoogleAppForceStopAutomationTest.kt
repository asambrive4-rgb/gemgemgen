// 역할: Google 앱 상세 설정 화면 강제 중지, 확인 다이얼로그, 쿨다운 기반 설정 창 닫기 정책 및 삼성 DeX 창 닫기 식별자·경계 매칭 로직을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.android.ForceStopCloseSettingsAction
import com.example.gemgemgen.automation.android.ForceStopCloseSettingsPolicy
import com.example.gemgemgen.automation.android.ForceStopNodeLabels
import com.example.gemgemgen.automation.android.WindowRect
import com.example.gemgemgen.automation.android.isTopRightCaptionCloseBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleAppForceStopAutomationTest {
    private val labels = ForceStopNodeLabels()

    @Test
    fun forceStopNodeLabels_containsExpectedButtonIdsAndCandidates() {
        assertTrue(labels.forceStopButtonIds.contains("com.android.settings:id/forcestop_button"))
        assertTrue(labels.forceStopButtonIds.contains("com.android.settings:id/button2_negative"))
        assertTrue(labels.forceStopButtonIds.contains("com.android.settings:id/force_stop_button"))
        assertTrue(labels.forceStopButtonCandidates.containsAll(listOf("강제 중지", "강제 종료", "Force stop")))
    }

    @Test
    fun forceStopNodeLabels_containsExpectedConfirmDialogIdsAndCandidates() {
        assertTrue(labels.confirmDialogButtonIds.contains("android:id/button1"))
        assertTrue(labels.confirmDialogButtonIds.contains("com.android.settings:id/button1"))
        assertTrue(labels.confirmDialogCandidates.containsAll(listOf("강제 중지", "강제 종료", "확인", "Force stop", "OK")))
    }

    @Test
    fun forceStopNodeLabels_containsExpectedWindowCloseIdsAndCandidates() {
        assertTrue(labels.windowCloseButtonIds.contains("com.android.systemui:id/close_window"))
        assertTrue(labels.windowCloseButtonIds.contains("android:id/close_window"))
        assertTrue(labels.windowCloseButtonCandidates.containsAll(listOf("창 닫기", "Close window", "닫기", "Close")))
    }

    @Test
    fun isTopRightCaptionCloseBounds_matchesSettingsTopRightAndRejectsOtherWindows() {
        val settingsWindow = WindowRect(left = 600, top = 120, right = 1600, bottom = 1120)
        val settingsCaptionClose = WindowRect(left = 1540, top = 80, right = 1592, bottom = 124)
        val otherWindowClose = WindowRect(left = 440, top = 80, right = 492, bottom = 124)
        val settingsLeftButton = WindowRect(left = 610, top = 80, right = 660, bottom = 124)

        assertTrue(isTopRightCaptionCloseBounds(settingsCaptionClose, settingsWindow))
        assertFalse(isTopRightCaptionCloseBounds(otherWindowClose, settingsWindow))
        assertFalse(isTopRightCaptionCloseBounds(settingsLeftButton, settingsWindow))
    }

    @Test
    fun closeSettingsPolicy_returnsCompletedImmediatelyEvenDuringCooldown() {
        val action = ForceStopCloseSettingsPolicy.decide(
            isSettingsVisible = false,
            isSettingsFocused = false,
            hasWindowCloseNode = true,
            windowCloseCount = 0,
            backCount = 1,
            lastCloseActionAtMillis = 1_000L,
            unfocusedCloseStartedAtMillis = 0L,
            nowMillis = 1_050L
        )
        assertEquals(ForceStopCloseSettingsAction.Completed, action)
    }

    @Test
    fun closeSettingsPolicy_blocksRapidBackAndWindowCloseDuringCooldown() {
        val backCooldownAction = ForceStopCloseSettingsPolicy.decide(
            isSettingsVisible = true,
            isSettingsFocused = true,
            hasWindowCloseNode = false,
            windowCloseCount = 0,
            backCount = 1,
            lastCloseActionAtMillis = 1_000L,
            unfocusedCloseStartedAtMillis = 0L,
            nowMillis = 1_000L + ForceStopCloseSettingsPolicy.CLOSE_ACTION_COOLDOWN_MS - 1L
        )
        val windowCloseCooldownAction = ForceStopCloseSettingsPolicy.decide(
            isSettingsVisible = true,
            isSettingsFocused = true,
            hasWindowCloseNode = true,
            windowCloseCount = 1,
            backCount = 0,
            lastCloseActionAtMillis = 1_000L,
            unfocusedCloseStartedAtMillis = 0L,
            nowMillis = 1_100L
        )

        assertEquals(ForceStopCloseSettingsAction.WaitCooldown, backCooldownAction)
        assertEquals(ForceStopCloseSettingsAction.WaitCooldown, windowCloseCooldownAction)
    }

    @Test
    fun closeSettingsPolicy_allowsNextBackAfterCooldownAndGivesUpAfterMaxBacks() {
        val nextBackAction = ForceStopCloseSettingsPolicy.decide(
            isSettingsVisible = true,
            isSettingsFocused = true,
            hasWindowCloseNode = false,
            windowCloseCount = 0,
            backCount = 1,
            lastCloseActionAtMillis = 1_000L,
            unfocusedCloseStartedAtMillis = 0L,
            nowMillis = 1_000L + ForceStopCloseSettingsPolicy.CLOSE_ACTION_COOLDOWN_MS
        )
        val maxBackDuringCooldown = ForceStopCloseSettingsPolicy.decide(
            isSettingsVisible = true,
            isSettingsFocused = true,
            hasWindowCloseNode = false,
            windowCloseCount = 0,
            backCount = ForceStopCloseSettingsPolicy.MAX_SETTINGS_BACKS,
            lastCloseActionAtMillis = 1_000L,
            unfocusedCloseStartedAtMillis = 0L,
            nowMillis = 1_200L
        )
        val maxBackAfterCooldown = ForceStopCloseSettingsPolicy.decide(
            isSettingsVisible = true,
            isSettingsFocused = true,
            hasWindowCloseNode = false,
            windowCloseCount = 0,
            backCount = ForceStopCloseSettingsPolicy.MAX_SETTINGS_BACKS,
            lastCloseActionAtMillis = 1_000L,
            unfocusedCloseStartedAtMillis = 0L,
            nowMillis = 1_000L + ForceStopCloseSettingsPolicy.CLOSE_ACTION_COOLDOWN_MS
        )

        assertEquals(ForceStopCloseSettingsAction.PerformBack, nextBackAction)
        assertEquals(ForceStopCloseSettingsAction.WaitCooldown, maxBackDuringCooldown)
        assertEquals(ForceStopCloseSettingsAction.GiveUpAsSuccess, maxBackAfterCooldown)
    }

    @Test
    fun closeSettingsPolicy_waitsUnfocusedDurationBeforeGivingUpAsSuccess() {
        val initialUnfocused = ForceStopCloseSettingsPolicy.decide(
            isSettingsVisible = true,
            isSettingsFocused = false,
            hasWindowCloseNode = false,
            windowCloseCount = 0,
            backCount = 0,
            lastCloseActionAtMillis = 0L,
            unfocusedCloseStartedAtMillis = 0L,
            nowMillis = 2_000L
        )
        val stillWaiting = ForceStopCloseSettingsPolicy.decide(
            isSettingsVisible = true,
            isSettingsFocused = false,
            hasWindowCloseNode = false,
            windowCloseCount = 0,
            backCount = 0,
            lastCloseActionAtMillis = 0L,
            unfocusedCloseStartedAtMillis = 2_000L,
            nowMillis = 2_000L + ForceStopCloseSettingsPolicy.UNFOCUSED_CLOSE_WAIT_MS - 1L
        )
        val giveUp = ForceStopCloseSettingsPolicy.decide(
            isSettingsVisible = true,
            isSettingsFocused = false,
            hasWindowCloseNode = false,
            windowCloseCount = 0,
            backCount = 0,
            lastCloseActionAtMillis = 0L,
            unfocusedCloseStartedAtMillis = 2_000L,
            nowMillis = 2_000L + ForceStopCloseSettingsPolicy.UNFOCUSED_CLOSE_WAIT_MS
        )

        assertEquals(ForceStopCloseSettingsAction.WaitUnfocused, initialUnfocused)
        assertEquals(ForceStopCloseSettingsAction.WaitUnfocused, stillWaiting)
        assertEquals(ForceStopCloseSettingsAction.GiveUpAsSuccess, giveUp)
    }

    @Test
    fun closeSettingsPolicy_remainingCooldownMillis_returnsRemainingOrZero() {
        assertEquals(0L, ForceStopCloseSettingsPolicy.remainingCooldownMillis(0L, 500L))
        assertEquals(
            250L,
            ForceStopCloseSettingsPolicy.remainingCooldownMillis(
                lastCloseActionAtMillis = 1_000L,
                nowMillis = 1_000L + ForceStopCloseSettingsPolicy.CLOSE_ACTION_COOLDOWN_MS - 250L
            )
        )
        assertEquals(
            0L,
            ForceStopCloseSettingsPolicy.remainingCooldownMillis(
                lastCloseActionAtMillis = 1_000L,
                nowMillis = 1_000L + ForceStopCloseSettingsPolicy.CLOSE_ACTION_COOLDOWN_MS
            )
        )
    }
}
