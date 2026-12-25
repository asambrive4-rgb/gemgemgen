// 역할: 분석 화면의 루트 레이아웃(STEP 1 원문·마스킹·카테고리, STEP 2 변주 방향·힌트, 결과 자동 스크롤, 동적 키보드 여백)을 조율합니다.
package com.example.gemgemgen.analysis.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.gemgemgen.analysis.domain.AnalysisCategory
import com.example.gemgemgen.analysis.domain.AnalysisDirection
import com.example.gemgemgen.analysis.domain.AnalysisDirectionCatalog
import com.example.gemgemgen.analysis.domain.AnalysisTargetSegment
import com.example.gemgemgen.ui.AppMultilineTextField
import com.example.gemgemgen.ui.clearFocusOnOutsideTap
import com.example.gemgemgen.ui.rememberIsImeVisible
import com.example.gemgemgen.ui.rememberSyncedTextFieldState
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuCard
import com.example.gemgemgen.ui.theme.NeuInsetBed
import com.example.gemgemgen.ui.theme.NeuPillChip
import com.example.gemgemgen.ui.theme.appTextFieldColors

@Composable
internal fun AnalysisScreen(
    uiState: AnalysisUiState,
    sourcePromptState: TextFieldState,
    actions: AnalysisScreenActions,
    modifier: Modifier = Modifier
) {
    val isKeyboardVisible = rememberIsImeVisible()
    val scrollState = rememberScrollState()
    var resultSectionTopPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(uiState.generationSuccessEventId) {
        if (uiState.generationSuccessEventId > 0 && resultSectionTopPx > 0) {
            scrollState.animateScrollTo(resultSectionTopPx)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AppTheme.colors.canvas)
            .clearFocusOnOutsideTap { actions.onClearFocus() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            UnifiedEnginePillHeader(
                uiState = uiState,
                onRoleEngineSelected = { role, provider, modelId ->
                    actions.onRoleEngineSelected(role, provider, modelId)
                },
                onShowKeyDialog = { actions.showKeyDialog() },
                onStartGrokLogin = { actions.startGrokLogin() },
                onRequestLogoutGrok = { actions.requestLogoutGrok() }
            )

            Step1SourceAndMaskingCard(
                sourcePromptState = sourcePromptState,
                onSourcePromptChange = { actions.onSourcePromptChange(it) },
                onImportFromAutomation = { actions.importSourcePromptFromAutomation() },
                targetSegment = uiState.targetSegment,
                variationGoal = uiState.variationGoal,
                onClearTargetSegment = { actions.clearTargetSegment() },
                selectedCategory = uiState.selectedCategory,
                isBusy = uiState.isBusy,
                onCategorySelected = { actions.onCategorySelected(it) }
            )

            Step2DirectionsAndHintCard(
                directions = uiState.allDirections,
                selectedId = uiState.selectedDirectionId,
                hasUserDirections = uiState.userDirections.isNotEmpty(),
                onToggleDirection = { actions.toggleDirection(it) },
                onAddDirection = { actions.showAddDirectionDialog() },
                onRequestDeleteDirection = { actions.requestDeleteUserDirection(it) },
                customHint = uiState.customHint,
                onCustomHintChange = { actions.onCustomHintChange(it) }
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { coords ->
                        resultSectionTopPx = coords.positionInParent().y.toInt()
                    }
            ) {
                Step3ResultSectionCard(
                    uiState = uiState,
                    onResultFileNameChange = { actions.onResultFileNameChange(it) },
                    onApplyCandidate = { actions.applyCandidate(it) },
                    onCopyCandidate = { actions.copyCandidate(it) },
                    onRestoreOriginalPrompt = { actions.restoreOriginalPrompt() },
                    onNavigateToAutomation = { actions.onNavigateToAutomation() },
                    onCopyResults = { actions.copyGeneratedResults() },
                    onCopyDynamicPrompt = { actions.copyDynamicPrompt() },
                    onSaveResults = { actions.onSaveResults() },
                    onNavigateHistory = { actions.navigateResultHistory(it) }
                )
            }

            AnalysisBottomSpacer(isKeyboardVisible = isKeyboardVisible)
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            FloatingBottomActionDock(
                uiState = uiState,
                isKeyboardVisible = isKeyboardVisible,
                onTxtCountChange = { actions.onTxtCountChange(it) },
                onGenerate = { actions.generate() },
                onGenerateTxt = { actions.generateTxt() },
                onCancelWork = { actions.cancelActiveWork() },
                onRequestResetSession = { actions.requestResetSession() },
                onShowKeyDialog = { actions.showKeyDialog() },
                onStartGrokLogin = { actions.startGrokLogin() },
                onDismissBanner = { actions.dismissStatusBanner() }
            )
        }
    }

    val activeDialog = deriveActiveAnalysisDialog(uiState)
    if (activeDialog !is AnalysisDialogType.None) {
        AnalysisDialogHost(
            activeDialog = activeDialog,
            uiState = uiState,
            actions = actions
        )
    }
}

@Composable
private fun AnalysisBottomSpacer(isKeyboardVisible: Boolean) {
    Spacer(modifier = Modifier.height(if (isKeyboardVisible) 180.dp else 116.dp))
}

