// 역할: GPU 레이어 캐싱과 스크롤, 자리표시자, 문단 선택, 문구 검색 하이라이트 및 타이핑 에코로 인한 커서 튐을 방지하는 외부 문자열 상태와 TextFieldState 간 양방향 동기화를 지원하는 공용 텍스트 입력창 UI를 제공합니다.
package com.example.gemgemgen.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.appTextFieldColors
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs

data class TextHighlightRange(
    val start: Int,
    val endExclusive: Int
)

/**
 * 외부 문자열 상태(`value`)와 최신 `TextFieldState`를 양방향으로 안전하게 동기화하는 헬퍼.
 *
 * - 사용자가 타이핑하는 동안에는 `TextFieldState`가 내부 버퍼와 한글 조합(IME Composition) 및 커서 위치를 직접 보존합니다.
 * - 연속 타이핑 중 상위 상태 리컴포지션 지연으로 이전 프레임 문자열이 뒤늦게 도착하더라도 `pendingEmittedTexts`로 에코를 식별해 무시합니다.
 * - 클립보드 붙여넣기, 실행 취소, 파일 전환, 초기화처럼 외부에서 실제로 `value`가 바뀐 경우에만 `TextFieldState`를 갱신하여
 *   빠른 타이핑이나 중간 위치 수정 중 글자가 씹히거나 커서·스크롤이 맨 끝으로 튀는 현상을 방지합니다.
 */
