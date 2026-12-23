// 역할: 프롬프트 상단·하단 인스트럭션 검색 및 일괄 치환 순수 도메인 함수의 동작을 검증합니다.
package com.example.gemgemgen.automation.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptInstructionTextUseCaseTest {

    @Test
    fun `findMatches searches top and bottom instructions with case sensitivity`() {
        val config = PromptInstructionConfig(
            topInstruction = "Keep Style clean and keep style crisp",
            bottomInstruction = "Always Style end"
        )

        val matches = config.findMatches("Style", ignoreCase = false)

        assertEquals(2, matches.size)
        assertEquals(PromptInstructionTarget.TOP, matches[0].target)
        assertEquals(1, matches[0].occurrenceCount)
        assertEquals(PromptInstructionTarget.BOTTOM, matches[1].target)
        assertEquals(1, matches[1].occurrenceCount)
    }

    @Test
    fun `findMatches returns empty when bottom is null and top does not match`() {
        val config = PromptInstructionConfig(
            topInstruction = "default top",
            bottomInstruction = null
        )

        assertTrue(config.findMatches("missing", ignoreCase = false).isEmpty())
    }

    @Test
    fun `replaceContent replaces both top and bottom instructions case sensitively`() {
        val config = PromptInstructionConfig(
            topInstruction = "Tone Warm, tone warm",
            bottomInstruction = "Keep Tone Warm"
        )

        val (updated, changedCount) = config.replaceContent(
            searchText = "Warm",
            replacementText = "Cool",
            ignoreCase = false
        )

        assertEquals(2, changedCount)
        assertEquals("Tone Cool, tone warm", updated.topInstruction)
        assertEquals("Keep Tone Cool", updated.bottomInstruction)
    }

    @Test
    fun `replaceContent normalizes blank bottom instruction to null when deleted`() {
        val config = PromptInstructionConfig(
            topInstruction = "unchanged",
            bottomInstruction = "remove_me"
        )

        val (updated, changedCount) = config.replaceContent(
            searchText = "remove_me",
            replacementText = "",
            ignoreCase = false
        )

        assertEquals(1, changedCount)
        assertEquals("unchanged", updated.topInstruction)
        assertNull(updated.bottomInstruction)
    }

    @Test
    fun `replaceContent returns zero when search and replacement are identical`() {
        val config = PromptInstructionConfig(
            topInstruction = "same text",
            bottomInstruction = "same text"
        )

        val (updated, changedCount) = config.replaceContent(
            searchText = "same text",
            replacementText = "same text",
            ignoreCase = false
        )

        assertEquals(0, changedCount)
        assertEquals(config, updated)
    }
}
