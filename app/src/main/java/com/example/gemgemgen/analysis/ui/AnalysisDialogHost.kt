// 역할: 분석 화면의 API 키 관리(표준 회색 알약 버튼 기반 수정·삭제), 인증, 알림 다이얼로그를 뉴모피즘 디자인과 단일 호스트로 통합 표시합니다.
package com.example.gemgemgen.analysis.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.gemgemgen.analysis.domain.AnalysisDirectionCatalog
import com.example.gemgemgen.ui.rememberSyncedTextFieldState
import com.example.gemgemgen.ui.theme.AppConfirmDialogContent
import com.example.gemgemgen.ui.theme.AppDialogHostShell
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuButton
import com.example.gemgemgen.ui.theme.NeuConfigDialogContent
import com.example.gemgemgen.ui.theme.NeuInsetBed
import com.example.gemgemgen.ui.theme.NeuPillButton
import com.example.gemgemgen.ui.theme.appTextFieldColors

sealed interface AnalysisDialogType {
    data object None : AnalysisDialogType
    data object KeyManagement : AnalysisDialogType
    data class EditKeyLabel(val originalLabel: String, val currentLabel: String) : AnalysisDialogType
    data class ConfirmDeleteApiKey(val label: String) : AnalysisDialogType
    data object ResetSession : AnalysisDialogType
    data class AddDirection(val errorMessage: String) : AnalysisDialogType
    data class ConfirmDeleteDirection(val title: String) : AnalysisDialogType
    data class Clarification(val question: String) : AnalysisDialogType
    data class Overwrite(val fileName: String) : AnalysisDialogType
    data class GrokLogin(
        val userCode: String,
        val verificationUri: String,
        val isPolling: Boolean
    ) : AnalysisDialogType
    data class ConfirmGrokLogout(val accountPreview: String) : AnalysisDialogType
}

fun deriveActiveAnalysisDialog(uiState: AnalysisUiState): AnalysisDialogType {
    return when {
        uiState.pendingDeleteApiKey != null ->
            AnalysisDialogType.ConfirmDeleteApiKey(uiState.pendingDeleteApiKey.label)
        uiState.editingApiKey != null ->
            AnalysisDialogType.EditKeyLabel(
                originalLabel = uiState.editingApiKey.label,
                currentLabel = uiState.editingKeyLabelInput
            )
        uiState.showKeyDialog ->
            AnalysisDialogType.KeyManagement
        uiState.showResetConfirmation ->
            AnalysisDialogType.ResetSession
        uiState.clarificationQuestion != null ->
            AnalysisDialogType.Clarification(uiState.clarificationQuestion)
        uiState.pendingDeleteDirection != null ->
            AnalysisDialogType.ConfirmDeleteDirection(uiState.pendingDeleteDirection.title)
        uiState.showAddDirectionDialog ->
            AnalysisDialogType.AddDirection(uiState.addDirectionError)
        uiState.pendingOverwriteFileName != null ->
            AnalysisDialogType.Overwrite(uiState.pendingOverwriteFileName)
        uiState.showGrokLogoutConfirmation ->
            AnalysisDialogType.ConfirmGrokLogout(uiState.grokAccountPreview)
        uiState.showGrokLoginDialog ->
            AnalysisDialogType.GrokLogin(
                userCode = uiState.grokLoginUserCode,
                verificationUri = uiState.grokLoginVerificationUri,
                isPolling = uiState.isGrokLoginPolling
            )
        else ->
            AnalysisDialogType.None
    }
}

