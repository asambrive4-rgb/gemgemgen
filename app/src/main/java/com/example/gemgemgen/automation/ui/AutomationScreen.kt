// 역할: 화면 액션 인터페이스 지원, 가상 키보드 반응형 에디터 및 추천 칩 롱프레스 직행 편집 연결, 실험(연금술) 관리 모달 연동, 상용구·카테고리 관리 및 일괄 치환 모달 연동, 다중 제미나이 계정 사용량 요약 버튼·추천 전환 캡슐/확인 팝업·송신 대기 계정 전환 캡슐·수직 목록 모달(일반 모드 원격 전환 포함)·스낵바, 하단 네비게이션 바 위에 고정되는 시작·수신 제어 바를 구성합니다.
package com.example.gemgemgen.automation.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.remote.domain.RemoteAutomationStatus
import com.example.gemgemgen.remote.ui.AutomationReceiverBottomBar
import com.example.gemgemgen.remote.ui.resolveConnectionText
import com.example.gemgemgen.ui.clearFocusOnOutsideTap
import com.example.gemgemgen.ui.rememberIsImeVisible
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuSnackbarHost
import com.example.gemgemgen.ui.theme.dismissSnackbarOnOutsideTouch
import com.example.gemgemgen.ui.theme.rememberNeuSnackbarHostState
import com.example.gemgemgen.usage.ui.GeminiUsageSummaryButton
import com.example.gemgemgen.usage.ui.MultiGeminiUsageDialog
import com.example.gemgemgen.usage.ui.RecommendedSwitchConfirmDialog

/** 스크롤 본문·키보드 하단 고정 패널이 같은 가로 폭을 쓰도록 공통 패딩 */
private val AutomationScreenContentPadding = 12.dp

/** 공통 상단 탭 헤더 아래 첫 카드까지의 세로 간격 (3개 탭 공통 규격) */
private val AutomationScreenTopPadding = 8.dp

/** 단계별 카드(프롬프트 입력 / 빠른 도구 / 사용량 요약) 사이 간격 */
private val AutomationScreenSectionSpacing = 10.dp

