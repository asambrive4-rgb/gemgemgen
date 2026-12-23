// 역할: 선택된 카테고리에 맞춰 인증 조회와 프롬프트 조립을 병렬 준비해 AI 마스킹 분석을 수행하고 타겟 구간 확정(기존 구간 폴백 포함) 및 분석 캐시를 관리합니다.
package com.example.gemgemgen.analysis.usecase

import com.example.gemgemgen.analysis.domain.AnalysisCategory
import com.example.gemgemgen.analysis.domain.AnalysisCategoryRules
import com.example.gemgemgen.analysis.domain.AnalysisDirection
import com.example.gemgemgen.analysis.domain.AnalysisDirectionPromptPolicy
import com.example.gemgemgen.analysis.domain.AnalysisEditPolicy
import com.example.gemgemgen.analysis.domain.AnalysisMaskingPolicy
import com.example.gemgemgen.analysis.domain.AnalysisPromptBuilder
import com.example.gemgemgen.analysis.domain.AnalysisReport
import com.example.gemgemgen.analysis.domain.AnalysisReportCache
import com.example.gemgemgen.analysis.domain.AnalysisResponseParser
import com.example.gemgemgen.analysis.domain.AnalysisTargetSegment
import com.example.gemgemgen.analysis.domain.AnalysisTargetSegmentPolicy
import com.example.gemgemgen.core.AppDispatchers
import com.example.gemgemgen.core.credential.domain.AnalysisException
import com.example.gemgemgen.core.credential.domain.AnalysisModelRole
import com.example.gemgemgen.core.credential.usecase.AnalysisAiGateway
import com.example.gemgemgen.core.credential.usecase.ResolveAnalysisCredentialUseCase
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** 분석 모델이 모호하다고 판단해 사용자에게 되묻는 질문을 돌려준 경우. */
class AnalysisClarificationNeededException(val question: String) : RuntimeException(question)

data class EnsureTargetResult(
    val target: AnalysisTargetSegment,
    val report: AnalysisReport,
    val cache: AnalysisReportCache,
    val targetChanged: Boolean,
    val warning: String,
    /** true면 캐시 미스 등으로 마스킹 모델 분석 API를 호출함 */
    val didAnalyze: Boolean
)

/**
 * Resolves auto analysis targets and manages report cache hits.
 * Stateless: callers hold [AnalysisReportCache].
 */
