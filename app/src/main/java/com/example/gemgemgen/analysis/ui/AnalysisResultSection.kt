// 역할: 분석 화면 STEP 3의 추천 후보 카드(FREE_EDIT 변경점 하이라이트·자동화 이동 포함)와 TXT 생성 결과·파일 저장 섹션을 표시합니다.
package com.example.gemgemgen.analysis.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.example.gemgemgen.analysis.domain.AnalysisCategory
import com.example.gemgemgen.analysis.domain.AnalysisResultPresentation
import com.example.gemgemgen.ui.rememberSyncedTextFieldState
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuButton
import com.example.gemgemgen.ui.theme.NeuCard
import com.example.gemgemgen.ui.theme.NeuInsetBed
import com.example.gemgemgen.ui.theme.appTextFieldColors

@Composable
internal fun Step3ResultSectionCard(
    uiState: AnalysisUiState,
    onResultFileNameChange: (String) -> Unit,
    onApplyCandidate: (Int) -> Unit,
    onCopyCandidate: (Int) -> Unit,
    onRestoreOriginalPrompt: () -> Unit,
    onNavigateToAutomation: () -> Unit,
    onCopyResults: () -> Unit,
    onCopyDynamicPrompt: () -> Unit,
    onSaveResults: () -> Unit,
    onNavigateHistory: (Int) -> Unit
) {
    if (uiState.generatedCandidates.isEmpty()) return

    val historyCount = uiState.resultHistory.size
    val historyIndex = uiState.activeHistoryIndex

    when (uiState.resultPresentation) {
        AnalysisResultPresentation.CARDS -> {
            Step3CardsResultCard(
                candidates = uiState.generatedCandidates,
                originalTargetText = if (uiState.selectedCategory == AnalysisCategory.FREE_EDIT) {
                    uiState.targetSegment?.text.orEmpty()
                } else {
                    ""
                },
                selectedIndex = uiState.selectedCandidateIndex,
                canRestoreOriginal = uiState.hasAppliedCandidateToAutomation,
                enabled = !uiState.isBusy,
                historyCount = historyCount,
                historyIndex = historyIndex,
                canGoPrevHistory = uiState.canNavigatePreviousHistory,
                canGoNextHistory = uiState.canNavigateNextHistory,
                onNavigateHistory = onNavigateHistory,
                onApplyCandidate = onApplyCandidate,
                onCopyCandidate = onCopyCandidate,
                onRestoreOriginalPrompt = onRestoreOriginalPrompt,
                onNavigateToAutomation = onNavigateToAutomation,
                onCopyDynamicPrompt = onCopyDynamicPrompt
            )
        }
        AnalysisResultPresentation.TXT -> {
            Step3TxtResultCard(
                candidates = uiState.generatedCandidates,
                resultFileName = uiState.resultFileName,
                canCopyOrSave = uiState.canCopyOrSave,
                historyCount = historyCount,
                historyIndex = historyIndex,
                canGoPrevHistory = uiState.canNavigatePreviousHistory,
                canGoNextHistory = uiState.canNavigateNextHistory,
                onNavigateHistory = onNavigateHistory,
                onResultFileNameChange = onResultFileNameChange,
                onCopyResults = onCopyResults,
                onCopyDynamicPrompt = onCopyDynamicPrompt,
                onSaveResults = onSaveResults
            )
        }
        AnalysisResultPresentation.NONE -> Unit
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Step3CardsResultCard(
    candidates: List<String>,
    originalTargetText: String,
    selectedIndex: Int?,
    canRestoreOriginal: Boolean,
    enabled: Boolean,
    historyCount: Int,
    historyIndex: Int,
    canGoPrevHistory: Boolean,
    canGoNextHistory: Boolean,
    onNavigateHistory: (Int) -> Unit,
    onApplyCandidate: (Int) -> Unit,
    onCopyCandidate: (Int) -> Unit,
    onRestoreOriginalPrompt: () -> Unit,
    onNavigateToAutomation: () -> Unit,
    onCopyDynamicPrompt: () -> Unit
) {
    val diffHighlightBg = AppTheme.colors.primary.copy(alpha = 0.16f)
    val diffHighlightText = AppTheme.colors.primary

    NeuCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        elevation = 2.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StepBadgeHeader(
                stepNumber = "3",
                title = "추천 후보 ${candidates.size}",
                badgeColor = AppTheme.colors.accent,
                trailingContent = {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (historyCount > 1) {
                            HistoryPagerPill(
                                currentIndex = historyIndex,
                                totalCount = historyCount,
                                canGoPrev = canGoPrevHistory && enabled,
                                canGoNext = canGoNextHistory && enabled,
                                onPrev = { onNavigateHistory(-1) },
                                onNext = { onNavigateHistory(1) }
                            )
                        }
                        if (canRestoreOriginal) {
                            TossMiniBadgeButton(
                                text = "원본 되돌리기",
                                isHighlighted = false,
                                onClick = { if (enabled) onRestoreOriginalPrompt() }
                            )
                            TossMiniBadgeButton(
                                text = "자동화 이동",
                                isHighlighted = true,
                                onClick = { if (enabled) onNavigateToAutomation() }
                            )
                        }
                        TossMiniBadgeButton(
                            text = "다이나믹 복사",
                            isHighlighted = !canRestoreOriginal,
                            onClick = { if (enabled) onCopyDynamicPrompt() }
                        )
                    }
                }
            )

            candidates.forEachIndexed { index, candidate ->
                val selected = selectedIndex == index
                val itemBg = if (selected) {
                    AppTheme.colors.primary.copy(alpha = 0.12f)
                } else {
                    AppTheme.colors.insetBed
                }
                val numBadgeBg = if (selected) {
                    AppTheme.colors.primary
                } else {
                    AppTheme.colors.card
                }
                val numBadgeText = if (selected) {
                    AppTheme.colors.onPrimary
                } else {
                    AppTheme.colors.textSecondary
                }
                val renderedText = remember(originalTargetText, candidate, diffHighlightBg, diffHighlightText) {
                    if (originalTargetText.isNotBlank() && originalTargetText != candidate) {
                        buildHighlightedDiffText(
                            original = originalTargetText,
                            candidate = candidate,
                            highlightBackground = diffHighlightBg,
                            highlightTextColor = diffHighlightText
                        )
                    } else {
                        AnnotatedString(candidate)
                    }
                }

                NeuInsetBed(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = enabled) { onApplyCandidate(index) },
                    shape = RoundedCornerShape(14.dp),
                    backgroundColor = itemBg
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(numBadgeBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${index + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = numBadgeText
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = renderedText,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = AppTheme.colors.textPrimary
                            )
                            if (selected) {
                                Text(
                                    text = "✓ 자동화 탭에 적용됨",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = AppTheme.colors.primary
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(AppTheme.colors.card)
                                .clickable(enabled = enabled) { onCopyCandidate(index) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "복사",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = AppTheme.colors.textSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 원문과 후보의 공통 접두/접미를 제외한 변경 구간을 시각적으로 강조한다. */
internal fun buildHighlightedDiffText(
    original: String,
    candidate: String,
    highlightBackground: Color,
    highlightTextColor: Color
): AnnotatedString {
    var prefix = 0
    val minLen = minOf(original.length, candidate.length)
    while (prefix < minLen && original[prefix] == candidate[prefix]) {
        prefix++
    }
    var suffix = 0
    while (suffix < (minLen - prefix) &&
        original[original.length - 1 - suffix] == candidate[candidate.length - 1 - suffix]
    ) {
        suffix++
    }
    val changeStart = prefix
    val changeEnd = (candidate.length - suffix).coerceAtLeast(changeStart)
    if (changeStart >= changeEnd) return AnnotatedString(candidate)

    return buildAnnotatedString {
        if (changeStart > 0) {
            append(candidate.substring(0, changeStart))
        }
        withStyle(
            SpanStyle(
                background = highlightBackground,
                color = highlightTextColor,
                fontWeight = FontWeight.SemiBold
            )
        ) {
            append(candidate.substring(changeStart, changeEnd))
        }
        if (changeEnd < candidate.length) {
            append(candidate.substring(changeEnd))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Step3TxtResultCard(
    candidates: List<String>,
    resultFileName: String,
    canCopyOrSave: Boolean,
    historyCount: Int,
    historyIndex: Int,
    canGoPrevHistory: Boolean,
    canGoNextHistory: Boolean,
    onNavigateHistory: (Int) -> Unit,
    onResultFileNameChange: (String) -> Unit,
    onCopyResults: () -> Unit,
    onCopyDynamicPrompt: () -> Unit,
    onSaveResults: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val joinedCandidates = remember(candidates) { candidates.joinToString(separator = "\n") }
    val fileNameState = rememberSyncedTextFieldState(
        value = resultFileName,
        onValueChange = onResultFileNameChange
    )

    NeuCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        elevation = 2.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            StepBadgeHeader(
                stepNumber = "3",
                title = "TXT 생성 결과 ${candidates.size}줄",
                badgeColor = AppTheme.colors.accent,
                trailingContent = {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (historyCount > 1) {
                            HistoryPagerPill(
                                currentIndex = historyIndex,
                                totalCount = historyCount,
                                canGoPrev = canGoPrevHistory,
                                canGoNext = canGoNextHistory,
                                onPrev = { onNavigateHistory(-1) },
                                onNext = { onNavigateHistory(1) }
                            )
                        }
                        TossMiniBadgeButton(
                            text = "다이나믹 복사",
                            isHighlighted = false,
                            onClick = { if (canCopyOrSave) onCopyDynamicPrompt() }
                        )
                        TossMiniBadgeButton(
                            text = "전체 복사",
                            isHighlighted = true,
                            onClick = { if (canCopyOrSave) onCopyResults() }
                        )
                    }
                }
            )

            NeuInsetBed(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text(
                    text = joinedCandidates,
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = AppTheme.colors.textPrimary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    state = fileNameState,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    colors = appTextFieldColors(),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    onKeyboardAction = { focusManager.clearFocus(force = true) },
                    placeholder = { Text("파일명 (예: 여성의상.txt)") }
                )

                NeuButton(
                    onClick = onSaveResults,
                    enabled = canCopyOrSave,
                    isPrimary = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.height(52.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp)
                ) {
                    Text(
                        text = "파일 저장",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryPagerPill(
    currentIndex: Int,
    totalCount: Int,
    canGoPrev: Boolean,
    canGoNext: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(AppTheme.colors.insetBed)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Icon(
            imageVector = Icons.Default.ChevronLeft,
            contentDescription = "이전 결과",
            tint = if (canGoPrev) AppTheme.colors.textPrimary else AppTheme.colors.textSecondary.copy(alpha = 0.35f),
            modifier = Modifier
                .size(20.dp)
                .clip(RoundedCornerShape(999.dp))
                .clickable(enabled = canGoPrev, onClick = onPrev)
        )
        Text(
            text = "${currentIndex + 1}/$totalCount",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = AppTheme.colors.textSecondary
        )
        Icon(
            imageVector = Icons.Default.ChevronRight,
            contentDescription = "다음 결과",
            tint = if (canGoNext) AppTheme.colors.textPrimary else AppTheme.colors.textSecondary.copy(alpha = 0.35f),
            modifier = Modifier
                .size(20.dp)
                .clip(RoundedCornerShape(999.dp))
                .clickable(enabled = canGoNext, onClick = onNext)
        )
    }
}
