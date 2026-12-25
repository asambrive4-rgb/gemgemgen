// 역할: 단일 화면 상태 분류기(GeminiScreenClassifier)와 행동 플래너(GeminiPromptActionPlanner) 기반으로 Gemini 새 대화 전환(임시 채팅 1급 상태 분리·오버레이 재분류·툴바 미감지 시 사이드바 에스컬레이션) 및 프롬프트 자동 전송을 수행합니다.
package com.example.gemgemgen.automation.android

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.usecase.NewChatMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay

internal class GeminiPromptAutomation(
    coroutineScope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    rootProvider: () -> AccessibilityNodeInfo?,
    copyToClipboard: ((String) -> Unit)? = null,
    private val isSidebarOpenModeEnabled: suspend () -> Boolean = { false },
    waitForRetry: suspend (Long) -> Unit = { delay(it) },
    onActiveStateChanged: ((Boolean) -> Unit)? = null,
    isTargetAppForeground: (() -> Boolean)? = null,
    relaunchTargetApp: (() -> Boolean)? = null,
    onFailureRecorded: ((step: String?, message: String) -> Unit)? = null,
    private val onCacheInvalidated: (() -> Unit)? = null
) : AccessibilityPromptAutomation(
    coroutineScope = coroutineScope,
    dispatcher = dispatcher,
    mainDispatcher = mainDispatcher,
    targetAppName = "Gemini",
    copyToClipboard = copyToClipboard,
    waitForRetry = waitForRetry,
    onActiveStateChanged = onActiveStateChanged,
    isTargetAppForeground = isTargetAppForeground,
    relaunchTargetApp = relaunchTargetApp,
    onFailureRecorded = onFailureRecorded
) {
    private val nodeFinder = GeminiAccessibilityNodeFinder(
        rootProvider = rootProvider,
        inputResourceId = INPUT_RESOURCE_ID
    )

    private var lastOverlayDismissAtMillis: Long = 0L

    private fun invalidateNodeCaches() {
        nodeFinder.invalidateCache()
        onCacheInvalidated?.invoke()
    }

    override fun onRunFinished() {
        lastOverlayDismissAtMillis = 0L
        invalidateNodeCaches()
    }

    override suspend fun openNewChat(
        newChatMode: NewChatMode,
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean {
        val isSidebarOpenMode = isSidebarOpenModeEnabled()
        var overlayDismissRounds = 0
        while (true) {
            val state = GeminiScreenClassifier.classify(nodeFinder.observeScreen())
            val plan = GeminiPromptActionPlanner.planNewChatAction(
                state = state,
                newChatMode = newChatMode,
                isSidebarOpenModeEnabled = isSidebarOpenMode
            )
            when (plan) {
                GeminiNewChatPlan.DISMISS_OVERLAY_AND_RECLASSIFY -> {
                    if (overlayDismissRounds < GeminiPromptActionPlanner.MAX_OVERLAY_DISMISS_ROUNDS &&
                        dismissBlockingOverlayIfPresent(notifyState)
                    ) {
                        overlayDismissRounds += 1
                        continue
                    }
                    return executeOpenSidebarAndNewChat(notifyState)
                }

                GeminiNewChatPlan.SKIP_ALREADY_READY -> {
                    notifyState(AutomationRunState.Running("빈 새 채팅방 확인 — 바로 입력 진행"))
                    return true
                }

                GeminiNewChatPlan.CLICK_SIDEBAR_NEW_CHAT -> {
                    return clickSidebarNewChat(
                        notifyState = notifyState,
                        assumeSidebarOpen = true,
                        allowTargetRelaunch = isSidebarOpenMode && newChatMode == NewChatMode.Initial
                    )
                }

                GeminiNewChatPlan.OPEN_SIDEBAR_AND_NEW_CHAT -> {
                    return executeOpenSidebarAndNewChat(notifyState)
                }

                GeminiNewChatPlan.CLICK_TOOLBAR_NEW_CHAT_WITH_SIDEBAR_FALLBACK -> {
                    return if (tryToolbarNewChat(notifyState)) {
                        true
                    } else {
                        clickDirectNewChatOrEscalateToSidebar(notifyState)
                    }
                }

                GeminiNewChatPlan.WAIT_TOOLBAR_OR_ESCALATE_TO_SIDEBAR -> {
                    return clickDirectNewChatOrEscalateToSidebar(notifyState)
                }
            }
        }
    }

    private suspend fun executeOpenSidebarAndNewChat(
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean {
        val sidebarOpened = clickSidebar(notifyState)
        if (!sidebarOpened) {
            return tryFallbackToolbarNewChat(notifyState)
        }
        return clickSidebarNewChat(notifyState)
    }

    override suspend fun recoverFromInputFailure(
        notifyState: suspend (AutomationRunState) -> Unit
    ) {
        val state = GeminiScreenClassifier.classify(nodeFinder.observeScreen())
        val plan = GeminiPromptActionPlanner.planInputRecoveryAction(
            state = state,
            isSidebarOpenModeEnabled = isSidebarOpenModeEnabled()
        )
        if (plan == GeminiInputRecoveryPlan.DISMISS_OVERLAY &&
            dismissBlockingOverlayIfPresent(notifyState)
        ) {
            return
        }
        if (dismissBlockingOverlayIfPresent(notifyState)) {
            return
        }

        notifyState(AutomationRunState.Running("Gemini 오류 화면 탈출을 위한 새 채팅 전환 중"))
        val recovered = when (plan) {
            GeminiInputRecoveryPlan.CLICK_SIDEBAR_NEW_CHAT -> {
                trySidebarNewChat(notifyState, assumeSidebarOpen = true) || tryToolbarNewChat(notifyState)
            }
            GeminiInputRecoveryPlan.ESCAPE_VIA_SIDEBAR_NEW_CHAT -> {
                clickSidebar(notifyState) && trySidebarNewChat(notifyState)
            }
            GeminiInputRecoveryPlan.DISMISS_OVERLAY,
            GeminiInputRecoveryPlan.TRY_TOOLBAR_THEN_SIDEBAR_NEW_CHAT -> {
                tryToolbarNewChat(notifyState) || (clickSidebar(notifyState) && trySidebarNewChat(notifyState))
            }
        }
        if (recovered) {
            notifyState(AutomationRunState.Running("Gemini 오류 화면 탈출 완료"))
        }
    }

    override suspend fun dismissBlockingOverlayIfPresent(
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean {
        val now = SystemClock.uptimeMillis()
        if (lastOverlayDismissAtMillis > 0L &&
            (now - lastOverlayDismissAtMillis) < OVERLAY_DISMISS_COOLDOWN_MS
        ) {
            return false
        }
        val dismissNode = nodeFinder.findBlockingOverlayDismissNode(allowGenericFallback = true) ?: return false
        lastOverlayDismissAtMillis = now
        if (!clickNodeOrParent(dismissNode)) return false
        notifyState(AutomationRunState.Running("안내 팝업/온보딩 화면 닫는 중"))
        invalidateNodeCaches()
        delay(OVERLAY_DISMISS_SETTLE_MS)
        return true
    }

    override fun isInitialScreenReady(): Boolean = nodeFinder.hasInitialScreenReady()

    override fun invalidateInputCache() {
        nodeFinder.invalidateInputNode()
    }

    override fun findInputNode(): AccessibilityNodeInfo? {
        return nodeFinder.findInputNode()
    }

    override fun findSendNode(): AccessibilityNodeInfo? {
        return nodeFinder.findSendNode(attempt = 1)
    }

    override fun findSendNode(attempt: Int): AccessibilityNodeInfo? {
        return nodeFinder.findSendNode(attempt = attempt)
    }

    private suspend fun clickSidebar(
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean {
        // 이미 사이드바 드로어가 열려 있는 경우(신규/구형 모두 감지) 불필요한 재클릭 없이 바로 통과
        if (nodeFinder.isSidebarOpen()) {
            notifyState(AutomationRunState.Running("사이드바가 이미 열려 있음"))
            return true
        }

        val opened = retryUntilFound(
            actionName = "사이드바 여는 중",
            failureMessage = "Gemini 사이드바 열기 못 찾음",
            notifyState = notifyState,
            allowTargetRelaunch = true
        ) { attempt ->
            if (nodeFinder.isSidebarOpen()) {
                return@retryUntilFound true
            }
            val node = nodeFinder.findOpenSidebarNode()
            if (node != null && clickNodeOrParent(node)) {
                notifyState(AutomationRunState.Running("사이드바 열기 완료"))
                true
            } else {
                if (OverlayDismissTriggerPolicy.shouldCheckOverlay(attempt)) {
                    dismissBlockingOverlayIfPresent(notifyState)
                }
                null
            }
        } == true
        if (opened) {
            invalidateNodeCaches()
            awaitSidebarOpened()
        }
        return opened
    }

    private suspend fun trySidebarNewChat(
        notifyState: suspend (AutomationRunState) -> Unit,
        assumeSidebarOpen: Boolean = false
    ): Boolean {
        val sidebarNewChat = nodeFinder.findSidebarNewChatNode(assumeSidebarOpen = assumeSidebarOpen) ?: return false
        return if (clickNodeOrParent(sidebarNewChat)) {
            notifyState(AutomationRunState.Running("사이드바 새 채팅 진입 완료"))
            invalidateNodeCaches()
            awaitSidebarClosedAndReady()
            true
        } else {
            false
        }
    }

    private suspend fun tryToolbarNewChat(
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean {
        val toolbarNewChat = nodeFinder.findToolbarNewChatNode() ?: return false
        return if (clickNodeOrParent(toolbarNewChat)) {
            notifyState(AutomationRunState.Running("상단 툴바 새 채팅 진입 완료"))
            invalidateNodeCaches()
            awaitNewChatTransitionSettled()
            true
        } else {
            false
        }
    }

    private suspend fun tryFallbackToolbarNewChat(
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean {
        notifyState(AutomationRunState.Running("사이드바 미감지로 상단 툴바 새 채팅 대체 시도"))
        return if (tryToolbarNewChat(notifyState)) {
            true
        } else {
            notifyState(AutomationRunState.Failure("Gemini 사이드바 및 상단 툴바 새 채팅 버튼을 찾지 못했습니다."))
            false
        }
    }

    private suspend fun clickDirectNewChatOrEscalateToSidebar(
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean {
        var escalatedToSidebar = false
        val result = retryUntilFound(
            actionName = "새 채팅 찾는 중",
            failureMessage = "Gemini 새 채팅 못 찾음",
            notifyState = notifyState,
            detectUnexpectedExit = true
        ) { attempt ->
            val node = if (nodeFinder.isSidebarOpen()) {
                nodeFinder.findSidebarNewChatNode(assumeSidebarOpen = true)
            } else {
                nodeFinder.findToolbarNewChatNode()
            }
            if (node != null && clickNodeOrParent(node)) {
                notifyState(AutomationRunState.Running("새 채팅 클릭 완료"))
                invalidateNodeCaches()
                awaitNewChatTransitionSettled()
                true
            } else if (OverlayDismissTriggerPolicy.shouldCheckOverlay(attempt) &&
                dismissBlockingOverlayIfPresent(notifyState)
            ) {
                null
            } else if (!escalatedToSidebar &&
                GeminiPromptActionPlanner.shouldEscalateToolbarNewChatToSidebar(attempt)
            ) {
                escalatedToSidebar = true
                // 툴바 버튼이 사라진 상태(임시 채팅·ID 변경·상태 전환)가 지속되면 사이드바 경로로 자동 에스컬레이션합니다.
                val openSidebarNode = nodeFinder.findOpenSidebarNode()
                if (openSidebarNode != null && clickNodeOrParent(openSidebarNode)) {
                    invalidateNodeCaches()
                    awaitSidebarOpened()
                    if (trySidebarNewChat(notifyState, assumeSidebarOpen = true)) {
                        true
                    } else {
                        null
                    }
                } else {
                    null
                }
            } else {
                null
            }
        }
        return result == true
    }

    private suspend fun clickSidebarNewChat(
        notifyState: suspend (AutomationRunState) -> Unit,
        assumeSidebarOpen: Boolean = false,
        allowTargetRelaunch: Boolean = false
    ): Boolean {
        return retryUntilFound(
            actionName = "사이드바 새 채팅 찾는 중",
            failureMessage = "Gemini 사이드바 새 채팅 못 찾음",
            notifyState = notifyState,
            allowTargetRelaunch = allowTargetRelaunch,
            detectUnexpectedExit = !allowTargetRelaunch
        ) { attempt ->
            val node = nodeFinder.findSidebarNewChatNode(assumeSidebarOpen = assumeSidebarOpen)
            if (node != null && clickNodeOrParent(node)) {
                notifyState(AutomationRunState.Running("새 채팅 클릭 완료"))
                invalidateNodeCaches()
                if (!isSidebarOpenModeEnabled()) {
                    awaitSidebarClosedAndReady()
                } else {
                    awaitNewChatTransitionSettled()
                }
                true
            } else {
                val dismissedOverlay = OverlayDismissTriggerPolicy.shouldCheckOverlay(attempt) &&
                    dismissBlockingOverlayIfPresent(notifyState)
                if (!dismissedOverlay) {
                    restoreSidebarTopOnce(notifyState, assumeSidebarOpen = assumeSidebarOpen)
                }
                null
            }
        } == true
    }

    private suspend fun awaitSidebarOpened() {
        val startedAt = SystemClock.uptimeMillis()
        delay(SIDEBAR_OPEN_MIN_SETTLE_MS)
        while (true) {
            val elapsed = SystemClock.uptimeMillis() - startedAt
            if (nodeFinder.isSidebarOpen() || elapsed >= SIDEBAR_OPEN_WAIT_MAX_MS) {
                return
            }
            val remaining = (SIDEBAR_OPEN_WAIT_MAX_MS - elapsed).coerceAtLeast(1L)
            waitForRetry(minOf(SIDEBAR_TRANSITION_POLL_MS, remaining))
        }
    }

    private suspend fun awaitSidebarClosedAndReady() {
        val startedAt = SystemClock.uptimeMillis()
        delay(NewChatTransitionSettlePolicy.MIN_SETTLE_MS)
        while (true) {
            val elapsed = SystemClock.uptimeMillis() - startedAt
            if (!nodeFinder.isSidebarOpen() &&
                (nodeFinder.isRegularEmptyZeroState() || nodeFinder.findInputNode() != null)
            ) {
                return
            }
            if (elapsed >= SIDEBAR_CLOSE_WAIT_MAX_MS) {
                return
            }
            val remaining = (SIDEBAR_CLOSE_WAIT_MAX_MS - elapsed).coerceAtLeast(1L)
            waitForRetry(minOf(SIDEBAR_TRANSITION_POLL_MS, remaining))
        }
    }

    private suspend fun awaitNewChatTransitionSettled() {
        val startedAt = SystemClock.uptimeMillis()
        delay(NewChatTransitionSettlePolicy.MIN_SETTLE_MS)
        while (true) {
            val elapsed = SystemClock.uptimeMillis() - startedAt
            val observation = nodeFinder.observeScreen()
            val settled = NewChatTransitionSettlePolicy.isTransitionSettled(
                elapsedMs = elapsed,
                isRegularZeroState = GeminiScreenClassifier.classify(observation) == GeminiScreenState.RegularEmptyZeroState,
                hasToolbarNewChat = observation.hasToolbarNewChatButton,
                hasInputNode = observation.hasInputNode
            )
            if (settled) return
            val remaining = (NewChatTransitionSettlePolicy.MAX_SETTLE_MS - elapsed).coerceAtLeast(1L)
            waitForRetry(minOf(NewChatTransitionSettlePolicy.POLL_INTERVAL_MS, remaining))
        }
    }

    private suspend fun restoreSidebarTopOnce(
        notifyState: suspend (AutomationRunState) -> Unit,
        assumeSidebarOpen: Boolean = false
    ) {
        val node = nodeFinder.findSidebarScrollableNode(assumeSidebarOpen = assumeSidebarOpen)
        if (node == null) {
            notifyState(AutomationRunState.Running("사이드바 스크롤 영역 못 찾음"))
            return
        }

        notifyState(AutomationRunState.Running("사이드바 상단 복원 스크롤 실행"))
        node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    }

    private companion object {
        const val INPUT_RESOURCE_ID = GeminiNodeDescriptors.Input.COLLAPSED_INPUT_HALF_SHEET
        const val SIDEBAR_OPEN_MIN_SETTLE_MS = 30L
        const val SIDEBAR_OPEN_WAIT_MAX_MS = 220L
        const val SIDEBAR_CLOSE_WAIT_MAX_MS = 600L
        const val SIDEBAR_TRANSITION_POLL_MS = 40L
        const val OVERLAY_DISMISS_COOLDOWN_MS = 650L
        const val OVERLAY_DISMISS_SETTLE_MS = 250L
    }
}
