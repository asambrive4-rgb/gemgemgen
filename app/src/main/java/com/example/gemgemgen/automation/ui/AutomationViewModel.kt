// 역할: 화면 액션 인터페이스 구현, 프롬프트 편집 및 작성 중 Draft 자동 임시 저장·복구, 저장소 안전 이벤트 스낵바 안내, 실험 세트 관리, 상용구/연동 와일드카드 자동완성·롱프레스 직행 편집 및 일괄 치환, 제미나이 사용량 모니터링, 계정 전환 후 자동화 시작·수신 기기 선행 예약 생성·송신 단독 계정 전환, 종료 후 시작 예약 및 메모리 정리를 총괄 관리하는 뷰모델입니다.
package com.example.gemgemgen.automation.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.domain.InstructionTab
import com.example.gemgemgen.automation.domain.PromptExperimentItem
import com.example.gemgemgen.automation.domain.PromptExperimentPolicy
import com.example.gemgemgen.automation.domain.PromptExperimentPreset
import com.example.gemgemgen.automation.domain.PromptHistoryItem
import com.example.gemgemgen.automation.domain.PromptInstructionConfig
import com.example.gemgemgen.automation.domain.PromptSnippet
import com.example.gemgemgen.automation.domain.replaceContent
import com.example.gemgemgen.automation.domain.RepeatCountParser
import com.example.gemgemgen.automation.domain.VariationPromptConfig
import com.example.gemgemgen.automation.domain.WildcardTokenAutocomplete
import com.example.gemgemgen.automation.domain.isTerminal
import com.example.gemgemgen.automation.usecase.AppMaintenanceUseCase
import com.example.gemgemgen.automation.usecase.AutomationRunRequest
import com.example.gemgemgen.automation.usecase.AutomationSettingsRepository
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
import com.example.gemgemgen.usage.domain.GeminiUsageState
import com.example.gemgemgen.usage.domain.PostRunUsageSnapshot
import com.example.gemgemgen.usage.usecase.MultiGeminiUsageRepository
import com.example.gemgemgen.wildcard.usecase.WildcardFileRepository
import com.example.gemgemgen.wildcard.usecase.WildcardLinkedFilesRepository
import com.example.gemgemgen.wildcard.usecase.loadWildcardSets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private data class AutomationInitialState(
    val lastRunSnapshot: LastRunSnapshot?,
    val draftPrompt: String? = null,
    val historyItems: List<PromptHistoryItem>,
    val instructionConfig: PromptInstructionConfig,
    val variationConfig: VariationPromptConfig,
    val geminiSidebarOpenMode: Boolean = AppDefaults.DEFAULT_GEMINI_SIDEBAR_OPEN_MODE,
    val autoMemoryCleanupEnabled: Boolean = AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_ENABLED,
    val autoMemoryCleanupThreshold: Int = AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_THRESHOLD,
    val cumulativeGeminiGenerationCount: Int = 0,
    val experimentPresets: List<PromptExperimentPreset> = listOf(PromptExperimentPolicy.defaultPreset()),
    val activeExperimentPresetId: String = PromptExperimentPolicy.DEFAULT_PRESET_ID
)

