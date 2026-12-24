// 역할: 프롬프트 에디터 코디네이터의 입력 동기화, 문구 찾기(검색), 커서 보존 및 네비게이션 동작을 검증하는 단위 테스트입니다.
package com.example.gemgemgen.automation.ui

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.text.TextRange
import com.example.gemgemgen.core.AppDispatchers
import com.example.gemgemgen.core.ClipboardGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptEditorCoordinatorTest {

    private class TestClipboardGateway(var text: String = "") : ClipboardGateway {
        override fun readText(): String = text
        override fun writeText(text: String) {
            this.text = text
        }
    }

    private fun createCoordinator(
        initialPrompt: String = "",
        clipboardText: String = "",
        onPromptTextChanged: ((String) -> Unit)? = null,
        onEmptyClipboardImport: (() -> Unit)? = null,
        onPromptCopied: (() -> Unit)? = null
    ): PromptEditorCoordinator {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        return PromptEditorCoordinator(
            clipboardGateway = TestClipboardGateway(clipboardText),
            scope = scope,
            dispatchers = AppDispatchers(
                io = Dispatchers.Unconfined,
                main = Dispatchers.Unconfined
            ),
            initialPrompt = initialPrompt,
            onPromptTextChanged = onPromptTextChanged,
            onEmptyClipboardImport = onEmptyClipboardImport,
            onPromptCopied = onPromptCopied
        )
    }

    @Test
    fun toggleSearch_activatesSearchMode_and_cancelsParagraphSelection() {
        val coordinator = createCoordinator("First line\nSecond line")
        coordinator.toggleParagraphSelectionMode()
        assertTrue(coordinator.editorUiState.value.isParagraphSelectionMode)

        coordinator.toggleSearch(true)
        val state = coordinator.editorUiState.value
        assertTrue(state.isSearchActive)
        assertFalse(state.isParagraphSelectionMode)
    }

    @Test
    fun setSearchQuery_findsMatches_ignoringCase() {
        val coordinator = createCoordinator("Apple banana APPLE orange apple")
        coordinator.toggleSearch(true)
        coordinator.setSearchQuery("apple")

        val state = coordinator.editorUiState.value
        assertEquals("apple", state.searchQuery)
        assertEquals(3, state.searchMatches.size)
        assertEquals(0, state.activeSearchMatchIndex)

        // 첫 번째 매치: 0..5
        assertEquals(0, state.searchMatches[0].start)
        assertEquals(5, state.searchMatches[0].endExclusive)
        // 두 번째 매치: 13..18 (APPLE)
        assertEquals(13, state.searchMatches[1].start)
        assertEquals(18, state.searchMatches[1].endExclusive)
        // 세 번째 매치: 26..31 (apple)
        assertEquals(26, state.searchMatches[2].start)
        assertEquals(31, state.searchMatches[2].endExclusive)
    }

    @Test
    fun setSearchQuery_preservesMainEditorSelectionUntilExplicitNavigation() {
        val initialText = "Apple banana APPLE orange apple"
        val coordinator = createCoordinator(initialText)
        assertEquals(TextRange(initialText.length), coordinator.textFieldState.selection)

        coordinator.toggleSearch(true)
        coordinator.setSearchQuery("apple")

        // 검색창 타이핑 중에는 본문 커서를 강제로 옮기지 않아 포커스/스크롤 간섭을 막는다.
        assertEquals(TextRange(initialText.length), coordinator.textFieldState.selection)

        // 이전/다음 이동 시에는 해당 매치 위치로 본문 커서를 이동한다.
        coordinator.navigateSearchNext()
        assertEquals(TextRange(13), coordinator.textFieldState.selection)
    }

    @Test
    fun navigateSearchNext_and_previous_cyclesIndex() {
        val coordinator = createCoordinator("test 1, test 2, test 3")
        coordinator.toggleSearch(true)
        coordinator.setSearchQuery("test")

        val initialMatches = coordinator.editorUiState.value.searchMatches
        assertEquals(3, initialMatches.size)
        assertEquals(0, coordinator.editorUiState.value.activeSearchMatchIndex)

        coordinator.navigateSearchNext()
        assertEquals(1, coordinator.editorUiState.value.activeSearchMatchIndex)

        coordinator.navigateSearchNext()
        assertEquals(2, coordinator.editorUiState.value.activeSearchMatchIndex)

        // 순환: 2 다음은 0
        coordinator.navigateSearchNext()
        assertEquals(0, coordinator.editorUiState.value.activeSearchMatchIndex)

        // 이전: 0 이전은 2
        coordinator.navigateSearchPrevious()
        assertEquals(2, coordinator.editorUiState.value.activeSearchMatchIndex)
    }

    @Test
    fun onPromptTemplateChange_recalculatesSearchMatches_whenSearchActive() {
        val coordinator = createCoordinator("cat and dog")
        coordinator.toggleSearch(true)
        coordinator.setSearchQuery("cat")

        assertEquals(1, coordinator.editorUiState.value.searchMatches.size)

        // 본문에 cat 추가 입력
        coordinator.onPromptTemplateChange("cat and dog and another cat")
        assertEquals(2, coordinator.editorUiState.value.searchMatches.size)
    }

    @Test
    fun closeSearch_resetsSearchState() {
        val coordinator = createCoordinator("hello world")
        coordinator.toggleSearch(true)
        coordinator.setSearchQuery("world")

        assertEquals(1, coordinator.editorUiState.value.searchMatches.size)

        coordinator.closeSearch()
        val state = coordinator.editorUiState.value
        assertFalse(state.isSearchActive)
        assertEquals("", state.searchQuery)
        assertTrue(state.searchMatches.isEmpty())
        assertEquals(-1, state.activeSearchMatchIndex)
    }

    @Test
    fun currentPromptText_updatesImmediatelyOnTyping_evenWhenBlanknessUnchanged() {
        var latestSyncedPrompt = ""
        val coordinator = createCoordinator("initial prompt", onPromptTextChanged = { latestSyncedPrompt = it })
        assertEquals("initial prompt", latestSyncedPrompt)

        // 에디터에서 타이핑 발생 (updateTextFieldState = false)
        coordinator.onPromptTemplateFromEditor("initial prompt updated")

        // 1) PromptWorkspace 동기화용 실시간 콜백은 즉시 최신 타이핑 텍스트를 전달해야 함
        assertEquals("initial prompt updated", latestSyncedPrompt)

        // 2) 반면 Compose 화면 전체 리컴포지션 방지 최적화로 인해 editorUiState.promptTemplate는 갱신되지 않고 유지됨
        assertEquals("initial prompt", coordinator.editorUiState.value.promptTemplate)
    }

    @Test
    fun cancelParagraphSelection_syncsLatestTextFieldStateToPromptWorkspace() {
        var latestSyncedPrompt = ""
        val coordinator = createCoordinator("initial prompt", onPromptTextChanged = { latestSyncedPrompt = it })
        assertEquals("initial prompt", latestSyncedPrompt)

        // UI에서 debounce 전 textFieldState만 직접 변경된 상태
        coordinator.textFieldState.setTextAndPlaceCursorAtEnd("freshly typed prompt")

        // 탭 전환 등으로 문단 선택 모드 취소 시, 최신 텍스트 필드 내용이 즉시 동기화되어 이전 텍스트로 덮어쓰지 않아야 함
        coordinator.cancelParagraphSelection()

        assertEquals("freshly typed prompt", latestSyncedPrompt)
        assertEquals("freshly typed prompt", coordinator.currentPromptTemplateText())
    }

    @Test
    fun onPromptTemplateFromEditor_updatesUiStateWhenExperimentTagChanges() {
        val coordinator = createCoordinator("normal prompt")
        assertEquals("normal prompt", coordinator.editorUiState.value.promptTemplate)

        // {{실험}} 태그가 새로 입력되면 UI 상태도 즉시 갱신되어 실험 UI가 활성화되어야 함
        coordinator.onPromptTemplateFromEditor("normal prompt {{실험}}")
        assertEquals("normal prompt {{실험}}", coordinator.editorUiState.value.promptTemplate)

        // {{실험}} 태그가 제거되면 UI 상태도 즉시 갱신되어야 함
        coordinator.onPromptTemplateFromEditor("normal prompt only")
        assertEquals("normal prompt only", coordinator.editorUiState.value.promptTemplate)
    }

    @Test
    fun setSearchQuery_findsNonOverlappingMatchesOnly() {
        val coordinator = createCoordinator("aaaaa")
        coordinator.toggleSearch(true)
        coordinator.setSearchQuery("aa")

        val matches = coordinator.editorUiState.value.searchMatches
        assertEquals(2, matches.size)
        assertEquals(0, matches[0].start)
        assertEquals(2, matches[0].endExclusive)
        assertEquals(2, matches[1].start)
        assertEquals(4, matches[1].endExclusive)
    }

    @Test
    fun importPromptFromClipboard_whenBlank_keepsExistingTextAndNotifies() {
        var emptyNotified = false
        val coordinator = createCoordinator(
            initialPrompt = "keep me",
            clipboardText = "   ",
            onEmptyClipboardImport = { emptyNotified = true }
        )

        coordinator.importPromptFromClipboard()

        assertTrue(emptyNotified)
        assertEquals("keep me", coordinator.currentPromptTemplateText())
        assertEquals("keep me", coordinator.textFieldState.text.toString())
        assertEquals(0, coordinator.editorUiState.value.scrollToBottomTrigger)
    }

    @Test
    fun importPromptFromClipboard_inWholeMode_requestsScrollToBottomEvenWhenSameText() {
        val coordinator = createCoordinator(
            initialPrompt = "same prompt",
            clipboardText = "same prompt"
        )
        assertEquals(0, coordinator.editorUiState.value.scrollToBottomTrigger)

        coordinator.importPromptFromClipboard()
        assertEquals(1, coordinator.editorUiState.value.scrollToBottomTrigger)

        coordinator.importPromptFromClipboard()
        assertEquals(2, coordinator.editorUiState.value.scrollToBottomTrigger)
    }

    @Test
    fun copyPromptToClipboard_notifiesWhenCopiedAndSkipsWhenBlank() {
        var copiedCount = 0
        val coordinator = createCoordinator(
            initialPrompt = "copy target",
            onPromptCopied = { copiedCount += 1 }
        )

        coordinator.copyPromptToClipboard()
        assertEquals(1, copiedCount)

        coordinator.onPromptTemplateChange("   ")
        coordinator.copyPromptToClipboard()
        assertEquals(1, copiedCount)
    }

    @Test
    fun replaceAndDeleteSelectedParagraph_updateOnlyTargetRangeAndExitMode() {
        val coordinator = createCoordinator("첫째\n둘째\n셋째")
        coordinator.toggleParagraphSelectionMode()
        coordinator.selectPromptParagraphAt(4)

        coordinator.replaceSelectedPromptParagraph("새둘째")
        assertEquals("첫째\n새둘째\n셋째", coordinator.textFieldState.text.toString())
        assertEquals(TextRange(6), coordinator.textFieldState.selection)
        assertFalse(coordinator.editorUiState.value.isParagraphSelectionMode)

        coordinator.toggleParagraphSelectionMode()
        coordinator.selectPromptParagraphAt(4)
        coordinator.deleteSelectedPromptParagraph()
        assertEquals("첫째\n\n셋째", coordinator.textFieldState.text.toString())
        assertEquals(TextRange(3), coordinator.textFieldState.selection)
        assertFalse(coordinator.editorUiState.value.isParagraphSelectionMode)
    }

    @Test
    fun importPromptFromClipboard_inParagraphMode_replacesSelectedParagraphOnly() {
        val coordinator = createCoordinator(
            initialPrompt = "첫째\n둘째\n셋째",
            clipboardText = "붙여넣기"
        )
        coordinator.toggleParagraphSelectionMode()
        coordinator.selectPromptParagraphAt(4)

        coordinator.importPromptFromClipboard()

        assertEquals("첫째\n붙여넣기\n셋째", coordinator.textFieldState.text.toString())
        assertEquals(TextRange(7), coordinator.textFieldState.selection)
        assertFalse(coordinator.editorUiState.value.isParagraphSelectionMode)
        assertEquals(0, coordinator.editorUiState.value.scrollToBottomTrigger)
    }
}
