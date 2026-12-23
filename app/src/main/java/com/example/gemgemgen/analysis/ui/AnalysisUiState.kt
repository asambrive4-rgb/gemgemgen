// 역할: 분석 화면의 현재 입력값, 추천 방향 칩(기본+사용자), 진행 상태, 분석 결과를 표현하며 세션 규칙 판단을 도메인 정책에 위임합니다.
package com.example.gemgemgen.analysis.ui

import com.example.gemgemgen.analysis.domain.AnalysisCategory
import com.example.gemgemgen.analysis.domain.AnalysisDirection
import com.example.gemgemgen.analysis.domain.AnalysisDirectionCatalog
import com.example.gemgemgen.core.credential.domain.AnalysisModelRole
import com.example.gemgemgen.core.credential.domain.AnalysisProvider
import com.example.gemgemgen.analysis.domain.AnalysisResultPresentation
import com.example.gemgemgen.analysis.domain.AnalysisSessionPolicy
import com.example.gemgemgen.analysis.domain.AnalysisStartBlockReason
import com.example.gemgemgen.analysis.domain.AnalysisStatus
import com.example.gemgemgen.analysis.domain.AnalysisTargetSegment
import com.example.gemgemgen.analysis.domain.AnalysisTxtCountPolicy
import com.example.gemgemgen.analysis.domain.DEFAULT_ANALYSIS_CATEGORY
import com.example.gemgemgen.analysis.domain.DEFAULT_ANALYSIS_RESULT_FILE_NAME
import com.example.gemgemgen.core.credential.domain.MODEL_GEMINI_3_5_FLASH_LITE
import com.example.gemgemgen.core.credential.domain.MODEL_GROK_4_5
import com.example.gemgemgen.core.credential.domain.GeminiApiKeySummary

const val MAX_ANALYSIS_RESULT_HISTORY = 5

/** 인메모리 결과 히스토리 항목. 새 생성 결과가 아쉬울 때 이전 배치로 바로 되돌리기 위해 보관한다. */
data class AnalysisResultSnapshot(
    val candidates: List<String>,
    val presentation: AnalysisResultPresentation,
    val category: AnalysisCategory,
    val targetSegment: AnalysisTargetSegment?,
    val variationGoal: String,
    val resultFileName: String,
    val selectedCandidateIndex: Int? = null
)

