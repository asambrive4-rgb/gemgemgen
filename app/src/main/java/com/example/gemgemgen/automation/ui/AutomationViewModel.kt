// 역할: 자동화 실행·예약·유지보수·설정 오케스트레이션과 화면 액션 위임(편집·상용구·실험·계정/사용량 코디네이터 통합)을 담당하는 뷰모델입니다.
package com.example.gemgemgen.automation.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.domain.CotDebugPromptConfig
import com.example.gemgemgen.automation.domain.InstructionTab
import com.example.gemgemgen.automation.domain.PromptExperimentPolicy
import com.example.gemgemgen.automation.domain.PromptExperimentPreset
import com.example.gemgemgen.automation.domain.PromptHistoryItem
import com.example.gemgemgen.automation.domain.PromptInstructionConfig
import com.example.gemgemgen.automation.domain.RepeatCountParser
import com.example.gemgemgen.automation.domain.VariationPromptConfig
import com.example.gemgemgen.automation.domain.WildcardTokenAutocomplete
import com.example.gemgemgen.automation.domain.isTerminal
import com.example.gemgemgen.automation.usecase.AppMaintenanceUseCase
import com.example.gemgemgen.automation.usecase.AutomationRunRequest
import com.example.gemgemgen.automation.usecase.AutomationSettingsRepository
import com.example.gemgemgen.automation.usecase.CopyGeminiCotUseCase
import com.example.gemgemgen.automation.usecase.GeminiCotCopyResult
import com.example.gemgemgen.automation.usecase.GeminiCotDebugPasteResult
import com.example.gemgemgen.automation.usecase.PasteGeminiCotDebugPromptUseCase
import com.example.gemgemgen.automation.domain.AutomationStartDecision
import com.example.gemgemgen.automation.usecase.CoordinateAutomationExecutionUseCase
import com.example.gemgemgen.automation.usecase.ExecuteAutomationLoopUseCase
import com.example.gemgemgen.automation.usecase.LastRunSnapshot
import com.example.gemgemgen.automation.usecase.LastRunSnapshotStore
import com.example.gemgemgen.automation.usecase.MaintenanceResult
import com.example.gemgemgen.automation.usecase.PromptExperimentRepository
import com.example.gemgemgen.automation.usecase.PromptHistoryStore
import com.example.gemgemgen.automation.usecase.PromptSnippetRepository
import com.example.gemgemgen.automation.usecase.RunVariationPromptUseCase
import com.example.gemgemgen.automation.usecase.VariationStartDecision
import com.example.gemgemgen.core.AppDefaults
import com.example.gemgemgen.core.AppDispatchers
import com.example.gemgemgen.core.ClipboardGateway
import com.example.gemgemgen.core.PromptHandoffEvent
import com.example.gemgemgen.core.PromptWorkspace
import com.example.gemgemgen.core.SoundAlertGateway
import com.example.gemgemgen.core.StorageSafetyNotifier
import com.example.gemgemgen.environment.usecase.EnvironmentGateway
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.remote.domain.formatCompactRemoteDeviceName
import com.example.gemgemgen.remote.usecase.ManageRemoteAutomationUseCase
import com.example.gemgemgen.usage.domain.GeminiAccountGroup
import com.example.gemgemgen.usage.domain.GeminiUsagePostRunRefreshPolicy
import com.example.gemgemgen.usage.domain.PostRunUsageSnapshot
import com.example.gemgemgen.usage.usecase.MultiGeminiUsageRepository
import com.example.gemgemgen.wildcard.usecase.WildcardFileRepository
import com.example.gemgemgen.wildcard.usecase.WildcardLinkedFilesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class AutomationInitialState(
    val lastRunSnapshot: LastRunSnapshot?,
    val draftPrompt: String? = null,
    val historyItems: List<PromptHistoryItem>,
    val instructionConfig: PromptInstructionConfig,
    val variationConfig: VariationPromptConfig,
    val cotDebugPromptConfig: CotDebugPromptConfig = CotDebugPromptConfig.DEFAULT,
    val geminiSidebarOpenMode: Boolean = AppDefaults.DEFAULT_GEMINI_SIDEBAR_OPEN_MODE,
    val autoMemoryCleanupEnabled: Boolean = AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_ENABLED,
    val autoMemoryCleanupThreshold: Int = AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_THRESHOLD,
    val cumulativeGeminiGenerationCount: Int = 0,
    val requiresGeminiMemoryCleanupAfterFailure: Boolean = false,
    val experimentPresets: List<PromptExperimentPreset> = listOf(PromptExperimentPolicy.defaultPreset()),
    val activeExperimentPresetId: String = PromptExperimentPolicy.DEFAULT_PRESET_ID
)

private enum class PreStartAccountSwitchScope {
    RECEIVER_ONLY,
    BOTH_SENDER_AND_RECEIVER,
    LOCAL_ONLY
}

private data class AutomationSettingsSnapshot(
    val copyPromptOnStart: Boolean,
    val geminiSidebarOpenMode: Boolean,
    val autoMemoryCleanupEnabled: Boolean,
    val autoMemoryCleanupThresholdText: String,
    val cumulativeGeminiGenerationCount: Int,
    val requiresGeminiMemoryCleanupAfterFailure: Boolean
)

private data class MemoryCleanupSettingsSnapshot(
    val enabled: Boolean,
    val threshold: Int,
    val cumulativeCount: Int,
    val requiresCleanupAfterFailure: Boolean
)

private data class PreStartAccountSwitchRequest(
    val target: PendingSenderAccountSwitch,
    val scope: PreStartAccountSwitchScope
)

