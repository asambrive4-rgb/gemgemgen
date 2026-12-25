// 역할: 프롬프트 입력창의 텍스트 편집, 세그먼트 치환, 문구 찾기(검색), 실시간 텍스트 동기화 및 실행 기록 네비게이션을 조율합니다.
package com.example.gemgemgen.automation.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.TextRange
import com.example.gemgemgen.automation.domain.PromptEditorSession
import com.example.gemgemgen.automation.domain.PromptExperimentPolicy
import com.example.gemgemgen.automation.domain.PromptHistoryNavigator
import com.example.gemgemgen.automation.domain.PromptParagraphActionResult
import com.example.gemgemgen.automation.domain.PromptParagraphRange
import com.example.gemgemgen.automation.domain.PromptSegmentEditPolicy
import com.example.gemgemgen.automation.domain.PromptTextMutation
import com.example.gemgemgen.automation.domain.PromptTypingChange
import com.example.gemgemgen.automation.domain.WildcardTokenAutocomplete
import com.example.gemgemgen.core.AppDispatchers
import com.example.gemgemgen.core.ClipboardGateway
import com.example.gemgemgen.ui.TextHighlightRange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PromptEditorUiState(
    val promptTemplate: String = "",
    val isParagraphSelectionMode: Boolean = false,
    val selectedParagraphRange: PromptParagraphRange? = null,
    val paragraphSelectionMessage: String = "",
    val isSearchActive: Boolean = false,
    val searchQuery: String = "",
    val isReplaceExpanded: Boolean = false,
    val replaceQuery: String = "",
    val searchMatches: List<TextHighlightRange> = emptyList(),
    val activeSearchMatchIndex: Int = -1,
    val canNavigateHistoryBack: Boolean = false,
    val canNavigateHistoryForward: Boolean = false,
    val isHistoryIndicatorVisible: Boolean = false,
    val historyDotCount: Int = 0,
    val activeHistoryDotIndex: Int = 0,
    val scrollToBottomTrigger: Int = 0
)

/**
 * 프롬프트 텍스트 편집기(TextFieldState)의 입력 동기화, 커서 위치 동기화,
 * 문단 단위 편집 세션, 문구 찾기(검색), 실행 기록(History) 앞/뒤 네비게이션, 클립보드 입출력 및 와일드카드 치환을 전담하는 코디네이터.
 */
