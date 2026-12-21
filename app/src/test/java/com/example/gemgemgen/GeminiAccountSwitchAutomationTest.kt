// 역할: Gemini 구글 계정 전환 접근성 노드 라벨, 포그라운드 진입·콜드스타트 재실행 정책, 신규 UI 1순위·구형 UI 2순위 시나리오별 진입 플래너, 사이드바 하단 고정 프로필 탐색 규칙, Zero State 상단 툴바 프로필 좌표 계산 및 계정 식별자 매칭 규칙을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.android.GeminiAccountRowVisibilityPolicy
import com.example.gemgemgen.automation.android.GeminiAccountSwitchEntryAction
import com.example.gemgemgen.automation.android.GeminiAccountSwitchEntryPlanner
import com.example.gemgemgen.automation.android.GeminiAccountSwitchEntryState
import com.example.gemgemgen.automation.android.GeminiAccountSwitchNodeLabels
import com.example.gemgemgen.automation.android.GeminiAccountSwitchScreenSnapshot
import com.example.gemgemgen.automation.android.GeminiForegroundWaitAction
import com.example.gemgemgen.automation.android.GeminiForegroundWaitPolicy
import com.example.gemgemgen.automation.android.GeminiSidebarProfileCandidate
import com.example.gemgemgen.automation.android.GeminiSidebarProfileMatcher
import com.example.gemgemgen.automation.android.GeminiToolbarProfileTapCalculator
import com.example.gemgemgen.automation.android.NodeBounds
import com.example.gemgemgen.automation.domain.GeminiAccountMatcher
import com.example.gemgemgen.automation.domain.GeminiAccountNodeCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiAccountSwitchAutomationTest {

    @Test
    fun defaultNodeLabels_containsOneGoogleBentoAndRobinToolbarIds() {
        val labels = GeminiAccountSwitchNodeLabels()
        assertTrue(labels.toolbarViewIds.contains("com.google.android.googlequicksearchbox:id/assistant_robin_chat_compose_toolbar"))
        assertTrue(labels.sidebarDrawerContainerIds.contains("com.google.android.googlequicksearchbox:id/assistant_robin_side_nav_host_drawer_container"))
        assertTrue(labels.sidebarThreadItemIds.contains("thread_item"))
        assertTrue(labels.bentoMenuContainerIds.contains("com.google.android.googlequicksearchbox:id/og_bento_menu_content_container"))
        assertTrue(labels.accountHeaderContainerIds.contains("com.google.android.googlequicksearchbox:id/og_bento_account_management_header_container"))
        assertTrue(labels.compactHeaderTextContainerIds.contains("com.google.android.googlequicksearchbox:id/og_compact_header_text_container"))
        assertTrue(labels.availableAccountRowIds.contains("com.google.android.googlequicksearchbox:id/og_bento_available_account_root"))
        assertTrue(labels.accountPrimaryInfoIds.contains("com.google.android.googlequicksearchbox:id/og_primary_account_information"))
        assertTrue(labels.accountSecondaryInfoIds.contains("com.google.android.googlequicksearchbox:id/og_secondary_account_information"))
        assertTrue(labels.openSidebarCandidates.contains("사이드바 열기"))
        assertTrue(labels.closeSidebarCandidates.contains("사이드바 닫기"))
        assertTrue(labels.tempChatCandidates.contains("새 임시 채팅"))
        assertTrue(labels.sidebarChatFabCandidates.contains("채팅"))
        assertTrue(labels.sidebarSettingsCandidates.contains("설정"))
        assertTrue(labels.moreOptionsCandidates.contains("옵션 더보기"))
        assertTrue(labels.moreOptionsCandidates.contains("More options"))
    }

    @Test
    fun matcher_withTargetEmail_matchesOnlyExactEmailOrLocalPart() {
        val candidate1 = GeminiAccountNodeCandidate(
            primaryText = "조조",
            secondaryText = "joajoajoa31@gmail.com"
        )
        val candidate2 = GeminiAccountNodeCandidate(
            primaryText = "조조",
            secondaryText = "jjoajjoajjoa31@gmail.com"
        )
        val candidate3 = GeminiAccountNodeCandidate(
            primaryText = "조조",
            secondaryText = "jjjjoajjjjoajjjjoa31@gmail.com"
        )

        assertTrue(
            GeminiAccountMatcher.isExactMatch(
                candidate = candidate1,
                targetEmail = "joajoajoa31@gmail.com",
                targetAlias = "계정 1"
            )
        )
        assertFalse(
            GeminiAccountMatcher.isExactMatch(
                candidate = candidate2,
                targetEmail = "joajoajoa31@gmail.com",
                targetAlias = "계정 1"
            )
        )
        assertFalse(
            GeminiAccountMatcher.isExactMatch(
                candidate = candidate3,
                targetEmail = "joajoajoa31@gmail.com",
                targetAlias = "계정 1"
            )
        )
    }

    @Test
    fun matcher_withLocalPartInTargetEmail_matchesExactLocalPartOnly() {
        val candidate1 = GeminiAccountNodeCandidate(
            primaryText = "조조",
            secondaryText = "joajoajoa31@gmail.com"
        )
        val candidate2 = GeminiAccountNodeCandidate(
            primaryText = "조조",
            secondaryText = "jjoajjoajjoa31@gmail.com"
        )

        assertTrue(
            GeminiAccountMatcher.isExactMatch(
                candidate = candidate1,
                targetEmail = "joajoajoa31",
                targetAlias = "본계정"
            )
        )
        assertEquals(
            0,
            GeminiAccountMatcher.scoreCandidate(
                candidate = candidate2,
                targetEmail = "joajoajoa31",
                targetAlias = "본계정"
            )
        )
    }

    @Test
    fun matcher_whenEmailBlank_usesAliasAndPrefersShortestMatchingLocalPart() {
        val candidateShort = GeminiAccountNodeCandidate(
            primaryText = "조조",
            secondaryText = "joajoajoa31@gmail.com"
        )
        val candidateMedium = GeminiAccountNodeCandidate(
            primaryText = "조조",
            secondaryText = "jjoajjoajjoa31@gmail.com"
        )
        val candidateLong = GeminiAccountNodeCandidate(
            primaryText = "조조",
            secondaryText = "jjjjoajjjjoajjjjoa31@gmail.com"
        )

        // 별칭에 이메일 앞부분을 정확히 적은 경우
        assertTrue(
            GeminiAccountMatcher.isExactMatch(
                candidate = candidateMedium,
                targetEmail = "",
                targetAlias = "jjoajjoajjoa31"
            )
        )

        // 별칭에 공통 부분 문자열("joa31")만 적은 경우 가장 짧은 로컬 파트가 가장 높은 점수를 받음
        val scoreShort = GeminiAccountMatcher.scoreCandidate(candidateShort, "", "joa31")
        val scoreMedium = GeminiAccountMatcher.scoreCandidate(candidateMedium, "", "joa31")
        val scoreLong = GeminiAccountMatcher.scoreCandidate(candidateLong, "", "joa31")

        assertTrue(scoreShort > scoreMedium)
        assertTrue(scoreMedium > scoreLong)
        assertTrue(scoreLong > 0)
    }

    @Test
    fun extractEmail_fallsBackToContentDescriptionWhenSecondaryBlank() {
        val headerCandidate = GeminiAccountNodeCandidate(
            primaryText = "조조",
            secondaryText = "",
            contentDescription = "조조 jjoajjoajjoa31@gmail.com 계정으로 로그인함"
        )

        assertEquals(
            "jjoajjoajjoa31@gmail.com",
            GeminiAccountMatcher.extractEmail(headerCandidate)
        )
        assertTrue(
            GeminiAccountMatcher.isExactMatch(
                candidate = headerCandidate,
                targetEmail = "jjoajjoajjoa31@gmail.com",
                targetAlias = "부계정"
            )
        )
    }

    @Test
    fun findSidebarProfileCandidate_whenSidebarClosed_doesNotSelectRadioButton() {
        val labels = GeminiAccountSwitchNodeLabels()
        val radioButtonNode = GeminiSidebarProfileCandidate(
            className = "android.widget.RadioButton",
            isClickable = true
        )
        val normalNode = GeminiSidebarProfileCandidate(
            contentDescription = "새 채팅"
        )
        val candidates = listOf(normalNode, radioButtonNode)

        // 사이드바가 닫혀 있는 상태에서는 라디오 버튼이 존재하더라도 사이드바 프로필 노드로 잘못 감지되지 않아야 함
        val result = GeminiSidebarProfileMatcher.findSidebarProfileCandidate(
            candidates = candidates,
            closeSidebarCandidates = labels.closeSidebarCandidates
        )
        assertNull(result)
    }

    @Test
    fun findSidebarProfileCandidate_whenSidebarOpen_selectsRadioButton() {
        val labels = GeminiAccountSwitchNodeLabels()
        val closeSidebarNode = GeminiSidebarProfileCandidate(
            contentDescription = "사이드바 닫기"
        )
        val radioButtonNode = GeminiSidebarProfileCandidate(
            className = "android.widget.RadioButton",
            isClickable = true
        )
        val candidates = listOf(closeSidebarNode, radioButtonNode)

        // 사이드바가 열려 있음이 확인된 경우에만 라디오 버튼 노드를 정상 감지함
        val result = GeminiSidebarProfileMatcher.findSidebarProfileCandidate(
            candidates = candidates,
            closeSidebarCandidates = labels.closeSidebarCandidates
        )
        assertNotNull(result)
        assertEquals(radioButtonNode, result)
    }

    @Test
    fun findSidebarProfileCandidate_whenSidebarOpenAndParentClickable_selectsParent() {
        val labels = GeminiAccountSwitchNodeLabels()
        val closeSidebarNode = GeminiSidebarProfileCandidate(
            contentDescription = "사이드바 닫기"
        )
        val parentNode = GeminiSidebarProfileCandidate(
            className = "android.widget.LinearLayout",
            isClickable = true
        )
        val radioButtonNode = GeminiSidebarProfileCandidate(
            className = "android.widget.RadioButton",
            isClickable = false,
            parent = parentNode
        )
        val candidates = listOf(closeSidebarNode, radioButtonNode)

        val result = GeminiSidebarProfileMatcher.findSidebarProfileCandidate(
            candidates = candidates,
            closeSidebarCandidates = labels.closeSidebarCandidates
        )
        assertEquals(parentNode, result)
    }

    @Test
    fun findSidebarProfileCandidate_ignoresThreadItemWithProSubstringAndCloseSidebarWrapper() {
        val labels = GeminiAccountSwitchNodeLabels()
        val closeSidebarButtonWrapper = GeminiSidebarProfileCandidate(
            className = "android.view.View",
            childDescriptions = listOf("사이드바 닫기"),
            isClickable = true,
            bounds = NodeBounds(left = 772, top = 68, right = 856, bottom = 152)
        )
        val closeSidebarLeaf = GeminiSidebarProfileCandidate(
            className = "android.view.View",
            contentDescription = "사이드바 닫기",
            isClickable = false,
            bounds = NodeBounds(left = 790, top = 86, right = 839, bottom = 135)
        )
        val newChatItem = GeminiSidebarProfileCandidate(
            className = "android.view.View",
            childTexts = listOf("새 채팅"),
            isClickable = true,
            isCheckable = true,
            isInsideScrollable = true,
            bounds = NodeBounds(left = 14, top = 152, right = 863, bottom = 236)
        )
        val threadWithProSubstring = GeminiSidebarProfileCandidate(
            className = "android.view.View",
            viewIdResourceName = "thread_item",
            childTexts = listOf("Prompt engineering tips"),
            isClickable = true,
            isCheckable = true,
            isInsideScrollable = true,
            bounds = NodeBounds(left = 14, top = 964, right = 863, bottom = 1048)
        )
        val footerProfileRow = GeminiSidebarProfileCandidate(
            className = "android.view.View",
            childTexts = listOf("miki fee", "PRO"),
            isClickable = true,
            isCheckable = false,
            isInsideScrollable = false,
            bounds = NodeBounds(left = 14, top = 1417, right = 863, bottom = 1502)
        )

        val candidates = listOf(
            closeSidebarButtonWrapper,
            closeSidebarLeaf,
            newChatItem,
            threadWithProSubstring,
            footerProfileRow
        )

        val result = GeminiSidebarProfileMatcher.findSidebarProfileCandidate(
            candidates = candidates,
            closeSidebarCandidates = labels.closeSidebarCandidates,
            sidebarDrawerContainerIds = labels.sidebarDrawerContainerIds,
            sidebarThreadItemIds = labels.sidebarThreadItemIds
        )
        assertEquals(footerProfileRow, result)
    }

    @Test
    fun findSidebarProfileCandidate_whenOnlyCloseSidebarAndThreadsExist_returnsNullWithoutClickingClose() {
        val labels = GeminiAccountSwitchNodeLabels()
        val closeSidebarButtonWrapper = GeminiSidebarProfileCandidate(
            className = "android.view.View",
            childDescriptions = listOf("사이드바 닫기"),
            isClickable = true,
            bounds = NodeBounds(left = 772, top = 68, right = 856, bottom = 152)
        )
        val closeSidebarLeaf = GeminiSidebarProfileCandidate(
            className = "android.view.View",
            contentDescription = "사이드바 닫기",
            isClickable = false,
            bounds = NodeBounds(left = 790, top = 86, right = 839, bottom = 135)
        )
        val threadItem = GeminiSidebarProfileCandidate(
            className = "android.view.View",
            viewIdResourceName = "thread_item",
            childTexts = listOf("Prompt archive test"),
            isClickable = true,
            isCheckable = true,
            isInsideScrollable = true,
            bounds = NodeBounds(left = 14, top = 964, right = 863, bottom = 1048)
        )

        val result = GeminiSidebarProfileMatcher.findSidebarProfileCandidate(
            candidates = listOf(closeSidebarButtonWrapper, closeSidebarLeaf, threadItem),
            closeSidebarCandidates = labels.closeSidebarCandidates,
            sidebarDrawerContainerIds = labels.sidebarDrawerContainerIds,
            sidebarThreadItemIds = labels.sidebarThreadItemIds
        )
        assertNull(result)
    }

    @Test
    fun findSidebarProfileCandidate_ignoresHydrogenSettingsAndChatFooterButtons() {
        val labels = GeminiAccountSwitchNodeLabels()
        val drawerContainer = GeminiSidebarProfileCandidate(
            viewIdResourceName = "com.google.android.googlequicksearchbox:id/assistant_robin_side_nav_host_drawer_container",
            bounds = NodeBounds(left = 0, top = 0, right = 1080, bottom = 2340)
        )
        val settingsFooterButton = GeminiSidebarProfileCandidate(
            className = "android.view.View",
            childDescriptions = listOf("설정"),
            isClickable = true,
            isCheckable = false,
            isInsideScrollable = false,
            bounds = NodeBounds(left = 53, top = 2046, right = 353, bottom = 2172)
        )
        val chatFooterFab = GeminiSidebarProfileCandidate(
            className = "android.view.View",
            childTexts = listOf("채팅"),
            isClickable = true,
            isCheckable = false,
            isInsideScrollable = false,
            bounds = NodeBounds(left = 750, top = 2046, right = 1027, bottom = 2172)
        )

        val result = GeminiSidebarProfileMatcher.findSidebarProfileCandidate(
            candidates = listOf(drawerContainer, settingsFooterButton, chatFooterFab),
            closeSidebarCandidates = labels.closeSidebarCandidates,
            sidebarDrawerContainerIds = labels.sidebarDrawerContainerIds,
            sidebarThreadItemIds = labels.sidebarThreadItemIds
        )
        assertNull(result)
    }

    @Test
    fun findSidebarProfileCandidate_whenProfileRowContainsNestedSettingsButton_selectsProfileRowAndIgnoresSettingsButton() {
        val labels = GeminiAccountSwitchNodeLabels()
        val drawerContainer = GeminiSidebarProfileCandidate(
            viewIdResourceName = "com.google.android.googlequicksearchbox:id/assistant_robin_side_nav_host_drawer_container",
            bounds = NodeBounds(left = 0, top = 0, right = 1080, bottom = 2340)
        )
        val nestedSettingsButton = GeminiSidebarProfileCandidate(
            className = "android.view.View",
            childDescriptions = listOf("설정"),
            isClickable = true,
            isCheckable = false,
            isInsideScrollable = false,
            bounds = NodeBounds(left = 917, top = 2088, right = 1043, bottom = 2214)
        )
        val footerProfileRow = GeminiSidebarProfileCandidate(
            className = "android.view.View",
            childTexts = listOf("테스트사용자", "PLUS"),
            childDescriptions = listOf("설정"),
            isClickable = true,
            isCheckable = false,
            isInsideScrollable = false,
            bounds = NodeBounds(left = 21, top = 2088, right = 1059, bottom = 2214)
        )

        val result = GeminiSidebarProfileMatcher.findSidebarProfileCandidate(
            candidates = listOf(drawerContainer, footerProfileRow, nestedSettingsButton),
            closeSidebarCandidates = labels.closeSidebarCandidates,
            sidebarDrawerContainerIds = labels.sidebarDrawerContainerIds,
            sidebarThreadItemIds = labels.sidebarThreadItemIds
        )
        assertEquals(footerProfileRow, result)
    }

    @Test
    fun toolbarProfileTapCalculator_returnsProfileCenterForHydrogenZeroState() {
        val toolbarBounds = NodeBounds(left = 0, top = 0, right = 1080, bottom = 265)
        val tempChatBounds = NodeBounds(left = 784, top = 118, right = 910, bottom = 244)
        val rightGroupBounds = NodeBounds(left = 784, top = 117, right = 1037, bottom = 244)

        val tapPoint = GeminiToolbarProfileTapCalculator.calculateZeroStateProfileTapPoint(
            toolbarBounds = toolbarBounds,
            tempChatClickableBounds = tempChatBounds,
            rightGroupContainerBounds = rightGroupBounds
        )
        assertNotNull(tapPoint)
        assertEquals(973.5f, tapPoint!!.first, 0.01f)
        assertEquals(181.0f, tapPoint.second, 0.01f)
    }

    @Test
    fun toolbarProfileTapCalculator_returnsProfileCenterForFreeAccountWithUpgradeButton() {
        val toolbarBounds = NodeBounds(left = 0, top = 0, right = 1080, bottom = 265)
        val tempChatBounds = NodeBounds(left = 555, top = 118, right = 681, bottom = 244)
        val upgradeButtonBounds = NodeBounds(left = 681, top = 120, right = 910, bottom = 246)
        val rightGroupBounds = NodeBounds(left = 555, top = 117, right = 1037, bottom = 244)

        val tapPoint = GeminiToolbarProfileTapCalculator.calculateZeroStateProfileTapPoint(
            toolbarBounds = toolbarBounds,
            tempChatClickableBounds = tempChatBounds,
            rightGroupContainerBounds = rightGroupBounds,
            siblingClickableBoundsInGroup = listOf(upgradeButtonBounds)
        )
        assertNotNull(tapPoint)
        assertEquals(973.5f, tapPoint!!.first, 0.01f)
        assertEquals(181.0f, tapPoint.second, 0.01f)
    }

    @Test
    fun toolbarProfileTapCalculator_returnsNullWhenSiblingExistsOrSpaceInsufficient() {
        val toolbarBounds = NodeBounds(left = 0, top = 0, right = 1080, bottom = 265)
        val tempChatBounds = NodeBounds(left = 784, top = 118, right = 910, bottom = 244)
        val rightGroupBounds = NodeBounds(left = 784, top = 117, right = 1037, bottom = 244)

        val withMoreOptionsSibling = GeminiToolbarProfileTapCalculator.calculateZeroStateProfileTapPoint(
            toolbarBounds = toolbarBounds,
            tempChatClickableBounds = tempChatBounds,
            rightGroupContainerBounds = rightGroupBounds,
            siblingClickableBoundsInGroup = listOf(
                NodeBounds(left = 911, top = 118, right = 1037, bottom = 244)
            )
        )
        assertNull(withMoreOptionsSibling)

        val narrowGroup = GeminiToolbarProfileTapCalculator.calculateZeroStateProfileTapPoint(
            toolbarBounds = toolbarBounds,
            tempChatClickableBounds = tempChatBounds,
            rightGroupContainerBounds = NodeBounds(left = 784, top = 117, right = 930, bottom = 244)
        )
        assertNull(narrowGroup)
    }

    @Test
    fun entryPlanner_idleNewUi_tapsTopProfileWithoutOpeningSidebar() {
        val action = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = GeminiAccountSwitchScreenSnapshot(
                hasZeroStateToolbarProfile = true,
                hasOpenSidebarButton = true
            ),
            state = GeminiAccountSwitchEntryState()
        )
        assertEquals(GeminiAccountSwitchEntryAction.TapZeroStateToolbarProfile, action)
    }

    @Test
    fun entryPlanner_idleLegacyUi_waitsGracePeriodThenOpensSidebarAndClicksProfileCard() {
        val legacyIdleSnapshot = GeminiAccountSwitchScreenSnapshot(
            hasOpenSidebarButton = true
        )

        val duringGrace = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = legacyIdleSnapshot,
            state = GeminiAccountSwitchEntryState(newUiObservationElapsedMs = 250L)
        )
        assertEquals(GeminiAccountSwitchEntryAction.WaitForNewUiRender, duringGrace)

        val afterGrace = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = legacyIdleSnapshot,
            state = GeminiAccountSwitchEntryState(
                newUiObservationElapsedMs = GeminiAccountSwitchEntryPlanner.NEW_UI_FALLBACK_GRACE_MS
            )
        )
        assertEquals(GeminiAccountSwitchEntryAction.ClickOpenSidebar, afterGrace)

        val sidebarOpenLegacy = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = GeminiAccountSwitchScreenSnapshot(
                isSidebarOpen = true,
                hasSidebarProfileCard = true
            ),
            state = GeminiAccountSwitchEntryState(sidebarOpenedForLegacyFallback = true)
        )
        assertEquals(GeminiAccountSwitchEntryAction.ClickSidebarProfileCard, sidebarOpenLegacy)
    }

    @Test
    fun entryPlanner_delayedNewUiRenderWithinGrace_tapsTopProfileWithoutOpeningSidebar() {
        val initialBlank = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = GeminiAccountSwitchScreenSnapshot(hasOpenSidebarButton = true),
            state = GeminiAccountSwitchEntryState(newUiObservationElapsedMs = 300L)
        )
        assertEquals(GeminiAccountSwitchEntryAction.WaitForNewUiRender, initialBlank)

        val renderedNewUi = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = GeminiAccountSwitchScreenSnapshot(
                hasZeroStateToolbarProfile = true,
                hasOpenSidebarButton = true
            ),
            state = GeminiAccountSwitchEntryState(newUiObservationElapsedMs = 350L)
        )
        assertEquals(GeminiAccountSwitchEntryAction.TapZeroStateToolbarProfile, renderedNewUi)
    }

    @Test
    fun entryPlanner_sidebarOpenNewUi_clicksChatFabFirst() {
        val action = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = GeminiAccountSwitchScreenSnapshot(
                isSidebarOpen = true,
                hasSidebarChatFab = true,
                hasSidebarProfileCard = false
            ),
            state = GeminiAccountSwitchEntryState()
        )
        assertEquals(GeminiAccountSwitchEntryAction.ClickSidebarChatFab, action)
    }

    @Test
    fun entryPlanner_sidebarOpenLegacyUi_clicksProfileCardImmediatelyWithoutGraceWait() {
        val action = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = GeminiAccountSwitchScreenSnapshot(
                isSidebarOpen = true,
                hasSidebarChatFab = false,
                hasSidebarProfileCard = true
            ),
            state = GeminiAccountSwitchEntryState(newUiObservationElapsedMs = 0L)
        )
        assertEquals(GeminiAccountSwitchEntryAction.ClickSidebarProfileCard, action)
    }

    @Test
    fun entryPlanner_inChatNewUi_clicksToolbarNewChatThenTapsZeroStateProfile() {
        val inChatAction = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = GeminiAccountSwitchScreenSnapshot(
                hasToolbarNewChat = true,
                hasOpenSidebarButton = true
            ),
            state = GeminiAccountSwitchEntryState()
        )
        assertEquals(GeminiAccountSwitchEntryAction.ClickToolbarNewChat, inChatAction)

        val zeroStateAction = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = GeminiAccountSwitchScreenSnapshot(
                hasZeroStateToolbarProfile = true,
                hasOpenSidebarButton = true
            ),
            state = GeminiAccountSwitchEntryState(
                toolbarNewChatAttemptCount = 1,
                newUiObservationElapsedMs = 0L
            )
        )
        assertEquals(GeminiAccountSwitchEntryAction.TapZeroStateToolbarProfile, zeroStateAction)
    }

    @Test
    fun entryPlanner_inChatLegacyUi_fallsBackToSidebarAfterToolbarNewChatAndGrace() {
        val step1 = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = GeminiAccountSwitchScreenSnapshot(
                hasToolbarNewChat = true,
                hasOpenSidebarButton = true
            ),
            state = GeminiAccountSwitchEntryState()
        )
        assertEquals(GeminiAccountSwitchEntryAction.ClickToolbarNewChat, step1)

        val step2Grace = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = GeminiAccountSwitchScreenSnapshot(
                hasToolbarNewChat = false,
                hasOpenSidebarButton = true
            ),
            state = GeminiAccountSwitchEntryState(
                toolbarNewChatAttemptCount = 1,
                newUiObservationElapsedMs = 200L
            )
        )
        assertEquals(GeminiAccountSwitchEntryAction.WaitForNewUiRender, step2Grace)

        val step3FallbackSidebar = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = GeminiAccountSwitchScreenSnapshot(
                hasToolbarNewChat = false,
                hasOpenSidebarButton = true
            ),
            state = GeminiAccountSwitchEntryState(
                toolbarNewChatAttemptCount = 1,
                newUiObservationElapsedMs = GeminiAccountSwitchEntryPlanner.NEW_UI_FALLBACK_GRACE_MS
            )
        )
        assertEquals(GeminiAccountSwitchEntryAction.ClickOpenSidebar, step3FallbackSidebar)
    }

    @Test
    fun entryPlanner_alwaysOpenSidebarMode_tapsZeroStateProfileAfterChatFabWithoutLooping() {
        val afterFabSnapshot = GeminiAccountSwitchScreenSnapshot(
            isSidebarOpen = true,
            hasSidebarChatFab = true,
            hasZeroStateToolbarProfile = true
        )
        val action = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = afterFabSnapshot,
            state = GeminiAccountSwitchEntryState(
                sidebarHasNoProfileCard = true,
                sidebarChatFabAttemptCount = 1
            )
        )
        assertEquals(GeminiAccountSwitchEntryAction.TapZeroStateToolbarProfile, action)
    }

    @Test
    fun entryPlanner_crossUiSwitch_resetsStateToPreferNewUiAgain() {
        val afterLegacySwitchFreshState = GeminiAccountSwitchEntryState()
        val action = GeminiAccountSwitchEntryPlanner.decide(
            snapshot = GeminiAccountSwitchScreenSnapshot(
                hasExplicitProfileButton = true,
                hasOpenSidebarButton = true
            ),
            state = afterLegacySwitchFreshState
        )
        assertEquals(GeminiAccountSwitchEntryAction.ClickExplicitProfileButton, action)
    }

    @Test
    fun entryPlanner_coldStartRetriesAndProgressiveCooldown() {
        assertEquals(6, GeminiAccountSwitchEntryPlanner.MAX_ZERO_STATE_PROFILE_ATTEMPTS)
        assertEquals(650L, GeminiAccountSwitchEntryPlanner.profileTapCooldownMillis(0))
        assertEquals(650L, GeminiAccountSwitchEntryPlanner.profileTapCooldownMillis(1))
        assertEquals(1_000L, GeminiAccountSwitchEntryPlanner.profileTapCooldownMillis(2))
        assertEquals(1_000L, GeminiAccountSwitchEntryPlanner.profileTapCooldownMillis(5))
    }

    @Test
    fun entryPlanner_whenDirectProfileAttemptsExhausted_probesLegacyUiInsteadOfDeadlocking() {
        val zeroStateSnapshot = GeminiAccountSwitchScreenSnapshot(
            hasZeroStateToolbarProfile = true,
            hasOpenSidebarButton = true
        )
        val exhaustedState = GeminiAccountSwitchEntryState(
            directProfileAttemptCount = GeminiAccountSwitchEntryPlanner.MAX_ZERO_STATE_PROFILE_ATTEMPTS,
            newUiObservationElapsedMs = GeminiAccountSwitchEntryPlanner.NEW_UI_FALLBACK_GRACE_MS
        )

        assertFalse(GeminiAccountSwitchEntryPlanner.hasActiveNewUiAction(zeroStateSnapshot, exhaustedState))
        assertTrue(GeminiAccountSwitchEntryPlanner.shouldProbeLegacyUi(zeroStateSnapshot, exhaustedState))
        assertEquals(
            GeminiAccountSwitchEntryAction.ClickOpenSidebar,
            GeminiAccountSwitchEntryPlanner.decide(zeroStateSnapshot, exhaustedState)
        )
    }

    @Test
    fun toolbarProfileTapCalculator_returnsProfileCenterForTabletNewUiZeroState() {
        val toolbarBounds = NodeBounds(left = 0, top = 54, right = 865, bottom = 166)
        val tempChatBounds = NodeBounds(left = 669, top = 68, right = 753, bottom = 152)
        val rightGroupBounds = NodeBounds(left = 669, top = 68, right = 837, bottom = 152)

        val tapPoint = GeminiToolbarProfileTapCalculator.calculateZeroStateProfileTapPoint(
            toolbarBounds = toolbarBounds,
            tempChatClickableBounds = tempChatBounds,
            rightGroupContainerBounds = rightGroupBounds
        )
        assertNotNull(tapPoint)
        assertEquals(795.0f, tapPoint!!.first, 0.01f)
        assertEquals(110.0f, tapPoint.second, 0.01f)
    }

    @Test
    fun accountRowVisibilityPolicy_excludesBottomNavOverlapAndAllowsCenteredRow() {
        val scrollBounds = NodeBounds(left = 0, top = 224, right = 1080, bottom = 2340)
        val bottomNavOverlapRow = NodeBounds(left = 42, top = 2180, right = 1038, bottom = 2327)
        val centeredRow = NodeBounds(left = 42, top = 1100, right = 1038, bottom = 1247)

        assertFalse(GeminiAccountRowVisibilityPolicy.isRowCenterWithinSafeViewport(bottomNavOverlapRow, scrollBounds))
        assertTrue(GeminiAccountRowVisibilityPolicy.isRowCenterWithinSafeViewport(centeredRow, scrollBounds))
    }

    @Test
    fun accountRowVisibilityPolicy_disallowsPartialFallbackWhenEmailSpecified() {
        assertFalse(GeminiAccountRowVisibilityPolicy.shouldAllowPartialFallback("asambrive25@gmail.com"))
        assertTrue(GeminiAccountRowVisibilityPolicy.shouldAllowPartialFallback(""))
        assertTrue(GeminiAccountRowVisibilityPolicy.shouldAllowPartialFallback("   "))
    }

    @Test
    fun foregroundWaitPolicy_returnsReadyImmediatelyWhenUiReady() {
        val action = GeminiForegroundWaitPolicy.decide(
            elapsedMs = 20_000L,
            sinceLastLaunchMs = 20_000L,
            relaunchCount = GeminiForegroundWaitPolicy.MAX_GEMINI_RELAUNCH_ATTEMPTS,
            isUiReady = true,
            isGeminiForeground = false,
            isTrampolinePackage = true,
            foregroundElapsedMs = 0L,
            nodeCount = 0
        )
        assertEquals(GeminiForegroundWaitAction.Ready, action)
    }

    @Test
    fun foregroundWaitPolicy_relaunchesAfterCooldownUpToMaxThenTimesOut() {
        val relaunchAction = GeminiForegroundWaitPolicy.decide(
            elapsedMs = GeminiForegroundWaitPolicy.GEMINI_RELAUNCH_COOLDOWN_MS,
            sinceLastLaunchMs = GeminiForegroundWaitPolicy.GEMINI_RELAUNCH_COOLDOWN_MS,
            relaunchCount = 0,
            isUiReady = false,
            isGeminiForeground = false,
            isTrampolinePackage = false,
            foregroundElapsedMs = 0L,
            nodeCount = 10
        )
        val waitWhenMaxRelaunched = GeminiForegroundWaitPolicy.decide(
            elapsedMs = GeminiForegroundWaitPolicy.FOREGROUND_WAIT_TIMEOUT_MS - 400L,
            sinceLastLaunchMs = 5_000L,
            relaunchCount = GeminiForegroundWaitPolicy.MAX_GEMINI_RELAUNCH_ATTEMPTS,
            isUiReady = false,
            isGeminiForeground = false,
            isTrampolinePackage = false,
            foregroundElapsedMs = 0L,
            nodeCount = 10
        )
        val timeoutAction = GeminiForegroundWaitPolicy.decide(
            elapsedMs = GeminiForegroundWaitPolicy.FOREGROUND_WAIT_TIMEOUT_MS,
            sinceLastLaunchMs = 5_000L,
            relaunchCount = GeminiForegroundWaitPolicy.MAX_GEMINI_RELAUNCH_ATTEMPTS,
            isUiReady = false,
            isGeminiForeground = false,
            isTrampolinePackage = false,
            foregroundElapsedMs = 0L,
            nodeCount = 10
        )

        assertEquals(GeminiForegroundWaitAction.Relaunch, relaunchAction)
        assertEquals(GeminiForegroundWaitAction.Wait(400L), waitWhenMaxRelaunched)
        assertEquals(GeminiForegroundWaitAction.Timeout, timeoutAction)
    }

    @Test
    fun foregroundWaitPolicy_capsWaitDelayToRemainingRelaunchCooldown() {
        val action = GeminiForegroundWaitPolicy.decide(
            elapsedMs = 1_750L,
            sinceLastLaunchMs = GeminiForegroundWaitPolicy.GEMINI_RELAUNCH_COOLDOWN_MS - 50L,
            relaunchCount = 0,
            isUiReady = false,
            isGeminiForeground = false,
            isTrampolinePackage = false,
            foregroundElapsedMs = 0L,
            nodeCount = 0
        )
        assertEquals(GeminiForegroundWaitAction.Wait(50L), action)
    }

    @Test
    fun foregroundWaitPolicy_neverReturnsReadyFallbackOnTrampolinePackage() {
        val action = GeminiForegroundWaitPolicy.decide(
            elapsedMs = 10_000L,
            sinceLastLaunchMs = 10_000L,
            relaunchCount = 0,
            isUiReady = false,
            isGeminiForeground = true,
            isTrampolinePackage = true,
            foregroundElapsedMs = 10_000L,
            nodeCount = 20
        )
        assertTrue(action is GeminiForegroundWaitAction.Wait)
    }

    @Test
    fun foregroundWaitPolicy_usesLongerFallbackForSparseColdStartSplash() {
        val sparseBeforeLimit = GeminiForegroundWaitPolicy.decide(
            elapsedMs = GeminiForegroundWaitPolicy.COLD_START_READY_FALLBACK_MS - 1L,
            sinceLastLaunchMs = GeminiForegroundWaitPolicy.COLD_START_READY_FALLBACK_MS - 1L,
            relaunchCount = 0,
            isUiReady = false,
            isGeminiForeground = true,
            isTrampolinePackage = false,
            foregroundElapsedMs = GeminiForegroundWaitPolicy.COLD_START_READY_FALLBACK_MS - 1L,
            nodeCount = GeminiForegroundWaitPolicy.MIN_CONTENT_NODE_COUNT
        )
        val sparseAtLimit = GeminiForegroundWaitPolicy.decide(
            elapsedMs = GeminiForegroundWaitPolicy.COLD_START_READY_FALLBACK_MS,
            sinceLastLaunchMs = GeminiForegroundWaitPolicy.COLD_START_READY_FALLBACK_MS,
            relaunchCount = 0,
            isUiReady = false,
            isGeminiForeground = true,
            isTrampolinePackage = false,
            foregroundElapsedMs = GeminiForegroundWaitPolicy.COLD_START_READY_FALLBACK_MS,
            nodeCount = GeminiForegroundWaitPolicy.MIN_CONTENT_NODE_COUNT
        )
        val populatedBeforeLimit = GeminiForegroundWaitPolicy.decide(
            elapsedMs = GeminiForegroundWaitPolicy.FOREGROUND_READY_FALLBACK_MS - 1L,
            sinceLastLaunchMs = GeminiForegroundWaitPolicy.FOREGROUND_READY_FALLBACK_MS - 1L,
            relaunchCount = 0,
            isUiReady = false,
            isGeminiForeground = true,
            isTrampolinePackage = false,
            foregroundElapsedMs = GeminiForegroundWaitPolicy.FOREGROUND_READY_FALLBACK_MS - 1L,
            nodeCount = GeminiForegroundWaitPolicy.MIN_CONTENT_NODE_COUNT + 1
        )
        val populatedAtLimit = GeminiForegroundWaitPolicy.decide(
            elapsedMs = GeminiForegroundWaitPolicy.FOREGROUND_READY_FALLBACK_MS,
            sinceLastLaunchMs = GeminiForegroundWaitPolicy.FOREGROUND_READY_FALLBACK_MS,
            relaunchCount = 0,
            isUiReady = false,
            isGeminiForeground = true,
            isTrampolinePackage = false,
            foregroundElapsedMs = GeminiForegroundWaitPolicy.FOREGROUND_READY_FALLBACK_MS,
            nodeCount = GeminiForegroundWaitPolicy.MIN_CONTENT_NODE_COUNT + 1
        )

        assertTrue(sparseBeforeLimit is GeminiForegroundWaitAction.Wait)
        assertEquals(GeminiForegroundWaitAction.ReadyFallback, sparseAtLimit)
        assertTrue(populatedBeforeLimit is GeminiForegroundWaitAction.Wait)
        assertEquals(GeminiForegroundWaitAction.ReadyFallback, populatedAtLimit)
    }
}
