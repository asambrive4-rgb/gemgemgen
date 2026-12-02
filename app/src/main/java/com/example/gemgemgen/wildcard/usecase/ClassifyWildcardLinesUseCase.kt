// 역할: AI 모델을 호출하여 와일드카드 파일 내의 단어들을 의미별로 자동 분류합니다.
package com.example.gemgemgen.wildcard.usecase

import com.example.gemgemgen.core.credential.domain.AnalysisException
import com.example.gemgemgen.core.credential.domain.AnalysisModelRole
import com.example.gemgemgen.core.credential.usecase.AnalysisAiGateway
import com.example.gemgemgen.core.credential.usecase.ResolveAnalysisCredentialUseCase
import com.example.gemgemgen.core.AppDispatchers
import com.example.gemgemgen.wildcard.domain.WildcardClassifyPromptBuilder
import com.example.gemgemgen.wildcard.domain.WildcardClassifyResponseParser
import com.example.gemgemgen.wildcard.domain.WildcardClassifyResult
import com.example.gemgemgen.wildcard.domain.WildcardClassifyResultPolicy
import com.example.gemgemgen.wildcard.domain.WildcardFileParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

class ClassifyWildcardLinesUseCase(
    private val aiGateway: AnalysisAiGateway,
    private val credentialResolver: ResolveAnalysisCredentialUseCase,
    private val dispatchers: AppDispatchers = AppDispatchers()
) {
    suspend fun classify(
        editingText: String,
        criteria: String
    ): WildcardClassifyResult = withContext(dispatchers.io) {
        val trimmedCriteria = criteria.trim()
        if (trimmedCriteria.isEmpty()) {
            throw AnalysisException("분류 기준을 입력해주세요.")
        }

        val sourceLines = WildcardFileParser.parseItems(editingText)
        if (sourceLines.isEmpty()) {
            throw AnalysisException("분류할 줄이 없습니다.")
        }

        val credential = credentialResolver.resolveForRole(AnalysisModelRole.GENERATION)
        val payload = WildcardClassifyPromptBuilder.build(
            criteria = trimmedCriteria,
            lines = sourceLines
        )
        val responseText = aiGateway.analyze(
            apiKey = credential.accessTokenOrApiKey,
            modelId = credential.modelId,
            payload = payload,
            provider = credential.provider
        )
        val rawGroups = try {
            WildcardClassifyResponseParser.parseGroups(responseText)
        } catch (error: RuntimeException) {
            if (error is CancellationException) throw error
            throw AnalysisException(error.message ?: "분류 결과를 해석하지 못했습니다.")
        }

        val (groups, droppedLines) = WildcardClassifyResultPolicy.reconcile(
            sourceLines = sourceLines,
            rawGroups = rawGroups
        )
        if (groups.isEmpty()) {
            throw AnalysisException("분류 결과가 비어 있습니다. 기준을 바꿔 다시 시도해주세요.")
        }

        WildcardClassifyResult(
            criteria = trimmedCriteria,
            sourceLines = sourceLines,
            groups = groups,
            droppedLines = droppedLines
        )
    }
}