private enum class PreStartAccountSwitchScope {
    RECEIVER_ONLY,
    BOTH_SENDER_AND_RECEIVER,
    LOCAL_ONLY
}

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
    private val draftAutoSaveDelayMillis: Long = DEFAULT_DRAFT_AUTO_SAVE_DELAY_MS
) : ViewModel(), AutomationScreenActions {
    private val scope = coroutineScope ?: viewModelScope
    private var automationPreparationJob: Job? = null
    private val postAutomationUsageRefreshJobs = mutableMapOf<String, Job>()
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
    private val snippetMutex = Mutex()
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

    init {
        wildcardLinkedFilesRepository?.let { repo ->
            scope.launch {
                repo.observeLinkedFileNames().collect {
                    refreshAutocompleteCandidates()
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
                store.copyPromptOnStart.collect { enabled ->
                    _uiState.update { it.copy(copyPromptOnStart = enabled) }
                }
            }
            scope.launch {
                store.geminiSidebarOpenMode.collect { enabled ->
                    _uiState.update { it.copy(geminiSidebarOpenMode = enabled) }
                }
            }
            scope.launch {
                store.autoMemoryCleanupEnabled.collect { enabled ->
                    _uiState.update { it.copy(autoMemoryCleanupEnabled = enabled) }
                }
            }
            scope.launch {
                store.autoMemoryCleanupThreshold.collect { threshold ->
                    _uiState.update { it.copy(autoMemoryCleanupThresholdText = threshold.toString()) }
                }
            }
            scope.launch {
                store.geminiGenerationCountSinceCleanup.collect { count ->
                    _uiState.update { it.copy(cumulativeGeminiGenerationCount = count) }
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

    override fun openMultiGeminiUsageDialog() {
        _uiState.update { it.copy(showMultiGeminiUsageDialog = true) }
        val multiState = _uiState.value.multiGeminiUsageState
        if (multiState.accounts.isNotEmpty()) {
            val initialTab = multiState.exclusiveAccountGroup
                ?: multiState.representativeAccount?.profile?.group
                ?: GeminiAccountGroup.MAIN
            multiGeminiUsageRepository?.triggerRefreshStaleAccounts(
                group = initialTab,
                includeRepresentative = true
            )
        }
    }

    override fun closeMultiGeminiUsageDialog() {
        _uiState.update { it.copy(showMultiGeminiUsageDialog = false) }
    }

    override fun addGeminiAccount(
        alias: String,
        email: String,
        accountId: String?,
        group: GeminiAccountGroup
    ) {
        multiGeminiUsageRepository?.triggerAddAccount(
            alias = alias,
            email = email,
            accountId = accountId,
            group = group,
            autoRefresh = true
        )
    }

    override fun updateGeminiAccount(accountId: String, alias: String, email: String) {
        multiGeminiUsageRepository?.triggerUpdateAccountProfile(
            accountId = accountId,
            alias = alias,
            email = email
        )
    }

    override fun removeGeminiAccount(accountId: String) {
        cancelPostAutomationUsageRefresh(accountId)
        _uiState.update { current ->
            if (current.pendingSenderAccountSwitch?.accountId == accountId) {
                current.copy(pendingSenderAccountSwitch = null)
            } else {
                current
            }
        }
        multiGeminiUsageRepository?.triggerRemoveAccount(accountId)
    }

    override fun moveGeminiAccountGroup(accountId: String, targetGroup: GeminiAccountGroup) {
        multiGeminiUsageRepository?.triggerMoveAccountGroup(accountId, targetGroup)
    }

    override fun selectRepresentativeGeminiAccount(accountId: String) {
        multiGeminiUsageRepository?.triggerSelectRepresentativeAccount(accountId)
    }

    override fun toggleGeminiAccountManualExhaustion(accountId: String, isExhausted: Boolean) {
        multiGeminiUsageRepository?.triggerSetAccountManuallyExhausted(accountId, isExhausted)
    }

    override fun toggleGeminiAccountSuspension(accountId: String, isSuspended: Boolean) {
        multiGeminiUsageRepository?.triggerSetAccountSuspended(accountId, isSuspended)
    }

    override fun switchGeminiAccount(accountId: String) {
        val currentState = _uiState.value
        val targetEntry = currentState.multiGeminiUsageState.accounts
            .firstOrNull { it.profile.id == accountId }
        if (targetEntry == null) {
            _uiState.update {
                it.copy(
                    maintenanceState = MaintenanceState(
                        isBusy = false,
                        message = "전환할 계정을 찾지 못했습니다."
                    )
                )
            }
            return
        }

        val profile = targetEntry.profile
        val willStartSwitch = currentState.canSwitchGeminiAccount
        selectRepresentativeGeminiAccount(accountId)
        _uiState.update {
            it.copy(
                showMultiGeminiUsageDialog = false,
                pendingSenderAccountSwitch = if (willStartSwitch) null else it.pendingSenderAccountSwitch
            )
        }

        val mode = _uiState.value.automationMode
        if (mode == AutomationMode.SENDER && willStartSwitch) {
            multiGeminiUsageRepository?.triggerRefreshAccountIfStale(
                accountId = accountId,
                maxAgeMillis = MultiGeminiUsageRepository.DEFAULT_ACCOUNT_SWITCH_STALE_MS
            )
        }
        executeMaintenance(
            canExecute = AutomationUiState::canSwitchGeminiAccount,
            unavailableMessage = AutomationUiText::geminiAccountSwitchUnavailableMessage,
            startingText = AutomationUiText.geminiAccountSwitchStartingText(profile.displayAlias, mode),
            canceledText = AutomationUiText.geminiAccountSwitchCanceledText(mode),
            action = {
                appMaintenance.switchGeminiAccount(
                    email = profile.email,
                    alias = profile.displayAlias,
                    mode = mode
                )
            },
            onSuccess = if (mode != AutomationMode.SENDER) {
                {
                    multiGeminiUsageRepository?.triggerRefreshAccountIfStale(
                        accountId = accountId,
                        maxAgeMillis = MultiGeminiUsageRepository.DEFAULT_ACCOUNT_SWITCH_STALE_MS
                    )
                }
            } else {
                null
            }
        )
    }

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

    override fun switchSenderToPendingAccount() {
        val currentState = _uiState.value
        val pending = currentState.pendingSenderAccountSwitch ?: return
        val blockReason = currentState.senderLocalSwitchUnavailableReason
        if (blockReason != null) {
            _uiState.update {
                it.copy(
                    maintenanceState = MaintenanceState(isBusy = false, message = blockReason),
                    snackbarMessage = createSnackbarMessage(blockReason)
                )
            }
            return
        }

        val targetLabel = pending.displayLabel
        _uiState.update {
            it.copy(
                maintenanceState = MaintenanceState(
                    isBusy = true,
                    message = AutomationUiText.senderLocalAccountSwitchStartingText(targetLabel)
                )
            )
        }
        scope.launch {
            val result = try {
                withContext(dispatchers.io) {
                    appMaintenance.switchLocalGeminiAccount(
                        email = pending.email,
                        alias = targetLabel,
                        returnToHostApp = false
                    )
                }
            } catch (error: CancellationException) {
                _uiState.update {
                    it.copy(
                        maintenanceState = MaintenanceState(
                            isBusy = false,
                            message = AutomationUiText.senderLocalAccountSwitchCanceledText()
                        )
                    )
                }
                throw error
            } catch (error: Exception) {
                MaintenanceResult.Failure(error.message ?: "송신 기기 계정 전환 중 오류가 발생했습니다.")
            }

            if (result is MaintenanceResult.Success) {
                selectRepresentativeGeminiAccount(pending.accountId)
                multiGeminiUsageRepository?.triggerRefreshAccountIfStale(
                    accountId = pending.accountId,
                    maxAgeMillis = MultiGeminiUsageRepository.DEFAULT_ACCOUNT_SWITCH_STALE_MS
                )
                _uiState.update { current ->
                    current.copy(
                        pendingSenderAccountSwitch = if (current.pendingSenderAccountSwitch == pending) {
                            null
                        } else {
                            current.pendingSenderAccountSwitch
                        },
                        maintenanceState = MaintenanceState(
                            isBusy = false,
                            message = result.displayMessage
                        )
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        maintenanceState = MaintenanceState(
                            isBusy = false,
                            message = result.displayMessage
                        ),
                        snackbarMessage = createSnackbarMessage(result.displayMessage)
                    )
                }
            }
        }
    }

    override fun dismissPendingSenderAccountSwitch() {
        _uiState.update {
            if (it.pendingSenderAccountSwitch == null) it else it.copy(pendingSenderAccountSwitch = null)
        }
    }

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

    private fun clearPendingSwitchIfMatches(target: PendingSenderAccountSwitch?) {
        if (target == null) return
        _uiState.update { current ->
            if (current.pendingSenderAccountSwitch == target) {
                current.copy(pendingSenderAccountSwitch = null)
            } else {
                current
            }
        }
    }

    override fun refreshGeminiAccountUsage(accountId: String) {
        multiGeminiUsageRepository?.triggerRefreshAccount(accountId)
    }

    override fun refreshRepresentativeGeminiUsage() {
        multiGeminiUsageRepository?.triggerRefreshRepresentativeAccount()
    }

    override fun refreshAllGeminiUsage(prioritizedGroup: GeminiAccountGroup?) {
        multiGeminiUsageRepository?.triggerRefreshAll(
            prioritizedGroup = prioritizedGroup,
            skipFreshWithinMillis = 0L
        )
    }

    override fun refreshStaleGeminiUsageForGroup(group: GeminiAccountGroup) {
        multiGeminiUsageRepository?.triggerRefreshStaleAccounts(
            group = group,
            includeRepresentative = false
        )
    }

    override fun setGeminiExclusiveAccountGroup(group: GeminiAccountGroup?) {
        multiGeminiUsageRepository?.triggerSetExclusiveAccountGroup(group)
    }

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

    override fun openVariationPromptConfigDialog() =
        _uiState.update { it.copy(showVariationPromptConfigDialog = true) }

    override fun closeVariationPromptConfigDialog() =
        _uiState.update { it.copy(showVariationPromptConfigDialog = false) }

    override fun saveVariationPromptConfig(config: VariationPromptConfig) {
        scope.launch {
            automationSettingsStore?.setVariationPromptConfig(config)
        }
        _uiState.update {
            it.copy(
                variationPromptConfig = config,
                showVariationPromptConfigDialog = false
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


    private data class SnippetCatalogSnapshot(
        val candidates: List<WildcardTokenAutocomplete.Candidate>,
        val snippets: List<PromptSnippet>,
        val categories: List<String>
    )

    /** 와일드카드 폴더, 상용구 및 카테고리 목록으로 추천 후보를 다시 읽는다. */
    fun refreshAutocompleteCandidates() {
        scope.launch {
            val catalog = withContext(dispatchers.io) {
                loadSortedCandidatesAndSnippets()
            }
            promptEditor.updateAutocompleteCandidates(catalog.candidates)
            _uiState.update { state ->
                state.copy(
                    promptSnippets = catalog.snippets,
                    promptSnippetCategories = catalog.categories
                )
            }
        }
    }

    private fun loadSortedCandidatesAndSnippets(): SnippetCatalogSnapshot {
        val wildcardCandidates = runCatching {
            WildcardTokenAutocomplete.candidatesFromFileNames(
                wildcardFileRepository?.listFiles().orEmpty().map { it.fileName }
            )
        }.getOrDefault(emptyList())
        val snippets = runCatching { promptSnippetRepository?.load().orEmpty() }.getOrDefault(emptyList())
        val storedCategories = runCatching { promptSnippetRepository?.loadCategories().orEmpty() }.getOrDefault(emptyList())
        val mergedCategories = mergeSnippetCategories(storedCategories, snippets)
        val snippetCandidates = WildcardTokenAutocomplete.candidatesFromSnippets(snippets)
        val linkedFileNames = runCatching { wildcardLinkedFilesRepository?.getLinkedFileNames().orEmpty() }.getOrDefault(emptySet())
        val linkedSets = if (linkedFileNames.isNotEmpty()) {
            runCatching { wildcardFileRepository?.loadWildcardSets(linkedFileNames).orEmpty() }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val wildcardItemCandidates = WildcardTokenAutocomplete.candidatesFromWildcardSets(linkedSets)
        val combined = (wildcardCandidates + snippetCandidates + wildcardItemCandidates).sortedWith(
            WildcardTokenAutocomplete.CANDIDATE_COMPARATOR
        )
        return SnippetCatalogSnapshot(
            candidates = combined,
            snippets = snippets,
            categories = mergedCategories
        )
    }

    private fun mergeSnippetCategories(
        storedCategories: List<String>,
        snippets: List<PromptSnippet>
    ): List<String> {
        val result = mutableListOf<String>()
        storedCategories.forEach { cat ->
            val trimmed = cat.trim()
            if (trimmed.isNotEmpty() && result.none { it.equals(trimmed, ignoreCase = true) }) {
                result.add(trimmed)
            }
        }
        snippets.forEach { snippet ->
            val trimmed = snippet.category.trim()
            if (trimmed.isNotEmpty() && result.none { it.equals(trimmed, ignoreCase = true) }) {
                result.add(trimmed)
            }
        }
        return result
    }

    override fun showPromptSnippetDialog() {
        _uiState.update {
            it.copy(
                showPromptSnippetDialog = true,
                initialEditingSnippetId = null
            )
        }
    }

    override fun dismissPromptSnippetDialog() {
        _uiState.update {
            it.copy(
                showPromptSnippetDialog = false,
                initialEditingSnippetId = null
            )
        }
    }

    override fun onEditSuggestionCandidate(candidate: WildcardTokenAutocomplete.Candidate) {
        if (candidate.type != WildcardTokenAutocomplete.Candidate.Type.SNIPPET) return
        val matchedSnippet = _uiState.value.promptSnippets.firstOrNull {
            it.shortcut.trim().equals(candidate.name.trim(), ignoreCase = true)
        } ?: return
        _uiState.update {
            it.copy(
                showPromptSnippetDialog = true,
                initialEditingSnippetId = matchedSnippet.id
            )
        }
    }

    private fun mutateSnippets(block: () -> Unit) {
        scope.launch {
            snippetMutex.withLock {
                withContext(dispatchers.io) {
                    block()
                }
            }
            refreshAutocompleteCandidates()
        }
    }

    override fun addPromptSnippet(
        shortcut: String,
        additionalShortcuts: List<String>,
        content: String,
        category: String
    ) {
        mutateSnippets {
            val trimmedCategory = category.trim()
            val cleanedShortcut = shortcut.trim()
            val cleanedAdditional = additionalShortcuts
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(cleanedShortcut, ignoreCase = true) }
                .distinctBy { it.lowercase() }
            val current = promptSnippetRepository?.load().orEmpty().toMutableList()
            current.removeAll { it.shortcut.equals(cleanedShortcut, ignoreCase = true) }
            current.add(
                PromptSnippet(
                    shortcut = cleanedShortcut,
                    additionalShortcuts = cleanedAdditional,
                    content = content.trim(),
                    category = trimmedCategory
                )
            )
            promptSnippetRepository?.save(current)
            if (trimmedCategory.isNotEmpty()) {
                val categories = promptSnippetRepository?.loadCategories().orEmpty().toMutableList()
                if (categories.none { it.equals(trimmedCategory, ignoreCase = true) }) {
                    categories.add(trimmedCategory)
                    promptSnippetRepository?.saveCategories(categories)
                }
            }
        }
    }

    override fun deletePromptSnippet(id: String) {
        mutateSnippets {
            val current = promptSnippetRepository?.load().orEmpty().toMutableList()
            current.removeAll { it.id == id }
            promptSnippetRepository?.save(current)
        }
    }

    override fun updatePromptSnippet(
        id: String,
        shortcut: String,
        additionalShortcuts: List<String>,
        content: String,
        category: String
    ) {
        mutateSnippets {
            val trimmedCategory = category.trim()
            val cleanedShortcut = shortcut.trim()
            val cleanedAdditional = additionalShortcuts
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(cleanedShortcut, ignoreCase = true) }
                .distinctBy { it.lowercase() }
            val current = promptSnippetRepository?.load().orEmpty().toMutableList()
            val index = current.indexOfFirst { it.id == id }
            if (index != -1) {
                current[index] = current[index].copy(
                    shortcut = cleanedShortcut,
                    additionalShortcuts = cleanedAdditional,
                    content = content.trim(),
                    category = trimmedCategory
                )
                promptSnippetRepository?.save(current)
            }
            if (trimmedCategory.isNotEmpty()) {
                val categories = promptSnippetRepository?.loadCategories().orEmpty().toMutableList()
                if (categories.none { it.equals(trimmedCategory, ignoreCase = true) }) {
                    categories.add(trimmedCategory)
                    promptSnippetRepository?.saveCategories(categories)
                }
            }
        }
    }

    override fun batchReplacePromptSnippets(searchText: String, replacementText: String) {
        mutateSnippets {
            val current = promptSnippetRepository?.load().orEmpty()
            val (updated, changedCount) = current.replaceContent(searchText, replacementText)
            if (changedCount > 0) {
                promptSnippetRepository?.save(updated)
            }
        }
    }

    override fun addPromptSnippetCategory(category: String) {
        val trimmed = category.trim()
        if (trimmed.isEmpty()) return
        mutateSnippets {
            val current = promptSnippetRepository?.loadCategories().orEmpty().toMutableList()
            if (current.none { it.equals(trimmed, ignoreCase = true) }) {
                current.add(trimmed)
                promptSnippetRepository?.saveCategories(current)
            }
        }
    }

    override fun renamePromptSnippetCategory(oldCategory: String, newCategory: String) {
        val oldTrimmed = oldCategory.trim()
        val newTrimmed = newCategory.trim()
        if (oldTrimmed.isEmpty() || newTrimmed.isEmpty()) return
        mutateSnippets {
            val currentCategories = promptSnippetRepository?.loadCategories().orEmpty().toMutableList()
            val index = currentCategories.indexOfFirst { it.equals(oldTrimmed, ignoreCase = true) }
            if (index != -1) {
                val duplicateIndex = currentCategories.indexOfFirst {
                    it.equals(newTrimmed, ignoreCase = true)
                }
                if (duplicateIndex != -1 && duplicateIndex != index) {
                    currentCategories.removeAt(index)
                } else {
                    currentCategories[index] = newTrimmed
                }
                promptSnippetRepository?.saveCategories(currentCategories)
            }

            val currentSnippets = promptSnippetRepository?.load().orEmpty()
            var changed = false
            val updatedSnippets = currentSnippets.map { snippet ->
                if (snippet.category.trim().equals(oldTrimmed, ignoreCase = true)) {
                    changed = true
                    snippet.copy(category = newTrimmed)
                } else {
                    snippet
                }
            }
            if (changed) {
                promptSnippetRepository?.save(updatedSnippets)
            }
        }
    }

    override fun deletePromptSnippetCategory(category: String) {
        val trimmed = category.trim()
        if (trimmed.isEmpty()) return
        mutateSnippets {
            val currentCategories = promptSnippetRepository?.loadCategories().orEmpty()
                .filterNot { it.equals(trimmed, ignoreCase = true) }
            promptSnippetRepository?.saveCategories(currentCategories)

            // 소속 상용구들은 삭제하지 않고 안전하게 '미분류("")' 상태로 전환
            val currentSnippets = promptSnippetRepository?.load().orEmpty()
            var changed = false
            val updatedSnippets = currentSnippets.map { snippet ->
                if (snippet.category.trim().equals(trimmed, ignoreCase = true)) {
                    changed = true
                    snippet.copy(category = "")
                } else {
                    snippet
                }
            }
            if (changed) {
                promptSnippetRepository?.save(updatedSnippets)
            }
        }
    }

    override fun movePromptSnippetCategory(category: String, delta: Int) {
        val trimmed = category.trim()
        if (trimmed.isEmpty()) return
        mutateSnippets {
            val current = promptSnippetRepository?.loadCategories().orEmpty()
            val fromIndex = current.indexOfFirst { it.equals(trimmed, ignoreCase = true) }
            val updated = PromptExperimentPolicy.moveElement(current, fromIndex, delta)
            if (updated != current) {
                promptSnippetRepository?.saveCategories(updated)
            }
        }
    }

    override fun reorderPromptSnippetCategories(fromIndex: Int, toIndex: Int) {
        mutateSnippets {
            val current = promptSnippetRepository?.loadCategories().orEmpty()
            val updated = PromptExperimentPolicy.moveElementTo(current, fromIndex, toIndex)
            if (updated != current) {
                promptSnippetRepository?.saveCategories(updated)
            }
        }
    }

    // =========================================================================
    // 프롬프트 실험 (연금술) 액션 구현
    // =========================================================================

    override fun toggleExperimentMode() {
        _uiState.update { state ->
            val nextMode = !state.isExperimentMode
            state.copy(isExperimentMode = nextMode)
        }
    }

    override fun showExperimentDialog() {
        _uiState.update { it.copy(showExperimentDialog = true) }
    }

    override fun dismissExperimentDialog() {
        _uiState.update { it.copy(showExperimentDialog = false) }
    }

    override fun selectExperimentPreset(presetId: String) {
        val presets = _uiState.value.experimentPresets
        val target = presets.firstOrNull { it.id == presetId } ?: return
        _uiState.update { state ->
            val keepItem = target.items.any { it.id == state.selectedExperimentItemId }
            state.copy(
                activeExperimentPresetId = target.id,
                selectedExperimentItemId = if (keepItem) state.selectedExperimentItemId else null
            )
        }
        scope.launch {
            withContext(dispatchers.io) {
                promptExperimentRepository?.saveActivePresetId(target.id)
            }
        }
    }

    override fun selectExperimentItem(itemId: String?) {
        _uiState.update { state ->
            val nextId = if (state.selectedExperimentItemId == itemId) null else itemId
            state.copy(selectedExperimentItemId = nextId)
        }
    }

    override fun insertExperimentTag() {
        promptEditor.insertTextAtCursor(PromptExperimentPolicy.EXPERIMENT_TAG)
    }

    override fun addExperimentPreset(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val newPreset = PromptExperimentPreset(name = trimmed)
        val updated = _uiState.value.experimentPresets + newPreset
        _uiState.update {
            it.copy(
                experimentPresets = updated,
                activeExperimentPresetId = newPreset.id,
                selectedExperimentItemId = null
            )
        }
        persistExperimentPresets(updated, activePresetId = newPreset.id)
    }

    override fun updateExperimentPreset(presetId: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val updated = _uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) preset.copy(name = trimmed) else preset
        }
        _uiState.update { it.copy(experimentPresets = updated) }
        persistExperimentPresets(updated)
    }

    override fun deleteExperimentPreset(presetId: String) {
        val current = _uiState.value.experimentPresets
        val remaining = current.filterNot { it.id == presetId }
            .ifEmpty { listOf(PromptExperimentPolicy.defaultPreset()) }
        val nextActiveId = if (_uiState.value.activeExperimentPresetId == presetId) {
            remaining.first().id
        } else {
            _uiState.value.activeExperimentPresetId
        }
        val nextActivePreset = remaining.firstOrNull { it.id == nextActiveId } ?: remaining.first()
        val keepSelected = nextActivePreset.items.any { it.id == _uiState.value.selectedExperimentItemId }
        _uiState.update {
            it.copy(
                experimentPresets = remaining,
                activeExperimentPresetId = nextActivePreset.id,
                selectedExperimentItemId = if (keepSelected) it.selectedExperimentItemId else null
            )
        }
        persistExperimentPresets(remaining, activePresetId = nextActivePreset.id)
    }

    override fun moveExperimentPreset(presetId: String, delta: Int) {
        val current = _uiState.value.experimentPresets
        val fromIndex = current.indexOfFirst { it.id == presetId }
        val updated = PromptExperimentPolicy.moveElement(current, fromIndex, delta)
        if (updated == current) return
        _uiState.update { it.copy(experimentPresets = updated) }
        persistExperimentPresets(updated)
    }

    override fun reorderExperimentPresets(fromIndex: Int, toIndex: Int) {
        val current = _uiState.value.experimentPresets
        val updated = PromptExperimentPolicy.moveElementTo(current, fromIndex, toIndex)
        if (updated == current) return
        _uiState.update { it.copy(experimentPresets = updated) }
        persistExperimentPresets(updated)
    }

    override fun resetExperimentPresetItems(presetId: String) {
        val updated = _uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                if (preset.id == PromptExperimentPolicy.DEFAULT_PRESET_ID) {
                    PromptExperimentPolicy.defaultPreset()
                } else {
                    preset.copy(items = emptyList())
                }
            } else preset
        }
        _uiState.update { state ->
            val clearSelected = state.activeExperimentPresetId == presetId
            state.copy(
                experimentPresets = updated,
                selectedExperimentItemId = if (clearSelected) null else state.selectedExperimentItemId
            )
        }
        persistExperimentPresets(updated)
    }

    override fun addExperimentItem(presetId: String, content: String) {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return
        val newItem = PromptExperimentItem(content = trimmed)
        val updated = _uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                preset.copy(items = preset.items + newItem)
            } else {
                preset
            }
        }
        _uiState.update { state ->
            val nextSelected = state.selectedExperimentItemId ?: newItem.id.takeIf { state.activeExperimentPresetId == presetId }
            state.copy(
                experimentPresets = updated,
                selectedExperimentItemId = nextSelected
            )
        }
        persistExperimentPresets(updated)
    }

    override fun addExperimentItemsBatch(presetId: String, contents: List<String>) {
        val validContents = contents.map { it.trim() }.filter { it.isNotEmpty() }
        if (validContents.isEmpty()) return
        val newItems = validContents.map { PromptExperimentItem(content = it) }
        val updated = _uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                preset.copy(items = preset.items + newItems)
            } else {
                preset
            }
        }
        _uiState.update { state ->
            val nextSelected = state.selectedExperimentItemId ?: newItems.first().id.takeIf { state.activeExperimentPresetId == presetId }
            state.copy(
                experimentPresets = updated,
                selectedExperimentItemId = nextSelected
            )
        }
        persistExperimentPresets(updated)
    }

    override fun updateExperimentItem(presetId: String, itemId: String, content: String) {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return
        val updated = _uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                preset.copy(
                    items = preset.items.map { item ->
                        if (item.id == itemId) item.copy(content = trimmed) else item
                    }
                )
            } else {
                preset
            }
        }
        _uiState.update { it.copy(experimentPresets = updated) }
        persistExperimentPresets(updated)
    }

    override fun deleteExperimentItem(presetId: String, itemId: String) {
        val updated = _uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                preset.copy(items = preset.items.filterNot { it.id == itemId })
            } else {
                preset
            }
        }
        _uiState.update { state ->
            state.copy(
                experimentPresets = updated,
                selectedExperimentItemId = if (state.selectedExperimentItemId == itemId) null else state.selectedExperimentItemId
            )
        }
        persistExperimentPresets(updated)
    }

    override fun moveExperimentItem(presetId: String, itemId: String, delta: Int) {
        val updated = _uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                val fromIndex = preset.items.indexOfFirst { it.id == itemId }
                val reordered = PromptExperimentPolicy.moveElement(preset.items, fromIndex, delta)
                preset.copy(items = reordered)
            } else {
                preset
            }
        }
        if (updated == _uiState.value.experimentPresets) return
        _uiState.update { it.copy(experimentPresets = updated) }
        persistExperimentPresets(updated)
    }

    override fun reorderExperimentItems(presetId: String, fromIndex: Int, toIndex: Int) {
        val updated = _uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                val reordered = PromptExperimentPolicy.moveElementTo(preset.items, fromIndex, toIndex)
                preset.copy(items = reordered)
            } else {
                preset
            }
        }
        if (updated == _uiState.value.experimentPresets) return
        _uiState.update { it.copy(experimentPresets = updated) }
        persistExperimentPresets(updated)
    }

    private fun persistExperimentPresets(
        presets: List<PromptExperimentPreset>,
        activePresetId: String? = null
    ) {
        scope.launch {
            withContext(dispatchers.io) {
                promptExperimentRepository?.savePresets(presets)
                if (activePresetId != null) {
                    promptExperimentRepository?.saveActivePresetId(activePresetId)
                }
            }
        }
    }


    override fun closeGeminiApp() = executeMaintenance(
        canExecute = AutomationUiState::canCloseGemini,
        unavailableMessage = AutomationUiText::geminiRestartUnavailableMessage,
        startingText = AutomationUiText.GEMINI_RESTART_STARTING_TEXT,
        canceledText = AutomationUiText.GEMINI_RESTART_CANCELED_TEXT,
        action = appMaintenance::restartGemini
    )

    override fun terminateSelfApp() = executeMaintenance(
        canExecute = AutomationUiState::canCloseSelfApp,
        unavailableMessage = AutomationUiText::selfAppTerminateUnavailableMessage,
        startingText = AutomationUiText.SELF_APP_TERMINATE_STARTING_TEXT,
        canceledText = AutomationUiText.SELF_APP_TERMINATE_CANCELED_TEXT,
        action = appMaintenance::terminateSelf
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
        _uiState.update { it.copy(cumulativeGeminiGenerationCount = 0) }
        scope.launch {
            automationSettingsStore?.setGeminiGenerationCountSinceCleanup(0)
        }
    }

    private fun executeMaintenance(
        canExecute: (AutomationUiState) -> Boolean,
        unavailableMessage: (AutomationUiState) -> String,
        startingText: String,
        canceledText: String,
        action: suspend () -> MaintenanceResult,
        onSuccess: (() -> Unit)? = null
    ) {
        val state = _uiState.value
        if (!canExecute(state)) {
            _uiState.update { it.copy(maintenanceState = MaintenanceState(isBusy = false, message = unavailableMessage(it))) }
            return
        }

        _uiState.update { it.copy(maintenanceState = MaintenanceState(isBusy = true, message = startingText)) }
        scope.launch {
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
            handleAutomationState(AutomationRunState.Failure(result.message))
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
                AutomationRunState.Failure(error.message ?: "자동화 준비 중 오류가 발생했습니다.")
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
                if (it.pendingSenderAccountSwitch != null) {
                    it.copy(pendingSenderAccountSwitch = null)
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
        handleAutomationState(
            AutomationRunState.Idle,
            additionalUpdate = {
                it.copy(
                    isMemoryCleanupScheduled = false,
                    isStartScheduled = false,
                    isPreStartCleanupInProgress = false,
                    maintenanceState = MaintenanceState()
                )
            }
        )
        scope.launch {
            _uiState.update {
                it.copy(
                    isRetryingRemote = true,
                    remoteDisconnectMessage = "",
                    remoteFeedbackIsError = false
                )
            }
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
                val geminiSidebarOpenMode = automationSettingsStore?.geminiSidebarOpenMode?.first()
                    ?: AppDefaults.DEFAULT_GEMINI_SIDEBAR_OPEN_MODE
                val autoMemoryCleanupEnabled = automationSettingsStore?.autoMemoryCleanupEnabled?.first()
                    ?: AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_ENABLED
                val autoMemoryCleanupThreshold = automationSettingsStore?.autoMemoryCleanupThreshold?.first()
                    ?: AppDefaults.DEFAULT_AUTO_MEMORY_CLEANUP_THRESHOLD
                val cumulativeGeminiCount = automationSettingsStore?.geminiGenerationCountSinceCleanup?.first()
                    ?: 0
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
                        geminiSidebarOpenMode = geminiSidebarOpenMode,
                        autoMemoryCleanupEnabled = autoMemoryCleanupEnabled,
                        autoMemoryCleanupThreshold = autoMemoryCleanupThreshold,
                        cumulativeGeminiGenerationCount = cumulativeGeminiCount,
                        experimentPresets = loadedPresets,
                        activeExperimentPresetId = resolvedActivePresetId
                    ),
                    checkEnvironmentStatus.check(),
                    loadSortedCandidatesAndSnippets()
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
                    geminiSidebarOpenMode = initialState.geminiSidebarOpenMode,
                    autoMemoryCleanupEnabled = initialState.autoMemoryCleanupEnabled,
                    autoMemoryCleanupThresholdText = initialState.autoMemoryCleanupThreshold.toString(),
                    cumulativeGeminiGenerationCount = initialState.cumulativeGeminiGenerationCount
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
        additionalUpdate: ((AutomationUiState) -> AutomationUiState)? = null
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

            var updatedCumulativeCount: Int? = null
            _uiState.update { current ->
                val nextCount = if (generatedInSession > 0) {
                    (current.cumulativeGeminiGenerationCount + generatedInSession).also {
                        updatedCumulativeCount = it
                    }
                } else {
                    current.cumulativeGeminiGenerationCount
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
                    nextCount != current.cumulativeGeminiGenerationCount
                if (needsStateCopy) {
                    current.copy(
                        isMemoryCleanupScheduled = false,
                        isStartScheduled = false,
                        isPreStartCleanupInProgress = false,
                        cumulativeGeminiGenerationCount = nextCount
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

    private fun cancelPostAutomationUsageRefresh(accountId: String?) {
        if (accountId.isNullOrBlank()) return
        postAutomationUsageRefreshJobs.remove(accountId)?.cancel()
        _uiState.update { current ->
            if (accountId in current.pendingPostRunSyncAccountIds) {
                current.copy(pendingPostRunSyncAccountIds = current.pendingPostRunSyncAccountIds - accountId)
            } else {
                current
            }
        }
    }

    private fun schedulePostAutomationUsageRefresh(
        accountId: String?,
        baseline: PostRunUsageSnapshot?,
        cleanupFirst: Boolean
    ) {
        val repo = multiGeminiUsageRepository
        if (accountId.isNullOrBlank() || repo == null) {
            if (cleanupFirst) {
                scope.launch {
                    delay(300L)
                    executeCleanDeviceMemory()
                }
            }
            return
        }

        cancelPostAutomationUsageRefresh(accountId)

        val job = scope.launch(start = CoroutineStart.LAZY) {
            val selfJob = coroutineContext[Job]
            try {
                if (cleanupFirst) {
                    delay(300L)
                    executeCleanDeviceMemory()
                    _uiState.first { !it.maintenanceState.isBusy }
                }

                var lastSyncReferenceAt = nowProvider()
                val delays = listOf(postAutomationUsageRefreshDelayMillis) + postAutomationFollowUpDelaysMillis
                var previousSuccess: PostRunUsageSnapshot? = null

                for ((attemptIndex, waitMs) in delays.withIndex()) {
                    if (waitMs > 0L) {
                        delay(waitMs)
                    }
                    val latestEntry = _uiState.value.multiGeminiUsageState.accounts
                        .firstOrNull { it.profile.id == accountId }
                        ?: return@launch
                    if (latestEntry.profile.isSuspended) {
                        return@launch
                    }

                    val latestSuccess = latestEntry.usageState as? GeminiUsageState.Success
                    val now = nowProvider()
                    val reusedManualResult = if (
                        latestSuccess != null &&
                        latestSuccess.updatedAt > lastSyncReferenceAt &&
                        now >= latestSuccess.updatedAt &&
                        now - latestSuccess.updatedAt < GeminiUsagePostRunRefreshPolicy.RECENT_MANUAL_REFRESH_REUSE_WINDOW_MS
                    ) {
                        latestSuccess
                    } else {
                        null
                    }
                    val result = reusedManualResult ?: repo.refreshAccount(accountId)
                    val resultUpdatedAt = (result as? GeminiUsageState.Success)?.updatedAt ?: 0L
                    lastSyncReferenceAt = maxOf(lastSyncReferenceAt, resultUpdatedAt, nowProvider())

                    val shouldStop = GeminiUsagePostRunRefreshPolicy.shouldStopAfterAttempt(
                        attemptIndex = attemptIndex,
                        totalAttempts = delays.size,
                        baseline = baseline,
                        previousSuccess = previousSuccess,
                        result = result
                    )
                    if (result is GeminiUsageState.Success) {
                        previousSuccess = PostRunUsageSnapshot(
                            fiveHourPercent = result.fiveHourPercent.coerceIn(0, 100),
                            weeklyPercent = result.weeklyPercent.coerceIn(0, 100)
                        )
                    }
                    if (shouldStop) {
                        return@launch
                    }
                }
            } finally {
                if (postAutomationUsageRefreshJobs[accountId] === selfJob) {
                    postAutomationUsageRefreshJobs.remove(accountId)
                    _uiState.update { current ->
                        if (accountId in current.pendingPostRunSyncAccountIds) {
                            current.copy(
                                pendingPostRunSyncAccountIds = current.pendingPostRunSyncAccountIds - accountId
                            )
                        } else {
                            current
                        }
                    }
                }
            }
        }

        postAutomationUsageRefreshJobs[accountId] = job
        _uiState.update { current ->
            current.copy(pendingPostRunSyncAccountIds = current.pendingPostRunSyncAccountIds + accountId)
        }
        job.start()
    }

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
        postAutomationUsageRefreshJobs.values.forEach { it.cancel() }
        postAutomationUsageRefreshJobs.clear()
        manageRemoteAutomation.close()
        promptWorkspace?.segmentReplacer = null
        promptWorkspace?.currentPromptProvider = null
    }

    companion object {
        const val DEFAULT_DRAFT_AUTO_SAVE_DELAY_MS = 800L
        const val DRAFT_RESTORED_MESSAGE = "작성 중이던 프롬프트를 복원했습니다."
    }
}
