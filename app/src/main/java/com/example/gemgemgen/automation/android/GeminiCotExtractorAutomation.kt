// 역할: Gemini 모바일 앱 사고 단계(CoT) 시트 자동 열기·조기 종료 스크롤 수집·폴백 재시도·원상 복구를 조율하는 접근성 자동화 엔진입니다.
package com.example.gemgemgen.automation.android

import com.example.gemgemgen.automation.domain.GeminiCotTextFormatter
import com.example.gemgemgen.automation.usecase.GeminiCotCopyResult
import kotlinx.coroutines.delay

internal class GeminiCotExtractorAutomation(
    private val screen: GeminiCotScreenAdapter,
    private val currentEventSeq: () -> Long,
    private val waitForWindowChangeSince: suspend (Long, Long) -> Unit,
    private val settleDelay: suspend (Long) -> Unit = { delay(it) }
) {
    suspend fun execute(): GeminiCotCopyResult {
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
        } finally {
            if (didAutoOpen) {
                dismissBottomSheetSafely()
            }
        }

        val formatted = GeminiCotTextFormatter.formatFromScrollSnapshots(snapshots)
        return if (formatted.formattedText.isBlank()) {
            GeminiCotCopyResult.CotNotFound
        } else {
            GeminiCotCopyResult.Success(
                formattedText = formatted.formattedText,
                stepCount = formatted.stepCount
            )
        }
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
    }
}
