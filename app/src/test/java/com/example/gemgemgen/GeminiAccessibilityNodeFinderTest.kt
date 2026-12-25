// 역할: Gemini 앱 화면의 접근성 패키지 식별, 우측 전송 슬롯 상태 머신·스코프드/스로틀링 폴백 정책, 정규 빈 새 채팅방 6중 감지기(임시 채팅 오진입 차단), Optimistic Direct 입력 정책, 전환 정착 정책, 사이드바 하단 '채팅' FAB 오클릭 방지 규칙, 차단 오버레이 매처·트리거 정책, 루트 캐시 재사용 정책, 초기 앱 이탈 재실행 정책 및 전송 확인 대기 정책을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.android.AccessibilityRootCachePolicy
import com.example.gemgemgen.automation.android.GeminiAccessibilityNodeFinder
import com.example.gemgemgen.automation.android.GeminiBlockingOverlayCandidate
import com.example.gemgemgen.automation.android.GeminiBlockingOverlayPolicy
import com.example.gemgemgen.automation.android.GeminiComposeSendNodeMatcher
import com.example.gemgemgen.automation.android.GeminiNodeDescriptors
import com.example.gemgemgen.automation.android.GeminiSendFallbackStep
import com.example.gemgemgen.automation.android.GeminiSendLookupPolicy
import com.example.gemgemgen.automation.android.GeminiSendSlotChild
import com.example.gemgemgen.automation.android.GeminiSendSlotInspector
import com.example.gemgemgen.automation.android.GeminiSendSlotState
import com.example.gemgemgen.automation.android.GeminiSidebarNewChatFabCandidate
import com.example.gemgemgen.automation.android.GeminiSidebarNewChatFabPolicy
import com.example.gemgemgen.automation.android.GeminiSidebarNewChatPriority
import com.example.gemgemgen.automation.android.GeminiZeroStateDetector
import com.example.gemgemgen.automation.android.GeminiZeroStateSignals
import com.example.gemgemgen.automation.android.NewChatTransitionSettlePolicy
import com.example.gemgemgen.automation.android.NodeBounds
import com.example.gemgemgen.automation.android.OverlayDismissTriggerPolicy
import com.example.gemgemgen.automation.android.PromptInitialRelaunchPolicy
import com.example.gemgemgen.automation.android.PromptInputApplyPolicy
import com.example.gemgemgen.automation.android.PromptSendReapplyPolicy
import com.example.gemgemgen.automation.android.SendConfirmWaitPolicy
import com.example.gemgemgen.core.AppDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiAccessibilityNodeFinderTest {

    @Test
    fun accessibilityPackages_containGeminiAndGoogleSearchBox() {
        val packages = GeminiAccessibilityNodeFinder.GEMINI_ACCESSIBILITY_PACKAGES
        assertTrue(packages.contains(AppDefaults.GEMINI_PACKAGE_NAME))
        assertTrue(packages.contains(AppDefaults.GOOGLE_QUICK_SEARCH_BOX_PACKAGE_NAME))
    }

    @Test
    fun inChatNewChatCandidates_containExpectedKeywords() {
        assertEquals("사이드바 열기", GeminiAccessibilityNodeFinder.OPEN_SIDEBAR_DESCRIPTION)
        assertEquals("채팅 검색", GeminiAccessibilityNodeFinder.SEARCH_CHAT_DESCRIPTION)
        assertEquals("새 채팅", GeminiAccessibilityNodeFinder.NEW_CHAT_DESCRIPTION)
        assertEquals("사이드바 닫기", GeminiAccessibilityNodeFinder.CLOSE_SIDEBAR_DESCRIPTION)
        assertEquals(listOf("새 채팅", "New chat"), GeminiAccessibilityNodeFinder.TOOLBAR_NEW_CHAT_CANDIDATES)
        assertTrue(GeminiAccessibilityNodeFinder.SIDEBAR_NEW_CHAT_FAB_LABELS.contains("채팅"))
        assertTrue(GeminiAccessibilityNodeFinder.SEND_KEYWORDS.contains("보내기"))
    }

    @Test
    fun lookupPriorities_placeHydrogenNewUiFirstAndLegacySecond() {
        assertEquals(
            listOf(
                GeminiSidebarNewChatPriority.HYDROGEN_CHAT_FAB,
                GeminiSidebarNewChatPriority.LEGACY_NEAREST_SEARCH
            ),
            GeminiAccessibilityNodeFinder.SIDEBAR_NEW_CHAT_PRIORITY
        )
        assertEquals(
            emptyList<GeminiSendFallbackStep>(),
            GeminiSendLookupPolicy.allowedFallbackSteps(
                slotState = GeminiSendSlotState.PENDING_COMPOSE_SEND,
                hasInputBarContainer = true,
                attempt = 1
            )
        )
    }

    @Test
    fun sendSlotInspector_distinguishesAllFiveRealDeviceStates() {
        // 1) 슬롯 컨테이너 미존재 -> UNKNOWN_LAYOUT
        assertEquals(
            GeminiSendSlotState.UNKNOWN_LAYOUT,
            GeminiSendSlotInspector.inspect(hasSlotContainer = false, children = emptyList()).state
        )

        // 2) Compose 전송 비활성/빈 슬롯 -> PENDING_COMPOSE_SEND
        assertEquals(
            GeminiSendSlotState.PENDING_COMPOSE_SEND,
            GeminiSendSlotInspector.inspect(
                hasSlotContainer = true,
                children = listOf(
                    GeminiSendSlotChild(
                        viewId = GeminiNodeDescriptors.Send.INPUT_SEND_BUTTON_COMPOSE,
                        isClickable = false,
                        isEnabled = false
                    )
                )
            ).state
        )

        // 3) 응답 생성 중 중지 버튼 -> BLOCKED_BY_STOP_BUTTON
        assertEquals(
            GeminiSendSlotState.BLOCKED_BY_STOP_BUTTON,
            GeminiSendSlotInspector.inspect(
                hasSlotContainer = true,
                children = listOf(
                    GeminiSendSlotChild(viewId = GeminiNodeDescriptors.Send.STOP_ICON_BUTTON_COMPOSE),
                    GeminiSendSlotChild(labels = listOf("대답 생성 중지"), isClickable = true, isEnabled = true)
                )
            ).state
        )

        // 4) 음성/Live 버튼만 존재 -> WAITING_VOICE_TO_SEND_TRANSITION
        assertEquals(
            GeminiSendSlotState.WAITING_VOICE_TO_SEND_TRANSITION,
            GeminiSendSlotInspector.inspect(
                hasSlotContainer = true,
                children = listOf(
                    GeminiSendSlotChild(viewId = GeminiNodeDescriptors.Send.VOICE_CHAT_BUTTON_COMPOSE),
                    GeminiSendSlotChild(labels = listOf("Gemini Live 열기"), isClickable = true, isEnabled = true)
                )
            ).state
        )

        // 5) 미래 ID 변경으로 Compose 전송 ID가 달라져도 슬롯 내 활성 '보내기' 자동 복구 + '마이크' 차단
        val recovered = GeminiSendSlotInspector.inspect(
            hasSlotContainer = true,
            children = listOf(
                GeminiSendSlotChild(labels = listOf("마이크"), isClickable = true, isEnabled = true),
                GeminiSendSlotChild(
                    viewId = "com.google.android.googlequicksearchbox:id/future_send_v2",
                    labels = listOf("보내기"),
                    isClickable = true,
                    isEnabled = true
                )
            )
        )
        assertEquals(GeminiSendSlotState.READY_COMPOSE_SEND, recovered.state)
        assertEquals(1, recovered.readyChildIndex)
    }

    @Test
    fun sendLookupPolicy_blocksFallbackForKnownComposeStatesAndThrottlesFullDfs() {
        val knownStates = listOf(
            GeminiSendSlotState.READY_COMPOSE_SEND,
            GeminiSendSlotState.PENDING_COMPOSE_SEND,
            GeminiSendSlotState.BLOCKED_BY_STOP_BUTTON,
            GeminiSendSlotState.WAITING_VOICE_TO_SEND_TRANSITION
        )
        for (state in knownStates) {
            for (attempt in 1..10) {
                assertTrue(
                    "state=$state attempt=$attempt must skip all fallbacks",
                    GeminiSendLookupPolicy.allowedFallbackSteps(
                        slotState = state,
                        hasInputBarContainer = true,
                        attempt = attempt
                    ).isEmpty()
                )
            }
        }

        // UNKNOWN_LAYOUT 10회 연속 폴링 시 REVERSE_FULL_DFS는 3, 6, 9회차(총 3회, -70%)에만 실행
        var fullDfsCount = 0
        for (attempt in 1..10) {
            val steps = GeminiSendLookupPolicy.allowedFallbackSteps(
                slotState = GeminiSendSlotState.UNKNOWN_LAYOUT,
                hasInputBarContainer = true,
                attempt = attempt
            )
            assertEquals(GeminiSendFallbackStep.LEGACY_VIEW_ID, steps[0])
            assertEquals(GeminiSendFallbackStep.INPUT_BAR_SCOPED_KEYWORD, steps[1])
            assertEquals(GeminiSendFallbackStep.NATIVE_TEXT_INDEX, steps[2])
            if (steps.contains(GeminiSendFallbackStep.REVERSE_FULL_DFS)) {
                fullDfsCount += 1
                assertTrue(attempt in listOf(3, 6, 9))
            }
        }
        assertEquals(3, fullDfsCount)
    }

    @Test
    fun sidebarNewChatFabMatcher_selectsHydrogenBottomChatFab() {
        val drawerBounds = NodeBounds(left = 0, top = 0, right = 1080, bottom = 2340)
        val chatFab = GeminiSidebarNewChatFabCandidate(
            text = "채팅",
            isClickable = true,
            isCheckable = false,
            isInsideChatModeToggle = false,
            bounds = NodeBounds(left = 792, top = 2046, right = 1027, bottom = 2172)
        )
        val threadNamedChat = GeminiSidebarNewChatFabCandidate(
            text = "채팅",
            clickableViewId = "thread_item",
            isClickable = true,
            isCheckable = true,
            bounds = NodeBounds(left = 21, top = 1336, right = 1059, bottom = 1462)
        )

        val matched = GeminiSidebarNewChatFabPolicy.findSidebarChatFabCandidate(
            candidates = listOf(threadNamedChat, chatFab),
            containerBounds = drawerBounds
        )
        assertEquals(chatFab, matched)
    }

    @Test
    fun sidebarNewChatFabMatcher_excludesChatModeToggleAndTopHalfAndThreadItems() {
        val drawerBounds = NodeBounds(left = 0, top = 0, right = 1080, bottom = 2340)
        val zeroStateToggle = GeminiSidebarNewChatFabCandidate(
            text = "채팅",
            isClickable = true,
            isCheckable = false,
            isInsideChatModeToggle = true,
            bounds = NodeBounds(left = 380, top = 1000, right = 500, bottom = 1090)
        )
        val topHalfMenu = GeminiSidebarNewChatFabCandidate(
            text = "채팅",
            isClickable = true,
            isCheckable = false,
            bounds = NodeBounds(left = 21, top = 300, right = 1059, bottom = 426)
        )
        val checkableThread = GeminiSidebarNewChatFabCandidate(
            text = "채팅",
            isClickable = true,
            isCheckable = true,
            bounds = NodeBounds(left = 21, top = 1500, right = 1059, bottom = 1626)
        )

        val matched = GeminiSidebarNewChatFabPolicy.findSidebarChatFabCandidate(
            candidates = listOf(zeroStateToggle, topHalfMenu, checkableThread),
            containerBounds = drawerBounds
        )
        assertNull(matched)
    }

    @Test
    fun sidebarNewChatFabMatcher_whenOnlyLegacyNewChatExists_returnsNull() {
        val drawerBounds = NodeBounds(left = 0, top = 0, right = 1080, bottom = 2340)
        val legacyNewChat = GeminiSidebarNewChatFabCandidate(
            contentDescription = "새 채팅",
            isClickable = true,
            bounds = NodeBounds(left = 700, top = 150, right = 820, bottom = 240)
        )

        val matched = GeminiSidebarNewChatFabPolicy.findSidebarChatFabCandidate(
            candidates = listOf(legacyNewChat),
            containerBounds = drawerBounds
        )
        assertNull(matched)
    }

    @Test
    fun composeSendNodeMatcher_excludesMicVoiceLiveAndStopLabels() {
        assertTrue(GeminiComposeSendNodeMatcher.isExcluded(listOf("", "마이크")))
        assertTrue(GeminiComposeSendNodeMatcher.isExcluded(listOf("음성 입력")))
        assertTrue(GeminiComposeSendNodeMatcher.isExcluded(listOf("Open Gemini Live")))
        assertTrue(GeminiComposeSendNodeMatcher.isExcluded(listOf("Microphone")))
        assertTrue(GeminiComposeSendNodeMatcher.isExcluded(listOf("Mic")))
        assertTrue(GeminiComposeSendNodeMatcher.isExcluded(listOf("Voice input")))
        assertTrue(GeminiComposeSendNodeMatcher.isExcluded(listOf("응답 중지")))
        assertTrue(GeminiComposeSendNodeMatcher.isExcluded(listOf("Stop generating")))
    }

    @Test
    fun composeSendNodeMatcher_allowsSendAndIconOnlyLabels() {
        assertFalse(GeminiComposeSendNodeMatcher.isExcluded(listOf("", "보내기")))
        assertFalse(GeminiComposeSendNodeMatcher.isExcluded(listOf("전송")))
        assertFalse(GeminiComposeSendNodeMatcher.isExcluded(listOf("Send")))
        assertFalse(GeminiComposeSendNodeMatcher.isExcluded(listOf("Deliver")))
        assertFalse(GeminiComposeSendNodeMatcher.isExcluded(listOf("", "")))
    }

    @Test
    fun promptInitialRelaunchPolicy_respectsForegroundCooldownAndMaxAttempts() {
        assertFalse(
            PromptInitialRelaunchPolicy.shouldRelaunch(
                isTargetForeground = true,
                relaunchCount = 0,
                elapsedSinceLastLaunchMs = PromptInitialRelaunchPolicy.RELAUNCH_COOLDOWN_MS + 500L
            )
        )
        assertFalse(
            PromptInitialRelaunchPolicy.shouldRelaunch(
                isTargetForeground = false,
                relaunchCount = 0,
                elapsedSinceLastLaunchMs = PromptInitialRelaunchPolicy.RELAUNCH_COOLDOWN_MS - 1L
            )
        )
        assertTrue(
            PromptInitialRelaunchPolicy.shouldRelaunch(
                isTargetForeground = false,
                relaunchCount = 0,
                elapsedSinceLastLaunchMs = PromptInitialRelaunchPolicy.RELAUNCH_COOLDOWN_MS
            )
        )
        assertTrue(
            PromptInitialRelaunchPolicy.shouldRelaunch(
                isTargetForeground = false,
                relaunchCount = PromptInitialRelaunchPolicy.MAX_RELAUNCH_ATTEMPTS - 1,
                elapsedSinceLastLaunchMs = PromptInitialRelaunchPolicy.RELAUNCH_COOLDOWN_MS
            )
        )
        assertFalse(
            PromptInitialRelaunchPolicy.shouldRelaunch(
                isTargetForeground = false,
                relaunchCount = PromptInitialRelaunchPolicy.MAX_RELAUNCH_ATTEMPTS,
                elapsedSinceLastLaunchMs = PromptInitialRelaunchPolicy.RELAUNCH_COOLDOWN_MS + 1_000L
            )
        )
    }

    @Test
    fun sendConfirmWaitPolicy_enforcesMinWaitAndCapsPollAtMaxWait() {
        assertEquals(250L, SendConfirmWaitPolicy.MIN_WAIT_MS)
        assertEquals(480L, SendConfirmWaitPolicy.MAX_WAIT_MS)
        assertEquals(80L, SendConfirmWaitPolicy.POLL_INTERVAL_MS)
        assertEquals(80L, SendConfirmWaitPolicy.nextPollWaitMillis(250L))
        assertEquals(40L, SendConfirmWaitPolicy.nextPollWaitMillis(440L))
        assertNull(SendConfirmWaitPolicy.nextPollWaitMillis(480L))
    }

    @Test
    fun blockingOverlayMatcher_selectsPolicyViolationPrimaryConfirmButton() {
        val confirmButton = GeminiBlockingOverlayCandidate(
            viewId = GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_PRIMARY_BUTTON,
            text = "확인",
            isClickable = true,
            isEnabled = true,
            isInsideDiscoveryCard = true
        )
        assertEquals(confirmButton, GeminiBlockingOverlayPolicy.selectDismissCandidate(listOf(confirmButton)))
    }

    @Test
    fun blockingOverlayMatcher_prefersSecondaryDismissOverUpgradeAndBlocksPaidOnlyPrimary() {
        val upgradePrimary = GeminiBlockingOverlayCandidate(
            viewId = GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_PRIMARY_BUTTON,
            text = "지금 업그레이드",
            isClickable = true,
            isEnabled = true,
            isInsideDiscoveryCard = true
        )
        val dismissSecondary = GeminiBlockingOverlayCandidate(
            viewId = GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_SECONDARY_BUTTON,
            text = "나중에",
            isClickable = true,
            isEnabled = true,
            isInsideDiscoveryCard = true
        )
        assertEquals(
            dismissSecondary,
            GeminiBlockingOverlayPolicy.selectDismissCandidate(listOf(upgradePrimary, dismissSecondary))
        )

        val subscribeOnly = GeminiBlockingOverlayCandidate(
            viewId = GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_PRIMARY_BUTTON,
            text = "구독 시작",
            isClickable = true,
            isEnabled = true,
            isInsideDiscoveryCard = true
        )
        assertNull(GeminiBlockingOverlayPolicy.selectDismissCandidate(listOf(subscribeOnly)))
    }

    @Test
    fun blockingOverlayMatcher_selectsOnboardingFooterOnlyAndIgnoresBodyExpandIcons() {
        val bodyExpandIcon = GeminiBlockingOverlayCandidate(
            viewId = "com.google.android.googlequicksearchbox:id/assistant_robin_onboarding_card_expand_icon",
            contentDescription = "더보기",
            isClickable = true,
            isEnabled = true,
            isInsideOnboardingFooter = false
        )
        assertNull(GeminiBlockingOverlayPolicy.selectDismissCandidate(listOf(bodyExpandIcon)))

        val footerMoreButton = GeminiBlockingOverlayCandidate(
            text = "더보기",
            isClickable = true,
            isEnabled = true,
            isInsideOnboardingFooter = true
        )
        assertEquals(
            footerMoreButton,
            GeminiBlockingOverlayPolicy.selectDismissCandidate(listOf(bodyExpandIcon, footerMoreButton))
        )

        val footerAgreeButton = GeminiBlockingOverlayCandidate(
            text = "동의",
            isClickable = true,
            isEnabled = true,
            isInsideOnboardingFooter = true
        )
        assertEquals(
            footerAgreeButton,
            GeminiBlockingOverlayPolicy.selectDismissCandidate(listOf(bodyExpandIcon, footerAgreeButton))
        )
    }

    @Test
    fun overlayDismissTriggerPolicy_skipsFirstAttemptAndChecksFromSecondAttempt() {
        assertFalse(OverlayDismissTriggerPolicy.shouldCheckOverlay(0))
        assertFalse(OverlayDismissTriggerPolicy.shouldCheckOverlay(1))
        assertTrue(OverlayDismissTriggerPolicy.shouldCheckOverlay(2))
        assertTrue(OverlayDismissTriggerPolicy.shouldCheckOverlay(5))
    }

    @Test
    fun accessibilityRootCachePolicy_reusesWithinWindowAndReducesIpcCalls() {
        assertFalse(
            AccessibilityRootCachePolicy.canReuseCachedRoots(
                isWindowEventTrackingEnabled = false,
                hasCachedRoots = true,
                cachedEventSeq = 10L,
                currentEventSeq = 10L,
                elapsedSinceFetchMs = 0L
            )
        )
        assertFalse(
            AccessibilityRootCachePolicy.canReuseCachedRoots(
                isWindowEventTrackingEnabled = true,
                hasCachedRoots = false,
                cachedEventSeq = 10L,
                currentEventSeq = 10L,
                elapsedSinceFetchMs = 0L
            )
        )
        assertFalse(
            AccessibilityRootCachePolicy.canReuseCachedRoots(
                isWindowEventTrackingEnabled = true,
                hasCachedRoots = true,
                cachedEventSeq = 10L,
                currentEventSeq = 11L,
                elapsedSinceFetchMs = 5L
            )
        )
        assertFalse(
            AccessibilityRootCachePolicy.canReuseCachedRoots(
                isWindowEventTrackingEnabled = true,
                hasCachedRoots = true,
                cachedEventSeq = 10L,
                currentEventSeq = 10L,
                elapsedSinceFetchMs = AccessibilityRootCachePolicy.MAX_CACHE_AGE_MS + 1L
            )
        )
        assertTrue(
            AccessibilityRootCachePolicy.canReuseCachedRoots(
                isWindowEventTrackingEnabled = true,
                hasCachedRoots = true,
                cachedEventSeq = 10L,
                currentEventSeq = 10L,
                elapsedSinceFetchMs = AccessibilityRootCachePolicy.MAX_CACHE_AGE_MS
            )
        )

        var ipcCalls = 0
        var hasCache = false
        var cachedSeq = -1L
        var fetchedAt = 0L
        for (i in 0 until 10) {
            val now = i * 5L
            val reuse = AccessibilityRootCachePolicy.canReuseCachedRoots(
                isWindowEventTrackingEnabled = true,
                hasCachedRoots = hasCache,
                cachedEventSeq = cachedSeq,
                currentEventSeq = 42L,
                elapsedSinceFetchMs = now - fetchedAt
            )
            if (!reuse) {
                ipcCalls += 1
                hasCache = true
                cachedSeq = 42L
                fetchedAt = now
            }
        }
        assertEquals(1, ipcCalls)
    }

    @Test
    fun zeroStateDetector_acceptsOnlyRegularEmptyZeroStateAndBlocksTempChatOrActiveThread() {
        val regularEmpty = GeminiZeroStateSignals(
            hasZeroStateContainer = true,
            isSidebarOpen = false,
            hasToolbarTempChatButton = true,
            hasToolbarNewChatButton = false,
            hasToolbarMoreOptionsButton = false,
            hasActiveTempChatBanner = false,
            hasEmptyInputNode = true,
            hasStopButton = false
        )
        assertTrue(GeminiZeroStateDetector.isRegularEmptyZeroState(regularEmpty))

        // 임시 채팅 방(툴바 '새 임시 채팅' 없음 또는 본문 임시 채팅 배너 존재) -> false
        assertFalse(GeminiZeroStateDetector.isRegularEmptyZeroState(regularEmpty.copy(hasToolbarTempChatButton = false)))
        assertFalse(GeminiZeroStateDetector.isRegularEmptyZeroState(regularEmpty.copy(hasActiveTempChatBanner = true)))

        // 기존 대화방 / 사이드바 열림 / 입력창 잔류 텍스트 / 응답 생성 중 -> false
        assertFalse(GeminiZeroStateDetector.isRegularEmptyZeroState(regularEmpty.copy(hasToolbarNewChatButton = true)))
        assertFalse(GeminiZeroStateDetector.isRegularEmptyZeroState(regularEmpty.copy(hasToolbarMoreOptionsButton = true)))
        assertFalse(GeminiZeroStateDetector.isRegularEmptyZeroState(regularEmpty.copy(isSidebarOpen = true)))
        assertFalse(GeminiZeroStateDetector.isRegularEmptyZeroState(regularEmpty.copy(hasEmptyInputNode = false)))
        assertFalse(GeminiZeroStateDetector.isRegularEmptyZeroState(regularEmpty.copy(hasStopButton = true)))
    }

    @Test
    fun promptInputApplyPolicy_attemptsOptimisticSetTextAndKeepsLongPromptConfirmWait() {
        assertTrue(PromptInputApplyPolicy.shouldAttemptOptimisticDirectSetText(isEditable = false, isInputLike = true))
        assertTrue(PromptInputApplyPolicy.shouldAttemptOptimisticDirectSetText(isEditable = true, isInputLike = false))
        assertFalse(PromptInputApplyPolicy.shouldAttemptOptimisticDirectSetText(isEditable = false, isInputLike = false))

        assertEquals(
            PromptInputApplyPolicy.SHORT_PROMPT_CONFIRM_WAIT_MS,
            PromptInputApplyPolicy.confirmWaitMillisAfterApply(promptLength = 100, appliedDirectly = true)
        )
        assertEquals(
            PromptInputApplyPolicy.LONG_PROMPT_CONFIRM_WAIT_MS,
            PromptInputApplyPolicy.confirmWaitMillisAfterApply(promptLength = 6_000, appliedDirectly = true)
        )
        assertEquals(
            PromptInputApplyPolicy.LONG_PROMPT_CONFIRM_WAIT_MS,
            PromptInputApplyPolicy.confirmWaitMillisAfterApply(promptLength = 100, appliedDirectly = false)
        )
    }

    @Test
    fun promptSendReapplyPolicy_respectsAttemptAppliedStateCooldownAndMaxAttempts() {
        assertFalse(
            PromptSendReapplyPolicy.shouldReapply(
                attempt = 1,
                isPromptApplied = false,
                reapplyCount = 0,
                elapsedSinceLastReapplyMs = Long.MAX_VALUE
            )
        )
        assertFalse(
            PromptSendReapplyPolicy.shouldReapply(
                attempt = 2,
                isPromptApplied = true,
                reapplyCount = 0,
                elapsedSinceLastReapplyMs = Long.MAX_VALUE
            )
        )
        assertFalse(
            PromptSendReapplyPolicy.shouldReapply(
                attempt = 2,
                isPromptApplied = false,
                reapplyCount = 1,
                elapsedSinceLastReapplyMs = PromptSendReapplyPolicy.REAPPLY_COOLDOWN_MS - 1L
            )
        )
        assertFalse(
            PromptSendReapplyPolicy.shouldReapply(
                attempt = 3,
                isPromptApplied = false,
                reapplyCount = PromptSendReapplyPolicy.MAX_REAPPLY_ATTEMPTS,
                elapsedSinceLastReapplyMs = Long.MAX_VALUE
            )
        )
        assertTrue(
            PromptSendReapplyPolicy.shouldReapply(
                attempt = 2,
                isPromptApplied = false,
                reapplyCount = 0,
                elapsedSinceLastReapplyMs = Long.MAX_VALUE
            )
        )
    }

    @Test
    fun newChatTransitionSettlePolicy_enforcesMinWaitAndExitsEarlyOnZeroState() {
        assertFalse(
            NewChatTransitionSettlePolicy.isTransitionSettled(
                elapsedMs = NewChatTransitionSettlePolicy.MIN_SETTLE_MS - 1L,
                isRegularZeroState = true,
                hasToolbarNewChat = false,
                hasInputNode = true
            )
        )
        assertTrue(
            NewChatTransitionSettlePolicy.isTransitionSettled(
                elapsedMs = NewChatTransitionSettlePolicy.MIN_SETTLE_MS,
                isRegularZeroState = true,
                hasToolbarNewChat = false,
                hasInputNode = true
            )
        )
        assertFalse(
            NewChatTransitionSettlePolicy.isTransitionSettled(
                elapsedMs = NewChatTransitionSettlePolicy.MIN_SETTLE_MS + 10L,
                isRegularZeroState = false,
                hasToolbarNewChat = true,
                hasInputNode = true
            )
        )
        assertTrue(
            NewChatTransitionSettlePolicy.isTransitionSettled(
                elapsedMs = NewChatTransitionSettlePolicy.FALLBACK_READY_MIN_MS,
                isRegularZeroState = false,
                hasToolbarNewChat = false,
                hasInputNode = true
            )
        )
        assertTrue(
            NewChatTransitionSettlePolicy.isTransitionSettled(
                elapsedMs = NewChatTransitionSettlePolicy.MAX_SETTLE_MS,
                isRegularZeroState = false,
                hasToolbarNewChat = true,
                hasInputNode = false
            )
        )
    }
}