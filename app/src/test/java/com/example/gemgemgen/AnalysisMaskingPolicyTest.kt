// 역할: 단일 선택 방향 칩 추출과 카테고리별 마스킹 캐시 유효성(일반 카테고리 재사용, 분석 수정·구도 재분석) 판정 로직을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.analysis.domain.AnalysisCategory
import com.example.gemgemgen.analysis.domain.AnalysisDirection
import com.example.gemgemgen.analysis.domain.AnalysisDirectionInput
import com.example.gemgemgen.analysis.domain.AnalysisMaskingPolicy
import com.example.gemgemgen.analysis.domain.AnalysisReportCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisMaskingPolicyTest {

    private val dir1 = AnalysisDirection(id = "dir1", title = "방향 1", hint = "hint 1")
    private val dir2 = AnalysisDirection(id = "dir2", title = "방향 2", hint = "hint 2")
    private val dir3 = AnalysisDirection(id = "dir3", title = "방향 3", hint = "hint 3")
    private val dummyDirections = listOf(dir1, dir2, dir3)

    @Test
    fun shouldAnalyzeMasking_returnsTrue_whenCacheIsNull() {
        val result = AnalysisMaskingPolicy.shouldAnalyzeMasking(
            source = "test prompt",
            category = AnalysisCategory.WOMEN_HAIRSTYLE,
            targetSegment = null,
            cache = null,
            selectedDirection = null,
            customHint = ""
        )
        assertTrue(result)
    }

    @Test
    fun shouldAnalyzeMasking_returnsFalse_whenAllFieldsMatch() {
        val cache = AnalysisReportCache(
            sourcePrompt = "test prompt",
            category = AnalysisCategory.FREE_EDIT,
            targetSegment = null,
            selectedDirection = dir1,
            customHint = "custom"
        )
        val result = AnalysisMaskingPolicy.shouldAnalyzeMasking(
            source = "test prompt",
            category = AnalysisCategory.FREE_EDIT,
            targetSegment = null,
            cache = cache,
            selectedDirection = dir1,
            customHint = "custom"
        )
        assertFalse(result)
    }

    @Test
    fun shouldAnalyzeMasking_returnsTrue_whenSourceChanges() {
        val cache = AnalysisReportCache(
            sourcePrompt = "old prompt",
            category = AnalysisCategory.WOMEN_HAIRSTYLE
        )
        val result = AnalysisMaskingPolicy.shouldAnalyzeMasking(
            source = "new prompt",
            category = AnalysisCategory.WOMEN_HAIRSTYLE,
            targetSegment = null,
            cache = cache,
            selectedDirection = null,
            customHint = ""
        )
        assertTrue(result)
    }

    @Test
    fun shouldAnalyzeMasking_reusesCacheOnDirectionChange_forGeneralCategory() {
        val cache = AnalysisReportCache(
            sourcePrompt = "prompt",
            category = AnalysisCategory.WOMEN_CLOTHING,
            selectedDirection = dir1,
            customHint = "old"
        )
        assertFalse(
            AnalysisMaskingPolicy.shouldAnalyzeMasking(
                source = "prompt",
                category = AnalysisCategory.WOMEN_CLOTHING,
                targetSegment = null,
                cache = cache,
                selectedDirection = dir2,
                customHint = "new"
            )
        )
    }

    @Test
    fun shouldAnalyzeMasking_reanalyzesOnDirectionChange_forFreeEditAndComposition() {
        for (category in listOf(AnalysisCategory.FREE_EDIT, AnalysisCategory.COMPOSITION)) {
            val cache = AnalysisReportCache(
                sourcePrompt = "prompt",
                category = category,
                selectedDirection = dir1,
                customHint = "old"
            )
            assertTrue(
                AnalysisMaskingPolicy.shouldAnalyzeMasking(
                    source = "prompt",
                    category = category,
                    targetSegment = null,
                    cache = cache,
                    selectedDirection = dir2,
                    customHint = "old"
                )
            )
            assertTrue(
                AnalysisMaskingPolicy.shouldAnalyzeMasking(
                    source = "prompt",
                    category = category,
                    targetSegment = null,
                    cache = cache,
                    selectedDirection = dir1,
                    customHint = "new"
                )
            )
        }
    }

    @Test
    fun shouldAnalyzeMasking_reanalyzesWhenExplicitSystemInstructionEditIntentChanges() {
        val cache = AnalysisReportCache(
            sourcePrompt = "prompt",
            category = AnalysisCategory.WOMEN_CLOTHING,
            selectedDirection = dir1,
            customHint = ""
        )
        assertTrue(
            AnalysisMaskingPolicy.shouldAnalyzeMasking(
                source = "prompt",
                category = AnalysisCategory.WOMEN_CLOTHING,
                targetSegment = null,
                cache = cache,
                selectedDirection = dir1,
                customHint = "시스템 인스트럭션도 같이 수정해줘"
            )
        )
    }

    @Test
    fun resolveDirection_returnsMatchingDirectionOrNull() {
        assertEquals(
            dir3,
            AnalysisMaskingPolicy.resolveDirection(dummyDirections, "dir3")
        )
        assertNull(AnalysisMaskingPolicy.resolveDirection(dummyDirections, "unknown"))
        assertNull(AnalysisMaskingPolicy.resolveDirection(dummyDirections, null))
    }

    @Test
    fun extractDirectionInput_trimsCustomHintAndResolvesSingleDirection() {
        val input = AnalysisMaskingPolicy.extractDirectionInput(
            directions = dummyDirections,
            selectedDirectionId = "dir2",
            customHint = "   hello custom hint   "
        )
        assertEquals(
            AnalysisDirectionInput(
                selectedDirection = dir2,
                customHint = "hello custom hint"
            ),
            input
        )
    }

    @Test
    fun shouldAnalyzeMaskingFromSelection_reanalyzesForCompositionWhenSelectionChanges() {
        val cache = AnalysisReportCache(
            sourcePrompt = "test prompt",
            category = AnalysisCategory.COMPOSITION,
            targetSegment = null,
            selectedDirection = dir1,
            customHint = "custom"
        )
        assertFalse(
            AnalysisMaskingPolicy.shouldAnalyzeMaskingFromSelection(
                source = "test prompt",
                category = AnalysisCategory.COMPOSITION,
                targetSegment = null,
                cache = cache,
                directions = dummyDirections,
                selectedDirectionId = "dir1",
                customHint = "  custom  "
            )
        )
        assertTrue(
            AnalysisMaskingPolicy.shouldAnalyzeMaskingFromSelection(
                source = "test prompt",
                category = AnalysisCategory.COMPOSITION,
                targetSegment = null,
                cache = cache,
                directions = dummyDirections,
                selectedDirectionId = "dir2",
                customHint = "custom"
            )
        )
    }
}
