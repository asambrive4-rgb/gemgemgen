// 역할: AI 분석 세션 정책(사전조건 평가, 생성 권한, 결과/다이나믹 프롬프트 복사·저장 권한, 세션 초기화 가능 여부)의 도메인 규칙을 검증합니다.
package com.example.gemgemgen.analysis.domain

import com.example.gemgemgen.core.credential.domain.AnalysisProvider

import com.example.gemgemgen.analysis.ui.AnalysisUiState
import com.example.gemgemgen.analysis.ui.canResetSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisSessionPolicyTest {

    @Test
    fun evaluateStartBlockReason_whenBusy_alwaysReturnsNull() {
        val reason = AnalysisSessionPolicy.evaluateStartBlockReason(
            source = "",
            category = AnalysisCategory.FREE_EDIT,
            needsMaskingAnalysis = true,
            maskingProvider = AnalysisProvider.GEMINI,
            hasMaskingCredential = false,
            generationProvider = AnalysisProvider.GROK,
            hasGenerationCredential = false,
            isBusy = true
        )
        assertNull(reason)
    }

    @Test
    fun evaluateStartBlockReason_whenNotBusy_evaluatesPreconditionsInOrder() {
        // 1. 공백 원문
        val blankReason = AnalysisSessionPolicy.evaluateStartBlockReason(
            source = "   ",
            category = AnalysisCategory.FREE_EDIT,
            needsMaskingAnalysis = false,
            maskingProvider = AnalysisProvider.GEMINI,
            hasMaskingCredential = true,
            generationProvider = AnalysisProvider.GROK,
            hasGenerationCredential = true,
            isBusy = false
        )
        assertEquals(AnalysisStartBlockReason.BlankSource, blankReason)

        // 2. 마스킹 키 누락
        val missingMaskingReason = AnalysisSessionPolicy.evaluateStartBlockReason(
            source = "hello prompt",
            category = AnalysisCategory.FREE_EDIT,
            needsMaskingAnalysis = true,
            maskingProvider = AnalysisProvider.GEMINI,
            hasMaskingCredential = false,
            generationProvider = AnalysisProvider.GROK,
            hasGenerationCredential = true,
            isBusy = false
        )
        assertEquals(AnalysisStartBlockReason.MissingMaskingCredential(AnalysisProvider.GEMINI), missingMaskingReason)

        // 3. 생성 키 누락
        val missingGenerationReason = AnalysisSessionPolicy.evaluateStartBlockReason(
            source = "hello prompt",
            category = AnalysisCategory.FREE_EDIT,
            needsMaskingAnalysis = false,
            maskingProvider = AnalysisProvider.GEMINI,
            hasMaskingCredential = true,
            generationProvider = AnalysisProvider.GROK,
            hasGenerationCredential = false,
            isBusy = false
        )
        assertEquals(AnalysisStartBlockReason.MissingGenerationCredential(AnalysisProvider.GROK), missingGenerationReason)

        // 4. 모든 조건 충족 -> null
        val allowedReason = AnalysisSessionPolicy.evaluateStartBlockReason(
            source = "hello prompt",
            category = AnalysisCategory.FREE_EDIT,
            needsMaskingAnalysis = true,
            maskingProvider = AnalysisProvider.GEMINI,
            hasMaskingCredential = true,
            generationProvider = AnalysisProvider.GROK,
            hasGenerationCredential = true,
            isBusy = false
        )
        assertNull(allowedReason)
    }

    @Test
    fun canGenerateTxt_blocksFreeEditAndAllowsOtherCategories() {
        assertFalse(
            AnalysisSessionPolicy.canGenerateTxt(
                category = AnalysisCategory.FREE_EDIT,
                canGenerate = true
            )
        )
        assertTrue(
            AnalysisSessionPolicy.canGenerateTxt(
                category = AnalysisCategory.WOMEN_CLOTHING,
                canGenerate = true
            )
        )
        assertFalse(
            AnalysisSessionPolicy.canGenerateTxt(
                category = AnalysisCategory.WOMEN_CLOTHING,
                canGenerate = false
            )
        )
    }

    @Test
    fun canCopyOrSave_allowsOnlyWhenTxtModeAndCandidatesExistAndNotBusy() {
        // TXT 모드 + 후보 존재 + IDLE -> 허용
        assertTrue(
            AnalysisSessionPolicy.canCopyOrSave(
                resultPresentation = AnalysisResultPresentation.TXT,
                candidateCount = 3,
                status = AnalysisStatus.SUCCESS
            )
        )

        // 후보 없음 -> 차단
        assertFalse(
            AnalysisSessionPolicy.canCopyOrSave(
                resultPresentation = AnalysisResultPresentation.TXT,
                candidateCount = 0,
                status = AnalysisStatus.SUCCESS
            )
        )

        // TXT 모드가 아님 (NONE) -> 차단
        assertFalse(
            AnalysisSessionPolicy.canCopyOrSave(
                resultPresentation = AnalysisResultPresentation.NONE,
                candidateCount = 3,
                status = AnalysisStatus.SUCCESS
            )
        )

        // Busy 상태 -> 차단
        assertFalse(
            AnalysisSessionPolicy.canCopyOrSave(
                resultPresentation = AnalysisResultPresentation.TXT,
                candidateCount = 3,
                status = AnalysisStatus.GENERATING
            )
        )
    }

    @Test
    fun canCopyDynamicPrompt_allowsWhenCandidatesExistAndNotBusy() {
        // 후보 존재 + SUCCESS -> 허용
        assertTrue(
            AnalysisSessionPolicy.canCopyDynamicPrompt(
                candidateCount = 3,
                status = AnalysisStatus.SUCCESS
            )
        )

        // 후보 없음 -> 차단
        assertFalse(
            AnalysisSessionPolicy.canCopyDynamicPrompt(
                candidateCount = 0,
                status = AnalysisStatus.SUCCESS
            )
        )

        // Busy 상태 -> 차단
        assertFalse(
            AnalysisSessionPolicy.canCopyDynamicPrompt(
                candidateCount = 3,
                status = AnalysisStatus.GENERATING
            )
        )
    }

    @Test
    fun canResetSession_evaluatesAllSessionStateProperties() {
        // 1. 완전히 깨끗한 초기 상태는 리셋 불가
        assertFalse(
            AnalysisSessionPolicy.canResetSession(AnalysisUiState())
        )

        // 2. 원문이 있는 경우
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(sourcePrompt = "something")
            )
        )

        // 3. 기본 카테고리가 아닌 경우
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(selectedCategory = AnalysisCategory.WOMEN_POSE)
            )
        )

        // 4. 타겟 세그먼트가 있는 경우
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(
                    targetSegment = AnalysisTargetSegment(
                        text = "test",
                        startIndex = 0,
                        endIndex = 4,
                        category = AnalysisCategory.FREE_EDIT
                    )
                )
            )
        )

        // 5. 생성된 후보가 있는 경우
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(generatedCandidates = listOf("candidate"))
            )
        )

        // 6. 방향 선택이 있는 경우
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(selectedDirectionIds = setOf("dir1"))
            )
        )

        // 7. 커스텀 힌트가 있는 경우
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(customHint = "hint")
            )
        )

        // 8. txtCount가 기본값이 아닌 경우
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(txtCount = 5)
            )
        )

        // 9. 결과 파일명이 기본값이 아닌 경우
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(resultFileName = "custom.txt")
            )
        )

        // 10. 후보 인덱스가 선택된 경우
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(selectedCandidateIndex = 0)
            )
        )

        // 11. 자동화에 후보가 적용된 경우
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(hasAppliedCandidateToAutomation = true)
            )
        )

        // 12. 덮어쓰기 대기 상태인 경우
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(pendingOverwriteFileName = "dup.txt")
            )
        )

        // 13. 에러 또는 메시지가 있는 경우
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(error = "some error")
            )
        )
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(message = "some message")
            )
        )
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(warning = "some warning")
            )
        )

        // 14. Busy 상태인 경우
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                AnalysisUiState(status = AnalysisStatus.GENERATING)
            )
        )
    }

    @Test
    fun canResetSession_withPureDomainParameters_evaluatesCorrectly() {
        // 기본값만 있는 경우 리셋 불가
        assertFalse(
            AnalysisSessionPolicy.canResetSession(
                sourcePrompt = "",
                selectedCategory = DEFAULT_ANALYSIS_CATEGORY,
                hasTargetSegment = false,
                hasGeneratedCandidates = false,
                hasSelectedDirections = false,
                customHint = "",
                txtCount = AnalysisTxtCountPolicy.DEFAULT_COUNT,
                resultFileName = DEFAULT_ANALYSIS_RESULT_FILE_NAME,
                hasSelectedCandidate = false,
                hasAppliedCandidateToAutomation = false,
                hasPendingOverwriteFile = false,
                hasErrorOrMessage = false,
                isBusy = false
            )
        )

        // 원문이 있는 경우 리셋 가능
        assertTrue(
            AnalysisSessionPolicy.canResetSession(
                sourcePrompt = "some prompt",
                selectedCategory = DEFAULT_ANALYSIS_CATEGORY,
                hasTargetSegment = false,
                hasGeneratedCandidates = false,
                hasSelectedDirections = false,
                customHint = "",
                txtCount = AnalysisTxtCountPolicy.DEFAULT_COUNT,
                resultFileName = DEFAULT_ANALYSIS_RESULT_FILE_NAME,
                hasSelectedCandidate = false,
                hasAppliedCandidateToAutomation = false,
                hasPendingOverwriteFile = false,
                hasErrorOrMessage = false,
                isBusy = false
            )
        )
    }
}