class PromptEditorCoordinator(
    private val clipboardGateway: ClipboardGateway,
    private val scope: CoroutineScope,
    private val dispatchers: AppDispatchers = AppDispatchers(),
    initialPrompt: String = "",
    private val onPromptTextChanged: ((String) -> Unit)? = null,
    private val onEmptyClipboardImport: (() -> Unit)? = null,
    private val onPromptCopied: (() -> Unit)? = null,
    private val onPromptImported: ((isParagraphReplaced: Boolean) -> Unit)? = null,
    private val onSearchReplaced: ((replacedCount: Int) -> Unit)? = null
) : PromptEditorUiActions {
    val textFieldState = TextFieldState()
    private val promptHistoryNavigator = PromptHistoryNavigator(initialDraft = initialPrompt)
    private var ignoredPromptChangeText: String? = null
    private var promptEditorSession = PromptEditorSession(text = initialPrompt)

    private val _editorUiState = MutableStateFlow(
        PromptEditorUiState(promptTemplate = initialPrompt)
    )
    val editorUiState: StateFlow<PromptEditorUiState> = _editorUiState.asStateFlow()

    private val _activeSuggestions = MutableStateFlow<List<WildcardTokenAutocomplete.Candidate>>(emptyList())
    override val activeSuggestions: StateFlow<List<WildcardTokenAutocomplete.Candidate>> = _activeSuggestions.asStateFlow()

    init {
        if (initialPrompt.isNotEmpty()) {
            applyPromptTemplateText(initialPrompt)
        }
        onPromptTextChanged?.invoke(initialPrompt)
        scope.launch {
            try {
                snapshotFlow { textFieldState.text.toString() to textFieldState.selection }
                    .distinctUntilChanged()
                    .collect { (currentText, selection) ->
                        // UI에서 직접 타이핑·커서 이동 시 디바운스(75ms) 대기 없이 즉시 추천 칩을 갱신하여 덜컹거림을 방지한다.
                        if (currentText.isNotEmpty() || promptEditorSession.text.isEmpty()) {
                            _activeSuggestions.value = resolveActiveSuggestions(
                                text = currentText,
                                cursor = selection.max,
                                selectionMin = selection.min,
                                selectionMax = selection.max,
                                candidates = currentAutocompleteCandidates,
                                isParagraphSelectionMode = _editorUiState.value.isParagraphSelectionMode
                            )
                        }
                    }
            } catch (_: Throwable) {
                // JUnit 테스트 등 snapshot 시스템 미구동 환경 예외 방어
            }
        }
    }

    override fun onPromptTemplateFromEditor(value: String) =
        onPromptTemplateChange(value, updateTextFieldState = false)

    override fun onPromptTemplateChange(value: String) {
        onPromptTemplateChange(value, updateTextFieldState = true)
    }

    fun onPromptTemplateChange(value: String, updateTextFieldState: Boolean) {
        if (updateTextFieldState && !textFieldState.text.contentEquals(value)) {
            textFieldState.setTextAndPlaceCursorAtEnd(value)
        }
        when (
            val change = PromptEditorSession.classifyTypingChange(
                previousText = promptEditorSession.text,
                newText = value,
                programmaticEchoText = ignoredPromptChangeText
            )
        ) {
            PromptTypingChange.IgnoredEcho -> {
                ignoredPromptChangeText = null
                setPromptTextOnly(value)
                publishPromptTemplateToUiState(value, force = true)
            }
            PromptTypingChange.Unchanged -> Unit
            is PromptTypingChange.UserEdit -> {
                setPromptTextOnly(change.newText)
                promptHistoryNavigator.onUserTyping(change.newText)
                publishPromptTemplateToUiState(change.newText, force = updateTextFieldState)
                updateNavigationAvailability()
            }
        }
    }

    private fun publishPromptTemplateToUiState(value: String, force: Boolean) {
        val selection = textFieldState.selection
        val nextCandidates = resolveActiveSuggestions(
            text = value,
            cursor = selection.max,
            selectionMin = selection.min,
            selectionMax = selection.max,
            candidates = currentAutocompleteCandidates,
            isParagraphSelectionMode = _editorUiState.value.isParagraphSelectionMode
        )
        _activeSuggestions.value = nextCandidates
        _editorUiState.update { state ->
            val experimentTagChanged = PromptExperimentPolicy.hasExperimentTag(state.promptTemplate) !=
                PromptExperimentPolicy.hasExperimentTag(value)
            if (state.promptTemplate == value) {
                state
            } else if (!force && state.promptTemplate.isBlank() == value.isBlank() && !experimentTagChanged) {
                state
            } else {
                state.copy(promptTemplate = value)
            }
        }
        if (_editorUiState.value.isSearchActive && _editorUiState.value.searchQuery.isNotEmpty()) {
            recalculateSearchMatches(
                query = _editorUiState.value.searchQuery,
                text = value,
                moveCursor = false
            )
        }
    }

    override fun toggleSearch(active: Boolean?) {
        val nextActive = active ?: !_editorUiState.value.isSearchActive
        if (nextActive) {
            if (_editorUiState.value.isParagraphSelectionMode) {
                publishEditorSession(promptEditorSession.cancelSelection())
            }
            val currentSelection = textFieldState.selection
            val initialQuery = if (currentSelection.collapsed) {
                _editorUiState.value.searchQuery
            } else {
                val text = textFieldState.text.toString()
                val start = currentSelection.min.coerceIn(0, text.length)
                val end = currentSelection.max.coerceIn(start, text.length)
                text.substring(start, end)
            }
            _editorUiState.update { it.copy(isSearchActive = true, searchQuery = initialQuery) }
            if (initialQuery.isNotEmpty()) {
                recalculateSearchMatches(
                    query = initialQuery,
                    text = textFieldState.text.toString(),
                    moveCursor = false
                )
            }
        } else {
            closeSearch()
        }
    }

    override fun closeSearch() {
        _editorUiState.update {
            it.copy(
                isSearchActive = false,
                searchQuery = "",
                isReplaceExpanded = false,
                replaceQuery = "",
                searchMatches = emptyList(),
                activeSearchMatchIndex = -1
            )
        }
    }

    override fun setSearchQuery(query: String) {
        val text = textFieldState.text.toString()
        _editorUiState.update { it.copy(searchQuery = query) }
        // 검색어 타이핑 중에는 본문 TextFieldState 커서를 강제 이동하지 않아 포커스·스크롤 간섭을 방지한다.
        recalculateSearchMatches(
            query = query,
            text = text,
            resetToFirst = true,
            moveCursor = false
        )
    }

    override fun toggleReplaceExpanded(expanded: Boolean?) {
        val nextExpanded = expanded ?: !_editorUiState.value.isReplaceExpanded
        _editorUiState.update { it.copy(isReplaceExpanded = nextExpanded) }
    }

    override fun setReplaceQuery(query: String) {
        _editorUiState.update { it.copy(replaceQuery = query) }
    }

    override fun replaceCurrentSearchMatch() {
        syncPromptTemplateFromTextField()
        val state = _editorUiState.value
        val query = state.searchQuery
        if (query.isEmpty()) return

        val currentText = textFieldState.text.toString()
        var matches = state.searchMatches
        var activeIndex = state.activeSearchMatchIndex
        val isCurrentMatchValid = activeIndex in matches.indices &&
            matches[activeIndex].start >= 0 &&
            matches[activeIndex].endExclusive <= currentText.length &&
            currentText.substring(matches[activeIndex].start, matches[activeIndex].endExclusive)
                .equals(query, ignoreCase = true)

        if (!isCurrentMatchValid) {
            recalculateSearchMatches(query = query, text = currentText, resetToFirst = true, moveCursor = false)
            val refreshed = _editorUiState.value
            matches = refreshed.searchMatches
            activeIndex = refreshed.activeSearchMatchIndex
            if (activeIndex !in matches.indices) return
        }

        val target = matches[activeIndex]
        val replacement = state.replaceQuery
        val originalSegment = currentText.substring(target.start, target.endExclusive)
        if (originalSegment == replacement) {
            if (matches.size > 1) { navigateSearchNext() }
            return
        }

        val newText = currentText.substring(0, target.start) + replacement + currentText.substring(target.endExclusive)
        val afterReplacementOffset = (target.start + replacement.length).coerceIn(0, newText.length)

        commitProgrammaticEdit(
            session = promptEditorSession.afterWholeReplace(newText),
            selection = TextRange(afterReplacementOffset),
            replaceStart = target.start,
            replaceEnd = target.endExclusive,
            replacementText = replacement
        )
        recalculateSearchMatches(
            query = query,
            text = newText,
            moveCursor = true,
            preferredMinStartOffset = afterReplacementOffset
        )
    }

    override fun replaceAllSearchMatches() {
        syncPromptTemplateFromTextField()
        val state = _editorUiState.value
        val query = state.searchQuery
        if (query.isEmpty()) return

        val currentText = textFieldState.text.toString()
        val matches = findSearchMatches(query = query, text = currentText)
        if (matches.isEmpty()) {
            recalculateSearchMatches(query = query, text = currentText, resetToFirst = true, moveCursor = false)
            return
        }

        val replacement = state.replaceQuery
        val builder = StringBuilder(currentText.length)
        var lastEnd = 0
        var changedCount = 0
        for (match in matches) {
            builder.append(currentText, lastEnd, match.start)
            builder.append(replacement)
            if (currentText.substring(match.start, match.endExclusive) != replacement) {
                changedCount += 1
            }
            lastEnd = match.endExclusive
        }
        builder.append(currentText, lastEnd, currentText.length)
        val newText = builder.toString()

        if (changedCount == 0 || newText == currentText) return

        val lastMatch = matches.last()
        val cursorAfter = (newText.length - (currentText.length - lastMatch.endExclusive))
            .coerceIn(0, newText.length)

        commitProgrammaticEdit(
            session = promptEditorSession.afterWholeReplace(newText),
            selection = TextRange(cursorAfter)
        )
        recalculateSearchMatches(
            query = query,
            text = newText,
            resetToFirst = true,
            moveCursor = false
        )
        onSearchReplaced?.invoke(changedCount)
    }

    override fun navigateSearchNext() {
        val state = _editorUiState.value
        if (state.searchMatches.isEmpty()) return
        val nextIndex = (state.activeSearchMatchIndex + 1) % state.searchMatches.size
        _editorUiState.update { it.copy(activeSearchMatchIndex = nextIndex) }
        selectSearchMatch(state.searchMatches[nextIndex])
    }

    override fun navigateSearchPrevious() {
        val state = _editorUiState.value
        if (state.searchMatches.isEmpty()) return
        val prevIndex = (state.activeSearchMatchIndex - 1 + state.searchMatches.size) % state.searchMatches.size
        _editorUiState.update { it.copy(activeSearchMatchIndex = prevIndex) }
        selectSearchMatch(state.searchMatches[prevIndex])
    }

    private fun findSearchMatches(query: String, text: String): List<TextHighlightRange> {
        if (query.isEmpty() || text.isEmpty()) return emptyList()
        val matches = mutableListOf<TextHighlightRange>()
        var startIndex = 0
        while (startIndex < text.length) {
            val foundIndex = text.indexOf(query, startIndex, ignoreCase = true)
            if (foundIndex == -1) break
            matches.add(
                TextHighlightRange(
                    start = foundIndex,
                    endExclusive = foundIndex + query.length
                )
            )
            startIndex = foundIndex + query.length
        }
        return matches
    }

    private fun recalculateSearchMatches(
        query: String,
        text: String,
        resetToFirst: Boolean = false,
        moveCursor: Boolean = true,
        preferredMinStartOffset: Int? = null
    ) {
        val matches = findSearchMatches(query = query, text = text)
        if (matches.isEmpty()) {
            _editorUiState.update {
                it.copy(searchMatches = emptyList(), activeSearchMatchIndex = -1)
            }
            return
        }

        val currentIndex = when {
            preferredMinStartOffset != null -> {
                matches.indexOfFirst { it.start >= preferredMinStartOffset }.let { idx ->
                    if (idx >= 0) idx else 0
                }
            }
            resetToFirst -> 0
            else -> {
                val previousIndex = _editorUiState.value.activeSearchMatchIndex
                if (previousIndex in matches.indices) previousIndex else 0
            }
        }

        _editorUiState.update {
            it.copy(
                searchMatches = matches,
                activeSearchMatchIndex = currentIndex
            )
        }

        if (moveCursor && currentIndex in matches.indices) {
            selectSearchMatch(matches[currentIndex])
        }
    }

    private fun selectSearchMatch(match: TextHighlightRange) {
        try {
            textFieldState.edit {
                // 블록 선택 대신 커서만 이동하여 안드로이드 시스템의 강제 하단 스크롤(BringIntoView)과
                // '복사/공유' 툴바 팝업이 화면을 가리는 현상을 방지합니다.
                selection = TextRange(match.start)
            }
        } catch (_: Throwable) {
            // JUnit 테스트 등 snapshot 시스템 미구동 환경 예외 방어
        }
    }

    fun syncHistoryItems(items: List<String>) {
        syncPromptTemplateFromTextField()
        promptHistoryNavigator.updateHistory(items, promptEditorSession.text)
        updateNavigationAvailability()
    }

    fun onAutomationStarted(prompt: String) {
        syncPromptTemplateFromTextField()
        promptHistoryNavigator.onAutomationStarted(prompt)
        updateNavigationAvailability()
    }

    override fun navigatePromptHistoryBack() {
        syncPromptTemplateFromTextField()
        val target = promptHistoryNavigator.navigateBack(promptEditorSession.text) ?: return
        applyPromptTemplateText(target)
        publishEditorSession(promptEditorSession.afterWholeReplace(target))
    }

    override fun navigatePromptHistoryForward() {
        syncPromptTemplateFromTextField()
        val target = promptHistoryNavigator.navigateForward() ?: return
        applyPromptTemplateText(target)
        publishEditorSession(promptEditorSession.afterWholeReplace(target))
    }

    override fun toggleParagraphSelectionMode() {
        if (_editorUiState.value.isSearchActive) {
            closeSearch()
        }
        syncEditorTextFromCurrent()
        publishEditorSession(promptEditorSession.toggleSelectionMode())
    }

    override fun selectPromptParagraphAt(offset: Int) {
        syncEditorTextFromCurrent()
        publishEditorSession(promptEditorSession.selectAt(offset))
    }

    override fun deleteSelectedPromptParagraph() {
        syncEditorTextFromCurrent()
        val targetRange = promptEditorSession.selectedParagraphRange
        when (val result = promptEditorSession.prepareDeleteSelected()) {
            PromptParagraphActionResult.NoOp -> Unit
            is PromptParagraphActionResult.SessionOnly -> publishEditorSession(result.session)
            is PromptParagraphActionResult.Mutated -> applyTextMutation(
                mutation = result.mutation,
                targetRange = targetRange,
                replacementText = ""
            )
        }
    }

    override fun cancelParagraphSelection() {
        syncEditorTextFromCurrent()
        publishEditorSession(promptEditorSession.cancelSelection())
    }

    override fun importPromptFromClipboard() {
        syncPromptTemplateFromTextField()
        val wasParagraphMode = _editorUiState.value.isParagraphSelectionMode
        val targetRange = promptEditorSession.selectedParagraphRange
        val textAtClick = promptEditorSession.text
        scope.launch {
            val text = withContext(dispatchers.io) {
                clipboardGateway.readText()
            }
            if (text.isBlank()) {
                onEmptyClipboardImport?.invoke()
                return@launch
            }
            syncEditorTextFromCurrent()
            if (
                _editorUiState.value.isParagraphSelectionMode != wasParagraphMode ||
                promptEditorSession.selectedParagraphRange != targetRange ||
                promptEditorSession.text != textAtClick
            ) {
                return@launch
            }
            if (!wasParagraphMode) {
                replaceWholePromptTemplate(text)
                _editorUiState.update { it.copy(scrollToBottomTrigger = it.scrollToBottomTrigger + 1) }
                onPromptImported?.invoke(false)
                return@launch
            }
            if (applySelectedPromptParagraphReplacement(text)) {
                onPromptImported?.invoke(true)
            }
        }
    }

    fun currentPromptTemplateText(): String {
        syncPromptTemplateFromTextField()
        return promptEditorSession.text
    }

    fun replacePromptTemplateSegment(
        expectedSegment: String,
        replacement: String,
        preferredStartIndex: Int
    ): Int? {
        syncPromptTemplateFromTextField()
        val edit = PromptSegmentEditPolicy.replace(
            currentText = promptEditorSession.text,
            expectedSegment = expectedSegment,
            replacement = replacement,
            preferredStartIndex = preferredStartIndex
        ) ?: return null

        commitProgrammaticEdit(
            session = promptEditorSession.afterWholeReplace(edit.updatedText),
            selection = TextRange(edit.replacementEndIndex),
            replaceStart = edit.startIndex,
            replaceEnd = edit.previousEndIndex,
            replacementText = replacement
        )
        return edit.startIndex
    }

    override fun copyPromptToClipboard() {
        syncPromptTemplateFromTextField()
        val text = promptEditorSession.text
        if (text.isBlank()) return

        scope.launch {
            withContext(dispatchers.io) {
                clipboardGateway.writeText(text)
            }
            onPromptCopied?.invoke()
        }
    }

    fun insertTopInstruction(topInstruction: String) =
        insertInstruction(topInstruction, isTop = true)

    fun insertBottomInstruction(bottomInstruction: String) =
        insertInstruction(bottomInstruction, isTop = false)

    fun insertTextAtCursor(token: String) {
        if (token.isBlank()) return
        syncPromptTemplateFromTextField()
        val currentText = textFieldState.text.toString()
        val selection = textFieldState.selection
        val start = selection.min.coerceIn(0, currentText.length)
        val end = selection.max.coerceIn(start, currentText.length)
        val newText = currentText.substring(0, start) + token + currentText.substring(end)
        val cursorAfter = (start + token.length).coerceIn(0, newText.length)
        commitProgrammaticEdit(
            session = promptEditorSession.afterWholeReplace(newText),
            selection = TextRange(cursorAfter),
            replaceStart = start,
            replaceEnd = end,
            replacementText = token
        )
    }

    private fun insertInstruction(instruction: String, isTop: Boolean) {
        if (instruction.isBlank()) return
        syncPromptTemplateFromTextField()
        val currentText = promptEditorSession.text
        val newText = when {
            currentText.isEmpty() -> instruction
            isTop -> "$instruction\n\n$currentText"
            else -> "$currentText\n\n$instruction"
        }
        if (currentText == newText) return

        val cursorAfter = when {
            !isTop -> newText.length
            currentText.isEmpty() -> instruction.length
            else -> instruction.length + 2
        }
        commitProgrammaticEdit(
            session = promptEditorSession.afterWholeReplace(newText),
            selection = TextRange(cursorAfter.coerceIn(0, newText.length))
        )
    }

    override fun applySuggestion(candidate: WildcardTokenAutocomplete.Candidate) {
        applySuggestion(candidate, currentAutocompleteCandidates)
    }

    fun applySuggestion(
        candidate: WildcardTokenAutocomplete.Candidate,
        candidates: List<WildcardTokenAutocomplete.Candidate>
    ) {
        val state = _editorUiState.value
        val selection = textFieldState.selection
        val currentText = textFieldState.text.toString()

        val result = WildcardTokenAutocomplete.applyToken(
            text = currentText,
            selectionStart = selection.min,
            selectionEnd = selection.max,
            candidate = candidate,
            candidates = candidates,
            isParagraphSelectionMode = state.isParagraphSelectionMode
        ) ?: return

        val cursorAfter = result.cursorAfter.coerceIn(0, result.newText.length)
        commitProgrammaticEdit(
            session = promptEditorSession.withText(result.newText),
            selection = TextRange(cursorAfter),
            candidates = candidates
        )
    }

    override fun replaceSelectedPromptParagraph(replacement: String) {
        applySelectedPromptParagraphReplacement(replacement)
    }

    private fun applySelectedPromptParagraphReplacement(replacement: String): Boolean {
        syncEditorTextFromCurrent()
        val targetRange = promptEditorSession.selectedParagraphRange
        return when (val result = promptEditorSession.prepareReplaceSelected(replacement)) {
            PromptParagraphActionResult.NoOp -> false
            is PromptParagraphActionResult.SessionOnly -> {
                publishEditorSession(result.session)
                false
            }
            is PromptParagraphActionResult.Mutated -> {
                applyTextMutation(
                    mutation = result.mutation,
                    targetRange = targetRange,
                    replacementText = replacement
                )
                true
            }
        }
    }

    fun restorePrompt(prompt: String) {
        applyPromptTemplateText(prompt)
        promptHistoryNavigator.onUserTyping(prompt)
        publishEditorSession(promptEditorSession.afterWholeReplace(prompt))
    }

    fun replaceWholePromptTemplate(replacement: String) {
        syncEditorTextFromCurrent()
        if (promptEditorSession.text == replacement) return
        restorePrompt(replacement)
    }

    private fun applyTextMutation(
        mutation: PromptTextMutation,
        targetRange: PromptParagraphRange? = null,
        replacementText: String? = null
    ) {
        val newText = mutation.session.text
        val start = mutation.selectionStart.coerceIn(0, newText.length)
        val end = mutation.selectionEnd.coerceIn(start, newText.length)
        val currentLength = textFieldState.text.length
        val replaceStart = targetRange?.start?.coerceIn(0, currentLength) ?: 0
        val replaceEnd = targetRange?.endExclusive?.coerceIn(replaceStart, currentLength) ?: currentLength
        val effectiveReplacement = if (targetRange != null && replacementText != null) {
            replacementText
        } else {
            newText
        }
        commitProgrammaticEdit(
            session = mutation.session,
            selection = TextRange(start, end),
            replaceStart = replaceStart,
            replaceEnd = replaceEnd,
            replacementText = effectiveReplacement
        )
    }

    private fun commitProgrammaticEdit(
        session: PromptEditorSession,
        selection: TextRange,
        replaceStart: Int = 0,
        replaceEnd: Int = textFieldState.text.length,
        replacementText: String = session.text,
        candidates: List<WildcardTokenAutocomplete.Candidate> = currentAutocompleteCandidates
    ) {
        ignoredPromptChangeText = session.text
        textFieldState.edit {
            replace(replaceStart, replaceEnd, replacementText)
            this.selection = selection
        }
        promptHistoryNavigator.onUserTyping(session.text)
        publishEditorSession(session, candidates)
    }

    private fun applyPromptTemplateText(text: String) {
        if (!textFieldState.text.contentEquals(text)) {
            ignoredPromptChangeText = text
            textFieldState.setTextAndPlaceCursorAtEnd(text)
        }
    }

    fun syncPromptTemplateFromTextField() {
        val currentText = textFieldState.text.toString()
        if (_editorUiState.value.promptTemplate == currentText &&
            promptEditorSession.text == currentText
        ) {
            return
        }
        setPromptTextOnly(currentText)
        _editorUiState.update {
            if (it.promptTemplate == currentText) it else it.copy(promptTemplate = currentText)
        }
    }

    private fun syncEditorTextFromCurrent() {
        val currentText = textFieldState.text.toString()
        if (promptEditorSession.text != currentText) {
            setPromptTextOnly(currentText)
        }
    }

    private fun setPromptTextOnly(text: String) {
        promptEditorSession = promptEditorSession.withText(text)
        onPromptTextChanged?.invoke(text)
    }

    private fun publishEditorSession(
        session: PromptEditorSession,
        candidates: List<WildcardTokenAutocomplete.Candidate> = currentAutocompleteCandidates
    ) {
        promptEditorSession = session
        onPromptTextChanged?.invoke(session.text)
        val message = AutomationUiText.paragraphMessage(session.messageKey)
        val selection = textFieldState.selection
        val clampedMin = selection.min.coerceIn(0, session.text.length)
        val clampedMax = selection.max.coerceIn(clampedMin, session.text.length)
        val suggestions = resolveActiveSuggestions(
            text = session.text,
            cursor = clampedMax,
            selectionMin = clampedMin,
            selectionMax = clampedMax,
            candidates = candidates,
            isParagraphSelectionMode = session.isParagraphSelectionMode
        )
        _activeSuggestions.value = suggestions
        _editorUiState.update { state ->
            state.copy(
                promptTemplate = session.text,
                isParagraphSelectionMode = session.isParagraphSelectionMode,
                selectedParagraphRange = session.selectedParagraphRange,
                paragraphSelectionMessage = message,
                canNavigateHistoryBack = promptHistoryNavigator.canNavigateBack,
                canNavigateHistoryForward = promptHistoryNavigator.canNavigateForward,
                isHistoryIndicatorVisible = promptHistoryNavigator.isIndicatorVisible,
                historyDotCount = promptHistoryNavigator.dotCount,
                activeHistoryDotIndex = promptHistoryNavigator.activeDotIndex
            )
        }
    }

    private fun updateNavigationAvailability() {
        _editorUiState.update { state ->
            state.copy(
                canNavigateHistoryBack = promptHistoryNavigator.canNavigateBack,
                canNavigateHistoryForward = promptHistoryNavigator.canNavigateForward,
                isHistoryIndicatorVisible = promptHistoryNavigator.isIndicatorVisible,
                historyDotCount = promptHistoryNavigator.dotCount,
                activeHistoryDotIndex = promptHistoryNavigator.activeDotIndex
            )
        }
    }

    private var currentAutocompleteCandidates: List<WildcardTokenAutocomplete.Candidate> = emptyList()
    private var lastSuggestionText: String? = null
    private var lastSuggestionCursor: Int = -1
    private var lastSuggestionCandidates: List<WildcardTokenAutocomplete.Candidate> = emptyList()
    private var lastSuggestionParagraphMode: Boolean = false
    private var lastComputedSuggestions: List<WildcardTokenAutocomplete.Candidate> = emptyList()

    private fun resolveActiveSuggestions(
        text: String,
        cursor: Int,
        selectionMin: Int,
        selectionMax: Int,
        candidates: List<WildcardTokenAutocomplete.Candidate>,
        isParagraphSelectionMode: Boolean = false
    ): List<WildcardTokenAutocomplete.Candidate> {
        if (isParagraphSelectionMode || selectionMin != selectionMax) {
            lastSuggestionText = text
            lastSuggestionCursor = cursor
            lastSuggestionCandidates = candidates
            lastSuggestionParagraphMode = isParagraphSelectionMode
            lastComputedSuggestions = emptyList()
            return emptyList()
        }
        if (text == lastSuggestionText &&
            cursor == lastSuggestionCursor &&
            candidates === lastSuggestionCandidates &&
            isParagraphSelectionMode == lastSuggestionParagraphMode
        ) {
            return lastComputedSuggestions
        }
        val computed = computeActiveSuggestions(
            text = text,
            cursor = cursor,
            selectionMin = selectionMin,
            selectionMax = selectionMax,
            candidates = candidates,
            isParagraphSelectionMode = isParagraphSelectionMode
        )
        lastSuggestionText = text
        lastSuggestionCursor = cursor
        lastSuggestionCandidates = candidates
        lastSuggestionParagraphMode = isParagraphSelectionMode
        lastComputedSuggestions = computed
        return computed
    }

    fun updateAutocompleteCandidates(
        candidates: List<WildcardTokenAutocomplete.Candidate>
    ) {
        currentAutocompleteCandidates = candidates
        refreshActiveSuggestions()
    }

    fun refreshActiveSuggestions() {
        val selection = textFieldState.selection
        val suggestions = resolveActiveSuggestions(
            text = textFieldState.text.toString(),
            cursor = selection.max,
            selectionMin = selection.min,
            selectionMax = selection.max,
            candidates = currentAutocompleteCandidates,
            isParagraphSelectionMode = _editorUiState.value.isParagraphSelectionMode
        )
        _activeSuggestions.value = suggestions
    }

    companion object {
        fun computeActiveSuggestions(
            text: String,
            cursor: Int,
            selectionMin: Int,
            selectionMax: Int,
            candidates: List<WildcardTokenAutocomplete.Candidate>,
            isParagraphSelectionMode: Boolean = false
        ): List<WildcardTokenAutocomplete.Candidate> {
            if (isParagraphSelectionMode || selectionMin != selectionMax) {
                return emptyList()
            }
            return WildcardTokenAutocomplete.suggestCandidates(
                text = text,
                cursor = cursor,
                candidates = candidates
            )
        }
    }
}