data class AnalysisUiState(
    val sourcePrompt: String = "",
    val selectedCategory: AnalysisCategory = DEFAULT_ANALYSIS_CATEGORY,
    val targetSegment: AnalysisTargetSegment? = null,
    /** 1단계 분석 모델이 도출한 한 줄 변주 목표. */
    val variationGoal: String = "",
    val status: AnalysisStatus = AnalysisStatus.IDLE,
    val error: String = "",
    val message: String = "",
    val warning: String = "",
    val txtCount: Int = AnalysisTxtCountPolicy.DEFAULT_COUNT,
    val selectedDirectionId: String? = null,
    val customHint: String = "",
    /** 사용자가 직접 만든 추천 방향 칩. 앱을 껐다 켜도 유지된다. */
    val userDirections: List<AnalysisDirection> = emptyList(),
    val showAddDirectionDialog: Boolean = false,
    /** 추천 방향 칩 추가 다이얼로그 내부 에러 메시지. */
    val addDirectionError: String = "",
    /** 삭제 확인 대기 중인 사용자 추천 방향 칩. */
    val pendingDeleteDirection: AnalysisDirection? = null,
    /** 분석 모델이 되물은 질문. null이 아니면 답변 다이얼로그를 띄운다. */
    val clarificationQuestion: String? = null,
    val generatedCandidates: List<String> = emptyList(),
    /** 마지막 생성 결과의 표시 방식. 후보가 비면 [AnalysisResultPresentation.NONE]. */
    val resultPresentation: AnalysisResultPresentation = AnalysisResultPresentation.NONE,
    /** 최근 생성 결과 인메모리 히스토리 (최대 [MAX_ANALYSIS_RESULT_HISTORY]건). */
    val resultHistory: List<AnalysisResultSnapshot> = emptyList(),
    /** 현재 화면에 표시 중인 [resultHistory] 인덱스. 비어 있으면 -1. */
    val activeHistoryIndex: Int = -1,
    /** 생성 성공 시마다 증가하여 결과 카드로 자동 스크롤을 트리거한다. */
    val generationSuccessEventId: Int = 0,
    /** 「생성」카드 모드에서 자동화 프롬프트에 적용한 후보 인덱스. 없으면 null. */
    val selectedCandidateIndex: Int? = null,
    /** 자동화 프롬프트에 적용한 후보가 있어 원본 복원이 가능한지 여부. */
    val hasAppliedCandidateToAutomation: Boolean = false,
    val resultFileName: String = DEFAULT_ANALYSIS_RESULT_FILE_NAME,
    val pendingOverwriteFileName: String? = null,
    val showResetConfirmation: Boolean = false,
    val showKeyDialog: Boolean = false,
    val apiKeys: List<GeminiApiKeySummary> = emptyList(),
    val keyLabelInput: String = "",
    val keyValueInput: String = "",
    val editingApiKey: GeminiApiKeySummary? = null,
    val editingKeyLabelInput: String = "",
    /** 삭제 확인 대기 중인 API 키. */
    val pendingDeleteApiKey: GeminiApiKeySummary? = null,
    val maskingProvider: AnalysisProvider = AnalysisProvider.GEMINI,
    val maskingModel: String = MODEL_GEMINI_3_5_FLASH_LITE,
    val generationProvider: AnalysisProvider = AnalysisProvider.GROK,
    val generationModel: String = MODEL_GROK_4_5,
    val isGrokLoggedIn: Boolean = false,
    val grokAccountPreview: String = "",
    val showGrokLoginDialog: Boolean = false,
    val showGrokLogoutConfirmation: Boolean = false,
    val grokLoginUserCode: String = "",
    val grokLoginVerificationUri: String = "",
    val isGrokLoginPolling: Boolean = false,
    /** Grok 남은 크레딧 %. 로그인 전이거나 조회 실패 시 null. */
    val grokRemainingPercent: Int? = null,
    /** 자동 마스킹 모델을 통한 분석이 필요한지 여부 (캐시 미스 등) */
    val needsMaskingAnalysis: Boolean = true
) {
    /** 화면에 보이는 칩 전체(기본 6개 고정 순 + 사용자 가나다순). 인스턴스당 1회만 병합합니다. */
    val allDirections: List<AnalysisDirection> by lazy(LazyThreadSafetyMode.NONE) {
        AnalysisDirectionCatalog.merged(userDirections)
    }

    val hasMaskingCredential: Boolean
        get() = hasCredentialFor(maskingProvider)

    val hasGenerationCredential: Boolean
        get() = hasCredentialFor(generationProvider)

    val usesGemini: Boolean
        get() = maskingProvider == AnalysisProvider.GEMINI ||
            generationProvider == AnalysisProvider.GEMINI

    val usesGrok: Boolean
        get() = maskingProvider == AnalysisProvider.GROK ||
            generationProvider == AnalysisProvider.GROK

    val isBusy: Boolean
        get() = status == AnalysisStatus.GENERATING

    val startBlockedReason: AnalysisStartBlockReason?
        get() = AnalysisSessionPolicy.evaluateStartBlockReason(
            source = sourcePrompt,
            category = selectedCategory,
            needsMaskingAnalysis = needsMaskingAnalysis,
            maskingProvider = maskingProvider,
            hasMaskingCredential = hasMaskingCredential,
            generationProvider = generationProvider,
            hasGenerationCredential = hasGenerationCredential,
            isBusy = isBusy
        )

    val preconditionHintMessage: String?
        get() = startBlockedReason?.let { AnalysisUiText.startBlockedMessage(it) }

    val canGenerate: Boolean
        get() = !isBusy && startBlockedReason == null

    val canGenerateTxt: Boolean
        get() = AnalysisSessionPolicy.canGenerateTxt(
            category = selectedCategory,
            canGenerate = canGenerate
        )

    val canNavigatePreviousHistory: Boolean
        get() = resultHistory.size > 1 && activeHistoryIndex > 0

    val canNavigateNextHistory: Boolean
        get() = resultHistory.size > 1 && activeHistoryIndex in 0 until resultHistory.lastIndex

    val canCopyOrSave: Boolean
        get() = AnalysisSessionPolicy.canCopyOrSave(
            resultPresentation = resultPresentation,
            candidateCount = generatedCandidates.size,
            status = status
        )

    val canCopyDynamicPrompt: Boolean
        get() = AnalysisSessionPolicy.canCopyDynamicPrompt(
            candidateCount = generatedCandidates.size,
            status = status
        )

    val geminiKeyPreview: String
        get() = apiKeys.firstOrNull { it.isActive }?.preview.orEmpty()

    val canResetSession: Boolean
        get() = AnalysisSessionPolicy.canResetSession(this)

    fun providerFor(role: AnalysisModelRole): AnalysisProvider {
        return when (role) {
            AnalysisModelRole.MASKING -> maskingProvider
            AnalysisModelRole.GENERATION -> generationProvider
        }
    }

    fun modelFor(role: AnalysisModelRole): String {
        return when (role) {
            AnalysisModelRole.MASKING -> maskingModel
            AnalysisModelRole.GENERATION -> generationModel
        }
    }

    private fun hasCredentialFor(provider: AnalysisProvider): Boolean {
        return when (provider) {
            AnalysisProvider.GEMINI -> apiKeys.any { it.isActive }
            AnalysisProvider.GROK -> isGrokLoggedIn
        }
    }
}