@Composable
internal fun AutomationScreen(
    uiState: AutomationUiState,
    automationBarUiState: AutomationBarUiState,
    promptTemplateState: TextFieldState,
    actions: AutomationScreenActions,
    modifier: Modifier = Modifier
) {
    val isKeyboardVisible = rememberIsImeVisible()
    val snackbarHostState = rememberNeuSnackbarHostState(
        messageId = uiState.snackbarMessage?.id,
        messageText = uiState.snackbarMessage?.text,
        onConsumed = actions::consumeSnackbarMessage,
        enabled = !uiState.showMultiGeminiUsageDialog
    )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = AppTheme.colors.canvas
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .imePadding()
                .dismissSnackbarOnOutsideTouch(snackbarHostState)
                .clearFocusOnOutsideTap { actions.onClearFocus() }
        ) {
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(
                                start = AutomationScreenContentPadding,
                                end = AutomationScreenContentPadding,
                                top = AutomationScreenTopPadding,
                                bottom = AutomationScreenContentPadding
                            ),
                        verticalArrangement = Arrangement.spacedBy(AutomationScreenSectionSpacing)
                    ) {
                        PromptEditorSection(
                            uiState = uiState,
                            promptTemplateState = promptTemplateState,
                            actions = actions,
                            showPromptActions = !isKeyboardVisible,
                            showWildcardSuggestions = !isKeyboardVisible
                        )

                        if (!isKeyboardVisible) {
                            GeminiUsageSummaryButton(
                                multiUsageState = uiState.multiGeminiUsageState,
                                onClick = actions::openMultiGeminiUsageDialog,
                                onRefreshClick = actions::refreshRepresentativeGeminiUsage,
                                isPendingUsageSync = uiState.isRepresentativePendingUsageSync,
                                pendingSwitchAlias = uiState.pendingSenderAccountSwitch?.displayLabel,
                                isPendingSwitchEnabled = uiState.canSwitchPendingSenderAccount,
                                isSwitchingPendingAccount = uiState.isMaintenanceBusy && !uiState.isSwitchingFromRecommendation,
                                onSwitchPendingSenderAccount = actions::switchSenderToPendingAccount,
                                onDismissPendingSenderAccount = actions::dismissPendingSenderAccountSwitch,
                                isRecommendedSwitchSupportedMode = uiState.isRecommendedSwitchSupportedMode,
                                isRecommendedSwitchEnabled = uiState.canSwitchGeminiAccount,
                                switchingRecommendedAccountId = uiState.switchingRecommendedAccountId,
                                onRecommendedSwitchClick = actions::openRecommendedSwitchConfirmDialog,
                                onDismissRecommendedSwitch = actions::dismissRecommendedGeminiAccountSwitch
                            )
                        }
                    }

                    NeuSnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }

                if (!isKeyboardVisible) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = AutomationScreenContentPadding,
                                end = AutomationScreenContentPadding,
                                bottom = AutomationScreenContentPadding,
                                top = 2.dp
                            )
                    ) {
                        if (uiState.automationMode != AutomationMode.RECEIVER) {
                            val footerStatus = resolveFooterStatus(
                                maintenanceMessage = uiState.maintenanceMessage,
                                variationAutomationState = uiState.variationAutomationState,
                                automationMode = uiState.automationMode,
                                remoteStatus = uiState.remoteAutomationStatus
                            )
                            AutomationBottomBar(
                                repeatCountText = uiState.repeatCountText,
                                onRepeatCountChange = actions::onRepeatCountChange,
                                onRunMvp = actions::onRunAutomation,
                                onCancelAutomation = actions::cancelAutomation,
                                canRun = uiState.canRun,
                                isRunning = uiState.isRunning,
                                automationState = automationBarUiState.automationState,
                                isRemoteSendMode = uiState.automationMode == AutomationMode.SENDER,
                                isRemoteConnected = uiState.remoteAutomationStatus.canSend,
                                remoteDeviceName = uiState.remoteAutomationStatus.discoveredDeviceName,
                                isRetryingRemote = uiState.isRetryingRemote,
                                onRetryRemoteConnection = actions::retryRemoteConnection,
                                hasPreStartMemoryCleanup = uiState.shouldAutoCleanMemoryBeforeStart,
                                isStartScheduled = uiState.isStartScheduled,
                                hasScheduledStartMemoryCleanup = uiState.hasMemoryCleanupOnScheduledStart,
                                onToggleStartSchedule = actions::toggleStartSchedule,
                                footerStatus = footerStatus
                            )
                        } else {
                            AutomationReceiverBottomBar(
                                status = uiState.remoteAutomationStatus,
                                isRetryingRemote = uiState.isRetryingRemote,
                                onRetryRemoteConnection = actions::retryRemoteConnection
                            )
                        }
                    }
                } else {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = AppTheme.colors.card,
                        tonalElevation = 2.dp,
                        shadowElevation = 6.dp
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(AutomationScreenContentPadding),
                            verticalArrangement = Arrangement.spacedBy(AutomationScreenSectionSpacing)
                        ) {
                            IsolatedPromptSuggestionBar(
                                activeSuggestionsFlow = actions.promptEditor.activeSuggestions,
                                onSuggestionClick = actions.promptEditor::applySuggestion,
                                onSuggestionLongClick = actions::onEditSuggestionCandidate
                            )

                            KeyboardPromptAccessoryBar(
                                uiState = uiState,
                                automationBarUiState = automationBarUiState,
                                actions = actions
                            )
                        }
                    }
                }
            }

            if (uiState.showInstructionConfigDialog) {
                PromptInstructionDialog(
                    config = uiState.promptInstructionConfig,
                    initialTab = uiState.instructionConfigDialogInitialTab,
                    onSave = actions::saveInstructionConfig,
                    onDismiss = actions::closeInstructionConfigDialog
                )
            }
            if (uiState.showAiToolPromptConfigDialog) {
                AiToolPromptDialog(
                    variationConfig = uiState.variationPromptConfig,
                    cotDebugConfig = uiState.cotDebugPromptConfig,
                    initialTab = uiState.aiToolPromptConfigDialogInitialTab,
                    onSave = actions::saveAiToolPromptConfigs,
                    onDismiss = actions::closeAiToolPromptConfigDialog
                )
            }

            if (uiState.showExperimentDialog) {
                PromptExperimentDialog(
                    presets = uiState.experimentPresets,
                    activePresetId = uiState.activeExperimentPresetId,
                    selectedItemId = uiState.selectedExperimentItemId,
                    onSelectPreset = actions::selectExperimentPreset,
                    onSelectItem = actions::selectExperimentItem,
                    onAddPreset = actions::addExperimentPreset,
                    onUpdatePreset = actions::updateExperimentPreset,
                    onDeletePreset = actions::deleteExperimentPreset,
                    onMovePreset = actions::moveExperimentPreset,
                    onReorderPresets = actions::reorderExperimentPresets,
                    onResetPresetItems = actions::resetExperimentPresetItems,
                    onAddItem = actions::addExperimentItem,
                    onAddItemsBatch = actions::addExperimentItemsBatch,
                    onUpdateItem = actions::updateExperimentItem,
                    onDeleteItem = actions::deleteExperimentItem,
                    onMoveItem = actions::moveExperimentItem,
                    onReorderItems = actions::reorderExperimentItems,
                    onDismiss = actions::dismissExperimentDialog
                )
            }

            if (uiState.showPromptSnippetDialog) {
                val selectedText = promptTemplateState.selectedTextOrNull()
                    ?: uiState.editor.selectedParagraphRange?.let { range ->
                        val full = promptTemplateState.text.toString()
                        val s = range.start.coerceIn(0, full.length)
                        val e = range.endExclusive.coerceIn(s, full.length)
                        full.substring(s, e).takeIf { it.isNotEmpty() }
                    }
                PromptSnippetDialog(
                    snippets = uiState.promptSnippets,
                    categories = uiState.promptSnippetCategories,
                    currentPromptText = selectedText ?: promptTemplateState.text.toString(),
                    isSelectionPrompt = selectedText != null,
                    initialEditingSnippet = uiState.initialEditingSnippet,
                    onAddSnippet = actions::addPromptSnippet,
                    onUpdateSnippet = actions::updatePromptSnippet,
                    onDeleteSnippet = actions::deletePromptSnippet,
                    onBatchReplaceSnippets = actions::batchReplacePromptSnippets,
                    onAddCategory = actions::addPromptSnippetCategory,
                    onRenameCategory = actions::renamePromptSnippetCategory,
                    onDeleteCategory = actions::deletePromptSnippetCategory,
                    onMoveCategory = actions::movePromptSnippetCategory,
                    onReorderCategories = actions::reorderPromptSnippetCategories,
                    onDismiss = actions::dismissPromptSnippetDialog
                )
            }

            if (uiState.showMultiGeminiUsageDialog) {
                MultiGeminiUsageDialog(
                    multiUsageState = uiState.multiGeminiUsageState,
                    onAddAccount = { alias, email, accountId, group ->
                        actions.addGeminiAccount(alias = alias, email = email, accountId = accountId, group = group)
                    },
                    onUpdateAccount = { accountId, alias, email ->
                        actions.updateGeminiAccount(accountId = accountId, alias = alias, email = email)
                    },
                    onRemoveAccount = actions::removeGeminiAccount,
                    onSelectRepresentativeAccount = actions::selectRepresentativeGeminiAccount,
                    onRefreshAccount = actions::refreshGeminiAccountUsage,
                    onRefreshAll = actions::refreshAllGeminiUsage,
                    onTabSelected = actions::refreshStaleGeminiUsageForGroup,
                    pendingSyncAccountIds = uiState.pendingPostRunSyncAccountIds,
                    onSwitchAccount = actions::switchGeminiAccount,
                    isSwitchAccountEnabled = uiState.canSwitchGeminiAccount,
                    switchingAccountId = uiState.switchingGeminiAccountId,
                    onSwitchAndStartAccount = if (uiState.automationMode != AutomationMode.RECEIVER) {
                        actions::switchGeminiAccountAndStartAutomation
                    } else {
                        null
                    },
                    onReserveAccount = if (uiState.automationMode == AutomationMode.SENDER) {
                        actions::reserveGeminiAccount
                    } else {
                        null
                    },
                    onSwitchNormalPeerAccount = if (uiState.automationMode == AutomationMode.NORMAL) {
                        actions::switchNormalPeerGeminiAccount
                    } else {
                        null
                    },
                    isNormalPeerConnected = uiState.isNormalPeerConnected,
                    normalPeerSwitchingAccountId = uiState.normalPeerSwitchingAccountId,
                    reserveAccountBlockReason = { entry, nowMillis ->
                        uiState.reserveAccountBlockReason(entry, nowMillis)
                    },
                    onMoveAccountGroup = actions::moveGeminiAccountGroup,
                    onToggleManualExhaustion = actions::toggleGeminiAccountManualExhaustion,
                    onToggleAccountSuspension = { accountId, isSuspended, reason ->
                        actions.toggleGeminiAccountSuspension(accountId, isSuspended, reason)
                    },
                    onSetExclusiveAccountGroup = actions::setGeminiExclusiveAccountGroup,
                    snackbarMessageId = uiState.snackbarMessage?.id,
                    snackbarMessageText = uiState.snackbarMessage?.text,
                    onConsumeSnackbarMessage = actions::consumeSnackbarMessage,
                    onDismiss = actions::closeMultiGeminiUsageDialog
                )
            }

            if (uiState.isRecommendedSwitchSupportedMode) {
                uiState.confirmingRecommendedSwitchEntry?.let { entry ->
                    val exclusiveGroup = uiState.multiGeminiUsageState.exclusiveAccountGroup
                    val isFallbackOtherGroup = exclusiveGroup != null && entry.profile.group != exclusiveGroup
                    val reserveUnavailableReason = if (uiState.automationMode == AutomationMode.SENDER) {
                        uiState.reserveAccountBlockReason(
                            entry = entry,
                            nowMillis = System.currentTimeMillis()
                        )
                    } else {
                        null
                    }
                    RecommendedSwitchConfirmDialog(
                        entry = entry,
                        automationMode = uiState.automationMode,
                        isFallbackOtherGroup = isFallbackOtherGroup,
                        canSwitch = uiState.canSwitchGeminiAccount,
                        isSwitching = uiState.switchingRecommendedAccountId == entry.profile.id,
                        unavailableReason = uiState.switchGeminiAccountUnavailableReason,
                        reserveUnavailableReason = reserveUnavailableReason,
                        onConfirm = { actions.confirmRecommendedGeminiAccountSwitch(entry.profile.id) },
                        onReserve = if (uiState.automationMode == AutomationMode.SENDER) {
                            { actions.reserveGeminiAccount(entry.profile.id) }
                        } else {
                            null
                        },
                        onDismiss = actions::closeRecommendedSwitchConfirmDialog
                    )
                }
            }
        }
    }
}

internal data class FooterStatusInfo(
    val text: String,
    val isError: Boolean = false,
    val isRemoteConnectionStatus: Boolean = false
)

internal fun resolveFooterStatus(
    maintenanceMessage: String,
    variationAutomationState: AutomationRunState,
    automationMode: AutomationMode,
    remoteStatus: RemoteAutomationStatus
): FooterStatusInfo? {
    if (maintenanceMessage.isNotBlank()) {
        return FooterStatusInfo(text = maintenanceMessage, isError = false)
    }

    if (variationAutomationState != AutomationRunState.Idle) {
        val variationText = resolveVariationStatusText(variationAutomationState)
        if (variationText.isNotBlank()) {
            return FooterStatusInfo(
                text = variationText,
                isError = variationAutomationState is AutomationRunState.Failure
            )
        }
    }

    val connectionText = resolveConnectionText(automationMode, remoteStatus)
    if (connectionText.isNotBlank()) {
        return FooterStatusInfo(
            text = connectionText,
            isError = false,
            isRemoteConnectionStatus = true
        )
    }

    return null
}
