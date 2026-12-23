// 역할: GeminiCotExtractorAutomation의 조기 종료, DeX 탭 폴백, 반펼침 확장, 9:16 스크롤 탐색, 기펼침 역감기 및 무CoT 팝업 닫기 로직을 검증하는 단위 테스트입니다.
package com.example.gemgemgen.automation.android

import com.example.gemgemgen.automation.usecase.GeminiCotCopyResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiCotExtractorAutomationTest {

    private class FakeGeminiCotScreenAdapter(
        var hasWindow: Boolean = true,
        var sheetOpen: Boolean = false,
        var optionsVisible: Boolean = true,
        var popupOpen: Boolean = false,
        var popupHasThinkingItem: Boolean = true,
        var snapshots: List<ThinkingSheetSnapshot> = emptyList(),
        var startIndex: Int = 0,
        var requireCoordinateFallbackForOptions: Boolean = false,
        var requireCoordinateFallbackForMenuItem: Boolean = false,
        var scrollForwardWorks: Boolean = true,
        var swipeUpWorks: Boolean = true,
        var onChatScroll: (() -> Unit)? = null
    ) : GeminiCotScreenAdapter {
        var index: Int = startIndex
        var eventSeq: Long = 0L

        var chatScrollCount = 0
        var optionsActionClickCount = 0
        var optionsTapFallbackCount = 0
        var menuActionClickCount = 0
        var menuTapFallbackCount = 0
        var popupDismissCount = 0
        var rewindCount = 0
        var scrollForwardCount = 0
        var swipeUpCount = 0
        var dismissSheetCount = 0

        override fun hasGeminiWindow(): Boolean = hasWindow

        override fun isThinkingSheetOpen(): Boolean = sheetOpen

        override fun readThinkingSheetSnapshot(): ThinkingSheetSnapshot? =
            if (sheetOpen) snapshots.getOrNull(index) else null

        override fun hasOptionsButton(): Boolean = optionsVisible

        override suspend fun clickOptionsButton(useCoordinateFallback: Boolean): Boolean {
            if (!optionsVisible) return false
            if (useCoordinateFallback) optionsTapFallbackCount += 1 else optionsActionClickCount += 1
            if (requireCoordinateFallbackForOptions && !useCoordinateFallback) {
                return true // 클릭 신호는 성공했으나 비포커스 창이라 팝업이 뜨지 않음
            }
            popupOpen = true
            eventSeq += 1L
            return true
        }

        override suspend fun scrollChatDown(preferScrollToBottom: Boolean): Boolean {
            chatScrollCount += 1
            onChatScroll?.invoke()
            eventSeq += 1L
            return true
        }

        override fun isOptionsPopupVisible(): Boolean = popupOpen

        override suspend fun clickShowThinkingMenuItem(useCoordinateFallback: Boolean): Boolean {
            if (!popupOpen || !popupHasThinkingItem) return false
            if (useCoordinateFallback) menuTapFallbackCount += 1 else menuActionClickCount += 1
            if (requireCoordinateFallbackForMenuItem && !useCoordinateFallback) {
                return true // 클릭 신호는 성공했으나 시트가 열리지 않음
            }
            popupOpen = false
            sheetOpen = true
            eventSeq += 1L
            return true
        }

        override suspend fun dismissPopupMenuIfOpen() {
            if (popupOpen) {
                popupDismissCount += 1
                popupOpen = false
                eventSeq += 1L
            }
        }

        override fun scrollThinkingSheetBackward(): Boolean {
            if (!sheetOpen || index <= 0) return false
            index -= 1
            rewindCount += 1
            eventSeq += 1L
            return true
        }

        override fun scrollThinkingSheetForwardAction(): Boolean {
            if (!sheetOpen || !scrollForwardWorks) return false
            scrollForwardCount += 1
            if (index < snapshots.lastIndex) {
                index += 1
                eventSeq += 1L
            }
            return true
        }

        override suspend fun swipeThinkingSheetUp(): Boolean {
            if (!sheetOpen || !swipeUpWorks) return false
            swipeUpCount += 1
            if (index < snapshots.lastIndex) {
                index += 1
                eventSeq += 1L
            }
            return true
        }

        override suspend fun dismissThinkingSheetStep(attempt: Int): Boolean {
            dismissSheetCount += 1
            sheetOpen = false
            eventSeq += 1L
            return true
        }
    }

    private fun automationFor(adapter: FakeGeminiCotScreenAdapter): GeminiCotExtractorAutomation =
        GeminiCotExtractorAutomation(
            screen = adapter,
            currentEventSeq = { adapter.eventSeq },
            waitForWindowChangeSince = { _, _ -> },
            settleDelay = {}
        )

    @Test
    fun execute_shortCotWithTerminalFooter_exitsImmediatelyWithoutScrolling() = runBlocking {
        val adapter = FakeGeminiCotScreenAdapter(
            snapshots = listOf(
                ThinkingSheetSnapshot(
                    texts = listOf(
                        "Step 1", "First body text.",
                        "Step 2", "Second body text.",
                        "Step 3", "Third body text.",
                        "Step 4", "Fourth body text.",
                        "Step 5", "Fifth body text.",
                        "Nano Banana 3 모델 사용됨"
                    ),
                    containerTop = 900
                )
            )
        )

        val result = automationFor(adapter).execute()

        assertTrue(result is GeminiCotCopyResult.Success)
        assertEquals(5, (result as GeminiCotCopyResult.Success).stepCount)
        assertEquals(0, adapter.scrollForwardCount)
        assertEquals(0, adapter.swipeUpCount)
        assertEquals(1, adapter.dismissSheetCount)
    }

    @Test
    fun execute_longCotHalfSheetExpandsThenScrolls_mergesAllStepsWithoutDoubleSwipe() = runBlocking {
        val page1 = listOf(
            "Step 1", "Body one description.",
            "Step 2", "Body two description.",
            "Step 3", "Body three description.",
            "Step 4", "Body four description."
        )
        val page2 = listOf(
            "Body three description.",
            "Step 4", "Body four description.",
            "Step 5", "Body five description.",
            "Step 6", "Body six description.",
            "Step 7", "Body seven description.",
            "헬륨 모델 사용됨"
        )
        val adapter = FakeGeminiCotScreenAdapter(
            scrollForwardWorks = false, // ACTION_SCROLL_FORWARD 실패 → 스와이프 폴백만 1회씩 동작해야 함
            snapshots = listOf(
                ThinkingSheetSnapshot(texts = page1, containerTop = 900), // 반펼침
                ThinkingSheetSnapshot(texts = page1, containerTop = 175), // 전체 펼침 (텍스트 동일)
                ThinkingSheetSnapshot(texts = page2, containerTop = 175)  // 스크롤 후 끝 푸터 노출
            )
        )

        val result = automationFor(adapter).execute()

        assertTrue(result is GeminiCotCopyResult.Success)
        val success = result as GeminiCotCopyResult.Success
        assertEquals(7, success.stepCount)
        assertEquals(2, adapter.swipeUpCount) // 반펼침->전체펼침 1회 + 본문 스크롤 1회 (중복 스와이프 없음)
        assertEquals(1, adapter.dismissSheetCount)
        assertTrue(!success.formattedText.contains("헬륨 모델 사용됨"))
    }

    @Test
    fun execute_unfocusedDexActionClickFails_fallsBackToCoordinateTapAndSucceeds() = runBlocking {
        val adapter = FakeGeminiCotScreenAdapter(
            requireCoordinateFallbackForOptions = true,
            requireCoordinateFallbackForMenuItem = true,
            snapshots = listOf(
                ThinkingSheetSnapshot(
                    texts = listOf("Only Step", "Only body text.", "헬륨 모델 사용됨"),
                    containerTop = 900
                )
            )
        )

        val result = automationFor(adapter).execute()

        assertTrue(result is GeminiCotCopyResult.Success)
        assertEquals(1, adapter.optionsActionClickCount)
        assertEquals(1, adapter.optionsTapFallbackCount)
        assertEquals(1, adapter.menuActionClickCount)
        assertEquals(1, adapter.menuTapFallbackCount)
        assertEquals(1, adapter.dismissSheetCount)
    }

    @Test
    fun execute_tallImageHidesOptionsButton_autoScrollsChatAndExtracts() = runBlocking {
        lateinit var adapter: FakeGeminiCotScreenAdapter
        adapter = FakeGeminiCotScreenAdapter(
            optionsVisible = false,
            onChatScroll = { adapter.optionsVisible = true },
            snapshots = listOf(
                ThinkingSheetSnapshot(
                    texts = listOf("Image Step", "Rendered vertically.", "Nano Banana 3 모델 사용됨"),
                    containerTop = 900
                )
            )
        )

        val result = automationFor(adapter).execute()

        assertTrue(result is GeminiCotCopyResult.Success)
        assertEquals(1, adapter.chatScrollCount)
        assertEquals(1, adapter.dismissSheetCount)
    }

    @Test
    fun execute_alreadyOpenMidScrolledSheet_rewindsToTopAndDoesNotDismiss() = runBlocking {
        val adapter = FakeGeminiCotScreenAdapter(
            sheetOpen = true,
            startIndex = 2,
            snapshots = listOf(
                ThinkingSheetSnapshot(
                    texts = listOf("Step 1", "Body one text.", "Step 2", "Body two text."),
                    containerTop = 175
                ),
                ThinkingSheetSnapshot(
                    texts = listOf("Step 2", "Body two text.", "Step 3", "Body three text."),
                    containerTop = 175
                ),
                ThinkingSheetSnapshot(
                    texts = listOf("Step 3", "Body three text.", "Step 4", "Body four text.", "헬륨 모델 사용됨"),
                    containerTop = 175
                )
            )
        )

        val result = automationFor(adapter).execute()

        assertTrue(result is GeminiCotCopyResult.Success)
        val success = result as GeminiCotCopyResult.Success
        assertEquals(4, success.stepCount)
        assertEquals(2, adapter.rewindCount)
        assertEquals(0, adapter.dismissSheetCount)
    }

    @Test
    fun execute_popupHasNoThinkingMenuItem_dismissesPopupAndReturnsCotNotFound() = runBlocking {
        val adapter = FakeGeminiCotScreenAdapter(
            popupHasThinkingItem = false
        )

        val result = automationFor(adapter).execute()

        assertEquals(GeminiCotCopyResult.CotNotFound, result)
        assertEquals(1, adapter.popupDismissCount)
        assertEquals(0, adapter.dismissSheetCount)
    }
}
