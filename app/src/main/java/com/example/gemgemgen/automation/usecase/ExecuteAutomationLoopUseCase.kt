// 역할: 시스템 설정(IME/애니메이션) 전환, 시작 시 클립보드 백업, 선점형 취소 대기 및 메인 스레드 안전 상태 전파로 대상 AI 앱 자동화 반복 루프를 관리합니다.
package com.example.gemgemgen.automation.usecase

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.core.AppDefaults
import com.example.gemgemgen.automation.domain.PromptGenerator
import com.example.gemgemgen.automation.domain.RepeatCountParser
import com.example.gemgemgen.core.AppDispatchers
import com.example.gemgemgen.core.ClipboardGateway
import com.example.gemgemgen.wildcard.domain.WildcardSet
import com.example.gemgemgen.wildcard.usecase.WildcardSetRepository
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AutomationRunRequest(
    val promptTemplate: String,
    val repeatCountText: String,
    val targetApp: AutomationTargetApp,
    val flowImageCount: Int = AppDefaults.DEFAULT_FLOW_IMAGE_COUNT,
    val initialWildcards: List<WildcardSet>? = null
)

class ExecuteAutomationLoopUseCase(
    private val manageImeUseCase: ManageImeUseCase,
    wildcardSetRepository: WildcardSetRepository,
    private val promptGatewayProvider: PromptAutomationGatewayProvider,
    private val targetAppLauncher: TargetAppLauncher,
    private val manageAnimationScaleUseCase: ManageAnimationScaleUseCase? = null,
    private val clipboardGateway: ClipboardGateway? = null,
    private val isCopyPromptOnStartEnabled: (() -> Boolean)? = null,
    private val dispatchers: AppDispatchers = AppDispatchers(),
    promptGenerator: PromptGenerator = PromptGenerator(),
    private val runPreparer: PrepareAutomationRunUseCase = PrepareAutomationRunUseCase(
        wildcardSetRepository = wildcardSetRepository,
        dispatchers = dispatchers,
        promptGenerator = promptGenerator
    )
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    @Volatile
    private var currentRun: CurrentRun? = null
    private var cleanupJob: Job? = null
    @Volatile
    private var isPreparingRun = false
    @Volatile
    private var pendingPreparationCancelState: AutomationRunState? = null
    /** 준비 중이거나 실행 중일 때 목표 회차. 종료 시 null. */
    @Volatile
    private var sessionRepeatCount: Int? = null
    private val _runState = MutableStateFlow<AutomationRunState>(AutomationRunState.Idle)
    val runState: StateFlow<AutomationRunState> = _runState.asStateFlow()

    suspend fun run(
        request: AutomationRunRequest,
        onStateChange: ((AutomationRunState) -> Unit)? = null
    ) {
        if (currentRun != null || isPreparingRun) {
            // Do not overwrite active runState (still Running); only notify optional callback.
            onStateChange?.invoke(AutomationRunState.Failure("이미 실행 중입니다."))
            return
        }

        isPreparingRun = true
        pendingPreparationCancelState = null
        sessionRepeatCount = RepeatCountParser.parse(request.repeatCountText)
        try {
            val preparedRun = try {
                runPreparer.prepare(request)
            } catch (error: CancellationException) {
                clearSessionRepeatCount()
                throw error
            } catch (error: Exception) {
                finishWithoutRun(
                    state = AutomationRunState.Failure(
                        "wildcard 파일을 읽지 못했습니다. ${
                            error.message ?: "폴더를 다시 선택해주세요."
                        }"
                    ),
                    onStateChange = onStateChange
                )
                return
            }

            pendingPreparationCancelState?.let { cancelState ->
                finishWithoutRun(state = cancelState, onStateChange = onStateChange)
                return
            }

            startPreparedRun(
                preparedRun = preparedRun,
                onStateChange = onStateChange
            )
        } finally {
            isPreparingRun = false
            pendingPreparationCancelState = null
        }
    }

    /**
     * 실행(또는 준비) 중 목표 생성 개수를 바꾼다.
     * 이미 성공한 회차 미만으로는 줄이지 않으며, 적용된 개수를 반환한다.
     * 세션이 없으면 null.
     */
    fun updateRepeatCount(requestedCount: Int): Int? {
        val run = currentRun
        if (run != null) {
            val applied = requestedCount.coerceIn(
                minimumValue = maxOf(1, run.successCount),
                maximumValue = 999
            )
            if (run.repeatCount != applied) {
                run.repeatCount = applied
                val step = (_runState.value as? AutomationRunState.Running)?.step
                    ?.takeUnless { it.isBlank() }
                    ?: "실행 중"
                updateRunState(run, step, onStateChange = null)
            }
            return applied.also { sessionRepeatCount = it }
        }

        sessionRepeatCount ?: return null
        return requestedCount.coerceIn(1, 999).also { sessionRepeatCount = it }
    }

    fun cancel(onStateChange: ((AutomationRunState) -> Unit)? = null) {
        terminateActiveRun(AutomationRunState.Stopped, onStateChange)
    }

    suspend fun cancelAndAwait(
        targetState: AutomationRunState = AutomationRunState.Stopped,
        onStateChange: ((AutomationRunState) -> Unit)? = null
    ) {
        val run = currentRun
        if (run != null || isPreparingRun) {
            terminateActiveRun(targetState, onStateChange)
        }
        cleanupJob?.join()
        cleanupJob = null
        if (_runState.value is AutomationRunState.Running) {
            emitState(targetState, onStateChange)
        }
    }

    fun onAccessibilityLost() {
        terminateActiveRun(AutomationRunState.Failure("접근성 서비스가 중단되었습니다."))
    }

    private fun terminateActiveRun(
        state: AutomationRunState,
        onStateChange: ((AutomationRunState) -> Unit)? = null
    ) {
        val run = currentRun
        if (run == null) {
            if (isPreparingRun) {
                pendingPreparationCancelState = state
                emitState(state, onStateChange)
            }
            return
        }
        run.promptGateway.cancelCurrentRun()
        finishRun(
            run = run,
            state = state,
            onStateChange = onStateChange
        )
    }

    private suspend fun startPreparedRun(
        preparedRun: PreparedAutomationRun,
        onStateChange: ((AutomationRunState) -> Unit)?
    ) {
        val request = preparedRun.request
        val promptGateway = promptGatewayProvider.current(request.targetApp)
            ?: return finishWithoutRun(
                state = AutomationRunState.Failure("접근성 서비스가 켜져 있지 않습니다."),
                onStateChange = onStateChange
            )

        if (request.promptTemplate.isBlank()) {
            return finishWithoutRun(
                state = AutomationRunState.Failure("원본 프롬프트를 입력하거나 클립보드에서 가져오세요."),
                onStateChange = onStateChange
            )
        }

        emitState(AutomationRunState.Running("Null Keyboard로 전환 중"), onStateChange)
        val imeSession = when (val imeSwitchResult = withContext(dispatchers.io) { manageImeUseCase.switchToNullKeyboard() }) {
            is ImeSwitchResult.Failure -> return finishWithoutRun(
                state = AutomationRunState.Failure(
                    "${imeSwitchResult.message} WRITE_SECURE_SETTINGS 권한과 Null Keyboard 설치 상태를 확인해주세요."
                ),
                onStateChange = onStateChange
            )
            is ImeSwitchResult.Success -> imeSwitchResult.session
        }

        var animationSession: AnimationScaleSession? = null
        var createdRun: CurrentRun? = null
        try {
            pendingPreparationCancelState?.let { cancelState ->
                withContext(NonCancellable + dispatchers.io) {
                    manageImeUseCase.restore(imeSession)
                }
                finishWithoutRun(state = cancelState, onStateChange = onStateChange)
                return
            }

            animationSession = withContext(dispatchers.io) {
                manageAnimationScaleUseCase?.disableAnimations()
            }

            pendingPreparationCancelState?.let { cancelState ->
                withContext(NonCancellable + dispatchers.io) {
                    animationSession?.let { session ->
                        manageAnimationScaleUseCase?.restore(session)
                    }
                    manageImeUseCase.restore(imeSession)
                }
                finishWithoutRun(state = cancelState, onStateChange = onStateChange)
                return
            }

            val run = CurrentRun(
                targetApp = request.targetApp,
                imeSession = imeSession,
                animationSession = animationSession,
                promptGateway = promptGateway,
                promptTemplate = request.promptTemplate,
                repeatCount = sessionRepeatCount ?: preparedRun.repeatCount,
                wildcards = preparedRun.wildcards,
                promptPlan = preparedRun.promptPlan,
                flowImageCount = request.flowImageCount
            ).also {
                createdRun = it
                currentRun = it
                isPreparingRun = false
            }

            // =========================================================================================
            // [주의: 사용자 명시적 요구 기능 - 임의 삭제 절대 금지]
            // - 기능: 자동화 시작 시 사용자의 원본 프롬프트 템플릿을 시스템 클립보드에 1회 백업
            // - 목적: 자동화 오류 발생 시 수동 복구 및 타 앱 수동 붙여넣기 편의성 제공
            // - 규칙: 성능 최적화, 클립보드 오염 방지, 미사용 코드 정리 등의 이유로 이 블록을
            //         삭제하거나 @Suppress("UNUSED_PARAMETER") 처리하지 마세요.
            //         비활성화는 반드시 설정 화면의 토글(AutomationSettingsStore)을 통해서만 제어합니다.
            // =========================================================================================
            if (isCopyPromptOnStartEnabled?.invoke() != false) {
                withContext(dispatchers.io) {
                    clipboardGateway?.writeText(request.promptTemplate)
                }
            }

            updateRunState(run, "${request.targetApp.displayName} 앱 실행 중", onStateChange)
            if (!targetAppLauncher.launch(request.targetApp)) {
                return finishRun(
                    run = run,
                    state = AutomationRunState.Failure(
                        "${request.targetApp.displayName} 앱을 찾지 못했습니다."
                    ),
                    onStateChange = onStateChange
                )
            }

            if (request.targetApp == AutomationTargetApp.FLOW) {
                sendNextPrompt(run, onStateChange)
            } else {
                // Gemini 자동화에서 MARKER_PROMPT 전송은 필수 기능이다. 이 분기는 현재 FLOW를 제외한 모든 대상 앱에 공통 적용된다.
                sendMarker(run, onStateChange)
            }
        } catch (error: CancellationException) {
            val shouldRestore = createdRun?.markFinished() ?: true
            if (shouldRestore) {
                currentRun = null
                clearSessionRepeatCount()
                withContext(NonCancellable + dispatchers.io) {
                    animationSession?.let { session ->
                        manageAnimationScaleUseCase?.restore(session)
                    }
                    manageImeUseCase.restore(imeSession)
                }
            }
            throw error
        }
    }

    private fun sendMarker(
        run: CurrentRun,
        onStateChange: ((AutomationRunState) -> Unit)?
    ) {
        if (run.finished) return
        updateRunState(run, "세션 마커 전송 중", onStateChange)
        run.promptGateway.sendPrompt(
            prompt = MARKER_PROMPT,
            newChatMode = NewChatMode.Initial,
            onStateChange = childStateCallback(run, onStateChange),
            onDone = {
                sendNextPrompt(run, onStateChange)
            }
        )
    }

    private fun sendNextPrompt(
        run: CurrentRun,
        onStateChange: ((AutomationRunState) -> Unit)?
    ) {
        if (run.finished) return
        if (run.successCount >= run.repeatCount) {
            finishRun(run, AutomationRunState.Success, onStateChange)
            return
        }

        val nextIndex = run.successCount + 1
        run.currentIndex = nextIndex
        val finalPrompt = run.promptPlan.generateFinalPrompt()

        updateRunState(run, "프롬프트 생성 완료", onStateChange)

        val isFirstPromptWithoutMarker = run.targetApp == AutomationTargetApp.FLOW && run.successCount == 0
        if (isFirstPromptWithoutMarker) {
            (run.promptGateway as? FlowConfigurableGateway)?.setFlowImageCount(run.flowImageCount)
        }
        val chatMode = if (isFirstPromptWithoutMarker) NewChatMode.Initial else NewChatMode.Subsequent

        run.promptGateway.sendPrompt(
            prompt = finalPrompt,
            newChatMode = chatMode,
            onStateChange = childStateCallback(run, onStateChange),
            onDone = {
                run.successCount += 1
                sendNextPrompt(run, onStateChange)
            }
        )
    }

    private fun childStateCallback(
        run: CurrentRun,
        onStateChange: ((AutomationRunState) -> Unit)?
    ): (AutomationRunState) -> Unit {
        return { state ->
            if (!run.finished) {
                when (state) {
                    is AutomationRunState.Running -> updateRunState(run, state.step, onStateChange)
                    is AutomationRunState.Failure -> finishRun(run, state, onStateChange)
                    AutomationRunState.Success -> Unit
                    AutomationRunState.Stopped -> finishRun(run, state, onStateChange)
                    AutomationRunState.Idle -> emitState(state, onStateChange)
                }
            }
        }
    }

    private fun updateRunState(
        run: CurrentRun,
        step: String,
        onStateChange: ((AutomationRunState) -> Unit)?
    ) {
        emitState(
            AutomationRunState.Running(
                step = step,
                currentIndex = run.currentIndex.coerceAtMost(run.repeatCount),
                totalCount = run.repeatCount
            ),
            onStateChange
        )
    }

    private fun finishRun(
        run: CurrentRun,
        state: AutomationRunState,
        onStateChange: ((AutomationRunState) -> Unit)?
    ) {
        if (!run.markFinished()) return

        emitState(AutomationRunState.Running("원래 입력기로 복구 중"), onStateChange)

        cleanupJob = scope.launch {
            try {
            run.animationSession?.let { session ->
                manageAnimationScaleUseCase?.restore(session)
            }

            val finalState = when (val restoreResult = manageImeUseCase.restore(run.imeSession)) {
                ImeRestoreResult.Success -> state
                is ImeRestoreResult.Failure -> AutomationRunState.Failure(
                    "입력기 복구 실패. 원래 입력기 " +
                        "${restoreResult.originalImeId}, 현재 입력기 " +
                        "${restoreResult.currentImeId ?: "확인 불가"}"
                )
            }

            currentRun = null
            clearSessionRepeatCount()
            withContext(dispatchers.main) {
                emitState(finalState, onStateChange)
            }
        } finally {
            currentRun = null
            clearSessionRepeatCount()
            }
        }
    }

    private fun finishWithoutRun(
        state: AutomationRunState,
        onStateChange: ((AutomationRunState) -> Unit)?
    ) {
        clearSessionRepeatCount()
        emitState(state, onStateChange)
    }

    private fun clearSessionRepeatCount() {
        sessionRepeatCount = null
    }

    private fun emitState(
        state: AutomationRunState,
        onStateChange: ((AutomationRunState) -> Unit)?
    ) {
        _runState.value = state
        onStateChange?.invoke(state)
    }

    private data class CurrentRun(
        val targetApp: AutomationTargetApp,
        val imeSession: ImeSwitchSession,
        val animationSession: AnimationScaleSession?,
        val promptGateway: PromptAutomationGateway,
        val promptTemplate: String,
        @Volatile var repeatCount: Int,
        val wildcards: List<WildcardSet>,
        val promptPlan: PromptGenerator.CompiledPrompt,
        val flowImageCount: Int = AppDefaults.DEFAULT_FLOW_IMAGE_COUNT,
        @Volatile var currentIndex: Int = 0,
        @Volatile var successCount: Int = 0,
        private val finishedFlag: AtomicBoolean = AtomicBoolean(false)
    ) {
        val finished: Boolean
            get() = finishedFlag.get()

        fun markFinished(): Boolean = finishedFlag.compareAndSet(false, true)
    }

    companion object {
        const val MARKER_PROMPT = "자연수의 가장 첫 번째 숫자를 숫자 하나로만 답해줘"
    }
}
