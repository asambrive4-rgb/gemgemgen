// 역할: 순수 Kotlin GeminiScreenClassifier(6개 상태 및 임시 채팅 최우선 분리), GeminiPromptActionPlanner, GeminiNegativeInvariants, GeminiToolbarRegionPolicy 및 Tier 2 ID 독립 오버레이 폴백 정책을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.android.GeminiBlockingOverlayCandidate
import com.example.gemgemgen.automation.android.GeminiBlockingOverlayPolicy
import com.example.gemgemgen.automation.android.GeminiInputRecoveryPlan
import com.example.gemgemgen.automation.android.GeminiNegativeInvariants
import com.example.gemgemgen.automation.android.GeminiNewChatPlan
import com.example.gemgemgen.automation.android.GeminiPromptActionPlanner
import com.example.gemgemgen.automation.android.GeminiScreenClassifier
import com.example.gemgemgen.automation.android.GeminiScreenObservation
import com.example.gemgemgen.automation.android.GeminiScreenState
import com.example.gemgemgen.automation.android.GeminiToolbarRegionPolicy
import com.example.gemgemgen.automation.android.NodeBounds
import com.example.gemgemgen.automation.usecase.NewChatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiScreenPolicyTest {

    private val regularEmptyObservation = GeminiScreenObservation(
        hasZeroStateContainer = true,
        hasToolbarTempChatButton = true,
        hasInputNode = true,
        hasEmptyInputNode = true
    )

    @Test
    fun screenClassifier_prioritizesOverlaySidebarAndTemporaryChatOverZeroState() {
        assertEquals(
            GeminiScreenState.BlockingOverlay,
            GeminiScreenClassifier.classify(
                regularEmptyObservation.copy(
                    hasBlockingOverlay = true,
                    isSidebarOpen = true,
                    hasActiveTempChatBanner = true
                )
            )
        )
        assertEquals(
            GeminiScreenState.SidebarOpen,
            GeminiScreenClassifier.classify(
                regularEmptyObservation.copy(
                    isSidebarOpen = true,
                    hasActiveTempChatBanner = true
                )
            )
        )
        assertEquals(
            GeminiScreenState.TemporaryChat,
            GeminiScreenClassifier.classify(
                regularEmptyObservation.copy(hasActiveTempChatBanner = true)
            )
        )
        assertEquals(
            GeminiScreenState.RegularEmptyZeroState,
            GeminiScreenClassifier.classify(regularEmptyObservation)
        )
        assertEquals(
            GeminiScreenState.ActiveThread(isGenerating = false),
            GeminiScreenClassifier.classify(
                GeminiScreenObservation(
                    hasToolbarNewChatButton = true,
                    hasInputNode = true
                )
            )
        )
        assertEquals(
            GeminiScreenState.ActiveThread(isGenerating = true),
            GeminiScreenClassifier.classify(
                GeminiScreenObservation(
                    hasToolbarNewChatButton = true,
                    hasStopButton = true
                )
            )
        )
        assertEquals(
            GeminiScreenState.UnknownOrLoading,
            GeminiScreenClassifier.classify(GeminiScreenObservation.EMPTY)
        )
    }

    @Test
    fun promptActionPlanner_plansEveryStateModeAndSidebarCombination() {
        val allStates = listOf(
            GeminiScreenState.BlockingOverlay,
            GeminiScreenState.SidebarOpen,
            GeminiScreenState.TemporaryChat,
            GeminiScreenState.RegularEmptyZeroState,
            GeminiScreenState.ActiveThread(isGenerating = false),
            GeminiScreenState.ActiveThread(isGenerating = true),
            GeminiScreenState.UnknownOrLoading
        )

        // 오버레이는 어떤 모드에서도 해제 후 재분류가 최우선
        for (mode in NewChatMode.entries) {
            for (sidebarMode in listOf(false, true)) {
                assertEquals(
                    GeminiNewChatPlan.DISMISS_OVERLAY_AND_RECLASSIFY,
                    GeminiPromptActionPlanner.planNewChatAction(
                        state = GeminiScreenState.BlockingOverlay,
                        newChatMode = mode,
                        isSidebarOpenModeEnabled = sidebarMode
                    )
                )
            }
        }

        // 사이드바 상시 열림 모드에서는 오버레이 제외 모든 상태에서 사이드바 새 채팅 클릭
        for (state in allStates.filterNot { it == GeminiScreenState.BlockingOverlay }) {
            for (mode in NewChatMode.entries) {
                assertEquals(
                    GeminiNewChatPlan.CLICK_SIDEBAR_NEW_CHAT,
                    GeminiPromptActionPlanner.planNewChatAction(
                        state = state,
                        newChatMode = mode,
                        isSidebarOpenModeEnabled = true
                    )
                )
            }
        }

        // 임시 채팅은 Initial/Subsequent 모두 강제 사이드바 탈출
        assertEquals(
            GeminiNewChatPlan.OPEN_SIDEBAR_AND_NEW_CHAT,
            GeminiPromptActionPlanner.planNewChatAction(GeminiScreenState.TemporaryChat, NewChatMode.Initial, false)
        )
        assertEquals(
            GeminiNewChatPlan.OPEN_SIDEBAR_AND_NEW_CHAT,
            GeminiPromptActionPlanner.planNewChatAction(GeminiScreenState.TemporaryChat, NewChatMode.Subsequent, false)
        )

        // Initial: RegularEmptyZeroState만 생략, 나머지는 사이드바 경로
        assertEquals(
            GeminiNewChatPlan.SKIP_ALREADY_READY,
            GeminiPromptActionPlanner.planNewChatAction(GeminiScreenState.RegularEmptyZeroState, NewChatMode.Initial, false)
        )
        assertEquals(
            GeminiNewChatPlan.OPEN_SIDEBAR_AND_NEW_CHAT,
            GeminiPromptActionPlanner.planNewChatAction(GeminiScreenState.ActiveThread(false), NewChatMode.Initial, false)
        )
        assertEquals(
            GeminiNewChatPlan.OPEN_SIDEBAR_AND_NEW_CHAT,
            GeminiPromptActionPlanner.planNewChatAction(GeminiScreenState.UnknownOrLoading, NewChatMode.Initial, false)
        )

        // Subsequent: ActiveThread는 상단 툴바 우선, ZeroState/Unknown은 전송 직후 레이스 방어 대기/에스컬레이션
        assertEquals(
            GeminiNewChatPlan.CLICK_TOOLBAR_NEW_CHAT_WITH_SIDEBAR_FALLBACK,
            GeminiPromptActionPlanner.planNewChatAction(GeminiScreenState.ActiveThread(false), NewChatMode.Subsequent, false)
        )
        assertEquals(
            GeminiNewChatPlan.CLICK_TOOLBAR_NEW_CHAT_WITH_SIDEBAR_FALLBACK,
            GeminiPromptActionPlanner.planNewChatAction(GeminiScreenState.ActiveThread(true), NewChatMode.Subsequent, false)
        )
        assertEquals(
            GeminiNewChatPlan.WAIT_TOOLBAR_OR_ESCALATE_TO_SIDEBAR,
            GeminiPromptActionPlanner.planNewChatAction(GeminiScreenState.RegularEmptyZeroState, NewChatMode.Subsequent, false)
        )
        assertEquals(
            GeminiNewChatPlan.WAIT_TOOLBAR_OR_ESCALATE_TO_SIDEBAR,
            GeminiPromptActionPlanner.planNewChatAction(GeminiScreenState.UnknownOrLoading, NewChatMode.Subsequent, false)
        )
    }

    @Test
    fun promptActionPlanner_plansInputRecoveryAndToolbarEscalationThreshold() {
        assertEquals(
            GeminiInputRecoveryPlan.DISMISS_OVERLAY,
            GeminiPromptActionPlanner.planInputRecoveryAction(GeminiScreenState.BlockingOverlay, false)
        )
        assertEquals(
            GeminiInputRecoveryPlan.CLICK_SIDEBAR_NEW_CHAT,
            GeminiPromptActionPlanner.planInputRecoveryAction(GeminiScreenState.SidebarOpen, false)
        )
        assertEquals(
            GeminiInputRecoveryPlan.CLICK_SIDEBAR_NEW_CHAT,
            GeminiPromptActionPlanner.planInputRecoveryAction(GeminiScreenState.ActiveThread(false), true)
        )
        assertEquals(
            GeminiInputRecoveryPlan.ESCAPE_VIA_SIDEBAR_NEW_CHAT,
            GeminiPromptActionPlanner.planInputRecoveryAction(GeminiScreenState.TemporaryChat, false)
        )
        assertEquals(
            GeminiInputRecoveryPlan.TRY_TOOLBAR_THEN_SIDEBAR_NEW_CHAT,
            GeminiPromptActionPlanner.planInputRecoveryAction(GeminiScreenState.UnknownOrLoading, false)
        )

        assertFalse(GeminiPromptActionPlanner.shouldEscalateToolbarNewChatToSidebar(3))
        assertTrue(GeminiPromptActionPlanner.shouldEscalateToolbarNewChatToSidebar(4))
        assertTrue(GeminiPromptActionPlanner.shouldEscalateToolbarNewChatToSidebar(7))
    }

    @Test
    fun negativeInvariants_blockForbiddenActionsThreadItemsAndExpandIcons() {
        assertTrue(GeminiNegativeInvariants.isTempChatLabel("새 임시 채팅"))
        assertTrue(GeminiNegativeInvariants.isTempChatLabel("New temporary chat"))
        assertFalse(GeminiNegativeInvariants.isTempChatLabel("새 채팅"))

        assertTrue(GeminiNegativeInvariants.containsActiveTempChatBanner("이 대화는 임시 채팅입니다"))
        assertTrue(GeminiNegativeInvariants.containsActiveTempChatBanner("Temporary chat mode"))
        assertFalse(GeminiNegativeInvariants.containsActiveTempChatBanner("새 채팅"))

        assertTrue(GeminiNegativeInvariants.isForbiddenOverlayActionLabel("지금 업그레이드"))
        assertTrue(GeminiNegativeInvariants.isForbiddenOverlayActionLabel("구독하기"))
        assertTrue(GeminiNegativeInvariants.isForbiddenOverlayActionLabel("무료 체험"))
        assertTrue(GeminiNegativeInvariants.isForbiddenOverlayActionLabel("설정"))
        assertTrue(GeminiNegativeInvariants.isForbiddenOverlayActionLabel("Upgrade now"))
        assertTrue(GeminiNegativeInvariants.isForbiddenOverlayActionLabel("Start free trial"))
        assertTrue(GeminiNegativeInvariants.isForbiddenOverlayActionLabel("Settings"))
        assertTrue(GeminiNegativeInvariants.isForbiddenOverlayActionLabel("새 임시 채팅"))
        assertTrue(GeminiNegativeInvariants.isForbiddenOverlayActionLabel("마이크"))
        assertTrue(GeminiNegativeInvariants.isForbiddenOverlayActionLabel("Stop"))
        assertFalse(GeminiNegativeInvariants.isForbiddenOverlayActionLabel("나중에"))
        assertFalse(GeminiNegativeInvariants.isForbiddenOverlayActionLabel("확인"))
        assertFalse(GeminiNegativeInvariants.isForbiddenOverlayActionLabel("더보기"))

        assertTrue(GeminiNegativeInvariants.isThreadItemViewId("thread_item"))
        assertTrue(GeminiNegativeInvariants.isThreadItemViewId("com.google.android.googlequicksearchbox:id/thread_item"))
        assertFalse(GeminiNegativeInvariants.isThreadItemViewId("com.google.android.googlequicksearchbox:id/new_chat_fab"))

        assertTrue(GeminiNegativeInvariants.isExpandIconViewId("com.google.android.googlequicksearchbox:id/assistant_robin_onboarding_card_expand_icon"))
        assertFalse(GeminiNegativeInvariants.isExpandIconViewId("com.google.android.googlequicksearchbox:id/footer_primary_button"))
    }

    @Test
    fun toolbarRegionPolicy_acceptsTopTwentyPercentBandOnly() {
        val rootBounds = NodeBounds(left = 0, top = 0, right = 1080, bottom = 2000)
        assertTrue(
            GeminiToolbarRegionPolicy.isInsideTopToolbarBand(
                nodeBounds = NodeBounds(left = 800, top = 120, right = 900, bottom = 220),
                rootBounds = rootBounds
            )
        )
        assertTrue(
            GeminiToolbarRegionPolicy.isInsideTopToolbarBand(
                nodeBounds = NodeBounds(left = 800, top = 300, right = 900, bottom = 400),
                rootBounds = rootBounds
            )
        )
        assertFalse(
            GeminiToolbarRegionPolicy.isInsideTopToolbarBand(
                nodeBounds = NodeBounds(left = 800, top = 300, right = 900, bottom = 401),
                rootBounds = rootBounds
            )
        )
        assertFalse(GeminiToolbarRegionPolicy.isInsideTopToolbarBand(null, rootBounds))
    }

    @Test
    fun genericOverlayFallback_selectsSafeBottomButtonsAndBlocksExpandAndPaidCtas() {
        val rootBounds = NodeBounds(left = 0, top = 0, right = 1080, bottom = 2400)
        val paidUpgrade = GeminiBlockingOverlayCandidate(
            text = "업그레이드",
            isClickable = true,
            isEnabled = true,
            bounds = NodeBounds(left = 100, top = 2100, right = 980, bottom = 2250)
        )
        val settingsButton = GeminiBlockingOverlayCandidate(
            text = "설정",
            isClickable = true,
            isEnabled = true,
            bounds = NodeBounds(left = 100, top = 2100, right = 500, bottom = 2250)
        )
        val midExpandMore = GeminiBlockingOverlayCandidate(
            viewId = "com.google.android.googlequicksearchbox:id/future_card_expand_icon",
            contentDescription = "더보기",
            isClickable = true,
            isEnabled = true,
            bounds = NodeBounds(left = 900, top = 1350, right = 1000, bottom = 1450)
        )
        assertNull(
            GeminiBlockingOverlayPolicy.selectGenericFallbackCandidate(
                candidates = listOf(paidUpgrade, settingsButton, midExpandMore),
                rootBounds = rootBounds
            )
        )

        val midMoreWithoutExpandId = GeminiBlockingOverlayCandidate(
            text = "더보기",
            isClickable = true,
            isEnabled = true,
            bounds = NodeBounds(left = 900, top = 1500, right = 1000, bottom = 1600)
        )
        assertNull(
            GeminiBlockingOverlayPolicy.selectGenericFallbackCandidate(
                candidates = listOf(midMoreWithoutExpandId),
                rootBounds = rootBounds
            )
        )

        val footerMore = GeminiBlockingOverlayCandidate(
            text = "더보기",
            isClickable = true,
            isEnabled = true,
            bounds = NodeBounds(left = 100, top = 2050, right = 980, bottom = 2200)
        )
        assertEquals(
            footerMore,
            GeminiBlockingOverlayPolicy.selectGenericFallbackCandidate(
                candidates = listOf(midExpandMore, paidUpgrade, footerMore),
                rootBounds = rootBounds
            )
        )

        val confirmBottom = GeminiBlockingOverlayCandidate(
            text = "확인",
            isClickable = true,
            isEnabled = true,
            bounds = NodeBounds(left = 560, top = 1900, right = 980, bottom = 2050)
        )
        val dismissBottom = GeminiBlockingOverlayCandidate(
            text = "나중에",
            isClickable = true,
            isEnabled = true,
            bounds = NodeBounds(left = 100, top = 1900, right = 520, bottom = 2050)
        )
        assertEquals(
            dismissBottom,
            GeminiBlockingOverlayPolicy.selectGenericFallbackCandidate(
                candidates = listOf(paidUpgrade, confirmBottom, dismissBottom),
                rootBounds = rootBounds
            )
        )
    }
}
