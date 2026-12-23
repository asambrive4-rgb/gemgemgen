// 역할: AI 프롬프트 분석 화면 상태를 관리하고 화면 액션 인터페이스(다이나믹 프롬프트 복사, Grok 승인 코드 복사, 사용자 추천 칩 추가·삭제 포함)를 직접 구현하여 UseCase 및 도메인 정책을 조율합니다.
package com.example.gemgemgen.analysis.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.gemgemgen.analysis.domain.AnalysisCategory
import com.example.gemgemgen.analysis.domain.AnalysisDirection
import com.example.gemgemgen.analysis.domain.AnalysisDirectionInput
import com.example.gemgemgen.analysis.domain.AnalysisDirectionCatalog
import com.example.gemgemgen.analysis.domain.AnalysisGenerationCountPolicy
import com.example.gemgemgen.analysis.domain.AnalysisMaskingPolicy
import com.example.gemgemgen.core.credential.domain.AnalysisModelRole
import com.example.gemgemgen.core.credential.domain.AnalysisProvider
import com.example.gemgemgen.analysis.domain.AnalysisReportCache
import com.example.gemgemgen.analysis.domain.AnalysisResultPresentation
import com.example.gemgemgen.analysis.domain.AnalysisSessionPolicy
import com.example.gemgemgen.analysis.domain.AnalysisStatus
import com.example.gemgemgen.analysis.domain.AnalysisTargetSegment
import com.example.gemgemgen.analysis.domain.AnalysisTargetSegmentPolicy
import com.example.gemgemgen.analysis.domain.AnalysisTxtCountPolicy
import com.example.gemgemgen.analysis.domain.DEFAULT_ANALYSIS_CATEGORY
import com.example.gemgemgen.analysis.domain.DEFAULT_ANALYSIS_RESULT_FILE_NAME
import com.example.gemgemgen.analysis.usecase.AnalysisCustomDirectionRepository
import com.example.gemgemgen.analysis.usecase.AnalysisGenerationStep
import com.example.gemgemgen.analysis.usecase.InMemoryAnalysisCustomDirectionRepository
import com.example.gemgemgen.analysis.usecase.AnalysisSaveAndReplaceResult
import com.example.gemgemgen.analysis.usecase.ApplyCandidateResult
import com.example.gemgemgen.analysis.usecase.ExecuteAnalysisGenerationRequest
import com.example.gemgemgen.analysis.usecase.ExecuteAnalysisGenerationResult
import com.example.gemgemgen.analysis.usecase.ExecuteAnalysisGenerationUseCase
import com.example.gemgemgen.analysis.usecase.ManageCandidateHandoffUseCase
import com.example.gemgemgen.core.credential.usecase.ManageGeminiApiKeysUseCase
import com.example.gemgemgen.analysis.usecase.ManageGrokAuthUseCase
import com.example.gemgemgen.analysis.usecase.RestorePromptResult
import com.example.gemgemgen.analysis.usecase.SaveAnalysisWildcardFileUseCase
import com.example.gemgemgen.core.credential.domain.GeminiApiKeySummary
import com.example.gemgemgen.core.AppDispatchers
import com.example.gemgemgen.core.ClipboardGateway
import com.example.gemgemgen.core.PromptWorkspace
import com.example.gemgemgen.wildcard.domain.WildcardDynamicPromptComposer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AnalysisViewModel(
    private val executeGeneration: ExecuteAnalysisGenerationUseCase,
    private val keyManager: ManageGeminiApiKeysUseCase,
    private val grokAuth: ManageGrokAuthUseCase,
    private val clipboardGateway: ClipboardGateway,
    private val saveWildcardFile: SaveAnalysisWildcardFileUseCase,
    private val dispatchers: AppDispatchers = AppDispatchers(),
    private val promptWorkspace: PromptWorkspace? = null,
    private val customDirectionRepository: AnalysisCustomDirectionRepository = InMemoryAnalysisCustomDirectionRepository(),
    coroutineScope: CoroutineScope? = null,
    private val candidateHandoff: ManageCandidateHandoffUseCase = ManageCandidateHandoffUseCase(
        clipboardGateway = clipboardGateway,
        promptWorkspace = promptWorkspace,
        dispatchers = dispatchers
    )
) : ViewModel(), AnalysisScreenActions {

    // =========================================================================
    // 1. State & Lifecycle
    // =========================================================================

    private val scope = coroutineScope ?: viewModelScope
    private var runningJob: Job? = null
    private var grokLoginJob: Job? = null
    private var analysisCache: AnalysisReportCache? = null
    private var lastObservedSourcePrompt: String = ""
    private var clarificationNotes: List<String> = emptyList()
    private var pendingGeneration: PendingGeneration? = null
    private var consecutiveClarifications = 0

    private val _uiState = MutableStateFlow(AnalysisUiState())
    val uiState: StateFlow<AnalysisUiState> = _uiState.asStateFlow()
    val sourcePromptTextFieldState = TextFieldState()

    init {
        loadInitialState()
        _uiState.update { it.copy(userDirections = customDirectionRepository.load()) }
    }

    override fun onCleared() {
        super.onCleared()
        runningJob?.cancel()
        runningJob = null
        grokLoginJob?.cancel()
        grokLoginJob = null
    }

    /**
     * 다른 탭으로 이동하거나 자동화를 시작하는 등 탭이 비활성화될 때 호출.
     * 진행 중인 AI 생성 작업(자동 마스킹 및 후보 생성), 결과, 원문, 설정, 타겟 구간은 모두 유지하고,
     * 탭 밖에서 방치될 수 있는 일시적 대화상자(덮어쓰기 확인, 세션 초기화 확인)만 닫는다.
     */
    fun trimForInactiveTab() {
        if (_uiState.value.clarificationQuestion != null) {
            resetClarification()
        }
        _uiState.update { state ->
            if (state.pendingOverwriteFileName == null &&
                !state.showResetConfirmation &&
                state.clarificationQuestion == null &&
                !state.showGrokLogoutConfirmation &&
                state.pendingDeleteDirection == null &&
                state.pendingDeleteApiKey == null
            ) {
                return@update state
            }
            state.copy(
                pendingOverwriteFileName = null,
                showResetConfirmation = false,
                clarificationQuestion = null,
                showGrokLogoutConfirmation = false,
                pendingDeleteDirection = null,
                pendingDeleteApiKey = null
            )
        }
    }

    // =========================================================================
    // 2. Source Prompt & Masking Actions
    // =========================================================================

    override fun onSourcePromptChange(value: String) {
        applySourcePromptEdit(value = value, forceStateSync = false)
    }

    /**
     * 자동화 탭에 입력된 원본 프롬프트로 분석 원문을 통째로 교체한다.
     * 비어 있으면 원문은 유지하고 안내만 표시한다.
     */
    override fun importSourcePromptFromAutomation() {
        val text = promptWorkspace?.resolveCurrentPrompt() ?: promptWorkspace?.currentPrompt?.value.orEmpty()
        if (text.isBlank()) {
            showError("자동화에 입력된 텍스트가 없습니다.")
            return
        }
        candidateHandoff.clearSession()
        applySourcePromptEdit(value = text, forceStateSync = true)
        _uiState.update {
            it.copy(
                selectedCandidateIndex = null,
                hasAppliedCandidateToAutomation = false,
                message = "자동화 프롬프트를 가져왔습니다.",
                error = "",
                status = if (it.status == AnalysisStatus.ERROR) AnalysisStatus.IDLE else it.status
            )
        }
    }

    private fun applySourcePromptEdit(
        value: String,
        forceStateSync: Boolean
    ) {
        if (!sourcePromptTextFieldState.text.contentEquals(value)) {
            sourcePromptTextFieldState.setTextAndPlaceCursorAtEnd(value)
        }
        val state = _uiState.value
        val sourceChanged = lastObservedSourcePrompt != value || state.sourcePrompt != value
        if (!forceStateSync && !sourceChanged) return
        lastObservedSourcePrompt = value

        if (sourceChanged || analysisCache?.sourcePrompt != value) {
            analysisCache = null
            resetClarification()
        }

        if (forceStateSync) {
            val hasNoPendingState = !sourceChanged &&
                state.targetSegment == null &&
                state.generatedCandidates.isEmpty() &&
                state.error.isEmpty() &&
                state.warning.isEmpty()
            if (hasNoPendingState) return
        }

        val nextSegment = state.targetSegment?.takeIf {
            AnalysisTargetSegmentPolicy.isStillValid(value, it)
        }
        val clearCandidates = sourceChanged && state.generatedCandidates.isNotEmpty()
        val nextNeedsMasking = computeNeedsMaskingAnalysis(
            source = value,
            targetSegment = nextSegment,
            cache = analysisCache
        )

        if (!forceStateSync) {
            // 핫패스: canGenerate 경계·구간 무효·결과 정리가 없으면 화면 state 방출 생략
            val needsUiUpdate = (state.sourcePrompt.isBlank() != value.isBlank()) ||
                (state.needsMaskingAnalysis != nextNeedsMasking) ||
                (nextSegment != state.targetSegment) ||
                clearCandidates
            if (!needsUiUpdate) return
        }

        _uiState.update { current ->
            val base = if (clearCandidates) current.clearCandidates() else current
            base.copy(
                sourcePrompt = value,
                targetSegment = nextSegment,
                needsMaskingAnalysis = nextNeedsMasking,
                error = "",
                message = if (nextSegment != state.targetSegment) "" else current.message,
                warning = "",
                status = if (current.status == AnalysisStatus.ERROR) AnalysisStatus.IDLE else current.status
            )
        }
    }

    override fun onCategorySelected(category: AnalysisCategory) {
        if (_uiState.value.selectedCategory == category) return
        analysisCache = null
        resetClarification()
        val source = currentSourcePrompt()
        val nextNeedsMasking = true
        _uiState.update {
            it.clearCandidates().copy(
                sourcePrompt = source,
                selectedCategory = category,
                targetSegment = null,
                variationGoal = "",
                needsMaskingAnalysis = nextNeedsMasking,
                error = "",
                message = "",
                warning = "",
                status = AnalysisStatus.IDLE
            )
        }
    }

    override fun clearTargetSegment() {
        analysisCache = null
        resetClarification()
        val source = currentSourcePrompt()
        val nextNeedsMasking = computeNeedsMaskingAnalysis(
            source = source,
            targetSegment = null,
            cache = null
        )
        _uiState.update {
            it.clearCandidates().copy(
                sourcePrompt = source,
                targetSegment = null,
                variationGoal = "",
                needsMaskingAnalysis = nextNeedsMasking,
                message = "마스킹 구간을 해제했습니다.",
                warning = "",
                error = ""
            )
        }
    }

    override fun onCustomHintChange(value: String) {
        if (value.length > 100) return
        if (value != _uiState.value.customHint) resetClarification()
        val source = currentSourcePrompt()
        _uiState.update { state ->
            state.copy(
                sourcePrompt = source,
                customHint = value,
                needsMaskingAnalysis = computeNeedsMaskingAnalysis(
                    source = source,
                    customHint = value,
                    state = state
                )
            )
        }
    }

    override fun toggleDirection(id: String) {
        resetClarification()
        val source = currentSourcePrompt()
        _uiState.update { state ->
            val nextId = if (state.selectedDirectionId == id) null else id
            state.copy(
                sourcePrompt = source,
                selectedDirectionId = nextId,
                needsMaskingAnalysis = computeNeedsMaskingAnalysis(
                    source = source,
                    selectedDirectionId = nextId,
                    state = state
                )
            )
        }
    }

    override fun showAddDirectionDialog() {
        _uiState.update { it.copy(showAddDirectionDialog = true, addDirectionError = "") }
    }

    override fun dismissAddDirectionDialog() {
        _uiState.update { it.copy(showAddDirectionDialog = false, addDirectionError = "") }
    }

    override fun addUserDirection(title: String, instruction: String) {
        val state = _uiState.value
        val direction = AnalysisDirectionCatalog.createUserDirection(
            title = title,
            instruction = instruction,
            existing = state.userDirections,
            newId = java.util.UUID.randomUUID().toString()
        )
        if (direction == null) {
            _uiState.update {
                it.copy(
                    addDirectionError = "칩 이름과 지시문을 확인하세요. (중복 이름 불가·최대 ${AnalysisDirectionCatalog.MAX_USER_DIRECTIONS}개)"
                )
            }
            return
        }
        val next = state.userDirections + direction
        customDirectionRepository.save(next)
        _uiState.update {
            it.copy(
                userDirections = next,
                showAddDirectionDialog = false,
                addDirectionError = "",
                error = "",
                message = "'${direction.title}' 추천 칩을 추가했습니다."
            )
        }
    }

    override fun requestDeleteUserDirection(direction: AnalysisDirection) {
        if (!AnalysisDirectionCatalog.isUserDirection(direction.id)) return
        _uiState.update { it.copy(pendingDeleteDirection = direction) }
    }

    override fun dismissDeleteUserDirection() {
        _uiState.update { it.copy(pendingDeleteDirection = null) }
    }

    override fun confirmDeleteUserDirection() {
        val target = _uiState.value.pendingDeleteDirection ?: return
        if (!AnalysisDirectionCatalog.isUserDirection(target.id)) return
        resetClarification()
        val source = currentSourcePrompt()
        val next = _uiState.value.userDirections.filterNot { it.id == target.id }
        customDirectionRepository.save(next)
        _uiState.update { state ->
            val nextState = state.copy(
                userDirections = next,
                selectedDirectionId = state.selectedDirectionId.takeUnless { it == target.id },
                pendingDeleteDirection = null,
                message = "'${target.title}' 칩을 삭제했습니다."
            )
            nextState.copy(
                sourcePrompt = source,
                needsMaskingAnalysis = computeNeedsMaskingAnalysis(source = source, state = nextState)
            )
        }
    }

    override fun dismissClarification() {
        consecutiveClarifications = 0
        pendingGeneration = null
        _uiState.update { it.copy(clarificationQuestion = null) }
    }

    /** 되묻기 답변을 사용자 지시에 합쳐 같은 생성 요청을 다시 실행한다. */
    override fun submitClarification(answer: String) {
        val question = _uiState.value.clarificationQuestion ?: return
        val pending = pendingGeneration ?: return
        val trimmed = answer.trim()
        if (trimmed.isEmpty()) return
        clarificationNotes = clarificationNotes + "[확인 질문] $question → [사용자 답변] $trimmed"
        analysisCache = null
        _uiState.update { it.copy(clarificationQuestion = null) }
        startGeneration(
            count = pending.count,
            presentation = pending.presentation,
            generatingMessage = pending.generatingMessage,
            failureFallback = pending.failureFallback,
            updateResultFileName = pending.updateResultFileName
        )
    }

    private fun resetClarification() {
        clarificationNotes = emptyList()
        pendingGeneration = null
        consecutiveClarifications = 0
    }

    override fun onTxtCountChange(value: Int) {
        _uiState.update {
            it.copy(txtCount = AnalysisTxtCountPolicy.coerce(value))
        }
    }

    // =========================================================================
    // 3. AI Generation Orchestration
    // =========================================================================

    /** 「생성」모드: 고정 개수 후보를 카드로 보여 준다. */
    override fun generate() {
        startGeneration(
            count = AnalysisGenerationCountPolicy.FIXED_COUNT,
            presentation = AnalysisResultPresentation.CARDS,
            generatingMessage = "후보 생성 중...",
            failureFallback = "생성에 실패했습니다.",
            updateResultFileName = false
        )
    }

    /** 「TXT 생성」모드: 입력 개수 후보를 목록으로 보여 주고 와일드카드 파일 저장에 쓴다. */
    override fun generateTxt() {
        if (_uiState.value.selectedCategory == AnalysisCategory.FREE_EDIT) {
            showError("분석 수정 카테고리는 여러 줄 원문을 보존하므로 한 줄 단위 TXT 생성을 지원하지 않습니다. 카드 생성을 이용해 주세요.")
            return
        }
        startGeneration(
            count = AnalysisTxtCountPolicy.coerce(_uiState.value.txtCount),
            presentation = AnalysisResultPresentation.TXT,
            generatingMessage = "프롬프트 목록 생성 중...",
            failureFallback = "TXT 생성에 실패했습니다.",
            updateResultFileName = true
        )
    }

    private fun startGeneration(
        count: Int,
        presentation: AnalysisResultPresentation,
        generatingMessage: String,
        failureFallback: String,
        updateResultFileName: Boolean
    ) {
        if (runningJob?.isActive == true) return
        pendingGeneration = PendingGeneration(count, presentation, generatingMessage, failureFallback, updateResultFileName)
        val snapshot = _uiState.value
        val source = currentSourcePrompt()
        val request = createGenerationRequest(
            snapshot = snapshot,
            source = source,
            count = count,
            failureFallback = failureFallback
        )

        runningJob = scope.launch {
            runningJob = coroutineContext[Job]
            try {
                val result = executeGeneration.execute(
                    request = request,
                    onStep = { step ->
                        _uiState.update {
                            it.copy(
                                sourcePrompt = source,
                                status = AnalysisStatus.GENERATING,
                                error = "",
                                message = if (step == AnalysisGenerationStep.MASKING) "자동 마스킹 중..." else generatingMessage,
                                warning = ""
                            )
                        }
                    },
                    onTargetChanged = { newTarget, warning, variationGoal ->
                        _uiState.update {
                            it.clearCandidates().copy(
                                sourcePrompt = source,
                                targetSegment = newTarget,
                                variationGoal = variationGoal,
                                warning = warning
                            )
                        }
                    }
                )
                handleGenerationResult(
                    result = result,
                    snapshot = snapshot,
                    source = source,
                    presentation = presentation,
                    updateResultFileName = updateResultFileName
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                analysisCache = null
                showError(error.message ?: failureFallback)
            } finally {
                if (runningJob === coroutineContext[Job]) {
                    runningJob = null
                }
            }
        }
    }

    private fun createGenerationRequest(
        snapshot: AnalysisUiState,
        source: String,
        count: Int,
        failureFallback: String
    ): ExecuteAnalysisGenerationRequest {
        val directionInput = currentDirectionInput(snapshot)
        return ExecuteAnalysisGenerationRequest(
            sourcePrompt = source,
            category = snapshot.selectedCategory,
            targetSegment = snapshot.targetSegment,
            cache = analysisCache,
            count = count,
            selectedDirection = directionInput.selectedDirection,
            customHint = (listOf(directionInput.customHint) + clarificationNotes)
                .filter { it.isNotBlank() }
                .joinToString(separator = "\n"),
            maskingProvider = snapshot.maskingProvider,
            hasMaskingCredential = snapshot.hasMaskingCredential,
            generationProvider = snapshot.generationProvider,
            hasGenerationCredential = snapshot.hasGenerationCredential,
            failureFallback = failureFallback
        )
    }

    private suspend fun handleGenerationResult(
        result: ExecuteAnalysisGenerationResult,
        snapshot: AnalysisUiState,
        source: String,
        presentation: AnalysisResultPresentation,
        updateResultFileName: Boolean
    ) {
        when (result) {
            is ExecuteAnalysisGenerationResult.NeedsClarification -> {
                analysisCache = null
                consecutiveClarifications += 1
                if (consecutiveClarifications > MAX_CONSECUTIVE_CLARIFICATIONS) {
                    showError("AI가 같은 확인을 반복합니다. 추가 요청사항에 직접 적어 주세요: ${result.question}")
                    resetClarification()
                } else {
                    _uiState.update {
                        it.copy(
                            sourcePrompt = source,
                            status = AnalysisStatus.IDLE,
                            message = "",
                            error = "",
                            clarificationQuestion = result.question
                        )
                    }
                }
            }
            is ExecuteAnalysisGenerationResult.Blocked -> {
                consecutiveClarifications = 0
                showError(AnalysisUiText.startBlockedMessage(result.reason))
            }
            is ExecuteAnalysisGenerationResult.Failure -> {
                consecutiveClarifications = 0
                analysisCache = result.cache
                _uiState.update {
                    it.copy(
                        needsMaskingAnalysis = computeNeedsMaskingAnalysis(
                            source = source,
                            targetSegment = it.targetSegment,
                            cache = result.cache,
                            state = it
                        )
                    )
                }
                showError(result.message)
            }
            is ExecuteAnalysisGenerationResult.Success -> {
                consecutiveClarifications = 0
                handleGenerationSuccess(
                    result = result,
                    snapshot = snapshot,
                    source = source,
                    presentation = presentation,
                    updateResultFileName = updateResultFileName
                )
            }
        }
    }

    private suspend fun handleGenerationSuccess(
        result: ExecuteAnalysisGenerationResult.Success,
        snapshot: AnalysisUiState,
        source: String,
        presentation: AnalysisResultPresentation,
        updateResultFileName: Boolean
    ) {
        analysisCache = result.cache
        val category = snapshot.selectedCategory
        _uiState.update { state ->
            val nextPresentation = if (result.candidates.isEmpty()) {
                AnalysisResultPresentation.NONE
            } else {
                presentation
            }
            val nextSelectedIndex = candidateHandoff.currentSession
                ?.appliedCandidate
                ?.let(result.candidates::indexOf)
                ?.takeIf { idx -> idx >= 0 }
            val nextFileName = if (updateResultFileName) {
                category.defaultWildcardSaveFileName()
            } else {
                state.resultFileName
            }
            val nextVariationGoal = result.variationGoal.ifBlank { state.variationGoal }
            val nextHistory = if (result.candidates.isNotEmpty()) {
                val entry = AnalysisResultSnapshot(
                    candidates = result.candidates,
                    presentation = nextPresentation,
                    category = category,
                    targetSegment = result.targetSegment,
                    variationGoal = nextVariationGoal,
                    resultFileName = nextFileName,
                    selectedCandidateIndex = nextSelectedIndex
                )
                (state.resultHistory + entry).takeLast(MAX_ANALYSIS_RESULT_HISTORY)
            } else {
                state.resultHistory
            }
            val nextHistoryIndex = if (nextHistory.isEmpty()) -1 else nextHistory.lastIndex
            state.copy(
                sourcePrompt = source,
                targetSegment = result.targetSegment,
                variationGoal = nextVariationGoal,
                needsMaskingAnalysis = false,
                generatedCandidates = result.candidates,
                resultPresentation = nextPresentation,
                resultHistory = nextHistory,
                activeHistoryIndex = nextHistoryIndex,
                generationSuccessEventId = if (result.candidates.isNotEmpty()) {
                    state.generationSuccessEventId + 1
                } else {
                    state.generationSuccessEventId
                },
                selectedCandidateIndex = nextSelectedIndex,
                // TXT 생성 완료 시 카테고리명(공백 제거)으로 저장 파일명 기본값 지정.
                resultFileName = nextFileName,
                status = AnalysisStatus.SUCCESS,
                message = "${result.candidates.size}개 후보를 생성했습니다.",
                warning = result.warning,
                error = ""
            )
        }
        val usedGrok = snapshot.generationProvider == AnalysisProvider.GROK ||
            (result.didAnalyze && snapshot.maskingProvider == AnalysisProvider.GROK)
        if (usedGrok) {
            refreshGrokQuotaIfLoggedIn()
        }
    }

    override fun cancelActiveWork() {
        runningJob?.cancel()
        runningJob = null
        _uiState.update {
            it.copy(
                status = AnalysisStatus.IDLE,
                message = "작업을 중지했습니다."
            )
        }
    }

    override fun navigateResultHistory(delta: Int) {
        _uiState.update { state ->
            if (state.resultHistory.isEmpty()) return@update state
            val nextIndex = (state.activeHistoryIndex + delta).coerceIn(0, state.resultHistory.lastIndex)
            if (nextIndex == state.activeHistoryIndex) return@update state
            val entry = state.resultHistory[nextIndex]
            state.copy(
                generatedCandidates = entry.candidates,
                resultPresentation = entry.presentation,
                targetSegment = entry.targetSegment ?: state.targetSegment,
                variationGoal = entry.variationGoal,
                resultFileName = entry.resultFileName,
                selectedCandidateIndex = candidateHandoff.currentSession
                    ?.appliedCandidate
                    ?.let(entry.candidates::indexOf)
                    ?.takeIf { idx -> idx >= 0 }
                    ?: entry.selectedCandidateIndex,
                activeHistoryIndex = nextIndex,
                message = "",
                warning = "",
                error = ""
            )
        }
    }

    override fun dismissStatusBanner() {
        _uiState.update { state ->
            state.copy(
                error = "",
                warning = "",
                message = "",
                status = if (state.status == AnalysisStatus.ERROR) AnalysisStatus.IDLE else state.status
            )
        }
    }

    // =========================================================================
    // 4. Candidate Handoff & Clipboard
    // =========================================================================

    /**
     * 「생성」카드 탭: 후보를 복사하고 자동화 프롬프트의 대상 구간에 반영한다.
     * 분석 원문은 다음 후보를 비교할 기준이므로 변경하지 않는다.
     */
    override fun applyCandidate(index: Int) {
        val state = _uiState.value
        if (state.resultPresentation != AnalysisResultPresentation.CARDS || state.isBusy) return
        val candidate = state.generatedCandidates.getOrNull(index) ?: return
        val source = sourcePromptTextFieldState.text.toString()

        scope.launch {
            when (val result = candidateHandoff.applyCandidate(
                candidate = candidate,
                sourcePrompt = source,
                targetSegment = state.targetSegment
            )) {
                is ApplyCandidateResult.Success -> {
                    _uiState.update {
                        it.copy(
                            selectedCandidateIndex = index,
                            hasAppliedCandidateToAutomation = true,
                            message = "후보를 복사하고 자동화 프롬프트에 반영했습니다.",
                            error = "",
                            warning = ""
                        )
                    }
                }
                is ApplyCandidateResult.SegmentMissing -> showError(result.message)
                is ApplyCandidateResult.SegmentInvalid -> showError(result.message)
                is ApplyCandidateResult.ReplacementFailed -> showError(result.message)
                is ApplyCandidateResult.Failure -> showError(result.message)
            }
        }
    }

    /** 오른쪽 복사 버튼: 자동화 프롬프트를 바꾸지 않고 선택한 후보만 복사한다. */
    override fun copyCandidate(index: Int) {
        val state = _uiState.value
        if (state.resultPresentation != AnalysisResultPresentation.CARDS || state.isBusy) return
        val candidate = state.generatedCandidates.getOrNull(index) ?: return

        scope.launch {
            try {
                withContext(dispatchers.io) { clipboardGateway.writeText(candidate) }
                _uiState.update {
                    it.copy(
                        message = "${index + 1}번 후보를 복사했습니다.",
                        error = ""
                    )
                }
            } catch (error: RuntimeException) {
                if (error is CancellationException) throw error
                showError(error.message ?: "후보 복사에 실패했습니다.")
            }
        }
    }

    /** 자동화 프롬프트에 마지막으로 적용한 후보를 최초 분석 원문으로 복원한다. */
    override fun restoreOriginalPrompt() {
        if (_uiState.value.isBusy) return
        when (val result = candidateHandoff.restoreOriginalPrompt()) {
            is RestorePromptResult.Success -> {
                _uiState.update {
                    it.copy(
                        selectedCandidateIndex = null,
                        hasAppliedCandidateToAutomation = false,
                        message = "자동화 프롬프트를 원본으로 되돌렸습니다.",
                        error = "",
                        warning = ""
                    )
                }
            }
            is RestorePromptResult.NoSession -> Unit
            is RestorePromptResult.ReplacementFailed -> showError(result.message)
            is RestorePromptResult.Failure -> showError(result.message)
        }
    }

    override fun copyGeneratedResults() {
        val state = _uiState.value
        if (state.resultPresentation != AnalysisResultPresentation.TXT || state.generatedCandidates.isEmpty()) return
        scope.launch {
            try {
                withContext(dispatchers.io) {
                    clipboardGateway.writeText(state.generatedCandidates.joinToString(separator = "\n"))
                }
                _uiState.update { it.copy(message = "생성 결과를 복사했습니다.", error = "") }
            } catch (error: RuntimeException) {
                if (error is CancellationException) throw error
                showError(error.message ?: "복사에 실패했습니다.")
            }
        }
    }

    override fun copyDynamicPrompt() {
        val state = _uiState.value
        if (state.isBusy || state.generatedCandidates.isEmpty()) return
        val sanitizedCandidates = state.generatedCandidates
            .map { it.trim().replace("\r\n", " ").replace("\n", " ") }
            .filter { it.isNotEmpty() }

        when (val result = WildcardDynamicPromptComposer.compose(sanitizedCandidates)) {
            WildcardDynamicPromptComposer.ComposeResult.NoSelection -> showError("복사할 생성 결과가 없습니다.")
            is WildcardDynamicPromptComposer.ComposeResult.InvalidCharacters -> showError("| 또는 <> 기호가 포함된 후보는 다이나믹 프롬프트로 복사할 수 없습니다.")
            is WildcardDynamicPromptComposer.ComposeResult.Success -> {
                scope.launch {
                    try {
                        withContext(dispatchers.io) {
                            clipboardGateway.writeText(result.dynamicPrompt)
                        }
                        _uiState.update { it.copy(message = "다이나믹 프롬프트를 클립보드에 복사했습니다.", error = "") }
                    } catch (error: RuntimeException) {
                        if (error is CancellationException) throw error
                        showError(error.message ?: "다이나믹 프롬프트 복사에 실패했습니다.")
                    }
                }
            }
        }
    }

    // =========================================================================
    // 5. Wildcard File Persistence
    // =========================================================================

    override fun onResultFileNameChange(value: String) {
        _uiState.update { it.copy(resultFileName = value, error = "", message = "") }
    }

    override fun onSaveResults() {
        saveGeneratedResults()
    }

    /**
     * 와일드카드 파일 저장 후, 치환된 원문([replacedSource])을 호출측에 넘긴다.
     * 호출측(호스트)에서 자동화 템플릿 반영·탭 이동을 처리한다.
     */
    fun saveGeneratedResults(
        overwrite: Boolean = false,
        onSuccess: ((replacedSource: String) -> Unit)? = null
    ) {
        val state = _uiState.value
        if (state.resultPresentation != AnalysisResultPresentation.TXT) return
        if (state.generatedCandidates.isEmpty()) return

        val candidates = state.generatedCandidates
        val fileNameInput = state.resultFileName
        val sourcePrompt = sourcePromptTextFieldState.text.toString()
        val targetSegment = state.targetSegment

        scope.launch {
            try {
                when (
                    val result = saveWildcardFile.saveAndPrepareReplacedSource(
                        fileNameInput = fileNameInput,
                        candidates = candidates,
                        overwrite = overwrite,
                        sourcePrompt = sourcePrompt,
                        targetSegment = targetSegment
                    )
                ) {
                    AnalysisSaveAndReplaceResult.InvalidFileName ->
                        showError("저장할 파일명을 입력해주세요.")

                    is AnalysisSaveAndReplaceResult.FileExists ->
                        _uiState.update {
                            it.copy(
                                pendingOverwriteFileName = result.fileName,
                                error = "",
                                message = "같은 이름의 파일이 있습니다."
                            )
                        }

                    is AnalysisSaveAndReplaceResult.Success -> {
                        val message = if (result.clipboardCopied) {
                            "${result.fileName} 파일로 저장하고, 치환된 원문을 클립보드에 복사한 뒤 자동화 프롬프트에 반영했습니다."
                        } else {
                            "${result.fileName} 파일로 저장하고 자동화 프롬프트에 반영했습니다. " +
                                "(클립보드 복사 실패: ${result.clipboardError})"
                        }
                        _uiState.update {
                            it.copy(
                                pendingOverwriteFileName = null,
                                message = message,
                                error = ""
                            )
                        }
                        promptWorkspace?.handoffEntirely(result.replacedSource)
                        onSuccess?.invoke(result.replacedSource)
                    }
                }
            } catch (error: RuntimeException) {
                if (error is CancellationException) throw error
                showError(error.message ?: "와일드카드 파일 저장에 실패했습니다.")
            }
        }
    }

    override fun onConfirmOverwrite() {
        confirmOverwrite()
    }

    fun confirmOverwrite(onSuccess: ((replacedSource: String) -> Unit)? = null) {
        if (_uiState.value.pendingOverwriteFileName.isNullOrBlank()) return
        saveGeneratedResults(overwrite = true, onSuccess = onSuccess)
    }

    override fun dismissOverwrite() {
        _uiState.update { it.copy(pendingOverwriteFileName = null) }
    }

    // =========================================================================
    // 6. Gemini API Key & Role Management
    // =========================================================================

    override fun showKeyDialog() {
        _uiState.update { it.copy(showKeyDialog = true, error = "", message = "") }
    }

    override fun dismissKeyDialog() {
        _uiState.update {
            it.copy(
                showKeyDialog = false,
                keyLabelInput = "",
                keyValueInput = ""
            )
        }
    }

    override fun onKeyLabelChange(value: String) {
        _uiState.update { it.copy(keyLabelInput = value) }
    }

    override fun onKeyValueChange(value: String) {
        _uiState.update { it.copy(keyValueInput = value) }
    }

    override fun addApiKey() {
        val state = _uiState.value
        updateApiKeys(
            fallbackErrorMessage = "API 키 추가에 실패했습니다.",
            action = {
                keyManager.addKey(
                    label = state.keyLabelInput,
                    rawKey = state.keyValueInput
                )
            },
            onSuccess = { current, keys ->
                current.copy(
                    apiKeys = keys,
                    keyLabelInput = "",
                    keyValueInput = "",
                    message = "API 키를 추가했습니다.",
                    error = ""
                )
            }
        )
    }

    override fun requestDeleteApiKey(key: GeminiApiKeySummary) {
        _uiState.update { it.copy(pendingDeleteApiKey = key) }
    }

    override fun dismissDeleteApiKey() {
        _uiState.update { it.copy(pendingDeleteApiKey = null) }
    }

    override fun confirmDeleteApiKey() {
        val target = _uiState.value.pendingDeleteApiKey ?: return
        updateApiKeys(
            fallbackErrorMessage = "API 키 삭제에 실패했습니다.",
            action = { keyManager.deleteKey(target.id) },
            onSuccess = { current, keys ->
                current.copy(
                    apiKeys = keys,
                    pendingDeleteApiKey = null,
                    message = "API 키를 삭제했습니다.",
                    error = ""
                )
            }
        )
    }

    override fun activateApiKey(id: String) {
        updateApiKeys(
            fallbackErrorMessage = "API 키 선택에 실패했습니다.",
            action = { keyManager.activateKey(id) },
            onSuccess = { current, keys ->
                current.copy(apiKeys = keys, message = "활성 API 키를 선택했습니다.", error = "")
            }
        )
    }

    override fun startEditingApiKey(key: GeminiApiKeySummary) {
        _uiState.update {
            it.copy(
                editingApiKey = key,
                editingKeyLabelInput = key.label
            )
        }
    }

    override fun onEditingKeyLabelChange(value: String) {
        _uiState.update { it.copy(editingKeyLabelInput = value) }
    }

    override fun cancelEditingApiKey() {
        _uiState.update {
            it.copy(
                editingApiKey = null,
                editingKeyLabelInput = ""
            )
        }
    }

    override fun updateApiKeyLabel() {
        val state = _uiState.value
        val keyToEdit = state.editingApiKey ?: return
        updateApiKeys(
            fallbackErrorMessage = "API 키 이름 수정에 실패했습니다.",
            action = {
                keyManager.updateKeyLabel(
                    id = keyToEdit.id,
                    newLabel = state.editingKeyLabelInput
                )
            },
            onSuccess = { current, keys ->
                current.copy(
                    apiKeys = keys,
                    editingApiKey = null,
                    editingKeyLabelInput = "",
                    message = "API 키 이름을 수정했습니다.",
                    error = ""
                )
            }
        )
    }

    private fun updateApiKeys(
        fallbackErrorMessage: String,
        action: suspend () -> List<GeminiApiKeySummary>,
        onSuccess: (AnalysisUiState, List<GeminiApiKeySummary>) -> AnalysisUiState
    ) {
        scope.launch {
            try {
                val keys = action()
                _uiState.update { onSuccess(it, keys) }
            } catch (error: RuntimeException) {
                if (error is CancellationException) throw error
                showError(error.message ?: fallbackErrorMessage)
            }
        }
    }

    override fun onRoleEngineSelected(
        role: AnalysisModelRole,
        provider: AnalysisProvider,
        modelId: String
    ) {
        val current = _uiState.value
        if (current.providerFor(role) == provider && current.modelFor(role) == modelId) return
        scope.launch {
            val setting = keyManager.setRoleEngine(role, provider, modelId)
            applyRoleSetting(setting.role, setting.provider, setting.modelId)
            if (provider == AnalysisProvider.GROK) {
                refreshGrokQuotaIfLoggedIn()
            }
        }
    }

    private fun applyRoleSetting(
        role: AnalysisModelRole,
        provider: AnalysisProvider,
        modelId: String
    ) {
        _uiState.update { state ->
            when (role) {
                AnalysisModelRole.MASKING -> state.copy(
                    maskingProvider = provider,
                    maskingModel = modelId,
                    error = "",
                    message = ""
                )
                AnalysisModelRole.GENERATION -> state.copy(
                    generationProvider = provider,
                    generationModel = modelId,
                    error = "",
                    message = ""
                )
            }
        }
    }

    // =========================================================================
    // 7. Grok Authentication & Device Login
    // =========================================================================

    override fun startGrokLogin() {
        if (_uiState.value.isGrokLoginPolling) return
        grokLoginJob?.cancel()
        grokLoginJob = scope.launch {
            try {
                _uiState.update {
                    it.resetGrokLoginDialog().copy(
                        showGrokLoginDialog = true,
                        isGrokLoginPolling = true,
                        error = "",
                        message = "Grok 로그인 준비 중..."
                    )
                }
                val challenge = grokAuth.startDeviceLogin()
                _uiState.update {
                    it.copy(
                        grokLoginUserCode = challenge.userCode,
                        grokLoginVerificationUri = challenge.verificationUriComplete
                            ?: challenge.verificationUri,
                        message = "Firefox에서 코드 승인 후 이 화면을 유지하세요."
                    )
                }
                val status = grokAuth.awaitDeviceLogin(challenge)
                val quota = grokAuth.fetchQuota()
                _uiState.update {
                    it.resetGrokLoginDialog().copy(
                        isGrokLoggedIn = status.isLoggedIn,
                        grokAccountPreview = status.accountPreview,
                        grokRemainingPercent = quota?.remainingPercent,
                        message = "Grok 로그인에 성공했습니다.",
                        error = ""
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _uiState.update {
                    it.resetGrokLoginDialog()
                }
                showError(error.message ?: "Grok 로그인에 실패했습니다.")
            }
        }
    }

    override fun cancelGrokLogin() {
        grokLoginJob?.cancel()
        grokLoginJob = null
        _uiState.update {
            it.resetGrokLoginDialog().copy(
                message = "Grok 로그인을 취소했습니다."
            )
        }
    }

    override fun copyGrokUserCode() {
        val code = _uiState.value.grokLoginUserCode
        if (code.isBlank()) return
        scope.launch {
            try {
                withContext(dispatchers.io) {
                    clipboardGateway.writeText(code)
                }
                _uiState.update {
                    it.copy(
                        message = "Grok 로그인 코드를 복사했습니다.",
                        error = ""
                    )
                }
            } catch (error: RuntimeException) {
                if (error is CancellationException) throw error
                showError(error.message ?: "Grok 로그인 코드 복사에 실패했습니다.")
            }
        }
    }

    override fun requestLogoutGrok() {
        if (!_uiState.value.isGrokLoggedIn) return
        _uiState.update { it.copy(showGrokLogoutConfirmation = true) }
    }

    override fun dismissLogoutGrok() {
        _uiState.update { it.copy(showGrokLogoutConfirmation = false) }
    }

    override fun confirmLogoutGrok() {
        _uiState.update { it.copy(showGrokLogoutConfirmation = false) }
        scope.launch {
            try {
                val status = grokAuth.logout()
                _uiState.update {
                    it.copy(
                        isGrokLoggedIn = status.isLoggedIn,
                        grokAccountPreview = "",
                        grokRemainingPercent = null,
                        message = "Grok 로그아웃했습니다.",
                        error = ""
                    )
                }
            } catch (error: RuntimeException) {
                if (error is CancellationException) throw error
                showError(error.message ?: "Grok 로그아웃에 실패했습니다.")
            }
        }
    }

    private suspend fun refreshGrokQuotaIfLoggedIn() {
        if (!_uiState.value.isGrokLoggedIn) return
        val quota = grokAuth.fetchQuota()
        _uiState.update {
            it.copy(grokRemainingPercent = quota?.remainingPercent)
        }
    }

    // =========================================================================
    // 8. Session & State Reset Policy
    // =========================================================================

    override fun requestResetSession() {
        val state = _uiState.value
        val source = currentSourcePrompt()
        if (!AnalysisSessionPolicy.canResetSession(state, sourcePrompt = source)) return
        _uiState.update { it.copy(sourcePrompt = source, showResetConfirmation = true) }
    }

    override fun dismissResetSession() {
        _uiState.update { it.copy(showResetConfirmation = false) }
    }

    /** 계정·모델 설정과 자동화 프롬프트는 보존하고 현재 분석 작업만 초기화한다. */
    override fun confirmResetSession() {
        runningJob?.cancel()
        runningJob = null
        analysisCache = null
        lastObservedSourcePrompt = ""
        resetClarification()
        candidateHandoff.clearSession()
        sourcePromptTextFieldState.setTextAndPlaceCursorAtEnd("")

        _uiState.update {
            it.clearCandidates().copy(
                sourcePrompt = "",
                selectedCategory = DEFAULT_ANALYSIS_CATEGORY,
                targetSegment = null,
                variationGoal = "",
                status = AnalysisStatus.IDLE,
                error = "",
                message = "",
                warning = "",
                txtCount = AnalysisTxtCountPolicy.DEFAULT_COUNT,
                selectedDirectionId = null,
                customHint = "",
                clarificationQuestion = null,
                hasAppliedCandidateToAutomation = false,
                resultHistory = emptyList(),
                activeHistoryIndex = -1,
                resultFileName = DEFAULT_ANALYSIS_RESULT_FILE_NAME,
                pendingOverwriteFileName = null,
                showResetConfirmation = false,
                needsMaskingAnalysis = true
            )
        }
    }

    // =========================================================================
    // 9. Private Helpers & Calculations
    // =========================================================================

    private fun computeNeedsMaskingAnalysis(
        source: String = currentSourcePrompt(),
        category: AnalysisCategory = _uiState.value.selectedCategory,
        targetSegment: AnalysisTargetSegment? = _uiState.value.targetSegment,
        cache: AnalysisReportCache? = analysisCache,
        state: AnalysisUiState = _uiState.value,
        selectedDirectionId: String? = state.selectedDirectionId,
        customHint: String = state.customHint
    ): Boolean = AnalysisMaskingPolicy.shouldAnalyzeMaskingFromSelection(
        source = source,
        category = category,
        targetSegment = targetSegment,
        cache = cache,
        directions = state.allDirections,
        selectedDirectionId = selectedDirectionId,
        customHint = customHint
    )

    private fun currentDirectionInput(
        state: AnalysisUiState = _uiState.value
    ): AnalysisDirectionInput = AnalysisMaskingPolicy.extractDirectionInput(
        directions = state.allDirections,
        selectedDirectionId = state.selectedDirectionId,
        customHint = state.customHint
    )

    private fun currentSourcePrompt(): String =
        sourcePromptTextFieldState.text.toString()

    private fun showError(message: String) {
        _uiState.update {
            it.copy(
                status = AnalysisStatus.ERROR,
                error = message,
                message = "",
                pendingOverwriteFileName = null
            )
        }
    }

    private fun loadInitialState() {
        scope.launch {
            val keys = keyManager.listKeys()
            val masking = keyManager.getRoleSetting(AnalysisModelRole.MASKING)
            val generation = keyManager.getRoleSetting(AnalysisModelRole.GENERATION)
            val status = grokAuth.status()
            _uiState.update {
                it.copy(
                    apiKeys = keys,
                    maskingProvider = masking.provider,
                    maskingModel = masking.modelId,
                    generationProvider = generation.provider,
                    generationModel = generation.modelId,
                    isGrokLoggedIn = status.isLoggedIn,
                    grokAccountPreview = status.accountPreview,
                    grokRemainingPercent = if (status.isLoggedIn) it.grokRemainingPercent else null
                )
            }
            if (status.isLoggedIn) {
                refreshGrokQuotaIfLoggedIn()
            }
        }
    }
}

// =============================================================================
// Top-Level State Extensions
// =============================================================================

private fun AnalysisUiState.clearCandidates(): AnalysisUiState = copy(
    generatedCandidates = emptyList(),
    resultPresentation = AnalysisResultPresentation.NONE,
    selectedCandidateIndex = null
)

private fun AnalysisUiState.resetGrokLoginDialog(): AnalysisUiState = copy(
    showGrokLoginDialog = false,
    isGrokLoginPolling = false,
    grokLoginUserCode = "",
    grokLoginVerificationUri = ""
)

private const val MAX_CONSECUTIVE_CLARIFICATIONS = 2

private data class PendingGeneration(
    val count: Int,
    val presentation: AnalysisResultPresentation,
    val generatingMessage: String,
    val failureFallback: String,
    val updateResultFileName: Boolean
)