@OptIn(FlowPreview::class)
@Composable
fun rememberSyncedTextFieldState(
    value: String,
    onValueChange: (String) -> Unit,
    resetKey: Any? = Unit,
    debounceMillis: Long = 0L
): TextFieldState {
    val state = remember(resetKey) {
        TextFieldState(
            initialText = value,
            initialSelection = TextRange(value.length)
        )
    }
    val onValueChangeLatest by rememberUpdatedState(onValueChange)
    val lastEmittedText = remember(resetKey) { mutableStateOf(value) }
    val pendingEmittedTexts = remember(resetKey) {
        LinkedHashSet<String>().apply { add(value) }
    }

    fun emitIfChanged(currentText: String) {
        if (currentText != lastEmittedText.value) {
            lastEmittedText.value = currentText
            if (pendingEmittedTexts.size >= MAX_PENDING_EMITTED_TEXTS) {
                val iterator = pendingEmittedTexts.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
            pendingEmittedTexts.add(currentText)
            onValueChangeLatest(currentText)
        }
    }

    LaunchedEffect(value, state) {
        if (value == lastEmittedText.value) {
            pendingEmittedTexts.clear()
            pendingEmittedTexts.add(value)
            return@LaunchedEffect
        }
        if (pendingEmittedTexts.contains(value)) {
            return@LaunchedEffect
        }
        if (!state.text.contentEquals(value)) {
            lastEmittedText.value = value
            pendingEmittedTexts.clear()
            pendingEmittedTexts.add(value)
            state.setTextAndPlaceCursorAtEnd(value)
        }
    }

    LaunchedEffect(state, debounceMillis) {
        val flow = snapshotFlow { state.text.toString() }.distinctUntilChanged()
        val effectiveFlow = if (debounceMillis > 0L) flow.debounce(debounceMillis) else flow
        effectiveFlow.collect { currentText ->
            emitIfChanged(currentText)
        }
    }

    DisposableEffect(state) {
        onDispose {
            if (debounceMillis > 0L) {
                emitIfChanged(state.text.toString())
            }
        }
    }

    return state
}

private const val MAX_PENDING_EMITTED_TEXTS = 32

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalFoundationApi::class,
    FlowPreview::class
)
@Composable
fun AppMultilineTextField(
    state: TextFieldState,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    placeholder: String = "",
    minLines: Int = 18,
    maxLines: Int = 18,
    scrollState: ScrollState = rememberScrollState(),
    paragraphSelectionEnabled: Boolean = false,
    highlightRange: TextHighlightRange? = null,
    selectedParagraphColor: Color = Color.Transparent,
    searchHighlightRanges: List<TextHighlightRange> = emptyList(),
    activeSearchMatchIndex: Int = -1,
    supportingText: String = "",
    scrollToBottomTrigger: Int = 0,
    onParagraphOffsetSelected: (Int) -> Unit = {},
    onDeleteSelectedParagraph: () -> Unit = {},
    onReplaceSelectedParagraph: (String) -> Unit = {}
) {
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val interactionSource = remember { MutableInteractionSource() }
    val focusRequester = remember { FocusRequester() }
    var textLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    val textLayoutResultHolder = remember(state) {
        object {
            var value: TextLayoutResult? = null
        }
    }
    val outerCoordsHolder = remember(state) {
        object {
            var value: LayoutCoordinates? = null
        }
    }
    val innerCoordsHolder = remember(state) {
        object {
            var value: LayoutCoordinates? = null
        }
    }
    var pendingFocusAfterParagraphTap by remember { mutableIntStateOf(0) }

    // Host가 매 리컴포즈마다 새 람다를 넘기더라도 debounce 구독이 재시작되지 않게 한다.
    val onValueChangeLatest by rememberUpdatedState(onValueChange)
    val onDeleteSelectedParagraphLatest by rememberUpdatedState(onDeleteSelectedParagraph)
    val onReplaceSelectedParagraphLatest by rememberUpdatedState(onReplaceSelectedParagraph)
    val onParagraphOffsetSelectedLatest by rememberUpdatedState(onParagraphOffsetSelected)
    val paragraphSelectionEnabledLatest by rememberUpdatedState(paragraphSelectionEnabled)
    val highlightRangeLatest by rememberUpdatedState(highlightRange)
    val selectedParagraphColorLatest by rememberUpdatedState(selectedParagraphColor)
    val searchHighlightRangesLatest by rememberUpdatedState(searchHighlightRanges)
    val activeSearchMatchIndexLatest by rememberUpdatedState(activeSearchMatchIndex)
    val searchHighlightColorLatest by rememberUpdatedState(AppTheme.colors.searchHighlight)
    val activeSearchHighlightColorLatest by rememberUpdatedState(AppTheme.colors.activeSearchHighlight)

    val isFieldDragged by interactionSource.collectIsDraggedAsState()
    val isScrollStateDragged by scrollState.interactionSource.collectIsDraggedAsState()
    val isUserDragged = isFieldDragged || isScrollStateDragged
    val isUserDraggedLatest by rememberUpdatedState(isUserDragged)

    // BasicTextField는 내부 scrollable에 자체 interactionSource를 연결하므로
    // interactionSource와 scrollState.interactionSource 양쪽에서 드래그를 감지한다.
    // 문단 편집 버튼 탭 시 ClearFocusOnTapModifier가 1프레임 먼저 포커스를 해제해
    // paragraphSelectionEnabled 반영 전에 scrollState.value가 커서/최상단으로 점프하더라도
    // 직전 사용자 뷰포트 값을 잃지 않도록 포커스 해제 보호 구간을 둔다.
    val viewportScrollTracker = remember(scrollState) { ViewportScrollTracker(scrollState.value) }
    var isViewportLockRunning by remember(scrollState) { mutableStateOf(false) }
    var hadFocus by remember(state) { mutableStateOf(false) }
    var previousParagraphSelectionEnabled by remember { mutableStateOf(paragraphSelectionEnabled) }
    var pendingViewportScrollRestore by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(scrollState, interactionSource) {
        launch {
            interactionSource.interactions.collect { interaction ->
                if (interaction is DragInteraction.Start) {
                    viewportScrollTracker.onUserDragStart()
                }
            }
        }
        launch {
            scrollState.interactionSource.interactions.collect { interaction ->
                if (interaction is DragInteraction.Start) {
                    viewportScrollTracker.onUserDragStart()
                }
            }
        }
        snapshotFlow { scrollState.value to scrollState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { (value, inProgress) ->
                viewportScrollTracker.onScrollObserved(
                    scrollValue = value,
                    isScrollInProgress = inProgress,
                    isDragged = isUserDraggedLatest,
                    isViewportLockActive = pendingViewportScrollRestore != null || isViewportLockRunning,
                    nowMillis = monotonicMillis()
                )
            }
    }

    if (previousParagraphSelectionEnabled != paragraphSelectionEnabled) {
        val enteringParagraphMode = !previousParagraphSelectionEnabled && paragraphSelectionEnabled
        previousParagraphSelectionEnabled = paragraphSelectionEnabled
        // 문단 편집 모드로 진입할 때만 현재 뷰포트를 고정한다.
        // 종료(입력/삭제/붙여넣기 완료 포함) 시에는 방금 수정한 커서와 스크롤을 건드리지 않는다.
        pendingViewportScrollRestore = if (enteringParagraphMode) {
            viewportScrollTracker.resolveRestoreTargetOnEnter(
                currentScrollValue = scrollState.value,
                nowMillis = monotonicMillis()
            )
        } else {
            null
        }
    }

    LaunchedEffect(pendingFocusAfterParagraphTap, highlightRange) {
        if (pendingFocusAfterParagraphTap > 0 && paragraphSelectionEnabledLatest && highlightRange != null) {
            pendingFocusAfterParagraphTap = 0
            focusRequester.requestFocus()
        }
    }

    LaunchedEffect(paragraphSelectionEnabled) {
        val targetScroll = pendingViewportScrollRestore ?: return@LaunchedEffect
        isViewportLockRunning = true
        pendingViewportScrollRestore = null
        try {
            // 커서가 현재 보고 있는 화면(viewport) 밖에 있으면 화면 안쪽 줄로 기준 커서를 맞춰
            // BasicTextField 내부 포커스·키보드·레이아웃 변화 시 커서 위치로 화면이 점프하지 않게 한다.
            val layout = textLayoutResult
            if (layout != null) {
                val anchorOffset = resolveVisibleAnchorOffset(
                    layout = layout,
                    scrollOffsetPx = targetScroll,
                    viewportHeightPx = scrollState.viewportSize,
                    maxVisibleLines = maxLines,
                    currentSelectionOffset = state.selection.end,
                    maxTextLength = state.text.length
                )
                if (anchorOffset != null) {
                    try {
                        state.edit {
                            selection = TextRange(anchorOffset)
                        }
                    } catch (_: Throwable) {
                        // JUnit 테스트 등 snapshot 미구동 환경 예외 방어
                    }
                }
            }

            // 즉시 1차 복원 후, 모드 전환 직후(키보드 하강·포커스 해제·레이아웃 갱신 포함) 300ms 동안
            // 사용자 직접 드래그 전까지 현재 보고 있던 화면(viewport) 위치를 고정 유지한다.
            val initialClamped = targetScroll.coerceIn(0, scrollState.maxValue)
            if (!isUserDraggedLatest && scrollState.value != initialClamped) {
                scrollState.scrollTo(initialClamped)
            }
            val startNanos = withFrameNanos { it }
            var nowNanos = startNanos
            while (nowNanos - startNanos <= VIEWPORT_LOCK_DURATION_NANOS) {
                if (isUserDraggedLatest) break
                val clampedTarget = targetScroll.coerceIn(0, scrollState.maxValue)
                if (scrollState.value != clampedTarget) {
                    scrollState.scrollTo(clampedTarget)
                }
                nowNanos = withFrameNanos { it }
            }
        } finally {
            isViewportLockRunning = false
        }
    }

    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }
            .distinctUntilChanged()
            .debounce(TEXT_CHANGE_DEBOUNCE_MILLIS)
            .collect {
                onValueChangeLatest(it)
            }
    }

    // InputTransformation / OutputTransformation 인스턴스를 고정해 모드 전환이나 하이라이트 변경 시
    // BasicTextField 내부 TransformedTextFieldState 재생성으로 커서 위치로 강제 스크롤되는 현상을 막는다.
    val deleteOnlyTransformation = remember(coroutineScope) {
        InputTransformation {
            if (!paragraphSelectionEnabledLatest || changes.changeCount == 0) {
                return@InputTransformation
            }
            val isPureDeletion = changes.changeCount > 0 &&
                (0 until changes.changeCount).all { index ->
                    changes.getRange(index).collapsed &&
                        !changes.getOriginalRange(index).collapsed
                }
            val insertedText = if (isPureDeletion) {
                ""
            } else {
                insertedTextFromChanges(toString(), changes)
            }
            revertAllChanges()
            val currentHighlight = highlightRangeLatest
            if (isPureDeletion && currentHighlight != null) {
                coroutineScope.launch {
                    onDeleteSelectedParagraphLatest()
                }
            } else if (currentHighlight != null && insertedText.isNotEmpty()) {
                coroutineScope.launch {
                    onReplaceSelectedParagraphLatest(insertedText)
                }
            }
        }
    }
    LaunchedEffect(scrollToBottomTrigger) {
        if (scrollToBottomTrigger <= 0) return@LaunchedEffect
        // 전체 가져오기 직후 텍스트 레이아웃·스크롤 범위(maxValue)가 반영된 뒤 최하단으로 즉시 이동한다.
        repeat(2) { withFrameNanos { } }
        val target = scrollState.maxValue
        if (scrollState.value != target) {
            scrollState.scrollTo(target)
        }
        viewportScrollTracker.onExplicitViewportMove(scrollState.value)
    }

    LaunchedEffect(activeSearchMatchIndex, searchHighlightRanges, textLayoutResult) {
        if (activeSearchMatchIndex in searchHighlightRanges.indices) {
            val match = searchHighlightRanges[activeSearchMatchIndex]
            val layout = textLayoutResult
            if (layout != null && match.start <= layout.layoutInput.text.length) {
                val lineIndex = layout.getLineForOffset(match.start.coerceIn(0, layout.layoutInput.text.length))
                val lineTop = layout.getLineTop(lineIndex)
                val lineHeight = layout.getLineBottom(lineIndex) - lineTop
                // 사용자가 요청한 '상단 1줄 여백': lineTop에서 1줄 높이만큼 뺀 위치로 스크롤하여
                // 주황색 글자가 있는 줄이 상단에서 딱 1줄 여유를 두고 바로 아래에 위치하도록 함
                val targetScroll = (lineTop - lineHeight).toInt().coerceAtLeast(0)
                scrollState.animateScrollTo(targetScroll.coerceIn(0, scrollState.maxValue))
                viewportScrollTracker.onExplicitViewportMove(scrollState.value)
            } else {
                val text = state.text.toString()
                if (text.isNotEmpty() && scrollState.maxValue > 0) {
                    val totalLines = text.count { it == '\n' } + 1
                    val matchLine = text.substring(0, match.start.coerceIn(0, text.length)).count { it == '\n' }
                    val targetScroll = (((matchLine - 1).coerceAtLeast(0).toFloat() / totalLines.coerceAtLeast(1)) * scrollState.maxValue).toInt()
                    scrollState.animateScrollTo(targetScroll.coerceIn(0, scrollState.maxValue))
                    viewportScrollTracker.onExplicitViewportMove(scrollState.value)
                }
            }
        }
    }

    val textHighlightTransformation = remember {
        OutputTransformation {
            val currentHighlight = highlightRangeLatest
            if (currentHighlight != null && currentHighlight.endExclusive <= length) {
                addStyle(
                    spanStyle = SpanStyle(background = selectedParagraphColorLatest),
                    start = currentHighlight.start,
                    end = currentHighlight.endExclusive
                )
            }
            val currentSearchRanges = searchHighlightRangesLatest
            if (currentSearchRanges.isNotEmpty()) {
                val activeIndex = activeSearchMatchIndexLatest
                val activeSearchSpanStyle = SpanStyle(background = activeSearchHighlightColorLatest)
                val normalSearchSpanStyle = SpanStyle(background = searchHighlightColorLatest)
                currentSearchRanges.forEachIndexed { index, range ->
                    if (range.endExclusive <= length) {
                        val span = if (index == activeIndex) {
                            activeSearchSpanStyle
                        } else {
                            normalSearchSpanStyle
                        }
                        addStyle(
                            spanStyle = span,
                            start = range.start,
                            end = range.endExclusive
                        )
                    }
                }
            }
        }
    }
    val topPaddingPx = remember(density) { with(density) { 16.dp.toPx() } }
    val paragraphTapModifier = if (!paragraphSelectionEnabled) {
        Modifier
    } else {
        Modifier.pointerInput(paragraphSelectionEnabled, scrollState, topPaddingPx) {
            while (true) {
                awaitPointerEventScope {
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial
                    )
                    val pointerId = down.id
                    val startPosition = down.position
                    val startTime = down.uptimeMillis
                    val startScroll = scrollState.value
                    var movedTooFar = false
                    var upTime: Long? = null
                    var upPosition = startPosition
                    var upChange: PointerInputChange? = null

                    while (upTime == null) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.size > 1) {
                            movedTooFar = true
                            break
                        }
                        val change = event.changes.firstOrNull { it.id == pointerId }
                        if (change == null) {
                            movedTooFar = true
                            break
                        }
                        if (abs(change.position.x - startPosition.x) > viewConfiguration.touchSlop ||
                            abs(change.position.y - startPosition.y) > viewConfiguration.touchSlop ||
                            scrollState.value != startScroll
                        ) {
                            movedTooFar = true
                        }
                        if (!change.pressed) {
                            upTime = change.uptimeMillis
                            upPosition = change.position
                            upChange = change
                        }
                    }

                    val finishedUpTime = upTime ?: return@awaitPointerEventScope
                    val wasLongPress =
                        finishedUpTime - startTime >= viewConfiguration.longPressTimeoutMillis
                    if (!movedTooFar && !wasLongPress && paragraphSelectionEnabledLatest) {
                        val layout = textLayoutResultHolder.value ?: return@awaitPointerEventScope
                        val outerCoords = outerCoordsHolder.value
                        val innerCoords = innerCoordsHolder.value
                        val localPos = if (
                            outerCoords != null &&
                            innerCoords != null &&
                            outerCoords.isAttached &&
                            innerCoords.isAttached
                        ) {
                            innerCoords.localPositionOf(outerCoords, upPosition)
                        } else {
                            upPosition
                        }
                        val rawTextY = localPos.y + scrollState.value.toFloat()
                        if (rawTextY in -topPaddingPx..layout.size.height.toFloat()) {
                            val textPos = Offset(
                                x = localPos.x.coerceAtLeast(0f),
                                y = rawTextY.coerceAtLeast(0f)
                            )
                            val tappedOffset = layout.getOffsetForPosition(textPos)
                            upChange?.consume()
                            pendingFocusAfterParagraphTap += 1
                            onParagraphOffsetSelectedLatest(tappedOffset)
                        } else {
                            upChange?.consume()
                            pendingFocusAfterParagraphTap = 0
                        }
                    }
                }
            }
        }
    }

    val fieldShape = RoundedCornerShape(16.dp)
    val fieldColors = appTextFieldColors()
    val hasText = state.text.isNotEmpty()
    val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
    val effectiveBringIntoViewSpec = if (paragraphSelectionEnabled) {
        ParagraphModeNoAutoBringIntoViewSpec
    } else {
        defaultBringIntoViewSpec
    }

    CompositionLocalProvider(LocalBringIntoViewSpec provides effectiveBringIntoViewSpec) {
        BasicTextField(
            state = state,
            // 메인 탭 좌우 스와이프와 분리 — 입력칸 위 제스처는 탭 전환에 쓰지 않는다.
            modifier = modifier
                .graphicsLayer()
                .focusRequester(focusRequester)
                .onFocusChanged { focusState ->
                    val hasFocus = focusState.hasFocus
                    if (hadFocus && !hasFocus) {
                        viewportScrollTracker.onFocusLost(
                            isDragged = isUserDraggedLatest,
                            nowMillis = monotonicMillis()
                        )
                    }
                    hadFocus = hasFocus
                }
                .onGloballyPositioned { outerCoordsHolder.value = it }
                .then(paragraphTapModifier),
            enabled = enabled,
            interactionSource = interactionSource,
            inputTransformation = deleteOnlyTransformation,
            outputTransformation = textHighlightTransformation,
            onTextLayout = { getResult ->
                val result = getResult()
                textLayoutResult = result
                textLayoutResultHolder.value = result
            },
            lineLimits = TextFieldLineLimits.MultiLine(
                minHeightInLines = minLines,
                maxHeightInLines = maxLines
            ),
            scrollState = scrollState,
            textStyle = TextStyle(
                fontFamily = FontFamily.Monospace,
                color = AppTheme.colors.textPrimary
            ),
            cursorBrush = SolidColor(AppTheme.colors.primary),
            decorator = { innerTextField ->
                OutlinedTextFieldDefaults.DecorationBox(
                    value = if (hasText) " " else "",
                    innerTextField = {
                        Box(
                            modifier = Modifier.onGloballyPositioned { innerCoordsHolder.value = it },
                            propagateMinConstraints = true
                        ) {
                            innerTextField()
                        }
                    },
                    enabled = enabled,
                    singleLine = false,
                    visualTransformation = VisualTransformation.None,
                    interactionSource = interactionSource,
                    placeholder = {
                        if (placeholder.isNotBlank()) {
                            Text(placeholder)
                        }
                    },
                    supportingText = if (supportingText.isNotBlank()) {
                        { Text(supportingText) }
                    } else {
                        null
                    },
                    colors = fieldColors,
                    contentPadding = OutlinedTextFieldDefaults.contentPadding(),
                    container = {
                        OutlinedTextFieldDefaults.Container(
                            enabled = enabled,
                            isError = false,
                            interactionSource = interactionSource,
                            colors = fieldColors,
                            shape = fieldShape
                        )
                    }
                )
            }
        )
    }
}

