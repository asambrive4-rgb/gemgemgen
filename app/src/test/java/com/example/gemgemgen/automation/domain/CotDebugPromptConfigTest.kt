// 역할: CotDebugPromptConfig의 기본 지침 무결성·플레이스홀더 결합 규칙과 CotDebugInputTextMatcher의 교체 검증 정책을 테스트합니다.
package com.example.gemgemgen.automation.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CotDebugPromptConfigTest {

    @Test
    fun defaultPrompt_containsPlaceholderCoreSectionsAndTrailingSpace() {
        val defaultPrompt = CotDebugPromptConfig.DEFAULT_COT_DEBUG_PROMPT

        assertTrue(defaultPrompt.contains(CotDebugPromptConfig.COT_PLACEHOLDER))
        assertTrue(defaultPrompt.contains("트랙 A:"))
        assertTrue(defaultPrompt.contains("트랙 B:"))
        assertTrue(defaultPrompt.contains("이미지 직접 재생성 절대 금지"))
        assertTrue(defaultPrompt.contains("절대 수정 금지 영역"))
        assertTrue(defaultPrompt.contains("System Instruction"))
        assertTrue(defaultPrompt.contains("유명인"))
        assertTrue(defaultPrompt.contains("몸매"))
        assertTrue(defaultPrompt.contains("CoT 분석 및 직전 결과 진단"))
        assertTrue(defaultPrompt.contains("확인 질문"))
        assertTrue(defaultPrompt.contains("[직전 응답의 사고 과정(CoT)]"))
        assertTrue(defaultPrompt.contains("[다음 이미지에서 원하는 변화]"))
        assertTrue(defaultPrompt.endsWith("[다음 이미지에서 원하는 변화]\n- "))
    }

    @Test
    fun defaultPrompt_doesNotContainAggressiveRewriteTriggers() {
        val defaultPrompt = CotDebugPromptConfig.DEFAULT_COT_DEBUG_PROMPT

        assertFalse(defaultPrompt.contains("특정 인물 실존성·얼굴 복제 강제 어휘"))
        assertFalse(defaultPrompt.contains("원본 위치:** 예) System Instruction"))
    }

    @Test
    fun buildPrompt_replacesPlaceholderAndPreservesTrailingSpace() {
        val config = CotDebugPromptConfig.DEFAULT
        val cot = "**Step 1**\nCheck framing."

        val built = config.buildPrompt(cot)

        assertFalse(built.contains(CotDebugPromptConfig.COT_PLACEHOLDER))
        assertTrue(built.contains("[직전 응답의 사고 과정(CoT)]\n$cot\n\n---"))
        assertTrue(built.endsWith("[다음 이미지에서 원하는 변화]\n- "))
    }

    @Test
    fun buildPrompt_withoutPlaceholder_appendsCotAtEnd() {
        val config = CotDebugPromptConfig(prompt = "지침 본문입니다.\n\n")
        val cot = "**Step 1**\nReasoning body."

        val built = config.buildPrompt(cot)

        assertEquals("지침 본문입니다.\n\n$cot", built)
    }

    @Test
    fun buildPrompt_withBlankCot_returnsEmptyString() {
        assertEquals("", CotDebugPromptConfig.DEFAULT.buildPrompt("   \n\t  "))
    }

    @Test
    fun buildPrompt_withBlankTemplate_returnsTrimmedCot() {
        val config = CotDebugPromptConfig(prompt = "   ")
        assertEquals("Step 1", config.buildPrompt("  Step 1  "))
    }

    @Test
    fun inputTextMatcher_acceptsExactMatchAndRejectsHintOrDuplicatedPaste() {
        val expected = "A".repeat(40) + "\n" + "B".repeat(40) + "\n- "

        assertTrue(
            CotDebugInputTextMatcher.isReplacedTextApplied(
                actualText = expected,
                hintText = "프롬프트 입력",
                expectedPrompt = expected
            )
        )
        assertTrue(
            CotDebugInputTextMatcher.isReplacedTextApplied(
                actualText = expected.replace("\n", "\r\n"),
                hintText = "프롬프트 입력",
                expectedPrompt = expected
            )
        )
        assertFalse(
            CotDebugInputTextMatcher.isReplacedTextApplied(
                actualText = "프롬프트 입력",
                hintText = "프롬프트 입력",
                expectedPrompt = expected
            )
        )
        assertFalse(
            CotDebugInputTextMatcher.isReplacedTextApplied(
                actualText = expected + expected,
                hintText = "프롬프트 입력",
                expectedPrompt = expected
            )
        )
        assertFalse(
            CotDebugInputTextMatcher.isReplacedTextApplied(
                actualText = "Completely different text",
                hintText = "프롬프트 입력",
                expectedPrompt = expected
            )
        )
    }
}
