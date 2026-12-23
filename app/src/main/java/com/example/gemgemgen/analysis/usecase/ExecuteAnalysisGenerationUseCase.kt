// 역할: AI 프롬프트 분석 전제조건 검사, 타겟 구간 확정·캐시 보존 및 텍스트 생성을 조율합니다.
package com.example.gemgemgen.analysis.usecase

import com.example.gemgemgen.analysis.domain.AnalysisCategory
import com.example.gemgemgen.analysis.domain.AnalysisDirection
import com.example.gemgemgen.analysis.domain.DEFAULT_ANALYSIS_CATEGORY
import com.example.gemgemgen.analysis.domain.AnalysisMaskingPolicy
import com.example.gemgemgen.core.credential.domain.AnalysisProvider
import com.example.gemgemgen.analysis.domain.AnalysisReportCache
import com.example.gemgemgen.analysis.domain.AnalysisSessionPolicy
import com.example.gemgemgen.analysis.domain.AnalysisStartBlockReason
import com.example.gemgemgen.analysis.domain.AnalysisTargetSegment
import com.example.gemgemgen.core.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

enum class AnalysisGenerationStep {
    MASKING,
    GENERATING
}

data class ExecuteAnalysisGenerationRequest(
    val sourcePrompt: String,
    val category: AnalysisCategory = DEFAULT_ANALYSIS_CATEGORY,
    val targetSegment: AnalysisTargetSegment?,
    val cache: AnalysisReportCache?,
    val count: Int,
    val selectedDirection: AnalysisDirection? = null,
    val customHint: String = "",
    val maskingProvider: AnalysisProvider,
    val hasMaskingCredential: Boolean,
    val generationProvider: AnalysisProvider,
    val hasGenerationCredential: Boolean,
    val failureFallback: String = "생성에 실패했습니다."
)

sealed interface ExecuteAnalysisGenerationResult {
    data class Blocked(val reason: AnalysisStartBlockReason) : ExecuteAnalysisGenerationResult
    data class Success(
        val candidates: List<String>,
        val targetSegment: AnalysisTargetSegment,
        val cache: AnalysisReportCache,
        val warning: String,
        val didAnalyze: Boolean,
        val variationGoal: String = ""
    ) : ExecuteAnalysisGenerationResult
    data class Failure(
        val message: String,
        val cache: AnalysisReportCache? = null
    ) : ExecuteAnalysisGenerationResult
    /** 분석 모델이 되물은 질문. 사용자가 답하면 지시에 합쳐 다시 실행한다. */
    data class NeedsClarification(val question: String) : ExecuteAnalysisGenerationResult
}

class ExecuteAnalysisGenerationUseCase(
    private val resolveTarget: ResolveAnalysisTargetUseCase,
    private val generateTxtUseCase: GenerateAnalysisTxtUseCase,
    private val dispatchers: AppDispatchers = AppDispatchers()
) {
    suspend fun execute(
        request: ExecuteAnalysisGenerationRequest,
        onStep: ((AnalysisGenerationStep) -> Unit)? = null,
        onTargetChanged: ((AnalysisTargetSegment, String, String) -> Unit)? = null
    ): ExecuteAnalysisGenerationResult = withContext(dispatchers.io) {
        val needsMaskingAnalysis = AnalysisMaskingPolicy.shouldAnalyzeMasking(
            source = request.sourcePrompt,
            category = request.category,
            targetSegment = request.targetSegment,
            cache = request.cache,
            selectedDirection = request.selectedDirection,
            customHint = request.customHint
        )
        val blockedReason = AnalysisSessionPolicy.evaluateStartBlockReason(
            source = request.sourcePrompt,
            category = request.category,
            needsMaskingAnalysis = needsMaskingAnalysis,
            maskingProvider = request.maskingProvider,
            hasMaskingCredential = request.hasMaskingCredential,
            generationProvider = request.generationProvider,
            hasGenerationCredential = request.hasGenerationCredential
        )
        if (blockedReason != null) {
            return@withContext ExecuteAnalysisGenerationResult.Blocked(blockedReason)
        }
        val category = request.category

        if (needsMaskingAnalysis) {
            onStep?.invoke(AnalysisGenerationStep.MASKING)
        } else {
            onStep?.invoke(AnalysisGenerationStep.GENERATING)
        }

        var resolvedCache: AnalysisReportCache? = if (!needsMaskingAnalysis) request.cache else null
        try {
            val ensured = resolveTarget.ensureForGeneration(
                source = request.sourcePrompt,
                category = category,
                existingTarget = request.targetSegment,
                cache = request.cache,
                selectedDirection = request.selectedDirection,
                customHint = request.customHint,
                needsAnalyze = needsMaskingAnalysis
            )
            resolvedCache = ensured.cache
            coroutineContext.ensureActive()

            if (ensured.targetChanged) {
                onTargetChanged?.invoke(ensured.target, ensured.warning, ensured.report.variationGoal)
            }

            if (needsMaskingAnalysis) {
                onStep?.invoke(AnalysisGenerationStep.GENERATING)
            }

            val result = generateTxtUseCase.generate(
                sourcePrompt = request.sourcePrompt,
                category = category,
                targetSegment = ensured.target,
                analysisReport = ensured.report,
                count = request.count,
                selectedDirection = request.selectedDirection,
                customHint = request.customHint
            )
            coroutineContext.ensureActive()

            ExecuteAnalysisGenerationResult.Success(
                candidates = result.candidates,
                targetSegment = ensured.target,
                cache = ensured.cache,
                warning = result.warning,
                didAnalyze = ensured.didAnalyze,
                variationGoal = ensured.report.variationGoal
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: AnalysisClarificationNeededException) {
            ExecuteAnalysisGenerationResult.NeedsClarification(e.question)
        } catch (e: Exception) {
            ExecuteAnalysisGenerationResult.Failure(
                message = e.message ?: request.failureFallback,
                cache = resolvedCache
            )
        }
    }
}