@Composable
internal fun AnalysisDialogHost(
    activeDialog: AnalysisDialogType,
    uiState: AnalysisUiState,
    actions: AnalysisScreenActions
) {
    if (activeDialog is AnalysisDialogType.None) return

    val onDismissRequest: () -> Unit = {
        when (activeDialog) {
            AnalysisDialogType.None -> Unit
            AnalysisDialogType.KeyManagement -> actions.dismissKeyDialog()
            is AnalysisDialogType.EditKeyLabel -> actions.cancelEditingApiKey()
            is AnalysisDialogType.ConfirmDeleteApiKey -> actions.dismissDeleteApiKey()
            AnalysisDialogType.ResetSession -> actions.dismissResetSession()
            is AnalysisDialogType.AddDirection -> actions.dismissAddDirectionDialog()
            is AnalysisDialogType.ConfirmDeleteDirection -> actions.dismissDeleteUserDirection()
            is AnalysisDialogType.Clarification -> actions.dismissClarification()
            is AnalysisDialogType.Overwrite -> actions.dismissOverwrite()
            is AnalysisDialogType.GrokLogin -> actions.cancelGrokLogin()
            is AnalysisDialogType.ConfirmGrokLogout -> actions.dismissLogoutGrok()
        }
    }

    AppDialogHostShell(
        activeDialog = activeDialog,
        onDismissRequest = onDismissRequest,
        label = "AnalysisDialogHostCrossfade"
    ) { targetDialog ->
        when (targetDialog) {
            AnalysisDialogType.None -> Unit
            AnalysisDialogType.KeyManagement -> KeyManagementContent(uiState, actions)
            is AnalysisDialogType.EditKeyLabel -> EditKeyLabelContent(targetDialog, actions)
            is AnalysisDialogType.ConfirmDeleteApiKey -> AppConfirmDialogContent(
                title = "API 키 삭제",
                message = "'${targetDialog.label}' 키를 삭제할까요? 삭제 후에는 복구할 수 없습니다.",
                confirmLabel = "삭제",
                onConfirm = actions::confirmDeleteApiKey,
                onDismiss = actions::dismissDeleteApiKey
            )
            AnalysisDialogType.ResetSession -> AppConfirmDialogContent(
                title = "분석 세션 비우기",
                message = "원문, 카테고리, 마스킹, 생성 결과와 변주 조건이 모두 지워집니다. " +
                    "자동화 프롬프트와 계정 설정은 유지됩니다.",
                confirmLabel = "비우기",
                onConfirm = actions::confirmResetSession,
                onDismiss = actions::dismissResetSession
            )
            is AnalysisDialogType.AddDirection -> AddDirectionContent(targetDialog, actions)
            is AnalysisDialogType.ConfirmDeleteDirection -> AppConfirmDialogContent(
                title = "추천 방향 칩 삭제",
                message = "'${targetDialog.title}' 칩을 삭제할까요?",
                confirmLabel = "삭제",
                onConfirm = actions::confirmDeleteUserDirection,
                onDismiss = actions::dismissDeleteUserDirection
            )
            is AnalysisDialogType.Clarification -> ClarificationContent(targetDialog, actions)
            is AnalysisDialogType.Overwrite -> AppConfirmDialogContent(
                title = "같은 파일명이 있습니다",
                message = "${targetDialog.fileName} 파일을 덮어쓸까요? 다른 이름을 입력하려면 취소하고 파일명을 바꿔주세요.",
                confirmLabel = "덮어쓰기",
                dismissLabel = "다른 파일명 입력",
                onConfirm = actions::onConfirmOverwrite,
                onDismiss = actions::dismissOverwrite
            )
            is AnalysisDialogType.GrokLogin -> GrokLoginContent(targetDialog, actions)
            is AnalysisDialogType.ConfirmGrokLogout -> AppConfirmDialogContent(
                title = "Grok 로그아웃",
                message = if (targetDialog.accountPreview.isNotBlank()) {
                    "${targetDialog.accountPreview} 계정에서 로그아웃할까요?"
                } else {
                    "현재 연동된 Grok 계정에서 로그아웃할까요?"
                },
                confirmLabel = "로그아웃",
                onConfirm = actions::confirmLogoutGrok,
                onDismiss = actions::dismissLogoutGrok
            )
        }
    }
}

private val PasswordMaskOutputTransformation = OutputTransformation {
    if (length > 0) {
        replace(0, length, "\u2022".repeat(length))
    }
}