class ResolveAnalysisTargetUseCase(
    private val aiGateway: AnalysisAiGateway,
    private val credentialResolver: ResolveAnalysisCredentialUseCase,
    private val dispatchers: AppDispatchers = AppDispatchers()
) {
    suspend fun ensureForGeneration(
        source: String,
        category: AnalysisCategory,
        existingTarget: AnalysisTargetSegment?,
        cache: AnalysisReportCache?,
        selectedDirection: AnalysisDirection? = null,
        customHint: String? = null,
        needsAnalyze: Boolean? = null
    ): EnsureTargetResult {
        val normalizedCustomHint = customHint?.trim().orEmpty()
        val resolved = getOrAnalyzeReport(
            source = source,
            category = category,
            targetSegment = existingTarget,
            cache = cache,
            role = AnalysisModelRole.MASKING,
            selectedDirection = selectedDirection,
            customHint = normalizedCustomHint,
            needsAnalyze = needsAnalyze
        )
        requireNoClarification(resolved.report)
        val detectedTarget = AnalysisTargetSegmentPolicy.fromAutoReport(resolved.report, category)
            ?: existingTarget?.takeIf { AnalysisTargetSegmentPolicy.isStillValid(source, it) }?.copy(category = category)
            ?: throw AnalysisException(
                "자동으로 변주 대상을 찾지 못했습니다. 카테고리를 바꾸거나 추가 요청사항에 바꿀 대상을 구체적으로 적어주세요."
            )
        val autoTarget = AnalysisEditPolicy.envelope(source, detectedTarget, resolved.report)
        val targetChanged = existingTarget != autoTarget
        val displayGoal = if (
            !AnalysisMaskingPolicy.requiresDirectionAwareMasking(category) &&
            (selectedDirection != null || normalizedCustomHint.isNotEmpty())
        ) {
            AnalysisDirectionPromptPolicy.buildDisplayGoal(
                category = category,
                selectedDirection = selectedDirection,
                customHint = normalizedCustomHint,
                fallbackGoal = resolved.report.variationGoal
            )
        } else {
            resolved.report.variationGoal
        }
        val effectiveReport = if (displayGoal != resolved.report.variationGoal) {
            resolved.report.copy(variationGoal = displayGoal)
        } else {
            resolved.report
        }
        val nextCache = if (targetChanged) {
            resolved.cache.copy(targetSegment = autoTarget)
        } else {
            resolved.cache
        }
        return EnsureTargetResult(
            target = autoTarget,
            report = effectiveReport,
            cache = nextCache,
            targetChanged = targetChanged,
            warning = if (targetChanged) {
                effectiveReport.warnings.firstOrNull().orEmpty()
            } else {
                ""
            },
            didAnalyze = resolved.didAnalyze
        )
    }

    private suspend fun getOrAnalyzeReport(
        source: String,
        category: AnalysisCategory,
        targetSegment: AnalysisTargetSegment?,
        cache: AnalysisReportCache?,
        role: AnalysisModelRole,
        selectedDirection: AnalysisDirection?,
        customHint: String,
        needsAnalyze: Boolean? = null
    ): CachedReport {
        val shouldAnalyze = needsAnalyze ?: AnalysisMaskingPolicy.shouldAnalyzeMasking(
            source = source,
            category = category,
            targetSegment = targetSegment,
            cache = cache,
            selectedDirection = selectedDirection,
            customHint = customHint
        )
        if (!shouldAnalyze && cache != null) {
            return CachedReport(report = cache.report, cache = cache, didAnalyze = false)
        }
        val report = analyze(
            sourcePrompt = source,
            category = category,
            role = role,
            selectedDirection = selectedDirection,
            customHint = customHint.ifBlank { null }
        )
        val nextCache = AnalysisReportCache(
            sourcePrompt = source,
            category = category,
            targetSegment = targetSegment,
            report = report,
            selectedDirection = selectedDirection,
            customHint = customHint
        )
        return CachedReport(report = report, cache = nextCache, didAnalyze = true)
    }

    private suspend fun analyze(
        sourcePrompt: String,
        category: AnalysisCategory,
        role: AnalysisModelRole = AnalysisModelRole.MASKING,
        selectedDirection: AnalysisDirection? = null,
        customHint: String? = null
    ): AnalysisReport = withContext(dispatchers.io) {
        if (sourcePrompt.isBlank()) {
            throw AnalysisException("원본 프롬프트를 입력해주세요.")
        }
        val normalizedCustomHint = customHint?.trim().orEmpty()
        val stripped = com.example.gemgemgen.analysis.domain.AnalysisSystemInstructionStripper.strip(
            sourcePrompt = sourcePrompt,
            selectedDirection = selectedDirection,
            customHint = normalizedCustomHint.ifBlank { null }
        )
        val (credential, payload) = coroutineScope {
            val credentialDeferred = async { credentialResolver.resolveForRole(role) }
            val builtPayload = AnalysisPromptBuilder.buildAnalysisPrompt(
                sourcePrompt = stripped.body,
                category = category,
                selectedDirection = selectedDirection,
                customHint = normalizedCustomHint.ifBlank { null }
            )
            credentialDeferred.await() to builtPayload
        }
        val responseText = aiGateway.analyze(
            apiKey = credential.accessTokenOrApiKey,
            modelId = credential.modelId,
            payload = payload,
            provider = credential.provider
        )
        val parsedBodyReport = AnalysisResponseParser.parseReport(responseText, stripped.body)
        val report = com.example.gemgemgen.analysis.domain.AnalysisSystemInstructionStripper.restoreReport(
            bodyReport = parsedBodyReport,
            stripped = stripped,
            includeHeaderInPreserved = category == AnalysisCategory.FREE_EDIT
        )
        if (report.variationGoal.isNotBlank()) {
            report
        } else {
            report.copy(variationGoal = AnalysisCategoryRules.ruleFor(category).goal)
        }
    }

    private data class CachedReport(
        val report: AnalysisReport,
        val cache: AnalysisReportCache,
        val didAnalyze: Boolean
    )

    private fun requireNoClarification(report: AnalysisReport) {
        if (report.clarificationQuestion.isNotBlank()) {
            throw AnalysisClarificationNeededException(report.clarificationQuestion)
        }
    }
}

