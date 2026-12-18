// 역할: 메인 단축어 및 다중 추가 단축어를 포함한 프롬프트 상용구의 신규 등록·수정 입력 폼과 고정 높이·리컴포지션 격리 기반의 흔들림 없는(Jitter-Free) 본문 편집·붙여넣기 UI를 제공합니다.
package com.example.gemgemgen.automation.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Input
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gemgemgen.automation.domain.PromptSnippet
import com.example.gemgemgen.core.ClipboardGateway
import com.example.gemgemgen.ui.rememberSyncedTextFieldState
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuButton
import com.example.gemgemgen.ui.theme.NeuPillChip
import com.example.gemgemgen.ui.theme.appTextFieldColors
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 상용구 본문 입력창의 고정 높이.
 * minHeightInLines/maxHeightInLines와 충돌하지 않도록 TextFieldLineLimits.MultiLine()과 함께 사용해
 * 내부 뷰포트 오버플로우 및 부모 verticalScroll과의 BringIntoView 충돌(덜컹거림)을 차단한다.
 */
private val SnippetContentInputFieldHeight = 148.dp

/**
 * 상위 폼 verticalScroll이 텍스트 입력 매 타자마다 TextField의 BringIntoView 요청에 반응해
 * 미세 스크롤·덜컹거림을 일으키는 현상을 차단하는 BringIntoViewSpec.
 * (각 OutlinedTextField 내부의 자체 스크롤은 기본 BringIntoViewSpec을 유지한다.)
 */
@OptIn(ExperimentalFoundationApi::class)
private val FormNoAutoBringIntoViewSpec = object : BringIntoViewSpec {
    override fun calculateScrollDistance(
        offset: Float,
        size: Float,
        containerSize: Float
    ): Float = 0f
}

/**
 * 추가 단축어 입력 행의 고유 ID와 TextFieldState를 묶어 행 추가·삭제 시에도
 * 다른 행의 커서·IME 조합 상태를 보존하고 타이핑 중 상위 폼 리컴포지션을 차단한다.
 */
private class AdditionalShortcutFieldEntry(
    val id: Long,
    val state: TextFieldState
)

/**
 * 전체 버퍼(0..length)를 덮어쓰지 않고 공백 문자 위치만 국소 제거하여
 * 중간 위치 타이핑 및 한글 조합(IME) 중 커서가 맨 끝으로 튀지 않게 유지하는 변환기.
 */
internal val NoWhitespaceTransformation = InputTransformation {
    for (i in length - 1 downTo 0) {
        if (asCharSequence()[i].isWhitespace()) {
            replace(i, i + 1, "")
        }
    }
}

@Composable
internal fun SnippetFormHeaderBanner(
    isEditMode: Boolean,
    editingShortcut: String?,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isEditMode) AppTheme.colors.accent.copy(alpha = 0.12f) else AppTheme.colors.primary.copy(alpha = 0.08f),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (isEditMode) Icons.Default.Edit else Icons.Default.Add,
                contentDescription = null,
                tint = if (isEditMode) AppTheme.colors.accent else AppTheme.colors.primary,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = if (isEditMode) {
                    "기존 상용구 '${editingShortcut.orEmpty()}'의 내용을 수정합니다."
                } else {
                    "단축어나 카테고리를 입력창에 치면 아래 프롬프트로 자동 대치됩니다."
                },
                style = MaterialTheme.typography.bodySmall,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = AppTheme.colors.textPrimary
            )
        }
    }
}

