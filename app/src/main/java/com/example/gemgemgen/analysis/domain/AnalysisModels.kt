// 역할: AI 분석 요청 상태, 결과 데이터, 세그먼트 모델, 6가지 기본 변주 방향 칩 및 생성 개수/쿼터 정책을 정의합니다.
package com.example.gemgemgen.analysis.domain

enum class AnalysisStatus {
    IDLE,
    GENERATING,
    SUCCESS,
    ERROR
}

/** 생성 결과 표시 방식. 마지막 생성 모드에 따라 UI를 분기한다. */
enum class AnalysisResultPresentation {
    /** 결과 없음 */
    NONE,
    /** 「생성」모드: 카드 목록 */
    CARDS,
    /** 「TXT 생성」모드: 줄 단위 목록 + 파일 저장 */
    TXT
}

data class AnalysisTargetSegment(
    val text: String,
    val startIndex: Int,
    val endIndex: Int,
    val category: AnalysisCategory,
    /** 연쇄 보완을 포함한 치환 범위 안에서 실제 편집이 허용된 구간들. */
    val editableRanges: List<AnalysisSourceRange> = emptyList()
) {
    val isValid: Boolean
        get() = text.isNotBlank() && startIndex >= 0 && endIndex > startIndex
}

data class AnalysisDetectedSegment(
    val exactText: String,
    val startIndex: Int,
    val endIndex: Int
) {
    val isValid: Boolean
        get() = exactText.isNotBlank() && startIndex >= 0 && endIndex > startIndex
}

data class AnalysisVisualContext(
    val viewpoint: String = "알 수 없음",
    val distance: String = "알 수 없음",
    val visibleScope: String = "알 수 없음",
    val cameraAngle: String = "알 수 없음"
)

data class AnalysisCategoryConstraints(
    val allowed: List<String> = emptyList(),
    val avoid: List<String> = emptyList()
)

data class AnalysisReport(
    val targetSegment: AnalysisDetectedSegment? = null,
    val visualContext: AnalysisVisualContext = AnalysisVisualContext(),
    val categoryConstraints: AnalysisCategoryConstraints = AnalysisCategoryConstraints(),
    /**
     * 1단계 분석 모델이 정한 변주 Goal.
     * 원문 시각/공간 분석 + 선택 방향 칩 + 사용자 추가 요구사항을 반영한다.
     * 비어 있으면 생성 단계에서 카테고리 폴백 Goal을 쓴다.
     */
    val variationGoal: String = "",
    val warnings: List<String> = emptyList(),
    val targetVisualContext: AnalysisVisualContext = AnalysisVisualContext(),
    val cascadingTrace: AnalysisCascadingTrace = AnalysisCascadingTrace(),
    val clarificationQuestion: String = "",
    /** System Instruction 등 명시적으로 변경을 요청하지 않은 보호 구간. */
    val preservedSegments: List<AnalysisSourceRange> = emptyList()
)

data class AnalysisCascadingTrace(
    val newlyVisible: List<String> = emptyList(),
    val disappearing: List<String> = emptyList(),
    val undefinedAreas: List<String> = emptyList(),
    val requiredAdjustments: List<String> = emptyList(),
    val conflictingSegments: List<AnalysisSourceRange> = emptyList()
)

data class AnalysisDirection(
    val id: String,
    val title: String,
    val hint: String
)

/** 모든 카테고리 공통으로 제공하는 6가지 기본 추천 방향 칩 (고정 노출 순서). */
object AnalysisDefaultDirections {
    val values: List<AnalysisDirection> = listOf(
        AnalysisDirection(
            id = AnalysisDefaultDirectionId.SAME_LINEAGE_OTHER_KIND,
            title = "같은계열 다른 종류",
            hint = "같은 스타일 계열과 분위기를 유지한 채 각 핵심 요소를 같은 계열 내 다른 종류로 교체"
        ),
        AnalysisDirection(
            id = AnalysisDefaultDirectionId.OTHER_LINEAGE,
            title = "다른계열",
            hint = "원문과 뚜렷하게 다른 여러 현실적 스타일 계열로 후보마다 분산 전환"
        ),
        AnalysisDirection(
            id = AnalysisDefaultDirectionId.COLOR_MATERIAL_ONLY,
            title = "색상·소재만 변경",
            hint = "원본 종류·구조는 유지하고 색상·톤·패턴·소재·질감만 변경"
        ),
        AnalysisDirection(
            id = AnalysisDefaultDirectionId.DETAIL_ADD,
            title = "디테일 추가",
            hint = "원본 요소를 베이스로 유지하고 프린트·핏·절개·표면 등 시각적 디테일을 구체화"
        ),
        AnalysisDirection(
            id = AnalysisDefaultDirectionId.ACCENT_PROP_ADD,
            title = "포인트·소품 추가",
            hint = "원본 베이스를 유지한 채 어울리는 포인트 아이템·악세서리·소품 1~2개 추가"
        ),
        AnalysisDirection(
            id = AnalysisDefaultDirectionId.LENGTH_ONLY,
            title = "분량 추가",
            hint = "새 요소나 장식을 추가하지 않고 원본 요소와 의미를 그대로 더 길고 풍성한 표현으로 확장"
        )
    )

    private val byId: Map<String, AnalysisDirection> = values.associateBy { it.id }

    fun findById(id: String?): AnalysisDirection? = id?.let(byId::get)
}

object AnalysisGenerationCountPolicy {
    const val FIXED_COUNT = 6
}

object AnalysisTxtCountPolicy {
    const val MIN_COUNT = 10
    const val MAX_COUNT = 150
    const val DEFAULT_COUNT = 50

    fun coerce(value: Int): Int = value.coerceIn(MIN_COUNT, MAX_COUNT)
}

object GrokQuotaPolicy {
    fun remainingPercent(used: Long, limit: Long): Int {
        if (limit <= 0L) return 0
        val remaining = (limit - used).coerceAtLeast(0L)
        val percent = ((remaining * 100.0) / limit.toDouble()).toInt()
        return percent.coerceIn(0, 100)
    }
}
