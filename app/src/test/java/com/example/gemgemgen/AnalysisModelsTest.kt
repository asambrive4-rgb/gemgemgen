// 역할: 분석 모델의 기본 상수 설정, 6가지 기본 변주 방향 칩 순서·카테고리별 구조화 프롬프트 정책 및 완화된 카테고리 규칙을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.analysis.domain.AnalysisCategory
import com.example.gemgemgen.analysis.domain.AnalysisCategoryRules
import com.example.gemgemgen.analysis.domain.AnalysisDefaultDirectionId
import com.example.gemgemgen.analysis.domain.AnalysisDefaultDirections
import com.example.gemgemgen.analysis.domain.AnalysisDirection
import com.example.gemgemgen.analysis.domain.AnalysisDirectionCatalog
import com.example.gemgemgen.analysis.domain.AnalysisDirectionPromptPolicy
import com.example.gemgemgen.core.credential.domain.DEFAULT_ANALYSIS_MODEL
import com.example.gemgemgen.core.credential.domain.MODEL_GEMINI_3_1_FLASH_LITE
import com.example.gemgemgen.core.credential.domain.MODEL_GEMINI_3_8_FLASH
import com.example.gemgemgen.core.credential.domain.MODEL_GEMINI_4_HYDROGEN
import com.example.gemgemgen.core.credential.domain.MODEL_GEMINI_HELIUM
import com.example.gemgemgen.core.credential.domain.SUPPORTED_GEMINI_MODELS
import com.example.gemgemgen.core.credential.domain.normalizeLegacyModelId
import com.example.gemgemgen.core.credential.domain.supportsSamplingTemperature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisModelsTest {
    @Test
    fun `Gemini 기본 모델은 Helium이고 지원 목록에 4 Hydrogen과 3점1 Lite가 포함되며 3점7 Flash는 없다`() {
        assertEquals(MODEL_GEMINI_HELIUM, DEFAULT_ANALYSIS_MODEL)
        val modelIds = SUPPORTED_GEMINI_MODELS.map { it.modelId }
        assertTrue(MODEL_GEMINI_HELIUM in modelIds)
        assertTrue(MODEL_GEMINI_4_HYDROGEN in modelIds)
        assertTrue(MODEL_GEMINI_3_1_FLASH_LITE in modelIds)
        assertFalse("gemini-3.7-flash" in modelIds)
    }

    @Test
    fun `지원 중단된 3점7 Flash는 기본 모델로 자동 마이그레이션되고 Helium과 Gemini 4는 temperature를 생략한다`() {
        assertEquals(MODEL_GEMINI_HELIUM, normalizeLegacyModelId("gemini-3.7-flash"))
        assertEquals(MODEL_GEMINI_3_8_FLASH, normalizeLegacyModelId(MODEL_GEMINI_3_8_FLASH))
        assertFalse(supportsSamplingTemperature(MODEL_GEMINI_HELIUM))
        assertFalse(supportsSamplingTemperature(MODEL_GEMINI_4_HYDROGEN))
        assertTrue(supportsSamplingTemperature(MODEL_GEMINI_3_8_FLASH))
    }

    @Test
    fun `6가지 기본 변주 방향 칩이 지정된 고정 순서로 정의되어 있다`() {
        val titles = AnalysisDefaultDirections.values.map { it.title }
        assertEquals(
            listOf(
                "같은계열 다른 종류",
                "다른계열",
                "색상·소재만 변경",
                "디테일 추가",
                "포인트·소품 추가",
                "분량 추가"
            ),
            titles
        )
    }

    @Test
    fun `카탈로그 병합 시 기본 6개 칩이 고정 순서로 앞쪽에 오고 사용자 칩은 뒤에 가나다순으로 붙는다`() {
        val userDirections = listOf(
            AnalysisDirection(id = "user-2", title = "하늘 느낌", hint = "하늘색 강조"),
            AnalysisDirection(id = "user-1", title = "가을 무드", hint = "가을 톤")
        )
        val mergedTitles = AnalysisDirectionCatalog.merged(userDirections).map { it.title }
        assertEquals(
            listOf(
                "같은계열 다른 종류",
                "다른계열",
                "색상·소재만 변경",
                "디테일 추가",
                "포인트·소품 추가",
                "분량 추가",
                "가을 무드",
                "하늘 느낌"
            ),
            mergedTitles
        )
    }

    @Test
    fun `모든 기본 칩과 모든 카테고리 조합에 구조화된 KEEP CHANGE FORBIDDEN LENGTH 규칙이 제공된다`() {
        for (direction in AnalysisDefaultDirections.values) {
            for (category in AnalysisCategory.entries) {
                val spec = AnalysisDirectionPromptPolicy.resolveSpec(direction.id, category)
                assertNotNull("Missing spec for ${direction.id} x $category", spec)
                val block = AnalysisDirectionPromptPolicy.formatDirectionBlock(direction, category, count = 6)
                assertNotNull(block)
                assertTrue(block!!.contains("- KEEP:"))
                assertTrue(block.contains("- CHANGE/ADD:"))
                assertTrue(block.contains("- FORBIDDEN:"))
                assertTrue(block.contains("- LENGTH:"))
                assertTrue(block.contains("- EXAMPLE:"))
            }
        }
    }

    @Test
    fun `비의상 카테고리는 의상 예시 대신 해당 카테고리 맞춤 예시를 사용한다`() {
        val locationBlock = AnalysisDirectionPromptPolicy.formatDirectionBlock(
            direction = AnalysisDefaultDirections.findById(AnalysisDefaultDirectionId.COLOR_MATERIAL_ONLY),
            category = AnalysisCategory.LOCATION
        )!!
        assertTrue(locationBlock.contains("카페"))
        assertFalse(locationBlock.contains("흰 크롭티"))

        val otherLineageMulti = AnalysisDirectionPromptPolicy.formatDirectionBlock(
            direction = AnalysisDefaultDirections.findById(AnalysisDefaultDirectionId.OTHER_LINEAGE),
            category = AnalysisCategory.WOMEN_CLOTHING,
            count = 6,
            hasCustomHint = false
        )!!
        assertTrue(otherLineageMulti.contains("- DISTRIBUTION:"))

        val otherLineageNarrowed = AnalysisDirectionPromptPolicy.formatDirectionBlock(
            direction = AnalysisDefaultDirections.findById(AnalysisDefaultDirectionId.OTHER_LINEAGE),
            category = AnalysisCategory.WOMEN_CLOTHING,
            count = 6,
            hasCustomHint = true
        )!!
        assertFalse(otherLineageNarrowed.contains("- DISTRIBUTION:"))
    }

    @Test
    fun `카테고리 규칙에서 강제 단문 및 디테일 금지 제한이 제거되었다`() {
        val womenClothing = AnalysisCategoryRules.ruleFor(AnalysisCategory.WOMEN_CLOTHING)
        assertFalse(womenClothing.avoid.contains("긴 서술형 문장"))
        assertFalse(womenClothing.avoid.contains("과도한 디테일 열거"))
        assertFalse(womenClothing.output.contains("명사구 위주의 짧은"))
    }
}
