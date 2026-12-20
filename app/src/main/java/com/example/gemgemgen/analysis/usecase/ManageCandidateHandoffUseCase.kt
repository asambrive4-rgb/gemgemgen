// 역할: 생성된 AI 후보를 자동화 프롬프트에 반영(치환)하고 최초 원본으로 복원하는 세션을 관리합니다.
package com.example.gemgemgen.analysis.usecase

import com.example.gemgemgen.analysis.domain.AnalysisTargetSegment
import com.example.gemgemgen.analysis.domain.AnalysisTargetSegmentPolicy
import com.example.gemgemgen.analysis.domain.CandidateAutomationSession
import com.example.gemgemgen.core.AppDispatchers
import com.example.gemgemgen.core.ClipboardGateway
import com.example.gemgemgen.core.PromptWorkspace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

sealed interface ApplyCandidateResult {
    data class Success(val session: CandidateAutomationSession) : ApplyCandidateResult
    data class SegmentMissing(
        val message: String = "마스킹 구간이 없어 자동화 프롬프트에 반영할 수 없습니다."
    ) : ApplyCandidateResult
    data class SegmentInvalid(
        val message: String = "마스킹 구간이 원문과 맞지 않아 교체할 수 없습니다."
    ) : ApplyCandidateResult
    data class ReplacementFailed(
        val message: String = "후보는 복사했지만 자동화 프롬프트에서 교체할 구간을 찾지 못했습니다. 자동화에서 원문을 다시 가져와 주세요."
    ) : ApplyCandidateResult
    data class Failure(
        val message: String
    ) : ApplyCandidateResult
}

sealed interface RestorePromptResult {
    data object NoSession : RestorePromptResult
    data object Success : RestorePromptResult
    data class ReplacementFailed(
        val message: String = "자동화 프롬프트에서 복원할 구간을 찾지 못했습니다. 자동화에서 원문을 다시 가져와 주세요."
    ) : RestorePromptResult
    data class Failure(
        val message: String
    ) : RestorePromptResult
}

class ManageCandidateHandoffUseCase(
    private val clipboardGateway: ClipboardGateway,
    private val promptWorkspace: PromptWorkspace? = null,
    private val dispatchers: AppDispatchers = AppDispatchers()
) {
    var currentSession: CandidateAutomationSession? = null
        private set

    fun clearSession() {
        currentSession = null
    }

    suspend fun applyCandidate(
        candidate: String,
        sourcePrompt: String,
        targetSegment: AnalysisTargetSegment?
    ): ApplyCandidateResult = withContext(dispatchers.io) {
        val segment = targetSegment?.takeIf { it.isValid }
            ?: return@withContext ApplyCandidateResult.SegmentMissing()

        if (!AnalysisTargetSegmentPolicy.isStillValid(sourcePrompt, segment)) {
            return@withContext ApplyCandidateResult.SegmentInvalid()
        }

        // 원문·마스킹 구간이 바뀌었거나 자동화 프롬프트가 외부에서 변경돼 이전 적용 후보가 사라졌으면
        // 이전 세션을 자동 확정(해제)하고 현재 마스킹 구간 기준으로 새 치환을 시작한다.
        val activeSession = currentSession?.takeIf { session ->
            if (!session.matches(sourcePrompt, segment)) {
                false
            } else {
                val livePrompt = promptWorkspace?.resolveCurrentPrompt().orEmpty()
                livePrompt.isBlank() || livePrompt.contains(session.appliedCandidate)
            }
        }

        val expectedSegment = activeSession?.appliedCandidate ?: segment.text
        val preferredStartIndex = activeSession?.automationSegmentStartIndex ?: segment.startIndex

        try {
            clipboardGateway.writeText(candidate)
            val appliedStartIndex = promptWorkspace?.replaceSegment(
                expectedSegment,
                candidate,
                preferredStartIndex
            ) ?: return@withContext ApplyCandidateResult.ReplacementFailed()

            val newSession = CandidateAutomationSession(
                originalSource = activeSession?.originalSource ?: sourcePrompt,
                targetSegment = activeSession?.targetSegment ?: segment,
                appliedCandidate = candidate,
                automationSegmentStartIndex = appliedStartIndex
            )
            currentSession = newSession
            ApplyCandidateResult.Success(newSession)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ApplyCandidateResult.Failure(e.message ?: "후보 적용에 실패했습니다.")
        }
    }

    fun restoreOriginalPrompt(): RestorePromptResult {
        val session = currentSession ?: return RestorePromptResult.NoSession
        return try {
            promptWorkspace?.replaceSegment(
                session.appliedCandidate,
                session.targetSegment.text,
                session.automationSegmentStartIndex
            ) ?: return RestorePromptResult.ReplacementFailed()

            currentSession = null
            RestorePromptResult.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RestorePromptResult.Failure(e.message ?: "원본 복원에 실패했습니다.")
        }
    }
}
