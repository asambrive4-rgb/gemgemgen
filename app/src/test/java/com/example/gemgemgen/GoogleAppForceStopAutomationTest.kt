// 역할: Google 앱 상세 설정 화면 강제 중지, App Info 하단 바 오클릭 방지 및 다이얼로그 컨텍스트 기반 노드 매칭, 직전 포커스 재검증·실행 후 시각 기반 쿨다운 설정 창 닫기 및 삼성 DeX 창 닫기 식별자·경계 매칭 로직을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.android.ForceStopCandidateNode
import com.example.gemgemgen.automation.android.ForceStopCloseSettingsAction
import com.example.gemgemgen.automation.android.ForceStopCloseSettingsPolicy
import com.example.gemgemgen.automation.android.ForceStopNodeLabels
import com.example.gemgemgen.automation.android.ForceStopNodeMatcher
import com.example.gemgemgen.automation.android.GoogleAppForceStopAutomation
import com.example.gemgemgen.automation.android.WindowRect
import com.example.gemgemgen.automation.android.isTopRightCaptionCloseBounds
import com.example.gemgemgen.automation.usecase.MemoryCleanupResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        assertFalse(labels.confirmDialogButtonIds.contains("com.android.settings:id/button1"))
        assertTrue(labels.confirmDialogCandidates.containsAll(listOf("강제 중지", "강제 종료", "확인", "Force stop", "OK")))
    }

    @Test
    fun forceStopNodeMatcher_oneUiAppInfoBottomBar_selectsForceStopAndNeverConfirmsOpenOrForceStop() {
        val bottomBarNodes = listOf(
            ForceStopCandidateNode(
                viewId = "com.android.settings:id/button1",
                label = "열기",
                isButtonLike = true,
                isInAppInfoActionBar = true
            ),
            ForceStopCandidateNode(
                viewId = "com.android.settings:id/button2",
                label = "사용 중지",
                isButtonLike = true,
                isInAppInfoActionBar = true
            ),
            ForceStopCandidateNode(
                viewId = "com.android.settings:id/button3",
                label = "강제 중지",
                isButtonLike = true,
                isInAppInfoActionBar = true
            )
        )

        assertEquals(2, ForceStopNodeMatcher.selectForceStopCandidateIndex(bottomBarNodes, labels))
        assertNull(ForceStopNodeMatcher.selectConfirmDialogCandidateIndex(bottomBarNodes, labels))
    }

    @Test
    fun forceStopNodeMatcher_oneUiAppInfoAndDialogVisible_separatesForceStopAndConfirmButtons() {
        val combinedNodes = listOf(
            ForceStopCandidateNode(
                viewId = "com.android.settings:id/button1",
                label = "열기",
                isButtonLike = true,
                isInAppInfoActionBar = true
            ),
            ForceStopCandidateNode(
                viewId = "com.android.settings:id/button2",
                label = "사용 중지",
                isButtonLike = true,
                isInAppInfoActionBar = true
            ),
            ForceStopCandidateNode(
                viewId = "com.android.settings:id/button3",
                label = "강제 중지",
                isButtonLike = true,
                isInAppInfoActionBar = true
            ),
            ForceStopCandidateNode(
                viewId = "com.android.settings:id/alertTitle",
                label = "강제 중지",
                isButtonLike = false,
                isInAlertDialog = true
            ),
            ForceStopCandidateNode(
                viewId = "android:id/button2",
                label = "취소",
                isButtonLike = true,
                isInAlertDialog = true
            ),
            ForceStopCandidateNode(
                viewId = "android:id/button1",
                label = "확인",
                isButtonLike = true,
                isInAlertDialog = true
            )
        )

        assertEquals(2, ForceStopNodeMatcher.selectForceStopCandidateIndex(combinedNodes, labels))
        assertEquals(5, ForceStopNodeMatcher.selectConfirmDialogCandidateIndex(combinedNodes, labels))
    }

    @Test
    fun forceStopNodeMatcher_customAlertDialogWithoutStandardId_selectsConfirmAndSkipsCancel() {
        val customDialogNodes = listOf(
            ForceStopCandidateNode(
                viewId = "com.android.settings:id/custom_cancel",
                label = "취소",
                isButtonLike = true,
                isInAlertDialog = true
            ),
            ForceStopCandidateNode(
                viewId = "com.android.settings:id/custom_confirm",
                label = "강제 중지",
                isButtonLike = true,
                isInAlertDialog = true
            )
        )

        assertEquals(1, ForceStopNodeMatcher.selectConfirmDialogCandidateIndex(customDialogNodes, labels))
    }

    @Test
    fun forceStopNodeMatcher_otherLocaleAlertDialog_matchesStandardPositiveIdInsideDialog() {
        val otherLocaleDialogNodes = listOf(
            ForceStopCandidateNode(
                viewId = "android:id/button2",
                label = "キャンセル",
                isButtonLike = true,
                isInAlertDialog = true
            ),
            ForceStopCandidateNode(
                viewId = "android:id/button1",
                label = "強制停止",
                isButtonLike = true,
                isInAlertDialog = true
            )
        )

        assertEquals(1, ForceStopNodeMatcher.selectConfirmDialogCandidateIndex(otherLocaleDialogNodes, labels))
    }

    @Test
    fun forceStopNodeMatcher_idOnlySafety_rejectsUnrelatedVisibleLabelAndAcceptsBlankOrForceStop() {
        val unrelatedNode = listOf(
            ForceStopCandidateNode(
                viewId = "com.android.settings:id/right_button",
                label = "열기",
                isButtonLike = true
            )
        )
        val blankIdNode = listOf(
            ForceStopCandidateNode(
                viewId = "com.android.settings:id/right_button",
                label = "",
                isButtonLike = true
            )
        )
        val forceStopIdNode = listOf(
            ForceStopCandidateNode(
                viewId = "com.android.settings:id/right_button",
                label = "강제 중지",
                isButtonLike = true
            )
        )

        assertNull(ForceStopNodeMatcher.selectForceStopCandidateIndex(unrelatedNode, labels))
        assertEquals(0, ForceStopNodeMatcher.selectForceStopCandidateIndex(blankIdNode, labels))
        assertEquals(0, ForceStopNodeMatcher.selectForceStopCandidateIndex(forceStopIdNode, labels))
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

    @Test
    fun closeSettingsLoop_skipsPerformBackWhenFocusMovesToHostBeforeBack() = runBlocking {
        var now = 1_000L
        var backCalls = 0
        var packageChecks = 0
        val packageSequence = listOf("com.android.settings", "com.example.gemgemgen")

        val automation = GoogleAppForceStopAutomation(
            rootProvider = { null },
            allRootsProvider = { emptyList() },
            currentPackageProvider = {
                packageSequence.getOrElse(packageChecks++) { "com.example.gemgemgen" }
            },
            performBack = {
                backCalls += 1
                true
            },
            launchDetails = { true },
            labels = labels,
            waitForNextCheck = { waitMs -> now += minOf(waitMs, 50L) },
            settleDelay = { waitMs -> now += waitMs },
            uptimeMillisProvider = { now }
        )

        val result = automation.closeSettingsLoop(phaseStartedAtMillis = now)

        assertEquals(MemoryCleanupResult.Success, result)
        assertEquals(0, backCalls)
    }

    @Test
    fun closeSettingsLoop_stampsCooldownAfterSlowPerformBackSoSecondBackWaitsFullCooldown() = runBlocking {
        var now = 1_000L
        var allRootsCalls = 0
        val backTimestamps = mutableListOf<Long>()
        var currentPkg: String? = "com.android.settings"

        val automation = GoogleAppForceStopAutomation(
            rootProvider = { null },
            allRootsProvider = {
                allRootsCalls += 1
                now += 150L
                emptyList()
            },
            currentPackageProvider = { currentPkg },
            performBack = {
                backTimestamps += now
                now += 100L
                if (backTimestamps.size == 2) {
                    currentPkg = null
                }
                true
            },
            launchDetails = { true },
            labels = labels,
            waitForNextCheck = { waitMs -> now += minOf(waitMs, 50L) },
            settleDelay = { waitMs -> now += waitMs },
            uptimeMillisProvider = { now }
        )

        val result = automation.closeSettingsLoop(phaseStartedAtMillis = now)

        assertEquals(MemoryCleanupResult.Success, result)
        assertEquals(2, backTimestamps.size)
        val firstBackCompletedAt = backTimestamps[0] + 100L
        assertTrue(
            "Expected second back (${backTimestamps[1]}) to wait full cooldown (${ForceStopCloseSettingsPolicy.CLOSE_ACTION_COOLDOWN_MS}ms) after first back completed ($firstBackCompletedAt)",
            backTimestamps[1] - firstBackCompletedAt >= ForceStopCloseSettingsPolicy.CLOSE_ACTION_COOLDOWN_MS
        )
        // 1회차 뒤로가기 스냅샷 + 2회차 뒤로가기 스냅샷 + 종료 완료 확인 스냅샷 (쿨다운 중 16회 웨이크업에서는 0회 호출)
        assertEquals(3, allRootsCalls)
    }

    @Test
    fun closeSettingsLoop_singleBackCloseAndReturn_succeedsWithSingleAllRootsSnapshot() = runBlocking {
        var now = 1_000L
        var allRootsCalls = 0
        var backCalls = 0
        var currentPkg: String? = "com.android.settings"

        val automation = GoogleAppForceStopAutomation(
            rootProvider = { null },
            allRootsProvider = {
                allRootsCalls += 1
                emptyList()
            },
            currentPackageProvider = { currentPkg },
            performBack = {
                backCalls += 1
                currentPkg = null
                true
            },
            launchDetails = { true },
            labels = labels,
            waitForNextCheck = { waitMs -> now += minOf(waitMs, 50L) },
            settleDelay = { waitMs -> now += waitMs },
            uptimeMillisProvider = { now }
        )

        val result = automation.closeSettingsLoop(phaseStartedAtMillis = now)

        assertEquals(MemoryCleanupResult.Success, result)
        assertEquals(1, backCalls)
        assertEquals(2, allRootsCalls)
    }
}