private const val TEXT_CHANGE_DEBOUNCE_MILLIS = 75L
private const val VIEWPORT_LOCK_DURATION_NANOS = 300_000_000L
internal const val UNFOCUS_SCROLL_GUARD_MILLIS = 250L

private fun monotonicMillis(): Long = System.nanoTime() / 1_000_000L

internal class ViewportScrollTracker(initialScroll: Int = 0) {
    var lastViewportScroll: Int = initialScroll
        private set
    private var isUserGestureActive: Boolean = false
    private var suppressNonGestureUpdatesUntilMillis: Long? = null

    private fun isUnfocusGuardActive(nowMillis: Long): Boolean {
        val until = suppressNonGestureUpdatesUntilMillis ?: return false
        return (until - nowMillis) > 0L
    }

    fun onUserDragStart() {
        isUserGestureActive = true
        suppressNonGestureUpdatesUntilMillis = null
    }

    fun onFocusLost(isDragged: Boolean, nowMillis: Long) {
        if (!isDragged) {
            isUserGestureActive = false
            suppressNonGestureUpdatesUntilMillis = nowMillis + UNFOCUS_SCROLL_GUARD_MILLIS
        }
    }

    fun onExplicitViewportMove(scrollValue: Int) {
        suppressNonGestureUpdatesUntilMillis = null
        lastViewportScroll = scrollValue
    }

