// 역할: Google 앱 상세 설정 화면 강제 중지, 확인 다이얼로그 및 삼성 DeX 창 닫기 식별자·경계 매칭 로직을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.android.ForceStopNodeLabels
import com.example.gemgemgen.automation.android.WindowRect
import com.example.gemgemgen.automation.android.isTopRightCaptionCloseBounds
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
}
