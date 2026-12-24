// 역할: 사이드바 열림/닫힘 상태, 신규 Hydrogen UI(우하단 '채팅' FAB·상단 '새 채팅') 1순위 및 구형 UI Fallback 경로에 따라 Gemini 앱 새 대화 전환 및 프롬프트 자동 전송을 수행합니다.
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
    onFailureRecorded: ((step: String?, message: String) -> Unit)? = null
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

    override fun onRunFinished() {
        nodeFinder.invalidateCache()
    }

    override suspend fun openNewChat(
        newChatMode: NewChatMode,
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean {
        if (isSidebarOpenModeEnabled()) {
            // 태블릿 가로 화면 등 사이드바가 항상 열려 있는 모드에서는
            // 1회차(Initial)와 2회차 이후(Subsequent) 모두 '사이드바 열기'를 건너뛰고
            // 열려 있는 사이드바 내 신규 UI '채팅' FAB(1순위) 또는 구형 UI '새 채팅'(2순위)을 바로 클릭합니다.
            return clickSidebarNewChat(
                notifyState = notifyState,
                assumeSidebarOpen = true,
                allowTargetRelaunch = newChatMode == NewChatMode.Initial
            )
        }

        return when (newChatMode) {
            NewChatMode.Initial -> {
                // 최초 1회 실행 시에는 이전 대화 잔류 상태나 임시채팅 오진입을 방지하기 위해
                // 사이드바를 거쳐 정규 새 채팅으로 진입합니다. (이미 열려 있으면 재클릭 없이 바로 통과)
                val sidebarOpened = clickSidebar(notifyState)
                if (!sidebarOpened) {
                    // 사이드바 열기가 끝내 실패한 비정상 화면일 경우에만 안전망(Fallback)으로 상단 툴바 시도
                    return tryFallbackToolbarNewChat(notifyState)
                }
                clickSidebarNewChat(notifyState)
            }

            NewChatMode.Subsequent -> {
                // 2회차 이후 반복 실행 시 사이드바가 이미 열려 있다면 닫았다 열지 않고 바로 사이드바 새 채팅을 클릭합니다.
                if (nodeFinder.isSidebarOpen()) {
                    return clickSidebarNewChat(
                        notifyState = notifyState,
                        assumeSidebarOpen = true
                    )
                }

                // 사이드바가 닫혀 있다면 불필요한 사이드바 개폐 오버헤드를 없애고 상단 툴바 또는 직접 새 채팅으로 신속 전환합니다.
                if (tryToolbarNewChat(notifyState)) {
                    true
                } else {
                    clickDirectNewChat(notifyState)
                }
            }
        }
    }

    override suspend fun recoverFromInputFailure(
        notifyState: suspend (AutomationRunState) -> Unit
    ) {
        // 이전 오류 화면(안전 가이드라인 경고 등)에 갇히지 않도록 고정 진입점("새 채팅" 버튼 또는 사이드바)으로 탈출
        notifyState(AutomationRunState.Running("Gemini 오류 화면 탈출을 위한 새 채팅 전환 중"))
        val recovered = if (isSidebarOpenModeEnabled() || nodeFinder.isSidebarOpen()) {
            trySidebarNewChat(notifyState, assumeSidebarOpen = true) || tryToolbarNewChat(notifyState)
        } else {
            tryToolbarNewChat(notifyState) || (clickSidebar(notifyState) && trySidebarNewChat(notifyState))
        }
        if (recovered) {
            notifyState(AutomationRunState.Running("Gemini 오류 화면 탈출 완료"))
        }
    }

    override fun invalidateInputCache() {
        nodeFinder.invalidateInputNode()
    }

    override fun findInputNode(): AccessibilityNodeInfo? {
        return nodeFinder.findInputNode()
    }

    override fun findSendNode(): AccessibilityNodeInfo? {
        return nodeFinder.findSendNode()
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
        ) {
            if (nodeFinder.isSidebarOpen()) {
                return@retryUntilFound true
            }
            val node = nodeFinder.findOpenSidebarNode()
            if (node != null && clickNodeOrParent(node)) {
                notifyState(AutomationRunState.Running("사이드바 열기 완료"))
                true
            } else {
                null
            }
        } == true
        if (opened) {
            nodeFinder.invalidateCache()
            delay(NEW_CHAT_SETTLE_MS)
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
            nodeFinder.invalidateCache()
            delay(NEW_CHAT_SETTLE_MS)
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
            nodeFinder.invalidateCache()
            delay(NEW_CHAT_SETTLE_MS)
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

    private suspend fun clickDirectNewChat(
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean {
        return retryUntilFound(
            actionName = "새 채팅 찾는 중",
            failureMessage = "Gemini 새 채팅 못 찾음",
            notifyState = notifyState,
            detectUnexpectedExit = true
        ) {
            val node = if (nodeFinder.isSidebarOpen()) {
                nodeFinder.findSidebarNewChatNode(assumeSidebarOpen = true)
            } else {
                nodeFinder.findToolbarNewChatNode()
            }
            if (node != null && clickNodeOrParent(node)) {
                notifyState(AutomationRunState.Running("새 채팅 클릭 완료"))
                nodeFinder.invalidateCache()
                delay(NEW_CHAT_SETTLE_MS)
                true
            } else {
                null
            }
        } == true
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
        ) {
            val node = nodeFinder.findSidebarNewChatNode(assumeSidebarOpen = assumeSidebarOpen)
            if (node != null && clickNodeOrParent(node)) {
                notifyState(AutomationRunState.Running("새 채팅 클릭 완료"))
                nodeFinder.invalidateCache()
                delay(NEW_CHAT_SETTLE_MS)
                if (!isSidebarOpenModeEnabled()) {
                    awaitSidebarClosed()
                }
                true
            } else {
                restoreSidebarTopOnce(notifyState, assumeSidebarOpen = assumeSidebarOpen)
                null
            }
        } == true
    }

    private suspend fun awaitSidebarClosed() {
        val deadline = SystemClock.uptimeMillis() + SIDEBAR_CLOSE_WAIT_MAX_MS
        while (nodeFinder.isSidebarOpen()) {
            val remaining = deadline - SystemClock.uptimeMillis()
            if (remaining <= 0L) break
            waitForRetry(minOf(SIDEBAR_CLOSE_POLL_MS, remaining))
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
        const val NEW_CHAT_SETTLE_MS = 180L
        const val SIDEBAR_CLOSE_WAIT_MAX_MS = 600L
        const val SIDEBAR_CLOSE_POLL_MS = 100L
    }
}
