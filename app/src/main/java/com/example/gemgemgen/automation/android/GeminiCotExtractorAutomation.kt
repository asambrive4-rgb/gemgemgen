// 역할: Gemini 모바일 앱 사고 단계(CoT) 시트 자동 열기·수집·정제와 현재 채팅방 입력창 교체 붙여넣기·커서 끝 이동을 조율하는 접근성 자동화 엔진입니다.
package com.example.gemgemgen.automation.android

import com.example.gemgemgen.automation.domain.GeminiCotTextFormatter
import com.example.gemgemgen.automation.usecase.GeminiCotCopyResult
import com.example.gemgemgen.automation.usecase.GeminiCotDebugPasteResult
import kotlinx.coroutines.delay

internal class GeminiCotExtractorAutomation(
    private val screen: GeminiCotScreenAdapter,
    private val currentEventSeq: () -> Long,
    private val waitForWindowChangeSince: suspend (Long, Long) -> Unit,
    private val settleDelay: suspend (Long) -> Unit = { delay(it) }
) {
    suspend fun execute(): GeminiCotCopyResult =
        extractCotInternal(alwaysDismissSheetOnSuccess = false)

    suspend fun executeAndPasteDebugPrompt(
        promptBuilder: (String) -> String
    ): GeminiCotDebugPasteResult {
        val extractResult = extractCotInternal(alwaysDismissSheetOnSuccess = true)
        if (extractResult !is GeminiCotCopyResult.Success) {
            return when (extractResult) {
                GeminiCotCopyResult.AccessibilityUnavailable -> GeminiCotDebugPasteResult.AccessibilityUnavailable
                GeminiCotCopyResult.GeminiWindowNotFound -> GeminiCotDebugPasteResult.GeminiWindowNotFound
                GeminiCotCopyResult.CotNotFound -> GeminiCotDebugPasteResult.CotNotFound
                GeminiCotCopyResult.InProgress -> GeminiCotDebugPasteResult.InProgress
                is GeminiCotCopyResult.Failure -> GeminiCotDebugPasteResult.Failure(extractResult.message)
                is GeminiCotCopyResult.Success -> error("unreachable")
            }
        }

        if (screen.isThinkingSheetOpen()) {
            dismissBottomSheetSafely()
            if (screen.isThinkingSheetOpen()) {
                return GeminiCotDebugPasteResult.PasteFailed("사고 단계 창을 닫지 못해 입력창에 붙여넣지 못했습니다.")
            }
        }

        settleDelay(POST_DISMISS_INPUT_SETTLE_MS)

        val assembledPrompt = promptBuilder(extractResult.formattedText)
        if (assembledPrompt.isBlank()) {
            return GeminiCotDebugPasteResult.Failure("CoT 디버깅 프롬프트가 비어 있습니다.")
        }

        if (!waitForChatInputNode()) {
            return GeminiCotDebugPasteResult.PasteFailed("현재 Gemini 채팅 입력창을 찾지 못했습니다.")
        }

        if (!screen.isChatInputEditableAndFocused()) {
            val focusSeq = currentEventSeq()
            screen.clickChatInputNode(useCoordinateFallback = false)
            waitForWindowChangeSince(focusSeq, INPUT_FOCUS_WAIT_MS)
            settleDelay(INPUT_FOCUS_SETTLE_MS)

            if (!screen.isChatInputEditableAndFocused()) {
                val tapSeq = currentEventSeq()
                screen.clickChatInputNode(useCoordinateFallback = true)
                waitForWindowChangeSince(tapSeq, INPUT_FOCUS_WAIT_MS)
                settleDelay(INPUT_FOCUS_SETTLE_MS)
            }
        }

        var pasted = screen.replaceChatInputText(assembledPrompt)
        if (!pasted) {
            val tapSeq = currentEventSeq()
            screen.clickChatInputNode(useCoordinateFallback = true)
            waitForWindowChangeSince(tapSeq, INPUT_FOCUS_WAIT_MS)
            settleDelay(INPUT_FOCUS_SETTLE_MS)
            pasted = screen.replaceChatInputText(assembledPrompt)
        }
        if (!pasted) {
            pasted = screen.fallbackClearAndPasteChatInputText(assembledPrompt)
        }
        if (!pasted) {
            return GeminiCotDebugPasteResult.PasteFailed("현재 Gemini 채팅 입력창에 붙여넣지 못했습니다.")
        }

        settleDelay(CURSOR_SETTLE_DELAY_MS)
        screen.focusChatInputAndMoveCursorToEnd(assembledPrompt.length)

        return GeminiCotDebugPasteResult.Success(stepCount = extractResult.stepCount)
    }

    private suspend fun extractCotInternal(
        alwaysDismissSheetOnSuccess: Boolean
    ): GeminiCotCopyResult {
        if (!screen.hasGeminiWindow()) {
            return GeminiCotCopyResult.GeminiWindowNotFound
        }

        val alreadyOpen = screen.isThinkingSheetOpen()
        val didAutoOpen = !alreadyOpen

        if (didAutoOpen) {
            if (!openThinkingStepsSheet()) {
                return GeminiCotCopyResult.CotNotFound
            }
        } else {
            rewindAlreadyOpenSheetToTop()
        }

        val snapshots = mutableListOf<List<String>>()
        var formattedText = ""
        var stepCount = 0
        try {
            var current = screen.readThinkingSheetSnapshot()
            if (current == null || current.texts.isEmpty()) {
                settleDelay(EMPTY_SNAPSHOT_RETRY_DELAY_MS)
                current = screen.readThinkingSheetSnapshot()
            }

            var lastTexts: List<String> = emptyList()
            var unchangedCount = 0

            for (step in 0 until MAX_SCROLL_STEPS) {
                if (current == null || current.texts.isEmpty()) break

                if (current.texts != lastTexts) {
                    snapshots.add(current.texts)
                    lastTexts = current.texts
                }

                // 하단 모델 표기 푸터가 이미 보이면 불필요한 스크롤·스와이프 없이 즉시 종료한다.
                if (current.texts.lastOrNull()?.let(GeminiCotTextFormatter::isTerminalFooterLine) == true) {
                    break
                }

                val actionSeq = currentEventSeq()
                val actionMoved = screen.scrollThinkingSheetForwardAction()
                var next: ThinkingSheetSnapshot? = null

                if (actionMoved) {
                    waitForWindowChangeSince(actionSeq, SCROLL_EVENT_WAIT_MS)
                    settleDelay(SCROLL_SETTLE_DELAY_MS)
                    next = screen.readThinkingSheetSnapshot()
                }

                val actionStalled = !actionMoved ||
                    (next != null && next.texts == current.texts && next.containerTop == current.containerTop)

                if (actionStalled) {
                    val swipeSeq = currentEventSeq()
                    val swiped = screen.swipeThinkingSheetUp()
                    if (!swiped) break
                    waitForWindowChangeSince(swipeSeq, SWIPE_EVENT_WAIT_MS)
                    settleDelay(SWIPE_SETTLE_DELAY_MS)
                    next = screen.readThinkingSheetSnapshot()
                }

                if (next == null) break

                if (next.texts == current.texts && next.containerTop == current.containerTop) {
                    unchangedCount += 1
                    if (unchangedCount >= MAX_UNCHANGED_AFTER_BOTH_SCROLLS) {
                        break
                    }
                } else {
                    unchangedCount = 0
                    current = next
                }
            }

            val formatted = GeminiCotTextFormatter.formatFromScrollSnapshots(snapshots)
            formattedText = formatted.formattedText
            stepCount = formatted.stepCount
        } finally {
            if (didAutoOpen || (alwaysDismissSheetOnSuccess && formattedText.isNotBlank())) {
                dismissBottomSheetSafely()
            }
        }

        return if (formattedText.isBlank()) {
            GeminiCotCopyResult.CotNotFound
        } else {
            GeminiCotCopyResult.Success(
                formattedText = formattedText,
                stepCount = stepCount
            )
        }
    }

    private suspend fun waitForChatInputNode(): Boolean {
        if (screen.hasChatInputNode()) return true
        repeat(INPUT_SEARCH_MAX_POLLS) {
            val seq = currentEventSeq()
            waitForWindowChangeSince(seq, INPUT_SEARCH_POLL_WAIT_MS)
            if (screen.hasChatInputNode()) return true
        }
        return false
    }

    private suspend fun openThinkingStepsSheet(): Boolean {
        if (!ensureOptionsButtonVisible()) return false

        val menuClicked = clickOptionsAndOpenThinkingItem(useCoordinateFallback = false)
            ?: clickOptionsAndOpenThinkingItem(useCoordinateFallback = true)
            ?: return false

        if (!menuClicked) return false

        if (waitForThinkingSheetContent(MENU_SHEET_OPEN_POLLS, MENU_SHEET_POLL_WAIT_MS)) {
            return true
        }

        // DeX 비포커스 창에서 ACTION_CLICK이 무시된 경우 좌표 탭으로 1회 재시도한다.
        if (screen.clickShowThinkingMenuItem(useCoordinateFallback = true)) {
            return waitForThinkingSheetContent(
                MENU_SHEET_FALLBACK_POLLS,
                MENU_SHEET_POLL_WAIT_MS
            )
        }
        return screen.isThinkingSheetOpen()
    }

    /**
     * 반환값:
     * - `true`: '사고 단계 보기' 클릭 완료
     * - `false`: 팝업은 열렸으나 '사고 단계 보기' 항목이 없음 (재시도 불필요)
     * - `null`: 팝업 자체가 열리지 않음 (좌표 탭 폴백 가능)
     */
    private suspend fun clickOptionsAndOpenThinkingItem(
        useCoordinateFallback: Boolean
    ): Boolean? {
        val clickSeq = currentEventSeq()
        val clickedOptions = screen.clickOptionsButton(useCoordinateFallback)
        if (!clickedOptions) {
            return if (useCoordinateFallback) false else null
        }

        val maxPolls = if (useCoordinateFallback) MENU_FALLBACK_POLL_ATTEMPTS else MENU_POLL_ATTEMPTS
        var menuVisiblePolls = 0

        repeat(maxPolls) {
            waitForWindowChangeSince(clickSeq, MENU_POLL_WAIT_MS)
            if (screen.clickShowThinkingMenuItem(useCoordinateFallback = false)) {
                return true
            }
            if (screen.isOptionsPopupVisible()) {
                menuVisiblePolls += 1
                if (menuVisiblePolls >= MAX_MENU_VISIBLE_WITHOUT_COT_POLLS) {
                    screen.dismissPopupMenuIfOpen()
                    return false
                }
            }
        }

        if (menuVisiblePolls > 0) {
            screen.dismissPopupMenuIfOpen()
            return false
        }
        return null
    }

    private suspend fun waitForThinkingSheetContent(
        maxPolls: Int,
        pollWaitMs: Long
    ): Boolean {
        repeat(maxPolls) {
            val snapshot = screen.readThinkingSheetSnapshot()
            if (snapshot != null && snapshot.texts.isNotEmpty()) {
                return true
            }
            val seq = currentEventSeq()
            waitForWindowChangeSince(seq, pollWaitMs)
        }
        return screen.isThinkingSheetOpen()
    }

    private suspend fun ensureOptionsButtonVisible(): Boolean {
        if (screen.hasOptionsButton()) return true

        repeat(MAX_CHAT_SCROLL_ATTEMPTS) { attempt ->
            val seq = currentEventSeq()
            val scrolled = screen.scrollChatDown(
                preferScrollToBottom = attempt == MAX_CHAT_SCROLL_ATTEMPTS - 1
            )
            if (!scrolled) return@repeat
            waitForWindowChangeSince(seq, CHAT_SCROLL_WAIT_MS)
            settleDelay(CHAT_SCROLL_SETTLE_MS)
            if (screen.hasOptionsButton()) return true
        }
        return false
    }

    private suspend fun rewindAlreadyOpenSheetToTop() {
        var previousTexts = screen.readThinkingSheetSnapshot()?.texts
        repeat(MAX_REWIND_STEPS) {
            val seq = currentEventSeq()
            if (!screen.scrollThinkingSheetBackward()) {
                return
            }
            waitForWindowChangeSince(seq, REWIND_EVENT_WAIT_MS)
            settleDelay(REWIND_SETTLE_DELAY_MS)
            val currentTexts = screen.readThinkingSheetSnapshot()?.texts
            if (currentTexts == previousTexts) {
                return
            }
            previousTexts = currentTexts
        }
    }

    private suspend fun dismissBottomSheetSafely() {
        for (attempt in 0 until MAX_DISMISS_ATTEMPTS) {
            if (!screen.isThinkingSheetOpen()) return
            val seq = currentEventSeq()
            screen.dismissThinkingSheetStep(attempt)
            repeat(DISMISS_POLL_ATTEMPTS) {
                waitForWindowChangeSince(seq, DISMISS_POLL_WAIT_MS)
                if (!screen.isThinkingSheetOpen()) return
            }
        }
    }

    private companion object {
        const val MAX_CHAT_SCROLL_ATTEMPTS = 3
        const val MAX_REWIND_STEPS = 10
        const val MAX_SCROLL_STEPS = 25
        const val MAX_UNCHANGED_AFTER_BOTH_SCROLLS = 1
        const val MAX_DISMISS_ATTEMPTS = 3

        const val MENU_POLL_ATTEMPTS = 4
        const val MENU_FALLBACK_POLL_ATTEMPTS = 6
        const val MENU_POLL_WAIT_MS = 110L
        const val MAX_MENU_VISIBLE_WITHOUT_COT_POLLS = 3

        const val MENU_SHEET_OPEN_POLLS = 4
        const val MENU_SHEET_FALLBACK_POLLS = 8
        const val MENU_SHEET_POLL_WAIT_MS = 120L
        const val EMPTY_SNAPSHOT_RETRY_DELAY_MS = 150L

        const val CHAT_SCROLL_WAIT_MS = 220L
        const val CHAT_SCROLL_SETTLE_MS = 60L

        const val REWIND_EVENT_WAIT_MS = 120L
        const val REWIND_SETTLE_DELAY_MS = 40L

        const val SCROLL_EVENT_WAIT_MS = 180L
        const val SCROLL_SETTLE_DELAY_MS = 60L
        const val SWIPE_EVENT_WAIT_MS = 240L
        const val SWIPE_SETTLE_DELAY_MS = 80L

        const val DISMISS_POLL_ATTEMPTS = 4
        const val DISMISS_POLL_WAIT_MS = 90L

        const val POST_DISMISS_INPUT_SETTLE_MS = 120L
        const val INPUT_SEARCH_MAX_POLLS = 6
        const val INPUT_SEARCH_POLL_WAIT_MS = 120L
        const val INPUT_FOCUS_WAIT_MS = 140L
        const val INPUT_FOCUS_SETTLE_MS = 80L
        const val CURSOR_SETTLE_DELAY_MS = 60L
    }
}
