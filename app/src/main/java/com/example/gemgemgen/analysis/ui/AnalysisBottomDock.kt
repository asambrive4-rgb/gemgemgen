// 역할: 분석 화면 하단의 플로팅 액션 독(초기화·TXT 분할 생성·카드 생성·중지)과 상태 배너를 표시합니다.
package com.example.gemgemgen.analysis.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gemgemgen.analysis.domain.AnalysisCategory
import com.example.gemgemgen.analysis.domain.AnalysisGenerationCountPolicy
import com.example.gemgemgen.analysis.domain.AnalysisStartBlockReason
import com.example.gemgemgen.analysis.domain.AnalysisStatus
import com.example.gemgemgen.analysis.domain.AnalysisTxtCountPolicy
import com.example.gemgemgen.core.credential.domain.AnalysisProvider
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuButton
import com.example.gemgemgen.ui.theme.NeuCard
import kotlinx.coroutines.flow.distinctUntilChanged

private val DockButtonHeight = 46.dp

@Composable
internal fun FloatingBottomActionDock(
    uiState: AnalysisUiState,
    isKeyboardVisible: Boolean,
    onTxtCountChange: (Int) -> Unit,
    onGenerate: () -> Unit,
    onGenerateTxt: () -> Unit,
    onCancelWork: () -> Unit,
    onRequestResetSession: () -> Unit,
    onShowKeyDialog: () -> Unit,
    onStartGrokLogin: () -> Unit,
    onDismissBanner: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (!isKeyboardVisible && !uiState.isBusy) {
            StickyStatusBanner(
                uiState = uiState,
                onShowKeyDialog = onShowKeyDialog,
                onStartGrokLogin = onStartGrokLogin,
                onDismissBanner = onDismissBanner
            )
        }

        NeuCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            elevation = 6.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(DockButtonHeight)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (uiState.canResetSession) AppTheme.colors.insetBed
                            else AppTheme.colors.insetBed.copy(alpha = 0.45f)
                        )
                        .clickable(
                            enabled = uiState.canResetSession,
                            onClick = onRequestResetSession
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.RestartAlt,
                        contentDescription = "분석 세션 비우기",
                        tint = if (uiState.canResetSession) {
                            AppTheme.colors.textSecondary
                        } else {
                            AppTheme.colors.textSecondary.copy(alpha = 0.35f)
                        },
                        modifier = Modifier.size(20.dp)
                    )
                }

                if (uiState.status == AnalysisStatus.GENERATING) {
                    NeuButton(
                        onClick = onCancelWork,
                        shape = RoundedCornerShape(14.dp),
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                        elevation = 2.dp,
                        modifier = Modifier
                            .weight(1f)
                            .height(DockButtonHeight)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onError
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Default.Stop,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "${uiState.message.ifBlank { "분석·생성 중..." }} · 중지",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    TossSplitTxtGenerateButton(
                        count = uiState.txtCount,
                        canGenerateTxt = uiState.canGenerateTxt,
                        isTxtUnsupported = uiState.selectedCategory == AnalysisCategory.FREE_EDIT,
                        onCountChange = onTxtCountChange,
                        onGenerateTxt = onGenerateTxt,
                        modifier = Modifier
                            .weight(1.15f)
                            .height(DockButtonHeight)
                    )

                    NeuButton(
                        onClick = onGenerate,
                        enabled = uiState.canGenerate,
                        isPrimary = true,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(DockButtonHeight)
                    ) {
                        Text(
                            text = "✨ 카드 생성 (${AnalysisGenerationCountPolicy.FIXED_COUNT})",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TossSplitTxtGenerateButton(
    count: Int,
    canGenerateTxt: Boolean,
    isTxtUnsupported: Boolean,
    onCountChange: (Int) -> Unit,
    onGenerateTxt: () -> Unit,
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    val countState = rememberTextFieldState(initialText = count.toString())
    var isFocused by remember { mutableStateOf(false) }
    val onCountChangeLatest by rememberUpdatedState(onCountChange)

    LaunchedEffect(count, isFocused) {
        val target = count.toString()
        if (!isFocused && !countState.text.contentEquals(target)) {
            countState.setTextAndPlaceCursorAtEnd(target)
        }
    }

    LaunchedEffect(countState) {
        snapshotFlow { countState.text.toString() }
            .distinctUntilChanged()
            .collect { input ->
                input.toIntOrNull()?.let { parsed ->
                    onCountChangeLatest(parsed)
                }
            }
    }

    val commitCount: () -> Unit = {
        val parsed = countState.text.toString().toIntOrNull()
        val coerced = AnalysisTxtCountPolicy.coerce(parsed ?: count)
        val coercedText = coerced.toString()
        if (!countState.text.contentEquals(coercedText)) {
            countState.setTextAndPlaceCursorAtEnd(coercedText)
        }
        onCountChangeLatest(coerced)
    }

    val countInputTransformation = remember {
        InputTransformation {
            for (i in length - 1 downTo 0) {
                if (!asCharSequence()[i].isDigit()) {
                    replace(i, i + 1, "")
                }
            }
            if (length > 3) {
                replace(3, length, "")
            }
        }
    }

    val containerBg = if (canGenerateTxt) {
        AppTheme.colors.primary.copy(alpha = 0.12f)
    } else {
        AppTheme.colors.insetBed.copy(alpha = 0.6f)
    }
    val activeTextColor = if (canGenerateTxt) {
        AppTheme.colors.primary
    } else {
        AppTheme.colors.textSecondary.copy(alpha = 0.45f)
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(containerBg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .width(54.dp)
                .fillMaxHeight()
                .padding(horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "개수",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                color = activeTextColor.copy(alpha = 0.8f),
                maxLines = 1
            )
            BasicTextField(
                state = countState,
                enabled = !isTxtUnsupported,
                inputTransformation = countInputTransformation,
                textStyle = TextStyle(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = activeTextColor,
                    textAlign = TextAlign.Center
                ),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done
                ),
                onKeyboardAction = {
                    commitCount()
                    focusManager.clearFocus(force = true)
                },
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(AppTheme.colors.primary),
                modifier = Modifier
                    .widthIn(min = 24.dp, max = 42.dp)
                    .onFocusChanged { focusState ->
                        val wasFocused = isFocused
                        isFocused = focusState.isFocused
                        if (wasFocused && !focusState.isFocused) {
                            commitCount()
                        }
                    }
            )
        }

        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight(0.6f)
                .background(AppTheme.colors.card.copy(alpha = 0.8f))
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clickable(enabled = canGenerateTxt, onClick = onGenerateTxt)
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (isTxtUnsupported) "TXT 미지원" else "TXT 생성",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.ExtraBold,
                color = activeTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StickyStatusBanner(
    uiState: AnalysisUiState,
    onShowKeyDialog: () -> Unit,
    onStartGrokLogin: () -> Unit,
    onDismissBanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bannerData = when {
        uiState.error.isNotBlank() -> {
            BannerData(
                text = uiState.error,
                icon = Icons.Default.ErrorOutline,
                bgColor = AppTheme.colors.errorContainer,
                textColor = AppTheme.colors.onErrorContainer,
                onClick = onDismissBanner,
                isDismissible = true
            )
        }
        uiState.warning.isNotBlank() -> {
            BannerData(
                text = uiState.warning,
                icon = Icons.Default.WarningAmber,
                bgColor = AppTheme.colors.warningContainer,
                textColor = AppTheme.colors.onWarningContainer,
                onClick = onDismissBanner,
                isDismissible = true
            )
        }
        uiState.preconditionHintMessage != null -> {
            val missingProvider = when (val reason = uiState.startBlockedReason) {
                is AnalysisStartBlockReason.MissingMaskingCredential -> reason.provider
                is AnalysisStartBlockReason.MissingGenerationCredential -> reason.provider
                else -> null
            }
            val (actionLabel, actionClick) = when (missingProvider) {
                AnalysisProvider.GEMINI -> "키 등록" to onShowKeyDialog
                AnalysisProvider.GROK -> "로그인" to onStartGrokLogin
                else -> null to null
            }
            BannerData(
                text = uiState.preconditionHintMessage!!,
                icon = Icons.Default.Info,
                bgColor = AppTheme.colors.card,
                textColor = AppTheme.colors.textSecondary,
                actionLabel = actionLabel,
                onClick = actionClick
            )
        }
        uiState.message.isNotBlank() -> {
            BannerData(
                text = uiState.message,
                icon = Icons.Default.CheckCircleOutline,
                bgColor = AppTheme.colors.card,
                textColor = AppTheme.colors.primary,
                onClick = onDismissBanner,
                isDismissible = true
            )
        }
        else -> null
    } ?: return

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bannerData.bgColor,
        shadowElevation = 2.dp,
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (bannerData.onClick != null) {
                    Modifier.clickable(onClick = bannerData.onClick)
                } else {
                    Modifier
                }
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = bannerData.icon,
                contentDescription = null,
                tint = bannerData.textColor,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = bannerData.text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = bannerData.textColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (bannerData.actionLabel != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    Text(
                        text = bannerData.actionLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = AppTheme.colors.primary
                    )
                    Icon(
                        imageVector = Icons.Default.ChevronRight,
                        contentDescription = null,
                        tint = AppTheme.colors.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            } else if (bannerData.isDismissible) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "배너 닫기",
                    tint = bannerData.textColor.copy(alpha = 0.7f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

private data class BannerData(
    val text: String,
    val icon: ImageVector,
    val bgColor: Color,
    val textColor: Color,
    val actionLabel: String? = null,
    val onClick: (() -> Unit)? = null,
    val isDismissible: Boolean = false
)
