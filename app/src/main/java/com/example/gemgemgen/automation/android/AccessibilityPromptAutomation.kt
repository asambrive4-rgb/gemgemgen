// 역할: 코루틴 실행 제어, 초기 앱 이탈 재실행 복구, 실행 중 대상 앱 비정상 종료(이탈) 조기 감지, 상위 노드 클릭 위임 및 텍스트 주입·전송 검증을 공통화하여 프롬프트를 안전하게 전송/붙여넣기하는 베이스 자동화 클래스
package com.example.gemgemgen.automation.android

import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.example.gemgemgen.automation.domain.AutomationRetryWaitPolicy
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.usecase.NewChatMode
import com.example.gemgemgen.automation.usecase.PromptAutomationGateway
// 미사용 import 정리
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

internal object PromptInitialRelaunchPolicy {
    const val RELAUNCH_COOLDOWN_MS = 1_800L
    const val MAX_RELAUNCH_ATTEMPTS = 2

    fun shouldRelaunch(
        isTargetForeground: Boolean,
        relaunchCount: Int,
        elapsedSinceLastLaunchMs: Long
    ): Boolean = !isTargetForeground &&
        relaunchCount < MAX_RELAUNCH_ATTEMPTS &&
        elapsedSinceLastLaunchMs >= RELAUNCH_COOLDOWN_MS
}

internal object SendConfirmWaitPolicy {
    const val MIN_WAIT_MS = 250L
    const val MAX_WAIT_MS = 480L
    const val POLL_INTERVAL_MS = 80L

    fun nextPollWaitMillis(elapsedMs: Long): Long? {
        if (elapsedMs >= MAX_WAIT_MS) return null
        return minOf(POLL_INTERVAL_MS, (MAX_WAIT_MS - elapsedMs).coerceAtLeast(1L))
    }
}

internal object TargetAppUnexpectedExitPolicy {
    const val CONTINUOUS_MISSING_THRESHOLD_MS = 3_000L

    fun nextMissingSinceMillis(
        isTargetForeground: Boolean,
        currentMissingSinceMillis: Long?,
        nowMillis: Long
    ): Long? = if (isTargetForeground) {
        null
    } else {
        currentMissingSinceMillis ?: nowMillis
    }

    fun shouldFailForUnexpectedExit(
        detectUnexpectedExit: Boolean,
        allowTargetRelaunch: Boolean,
        isTargetForeground: Boolean,
        missingSinceMillis: Long?,
        nowMillis: Long
    ): Boolean {
        if (!detectUnexpectedExit || allowTargetRelaunch || isTargetForeground) {
            return false
        }
        return missingSinceMillis != null && (nowMillis - missingSinceMillis) >= CONTINUOUS_MISSING_THRESHOLD_MS
    }
}