    fun onScrollObserved(
        scrollValue: Int,
        isScrollInProgress: Boolean,
        isDragged: Boolean,
        isViewportLockActive: Boolean,
        nowMillis: Long
    ) {
        if (isDragged) {
            isUserGestureActive = true
            suppressNonGestureUpdatesUntilMillis = null
        }
        if (isViewportLockActive) {
            if (isUserGestureActive) {
                lastViewportScroll = scrollValue
            }
            return
        }
        if (isUserGestureActive) {
            lastViewportScroll = scrollValue
            if (!isScrollInProgress && !isDragged) {
                isUserGestureActive = false
            }
        } else if (!isUnfocusGuardActive(nowMillis)) {
            lastViewportScroll = scrollValue
        }
    }

    fun resolveRestoreTargetOnEnter(currentScrollValue: Int, nowMillis: Long): Int {
        if (isUserGestureActive || !isUnfocusGuardActive(nowMillis)) {
            lastViewportScroll = currentScrollValue
        }
        return lastViewportScroll
    }
}

@OptIn(ExperimentalFoundationApi::class)
private val ParagraphModeNoAutoBringIntoViewSpec = object : BringIntoViewSpec {
    override fun calculateScrollDistance(
        offset: Float,
        size: Float,
        containerSize: Float
    ): Float = 0f
}

