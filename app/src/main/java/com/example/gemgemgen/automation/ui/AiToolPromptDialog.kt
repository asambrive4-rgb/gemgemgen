// 역할: 변주 프롬프트와 CoT 디버깅 프롬프트를 상단 세그먼트 탭으로 전환하며 한 번에 영구 편집하는 통합 설정 다이얼로그를 제공합니다.
package com.example.gemgemgen.automation.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gemgemgen.automation.domain.CotDebugPromptConfig
import com.example.gemgemgen.automation.domain.VariationPromptConfig
import com.example.gemgemgen.core.android.rememberClipboardGateway
import com.example.gemgemgen.ui.rememberSyncedTextFieldState
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuActionChip
import com.example.gemgemgen.ui.theme.NeuConfigDialogFrame
import com.example.gemgemgen.ui.theme.NeuInsetBed
import com.example.gemgemgen.ui.theme.NeuSegmentedTabBar
import com.example.gemgemgen.ui.theme.appTextFieldColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AiToolPromptTab(val label: String) {
    VARIATION("변주"),
    COT_DEBUG("CoT 디버깅")
}

@Composable
fun AiToolPromptDialog(
    variationConfig: VariationPromptConfig,
    cotDebugConfig: CotDebugPromptConfig,
    initialTab: AiToolPromptTab = AiToolPromptTab.VARIATION,
    onSave: (VariationPromptConfig, CotDebugPromptConfig) -> Unit,
    onDismiss: () -> Unit
) {
    val clipboardGateway = rememberClipboardGateway()
    val scope = rememberCoroutineScope()
    var activeTab by remember(initialTab) { mutableStateOf(initialTab) }
    var variationText by remember(variationConfig.prompt) { mutableStateOf(variationConfig.prompt) }
    var cotDebugText by remember(cotDebugConfig.prompt) { mutableStateOf(cotDebugConfig.prompt) }

    val subtitle = when (activeTab) {
        AiToolPromptTab.VARIATION ->
            "변주 실행 시 Gemini 채팅방에 붙여넣을 프롬프트를 설정합니다. (영구 보관)"
        AiToolPromptTab.COT_DEBUG ->
            "CoT 디버깅 시 사고 단계를 {{COT}} 위치에 넣어 현재 Gemini 채팅창에 붙여넣습니다. ({{COT}} 미포함 시 본문 끝에 자동 추가 · 영구 보관)"
    }

    NeuConfigDialogFrame(
        title = "AI 도구 프롬프트 설정",
        subtitle = subtitle,
        onSave = {
            onSave(
                VariationPromptConfig(prompt = variationText),
                CotDebugPromptConfig(prompt = cotDebugText)
            )
        },
        onDismiss = onDismiss,
        confirmEnabled = cotDebugText.isNotBlank()
    ) {
        NeuSegmentedTabBar(
            items = listOf(AiToolPromptTab.VARIATION, AiToolPromptTab.COT_DEBUG),
            selectedItem = activeTab,
            onItemSelected = { activeTab = it },
            itemLabel = { it.label },
            height = 36.dp,
            shape = RoundedCornerShape(12.dp),
            pillShape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(4.dp),
            tabSpacing = 6.dp
        )

        NeuInsetBed(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        NeuActionChip(
                            text = "기본값",
                            icon = Icons.Default.RestartAlt,
                            onClick = {
                                when (activeTab) {
                                    AiToolPromptTab.VARIATION ->
                                        variationText = VariationPromptConfig.DEFAULT_VARIATION_PROMPT
                                    AiToolPromptTab.COT_DEBUG ->
                                        cotDebugText = CotDebugPromptConfig.DEFAULT_COT_DEBUG_PROMPT
                                }
                            }
                        )
                        NeuActionChip(
                            text = "가져오기",
                            icon = Icons.Default.ContentPaste,
                            onClick = {
                                val targetTab = activeTab
                                scope.launch {
                                    val clip = withContext(Dispatchers.IO) {
                                        clipboardGateway.readText()
                                    }
                                    if (clip.isNotBlank()) {
                                        when (targetTab) {
                                            AiToolPromptTab.VARIATION -> variationText = clip
                                            AiToolPromptTab.COT_DEBUG -> cotDebugText = clip
                                        }
                                    }
                                }
                            }
                        )
                    }
                }

                AnimatedContent(
                    targetState = activeTab,
                    transitionSpec = { (fadeIn() togetherWith fadeOut()).using(null) },
                    label = "AiToolPromptEditorCrossfade"
                ) { tab ->
                    val textValue = when (tab) {
                        AiToolPromptTab.VARIATION -> variationText
                        AiToolPromptTab.COT_DEBUG -> cotDebugText
                    }
                    val placeholderText = when (tab) {
                        AiToolPromptTab.VARIATION ->
                            "Gemini에 입력될 변주 생성 프롬프트를 입력하세요."
                        AiToolPromptTab.COT_DEBUG ->
                            "현재 Gemini 채팅방에 붙여넣을 CoT 디버깅 재질문 지침을 입력하세요."
                    }
                    val promptState = rememberSyncedTextFieldState(
                        value = textValue,
                        onValueChange = { newText ->
                            when (tab) {
                                AiToolPromptTab.VARIATION -> variationText = newText
                                AiToolPromptTab.COT_DEBUG -> cotDebugText = newText
                            }
                        },
                        resetKey = tab
                    )
                    val editorScrollState = rememberScrollState()

                    OutlinedTextField(
                        state = promptState,
                        placeholder = {
                            Text(
                                text = placeholderText,
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 18.sp,
                                color = AppTheme.colors.textSecondary.copy(alpha = 0.6f)
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(210.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = appTextFieldColors(),
                        lineLimits = TextFieldLineLimits.MultiLine(),
                        scrollState = editorScrollState,
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            color = AppTheme.colors.textPrimary,
                            lineHeight = 18.sp
                        )
                    )
                }
            }
        }
    }
}