@Composable
private fun KeyManagementContent(
    uiState: AnalysisUiState,
    actions: AnalysisScreenActions
) {
    val focusManager = LocalFocusManager.current
    val keyLabelState = rememberSyncedTextFieldState(
        value = uiState.keyLabelInput,
        onValueChange = actions::onKeyLabelChange
    )
    val keyValueState = rememberSyncedTextFieldState(
        value = uiState.keyValueInput,
        onValueChange = actions::onKeyValueChange
    )
    val canAddKey = keyValueState.text.isNotBlank()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Gemini API 키 관리",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = AppTheme.colors.textPrimary
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 480.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                state = keyLabelState,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = appTextFieldColors(),
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                onKeyboardAction = { focusManager.moveFocus(FocusDirection.Down) },
                label = { Text("키 이름") },
                placeholder = { Text("개인 키") }
            )
            OutlinedTextField(
                state = keyValueState,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = appTextFieldColors(),
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                onKeyboardAction = {
                    if (canAddKey) {
                        actions.addApiKey()
                    }
                },
                label = { Text("API 키") },
                outputTransformation = PasswordMaskOutputTransformation
            )

            if (uiState.error.isNotBlank()) {
                Text(
                    text = uiState.error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (uiState.message.isNotBlank()) {
                Text(
                    text = uiState.message,
                    color = AppTheme.colors.primary,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            NeuButton(
                onClick = actions::addApiKey,
                enabled = canAddKey,
                isPrimary = true,
                modifier = Modifier.align(Alignment.End),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "추가",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }

            HorizontalDivider(color = AppTheme.colors.cardBorder)

            if (uiState.apiKeys.isEmpty()) {
                Text(
                    text = "저장된 키가 없습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppTheme.colors.textSecondary
                )
            } else {
                uiState.apiKeys.forEach { key ->
                    val backgroundColor = if (key.isActive) {
                        AppTheme.colors.primary.copy(alpha = 0.12f)
                    } else {
                        AppTheme.colors.insetBed
                    }

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = backgroundColor
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${key.label} ${key.preview}",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = AppTheme.colors.textPrimary
                                )
                                if (key.isActive) {
                                    Text(
                                        text = "사용 중",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = AppTheme.colors.primary
                                    )
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (!key.isActive) {
                                    NeuButton(
                                        onClick = { actions.activateApiKey(key.id) },
                                        isPrimary = false,
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            text = "활성화",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                                NeuPillButton(
                                    onClick = { actions.startEditingApiKey(key) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "이름 수정",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                NeuPillButton(
                                    onClick = { actions.requestDeleteApiKey(key) },
                                    contentColor = MaterialTheme.colorScheme.error,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "삭제",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            NeuButton(
                onClick = actions::dismissKeyDialog,
                isPrimary = false,
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    text = "닫기",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun ClarificationContent(
    dialog: AnalysisDialogType.Clarification,
    actions: AnalysisScreenActions
) {
    val answerState = rememberTextFieldState()
    val answerScrollState = rememberScrollState()
    val canSubmit by remember(answerState) {
        derivedStateOf { answerState.text.isNotBlank() }
    }

    NeuConfigDialogContent(
        title = "AI가 확인을 요청했어요",
        subtitle = dialog.question,
        confirmLabel = "답변하고 계속",
        dismissLabel = "취소",
        confirmEnabled = canSubmit,
        useNeuButtons = true,
        onConfirm = { actions.submitClarification(answerState.text.toString()) },
        onDismiss = actions::dismissClarification
    ) {
        OutlinedTextField(
            state = answerState,
            textStyle = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp),
            shape = RoundedCornerShape(12.dp),
            colors = appTextFieldColors(),
            lineLimits = TextFieldLineLimits.MultiLine(),
            scrollState = answerScrollState,
            label = { Text("답변") }
        )
    }
}

@Composable
private fun AddDirectionContent(
    dialog: AnalysisDialogType.AddDirection,
    actions: AnalysisScreenActions
) {
    val titleState = rememberTextFieldState()
    val instructionState = rememberTextFieldState()
    val instructionScrollState = rememberScrollState()
    val canSave by remember(titleState, instructionState) {
        derivedStateOf { titleState.text.isNotBlank() && instructionState.text.isNotBlank() }
    }
    val inputTextStyle = MaterialTheme.typography.bodyMedium

    NeuConfigDialogContent(
        title = "추천 방향 칩 추가",
        subtitle = "칩 이름과, 변주 시 AI에게 전달할 지시문을 입력하세요.",
        confirmLabel = "추가",
        dismissLabel = "취소",
        confirmEnabled = canSave,
        useNeuButtons = true,
        onConfirm = { actions.addUserDirection(titleState.text.toString(), instructionState.text.toString()) },
        onDismiss = actions::dismissAddDirectionDialog
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                state = titleState,
                textStyle = inputTextStyle,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = appTextFieldColors(),
                inputTransformation = InputTransformation.maxLength(AnalysisDirectionCatalog.MAX_TITLE_LENGTH),
                lineLimits = TextFieldLineLimits.SingleLine,
                label = { Text("칩 이름 (최대 ${AnalysisDirectionCatalog.MAX_TITLE_LENGTH}자)") }
            )
            OutlinedTextField(
                state = instructionState,
                textStyle = inputTextStyle,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(104.dp),
                shape = RoundedCornerShape(12.dp),
                colors = appTextFieldColors(),
                inputTransformation = InputTransformation.maxLength(AnalysisDirectionCatalog.MAX_INSTRUCTION_LENGTH),
                lineLimits = TextFieldLineLimits.MultiLine(),
                scrollState = instructionScrollState,
                label = { Text("지시문 (최대 ${AnalysisDirectionCatalog.MAX_INSTRUCTION_LENGTH}자)") },
                placeholder = {
                    Text(
                        text = "예: 소재를 실크로, 톤은 더 밝게",
                        lineHeight = inputTextStyle.lineHeight
                    )
                }
            )
            if (dialog.errorMessage.isNotBlank()) {
                Text(
                    text = dialog.errorMessage,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun EditKeyLabelContent(
    dialog: AnalysisDialogType.EditKeyLabel,
    actions: AnalysisScreenActions
) {
    val editingLabelState = rememberSyncedTextFieldState(
        value = dialog.currentLabel,
        onValueChange = actions::onEditingKeyLabelChange,
        resetKey = dialog.originalLabel
    )
    val canSave = editingLabelState.text.isNotBlank()

    NeuConfigDialogContent(
        title = "API 키 이름 수정",
        subtitle = "API 키를 식별할 새 이름을 입력하세요.",
        confirmLabel = "저장",
        dismissLabel = "취소",
        confirmEnabled = canSave,
        useNeuButtons = true,
        onConfirm = actions::updateApiKeyLabel,
        onDismiss = actions::cancelEditingApiKey
    ) {
        OutlinedTextField(
            state = editingLabelState,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = appTextFieldColors(),
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            onKeyboardAction = {
                if (canSave) {
                    actions.updateApiKeyLabel()
                }
            },
            label = { Text("새 키 이름") },
            placeholder = { Text(dialog.originalLabel) }
        )
    }
}

@Composable
private fun GrokLoginContent(
    dialog: AnalysisDialogType.GrokLogin,
    actions: AnalysisScreenActions
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Grok 로그인",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = AppTheme.colors.textPrimary
        )
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (dialog.userCode.isBlank()) {
                Text(
                    text = "로그인 코드를 준비하는 중...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AppTheme.colors.textSecondary
                )
            } else {
                Text(
                    text = "Firefox 또는 브라우저에서 아래 코드를 승인하세요.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AppTheme.colors.textSecondary
                )
                NeuInsetBed(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    backgroundColor = AppTheme.colors.insetBed
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = dialog.userCode,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = AppTheme.colors.textPrimary
                        )
                        NeuButton(
                            onClick = actions::copyGrokUserCode,
                            isPrimary = true,
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "코드 복사",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                if (dialog.verificationUri.isNotBlank()) {
                    NeuButton(
                        onClick = { actions.onOpenGrokLoginUrl(dialog.verificationUri) },
                        isPrimary = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                        contentModifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "브라우저에서 승인 페이지 열기",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            if (dialog.isPolling) {
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = AppTheme.colors.primary
                    )
                    Text(
                        text = "승인 대기 중...",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textSecondary
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            NeuButton(
                onClick = actions::cancelGrokLogin,
                isPrimary = false,
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    text = "취소",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
