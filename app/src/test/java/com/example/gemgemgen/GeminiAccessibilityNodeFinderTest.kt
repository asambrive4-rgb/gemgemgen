// 역할: Gemini 앱 화면의 접근성 패키지 식별, 신규 Hydrogen UI 1순위·구형 UI Fallback 탐색 우선순위, 사이드바 하단 '채팅' FAB 오클릭 방지 규칙, 초기 앱 이탈 재실행 정책 및 전송 확인 대기 정책을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.android.GeminiAccessibilityNodeFinder
import com.example.gemgemgen.automation.android.GeminiComposeSendNodeMatcher
import com.example.gemgemgen.automation.android.GeminiSendLookupPriority
import com.example.gemgemgen.automation.android.GeminiSidebarNewChatFabCandidate
import com.example.gemgemgen.automation.android.GeminiSidebarNewChatFabMatcher
import com.example.gemgemgen.automation.android.GeminiSidebarNewChatPriority
import com.example.gemgemgen.automation.android.NodeBounds
import com.example.gemgemgen.automation.android.PromptInitialRelaunchPolicy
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
                GeminiSendLookupPriority.COMPOSE_INNER_CLICKABLE,
                GeminiSendLookupPriority.LEGACY_VIEW_ID,
                GeminiSendLookupPriority.EXACT_KEYWORD
            ),
            GeminiAccessibilityNodeFinder.SEND_LOOKUP_PRIORITY
        )
        assertEquals(
            listOf(
                GeminiSidebarNewChatPriority.HYDROGEN_CHAT_FAB,
                GeminiSidebarNewChatPriority.LEGACY_NEAREST_SEARCH
            ),
            GeminiAccessibilityNodeFinder.SIDEBAR_NEW_CHAT_PRIORITY
        )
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

        val matched = GeminiSidebarNewChatFabMatcher.findSidebarChatFabCandidate(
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

        val matched = GeminiSidebarNewChatFabMatcher.findSidebarChatFabCandidate(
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

        val matched = GeminiSidebarNewChatFabMatcher.findSidebarChatFabCandidate(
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
}