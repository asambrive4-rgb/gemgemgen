// 역할: AccessibilityPromptAutomation에서 전송·붙여넣기 플로우 실패 전파, 실패 진단 로그 콜백 1회 호출 보장, 취소 시 Stopped 상태 전달, 차단 오버레이 해제 복구 및 실행 중 대상 앱 이탈(비정상 종료) 조기 감지 정책을 검증하는 단위 테스트
package com.example.gemgemgen

import android.view.accessibility.AccessibilityNodeInfo
import com.example.gemgemgen.automation.android.AccessibilityPromptAutomation
import com.example.gemgemgen.automation.android.TargetAppUnexpectedExitPolicy
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.usecase.NewChatMode
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityPromptAutomationFailurePropagationTest {

    @Test
    fun sendPrompt_whenFlowFailsWithoutReportingFailure_propagatesDefaultFailure() = runBlocking {
        val failureDeferred = CompletableDeferred<AutomationRunState.Failure>()
        var doneCalled = false

        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, _ -> false }
        )

        automation.sendPrompt(
            prompt = "test prompt",
            newChatMode = NewChatMode.Initial,
            onStateChange = { state ->
                if (state is AutomationRunState.Failure) {
                    failureDeferred.complete(state)
                }
            },
            onDone = { doneCalled = true }
        )

        val failure = withTimeout(3000) { failureDeferred.await() }
        assertFalse("onDone은 호출되지 않아야 합니다.", doneCalled)
        assertEquals("Gemini 자동화 실행 단계 완료 실패", failure.message)
    }

    @Test
    fun sendPrompt_whenFlowFailsWithReportedFailure_preservesOriginalFailure() = runBlocking {
        val failureDeferred = CompletableDeferred<AutomationRunState.Failure>()
        var doneCalled = false
        val specificError = "Gemini 사이드바 및 상단 툴바 새 채팅 버튼을 찾지 못했습니다."

        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, notifyState ->
                notifyState(AutomationRunState.Failure(specificError))
                false
            }
        )

        automation.sendPrompt(
            prompt = "test prompt",
            newChatMode = NewChatMode.Initial,
            onStateChange = { state ->
                if (state is AutomationRunState.Failure) {
                    failureDeferred.complete(state)
                }
            },
            onDone = { doneCalled = true }
        )

        val failure = withTimeout(3000) { failureDeferred.await() }
        assertFalse("onDone은 호출되지 않아야 합니다.", doneCalled)
        assertEquals(specificError, failure.message)
    }

    @Test
    fun pastePromptOnly_whenFlowFailsWithoutReportingFailure_propagatesDefaultFailure() = runBlocking {
        val failureDeferred = CompletableDeferred<AutomationRunState.Failure>()
        var doneCalled = false

        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, _ -> false }
        )

        automation.pastePromptOnly(
            prompt = "test prompt",
            onStateChange = { state ->
                if (state is AutomationRunState.Failure) {
                    failureDeferred.complete(state)
                }
            },
            onDone = { doneCalled = true }
        )

        val failure = withTimeout(3000) { failureDeferred.await() }
        assertFalse("onDone은 호출되지 않아야 합니다.", doneCalled)
        assertEquals("Gemini 자동화 실행 단계 완료 실패", failure.message)
    }

    @Test
    fun pastePromptOnly_whenFlowFailsWithReportedFailure_preservesOriginalFailure() = runBlocking {
        val failureDeferred = CompletableDeferred<AutomationRunState.Failure>()
        var doneCalled = false
        val specificError = "클립보드 준비 실패"

        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, notifyState ->
                notifyState(AutomationRunState.Failure(specificError))
                false
            }
        )

        automation.pastePromptOnly(
            prompt = "test prompt",
            onStateChange = { state ->
                if (state is AutomationRunState.Failure) {
                    failureDeferred.complete(state)
                }
            },
            onDone = { doneCalled = true }
        )

        val failure = withTimeout(3000) { failureDeferred.await() }
        assertFalse("onDone은 호출되지 않아야 합니다.", doneCalled)
        assertEquals(specificError, failure.message)
    }

    @Test
    fun targetAppUnexpectedExitPolicy_respectsThresholdAndFlags() {
        assertNull(TargetAppUnexpectedExitPolicy.nextMissingSinceMillis(true, 1_000L, 1_500L))
        assertEquals(1_500L, TargetAppUnexpectedExitPolicy.nextMissingSinceMillis(false, null, 1_500L))
        assertEquals(1_500L, TargetAppUnexpectedExitPolicy.nextMissingSinceMillis(false, 1_500L, 2_000L))

        assertFalse(
            TargetAppUnexpectedExitPolicy.shouldFailForUnexpectedExit(
                detectUnexpectedExit = true,
                allowTargetRelaunch = false,
                isTargetForeground = false,
                missingSinceMillis = 1_000L,
                nowMillis = 3_999L
            )
        )
        assertTrue(
            TargetAppUnexpectedExitPolicy.shouldFailForUnexpectedExit(
                detectUnexpectedExit = true,
                allowTargetRelaunch = false,
                isTargetForeground = false,
                missingSinceMillis = 1_000L,
                nowMillis = 4_000L
            )
        )
        assertFalse(
            TargetAppUnexpectedExitPolicy.shouldFailForUnexpectedExit(
                detectUnexpectedExit = true,
                allowTargetRelaunch = true,
                isTargetForeground = false,
                missingSinceMillis = 1_000L,
                nowMillis = 10_000L
            )
        )
    }

    @Test
    fun sendPrompt_whenTargetAppDisappearsContinuously_failsEarlyWithUnexpectedExitMessage() = runBlocking {
        val clock = AtomicLong(0L)
        val failureDeferred = CompletableDeferred<AutomationRunState.Failure>()
        var doneCalled = false

        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, _ -> true },
            isTargetAppForeground = { false },
            uptimeMillisProvider = { clock.get() },
            waitForRetry = { waitMs -> clock.addAndGet(waitMs) }
        )

        automation.sendPrompt(
            prompt = "test prompt",
            newChatMode = NewChatMode.Subsequent,
            onStateChange = { state ->
                if (state is AutomationRunState.Failure) {
                    failureDeferred.complete(state)
                }
            },
            onDone = { doneCalled = true }
        )

        val failure = withTimeout(3000) { failureDeferred.await() }
        assertFalse("onDone은 호출되지 않아야 합니다.", doneCalled)
        assertEquals("Gemini 앱이 비정상 종료(또는 이탈)되어 자동화를 중단했습니다.", failure.message)
        assertTrue(
            "10초 전체 재시도 전에 조기 종료되어야 합니다. 실제 경과: ${clock.get()}ms",
            clock.get() < 5_000L
        )
    }

    @Test
    fun retryUntilFound_whenForegroundRecoversBeforeThreshold_resetsMissingTimerAndSucceeds() = runBlocking {
        val clock = AtomicLong(0L)
        var attempts = 0
        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, _ -> true },
            isTargetAppForeground = {
                // 0ms..2000ms 이탈 후 2200ms 복귀, 다시 2400ms..4400ms 이탈해도 연속 3초 미만이면 성공해야 함
                val now = clock.get()
                now in 2_200L..2_399L || now >= 4_600L
            },
            uptimeMillisProvider = { clock.get() },
            waitForRetry = { waitMs -> clock.addAndGet(waitMs) }
        )

        val result = automation.runRetryUntilFound(
            allowTargetRelaunch = false,
            detectUnexpectedExit = true
        ) {
            attempts++
            if (clock.get() >= 4_600L) "found" else null
        }

        assertEquals("found", result)
        assertTrue(attempts > 1)
    }

    @Test
    fun retryUntilFound_whenAllowTargetRelaunchIsTrue_doesNotFailForUnexpectedExit() = runBlocking {
        val clock = AtomicLong(0L)
        val states = mutableListOf<AutomationRunState>()
        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, _ -> true },
            isTargetAppForeground = { false },
            relaunchTargetApp = { true },
            uptimeMillisProvider = { clock.get() },
            waitForRetry = { waitMs -> clock.addAndGet(waitMs) }
        )

        val result = automation.runRetryUntilFound(
            allowTargetRelaunch = true,
            detectUnexpectedExit = true,
            onState = { states += it }
        ) {
            if (clock.get() >= 4_000L) "recovered" else null
        }

        assertEquals("recovered", result)
        assertTrue(states.none { it is AutomationRunState.Failure })
    }

    @Test
    fun sendPrompt_onExplicitFailure_recordsFailureOnceWithFlowAndLastStep() = runBlocking {
        val failureDeferred = CompletableDeferred<AutomationRunState.Failure>()
        val recordedFailures = mutableListOf<Pair<String?, String>>()
        val specificError = "Gemini 사이드바 새 채팅 못 찾음"

        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, notifyState ->
                notifyState(AutomationRunState.Running("사이드바 새 채팅 찾는 중 (#3)"))
                notifyState(AutomationRunState.Failure(specificError))
                notifyState(AutomationRunState.Failure("중복 실패 무시"))
                false
            },
            onFailureRecorded = { step, message ->
                recordedFailures += step to message
            }
        )

        automation.sendPrompt(
            prompt = "test prompt",
            newChatMode = NewChatMode.Subsequent,
            onStateChange = { state ->
                if (state is AutomationRunState.Failure) {
                    failureDeferred.complete(state)
                }
            },
            onDone = {}
        )

        val failure = withTimeout(3000) { failureDeferred.await() }
        assertEquals(specificError, failure.message)
        assertEquals(1, recordedFailures.size)
        assertEquals("[Subsequent] 사이드바 새 채팅 찾는 중 (#3)", recordedFailures.first().first)
        assertEquals(specificError, recordedFailures.first().second)
    }

    @Test
    fun sendPrompt_onUnexpectedException_recordsFailureOnce() = runBlocking {
        val failureDeferred = CompletableDeferred<AutomationRunState.Failure>()
        val recordedFailures = mutableListOf<Pair<String?, String>>()

        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, notifyState ->
                notifyState(AutomationRunState.Running("사이드바 여는 중"))
                throw IllegalStateException("트리 조회 예외")
            },
            onFailureRecorded = { step, message ->
                recordedFailures += step to message
            }
        )

        automation.sendPrompt(
            prompt = "test prompt",
            newChatMode = NewChatMode.Initial,
            onStateChange = { state ->
                if (state is AutomationRunState.Failure) {
                    failureDeferred.complete(state)
                }
            },
            onDone = {}
        )

        val failure = withTimeout(3000) { failureDeferred.await() }
        assertTrue(failure.message.contains("트리 조회 예외"))
        assertEquals(1, recordedFailures.size)
        assertEquals("[Initial] 사이드바 여는 중", recordedFailures.first().first)
        assertEquals(failure.message, recordedFailures.first().second)
    }

    @Test
    fun pastePromptOnly_whenCancelled_emitsStoppedAndDoesNotRecordFailure() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val recordedFailures = mutableListOf<Pair<String?, String>>()
        val observedStates = mutableListOf<AutomationRunState>()

        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, _ ->
                started.complete(Unit)
                try {
                    CompletableDeferred<Boolean>().await()
                } finally {
                    cancelled.complete(Unit)
                }
            },
            onFailureRecorded = { step, message ->
                recordedFailures += step to message
            }
        )

        automation.pastePromptOnly(
            prompt = "test prompt",
            onStateChange = { state ->
                observedStates += state
                if (state == AutomationRunState.Stopped) {
                    stopped.complete(Unit)
                }
            },
            onDone = {}
        )

        withTimeout(3000) { started.await() }
        automation.cancelCurrentRun()
        withTimeout(3000) { cancelled.await() }
        withTimeout(3000) { stopped.await() }
        assertTrue(recordedFailures.isEmpty())
        assertTrue(observedStates.contains(AutomationRunState.Stopped))
        assertTrue(observedStates.none { it is AutomationRunState.Failure })
    }

    @Test
    fun sendPrompt_whenOverlayBlocksSendButton_dismissesOverlayAndRecoversSend() = runBlocking {
        var overlayVisible = true
        var dismissCalls = 0
        var sendLookupCount = 0
        val fakeNode = sun.misc.Unsafe::class.java
            .getDeclaredField("theUnsafe")
            .apply { isAccessible = true }
            .get(null)
            .let { it as sun.misc.Unsafe }
            .allocateInstance(AccessibilityNodeInfo::class.java) as AccessibilityNodeInfo
        val doneDeferred = CompletableDeferred<Unit>()
        val states = mutableListOf<AutomationRunState>()

        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, _ -> true },
            onFindInputNode = { fakeNode },
            onFindSendNode = {
                sendLookupCount += 1
                if (overlayVisible) null else fakeNode
            },
            onDismissOverlay = {
                if (overlayVisible) {
                    dismissCalls += 1
                    overlayVisible = false
                    true
                } else {
                    false
                }
            },
            onPerformSendClick = { true },
            onIsSendConfirmed = { true },
            onApplyPromptText = { _, _ -> true },
            onIsNodeTextApplied = { _, _ -> true }
        )

        automation.sendPrompt(
            prompt = "ping",
            newChatMode = NewChatMode.Subsequent,
            onStateChange = { states += it },
            onDone = { doneDeferred.complete(Unit) }
        )

        withTimeout(3000) { doneDeferred.await() }
        assertEquals(1, dismissCalls)
        assertTrue(sendLookupCount >= 2)
        assertTrue(states.none { it is AutomationRunState.Failure })
    }

    @Test
    fun sendPrompt_whenFirstAttemptSucceeds_neverChecksBlockingOverlay() = runBlocking {
        var dismissCalls = 0
        val fakeNode = sun.misc.Unsafe::class.java
            .getDeclaredField("theUnsafe")
            .apply { isAccessible = true }
            .get(null)
            .let { it as sun.misc.Unsafe }
            .allocateInstance(AccessibilityNodeInfo::class.java) as AccessibilityNodeInfo
        val doneDeferred = CompletableDeferred<Unit>()

        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, _ -> true },
            onFindInputNode = { fakeNode },
            onFindSendNode = { fakeNode },
            onDismissOverlay = {
                dismissCalls += 1
                false
            },
            onPerformSendClick = { true },
            onIsSendConfirmed = { true },
            onApplyPromptText = { _, _ -> true },
            onIsNodeTextApplied = { _, _ -> true }
        )

        automation.sendPrompt(
            prompt = "ping",
            newChatMode = NewChatMode.Subsequent,
            onStateChange = {},
            onDone = { doneDeferred.complete(Unit) }
        )

        withTimeout(3000) { doneDeferred.await() }
        assertEquals(0, dismissCalls)
    }

    @Test
    fun sendPrompt_passesIncrementingAttemptToFindSendNode() = runBlocking {
        val observedAttempts = mutableListOf<Int>()
        val fakeNode = sun.misc.Unsafe::class.java
            .getDeclaredField("theUnsafe")
            .apply { isAccessible = true }
            .get(null)
            .let { it as sun.misc.Unsafe }
            .allocateInstance(AccessibilityNodeInfo::class.java) as AccessibilityNodeInfo
        val doneDeferred = CompletableDeferred<Unit>()

        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, _ -> true },
            onFindInputNode = { fakeNode },
            onFindSendNodeWithAttempt = { attempt ->
                observedAttempts += attempt
                if (attempt >= 3) fakeNode else null
            },
            onPerformSendClick = { true },
            onIsSendConfirmed = { true },
            onApplyPromptText = { _, _ -> true },
            onIsNodeTextApplied = { _, _ -> true }
        )

        automation.sendPrompt(
            prompt = "ping",
            newChatMode = NewChatMode.Subsequent,
            onStateChange = {},
            onDone = { doneDeferred.complete(Unit) }
        )

        withTimeout(3000) { doneDeferred.await() }
        assertEquals(listOf(1, 2, 3), observedAttempts)
    }

    @Test
    fun sendPrompt_whenInputTextResetDuringSendWait_reappliesPromptAndSucceeds() = runBlocking {
        var applyCalls = 0
        var textPresent = false
        val fakeNode = sun.misc.Unsafe::class.java
            .getDeclaredField("theUnsafe")
            .apply { isAccessible = true }
            .get(null)
            .let { it as sun.misc.Unsafe }
            .allocateInstance(AccessibilityNodeInfo::class.java) as AccessibilityNodeInfo
        val doneDeferred = CompletableDeferred<Unit>()
        val states = mutableListOf<AutomationRunState>()

        val automation = FakeAccessibilityPromptAutomation(
            coroutineScope = this,
            targetAppName = "Gemini",
            onOpenNewChat = { _, _ -> true },
            onFindInputNode = { fakeNode },
            onFindSendNodeWithAttempt = { attempt ->
                // 1회차 이후 Zero State 리셋으로 텍스트가 지워져 보내기 버튼이 사라졌다고 가정
                if (attempt == 1 && applyCalls == 1) {
                    textPresent = false
                    null
                } else if (textPresent) {
                    fakeNode
                } else {
                    null
                }
            },
            onApplyPromptText = { _, _ ->
                applyCalls += 1
                textPresent = true
                true
            },
            onIsNodeTextApplied = { _, _ -> textPresent },
            onPerformSendClick = { true },
            onIsSendConfirmed = { true }
        )

        automation.sendPrompt(
            prompt = "ping",
            newChatMode = NewChatMode.Subsequent,
            onStateChange = { states += it },
            onDone = { doneDeferred.complete(Unit) }
        )

        withTimeout(3000) { doneDeferred.await() }
        assertEquals(2, applyCalls)
        assertTrue(states.none { it is AutomationRunState.Failure })
    }

    private class FakeAccessibilityPromptAutomation(
        coroutineScope: CoroutineScope,
        targetAppName: String = "TestTarget",
        private val onOpenNewChat: suspend (NewChatMode, suspend (AutomationRunState) -> Unit) -> Boolean,
        private val onFindInputNode: () -> AccessibilityNodeInfo? = { null },
        private val onFindSendNode: () -> AccessibilityNodeInfo? = { null },
        private val onFindSendNodeWithAttempt: ((Int) -> AccessibilityNodeInfo?)? = null,
        private val onDismissOverlay: suspend (suspend (AutomationRunState) -> Unit) -> Boolean = { false },
        private val onPerformSendClick: (AccessibilityNodeInfo) -> Boolean = { false },
        private val onIsSendConfirmed: (String) -> Boolean = { false },
        private val onApplyPromptText: (suspend (AccessibilityNodeInfo, String) -> Boolean)? = null,
        private val onIsNodeTextApplied: ((AccessibilityNodeInfo, String) -> Boolean)? = null,
        isTargetAppForeground: (() -> Boolean)? = null,
        relaunchTargetApp: (() -> Boolean)? = null,
        uptimeMillisProvider: () -> Long = { System.currentTimeMillis() },
        waitForRetry: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
        onFailureRecorded: ((String?, String) -> Unit)? = null
    ) : AccessibilityPromptAutomation(
        coroutineScope = coroutineScope,
        dispatcher = Dispatchers.Unconfined,
        mainDispatcher = Dispatchers.Unconfined,
        targetAppName = targetAppName,
        waitForRetry = waitForRetry,
        isTargetAppForeground = isTargetAppForeground,
        relaunchTargetApp = relaunchTargetApp,
        uptimeMillisProvider = uptimeMillisProvider,
        onFailureRecorded = onFailureRecorded
    ) {
        suspend fun <T> runRetryUntilFound(
            allowTargetRelaunch: Boolean,
            detectUnexpectedExit: Boolean,
            onState: (AutomationRunState) -> Unit = {},
            action: suspend (Int) -> T?
        ): T? = retryUntilFound(
            actionName = "찾는 중",
            failureMessage = "기본 실패",
            notifyState = { onState(it) },
            allowTargetRelaunch = allowTargetRelaunch,
            detectUnexpectedExit = detectUnexpectedExit,
            action = action
        )

        override suspend fun openNewChat(
            newChatMode: NewChatMode,
            notifyState: suspend (AutomationRunState) -> Unit
        ): Boolean {
            return onOpenNewChat(newChatMode, notifyState)
        }

        override suspend fun dismissBlockingOverlayIfPresent(
            notifyState: suspend (AutomationRunState) -> Unit
        ): Boolean = onDismissOverlay(notifyState)

        override fun findInputNode(): AccessibilityNodeInfo? = onFindInputNode()
        override fun findSendNode(): AccessibilityNodeInfo? = onFindSendNode()
        override fun findSendNode(attempt: Int): AccessibilityNodeInfo? =
            onFindSendNodeWithAttempt?.invoke(attempt) ?: onFindSendNode()
        override fun performSendClick(sendNode: AccessibilityNodeInfo): Boolean = onPerformSendClick(sendNode)
        override fun isSendConfirmed(prompt: String): Boolean = onIsSendConfirmed(prompt)

        override suspend fun applyPromptText(
            inputNode: AccessibilityNodeInfo,
            prompt: String
        ): Boolean {
            return if (onApplyPromptText != null) {
                onApplyPromptText.invoke(inputNode, prompt)
            } else {
                super.applyPromptText(inputNode, prompt)
            }
        }

        override fun isNodeTextApplied(node: AccessibilityNodeInfo, prompt: String): Boolean {
            return if (onIsNodeTextApplied != null) {
                onIsNodeTextApplied.invoke(node, prompt)
            } else {
                super.isNodeTextApplied(node, prompt)
            }
        }
    }
}