object AnalysisUiText {
    fun startBlockedMessage(reason: AnalysisStartBlockReason): String {
        return when (reason) {
            AnalysisStartBlockReason.BlankSource -> "원문을 입력하거나 가져오세요."
            is AnalysisStartBlockReason.MissingMaskingCredential -> when (reason.provider) {
                AnalysisProvider.GEMINI -> "자동 마스킹용 Gemini API 키를 등록하거나 활성화하세요."
                AnalysisProvider.GROK -> "자동 마스킹용 Grok에 로그인하세요."
                else -> "자동 마스킹용 인증 정보를 확인하세요."
            }
            is AnalysisStartBlockReason.MissingGenerationCredential -> when (reason.provider) {
                AnalysisProvider.GEMINI -> "생성용 Gemini API 키를 등록하거나 활성화하세요."
                AnalysisProvider.GROK -> "생성용 Grok에 로그인하세요."
                else -> "생성용 인증 정보를 확인하세요."
            }
        }
    }
}

fun AnalysisSessionPolicy.canResetSession(
    state: AnalysisUiState,
    sourcePrompt: String = state.sourcePrompt
): Boolean {
    val hasErrorOrMessage = state.error.isNotEmpty() || state.message.isNotEmpty() || state.warning.isNotEmpty()
    return canResetSession(
        sourcePrompt = sourcePrompt,
        selectedCategory = state.selectedCategory,
        hasTargetSegment = state.targetSegment != null,
        hasGeneratedCandidates = state.generatedCandidates.isNotEmpty(),
        hasSelectedDirections = state.selectedDirectionId != null,
        customHint = state.customHint,
        txtCount = state.txtCount,
        resultFileName = state.resultFileName,
        hasSelectedCandidate = state.selectedCandidateIndex != null,
        hasAppliedCandidateToAutomation = state.hasAppliedCandidateToAutomation,
        hasPendingOverwriteFile = state.pendingOverwriteFileName != null,
        hasErrorOrMessage = hasErrorOrMessage,
        isBusy = state.isBusy
    )
}


