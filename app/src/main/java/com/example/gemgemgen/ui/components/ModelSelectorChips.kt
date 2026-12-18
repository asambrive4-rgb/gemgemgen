// 역할: Gemini 및 Grok 프로바이더 세그먼트 탭과 현대화된 모델 선택 리스트, 요약 라벨을 제공하는 공통 UI 컴포넌트입니다.
package com.example.gemgemgen.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gemgemgen.core.credential.domain.AiModelOption
import com.example.gemgemgen.core.credential.domain.AnalysisProvider
import com.example.gemgemgen.core.credential.domain.SUPPORTED_GEMINI_MODELS
import com.example.gemgemgen.core.credential.domain.SUPPORTED_GROK_MODELS
import com.example.gemgemgen.core.credential.domain.normalizeLegacyModelId
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuSegmentedTabBar

/**
 * Gemini 및 Grok 프로바이더 세그먼트 탭과 선택 가능한 모델 옵션 카드를 표시하는 공통 Composable입니다.
 */
@Composable
fun ModelSelectorChips(
    selectedProvider: AnalysisProvider,
    selectedModelId: String,
    onSelectProvider: (AnalysisProvider) -> Unit,
    onSelectModel: (String) -> Unit,
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(6.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(6.dp)
) {
    val normalizedSelectedModelId = normalizeLegacyModelId(selectedModelId)
    val models = when (selectedProvider) {
        AnalysisProvider.GEMINI -> SUPPORTED_GEMINI_MODELS
        AnalysisProvider.GROK -> SUPPORTED_GROK_MODELS
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        NeuSegmentedTabBar(
            items = listOf(AnalysisProvider.GEMINI, AnalysisProvider.GROK),
            selectedItem = selectedProvider,
            onItemSelected = onSelectProvider,
            itemLabel = { provider ->
                when (provider) {
                    AnalysisProvider.GEMINI -> "Gemini"
                    AnalysisProvider.GROK -> "Grok"
                }
            },
            height = 38.dp
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = verticalArrangement
        ) {
            models.forEach { item ->
                val isItemSelected = normalizedSelectedModelId == item.modelId
                CompactModelOptionCard(
                    option = item,
                    selected = isItemSelected,
                    onClick = { onSelectModel(item.modelId) }
                )
            }
        }
    }
}

@Composable
private fun CompactModelOptionCard(
    option: AiModelOption,
    selected: Boolean,
    onClick: () -> Unit
) {
    val containerColor = if (selected) {
        AppTheme.colors.primary.copy(alpha = 0.11f)
    } else {
        AppTheme.colors.insetBed
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 46.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(containerColor)
            .clickable(onClick = onClick)
            .semantics {
                this.selected = selected
                this.role = Role.Tab
            }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = option.label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) AppTheme.colors.primary else AppTheme.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!option.badge.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(
                                if (selected) {
                                    AppTheme.colors.primary
                                } else {
                                    AppTheme.colors.primary.copy(alpha = 0.12f)
                                }
                            )
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    ) {
                        Text(
                            text = option.badge,
                            fontSize = 10.sp,
                            lineHeight = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (selected) AppTheme.colors.onPrimary else AppTheme.colors.primary
                        )
                    }
                }
            }
            if (option.subtitle.isNotBlank()) {
                Text(
                    text = option.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = AppTheme.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (selected) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(AppTheme.colors.primary),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "선택됨",
                    tint = AppTheme.colors.onPrimary,
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    }
}

/**
 * 프로바이더와 모델 ID를 기반으로 화면 상단 1줄 요약 버튼 등에 표시할 짧은 라벨(예: "Gemini · 3.5 Lite", "Grok · 4.5")을 반환합니다.
 */
fun formatModelSummaryLabel(provider: AnalysisProvider, modelId: String): String {
    val normalizedModelId = normalizeLegacyModelId(modelId)
    val providerName = when (provider) {
        AnalysisProvider.GEMINI -> "Gemini"
        AnalysisProvider.GROK -> "Grok"
    }
    val modelLabel = when (provider) {
        AnalysisProvider.GEMINI -> {
            SUPPORTED_GEMINI_MODELS.firstOrNull { it.modelId == normalizedModelId }?.label ?: normalizedModelId
        }
        AnalysisProvider.GROK -> {
            val label = SUPPORTED_GROK_MODELS.firstOrNull { it.modelId == normalizedModelId }?.label ?: normalizedModelId
            if (label.startsWith("Grok ")) label.removePrefix("Grok ").trim() else label
        }
    }
    return "$providerName · $modelLabel"
}
