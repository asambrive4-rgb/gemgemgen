// 역할: 코루틴·이벤트 반응형 대기 및 격리된 구형 UI 폴백으로 Gemini Google 계정 자동 전환(앱 실행 → 프로필 메뉴 열기 → 계정 목록 펼치기 → 선택·검증 → 복귀)을 오케스트레이션합니다.
package com.example.gemgemgen.automation.android

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.example.gemgemgen.automation.domain.AutomationRetryWaitPolicy
import com.example.gemgemgen.automation.domain.GeminiAccountMatcher
import com.example.gemgemgen.automation.usecase.SwitchGeminiAccountResult
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

internal class GeminiAccountSwitchAutomation(
    private val targetEmail: String,
    private val targetAlias: String,
    private val returnToHostApp: Boolean,
    private val nodeFinder: GeminiAccountSwitchNodeFinder,
    private val performBack: () -> Boolean,
    private val tapCoordinates: (Float, Float, (() -> Unit)?) -> Boolean,
    private val launchGemini: () -> Boolean,
    private val launchHostApp: () -> Boolean,
    private val waitForNextCheck: suspend (Long) -> Unit = { delay(it) }
) {
    private val displayLabel: String
        get() = targetAlias.trim().ifBlank { targetEmail.trim().ifBlank { "선택한 계정" } }

    suspend fun execute(): SwitchGeminiAccountResult {
        if (targetEmail.isBlank() && targetAlias.isBlank()) {
            return SwitchGeminiAccountResult.Failure("전환할 계정 정보가 비어 있습니다.")
        }
        if (!launchGemini()) {
            return SwitchGeminiAccountResult.Failure("Gemini 앱을 실행하지 못했습니다.")
        }

        waitForGeminiForeground()?.let { return it }
        openProfileMenu()?.let { return it }

        when (val expandOutcome = checkOrExpandAccounts()) {
            ExpandAccountsOutcome.AlreadyMatched -> {
                closeMenuIfVisible()
                returnToHostAppIfNeeded()
                return SwitchGeminiAccountResult.Success
            }
            ExpandAccountsOutcome.Expanded -> Unit
            is ExpandAccountsOutcome.Failed -> {
                return SwitchGeminiAccountResult.Failure(expandOutcome.reason)
            }
        }

        return when (val selectOutcome = selectTargetAccountAndVerify()) {
            SelectAccountOutcome.Switched -> {
                returnToHostAppIfNeeded()
                SwitchGeminiAccountResult.Success
            }
            SelectAccountOutcome.AlreadyMatched -> {
                closeMenuIfVisible()
                returnToHostAppIfNeeded()
                SwitchGeminiAccountResult.Success
            }
            is SelectAccountOutcome.Failed -> {
                SwitchGeminiAccountResult.Failure(selectOutcome.reason)
            }
        }
    }

    private suspend fun waitForGeminiForeground(): SwitchGeminiAccountResult.Failure? {
        val startedAt = SystemClock.uptimeMillis()
        while (true) {
            if (nodeFinder.isGeminiForeground() || nodeFinder.isGeminiScreenVisible(nodeFinder.allNodes())) {
                return null
            }
            val nextDelay = AutomationRetryWaitPolicy.nextDelayMillis(SystemClock.uptimeMillis() - startedAt)
                ?: return SwitchGeminiAccountResult.Failure("Gemini 화면을 열지 못했습니다.")
            waitForNextCheck(nextDelay)
        }
    }

    private suspend fun openProfileMenu(): SwitchGeminiAccountResult.Failure? {
        val startedAt = SystemClock.uptimeMillis()
        var lastProfileTapAtMillis = 0L
        var lastSidebarTapAtMillis = 0L
        var directToolbarProfileAttemptCount = 0
        var toolbarNewChatAttemptCount = 0
        var sidebarChatFabAttemptCount = 0
        var newUiObservationStartedAtMillis = 0L

        // region [LEGACY FALLBACK: 구형 UI 폴백 상태 변수 — 추후 구형 UI 제거 시 삭제 가능]
        var profileTapAttemptCount = 0
        var openSidebarAttemptCount = 0
        var sidebarHasNoProfileCard = false
        var sidebarOpenedForLegacyFallback = false
        // endregion

        while (true) {
            val nodeList = nodeFinder.allNodes().toList()
            val nodes = nodeList.asSequence()

            val isBentoVisible = nodeFinder.isBentoMenuVisible(nodes)
            val isSidebarOpen = if (!isBentoVisible) nodeFinder.isSidebarCurrentlyOpen(nodes) else false
            val sidebarChatFab = if (isSidebarOpen) {
                nodeFinder.findSidebarChatFabNode(nodeList, assumeSidebarOpen = true)
            } else {
                null
            }
            val explicitProfileNode = if (!isBentoVisible && (!isSidebarOpen || sidebarHasNoProfileCard)) {
                nodeFinder.findExplicitProfileButtonNode(nodes)
            } else {
                null
            }
            val zeroStateTap = if (!isBentoVisible && (!isSidebarOpen || sidebarHasNoProfileCard) && explicitProfileNode == null) {
                nodeFinder.findZeroStateToolbarProfileTapPoint(nodes)
            } else {
                null
            }
            val toolbarNewChatNode = if (!isBentoVisible && !isSidebarOpen && explicitProfileNode == null && zeroStateTap == null) {
                nodeFinder.findToolbarNewChatNode(nodes)
            } else {
                null
            }

            val now = SystemClock.uptimeMillis()
            val preliminarySnapshot = GeminiAccountSwitchScreenSnapshot(
                isBentoMenuVisible = isBentoVisible,
                isSidebarOpen = isSidebarOpen,
                hasSidebarChatFab = sidebarChatFab != null,
                hasExplicitProfileButton = explicitProfileNode != null,
                hasZeroStateToolbarProfile = zeroStateTap != null,
                hasToolbarNewChat = toolbarNewChatNode != null
            )
            val elapsedBeforeLegacyProbe = if (newUiObservationStartedAtMillis == 0L) {
                now - startedAt
            } else {
                now - newUiObservationStartedAtMillis
            }
            val preliminaryState = GeminiAccountSwitchEntryState(
                sidebarHasNoProfileCard = sidebarHasNoProfileCard,
                sidebarOpenedForLegacyFallback = sidebarOpenedForLegacyFallback,
                directProfileAttemptCount = directToolbarProfileAttemptCount,
                toolbarNewChatAttemptCount = toolbarNewChatAttemptCount,
                sidebarChatFabAttemptCount = sidebarChatFabAttemptCount,
                newUiObservationElapsedMs = elapsedBeforeLegacyProbe
            )

            // 신규 UI 진입 경로가 아직 유효한 평소 경로에서는 구형 UI 탐색을 완전히 건너뜁니다.
            // 신규 UI 미발견 또는 시도 횟수 소진 + 유예 시간 경과 시에만 격리된 구형 폴백 탐색을 실행합니다.
            val shouldProbeLegacyUi = GeminiAccountSwitchEntryPlanner.shouldProbeLegacyUi(
                snapshot = preliminarySnapshot,
                state = preliminaryState
            )

            val legacyProbe = if (shouldProbeLegacyUi) {
                probeLegacyProfileMenuNodes(
                    nodes = nodes,
                    isBentoVisible = isBentoVisible,
                    isSidebarOpen = isSidebarOpen,
                    sidebarChatFab = sidebarChatFab,
                    sidebarHasNoProfileCard = sidebarHasNoProfileCard,
                    explicitProfileNode = explicitProfileNode,
                    zeroStateTap = zeroStateTap,
                    toolbarNewChatNode = toolbarNewChatNode
                )
            } else {
                LegacyProfileMenuProbe.EMPTY
            }
            val sidebarProfileNode = legacyProbe.sidebarProfileNode
            val openSidebarNode = legacyProbe.openSidebarNode
            val toolbarSidebarTapPoint = legacyProbe.toolbarSidebarTapPoint
            val fallbackToolbarProfileTapPoint = legacyProbe.fallbackToolbarProfileTapPoint

            val hasObservableUi = isSidebarOpen ||
                explicitProfileNode != null ||
                zeroStateTap != null ||
                toolbarNewChatNode != null ||
                legacyProbe.hasAnyMatch
            if (hasObservableUi && newUiObservationStartedAtMillis == 0L) {
                newUiObservationStartedAtMillis = now
            }
            val elapsedObservationMs = if (newUiObservationStartedAtMillis == 0L) {
                now - startedAt
            } else {
                now - newUiObservationStartedAtMillis
            }

            val action = GeminiAccountSwitchEntryPlanner.decide(
                snapshot = GeminiAccountSwitchScreenSnapshot(
                    isBentoMenuVisible = isBentoVisible,
                    isSidebarOpen = isSidebarOpen,
                    hasSidebarChatFab = sidebarChatFab != null,
                    hasSidebarProfileCard = sidebarProfileNode != null,
                    hasExplicitProfileButton = explicitProfileNode != null,
                    hasZeroStateToolbarProfile = zeroStateTap != null,
                    hasToolbarNewChat = toolbarNewChatNode != null,
                    hasOpenSidebarButton = openSidebarNode != null,
                    hasToolbarSidebarTapPoint = toolbarSidebarTapPoint != null,
                    hasFallbackToolbarProfile = fallbackToolbarProfileTapPoint != null
                ),
                state = GeminiAccountSwitchEntryState(
                    sidebarHasNoProfileCard = sidebarHasNoProfileCard,
                    sidebarOpenedForLegacyFallback = sidebarOpenedForLegacyFallback,
                    directProfileAttemptCount = directToolbarProfileAttemptCount,
                    toolbarNewChatAttemptCount = toolbarNewChatAttemptCount,
                    sidebarChatFabAttemptCount = sidebarChatFabAttemptCount,
                    newUiObservationElapsedMs = elapsedObservationMs
                )
            )

            val failureMessage: String = when (action) {
                GeminiAccountSwitchEntryAction.ProceedToCheckAccounts -> return null

                GeminiAccountSwitchEntryAction.ClickSidebarChatFab -> {
                    val fabNode = sidebarChatFab
                    sidebarHasNoProfileCard = true
                    if (fabNode != null && now - lastSidebarTapAtMillis >= SIDEBAR_TAP_COOLDOWN_MS) {
                        lastSidebarTapAtMillis = now
                        val useAccessibilityClick = sidebarChatFabAttemptCount < ACCESSIBILITY_CLICK_ATTEMPTS
                        sidebarChatFabAttemptCount += 1
                        newUiObservationStartedAtMillis = 0L
                        if (clickOrTapNode(fabNode, useAccessibilityClick)) {
                            delay(POST_SIDEBAR_OPEN_SETTLE_MS)
                            continue
                        }
                    }
                    "사이드바 '채팅' 버튼 전환을 대기하고 있습니다."
                }

                GeminiAccountSwitchEntryAction.ClickExplicitProfileButton -> {
                    val profileNode = explicitProfileNode
                    val cooldownMs = GeminiAccountSwitchEntryPlanner.profileTapCooldownMillis(directToolbarProfileAttemptCount)
                    if (profileNode != null && now - lastProfileTapAtMillis >= cooldownMs) {
                        lastProfileTapAtMillis = now
                        val useAccessibilityClick = directToolbarProfileAttemptCount < ACCESSIBILITY_CLICK_ATTEMPTS
                        directToolbarProfileAttemptCount += 1
                        if (clickOrTapNode(profileNode, useAccessibilityClick)) {
                            delay(POST_TAP_SETTLE_MS)
                            continue
                        }
                    }
                    "Google 프로필 메뉴를 열지 못했습니다."
                }

                GeminiAccountSwitchEntryAction.TapZeroStateToolbarProfile -> {
                    val tapPoint = zeroStateTap
                    val cooldownMs = GeminiAccountSwitchEntryPlanner.profileTapCooldownMillis(directToolbarProfileAttemptCount)
                    if (tapPoint != null && now - lastProfileTapAtMillis >= cooldownMs) {
                        lastProfileTapAtMillis = now
                        directToolbarProfileAttemptCount += 1
                        tapAndAwait(tapPoint.first, tapPoint.second)
                        delay(POST_TAP_SETTLE_MS)
                        continue
                    }
                    "Google 프로필 메뉴를 열지 못했습니다."
                }

                GeminiAccountSwitchEntryAction.ClickToolbarNewChat -> {
                    val newChatNode = toolbarNewChatNode
                    if (newChatNode != null && now - lastSidebarTapAtMillis >= SIDEBAR_TAP_COOLDOWN_MS) {
                        lastSidebarTapAtMillis = now
                        // 이미지 채팅방은 렌더링 중 접근성 클릭이 무시될 수 있어, 첫 시도만 접근성 클릭을 쓰고 이후엔 좌표 탭으로 전환
                        val useAccessibilityClick = toolbarNewChatAttemptCount < ACCESSIBILITY_CLICK_ATTEMPTS
                        toolbarNewChatAttemptCount += 1
                        newUiObservationStartedAtMillis = 0L
                        if (clickOrTapNode(newChatNode, useAccessibilityClick)) {
                            delay(POST_SIDEBAR_OPEN_SETTLE_MS)
                            continue
                        }
                    }
                    "새 채팅 화면으로 전환 대기 중입니다."
                }

                GeminiAccountSwitchEntryAction.WaitForNewUiRender -> {
                    "신규 UI 프로필 버튼 확인 중입니다."
                }

                // region [LEGACY FALLBACK: 구형 UI 진입 액션 처리 — 추후 구형 UI 제거 시 이 분기들 통째로 삭제 가능]
                GeminiAccountSwitchEntryAction.ClickSidebarProfileCard -> {
                    val profileNode = sidebarProfileNode
                    if (profileNode != null && now - lastProfileTapAtMillis >= PROFILE_TAP_COOLDOWN_MS) {
                        lastProfileTapAtMillis = now
                        val useAccessibilityClick = profileTapAttemptCount < ACCESSIBILITY_CLICK_ATTEMPTS
                        profileTapAttemptCount += 1
                        val clicked = useAccessibilityClick && AccessibilityNodeTraversal.clickNodeOrParent(
                            profileNode,
                            maxDepth = MAX_ANCESTOR_SEARCH_DEPTH
                        )
                        if (clicked) {
                            delay(POST_TAP_SETTLE_MS)
                            continue
                        }
                        val tapPoint = nodeFinder.findSidebarProfileTapPoint(profileNode)
                        if (tapPoint != null) {
                            tapAndAwait(tapPoint.first, tapPoint.second)
                            delay(POST_TAP_SETTLE_MS)
                            continue
                        }
                    }
                    "사이드바 하단 Google 프로필 메뉴를 열지 못했습니다."
                }

                GeminiAccountSwitchEntryAction.ClickOpenSidebar -> {
                    val openNode = openSidebarNode
                    if (openNode != null && now - lastSidebarTapAtMillis >= SIDEBAR_TAP_COOLDOWN_MS) {
                        lastSidebarTapAtMillis = now
                        sidebarOpenedForLegacyFallback = true
                        val useAccessibilityClick = openSidebarAttemptCount < ACCESSIBILITY_CLICK_ATTEMPTS
                        openSidebarAttemptCount += 1
                        if (clickOrTapNode(openNode, useAccessibilityClick)) {
                            delay(POST_SIDEBAR_OPEN_SETTLE_MS)
                            continue
                        }
                    }
                    "사이드바 열기 반응을 대기하고 있습니다."
                }

                GeminiAccountSwitchEntryAction.TapToolbarSidebar -> {
                    val tapPoint = toolbarSidebarTapPoint
                    if (tapPoint != null && now - lastSidebarTapAtMillis >= SIDEBAR_TAP_COOLDOWN_MS) {
                        lastSidebarTapAtMillis = now
                        sidebarOpenedForLegacyFallback = true
                        tapAndAwait(tapPoint.first, tapPoint.second)
                        delay(POST_SIDEBAR_OPEN_SETTLE_MS)
                        continue
                    }
                    "사이드바 열기 좌표 터치 후 대기 중입니다."
                }

                GeminiAccountSwitchEntryAction.TapFallbackToolbarProfile -> {
                    val tapPoint = fallbackToolbarProfileTapPoint
                    if (tapPoint != null && now - lastProfileTapAtMillis >= PROFILE_TAP_COOLDOWN_MS) {
                        lastProfileTapAtMillis = now
                        tapAndAwait(tapPoint.first, tapPoint.second)
                        delay(POST_TAP_SETTLE_MS)
                        continue
                    }
                    "Google 프로필 메뉴가 열리지 않았습니다."
                }
                // endregion

                is GeminiAccountSwitchEntryAction.Wait -> action.message
            }

            val nextDelay = AutomationRetryWaitPolicy.nextDelayMillis(SystemClock.uptimeMillis() - startedAt)
                ?: return SwitchGeminiAccountResult.Failure(failureMessage)
            waitForNextCheck(nextDelay)
        }
    }

    // region [LEGACY FALLBACK: 구형 UI 노드 탐색 격리 헬퍼 — 추후 구형 UI 제거 시 이 region 통째로 삭제 가능]
    private data class LegacyProfileMenuProbe(
        val sidebarProfileNode: AccessibilityNodeInfo? = null,
        val openSidebarNode: AccessibilityNodeInfo? = null,
        val toolbarSidebarTapPoint: Pair<Float, Float>? = null,
        val fallbackToolbarProfileTapPoint: Pair<Float, Float>? = null
    ) {
        val hasAnyMatch: Boolean
            get() = sidebarProfileNode != null ||
                openSidebarNode != null ||
                toolbarSidebarTapPoint != null ||
                fallbackToolbarProfileTapPoint != null

        companion object {
            val EMPTY = LegacyProfileMenuProbe()
        }
    }

    private fun probeLegacyProfileMenuNodes(
        nodes: Sequence<AccessibilityNodeInfo>,
        isBentoVisible: Boolean,
        isSidebarOpen: Boolean,
        sidebarChatFab: AccessibilityNodeInfo?,
        sidebarHasNoProfileCard: Boolean,
        explicitProfileNode: AccessibilityNodeInfo?,
        zeroStateTap: Pair<Float, Float>?,
        toolbarNewChatNode: AccessibilityNodeInfo?
    ): LegacyProfileMenuProbe {
        val sidebarProfileNode = if (isSidebarOpen && sidebarChatFab == null) {
            nodeFinder.findSidebarProfileNode(nodes)
        } else {
            null
        }
        val openSidebarNode = if (!isBentoVisible && !isSidebarOpen && !sidebarHasNoProfileCard) {
            nodeFinder.findOpenSidebarNode(nodes)
        } else {
            null
        }
        val toolbarSidebarTapPoint = if (!isBentoVisible && !isSidebarOpen && !sidebarHasNoProfileCard && openSidebarNode == null) {
            nodeFinder.findToolbarSidebarTapPoint(nodes)
        } else {
            null
        }
        val fallbackToolbarProfileTapPoint = if (!isBentoVisible && !isSidebarOpen &&
            explicitProfileNode == null && zeroStateTap == null && toolbarNewChatNode == null
        ) {
            nodeFinder.findToolbarProfileTapPoint(nodes)
        } else {
            null
        }
        return LegacyProfileMenuProbe(
            sidebarProfileNode = sidebarProfileNode,
            openSidebarNode = openSidebarNode,
            toolbarSidebarTapPoint = toolbarSidebarTapPoint,
            fallbackToolbarProfileTapPoint = fallbackToolbarProfileTapPoint
        )
    }
    // endregion

    private suspend fun checkOrExpandAccounts(): ExpandAccountsOutcome {
        val startedAt = SystemClock.uptimeMillis()
        var lastExpandTapAtMillis = 0L
        var expandAttemptCount = 0

        while (true) {
            val nodes = nodeFinder.allNodes().toList().asSequence()
            val headerCandidate = nodeFinder.extractCurrentHeaderCandidate(nodes)
            if (headerCandidate != null &&
                GeminiAccountMatcher.isExactMatch(headerCandidate, targetEmail, targetAlias)
            ) {
                return ExpandAccountsOutcome.AlreadyMatched
            }
            if (nodeFinder.isAccountListExpanded(nodes)) {
                return ExpandAccountsOutcome.Expanded
            }

            val headerContainer = nodeFinder.findAccountHeaderContainerNode(nodes)
            val expandTapPoint = nodeFinder.findExpandHeaderTapPoint(nodes, headerContainer)
            if (headerContainer != null || expandTapPoint != null) {
                val now = SystemClock.uptimeMillis()
                if (now - lastExpandTapAtMillis >= EXPAND_TAP_COOLDOWN_MS) {
                    lastExpandTapAtMillis = now
                    val currentAttempt = expandAttemptCount
                    expandAttemptCount += 1

                    val nodeClicked = currentAttempt == 0 && headerContainer != null &&
                        AccessibilityNodeTraversal.clickNodeOrParent(
                            headerContainer,
                            maxDepth = MAX_ANCESTOR_SEARCH_DEPTH
                        )
                    if (nodeClicked) {
                        delay(POST_EXPAND_SETTLE_MS)
                        continue
                    } else if (expandTapPoint != null) {
                        tapAndAwait(expandTapPoint.first, expandTapPoint.second)
                        delay(POST_EXPAND_SETTLE_MS)
                        continue
                    }
                }
            }

            val nextDelay = AutomationRetryWaitPolicy.nextDelayMillis(SystemClock.uptimeMillis() - startedAt)
                ?: return ExpandAccountsOutcome.Failed("Google 계정 목록을 펼치지 못했습니다.")
            delay(nextDelay)
        }
    }

    private suspend fun selectTargetAccountAndVerify(): SelectAccountOutcome {
        var accountRowClickAttemptCount = 0

        while (accountRowClickAttemptCount < MAX_ACCOUNT_ROW_CLICK_ATTEMPTS) {
            var startedAt = SystemClock.uptimeMillis()
            var scrollCount = 0

            while (true) {
                val nodes = nodeFinder.allNodes().toList().asSequence()
                val headerCandidate = nodeFinder.extractCurrentHeaderCandidate(nodes)
                if (headerCandidate != null &&
                    GeminiAccountMatcher.isExactMatch(headerCandidate, targetEmail, targetAlias)
                ) {
                    return SelectAccountOutcome.AlreadyMatched
                }

                val scoredRows = nodeFinder.findAvailableAccountRows(nodes)
                    .map { (rowNode, candidate) ->
                        Triple(
                            rowNode,
                            candidate,
                            GeminiAccountMatcher.scoreCandidate(candidate, targetEmail, targetAlias)
                        )
                    }

                val exactRow = scoredRows
                    .filter { (rowNode, _, score) ->
                        score >= GeminiAccountMatcher.EXACT_MATCH_THRESHOLD &&
                            nodeFinder.isRowSufficientlyVisible(rowNode)
                    }
                    .maxByOrNull { it.third }

                if (exactRow != null) {
                    val useAccessibilityClick = accountRowClickAttemptCount < ACCESSIBILITY_CLICK_ATTEMPTS
                    accountRowClickAttemptCount += 1
                    if (clickOrTapNode(exactRow.first, useAccessibilityClick)) {
                        when (waitForSwitchSettled()) {
                            SwitchSettledResult.Switched -> return SelectAccountOutcome.Switched
                            SwitchSettledResult.HeaderMatched -> return SelectAccountOutcome.AlreadyMatched
                            SwitchSettledResult.NotReflected -> break
                        }
                    }
                }

                val scrollableNode = nodeFinder.findBentoScrollableNode(nodes)
                if (scrollableNode != null && scrollCount < MAX_ACCOUNT_LIST_SCROLLS) {
                    val scrolled = scrollableNode.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) ||
                        scrollableNode.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                    scrollCount += 1
                    if (scrolled) {
                        startedAt = SystemClock.uptimeMillis()
                        delay(POST_SCROLL_SETTLE_MS)
                        continue
                    }
                }

                val headerScore = headerCandidate?.let {
                    GeminiAccountMatcher.scoreCandidate(it, targetEmail, targetAlias)
                } ?: 0
                val bestPartialRow = scoredRows
                    .filter { (rowNode, _, score) -> score > 0 && nodeFinder.isRowSufficientlyVisible(rowNode) }
                    .maxByOrNull { it.third }

                if (headerScore > 0 && (bestPartialRow == null || headerScore >= bestPartialRow.third)) {
                    return SelectAccountOutcome.AlreadyMatched
                }

                if (bestPartialRow != null) {
                    val useAccessibilityClick = accountRowClickAttemptCount < ACCESSIBILITY_CLICK_ATTEMPTS
                    accountRowClickAttemptCount += 1
                    if (clickOrTapNode(bestPartialRow.first, useAccessibilityClick)) {
                        when (waitForSwitchSettled()) {
                            SwitchSettledResult.Switched -> return SelectAccountOutcome.Switched
                            SwitchSettledResult.HeaderMatched -> return SelectAccountOutcome.AlreadyMatched
                            SwitchSettledResult.NotReflected -> break
                        }
                    }
                }

                val nextDelay = AutomationRetryWaitPolicy.nextDelayMillis(SystemClock.uptimeMillis() - startedAt)
                    ?: return SelectAccountOutcome.Failed(
                        "Gemini에서 '$displayLabel' 계정을 찾지 못했습니다. 기기에 해당 Google 계정이 로그인되어 있는지 확인해주세요."
                    )
                delay(nextDelay)
            }
        }

        return SelectAccountOutcome.Failed("Gemini에서 '$displayLabel' 계정 선택이 반영되지 않았습니다.")
    }

    private suspend fun waitForSwitchSettled(): SwitchSettledResult {
        val startedAt = SystemClock.uptimeMillis()
        while (true) {
            val elapsed = SystemClock.uptimeMillis() - startedAt
            val nodes = nodeFinder.allNodes().toList().asSequence()
            val bentoVisible = nodeFinder.isBentoMenuVisible(nodes)
            if (!bentoVisible && elapsed >= MIN_SWITCH_SETTLE_MS) {
                return SwitchSettledResult.Switched
            }
            if (elapsed >= MAX_SWITCH_SETTLE_MS) {
                val headerCandidate = nodeFinder.extractCurrentHeaderCandidate(nodes)
                return if (!bentoVisible) {
                    SwitchSettledResult.Switched
                } else if (headerCandidate != null &&
                    GeminiAccountMatcher.isExactMatch(headerCandidate, targetEmail, targetAlias)
                ) {
                    SwitchSettledResult.HeaderMatched
                } else {
                    SwitchSettledResult.NotReflected
                }
            }
            delay(SWITCH_POLL_INTERVAL_MS)
        }
    }

    private suspend fun closeMenuIfVisible() {
        val nodes = nodeFinder.allNodes().toList().asSequence()
        if (!nodeFinder.isBentoMenuVisible(nodes)) return
        val closeBtn = nodeFinder.findBentoCloseButtonNode(nodes)
        val closed = if (closeBtn != null) {
            AccessibilityNodeTraversal.clickNodeOrParent(closeBtn, maxDepth = MAX_ANCESTOR_SEARCH_DEPTH)
        } else {
            performBack()
        }
        if (closed) {
            delay(POST_CLOSE_SETTLE_MS)
        }
    }

    private suspend fun returnToHostAppIfNeeded() {
        if (!returnToHostApp) return
        if (!nodeFinder.isGeminiForeground()) return

        launchHostApp()
        delay(POST_RETURN_SETTLE_MS)

        repeat(MAX_RETURN_BACKS) {
            if (!nodeFinder.isGeminiForeground()) return
            if (!performBack()) return@repeat
            delay(POST_RETURN_SETTLE_MS)
        }

        if (nodeFinder.isGeminiForeground()) {
            launchHostApp()
        }
    }

    private suspend fun clickOrTapNode(node: AccessibilityNodeInfo, useAccessibilityClick: Boolean): Boolean {
        if (useAccessibilityClick &&
            AccessibilityNodeTraversal.clickNodeOrParent(node, maxDepth = MAX_ANCESTOR_SEARCH_DEPTH)
        ) {
            return true
        }
        val bounds = node.nodeBounds() ?: return false
        return tapAndAwait(bounds.centerX.toFloat(), bounds.centerY.toFloat())
    }

    private suspend fun tapAndAwait(x: Float, y: Float): Boolean {
        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) return false
        return suspendCancellableCoroutine { continuation ->
            val resumed = AtomicBoolean(false)
            val dispatched = tapCoordinates(x, y) {
                if (resumed.compareAndSet(false, true) && continuation.isActive) {
                    continuation.resume(true)
                }
            }
            if (!dispatched && resumed.compareAndSet(false, true) && continuation.isActive) {
                continuation.resume(false)
            }
        }
    }

    private sealed interface ExpandAccountsOutcome {
        data object AlreadyMatched : ExpandAccountsOutcome
        data object Expanded : ExpandAccountsOutcome
        data class Failed(val reason: String) : ExpandAccountsOutcome
    }

    private sealed interface SelectAccountOutcome {
        data object Switched : SelectAccountOutcome
        data object AlreadyMatched : SelectAccountOutcome
        data class Failed(val reason: String) : SelectAccountOutcome
    }

    private enum class SwitchSettledResult {
        Switched,
        HeaderMatched,
        NotReflected
    }

    private companion object {
        const val MAX_ANCESTOR_SEARCH_DEPTH = 5

        // 접근성 클릭을 먼저 시도하는 횟수 (이후 2회차부터 좌표 탭으로 전환)
        const val ACCESSIBILITY_CLICK_ATTEMPTS = 1
        const val MAX_ACCOUNT_ROW_CLICK_ATTEMPTS = 3
        const val MAX_ACCOUNT_LIST_SCROLLS = 4
        const val MAX_RETURN_BACKS = 2
        const val SIDEBAR_TAP_COOLDOWN_MS = 600L
        const val POST_SIDEBAR_OPEN_SETTLE_MS = 200L
        const val PROFILE_TAP_COOLDOWN_MS = 600L
        const val EXPAND_TAP_COOLDOWN_MS = 650L
        const val POST_TAP_SETTLE_MS = 200L
        const val POST_EXPAND_SETTLE_MS = 200L
        const val POST_SCROLL_SETTLE_MS = 200L
        const val POST_CLOSE_SETTLE_MS = 150L
        const val POST_RETURN_SETTLE_MS = 150L
        const val MIN_SWITCH_SETTLE_MS = 300L
        const val MAX_SWITCH_SETTLE_MS = 2200L
        const val SWITCH_POLL_INTERVAL_MS = 120L
    }
}