@Composable
internal fun SnippetFormContentToolbar(
    currentPromptText: String,
    isSelectionPrompt: Boolean,
    clipboardGateway: ClipboardGateway,
    onContentChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (currentPromptText.isNotBlank()) {
            Surface(
                onClick = { onContentChange(currentPromptText) },
                shape = RoundedCornerShape(6.dp),
                color = AppTheme.colors.primary.copy(alpha = 0.1f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Input,
                        contentDescription = null,
                        tint = AppTheme.colors.primary,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = if (isSelectionPrompt) "선택 문구" else "현재 프롬프트",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AppTheme.colors.primary
                    )
                }
            }
        }

        Surface(
            onClick = {
                val clip = clipboardGateway.readText()
                if (clip.isNotBlank()) {
                    onContentChange(clip)
                }
            },
            shape = RoundedCornerShape(6.dp),
            color = AppTheme.colors.accent.copy(alpha = 0.1f)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.ContentPaste,
                    contentDescription = null,
                    tint = AppTheme.colors.accent,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = "붙여넣기",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AppTheme.colors.accent
                )
            }
        }
    }
}

/**
 * 상용구 등록 / 수정 폼 컨텐츠
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SnippetFormContent(
    editingSnippet: PromptSnippet?,
    shortcutInput: String,
    additionalShortcutsInput: List<String> = emptyList(),
    categoryInput: String,
    contentInput: String,
    availableCategories: List<String>,
    errorMessage: String,
    currentPromptText: String,
    isSelectionPrompt: Boolean = false,
    existingShortcuts: List<String>,
    clipboardGateway: ClipboardGateway,
    onShortcutChange: (String) -> Unit,
    onAdditionalShortcutsChange: (List<String>) -> Unit,
    onCategoryChange: (String) -> Unit,
    onContentChange: (String) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit
) {
    val isEditMode = editingSnippet != null
    val resetKey = editingSnippet?.id ?: "new"
    val formScrollState = rememberScrollState()
    val contentScrollState = rememberScrollState()

    val shortcutState = rememberSyncedTextFieldState(
        value = shortcutInput,
        onValueChange = onShortcutChange,
        resetKey = resetKey
    )
    val categoryState = rememberSyncedTextFieldState(
        value = categoryInput,
        onValueChange = onCategoryChange,
        resetKey = resetKey
    )
    val contentState = rememberSyncedTextFieldState(
        value = contentInput,
        onValueChange = onContentChange,
        resetKey = resetKey
    )

    val nextEntryId = remember(resetKey) { longArrayOf(0L) }
    val additionalShortcutEntries = remember(resetKey) {
        mutableStateListOf<AdditionalShortcutFieldEntry>().apply {
            additionalShortcutsInput.forEach { alias ->
                add(
                    AdditionalShortcutFieldEntry(
                        id = nextEntryId[0]++,
                        state = TextFieldState(
                            initialText = alias,
                            initialSelection = TextRange(alias.length)
                        )
                    )
                )
            }
        }
    }
    val onAdditionalShortcutsChangeLatest by rememberUpdatedState(onAdditionalShortcutsChange)
    LaunchedEffect(resetKey, additionalShortcutEntries) {
        snapshotFlow {
            additionalShortcutEntries.map { entry ->
                entry.state.text.toString().filterNot { it.isWhitespace() }
            }
        }
            .distinctUntilChanged()
            .collect { updated ->
                onAdditionalShortcutsChangeLatest(updated)
            }
    }

    val existingShortcutsSet = remember(existingShortcuts) {
        existingShortcuts.map { it.lowercase() }.toSet()
    }

    val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 상단·중단 입력 영역 (키보드 노출 시 내부 스크롤; 타이핑 중 BringIntoView 자동 점프 차단)
        CompositionLocalProvider(LocalBringIntoViewSpec provides FormNoAutoBringIntoViewSpec) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(formScrollState),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CompositionLocalProvider(LocalBringIntoViewSpec provides defaultBringIntoViewSpec) {
                    // 모드 안내 배너
                    SnippetFormHeaderBanner(
                        isEditMode = isEditMode,
                        editingShortcut = editingSnippet?.shortcut
                    )

                    // 1. 카테고리 입력 (선택 사항) + 기존 카테고리 원터치 재사용 칩
                    SnippetCategorySection(
                        categoryState = categoryState,
                        availableCategories = availableCategories,
                        onCategoryChange = onCategoryChange
                    )

                    // 2. 단축어 입력 (메인 단축어 + 우측 상단 '+ 단축어 추가' 버튼)
                    SnippetShortcutSection(
                        shortcutState = shortcutState,
                        additionalShortcutEntries = additionalShortcutEntries,
                        existingShortcutsSet = existingShortcutsSet,
                        onAddAdditionalShortcut = {
                            additionalShortcutEntries.add(
                                AdditionalShortcutFieldEntry(
                                    id = nextEntryId[0]++,
                                    state = TextFieldState()
                                )
                            )
                        },
                        onRemoveAdditionalShortcut = { entryId ->
                            val idx = additionalShortcutEntries.indexOfFirst { it.id == entryId }
                            if (idx >= 0) {
                                additionalShortcutEntries.removeAt(idx)
                            }
                        }
                    )

                    // 3. 치환될 프롬프트 문구 입력 & 툴바 (고정 높이 + 내부 스크롤로 줄바꿈 시 레이아웃 흔들림 원천 차단)
                    SnippetContentSection(
                        contentState = contentState,
                        contentScrollState = contentScrollState,
                        currentPromptText = currentPromptText,
                        isSelectionPrompt = isSelectionPrompt,
                        clipboardGateway = clipboardGateway,
                        onContentChange = onContentChange
                    )
                }
            }
        }

        // 고정 높이 검증/에러 메시지 슬롯 (타이핑 중 경고 문구가 나타나고 사라져도 레이아웃 높이가 변하지 않음)
        SnippetFormFeedbackSlot(
            errorMessage = errorMessage,
            shortcutState = shortcutState,
            additionalShortcutEntries = additionalShortcutEntries,
            existingShortcutsSet = existingShortcutsSet
        )

        // 4. 하단 고정 액션 버튼 (취소 / 저장)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            NeuButton(
                onClick = onCancel,
                modifier = Modifier.weight(1f),
                isPrimary = false
            ) {
                Text(if (isEditMode) "수정 취소" else "목록으로")
            }

            NeuButton(
                onClick = onSave,
                modifier = Modifier.weight(1.3f),
                isPrimary = true
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = if (isEditMode) Icons.Default.Check else Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(if (isEditMode) "수정사항 저장" else "상용구 등록")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SnippetCategorySection(
    categoryState: TextFieldState,
    availableCategories: List<String>,
    onCategoryChange: (String) -> Unit
) {
    val inputTextStyle = MaterialTheme.typography.bodyMedium
    val hasCategory by remember(categoryState) {
        derivedStateOf { categoryState.text.isNotEmpty() }
    }
    val matchedCategory by remember(categoryState, availableCategories) {
        derivedStateOf {
            val trimmed = categoryState.text.toString().trim()
            if (trimmed.isEmpty()) {
                null
            } else {
                availableCategories.firstOrNull { it.equals(trimmed, ignoreCase = true) }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "카테고리 (선택)",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = AppTheme.colors.textPrimary
            )
            Surface(
                onClick = {
                    categoryState.setTextAndPlaceCursorAtEnd("")
                    onCategoryChange("")
                },
                enabled = hasCategory,
                shape = RoundedCornerShape(6.dp),
                color = AppTheme.colors.insetBed,
                modifier = Modifier.graphicsLayer {
                    alpha = if (hasCategory) 1f else 0f
                }
            ) {
                Text(
                    text = "미분류로 비우기",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = AppTheme.colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        OutlinedTextField(
            state = categoryState,
            textStyle = inputTextStyle,
            placeholder = {
                Text(
                    text = "카테고리명 (예: 스타일, 조명 · 비워두면 미분류)",
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 12.sp,
                    lineHeight = inputTextStyle.lineHeight
                )
            },
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = NoWhitespaceTransformation,
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer(),
            shape = RoundedCornerShape(12.dp),
            colors = appTextFieldColors()
        )

        if (availableCategories.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                availableCategories.forEach { cat ->
                    val isSelected = matchedCategory != null && matchedCategory.equals(cat, ignoreCase = true)
                    NeuPillChip(
                        text = cat,
                        selected = isSelected,
                        onClick = {
                            val nextCategory = if (isSelected) "" else cat
                            categoryState.setTextAndPlaceCursorAtEnd(nextCategory)
                            onCategoryChange(nextCategory)
                        },
                        height = 28.dp,
                        textStyle = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
    }
}

@Composable
private fun SnippetShortcutSection(
    shortcutState: TextFieldState,
    additionalShortcutEntries: List<AdditionalShortcutFieldEntry>,
    existingShortcutsSet: Set<String>,
    onAddAdditionalShortcut: () -> Unit,
    onRemoveAdditionalShortcut: (Long) -> Unit
) {
    val inputTextStyle = MaterialTheme.typography.bodyMedium
    val isShortcutDuplicate by remember(shortcutState, existingShortcutsSet) {
        derivedStateOf {
            val trimmed = shortcutState.text.toString().trim()
            trimmed.isNotEmpty() && existingShortcutsSet.contains(trimmed.lowercase())
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "단축어",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = AppTheme.colors.textPrimary
                )
                if (additionalShortcutEntries.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = AppTheme.colors.insetBed
                    ) {
                        Text(
                            text = "+${additionalShortcutEntries.size}개",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = AppTheme.colors.textSecondary,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Surface(
                onClick = onAddAdditionalShortcut,
                shape = RoundedCornerShape(8.dp),
                color = AppTheme.colors.primary.copy(alpha = 0.1f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        tint = AppTheme.colors.primary,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "단축어 추가",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AppTheme.colors.primary
                    )
                }
            }
        }

        OutlinedTextField(
            state = shortcutState,
            textStyle = inputTextStyle,
            placeholder = {
                Text(
                    text = "호출 단축어 (예: ABC)",
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 12.sp,
                    lineHeight = inputTextStyle.lineHeight
                )
            },
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = NoWhitespaceTransformation,
            isError = isShortcutDuplicate,
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer(),
            shape = RoundedCornerShape(12.dp),
            colors = appTextFieldColors()
        )

        // 추가 단축어 버튼을 눌렀을 때만 아래에 생성됨
        if (additionalShortcutEntries.isNotEmpty()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 2.dp)
            ) {
                additionalShortcutEntries.forEachIndexed { index, entry ->
                    key(entry.id) {
                        AdditionalShortcutInputRow(
                            index = index,
                            entry = entry,
                            shortcutState = shortcutState,
                            allEntries = additionalShortcutEntries,
                            existingShortcutsSet = existingShortcutsSet,
                            onRemove = { onRemoveAdditionalShortcut(entry.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SnippetContentSection(
    contentState: TextFieldState,
    contentScrollState: androidx.compose.foundation.ScrollState,
    currentPromptText: String,
    isSelectionPrompt: Boolean,
    clipboardGateway: ClipboardGateway,
    onContentChange: (String) -> Unit
) {
    val inputTextStyle = MaterialTheme.typography.bodyMedium

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "치환될 프롬프트 본문",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = AppTheme.colors.textPrimary
            )

            SnippetFormContentToolbar(
                currentPromptText = currentPromptText,
                isSelectionPrompt = isSelectionPrompt,
                clipboardGateway = clipboardGateway,
                onContentChange = { newText ->
                    contentState.setTextAndPlaceCursorAtEnd(newText)
                    onContentChange(newText)
                }
            )
        }

        OutlinedTextField(
            state = contentState,
            textStyle = inputTextStyle,
            placeholder = {
                Text(
                    text = "단축어를 치면 입력창에 들어갈 실제 문구를 입력하세요.",
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 12.sp,
                    lineHeight = inputTextStyle.lineHeight
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(SnippetContentInputFieldHeight)
                .graphicsLayer(),
            shape = RoundedCornerShape(12.dp),
            colors = appTextFieldColors(),
            lineLimits = TextFieldLineLimits.MultiLine(),
            scrollState = contentScrollState
        )
    }
}

@Composable
private fun SnippetFormFeedbackSlot(
    errorMessage: String,
    shortcutState: TextFieldState,
    additionalShortcutEntries: List<AdditionalShortcutFieldEntry>,
    existingShortcutsSet: Set<String>
) {
    val activeFeedbackMessage by remember(
        errorMessage,
        shortcutState,
        additionalShortcutEntries,
        existingShortcutsSet
    ) {
        derivedStateOf {
            if (errorMessage.isNotBlank()) {
                return@derivedStateOf errorMessage
            }
            val currentShortcut = shortcutState.text.toString().trim()
            if (currentShortcut.isNotEmpty() && existingShortcutsSet.contains(currentShortcut.lowercase())) {
                return@derivedStateOf "이미 등록된 단축어입니다. 다른 단축어를 입력해 주세요."
            }
            for (index in additionalShortcutEntries.indices) {
                val trimmedAlias = additionalShortcutEntries[index].state.text.toString().trim()
                if (trimmedAlias.isEmpty()) continue
                if (trimmedAlias.equals(currentShortcut, ignoreCase = true)) {
                    return@derivedStateOf "메인 단축어와 중복됩니다."
                }
                if (existingShortcutsSet.contains(trimmedAlias.lowercase())) {
                    return@derivedStateOf "'$trimmedAlias'은(는) 이미 등록된 단축어입니다."
                }
                val hasSelfDup = additionalShortcutEntries.indices.any { otherIdx ->
                    otherIdx != index &&
                        additionalShortcutEntries[otherIdx].state.text.toString().trim()
                            .equals(trimmedAlias, ignoreCase = true)
                }
                if (hasSelfDup) {
                    return@derivedStateOf "추가 단축어 목록 내에 중복된 단어가 있습니다."
                }
            }
            ""
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(18.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (activeFeedbackMessage.isNotBlank()) {
            Text(
                text = activeFeedbackMessage,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AdditionalShortcutInputRow(
    index: Int,
    entry: AdditionalShortcutFieldEntry,
    shortcutState: TextFieldState,
    allEntries: List<AdditionalShortcutFieldEntry>,
    existingShortcutsSet: Set<String>,
    onRemove: () -> Unit
) {
    val inputTextStyle = MaterialTheme.typography.bodyMedium
    val hasError by remember(entry, shortcutState, allEntries, existingShortcutsSet) {
        derivedStateOf {
            val trimmedAlias = entry.state.text.toString().trim()
            if (trimmedAlias.isEmpty()) {
                false
            } else {
                val mainShortcut = shortcutState.text.toString().trim()
                val isSelfDuplicate = trimmedAlias.equals(mainShortcut, ignoreCase = true) ||
                    allEntries.any { other ->
                        other.id != entry.id &&
                            other.state.text.toString().trim().equals(trimmedAlias, ignoreCase = true)
                    }
                val isExistingDuplicate = existingShortcutsSet.contains(trimmedAlias.lowercase())
                isSelfDuplicate || isExistingDuplicate
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        OutlinedTextField(
            state = entry.state,
            textStyle = inputTextStyle,
            placeholder = {
                Text(
                    text = "추가 단축어 ${index + 1} (예: 가나다)",
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 12.sp,
                    lineHeight = inputTextStyle.lineHeight
                )
            },
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = NoWhitespaceTransformation,
            isError = hasError,
            modifier = Modifier
                .weight(1f)
                .graphicsLayer(),
            shape = RoundedCornerShape(12.dp),
            colors = appTextFieldColors()
        )

        IconButton(
            onClick = onRemove,
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "추가 단축어 삭제",
                tint = AppTheme.colors.textSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
