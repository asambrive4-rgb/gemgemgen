// 역할: 현재 Gemini 채팅 입력창에 CoT 디버깅 프롬프트가 중복 없이 정상 교체 반영되었는지 검증하는 순수 판별 정책입니다.
package com.example.gemgemgen.automation.domain

import kotlin.math.abs

object CotDebugInputTextMatcher {
    private const val SAMPLE_LENGTH = 60
    private const val MAX_EXCESS_LENGTH_TOLERANCE = 32
    private const val MAX_LENGTH_DIFF_FOR_NORMALIZED_MATCH = 16

    fun isReplacedTextApplied(
        actualText: String?,
        hintText: String?,
        expectedPrompt: String
    ): Boolean {
        if (actualText.isNullOrEmpty() || expectedPrompt.isBlank()) return false
        if (hintText != null && actualText == hintText) return false

        val normalizedActual = actualText.replace("\r\n", "\n")
        val normalizedExpected = expectedPrompt.replace("\r\n", "\n")
        if (normalizedActual == normalizedExpected) return true

        // 기존 텍스트 뒤에 중복 붙여넣기된 경우를 차단합니다.
        if (normalizedActual.length > normalizedExpected.length + MAX_EXCESS_LENGTH_TOLERANCE) {
            return false
        }

        val lengthDiff = abs(normalizedActual.length - normalizedExpected.length)
        if (lengthDiff > MAX_LENGTH_DIFF_FOR_NORMALIZED_MATCH) {
            return false
        }

        val expectedTrimmedEnd = normalizedExpected.trimEnd()
        val actualTrimmedEnd = normalizedActual.trimEnd()
        if (expectedTrimmedEnd.isEmpty() || actualTrimmedEnd.isEmpty()) return false

        val sampleLen = minOf(SAMPLE_LENGTH, expectedTrimmedEnd.length)
        val expectedHead = expectedTrimmedEnd.take(sampleLen)
        val expectedTail = expectedTrimmedEnd.takeLast(sampleLen)

        return actualTrimmedEnd.startsWith(expectedHead) && actualTrimmedEnd.endsWith(expectedTail)
    }
}
