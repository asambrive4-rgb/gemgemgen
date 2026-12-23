// 역할: 분석 화면 상단의 현대화된 2열 모델 엔진 카드(마스킹·생성), 인증 상태 바 및 토스 스타일 모달 모델 선택기를 제공합니다.
package com.example.gemgemgen.analysis.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gemgemgen.core.credential.domain.AiModelOption
import com.example.gemgemgen.core.credential.domain.AnalysisModelRole
import com.example.gemgemgen.core.credential.domain.AnalysisProvider
import com.example.gemgemgen.core.credential.domain.SUPPORTED_GEMINI_MODELS
import com.example.gemgemgen.core.credential.domain.SUPPORTED_GROK_MODELS
import com.example.gemgemgen.core.credential.domain.normalizeLegacyModelId
import com.example.gemgemgen.ui.components.formatModelSummaryLabel
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuCard
import com.example.gemgemgen.ui.theme.NeuModalDialogFrame
import com.example.gemgemgen.ui.theme.NeuSegmentedTabBar

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UnifiedEnginePillHeader(
    uiState: AnalysisUiState,
    onRoleEngineSelected: (AnalysisModelRole, AnalysisProvider, String) -> Unit,
    onShowKeyDialog: () -> Unit,
    onStartGrokLogin: () -> Unit,
    onRequestLogoutGrok: () -> Unit
) {
    var activePickerRole by remember { mutableStateOf<AnalysisModelRole?>(null) }
    val credentialsReady = uiState.hasMaskingCredential && uiState.hasGenerationCredential
    var isExpanded by remember { mutableStateOf(false) }
    val showExpanded = !credentialsReady || isExpanded

    NeuCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        elevation = 2.dp
    ) {
        AnimatedContent(
            targetState = showExpanded,
            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
            label = "engine_header_mode"
        ) { expanded ->
            if (!expanded) {
                CompactEngineSummaryBar(
                    uiState = uiState,
                    onClick = { isExpanded = true }
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        EngineRoleTile(
                            roleTitle = "자동 마스킹",
                            provider = uiState.maskingProvider,
                            modelLabel = formatCompactModelName(uiState.maskingProvider, uiState.maskingModel),
                            isActive = activePickerRole == AnalysisModelRole.MASKING,
                            onClick = { activePickerRole = AnalysisModelRole.MASKING },
                            modifier = Modifier.weight(1f)
                        )
                        EngineRoleTile(
                            roleTitle = "변주 생성",
                            provider = uiState.generationProvider,
                            modelLabel = formatCompactModelName(uiState.generationProvider, uiState.generationModel),
                            isActive = activePickerRole == AnalysisModelRole.GENERATION,
                            onClick = { activePickerRole = AnalysisModelRole.GENERATION },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (uiState.usesGemini || uiState.usesGrok) {
                            FlowRow(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (uiState.usesGemini) {
                                    val hasActiveKey = uiState.geminiKeyPreview.isNotBlank()
                                    EngineCredentialStatusPill(
                                        text = if (hasActiveKey) "Gemini 키 활성" else "Gemini 키 등록 필요",
                                        isReady = hasActiveKey,
                                        onClick = onShowKeyDialog
                                    )
                                }
                                if (uiState.usesGrok) {
                                    if (uiState.isGrokLoggedIn) {
                                        val grokLabel = uiState.grokRemainingPercent?.let { "Grok 잔여 ${it}%" } ?: "Grok 연동됨"
                                        EngineCredentialStatusPill(
                                            text = grokLabel,
                                            isReady = true,
                                            onClick = onRequestLogoutGrok
                                        )
                                    } else {
                                        EngineCredentialStatusPill(
                                            text = "Grok 로그인 필요",
                                            isReady = false,
                                            onClick = onStartGrokLogin
                                        )
                                    }
                                }
                            }
                        }
                        if (credentialsReady) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { isExpanded = false }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "접기",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = AppTheme.colors.textSecondary
                                )
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowUp,
                                    contentDescription = "엔진 설정 접기",
                                    tint = AppTheme.colors.textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val pickerRole = activePickerRole
    if (pickerRole != null) {
        val isMasking = pickerRole == AnalysisModelRole.MASKING
        AnalysisModelPickerModal(
            roleTitle = if (isMasking) "자동 마스킹 엔진" else "변주 생성 엔진",
            roleDescription = if (isMasking) {
                "원문에서 수정할 구간을 정확히 찾아냅니다."
            } else {
                "선택한 방향으로 새로운 프롬프트 후보를 만듭니다."
            },
            selectedProvider = if (isMasking) uiState.maskingProvider else uiState.generationProvider,
            selectedModelId = if (isMasking) uiState.maskingModel else uiState.generationModel,
            geminiKeyPreview = uiState.geminiKeyPreview,
            isGrokLoggedIn = uiState.isGrokLoggedIn,
            grokAccountPreview = uiState.grokAccountPreview,
            onSelect = { provider, modelId ->
                onRoleEngineSelected(pickerRole, provider, modelId)
                activePickerRole = null
            },
            onOpenKeyDialog = {
                activePickerRole = null
                onShowKeyDialog()
            },
            onStartGrokLogin = {
                activePickerRole = null
                onStartGrokLogin()
            },
            onDismiss = { activePickerRole = null }
        )
    }
}

@Composable
private fun CompactEngineSummaryBar(
    uiState: AnalysisUiState,
    onClick: () -> Unit
) {
    val maskingLabel = formatCompactModelName(uiState.maskingProvider, uiState.maskingModel)
    val generationLabel = formatCompactModelName(uiState.generationProvider, uiState.generationModel)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 44.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(AppTheme.colors.primary)
            )
            Text(
                text = "$maskingLabel → $generationLabel",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = AppTheme.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (uiState.usesGrok && uiState.isGrokLoggedIn && uiState.grokRemainingPercent != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(AppTheme.colors.insetBed)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "${uiState.grokRemainingPercent}%",
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = AppTheme.colors.textSecondary,
                        maxLines = 1
                    )
                }
            }
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = "엔진 설정 펼치기",
                tint = AppTheme.colors.textSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun EngineRoleTile(
    roleTitle: String,
    provider: AnalysisProvider,
    modelLabel: String,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor = if (isActive) {
        AppTheme.colors.primary.copy(alpha = 0.12f)
    } else {
        AppTheme.colors.insetBed
    }
    val providerName = when (provider) {
        AnalysisProvider.GEMINI -> "Gemini"
        AnalysisProvider.GROK -> "Grok"
    }
    val providerTint = when (provider) {
        AnalysisProvider.GEMINI -> AppTheme.colors.primary
        AnalysisProvider.GROK -> AppTheme.colors.accent
    }

    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 56.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bgColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = roleTitle,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = AppTheme.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(providerTint.copy(alpha = 0.12f))
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            ) {
                Text(
                    text = providerName,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = providerTint,
                    maxLines = 1
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = modelLabel,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = if (isActive) AppTheme.colors.primary else AppTheme.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = "엔진 변경",
                tint = if (isActive) AppTheme.colors.primary else AppTheme.colors.textSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun EngineCredentialStatusPill(
    text: String,
    isReady: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dotColor = if (isReady) AppTheme.colors.primary else AppTheme.colors.warning
    val bgColor = if (isReady) {
        AppTheme.colors.insetBed
    } else {
        AppTheme.colors.warningContainer
    }
    val textColor = if (isReady) {
        AppTheme.colors.textSecondary
    } else {
        AppTheme.colors.onWarningContainer
    }

    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 32.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun AnalysisModelPickerModal(
    roleTitle: String,
    roleDescription: String,
    selectedProvider: AnalysisProvider,
    selectedModelId: String,
    geminiKeyPreview: String,
    isGrokLoggedIn: Boolean,
    grokAccountPreview: String,
    onSelect: (AnalysisProvider, String) -> Unit,
    onOpenKeyDialog: () -> Unit,
    onStartGrokLogin: () -> Unit,
    onDismiss: () -> Unit
) {
    var viewingProvider by remember(selectedProvider) { mutableStateOf(selectedProvider) }
    val normalizedSelectedModelId = remember(selectedModelId) { normalizeLegacyModelId(selectedModelId) }

    NeuModalDialogFrame(
        onDismiss = onDismiss,
        widthFraction = 0.94f
    ) {
        // 상단 타이틀 + 닫기 버튼
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = roleTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = AppTheme.colors.textPrimary
                )
                Text(
                    text = roleDescription,
                    style = MaterialTheme.typography.bodySmall,
                    color = AppTheme.colors.textSecondary
                )
            }
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(AppTheme.colors.insetBed)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "닫기",
                    tint = AppTheme.colors.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        // 프로바이더 세그먼트 탭바
        NeuSegmentedTabBar(
            items = listOf(AnalysisProvider.GEMINI, AnalysisProvider.GROK),
            selectedItem = viewingProvider,
            onItemSelected = { viewingProvider = it },
            itemLabel = { provider ->
                when (provider) {
                    AnalysisProvider.GEMINI -> "Gemini"
                    AnalysisProvider.GROK -> "Grok"
                }
            },
            height = 40.dp
        )

        // 모델 리스트 (좁은 화면 대응 스크롤)
        AnimatedContent(
            targetState = viewingProvider,
            transitionSpec = {
                fadeIn(animationSpec = tween(150)) togetherWith fadeOut(animationSpec = tween(120))
            },
            label = "ModelPickerProviderSwitch"
        ) { provider ->
            val models = when (provider) {
                AnalysisProvider.GEMINI -> SUPPORTED_GEMINI_MODELS
                AnalysisProvider.GROK -> SUPPORTED_GROK_MODELS
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                models.forEach { option ->
                    val isSelected = selectedProvider == provider && normalizedSelectedModelId == option.modelId
                    ModelPickerOptionRow(
                        option = option,
                        isSelected = isSelected,
                        onClick = { onSelect(provider, option.modelId) }
                    )
                }
            }
        }

        // 하단 인증 상태 안내 / 빠른 연결
        when (viewingProvider) {
            AnalysisProvider.GEMINI -> {
                if (geminiKeyPreview.isBlank()) {
                    PickerCredentialActionBanner(
                        text = "Gemini API 키가 아직 없어요 · 지금 등록하기",
                        isWarning = true,
                        onClick = onOpenKeyDialog
                    )
                } else {
                    PickerCredentialActionBanner(
                        text = "활성 Gemini 키: $geminiKeyPreview · 변경",
                        isWarning = false,
                        onClick = onOpenKeyDialog
                    )
                }
            }
            AnalysisProvider.GROK -> {
                if (!isGrokLoggedIn) {
                    PickerCredentialActionBanner(
                        text = "Grok 로그인이 필요해요 · 지금 연결하기",
                        isWarning = true,
                        onClick = onStartGrokLogin
                    )
                } else if (grokAccountPreview.isNotBlank()) {
                    Text(
                        text = "연결됨 · $grokAccountPreview",
                        style = MaterialTheme.typography.labelSmall,
                        color = AppTheme.colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelPickerOptionRow(
    option: AiModelOption,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val containerColor = if (isSelected) {
        AppTheme.colors.primary.copy(alpha = 0.11f)
    } else {
        AppTheme.colors.insetBed
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(containerColor)
            .clickable(onClick = onClick)
            .semantics {
                this.selected = isSelected
                this.role = Role.RadioButton
            }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = option.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (isSelected) AppTheme.colors.primary else AppTheme.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!option.badge.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (isSelected) {
                                    AppTheme.colors.primary
                                } else {
                                    AppTheme.colors.primary.copy(alpha = 0.12f)
                                }
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = option.badge,
                            fontSize = 10.sp,
                            lineHeight = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isSelected) AppTheme.colors.onPrimary else AppTheme.colors.primary
                        )
                    }
                }
            }
            if (option.subtitle.isNotBlank()) {
                Text(
                    text = option.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = AppTheme.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (isSelected) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(AppTheme.colors.primary),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "선택됨",
                    tint = AppTheme.colors.onPrimary,
                    modifier = Modifier.size(14.dp)
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(AppTheme.colors.card.copy(alpha = 0.7f))
            )
        }
    }
}

@Composable
private fun PickerCredentialActionBanner(
    text: String,
    isWarning: Boolean,
    onClick: () -> Unit
) {
    val bgColor = if (isWarning) AppTheme.colors.warningContainer else AppTheme.colors.insetBed
    val textColor = if (isWarning) AppTheme.colors.onWarningContainer else AppTheme.colors.textSecondary
    val dotColor: Color = if (isWarning) AppTheme.colors.warning else AppTheme.colors.primary

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun formatCompactModelName(provider: AnalysisProvider, modelId: String): String {
    val summary = formatModelSummaryLabel(provider, modelId)
    return summary.substringAfter("· ").trim().ifBlank { summary }
}

@Composable
internal fun TossMiniBadgeButton(
    text: String,
    isHighlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor = if (isHighlighted) {
        AppTheme.colors.primary.copy(alpha = 0.12f)
    } else {
        AppTheme.colors.insetBed
    }
    val contentColor = if (isHighlighted) {
        AppTheme.colors.primary
    } else {
        AppTheme.colors.textSecondary
    }
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = contentColor,
            maxLines = 1
        )
    }
}