internal abstract class AccessibilityPromptAutomation(
    protected val coroutineScope: CoroutineScope,
    protected val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    protected val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val targetAppName: String,
    protected val copyToClipboard: ((String) -> Unit)? = null,
    protected val waitForRetry: suspend (Long) -> Unit = { delay(it) },
    private val onActiveStateChanged: ((Boolean) -> Unit)? = null,
    private val isTargetAppForeground: (() -> Boolean)? = null,
    private val relaunchTargetApp: (() -> Boolean)? = null,
    private val uptimeMillisProvider: () -> Long = { SystemClock.uptimeMillis() },
    private val onFailureRecorded: ((step: String?, message: String) -> Unit)? = null
) : PromptAutomationGateway {
    private var activeJob: Job? = null

    override fun sendPrompt(
        prompt: String,
        newChatMode: NewChatMode,
        onStateChange: (AutomationRunState) -> Unit,
        onDone: () -> Unit
    ) {
        launchAutomationFlow(
            flowLabel = newChatMode.name,
            onStateChange = onStateChange,
            onDone = onDone,
            notifyStoppedOnCancel = false
        ) { notifyState ->
            executePromptFlow(prompt, newChatMode, notifyState)
        }
    }

    override fun pastePromptOnly(
        prompt: String,
        onStateChange: (AutomationRunState) -> Unit,
        onDone: () -> Unit
    ) {
        launchAutomationFlow(
            flowLabel = "PasteOnly",
            onStateChange = onStateChange,
            onDone = onDone,
            notifyStoppedOnCancel = true
        ) { notifyState ->
            executePromptPasteOnlyFlow(prompt, notifyState)
        }
    }

    private fun launchAutomationFlow(
        flowLabel: String,
        onStateChange: (AutomationRunState) -> Unit,
        onDone: () -> Unit,
        notifyStoppedOnCancel: Boolean,
        flowBlock: suspend (notifyState: suspend (AutomationRunState) -> Unit) -> Boolean
    ) {
        cancelCurrentRun()

        var lastReportedState: AutomationRunState? = null
        var lastRunningStep: String? = null
        var failureRecorded = false
        val recordFailureOnce: (String) -> Unit = { message ->
            if (!failureRecorded) {
                failureRecorded = true
                val stepContext = if (lastRunningStep != null) {
                    "[$flowLabel] $lastRunningStep"
                } else {
                    "[$flowLabel] 시작 전"
                }
                runCatching {
                    onFailureRecorded?.invoke(stepContext, message)
                }
            }
        }
        val notifyState: suspend (AutomationRunState) -> Unit = { state ->
            if (state is AutomationRunState.Running) {
                lastRunningStep = state.step
            }
            if (lastReportedState != state) {
                lastReportedState = state
                if (state is AutomationRunState.Failure) {
                    // IME 복구/화면 이탈 전에 실패 시점 노드 스냅샷을 먼저 확보합니다.
                    recordFailureOnce(state.message)
                }
                withContext(mainDispatcher) {
                    onStateChange(state)
                }
            }
        }

        activeJob = coroutineScope.launch(dispatcher) {
            onActiveStateChanged?.invoke(true)
            try {
                val flowSuccess = flowBlock(notifyState)
                if (flowSuccess) {
                    withContext(mainDispatcher) {
                        onDone()
                    }
                } else if (lastReportedState !is AutomationRunState.Failure) {
                    notifyState(AutomationRunState.Failure("$targetAppName 자동화 실행 단계 완료 실패"))
                }
            } catch (_: CancellationException) {
                if (notifyStoppedOnCancel) {
                    withContext(NonCancellable + mainDispatcher) {
                        onStateChange(AutomationRunState.Stopped)
                    }
                }
            } catch (error: Throwable) {
                val message = "자동화 실행 실패: ${error.message}"
                recordFailureOnce(message)
                withContext(mainDispatcher) {
                    onStateChange(AutomationRunState.Failure(message))
                }
            } finally {
                onActiveStateChanged?.invoke(false)
                onRunFinished()
            }
        }
    }

    override fun cancelCurrentRun() {
        activeJob?.cancel()
        activeJob = null
        onRunFinished()
    }

    protected open fun onRunFinished() = Unit

    protected abstract suspend fun openNewChat(
        newChatMode: NewChatMode,
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean

    protected abstract fun findInputNode(): AccessibilityNodeInfo?

    protected abstract fun findSendNode(): AccessibilityNodeInfo?

    protected open fun performSendClick(sendNode: AccessibilityNodeInfo): Boolean {
        val clickableNode = AccessibilityNodeTraversal.findClickableNodeOrParent(
            sendNode,
            MAX_CLICKABLE_PARENT_DEPTH
        )
        return clickableNode != null && clickableNode.isEnabled &&
            clickableNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    protected open fun isSendConfirmed(prompt: String): Boolean {
        val inputNode = findInputNode() ?: return false
        return !isNodeTextApplied(inputNode, prompt)
    }

    protected open suspend fun recoverFromInputFailure(
        notifyState: suspend (AutomationRunState) -> Unit
    ) = Unit

    protected fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        return AccessibilityNodeTraversal.clickNodeOrParent(node, MAX_CLICKABLE_PARENT_DEPTH)
    }

    protected open fun invalidateInputCache() = Unit

    protected open suspend fun applyPromptText(
        inputNode: AccessibilityNodeInfo,
        prompt: String
    ): Boolean {
        val arguments = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                prompt
            )
        }
        // 이미 편집 가능하고 포커스까지 잡혀 있으면 클릭·확장 대기·재탐색을 생략하고 바로 입력을 시도합니다.
        if (inputNode.isEditable && inputNode.isFocused) {
            val fastSetResult = inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            if (fastSetResult && runCatching {
                    inputNode.refresh()
                    isNodeTextApplied(inputNode, prompt)
                }.getOrDefault(false)
            ) {
                invalidateInputCache()
                return true
            }
        }

        clickNodeOrParent(inputNode)
        delay(INPUT_CLICK_SETTLE_MS)

        // 클릭 후 뷰 전환(예: collapsed -> expanded)이 일어날 수 있으므로 최신 입력 노드를 우선 취득
        invalidateInputCache()
        val targetNode = findInputNode() ?: inputNode

        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        awaitInputFocus(targetNode)

        val setTextResult = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)

        invalidateInputCache()

        if (setTextResult) {
            val textAppliedDirectly = runCatching {
                targetNode.refresh()
                isNodeTextApplied(targetNode, prompt)
            }.getOrDefault(false)

            if (textAppliedDirectly || isPromptTextApplied(prompt)) {
                return true
            }
        }

        return isPromptTextApplied(prompt)
    }

    /** 클릭 직후 포커스 반영이 늦어도 SET_TEXT가 실패하지 않도록 포커스가 잡힐 때까지 잠시 기다립니다. */
    private suspend fun awaitInputFocus(node: AccessibilityNodeInfo) {
        val deadline = uptimeMillisProvider() + INPUT_FOCUS_WAIT_MAX_MS
        while (uptimeMillisProvider() < deadline) {
            val focused = runCatching { node.refresh(); node.isFocused }.getOrDefault(false)
            if (focused) return
            delay(INPUT_FOCUS_POLL_MS)
        }
    }

    protected suspend fun <T> retryUntilFound(
        actionName: String,
        failureMessage: String,
        notifyState: suspend (AutomationRunState) -> Unit,
        allowTargetRelaunch: Boolean = false,
        detectUnexpectedExit: Boolean = false,
        action: suspend (attempt: Int) -> T?
    ): T? {
        val startedAtMillis = uptimeMillisProvider()
        var lastRelaunchAtMillis = startedAtMillis
        var relaunchCount = 0
        var missingForegroundSinceMillis: Long? = null
        var attempt = 1
        var lastNotifiedMillis = 0L

        while (coroutineContext.isActive) {
            val now = uptimeMillisProvider()
            if (attempt == 1 || now - lastNotifiedMillis >= STATE_NOTIFY_THROTTLE_MS) {
                val stateText = if (attempt > 1) "$actionName (#$attempt)" else actionName
                notifyState(AutomationRunState.Running(stateText))
                lastNotifiedMillis = now
            }
            val result = action(attempt)
            if (result != null) {
                return result
            }

            val afterActionMillis = uptimeMillisProvider()
            if (allowTargetRelaunch &&
                relaunchTargetApp != null &&
                isTargetAppForeground != null &&
                PromptInitialRelaunchPolicy.shouldRelaunch(
                    isTargetForeground = isTargetAppForeground.invoke(),
                    relaunchCount = relaunchCount,
                    elapsedSinceLastLaunchMs = afterActionMillis - lastRelaunchAtMillis
                )
            ) {
                relaunchTargetApp.invoke()
                relaunchCount += 1
                lastRelaunchAtMillis = afterActionMillis
                delay(POST_RELAUNCH_SETTLE_MS)
                attempt++
                continue
            } else if (detectUnexpectedExit && !allowTargetRelaunch && isTargetAppForeground != null) {
                val isTargetForeground = isTargetAppForeground.invoke()
                missingForegroundSinceMillis = TargetAppUnexpectedExitPolicy.nextMissingSinceMillis(
                    isTargetForeground = isTargetForeground,
                    currentMissingSinceMillis = missingForegroundSinceMillis,
                    nowMillis = afterActionMillis
                )
                if (TargetAppUnexpectedExitPolicy.shouldFailForUnexpectedExit(
                        detectUnexpectedExit = true,
                        allowTargetRelaunch = allowTargetRelaunch,
                        isTargetForeground = isTargetForeground,
                        missingSinceMillis = missingForegroundSinceMillis,
                        nowMillis = afterActionMillis
                    )
                ) {
                    notifyState(
                        AutomationRunState.Failure(
                            "$targetAppName 앱이 비정상 종료(또는 이탈)되어 자동화를 중단했습니다."
                        )
                    )
                    return null
                }
            }

            val elapsedMillis = afterActionMillis - startedAtMillis
            val retryWaitMillis = AutomationRetryWaitPolicy.nextDelayMillis(elapsedMillis)

            if (retryWaitMillis == null) {
                notifyState(AutomationRunState.Failure(failureMessage))
                return null
            }

            waitForRetry(retryWaitMillis)
            attempt++
        }
        return null
    }

    private suspend fun executePromptFlow(
        prompt: String,
        newChatMode: NewChatMode,
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean {
        if (newChatMode == NewChatMode.Initial) {
            delay(LAUNCH_SETTLE_WAIT_MS)
        }
        val newChatSuccess = openNewChat(newChatMode, notifyState)
        if (!newChatSuccess) return false

        val inputSuccess = setPromptText(prompt, notifyState)
        if (!inputSuccess) return false

        val sendSuccess = clickSendWhenReady(prompt, notifyState)
        if (!sendSuccess) return false

        return true
    }

    private suspend fun executePromptPasteOnlyFlow(
        prompt: String,
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean {
        delay(LAUNCH_SETTLE_WAIT_MS)
        val newChatSuccess = openNewChat(NewChatMode.Initial, notifyState)
        if (!newChatSuccess) return false

        return setPromptText(prompt, notifyState)
    }

    private suspend fun setPromptText(
        prompt: String,
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean {
        var lastRecoverAttempt = 0
        val inputNode = retryUntilFound(
            actionName = "입력창 찾는 중",
            failureMessage = "$targetAppName 입력창 못 찾음",
            notifyState = notifyState,
            detectUnexpectedExit = true
        ) { attempt ->
            val node = findInputNode()
            if (node == null && attempt >= MIN_RECOVER_ATTEMPTS && (attempt - lastRecoverAttempt >= MIN_RECOVER_ATTEMPTS)) {
                lastRecoverAttempt = attempt
                recoverFromInputFailure(notifyState)
            }
            node
        } ?: return false

        applyPromptText(inputNode, prompt)

        delay(INPUT_CONFIRM_WAIT_MS)

        if (isPromptTextApplied(prompt)) {
            return true
        }

        val retrySuccess = retryUntilFound(
            actionName = "프롬프트 입력 반영 재확인 중",
            failureMessage = "$targetAppName 프롬프트 입력 반영 실패",
            notifyState = notifyState,
            detectUnexpectedExit = true
        ) {
            val currentNode = findInputNode()
            if (currentNode != null) {
                applyPromptText(currentNode, prompt)
            }
            if (isPromptTextApplied(prompt)) true else null
        }
        if (retrySuccess == true) {
            return true
        }

        return fallbackPasteWithClipboard(prompt)
    }

    private suspend fun fallbackPasteWithClipboard(prompt: String): Boolean {
        val targetNode = findInputNode() ?: return false
        copyToClipboard?.invoke(prompt)
        val pasteResult = targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        delay(INPUT_PASTE_SETTLE_MS)
        return pasteResult && isPromptTextApplied(prompt)
    }

    private suspend fun clickSendWhenReady(
        prompt: String,
        notifyState: suspend (AutomationRunState) -> Unit
    ): Boolean {
        val sendSuccess = retryUntilFound(
            actionName = "보내기 버튼 활성화 대기 중",
            failureMessage = "$targetAppName 보내기 못 찾음",
            notifyState = notifyState,
            detectUnexpectedExit = true
        ) {
            val node = findSendNode()
            if (node != null && performSendClick(node)) {
                true
            } else {
                null
            }
        } ?: return false

        if (awaitSendConfirmed(prompt)) {
            return true
        }

        val confirmed = retryUntilFound(
            actionName = "전송 완료 확인 중",
            failureMessage = "$targetAppName 보내기 클릭 후 전송 완료를 확인하지 못함",
            notifyState = notifyState,
            detectUnexpectedExit = true
        ) {
            if (isSendConfirmed(prompt)) return@retryUntilFound true

            // 이전 클릭이 씹혔거나 무시된 경우 최신 보내기 버튼을 찾아 재클릭
            val node = findSendNode()
            if (node != null) {
                performSendClick(node)
                if (awaitSendConfirmed(prompt)) return@retryUntilFound true
            }
            null
        }
        return confirmed == true
    }

    private suspend fun awaitSendConfirmed(prompt: String): Boolean {
        val startedAt = uptimeMillisProvider()
        delay(SendConfirmWaitPolicy.MIN_WAIT_MS)
        while (true) {
            if (isSendConfirmed(prompt)) {
                return true
            }
            val waitMs = SendConfirmWaitPolicy.nextPollWaitMillis(
                uptimeMillisProvider() - startedAt
            ) ?: return false
            waitForRetry(waitMs)
        }
    }

    private fun isNodeTextApplied(node: AccessibilityNodeInfo, prompt: String): Boolean {
        val text = node.text ?: return false
        val hint = node.hintText
        if (hint != null && text.contentEquals(hint)) {
            return false
        }
        val sample = if (prompt.length > 50) prompt.take(50) else prompt
        return text.contains(sample)
    }

    private fun isPromptTextApplied(prompt: String): Boolean {
        val inputNode = findInputNode() ?: return false
        return isNodeTextApplied(inputNode, prompt)
    }

    private companion object {
        const val MIN_RECOVER_ATTEMPTS = 3
        const val MAX_CLICKABLE_PARENT_DEPTH = 8
        const val LAUNCH_SETTLE_WAIT_MS = 240L
        const val POST_RELAUNCH_SETTLE_MS = 250L
        const val STATE_NOTIFY_THROTTLE_MS = 1200L
        const val INPUT_CLICK_SETTLE_MS = 100L
        const val INPUT_FOCUS_WAIT_MAX_MS = 1000L
        const val INPUT_FOCUS_POLL_MS = 50L
        const val INPUT_PASTE_SETTLE_MS = 100L
        const val INPUT_CONFIRM_WAIT_MS = 120L
    }
}