private fun resolveVisibleAnchorOffset(
    layout: TextLayoutResult,
    scrollOffsetPx: Int,
    viewportHeightPx: Int,
    maxVisibleLines: Int,
    currentSelectionOffset: Int,
    maxTextLength: Int
): Int? {
    if (layout.lineCount <= 0 || maxTextLength <= 0) return null
    val safeLength = minOf(layout.layoutInput.text.length, maxTextLength)
    val safeCursorOffset = currentSelectionOffset.coerceIn(0, safeLength)
    val cursorLine = layout.getLineForOffset(safeCursorOffset)
    val cursorTop = layout.getLineTop(cursorLine)
    val cursorBottom = layout.getLineBottom(cursorLine)

    val viewportTop = scrollOffsetPx.toFloat()
    val effectiveViewportHeight = if (viewportHeightPx > 0) {
        viewportHeightPx.toFloat()
    } else {
        val firstLineHeight = (layout.getLineBottom(0) - layout.getLineTop(0)).coerceAtLeast(1f)
        firstLineHeight * maxVisibleLines.coerceAtLeast(1)
    }
    val viewportBottom = viewportTop + effectiveViewportHeight

    if (cursorTop >= viewportTop && cursorBottom <= viewportBottom) {
        return null
    }

    val topLine = layout.getLineForVerticalPosition(viewportTop)
        .coerceIn(0, layout.lineCount - 1)
    val visibleLine = if (
        layout.getLineTop(topLine) < viewportTop &&
        topLine + 1 < layout.lineCount &&
        layout.getLineBottom(topLine + 1) <= viewportBottom
    ) {
        topLine + 1
    } else {
        topLine
    }
    return layout.getLineStart(visibleLine).coerceIn(0, safeLength)
}

@OptIn(ExperimentalFoundationApi::class)
private fun insertedTextFromChanges(
    text: String,
    changes: TextFieldBuffer.ChangeList
): String {
    return (0 until changes.changeCount)
        .map { changes.getRange(it) }
        .filter { !it.collapsed }
        .sortedBy { minOf(it.start, it.end) }
        .joinToString(separator = "") { range ->
            val start = minOf(range.start, range.end).coerceIn(0, text.length)
            val end = maxOf(range.start, range.end).coerceIn(start, text.length)
            text.substring(start, end)
        }
}