@Composable
internal fun StepBadgeHeader(
    stepNumber: String,
    title: String,
    badgeColor: Color = AppTheme.colors.primary,
    trailingContent: @Composable () -> Unit = {}
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(badgeColor),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stepNumber,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.ExtraBold,
                color = AppTheme.colors.textPrimary
            )
        }
        trailingContent()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Step1SourceAndMaskingCard(
    sourcePromptState: TextFieldState,
    onSourcePromptChange: (String) -> Unit,
    onImportFromAutomation: () -> Unit,
    targetSegment: AnalysisTargetSegment?,
    variationGoal: String,
    onClearTargetSegment: () -> Unit,
    selectedCategory: AnalysisCategory,
    isBusy: Boolean,
    onCategorySelected: (AnalysisCategory) -> Unit
) {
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
                stepNumber = "1",
                title = "원문 & 분석 타겟",
                trailingContent = {
                    TossMiniBadgeButton(
                        text = "자동화에서 가져오기",
                        isHighlighted = true,
                        onClick = onImportFromAutomation
                    )
                }
            )

            AppMultilineTextField(
                state = sourcePromptState,
                onValueChange = onSourcePromptChange,
                modifier = Modifier.fillMaxWidth(),
                minLines = 4,
                maxLines = 6,
                placeholder = "분석할 원본 프롬프트를 입력하거나 가져오세요."
            )

            InlineMaskingTargetBanner(
                targetSegment = targetSegment,
                variationGoal = variationGoal,
                selectedCategory = selectedCategory,
                onClearTargetSegment = onClearTargetSegment
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "무엇을 집중 변주할까요?",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = AppTheme.colors.textSecondary
                    )
                    Text(
                        text = selectedCategory.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = AppTheme.colors.primary
                    )
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AnalysisCategory.entries.forEach { category ->
                        NeuPillChip(
                            text = category.label,
                            selected = selectedCategory == category,
                            enabled = !isBusy,
                            shape = RoundedCornerShape(10.dp),
                            onClick = { onCategorySelected(category) },
                            modifier = Modifier.alpha(if (isBusy) 0.45f else 1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineMaskingTargetBanner(
    targetSegment: AnalysisTargetSegment?,
    variationGoal: String,
    selectedCategory: AnalysisCategory,
    onClearTargetSegment: () -> Unit
) {
    if (targetSegment != null) {
        NeuInsetBed(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            backgroundColor = AppTheme.colors.primary.copy(alpha = 0.10f)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "🎯 마스킹 타겟 구간",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = AppTheme.colors.primary
                    )
                    Text(
                        text = "\"${targetSegment.text}\"",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = AppTheme.colors.textPrimary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (variationGoal.isNotBlank()) {
                        Text(
                            text = "방향: $variationGoal",
                            style = MaterialTheme.typography.labelSmall,
                            color = AppTheme.colors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(AppTheme.colors.card)
                        .clickable(onClick = onClearTargetSegment)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "해제",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = AppTheme.colors.textSecondary
                    )
                }
            }
        }
    } else {
        NeuInsetBed(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "✨ 생성 시 [${selectedCategory.label}] 구간을 자동 감지해 마스킹합니다.",
                    style = MaterialTheme.typography.labelSmall,
                    color = AppTheme.colors.textSecondary
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Step2DirectionsAndHintCard(
    directions: List<AnalysisDirection>,
    selectedId: String?,
    hasUserDirections: Boolean,
    onToggleDirection: (String) -> Unit,
    onAddDirection: () -> Unit,
    onRequestDeleteDirection: (AnalysisDirection) -> Unit,
    customHint: String,
    onCustomHintChange: (String) -> Unit
) {
    val hintState = rememberSyncedTextFieldState(
        value = customHint,
        onValueChange = onCustomHintChange
    )
    val selectedTitle = directions.firstOrNull { it.id == selectedId }?.title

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
                stepNumber = "2",
                title = "변주 방향 & 요청사항",
                trailingContent = {
                    Text(
                        text = selectedTitle ?: "선택 안 함",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selectedTitle == null) AppTheme.colors.textSecondary else AppTheme.colors.primary
                    )
                }
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                directions.forEach { direction ->
                    val isSelected = direction.id == selectedId
                    val isUserChip = AnalysisDirectionCatalog.isUserDirection(direction.id)
                    TossDirectionChip(
                        text = direction.title,
                        selected = isSelected,
                        onClick = { onToggleDirection(direction.id) },
                        onLongClick = if (isUserChip) {
                            { onRequestDeleteDirection(direction) }
                        } else {
                            null
                        }
                    )
                }
                TossDirectionChip(
                    text = "+ 추가",
                    selected = false,
                    onClick = onAddDirection
                )
            }

            if (hasUserDirections) {
                Text(
                    text = "직접 만든 칩을 길게 누르면 삭제할 수 있어요.",
                    style = MaterialTheme.typography.labelSmall,
                    color = AppTheme.colors.textSecondary
                )
            }

            OutlinedTextField(
                state = hintState,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = appTextFieldColors(),
                inputTransformation = InputTransformation.maxLength(100),
                lineLimits = TextFieldLineLimits.MultiLine(
                    minHeightInLines = 1,
                    maxHeightInLines = 3
                ),
                placeholder = {
                    Text(
                        text = "💡 추가 요청사항 입력 (선택 · 예: 더 밝은 톤, 실크 소재 등)",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TossDirectionChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null
) {
    val bgColor = if (selected) {
        AppTheme.colors.primary.copy(alpha = 0.14f)
    } else {
        AppTheme.colors.insetBed
    }
    val textColor = if (selected) {
        AppTheme.colors.primary
    } else {
        AppTheme.colors.textSecondary
    }
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 32.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = if (selected) "✓ $text" else text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            color = textColor
        )
    }
}
