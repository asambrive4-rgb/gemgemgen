// 역할: 단일 선택된 변주 방향 칩 추출과 카테고리별 마스킹 분석 캐시 유효성(일반 카테고리 재사용, 분석 수정·구도 재분석)을 판정합니다.
package com.example.gemgemgen.analysis.domain

data class AnalysisReportCache(
    val sourcePrompt: String,
    val category: AnalysisCategory,
    val targetSegment: AnalysisTargetSegment? = null,
    val report: AnalysisReport = AnalysisReport(),
    /** 마스킹/Goal 추론 시점의 선택된 방향 칩 (없으면 null) */
    val selectedDirection: AnalysisDirection? = null,
    /** 마스킹/Goal 추론 시점의 정규화된 사용자 추가 요청사항 */
    val customHint: String = ""
)

data class AnalysisDirectionInput(
    val selectedDirection: AnalysisDirection? = null,
    val customHint: String = ""
)

object AnalysisMaskingPolicy {
    /**
     * 방향 칩이나 추가 요청사항이 바뀌었을 때 1단계 마스킹 범위·연쇄 보완을 다시 분석해야 하는 카테고리인지 판정한다.
     * - 분석 수정(FREE_EDIT), 구도(COMPOSITION): 요청에 따라 대상 범위·cascadingTrace가 달라지므로 재분석.
     * - 그 외 일반 카테고리: 원문·카테고리가 같으면 마스킹 구간이 동일하므로 1단계 캐시를 재사용한다.
     */
    fun requiresDirectionAwareMasking(category: AnalysisCategory): Boolean {
        return category == AnalysisCategory.FREE_EDIT || category == AnalysisCategory.COMPOSITION
    }

    fun resolveDirection(
        directions: List<AnalysisDirection>,
        selectedDirectionId: String?
    ): AnalysisDirection? {
        if (selectedDirectionId.isNullOrBlank()) return null
        return directions.firstOrNull { it.id == selectedDirectionId }
    }

    fun extractDirectionInput(
        directions: List<AnalysisDirection>,
        selectedDirectionId: String?,
        customHint: String
    ): AnalysisDirectionInput {
        return AnalysisDirectionInput(
            selectedDirection = resolveDirection(directions, selectedDirectionId),
            customHint = customHint.trim()
        )
    }

    fun shouldAnalyzeMasking(
        source: String,
        category: AnalysisCategory = DEFAULT_ANALYSIS_CATEGORY,
        targetSegment: AnalysisTargetSegment?,
        cache: AnalysisReportCache?,
        selectedDirection: AnalysisDirection? = null,
        customHint: String = ""
    ): Boolean {
        if (cache == null) return true
        val normalizedCustomHint = customHint.trim()
        if (cache.sourcePrompt != source ||
            cache.category != category ||
            cache.targetSegment != targetSegment
        ) {
            return true
        }
        val cachedSiEdit = AnalysisSystemInstructionStripper.requestsExplicitSiEdit(
            selectedDirection = cache.selectedDirection,
            customHint = cache.customHint
        )
        val currentSiEdit = AnalysisSystemInstructionStripper.requestsExplicitSiEdit(
            selectedDirection = selectedDirection,
            customHint = normalizedCustomHint
        )
        if (cachedSiEdit != currentSiEdit) {
            return true
        }
        if (!requiresDirectionAwareMasking(category)) {
            return false
        }
        return cache.selectedDirection != selectedDirection ||
            cache.customHint != normalizedCustomHint
    }

    fun shouldAnalyzeMaskingFromSelection(
        source: String,
        category: AnalysisCategory = DEFAULT_ANALYSIS_CATEGORY,
        targetSegment: AnalysisTargetSegment?,
        cache: AnalysisReportCache?,
        directions: List<AnalysisDirection>,
        selectedDirectionId: String?,
        customHint: String
    ): Boolean {
        if (cache == null) return true
        val directionInput = extractDirectionInput(directions, selectedDirectionId, customHint)
        return shouldAnalyzeMasking(
            source = source,
            category = category,
            targetSegment = targetSegment,
            cache = cache,
            selectedDirection = directionInput.selectedDirection,
            customHint = directionInput.customHint
        )
    }
}