class AutomationViewModel(
    private val checkEnvironmentStatus: EnvironmentGateway,
    private val clipboardGateway: ClipboardGateway,
    private val lastRunSnapshotStore: LastRunSnapshotStore,
    private val automation: ExecuteAutomationLoopUseCase,
    private val appMaintenance: AppMaintenanceUseCase,
    private val wildcardFileRepository: WildcardFileRepository? = null,
    private val manageRemoteAutomation: ManageRemoteAutomationUseCase,
    private val soundAlertGateway: SoundAlertGateway = SoundAlertGateway {},
    private val promptHistoryStore: PromptHistoryStore? = null,
    private val themePaletteStore: com.example.gemgemgen.ui.theme.ThemePaletteStore? = null,
    private val promptWorkspace: PromptWorkspace? = null,
    private val dispatchers: AppDispatchers = AppDispatchers(),
    private val executeAutomation: CoordinateAutomationExecutionUseCase,
    private val promptSnippetRepository: PromptSnippetRepository? = null,
    private val promptExperimentRepository: PromptExperimentRepository? = null,
    private val runVariationPrompt: RunVariationPromptUseCase? = null,
    private val automationSettingsStore: AutomationSettingsRepository? = null,
    private val multiGeminiUsageRepository: MultiGeminiUsageRepository? = null,
    private val wildcardLinkedFilesRepository: WildcardLinkedFilesRepository? = null,
    coroutineScope: CoroutineScope? = null,
    private val postAutomationUsageRefreshDelayMillis: Long = GeminiUsagePostRunRefreshPolicy.DEFAULT_INITIAL_DELAY_MS,
    private val postAutomationFollowUpDelaysMillis: List<Long> = GeminiUsagePostRunRefreshPolicy.DEFAULT_FOLLOW_UP_DELAYS_MS,
    private val nowProvider: () -> Long = System::currentTimeMillis,
    private val storageSafetyNotifier: StorageSafetyNotifier? = null,
    private val draftAutoSaveDelayMillis: Long = DEFAULT_DRAFT_AUTO_SAVE_DELAY_MS,
    private val copyGeminiCot: CopyGeminiCotUseCase? = null,
    private val pasteGeminiCotDebugPrompt: PasteGeminiCotDebugPromptUseCase? = null
) : ViewModel(), AutomationScreenActions {
    private val scope = coroutineScope ?: viewModelScope
    private var automationPreparationJob: Job? = null
    private var maintenanceJob: Job? = null
    private var isRemoteRunActive = false
    private var activeRunTargetApp: AutomationTargetApp? = null
    private var activeRunRequestedCount: Int = 0
    private var activeRunMaxIndex: Int = 0
    private var isPreStartCleanupInProgress: Boolean = false
    private var isPreStartSwitchInProgress: Boolean = false
    private var pendingPreparationSwitch: PendingSenderAccountSwitch? = null
    private var activeRunUsageRefreshAccountId: String? = null
    private var activeRunUsageBaseline: PostRunUsageSnapshot? = null
    private var scheduledStartJob: Job? = null
    private var nextSnackbarMessageId: Long = 1L
    private var isInitialStateLoaded: Boolean = false
    private var lastPersistedDraftText: String? = null
    private var lastExecutedPromptTemplate: String? = null
    private var draftAutoSaveJob: Job? = null
    override val promptEditor: PromptEditorCoordinator = PromptEditorCoordinator(
        clipboardGateway = clipboardGateway,
        scope = scope,
        dispatchers = dispatchers,
        onPromptTextChanged = { text ->
            promptWorkspace?.updateCurrentPrompt(text)
            if (isInitialStateLoaded) {
                scheduleDraftAutoSave(text)
            }
        },
        onEmptyClipboardImport = {
            emitSnackbar("클립보드가 비어 있습니다.")
        },
        onPromptCopied = {
            emitSnackbar("프롬프트를 복사했습니다.")
        },
        onPromptImported = { isParagraphReplaced ->
            emitSnackbar(
                if (isParagraphReplaced) "선택한 문단을 가져왔습니다." else "프롬프트를 가져왔습니다."
            )
        },
        onSearchReplaced = { replacedCount ->
            emitSnackbar("${replacedCount}곳을 바꿨습니다.")
        }
    )
    val promptTemplateTextFieldState: TextFieldState
        get() = promptEditor.textFieldState


    private val _uiState = MutableStateFlow(
        AutomationUiState(
            copyPromptOnStart = true
        )
    )
    val uiState: StateFlow<AutomationUiState> = _uiState.asStateFlow()
    private val _automationBarUiState = MutableStateFlow(AutomationBarUiState())
    val automationBarUiState: StateFlow<AutomationBarUiState> =
        _automationBarUiState.asStateFlow()

    private val snippetCoordinator = PromptSnippetCoordinator(
        scope = scope,
        dispatchers = dispatchers,
        uiState = _uiState,
        promptEditor = promptEditor,
        wildcardFileRepository = wildcardFileRepository,
        promptSnippetRepository = promptSnippetRepository,
        wildcardLinkedFilesRepository = wildcardLinkedFilesRepository
    )
    private val experimentCoordinator = PromptExperimentCoordinator(
        scope = scope,
        dispatchers = dispatchers,
        uiState = _uiState,
        promptEditor = promptEditor,
        promptExperimentRepository = promptExperimentRepository
    )
    private val accountUsageCoordinator = GeminiAccountUsageCoordinator(
        scope = scope,
        dispatchers = dispatchers,
        uiState = _uiState,
        appMaintenance = appMaintenance,
        multiGeminiUsageRepository = multiGeminiUsageRepository,
        postAutomationUsageRefreshDelayMillis = postAutomationUsageRefreshDelayMillis,
        postAutomationFollowUpDelaysMillis = postAutomationFollowUpDelaysMillis,
        nowProvider = nowProvider,
        createSnackbarMessage = ::createSnackbarMessage,
        executeCleanDeviceMemory = ::executeCleanDeviceMemory,
        executeMaintenance = { canExecute, unavailableMessage, startingText, canceledText, action, onSuccess, onFailure, onFinished ->
            executeMaintenance(
                canExecute = canExecute,
                unavailableMessage = unavailableMessage,
                startingText = startingText,
                canceledText = canceledText,
                action = action,
                onSuccess = onSuccess,
                onFailure = onFailure,
                onFinished = onFinished
            )
        },
        onRefreshNormalPeerDiscovery = { manageRemoteAutomation.refreshNormalPeerDiscovery() },
        emitSnackbar = ::emitSnackbar
    )

    init {
        wildcardLinkedFilesRepository?.let { repo ->
            scope.launch {
                repo.observeLinkedFileNames().collect {
                    refreshAutocompleteCandidates()
                }
            }
        }
        promptSnippetRepository?.observeSnippets()?.let { snippetsFlow ->
            scope.launch {
                snippetsFlow.drop(1).distinctUntilChanged().collect {
                    snippetCoordinator.refreshAutocompleteCandidates()
                }
            }
        }
        automationSettingsStore?.let { store ->
            scope.launch {
                store.promptInstructionConfig.drop(1).distinctUntilChanged().collect { config ->
                    _uiState.update { it.copy(promptInstructionConfig = config) }
                }
            }
        }
        storageSafetyNotifier?.let { notifier ->
            scope.launch {
                notifier.events.collect { event ->
                    emitSnackbar(event.message)
                }
            }
        }
        scope.launch {
            promptEditor.editorUiState.collect { editorState ->
                _uiState.update { current ->
                    current.copy(
                        promptTemplate = editorState.promptTemplate,
                        editor = editorState
                    )
                }
            }
        }
        scope.launch {
            automation.runState.collect { state ->
                handleAutomationState(state)
            }
        }
        scope.launch {
            var lastRemoteMode: AutomationMode? = null
            var lastRemoteRunState: AutomationRunState? = null
            manageRemoteAutomation.status.collect { status ->
                val shouldSyncRunState = status.mode != AutomationMode.NORMAL &&
                    (status.mode != lastRemoteMode || status.automationState != lastRemoteRunState)
                lastRemoteMode = status.mode
                lastRemoteRunState = status.automationState
                _uiState.update { current ->
                    current.copy(
                        automationMode = status.mode,
                        remoteAutomationStatus = status
                    )
                }
                if (shouldSyncRunState) {
                    handleAutomationState(status.automationState)
                }
            }
        }
        automationSettingsStore?.let { store ->
            scope.launch {
                val cleanupSettingsFlow = combine(
                    store.autoMemoryCleanupEnabled,
                    store.autoMemoryCleanupThreshold,
                    store.geminiGenerationCountSinceCleanup,
                    store.geminiMemoryCleanupRequiredAfterFailure
                ) { enabled, threshold, cumulativeCount, requiresCleanupAfterFailure ->
                    MemoryCleanupSettingsSnapshot(
                        enabled = enabled,
                        threshold = threshold,
                        cumulativeCount = cumulativeCount,
                        requiresCleanupAfterFailure = requiresCleanupAfterFailure
                    )
                }
                combine(
                    store.copyPromptOnStart,
                    store.geminiSidebarOpenMode,
                    cleanupSettingsFlow
                ) { copyOnStart, sidebarOpenMode, cleanupSettings ->
                    AutomationSettingsSnapshot(
                        copyPromptOnStart = copyOnStart,
                        geminiSidebarOpenMode = sidebarOpenMode,
                        autoMemoryCleanupEnabled = cleanupSettings.enabled,
                        autoMemoryCleanupThresholdText = cleanupSettings.threshold.toString(),
                        cumulativeGeminiGenerationCount = cleanupSettings.cumulativeCount,
                        requiresGeminiMemoryCleanupAfterFailure = cleanupSettings.requiresCleanupAfterFailure
                    )
                }.distinctUntilChanged().collect { snapshot ->
                    _uiState.update { current ->
                        current.copy(
                            copyPromptOnStart = snapshot.copyPromptOnStart,
                            geminiSidebarOpenMode = snapshot.geminiSidebarOpenMode,
                            autoMemoryCleanupEnabled = snapshot.autoMemoryCleanupEnabled,
                            autoMemoryCleanupThresholdText = snapshot.autoMemoryCleanupThresholdText,
                            cumulativeGeminiGenerationCount = snapshot.cumulativeGeminiGenerationCount,
                            requiresGeminiMemoryCleanupAfterFailure = snapshot.requiresGeminiMemoryCleanupAfterFailure
                        )
                    }
                }
            }
        }
        multiGeminiUsageRepository?.let { multiRepo ->
            scope.launch {
                multiRepo.state.collect { multiState ->
                    _uiState.update {
                        it.copy(multiGeminiUsageState = multiState)
                    }
                }
            }
        }
        loadInitialState()
        promptWorkspace?.let { workspace ->
            workspace.segmentReplacer = promptEditor::replacePromptTemplateSegment
            workspace.currentPromptProvider = promptEditor::currentPromptTemplateText
            scope.launch {
                workspace.handoffEvents.collect { event ->
                    when (event) {
                        is PromptHandoffEvent.ReplaceEntirely -> {
                            promptEditor.replaceWholePromptTemplate(event.replacement)
                        }
                    }
                }
            }
        }
    }

    // AutomationScreenActions 인터페이스 위임 구현
    override fun onRunAutomation() { runAutomation() }
    override fun toggleStartSchedule() {
        val current = _uiState.value
        if (!current.isRunning || current.automationMode == AutomationMode.RECEIVER) return
        _uiState.update { it.copy(isStartScheduled = !it.isStartScheduled) }
    }
    override fun onRunVariation(selectedText: String?) { runVariation(selectedText) }

    override fun onRunGeminiCotDebug() {
        if (_uiState.value.isCopyingCot) return
        val useCase = pasteGeminiCotDebugPrompt ?: run {
            emitSnackbar("CoT 디버깅 기능이 준비되지 않았습니다.")
            return
        }

        val config = _uiState.value.cotDebugPromptConfig
        scope.launch {
            _uiState.update { it.copy(isCopyingCot = true) }
            val result = try {
                useCase.execute(config)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                GeminiCotDebugPasteResult.Failure(e.message ?: "알 수 없는 오류")
            } finally {
                _uiState.update { it.copy(isCopyingCot = false) }
            }

            val message = when (result) {
                is GeminiCotDebugPasteResult.Success -> if (result.stepCount > 0) {
                    "사고 단계(${result.stepCount}단계)를 포함해 현재 채팅방 입력창에 붙여넣었습니다."
                } else {
                    "사고 단계를 포함해 현재 채팅방 입력창에 붙여넣었습니다."
                }
                GeminiCotDebugPasteResult.AccessibilityUnavailable -> "접근성 서비스를 먼저 켜주세요."
                GeminiCotDebugPasteResult.GeminiWindowNotFound -> "화면에 열려 있는 Gemini 창을 찾지 못했습니다."
                GeminiCotDebugPasteResult.CotNotFound -> "현재 응답에서 사고 단계를 찾지 못했습니다."
                GeminiCotDebugPasteResult.InProgress -> "다른 접근성 작업이 진행 중입니다."
                is GeminiCotDebugPasteResult.PasteFailed -> "입력창 붙여넣기 실패: ${result.message}"
                is GeminiCotDebugPasteResult.Failure -> "CoT 디버깅 실행 실패: ${result.message}"
            }
            emitSnackbar(message)
        }
    }

    override fun onCopyGeminiCotOnly() {
        _uiState.update { it.copy(showAiToolPromptConfigDialog = false) }
        if (_uiState.value.isCopyingCot) return
        val useCase = copyGeminiCot ?: run {
            emitSnackbar("사고 단계 복사 기능이 준비되지 않았습니다.")
            return
        }

        scope.launch {
            _uiState.update { it.copy(isCopyingCot = true) }
            val result = try {
                useCase.execute()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                GeminiCotCopyResult.Failure(e.message ?: "알 수 없는 오류")
            } finally {
                _uiState.update { it.copy(isCopyingCot = false) }
            }

            val message = when (result) {
                is GeminiCotCopyResult.Success -> if (result.stepCount > 0) {
                    "사고 단계(${result.stepCount}단계)를 클립보드에 복사했습니다."
                } else {
                    "사고 단계를 클립보드에 복사했습니다."
                }
                GeminiCotCopyResult.AccessibilityUnavailable -> "접근성 서비스를 먼저 켜주세요."
                GeminiCotCopyResult.GeminiWindowNotFound -> "화면에 열려 있는 Gemini 창을 찾지 못했습니다."
                GeminiCotCopyResult.CotNotFound -> "현재 응답에서 사고 단계를 찾지 못했습니다."
                GeminiCotCopyResult.InProgress -> "다른 접근성 작업이 진행 중입니다."
                is GeminiCotCopyResult.Failure -> "사고 단계 복사 실패: ${result.message}"
            }
            emitSnackbar(message)
        }
    }

    override fun openAiToolPromptConfigDialog(initialTab: AiToolPromptTab) =
        _uiState.update {
            it.copy(
                showAiToolPromptConfigDialog = true,
                aiToolPromptConfigDialogInitialTab = initialTab
            )
        }

    override fun closeAiToolPromptConfigDialog() =
        _uiState.update { it.copy(showAiToolPromptConfigDialog = false) }

    override fun saveAiToolPromptConfigs(
        variationConfig: VariationPromptConfig,
        cotConfig: CotDebugPromptConfig
    ) {
        if (cotConfig.prompt.isBlank()) return
        scope.launch {
            automationSettingsStore?.setVariationPromptConfig(variationConfig)
            automationSettingsStore?.setCotDebugPromptConfig(cotConfig)
        }
        _uiState.update {
            it.copy(
                variationPromptConfig = variationConfig,
                cotDebugPromptConfig = cotConfig,
                showAiToolPromptConfigDialog = false
            )
        }
    }

    override fun openMultiGeminiUsageDialog() = accountUsageCoordinator.openMultiGeminiUsageDialog()

    override fun closeMultiGeminiUsageDialog() = accountUsageCoordinator.closeMultiGeminiUsageDialog()

    override fun addGeminiAccount(
        alias: String,
        email: String,
        accountId: String?,
        group: GeminiAccountGroup
    ) = accountUsageCoordinator.addGeminiAccount(alias, email, accountId, group)

    override fun updateGeminiAccount(accountId: String, alias: String, email: String) =
        accountUsageCoordinator.updateGeminiAccount(accountId, alias, email)

    override fun removeGeminiAccount(accountId: String) = accountUsageCoordinator.removeGeminiAccount(accountId)

    override fun moveGeminiAccountGroup(accountId: String, targetGroup: GeminiAccountGroup) =
        accountUsageCoordinator.moveGeminiAccountGroup(accountId, targetGroup)

    override fun selectRepresentativeGeminiAccount(accountId: String) =
        accountUsageCoordinator.selectRepresentativeGeminiAccount(accountId)

    override fun toggleGeminiAccountManualExhaustion(accountId: String, isExhausted: Boolean) =
        accountUsageCoordinator.toggleGeminiAccountManualExhaustion(accountId, isExhausted)

    override fun toggleGeminiAccountSuspension(accountId: String, isSuspended: Boolean, reason: String) =
        accountUsageCoordinator.toggleGeminiAccountSuspension(accountId, isSuspended, reason)

    override fun switchGeminiAccount(accountId: String) = accountUsageCoordinator.switchGeminiAccount(accountId)

    override fun openRecommendedSwitchConfirmDialog(accountId: String) {
        promptEditor.syncPromptTemplateFromTextField()
        accountUsageCoordinator.openRecommendedSwitchConfirmDialog(accountId)
    }

    override fun closeRecommendedSwitchConfirmDialog() =
        accountUsageCoordinator.closeRecommendedSwitchConfirmDialog()

    override fun confirmRecommendedGeminiAccountSwitch(accountId: String) =
        accountUsageCoordinator.confirmRecommendedGeminiAccountSwitch(accountId)

    override fun dismissRecommendedGeminiAccountSwitch() =
        accountUsageCoordinator.dismissRecommendedGeminiAccountSwitch()

    override fun switchNormalPeerGeminiAccount(accountId: String) =
        accountUsageCoordinator.switchNormalPeerGeminiAccount(accountId)

    override fun reserveGeminiAccount(accountId: String) {
        promptEditor.syncPromptTemplateFromTextField()
        val state = _uiState.value
        val targetEntry = state.multiGeminiUsageState.accounts
            .firstOrNull { it.profile.id == accountId }
        if (targetEntry == null) {
            emitSnackbar("예약 생성할 계정을 찾지 못했습니다.")
            return
        }

        val isStartInProgress = automationPreparationJob?.isActive == true
        val blockReason = state.reserveAccountBlockReason(
            entry = targetEntry,
            nowMillis = nowProvider(),
            isStartInProgress = isStartInProgress
        )
        if (blockReason != null) {
            emitSnackbar(blockReason)
            return
        }

        val profile = targetEntry.profile
        val effectivePromptTemplate = PromptExperimentPolicy.resolvePromptTemplate(
            isExperimentMode = state.isExperimentMode,
            promptTemplate = state.promptTemplate,
            selectedItem = state.selectedExperimentItem
        )
        promptEditor.onAutomationStarted(state.promptTemplate)
        promptEditor.cancelParagraphSelection()

        val request = AutomationRunRequest(
            promptTemplate = effectivePromptTemplate,
            repeatCountText = state.repeatCountText,
            targetApp = AutomationTargetApp.GEMINI,
            flowImageCount = state.flowImageCount
        )
        val pendingSwitch = PendingSenderAccountSwitch(
            accountId = profile.id,
            email = profile.email,
            alias = profile.displayAlias
        )
        launchPreparedAutomation(
            request = request,
            isRemote = true,
            mode = state.automationMode,
            shouldCleanBeforeStart = state.shouldAutoCleanMemoryBeforeStart,
            preStartAccountSwitch = PreStartAccountSwitchRequest(
                target = pendingSwitch,
                scope = PreStartAccountSwitchScope.RECEIVER_ONLY
            ),
            usageRefreshAccountId = profile.id,
            additionalInitialUpdate = { current ->
                current.copy(
                    showMultiGeminiUsageDialog = false,
                    confirmingRecommendedSwitchAccountId = null,
                    pendingSenderAccountSwitch = pendingSwitch
                )
            }
        )
    }

    override fun switchGeminiAccountAndStartAutomation(accountId: String) {
        runSwitchGeminiAccountAndStartAutomation(accountId)
    }

    fun runSwitchGeminiAccountAndStartAutomation(accountId: String): AutomationStartDecision {
        promptEditor.syncPromptTemplateFromTextField()
        val state = _uiState.value
        val targetEntry = state.multiGeminiUsageState.accounts
            .firstOrNull { it.profile.id == accountId }
        if (targetEntry == null) {
            emitSnackbar("전환 후 시작할 계정을 찾지 못했습니다.")
            return AutomationStartDecision.Rejected
        }

        val isStartInProgress = automationPreparationJob?.isActive == true
        val blockReason = state.switchAndStartAccountBlockReason(
            entry = targetEntry,
            nowMillis = nowProvider(),
            isStartInProgress = isStartInProgress
        )
        if (blockReason != null) {
            emitSnackbar(blockReason)
            return AutomationStartDecision.Rejected
        }

        if (state.automationMode == AutomationMode.NORMAL && !executeAutomation.isOverlayPermissionGranted()) {
            return AutomationStartDecision.PermissionRequired
        }

        val profile = targetEntry.profile
        val effectivePromptTemplate = PromptExperimentPolicy.resolvePromptTemplate(
            isExperimentMode = state.isExperimentMode,
            promptTemplate = state.promptTemplate,
            selectedItem = state.selectedExperimentItem
        )
        promptEditor.onAutomationStarted(state.promptTemplate)
        promptEditor.cancelParagraphSelection()

        val request = AutomationRunRequest(
            promptTemplate = effectivePromptTemplate,
            repeatCountText = state.repeatCountText,
            targetApp = AutomationTargetApp.GEMINI,
            flowImageCount = state.flowImageCount
        )
        val switchTarget = PendingSenderAccountSwitch(
            accountId = profile.id,
            email = profile.email,
            alias = profile.displayAlias
        )
        val isRemote = state.automationMode == AutomationMode.SENDER
        val switchScope = if (isRemote) {
            PreStartAccountSwitchScope.BOTH_SENDER_AND_RECEIVER
        } else {
            PreStartAccountSwitchScope.LOCAL_ONLY
        }
        launchPreparedAutomation(
            request = request,
            isRemote = isRemote,
            mode = state.automationMode,
            shouldCleanBeforeStart = state.shouldAutoCleanMemoryBeforeStart,
            preStartAccountSwitch = PreStartAccountSwitchRequest(
                target = switchTarget,
                scope = switchScope
            ),
            usageRefreshAccountId = profile.id,
            additionalInitialUpdate = { current ->
                current.copy(
                    showMultiGeminiUsageDialog = false,
                    pendingSenderAccountSwitch = null
                )
            }
        )
        return if (isRemote) { 
            AutomationStartDecision.RemoteStarted
        } else {
            AutomationStartDecision.Started
        }
    }

    override fun switchSenderToPendingAccount() = accountUsageCoordinator.switchSenderToPendingAccount()

    override fun dismissPendingSenderAccountSwitch() = accountUsageCoordinator.dismissPendingSenderAccountSwitch()

    override fun consumeSnackbarMessage(id: Long) {
        _uiState.update {
            if (it.snackbarMessage?.id == id) it.copy(snackbarMessage = null) else it
        }
    }

    private fun createSnackbarMessage(text: String): AutomationSnackbarMessage =
        AutomationSnackbarMessage(id = nextSnackbarMessageId++, text = text)

    private fun emitSnackbar(text: String) {
        _uiState.update { it.copy(snackbarMessage = createSnackbarMessage(text)) }
    }

    private fun clearPendingSwitchIfMatches(target: PendingSenderAccountSwitch?) =
        accountUsageCoordinator.clearPendingSwitchIfMatches(target)

    override fun refreshGeminiAccountUsage(accountId: String) =
        accountUsageCoordinator.refreshGeminiAccountUsage(accountId)

    override fun refreshRepresentativeGeminiUsage() =
        accountUsageCoordinator.refreshRepresentativeGeminiUsage()

    override fun refreshAllGeminiUsage(prioritizedGroup: GeminiAccountGroup?) =
        accountUsageCoordinator.refreshAllGeminiUsage(prioritizedGroup)

    override fun refreshStaleGeminiUsageForGroup(group: GeminiAccountGroup) =
        accountUsageCoordinator.refreshStaleGeminiUsageForGroup(group)

    override fun setGeminiExclusiveAccountGroup(group: GeminiAccountGroup?) =
        accountUsageCoordinator.setGeminiExclusiveAccountGroup(group)

    override fun onToggleCopyPromptOnStart(enabled: Boolean) {
        scope.launch {
            automationSettingsStore?.setCopyPromptOnStart(enabled)
        }
        _uiState.update { it.copy(copyPromptOnStart = enabled) }
    }

    override fun onToggleGeminiSidebarOpenMode(enabled: Boolean) {
        scope.launch {
            automationSettingsStore?.setGeminiSidebarOpenMode(enabled)
        }
        _uiState.update { it.copy(geminiSidebarOpenMode = enabled) }
    }

    override fun onToggleAutoMemoryCleanup(enabled: Boolean) {
        scope.launch {
            automationSettingsStore?.setAutoMemoryCleanupEnabled(enabled)
        }
        _uiState.update { it.copy(autoMemoryCleanupEnabled = enabled) }
    }

    override fun onAutoMemoryCleanupThresholdChange(value: String) {
        val normalized = RepeatCountParser.normalizeInput(value)
        if (normalized.isEmpty()) {
            _uiState.update { it.copy(autoMemoryCleanupThresholdText = "") }
            return
        }
        val parsed = RepeatCountParser.parse(normalized)
        val text = parsed.toString()
        _uiState.update { it.copy(autoMemoryCleanupThresholdText = text) }
        scope.launch {
            automationSettingsStore?.setAutoMemoryCleanupThreshold(parsed)
        }
    }

    override fun onSelectThemePalette(palette: com.example.gemgemgen.ui.theme.AppThemePalette) {
        themePaletteStore?.setPalette(palette)
    }

    override fun onSelectThemeMode(mode: com.example.gemgemgen.ui.theme.AppThemeMode) {
        themePaletteStore?.setThemeMode(mode)
    }

    val currentThemePalette: com.example.gemgemgen.ui.theme.AppThemePalette
        get() = themePaletteStore?.loadPalette() ?: com.example.gemgemgen.ui.theme.AppThemePalette.DEFAULT

    val currentThemeMode: com.example.gemgemgen.ui.theme.AppThemeMode
        get() = themePaletteStore?.loadMode() ?: com.example.gemgemgen.ui.theme.AppThemeMode.DEFAULT

    override fun onTargetAppSelected(targetApp: AutomationTargetApp) {
        _uiState.update {
            if (it.isRunning) it else it.copy(selectedTargetApp = targetApp)
        }
    }

    override fun onFlowImageCountSelected(count: Int) {
        _uiState.update {
            if (it.isRunning) it else it.copy(flowImageCount = count)
        }
    }

    override fun onRepeatCountChange(value: String) {
        val normalized = RepeatCountParser.normalizeInput(value)
        val state = _uiState.value
        if (!state.isRunning) {
            publishRepeatCountText(normalized)
            return
        }
        if (normalized.isEmpty()) {
            publishRepeatCountText(normalized)
            return
        }
        val requested = RepeatCountParser.parse(normalized)
        val applied = if (state.automationMode == AutomationMode.SENDER) {
            requested.coerceIn(1, 999).also { manageRemoteAutomation.updateRepeatCount(it) }.toString()
        } else {
            (automation.updateRepeatCount(requested) ?: requested).toString()
        }
        publishRepeatCountText(applied)
        val snapshotPromptTemplate = lastExecutedPromptTemplate?.takeIf { it.isNotBlank() } ?: state.promptTemplate
        scope.launch {
            withContext(dispatchers.io) {
                lastRunSnapshotStore.save(
                    LastRunSnapshot(
                        promptTemplate = snapshotPromptTemplate,
                        repeatCountText = applied,
                        targetApp = state.selectedTargetApp,
                        flowImageCount = state.flowImageCount
                    )
                )
            }
        }
    }

    private fun publishRepeatCountText(text: String) {
        _uiState.update { it.copy(repeatCountText = text) }
        _automationBarUiState.update { it.copy(repeatCountText = text) }
    }


    /**
     * 프롬프트 템플릿 맨 앞에 상단 인스트럭션을 붙인다.
     * 문구가 설정되어 있지 않으면 설정 다이얼로그를 띄운다.
     */
    override fun insertTopInstruction() {
        val config = _uiState.value.promptInstructionConfig
        if (config.topInstruction.isBlank()) {
            openInstructionConfigDialog(InstructionTab.TOP)
            return
        }
        promptEditor.insertTopInstruction(config.topInstruction)
    }

    /**
     * 프롬프트 템플릿 맨 뒤에 하단 인스트럭션을 붙인다.
     * 문구가 설정되어 있지 않으면 설정 다이얼로그를 띄워 입력을 유도한다.
     */
    override fun insertBottomInstruction() {
        val config = _uiState.value.promptInstructionConfig
        val bottom = config.bottomInstruction
        if (bottom.isNullOrBlank()) {
            openInstructionConfigDialog(InstructionTab.BOTTOM)
            return
        }
        promptEditor.insertBottomInstruction(bottom)
    }

    override fun openInstructionConfigDialog(initialTab: InstructionTab) =
        _uiState.update {
            it.copy(
                showInstructionConfigDialog = true,
                instructionConfigDialogInitialTab = initialTab
            )
        }

    override fun closeInstructionConfigDialog() =
        _uiState.update { it.copy(showInstructionConfigDialog = false) }

    override fun saveInstructionConfig(config: PromptInstructionConfig) {
        scope.launch {
            automationSettingsStore?.setPromptInstructionConfig(config)
        }
        _uiState.update {
            it.copy(
                promptInstructionConfig = config,
                showInstructionConfigDialog = false
            )
        }
    }



    /** 현재 기기에서 Gemini 새 채팅을 열고 변주 프롬프트를 붙여넣기만 합니다. */
    fun runVariation(selectedText: String? = null): VariationStartDecision {
        val state = _uiState.value
        if (!state.canRunVariation) {
            val reason = state.variationUnavailableReason ?: "변주를 지금 실행할 수 없습니다."
            return rejectVariation(reason)
        }

        val useCase = runVariationPrompt ?: return rejectVariation("변주 자동화가 준비되지 않았습니다.")

        val targetText = state.variationPromptConfig.resolveTarget(
            fullText = promptEditor.currentPromptTemplateText(),
            explicitSelectedText = selectedText,
            isParagraphSelectionMode = state.editor.isParagraphSelectionMode,
            selectedParagraphRange = state.editor.selectedParagraphRange
        )
        val resolvedPrompt = state.variationPromptConfig.buildPrompt(targetText)

        return useCase.start(
            prompt = resolvedPrompt,
            onStateChange = ::handleVariationState
        )
    }

    private fun rejectVariation(message: String): VariationStartDecision.Rejected {
        handleVariationState(AutomationRunState.Failure(message))
        return VariationStartDecision.Rejected(message)
    }


    /** 와일드카드 폴더, 상용구 및 카테고리 목록으로 추천 후보를 다시 읽는다. */
    fun refreshAutocompleteCandidates() = snippetCoordinator.refreshAutocompleteCandidates()

    override fun showPromptSnippetDialog() = snippetCoordinator.showPromptSnippetDialog()

    override fun dismissPromptSnippetDialog() = snippetCoordinator.dismissPromptSnippetDialog()

    override fun onEditSuggestionCandidate(candidate: WildcardTokenAutocomplete.Candidate) =
        snippetCoordinator.onEditSuggestionCandidate(candidate)

    override fun addPromptSnippet(
        shortcut: String,
        additionalShortcuts: List<String>,
        content: String,
        category: String
    ) = snippetCoordinator.addPromptSnippet(shortcut, additionalShortcuts, content, category)

    override fun deletePromptSnippet(id: String) = snippetCoordinator.deletePromptSnippet(id)

    override fun updatePromptSnippet(
        id: String,
        shortcut: String,
        additionalShortcuts: List<String>,
        content: String,
        category: String
    ) = snippetCoordinator.updatePromptSnippet(id, shortcut, additionalShortcuts, content, category)

    override fun batchReplacePromptSnippets(searchText: String, replacementText: String) =
        snippetCoordinator.batchReplacePromptSnippets(searchText, replacementText)

    override fun addPromptSnippetCategory(category: String) =
        snippetCoordinator.addPromptSnippetCategory(category)

    override fun renamePromptSnippetCategory(oldCategory: String, newCategory: String) =
        snippetCoordinator.renamePromptSnippetCategory(oldCategory, newCategory)

    override fun deletePromptSnippetCategory(category: String) =
        snippetCoordinator.deletePromptSnippetCategory(category)

    override fun movePromptSnippetCategory(category: String, delta: Int) =
        snippetCoordinator.movePromptSnippetCategory(category, delta)

    override fun reorderPromptSnippetCategories(fromIndex: Int, toIndex: Int) =
        snippetCoordinator.reorderPromptSnippetCategories(fromIndex, toIndex)

    // =========================================================================
    // 프롬프트 실험 (연금술) 액션 위임
    // =========================================================================

    override fun toggleExperimentMode() = experimentCoordinator.toggleExperimentMode()

    override fun showExperimentDialog() = experimentCoordinator.showExperimentDialog()

    override fun dismissExperimentDialog() = experimentCoordinator.dismissExperimentDialog()

    override fun selectExperimentPreset(presetId: String) = experimentCoordinator.selectExperimentPreset(presetId)

    override fun selectExperimentItem(itemId: String?) = experimentCoordinator.selectExperimentItem(itemId)

    override fun insertExperimentTag() = experimentCoordinator.insertExperimentTag()

    override fun addExperimentPreset(name: String) = experimentCoordinator.addExperimentPreset(name)

    override fun updateExperimentPreset(presetId: String, name: String) =
        experimentCoordinator.updateExperimentPreset(presetId, name)

    override fun deleteExperimentPreset(presetId: String) = experimentCoordinator.deleteExperimentPreset(presetId)

    override fun moveExperimentPreset(presetId: String, delta: Int) =
        experimentCoordinator.moveExperimentPreset(presetId, delta)

    override fun reorderExperimentPresets(fromIndex: Int, toIndex: Int) =
        experimentCoordinator.reorderExperimentPresets(fromIndex, toIndex)

    override fun resetExperimentPresetItems(presetId: String) =
        experimentCoordinator.resetExperimentPresetItems(presetId)

    override fun addExperimentItem(presetId: String, content: String) =
        experimentCoordinator.addExperimentItem(presetId, content)

    override fun addExperimentItemsBatch(presetId: String, contents: List<String>) =
        experimentCoordinator.addExperimentItemsBatch(presetId, contents)

    override fun updateExperimentItem(presetId: String, itemId: String, content: String) =
        experimentCoordinator.updateExperimentItem(presetId, itemId, content)

    override fun deleteExperimentItem(presetId: String, itemId: String) =
        experimentCoordinator.deleteExperimentItem(presetId, itemId)

    override fun moveExperimentItem(presetId: String, itemId: String, delta: Int) =
        experimentCoordinator.moveExperimentItem(presetId, itemId, delta)

    override fun reorderExperimentItems(presetId: String, fromIndex: Int, toIndex: Int) =
        experimentCoordinator.reorderExperimentItems(presetId, fromIndex, toIndex)

    override fun arrangeDexWindow() = executeMaintenance(
        canExecute = AutomationUiState::canArrangeDexWindow,
        unavailableMessage = AutomationUiText::dexWindowArrangeUnavailableMessage,
        startingText = AutomationUiText.DEX_WINDOW_ARRANGE_STARTING_TEXT,
        canceledText = AutomationUiText.DEX_WINDOW_ARRANGE_CANCELED_TEXT,
        action = appMaintenance::arrangeDexWindow
    )

    override fun cleanDeviceMemory() {
        val state = _uiState.value
        if (!state.canCleanMemory) {
            _uiState.update {
                it.copy(maintenanceState = MaintenanceState(isBusy = false, message = AutomationUiText.memoryCleanupUnavailableMessage(it)))
            }
            return
        }

        if (state.isRunning || state.isVariationRunning) {
            val nextScheduled = !state.isMemoryCleanupScheduled
            _uiState.update {
                it.copy(
                    isMemoryCleanupScheduled = nextScheduled,
                    maintenanceState = MaintenanceState(
                        isBusy = false,
                        message = if (nextScheduled) {
                            AutomationUiText.MEMORY_CLEANUP_SCHEDULED_TEXT
                        } else {
                            AutomationUiText.MEMORY_CLEANUP_SCHEDULE_CANCELED_TEXT
                        }
                    )
                )
            }
            return
        }

        executeCleanDeviceMemory()
    }

    private fun executeCleanDeviceMemory() {
        val mode = _uiState.value.automationMode
        executeMaintenance(
            canExecute = AutomationUiState::canCleanMemory,
            unavailableMessage = AutomationUiText::memoryCleanupUnavailableMessage,
            startingText = AutomationUiText.memoryCleanupStartingText(mode),
            canceledText = AutomationUiText.memoryCleanupCanceledText(mode),
            action = { performMemoryCleanup(mode) }
        )
    }

    private suspend fun performMemoryCleanup(mode: AutomationMode): MaintenanceResult {
        val result = appMaintenance.cleanMemory(mode)
        if (result is MaintenanceResult.Success) {
            resetCumulativeGeminiGenerationCount()
        }
        return result
    }

    private fun resetCumulativeGeminiGenerationCount() {
        _uiState.update {
            it.copy(
                cumulativeGeminiGenerationCount = 0,
                requiresGeminiMemoryCleanupAfterFailure = false
            )
        }
        scope.launch {
            automationSettingsStore?.setGeminiGenerationCountSinceCleanup(0)
            automationSettingsStore?.setGeminiMemoryCleanupRequiredAfterFailure(false)
        }
    }

    private fun executeMaintenance(
        canExecute: (AutomationUiState) -> Boolean,
        unavailableMessage: (AutomationUiState) -> String,
        startingText: String,
        canceledText: String,
        action: suspend () -> MaintenanceResult,
        onSuccess: (suspend () -> Unit)? = null,
        onFailure: ((String) -> Unit)? = null,
        onFinished: (() -> Unit)? = null
    ) {
        val state = _uiState.value
        if (state.maintenanceState.isBusy || maintenanceJob?.isActive == true) {
            onFinished?.invoke()
            return
        }
        if (!canExecute(state)) {
            _uiState.update { it.copy(maintenanceState = MaintenanceState(isBusy = false, message = unavailableMessage(it))) }
            onFinished?.invoke()
            return
        }

        _uiState.update { it.copy(maintenanceState = MaintenanceState(isBusy = true, message = startingText)) }
        maintenanceJob = scope.launch {
            try {
                val result = try {
                    withContext(dispatchers.io) {
                        action()
                    }
                } catch (error: CancellationException) {
                    _uiState.update { it.copy(maintenanceState = MaintenanceState(isBusy = false, message = canceledText)) }
                    throw error
                } catch (error: Exception) {
                    MaintenanceResult.Failure(error.message ?: "작업 중 오류가 발생했습니다.")
                }

                _uiState.update { it.copy(maintenanceState = MaintenanceState(isBusy = false, message = result.displayMessage)) }
                if (result is MaintenanceResult.Success) {
                    onSuccess?.invoke()
                } else if (result is MaintenanceResult.Failure) {
                    onFailure?.invoke(result.displayMessage)
                }
            } finally {
                if (maintenanceJob === coroutineContext[Job]) {
                    maintenanceJob = null
                }
                onFinished?.invoke()
            }
        }
    }

    override fun refreshStatus() {
        scope.launch {
            val report = withContext(dispatchers.io) {
                checkEnvironmentStatus.check()
            }
            _uiState.update {
                it.copy(
                    environmentStatus = report.status,
                    environmentSetupInfo = report.setupInfo
                )
            }
        }
    }

    /** 설정 버튼 탭 시: 접근성이 꺼져 있으면 시스템 접근성 설정 직행을 요청(false)하고, 켜져 있으면 설정 팝업을 엽니다(true). */
    fun requestShowSettings(): Boolean {
        if (!uiState.value.environmentStatus.isAccessibilityServiceEnabled) {
            _uiState.update { it.copy(showSettings = false, remoteDisconnectMessage = "") }
            return false
        }
        showSettings()
        return true
    }

    override fun showSettings() {
        _uiState.update { state ->
            val base = state.copy(remoteDisconnectMessage = "")
            if (!base.environmentStatus.isAccessibilityServiceEnabled) {
                base.copy(showSettings = false)
            } else {
                base.copy(showSettings = true)
            }
        }
    }

    override fun hideSettings() =
        _uiState.update { it.copy(showSettings = false) }

    fun runAutomation(forceCleanBeforeStart: Boolean = false): AutomationStartDecision {
        promptEditor.syncPromptTemplateFromTextField()
        val state = uiState.value
        val isStartInProgress = automationPreparationJob?.isActive == true
        val decision = executeAutomation.decideStart(
            mode = state.automationMode,
            environmentStatus = state.environmentStatus,
            targetApp = state.selectedTargetApp,
            promptTemplate = state.promptTemplate,
            isRunning = state.isRunning,
            remoteAutomationStatus = state.remoteAutomationStatus,
            isVariationRunning = state.isVariationRunning,
            isMaintenanceBusy = state.isMaintenanceBusy,
            isStartInProgress = isStartInProgress,
            isExperimentMode = state.isExperimentMode,
            selectedExperimentItem = state.selectedExperimentItem
        )
        if (decision !is AutomationStartDecision.Started && decision !is AutomationStartDecision.RemoteStarted) {
            return decision
        }

        val effectivePromptTemplate = PromptExperimentPolicy.resolvePromptTemplate(
            isExperimentMode = state.isExperimentMode,
            promptTemplate = state.promptTemplate,
            selectedItem = state.selectedExperimentItem
        )

        promptEditor.onAutomationStarted(state.promptTemplate)

        promptEditor.cancelParagraphSelection()
        val request = AutomationRunRequest(
            promptTemplate = effectivePromptTemplate,
            repeatCountText = state.repeatCountText,
            targetApp = state.selectedTargetApp,
            flowImageCount = state.flowImageCount
        )

        val repAccountId = if (state.selectedTargetApp == AutomationTargetApp.GEMINI) {
            state.multiGeminiUsageState.representativeAccount?.profile?.id
        } else {
            null
        }
        launchPreparedAutomation(
            request = request,
            isRemote = decision is AutomationStartDecision.RemoteStarted,
            mode = state.automationMode,
            shouldCleanBeforeStart = forceCleanBeforeStart || state.shouldAutoCleanMemoryBeforeStart,
            usageRefreshAccountId = repAccountId
        )
        return decision
    }

    private fun executeScheduledStart(forceCleanBeforeStart: Boolean) {
        promptEditor.syncPromptTemplateFromTextField()
        val state = _uiState.value
        if (state.isRunning || state.automationMode == AutomationMode.RECEIVER) return
        if (state.promptTemplate.isBlank()) {
            emitSnackbar(AutomationUiText.START_SCHEDULE_EMPTY_PROMPT_TEXT)
            if (forceCleanBeforeStart) {
                executeCleanDeviceMemory()
            }
            return
        }
        val decision = runAutomation(forceCleanBeforeStart = forceCleanBeforeStart)
        if (decision !is AutomationStartDecision.Started && decision !is AutomationStartDecision.RemoteStarted) {
            val reason = state.experimentBlockReason ?: AutomationUiText.START_SCHEDULE_CANCELED_TEXT
            emitSnackbar(reason)
            if (forceCleanBeforeStart) {
                executeCleanDeviceMemory()
            }
        }
    }

    private fun launchPreparedAutomation(
        request: AutomationRunRequest,
        isRemote: Boolean,
        mode: AutomationMode,
        shouldCleanBeforeStart: Boolean,
        preStartAccountSwitch: PreStartAccountSwitchRequest? = null,
        usageRefreshAccountId: String? = null,
        additionalInitialUpdate: ((AutomationUiState) -> AutomationUiState)? = null
    ) {
        scheduledStartJob?.cancel()
        scheduledStartJob = null
        draftAutoSaveJob?.cancel()
        draftAutoSaveJob = null
        lastExecutedPromptTemplate = request.promptTemplate
        lastPersistedDraftText = request.promptTemplate
        if (isRemote) isRemoteRunActive = true
        activeRunTargetApp = request.targetApp
        activeRunRequestedCount = RepeatCountParser.parse(request.repeatCountText)
        activeRunMaxIndex = 0
        val pendingSwitchToClear = preStartAccountSwitch
            ?.takeIf { it.scope == PreStartAccountSwitchScope.RECEIVER_ONLY }
            ?.target
        isPreStartCleanupInProgress = shouldCleanBeforeStart
        isPreStartSwitchInProgress = preStartAccountSwitch != null
        pendingPreparationSwitch = pendingSwitchToClear
        activeRunUsageRefreshAccountId = usageRefreshAccountId
        cancelPostAutomationUsageRefresh(usageRefreshAccountId)
        val baselineEntry = usageRefreshAccountId?.let { targetId ->
            _uiState.value.multiGeminiUsageState.accounts.firstOrNull { it.profile.id == targetId }
        }
        activeRunUsageBaseline = GeminiUsagePostRunRefreshPolicy.captureBaseline(
            entry = baselineEntry,
            nowMillis = nowProvider()
        )

        val preStartSwitchStep = preStartAccountSwitch?.let { switchReq ->
            when (switchReq.scope) {
                PreStartAccountSwitchScope.RECEIVER_ONLY ->
                    AutomationUiText.receiverAccountSwitchPreparingText(switchReq.target.displayLabel)
                PreStartAccountSwitchScope.BOTH_SENDER_AND_RECEIVER ->
                    AutomationUiText.geminiAccountSwitchPreparingText(switchReq.target.displayLabel, AutomationMode.SENDER)
                PreStartAccountSwitchScope.LOCAL_ONLY ->
                    AutomationUiText.geminiAccountSwitchPreparingText(switchReq.target.displayLabel, AutomationMode.NORMAL)
            }
        }
        val initialStep = when {
            shouldCleanBeforeStart -> AutomationUiText.memoryCleanupStartingText(mode)
            preStartSwitchStep != null -> preStartSwitchStep
            isRemote -> "S25 FE로 요청 전송 중"
            else -> "자동화 준비 중"
        }
        handleAutomationState(
            AutomationRunState.Running(initialStep),
            additionalUpdate = { current ->
                val clearedCleanup = current.copy(
                    isMemoryCleanupScheduled = false,
                    isStartScheduled = false,
                    isPreStartCleanupInProgress = shouldCleanBeforeStart
                )
                additionalInitialUpdate?.invoke(clearedCleanup) ?: clearedCleanup
            }
        )

        val job = scope.launch {
            if (shouldCleanBeforeStart) {
                val cleanupResult = try {
                    withContext(dispatchers.io) {
                        performMemoryCleanup(mode)
                    }
                } catch (error: CancellationException) {
                    clearPendingSwitchIfMatches(pendingSwitchToClear)
                    pendingPreparationSwitch = null
                    activeRunUsageRefreshAccountId = null
                    handleAutomationState(AutomationRunState.Stopped)
                    throw error
                } catch (error: Exception) {
                    MaintenanceResult.Failure(error.message ?: "메모리 정리 중 오류가 발생했습니다.")
                }
                if (cleanupResult !is MaintenanceResult.Success) {
                    clearPendingSwitchIfMatches(pendingSwitchToClear)
                    pendingPreparationSwitch = null
                    activeRunUsageRefreshAccountId = null
                    _uiState.update {
                        it.copy(
                            maintenanceState = MaintenanceState(
                                isBusy = false,
                                message = cleanupResult.displayMessage
                            )
                        )
                    }
                    handleAutomationState(AutomationRunState.Failure(cleanupResult.displayMessage))
                    return@launch
                }
                isPreStartCleanupInProgress = false
                _uiState.update {
                    it.copy(
                        isPreStartCleanupInProgress = false,
                        maintenanceState = MaintenanceState(
                            isBusy = false,
                            message = cleanupResult.displayMessage
                        )
                    )
                }
                val postCleanupStep = when {
                    preStartSwitchStep != null -> preStartSwitchStep
                    isRemote -> "S25 FE로 요청 전송 중"
                    else -> "자동화 준비 중"
                }
                handleAutomationState(AutomationRunState.Running(postCleanupStep))
            }

            if (preStartAccountSwitch != null) {
                val switchTarget = preStartAccountSwitch.target
                val switchResult = try {
                    withContext(dispatchers.io) {
                        when (preStartAccountSwitch.scope) {
                            PreStartAccountSwitchScope.RECEIVER_ONLY ->
                                appMaintenance.switchRemoteGeminiAccount(
                                    email = switchTarget.email,
                                    alias = switchTarget.displayLabel
                                )
                            PreStartAccountSwitchScope.BOTH_SENDER_AND_RECEIVER ->
                                appMaintenance.switchGeminiAccount(
                                    email = switchTarget.email,
                                    alias = switchTarget.displayLabel,
                                    mode = AutomationMode.SENDER
                                )
                            PreStartAccountSwitchScope.LOCAL_ONLY ->
                                appMaintenance.switchLocalGeminiAccount(
                                    email = switchTarget.email,
                                    alias = switchTarget.displayLabel,
                                    returnToHostApp = false
                                )
                        }
                    }
                } catch (error: CancellationException) {
                    clearPendingSwitchIfMatches(pendingSwitchToClear)
                    pendingPreparationSwitch = null
                    activeRunUsageRefreshAccountId = null
                    handleAutomationState(AutomationRunState.Stopped)
                    throw error
                } catch (error: Exception) {
                    val fallbackMessage = if (preStartAccountSwitch.scope == PreStartAccountSwitchScope.RECEIVER_ONLY) {
                        "수신 기기 계정 전환 중 오류가 발생했습니다."
                    } else {
                        "계정 전환 중 오류가 발생했습니다."
                    }
                    MaintenanceResult.Failure(error.message ?: fallbackMessage)
                }
                if (switchResult !is MaintenanceResult.Success) {
                    clearPendingSwitchIfMatches(pendingSwitchToClear)
                    pendingPreparationSwitch = null
                    activeRunUsageRefreshAccountId = null
                    _uiState.update {
                        it.copy(
                            maintenanceState = MaintenanceState(
                                isBusy = false,
                                message = switchResult.displayMessage
                            ),
                            snackbarMessage = createSnackbarMessage(switchResult.displayMessage)
                        )
                    }
                    handleAutomationState(AutomationRunState.Failure(switchResult.displayMessage))
                    return@launch
                }
                if (preStartAccountSwitch.scope != PreStartAccountSwitchScope.RECEIVER_ONLY) {
                    selectRepresentativeGeminiAccount(switchTarget.accountId)
                }
                isPreStartSwitchInProgress = false
                pendingPreparationSwitch = null
                _uiState.update {
                    it.copy(
                        maintenanceState = MaintenanceState(
                            isBusy = false,
                            message = switchResult.displayMessage
                        )
                    )
                }
                val postSwitchStep = if (isRemote) "S25 FE로 요청 전송 중" else "자동화 준비 중"
                handleAutomationState(AutomationRunState.Running(postSwitchStep))
            }

            if (isRemote) {
                executeRemoteAutomationRequest(request)
            } else {
                executeLocalAutomationRequest(request)
            }
        }
        automationPreparationJob = job
        job.invokeOnCompletion {
            if (automationPreparationJob == job) {
                automationPreparationJob = null
            }
        }
    }

    private suspend fun executeRemoteAutomationRequest(request: AutomationRunRequest) {
        val result = executeAutomation.executeRemote(request)
        if (result is RemoteActionResult.Failure) {
            handleAutomationState(
                state = AutomationRunState.Failure(result.message),
                markFailureCleanup = false
            )
        }
    }

    private suspend fun executeLocalAutomationRequest(request: AutomationRunRequest) {
        try {
            executeAutomation.executeLocal(request)
        } catch (error: CancellationException) {
            handleAutomationState(AutomationRunState.Stopped)
            throw error
        } catch (error: Exception) {
            handleAutomationState(
                state = AutomationRunState.Failure(error.message ?: "자동화 준비 중 오류가 발생했습니다."),
                markFailureCleanup = false
            )
        }
    }


    override fun cancelAutomation() {
        scheduledStartJob?.cancel()
        scheduledStartJob = null
        _uiState.update {
            it.copy(
                isMemoryCleanupScheduled = false,
                isStartScheduled = false,
                isPreStartCleanupInProgress = false
            )
        }
        isPreStartCleanupInProgress = false
        val pendingPrep = pendingPreparationSwitch
        pendingPreparationSwitch = null
        if (pendingPrep != null) {
            clearPendingSwitchIfMatches(pendingPrep)
        }
        val wasRemoteRunActive = isRemoteRunActive
        isRemoteRunActive = false
        val preparationJob = automationPreparationJob
        val isPreparationActive = preparationJob?.isActive == true
        automationPreparationJob = null
        preparationJob?.cancel()

        executeAutomation.cancel(
            mode = _uiState.value.automationMode,
            isRemoteRunActive = wasRemoteRunActive,
            isPreparationActive = isPreparationActive,
            onStateChange = ::handleAutomationState,
            onCancelLocal = { automation.cancel() }
        )
    }

    override fun onAutomationModeSelected(mode: AutomationMode) {
        if (_uiState.value.isRunning || _uiState.value.isVariationRunning) return
        isRemoteRunActive = false
        if (mode != AutomationMode.SENDER) {
            _uiState.update {
                val nextPending = if (it.pendingSenderAccountSwitch != null) null else it.pendingSenderAccountSwitch
                val nextConfirming = if (mode == AutomationMode.RECEIVER) null else it.confirmingRecommendedSwitchAccountId
                if (nextPending != it.pendingSenderAccountSwitch || nextConfirming != it.confirmingRecommendedSwitchAccountId) {
                    it.copy(
                        pendingSenderAccountSwitch = nextPending,
                        confirmingRecommendedSwitchAccountId = nextConfirming
                    )
                } else {
                    it
                }
            }
        }
        handleAutomationState(AutomationRunState.Idle)
        manageRemoteAutomation.selectMode(mode)
    }

    override fun disconnectRemoteDevice() {
        if (_uiState.value.isDisconnectingRemote) return
        if (_uiState.value.remoteAutomationStatus.automationState is AutomationRunState.Running) {
            _uiState.update {
                it.copy(
                    remoteDisconnectMessage = "원격 자동화를 중지한 뒤 연결을 끊어주세요.",
                    remoteFeedbackIsError = true
                )
            }
            return
        }
        scope.launch {
            _uiState.update {
                it.copy(
                    isDisconnectingRemote = true,
                    remoteDisconnectMessage = "",
                    remoteFeedbackIsError = false
                )
            }
            val result = manageRemoteAutomation.disconnect()
            val message = when (result) {
                is RemoteActionResult.Success -> "원격 연결을 끊었습니다."
                is RemoteActionResult.Failure -> result.message
            }
            _uiState.update {
                it.copy(
                    isDisconnectingRemote = false,
                    remoteDisconnectMessage = message,
                    remoteFeedbackIsError = result is RemoteActionResult.Failure
                )
            }
        }
    }

    fun onForegroundResumed() {
        manageRemoteAutomation.onForegroundResumed()
        if (!_uiState.value.isRunning && _uiState.value.multiGeminiUsageState.accounts.isNotEmpty()) {
            multiGeminiUsageRepository?.triggerRefreshRepresentativeIfStale()
        }
    }

    fun onBackgroundPaused() {
        if (!isInitialStateLoaded) return
        draftAutoSaveJob?.cancel()
        draftAutoSaveJob = null
        val latestText = promptEditor.currentPromptTemplateText()
        if (latestText == lastPersistedDraftText) return
        scope.launch {
            persistDraft(latestText)
        }
    }

    override fun retryRemoteConnection() {
        if (_uiState.value.isRetryingRemote) return
        isRemoteRunActive = false
        isPreStartCleanupInProgress = false
        scheduledStartJob?.cancel()
        scheduledStartJob = null
        automationPreparationJob?.cancel()
        automationPreparationJob = null
        maintenanceJob?.cancel()
        maintenanceJob = null
        // 빠른 연타 시 코루틴 시작 전에 중복 진입하지 않도록 isRetryingRemote를 즉시 반영합니다.
        handleAutomationState(
            AutomationRunState.Idle,
            additionalUpdate = {
                it.copy(
                    isRetryingRemote = true,
                    remoteDisconnectMessage = "",
                    remoteFeedbackIsError = false,
                    isMemoryCleanupScheduled = false,
                    isStartScheduled = false,
                    isPreStartCleanupInProgress = false,
                    maintenanceState = MaintenanceState(),
                    switchingGeminiAccountId = null,
                    isSwitchingFromRecommendation = false
                )
            }
        )
        scope.launch {
            val result = manageRemoteAutomation.retryConnection()
            val isError = result is RemoteActionResult.Failure
            val feedbackMessage = when (result) {
                is RemoteActionResult.Success -> {
                    val latestRemote = manageRemoteAutomation.status.value
                    if (latestRemote.mode == AutomationMode.SENDER &&
                        latestRemote.discoveredDeviceName.isNotBlank()
                    ) {
                        "${formatCompactRemoteDeviceName(latestRemote.discoveredDeviceName)} 연결됨"
                    } else {
                        "연결을 새로고침했습니다."
                    }
                }
                is RemoteActionResult.Failure -> result.message
            }
            _uiState.update { current ->
                current.copy(
                    isRetryingRemote = false,
                    remoteDisconnectMessage = feedbackMessage,
                    remoteFeedbackIsError = isError,
                    snackbarMessage = if (!current.showSettings) {
                        createSnackbarMessage(feedbackMessage)
                    } else {
                        current.snackbarMessage
                    }
                )
            }
        }
    }

    private fun loadInitialState() {
        scope.launch {
            val (initialState, report, candidatesAndSnippets) = withContext(dispatchers.io) {
                val instructionConfig = automationSettingsStore?.promptInstructionConfig?.first()
                    ?: PromptInstructionConfig.DEFAULT
                val variationConfig = automationSettingsStore?.variationPromptConfig?.first()
                    ?: VariationPromptConfig.DEFAULT
                val cotDebugPromptConfig = automationSettingsStore?.cotDebugPromptConfig?.first()
                    ?: CotDebugPromptConfig.DEFAULT
                val geminiSidebarOpenMode = automationSettingsStore?.geminiSidebarOpenMode?.first()
                    ?: AppDefaults.DEFAULT_GEMINI_SIDEBAR_OPEN_MODE
                val autoMemoryCleanupEnabled = automationSettingsStore?.autoMemoryCleanupEnabled?.first()
                    ?: AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_ENABLED
                val autoMemoryCleanupThreshold = automationSettingsStore?.autoMemoryCleanupThreshold?.first()
                    ?: AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_THRESHOLD
                val cumulativeGeminiCount = automationSettingsStore?.geminiGenerationCountSinceCleanup?.first()
                    ?: 0
                val requiresGeminiMemoryCleanupAfterFailure =
                    automationSettingsStore?.geminiMemoryCleanupRequiredAfterFailure?.first() ?: false
                val loadedPresets = runCatching {
                    promptExperimentRepository?.loadPresets().orEmpty()
                }.getOrDefault(emptyList()).ifEmpty {
                    listOf(PromptExperimentPolicy.defaultPreset())
                }
                val savedActivePresetId = runCatching {
                    promptExperimentRepository?.loadActivePresetId()
                }.getOrNull()
                val resolvedActivePresetId = loadedPresets.firstOrNull { it.id == savedActivePresetId }?.id
                    ?: loadedPresets.first().id
                Triple(
                    AutomationInitialState(
                        lastRunSnapshot = lastRunSnapshotStore.load(),
                        draftPrompt = lastRunSnapshotStore.loadDraft(),
                        historyItems = promptHistoryStore?.load().orEmpty(),
                        instructionConfig = instructionConfig,
                        variationConfig = variationConfig,
                        cotDebugPromptConfig = cotDebugPromptConfig,
                        geminiSidebarOpenMode = geminiSidebarOpenMode,
                        autoMemoryCleanupEnabled = autoMemoryCleanupEnabled,
                        autoMemoryCleanupThreshold = autoMemoryCleanupThreshold,
                        cumulativeGeminiGenerationCount = cumulativeGeminiCount,
                        requiresGeminiMemoryCleanupAfterFailure = requiresGeminiMemoryCleanupAfterFailure,
                        experimentPresets = loadedPresets,
                        activeExperimentPresetId = resolvedActivePresetId
                    ),
                    checkEnvironmentStatus.check(),
                    snippetCoordinator.loadSortedCandidatesAndSnippets()
                )
            }
            val catalog = candidatesAndSnippets
            val snapshot = initialState.lastRunSnapshot
            val draftPrompt = initialState.draftPrompt
            val history = initialState.historyItems
            val defaultRepeat = AppDefaults.DEFAULT_REPEAT_COUNT.toString()
            val currentPromptBeforeRestore = _uiState.value.promptTemplate
            val shouldRestoreDraft = currentPromptBeforeRestore.isBlank() &&
                !draftPrompt.isNullOrBlank() &&
                draftPrompt != snapshot?.promptTemplate
            val restoredPrompt = currentPromptBeforeRestore.ifBlank {
                if (shouldRestoreDraft) draftPrompt.orEmpty() else snapshot?.promptTemplate.orEmpty()
            }
            lastExecutedPromptTemplate = snapshot?.promptTemplate
            lastPersistedDraftText = restoredPrompt

            promptEditor.updateAutocompleteCandidates(catalog.candidates)
            promptEditor.restorePrompt(restoredPrompt)
            promptEditor.syncHistoryItems(history.map { it.prompt })
            isInitialStateLoaded = true
            if (shouldRestoreDraft) {
                emitSnackbar(DRAFT_RESTORED_MESSAGE)
            }

            _uiState.update {
                it.copy(
                    promptTemplate = restoredPrompt,
                    repeatCountText = if (it.repeatCountText == defaultRepeat) snapshot?.repeatCountText?.ifBlank { defaultRepeat } ?: defaultRepeat else it.repeatCountText,
                    selectedTargetApp = snapshot?.targetApp ?: it.selectedTargetApp,
                    flowImageCount = snapshot?.flowImageCount ?: it.flowImageCount,
                    environmentStatus = report.status,
                    environmentSetupInfo = report.setupInfo,
                    promptSnippets = catalog.snippets,
                    promptSnippetCategories = catalog.categories,
                    experimentPresets = initialState.experimentPresets,
                    activeExperimentPresetId = initialState.activeExperimentPresetId,
                    promptInstructionConfig = initialState.instructionConfig,
                    variationPromptConfig = initialState.variationConfig,
                    cotDebugPromptConfig = initialState.cotDebugPromptConfig,
                    geminiSidebarOpenMode = initialState.geminiSidebarOpenMode,
                    autoMemoryCleanupEnabled = initialState.autoMemoryCleanupEnabled,
                    autoMemoryCleanupThresholdText = initialState.autoMemoryCleanupThreshold.toString(),
                    cumulativeGeminiGenerationCount = initialState.cumulativeGeminiGenerationCount,
                    requiresGeminiMemoryCleanupAfterFailure = initialState.requiresGeminiMemoryCleanupAfterFailure
                )
            }
            val restoredState = uiState.value
            _automationBarUiState.value = AutomationBarUiState(
                repeatCountText = restoredState.repeatCountText,
                automationState = restoredState.automationState
            )
        }
    }

    private fun handleAutomationState(
        state: AutomationRunState,
        additionalUpdate: ((AutomationUiState) -> AutomationUiState)? = null,
        markFailureCleanup: Boolean = true
    ) {
        if (_uiState.value.automationMode == AutomationMode.SENDER && isRemoteRunActive) {
            when (state) {
                is AutomationRunState.Failure -> {
                    isRemoteRunActive = false
                    soundAlertGateway.playShortAlert()
                }
                AutomationRunState.Success,
                AutomationRunState.Stopped -> {
                    isRemoteRunActive = false
                }
                else -> Unit
            }
        }
        _uiState.update { current ->
            val withAdditional = additionalUpdate?.invoke(current) ?: current
            val coarseState = withAdditional.automationState.coarseAutomationStateFor(state)
            if (withAdditional.automationState == coarseState && additionalUpdate == null) {
                withAdditional
            } else {
                withAdditional.copy(automationState = coarseState)
            }
        }
        _automationBarUiState.update {
            if (it.automationState == state) it else it.copy(automationState = state)
        }

        if (state is AutomationRunState.Running) {
            state.currentIndex?.let { idx ->
                if (idx > activeRunMaxIndex) {
                    activeRunMaxIndex = idx
                }
            }
            state.totalCount?.let { total ->
                if (total > 0) {
                    activeRunRequestedCount = total
                }
            }
        }

        var shouldExecuteScheduledCleanup = false
        var shouldExecuteScheduledStart = false
        var scheduledStartNeedsCleanup = false
        if (state.isTerminal()) {
            val completedTargetApp = activeRunTargetApp
            val wasPreStartPreparation = isPreStartCleanupInProgress || isPreStartSwitchInProgress
            val completedUsageRefreshAccountId = activeRunUsageRefreshAccountId
                ?: _uiState.value.multiGeminiUsageState.representativeAccount?.profile?.id
            val completedBaseline = activeRunUsageBaseline
            activeRunTargetApp = null
            isPreStartCleanupInProgress = false
            isPreStartSwitchInProgress = false
            pendingPreparationSwitch = null
            activeRunUsageRefreshAccountId = null
            activeRunUsageBaseline = null

            val generatedInSession = if (!wasPreStartPreparation && completedTargetApp == AutomationTargetApp.GEMINI) {
                when (state) {
                    AutomationRunState.Success -> activeRunRequestedCount.coerceAtLeast(activeRunMaxIndex)
                    is AutomationRunState.Failure,
                    AutomationRunState.Stopped -> (activeRunMaxIndex - 1).coerceAtLeast(0)
                    else -> 0
                }
            } else {
                0
            }

            val shouldMarkCleanupAfterFailure = markFailureCleanup &&
                !wasPreStartPreparation &&
                completedTargetApp == AutomationTargetApp.GEMINI &&
                state is AutomationRunState.Failure
            var updatedCumulativeCount: Int? = null
            var didEnableCleanupAfterFailure = false
            _uiState.update { current ->
                val nextCount = if (generatedInSession > 0) {
                    (current.cumulativeGeminiGenerationCount + generatedInSession).also {
                        updatedCumulativeCount = it
                    }
                } else {
                    current.cumulativeGeminiGenerationCount
                }
                val nextRequiresCleanupAfterFailure = if (shouldMarkCleanupAfterFailure) {
                    if (!current.requiresGeminiMemoryCleanupAfterFailure) {
                        didEnableCleanupAfterFailure = true
                    }
                    true
                } else {
                    current.requiresGeminiMemoryCleanupAfterFailure
                }
                val canTriggerScheduledStart = current.isStartScheduled &&
                    state == AutomationRunState.Success &&
                    !wasPreStartPreparation
                if (canTriggerScheduledStart) {
                    shouldExecuteScheduledStart = true
                    if (current.isMemoryCleanupScheduled) {
                        scheduledStartNeedsCleanup = true
                    }
                } else if (current.isMemoryCleanupScheduled) {
                    if (state == AutomationRunState.Success || state is AutomationRunState.Failure) {
                        shouldExecuteScheduledCleanup = true
                    }
                }
                val needsStateCopy = current.isMemoryCleanupScheduled ||
                    current.isStartScheduled ||
                    current.isPreStartCleanupInProgress ||
                    nextCount != current.cumulativeGeminiGenerationCount ||
                    nextRequiresCleanupAfterFailure != current.requiresGeminiMemoryCleanupAfterFailure
                if (needsStateCopy) {
                    current.copy(
                        isMemoryCleanupScheduled = false,
                        isStartScheduled = false,
                        isPreStartCleanupInProgress = false,
                        cumulativeGeminiGenerationCount = nextCount,
                        requiresGeminiMemoryCleanupAfterFailure = nextRequiresCleanupAfterFailure
                    )
                } else {
                    current
                }
            }

            updatedCumulativeCount?.let { count ->
                scope.launch {
                    automationSettingsStore?.setGeminiGenerationCountSinceCleanup(count)
                }
            }
            if (didEnableCleanupAfterFailure) {
                scope.launch {
                    automationSettingsStore?.setGeminiMemoryCleanupRequiredAfterFailure(true)
                }
            }

            if (!wasPreStartPreparation && (completedTargetApp == AutomationTargetApp.GEMINI || completedTargetApp == null)) {
                val cleanupFirst = shouldExecuteScheduledCleanup
                shouldExecuteScheduledCleanup = false
                schedulePostAutomationUsageRefresh(
                    accountId = completedUsageRefreshAccountId,
                    baseline = completedBaseline,
                    cleanupFirst = cleanupFirst
                )
            }
        }

        if (shouldExecuteScheduledStart) {
            scheduledStartJob?.cancel()
            scheduledStartJob = scope.launch {
                delay(300L)
                executeScheduledStart(forceCleanBeforeStart = scheduledStartNeedsCleanup)
            }
        } else if (shouldExecuteScheduledCleanup) {
            scope.launch {
                delay(300L)
                executeCleanDeviceMemory()
            }
        }
    }

    private fun cancelPostAutomationUsageRefresh(accountId: String?) =
        accountUsageCoordinator.cancelPostAutomationUsageRefresh(accountId)

    private fun schedulePostAutomationUsageRefresh(
        accountId: String?,
        baseline: PostRunUsageSnapshot?,
        cleanupFirst: Boolean
    ) = accountUsageCoordinator.schedulePostAutomationUsageRefresh(accountId, baseline, cleanupFirst)

    private fun handleVariationState(state: AutomationRunState) {
        _uiState.update { it.copy(variationAutomationState = state) }
    }

    private fun AutomationRunState.coarseAutomationStateFor(
        nextState: AutomationRunState
    ): AutomationRunState {
        return if (this is AutomationRunState.Running && nextState is AutomationRunState.Running) {
            this
        } else {
            nextState
        }
    }

    private fun scheduleDraftAutoSave(text: String) {
        if (text == lastPersistedDraftText) return
        draftAutoSaveJob?.cancel()
        draftAutoSaveJob = scope.launch {
            if (draftAutoSaveDelayMillis > 0L) {
                delay(draftAutoSaveDelayMillis)
            }
            persistDraft(text)
        }
    }

    private suspend fun persistDraft(text: String) {
        if (text == lastPersistedDraftText) return
        withContext(dispatchers.io) {
            if (text.isBlank() || text == lastExecutedPromptTemplate) {
                lastRunSnapshotStore.clearDraft()
            } else {
                lastRunSnapshotStore.saveDraft(text)
            }
        }
        lastPersistedDraftText = text
    }

    override fun onCleared() {
        super.onCleared()
        draftAutoSaveJob?.cancel()
        draftAutoSaveJob = null
        if (isInitialStateLoaded) {
            val latestText = promptEditor.currentPromptTemplateText()
            if (latestText != lastPersistedDraftText) {
                runCatching {
                    if (latestText.isBlank() || latestText == lastExecutedPromptTemplate) {
                        lastRunSnapshotStore.clearDraft()
                    } else {
                        lastRunSnapshotStore.saveDraft(latestText)
                    }
                }
                lastPersistedDraftText = latestText
            }
        }
        accountUsageCoordinator.clear()
        manageRemoteAutomation.close()
        promptWorkspace?.segmentReplacer = null
        promptWorkspace?.currentPromptProvider = null
    }

    companion object {
        const val DEFAULT_DRAFT_AUTO_SAVE_DELAY_MS = 800L
        const val DRAFT_RESTORED_MESSAGE = "작성 중이던 프롬프트를 복원했습니다."
    }
}
