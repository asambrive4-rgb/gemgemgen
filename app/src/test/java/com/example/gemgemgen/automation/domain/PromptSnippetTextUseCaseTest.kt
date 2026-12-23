// 역할: 프롬프트 상용구 본문 검색 및 일괄 치환 순수 확장 함수(대소문자 무시/구분 포함)의 동작을 검증합니다.
package com.example.gemgemgen.automation.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptSnippetTextUseCaseTest {

    @Test
    fun `findMatches finds snippets case-insensitively and counts occurrences`() {
        val snippets = listOf(
            PromptSnippet(id = "1", shortcut = "퀄리티", content = "Masterpiece, ultra high quality, MASTERPIECE lighting"),
            PromptSnippet(id = "2", shortcut = "스타일", content = "anime style, vibrant colors"),
            PromptSnippet(id = "3", shortcut = "디테일", content = "super masterpiece finish")
        )

        val results = snippets.findMatches("masterpiece")

        assertEquals(2, results.size)
        assertEquals("1", results[0].snippet.id)
        assertEquals(2, results[0].occurrenceCount)
        assertEquals("3", results[1].snippet.id)
        assertEquals(1, results[1].occurrenceCount)
    }

    @Test
    fun `findMatches returns empty list when search text is blank or not found`() {
        val snippets = listOf(
            PromptSnippet(id = "1", shortcut = "퀄리티", content = "high quality")
        )

        assertTrue(snippets.findMatches("").isEmpty())
        assertTrue(snippets.findMatches("   ").isEmpty())
        assertTrue(snippets.findMatches("unknown_word").isEmpty())
    }

    @Test
    fun `replaceContent replaces text case-insensitively across all matching snippets`() {
        val snippets = listOf(
            PromptSnippet(id = "1", shortcut = "퀄리티", content = "Masterpiece, ultra high quality, MASTERPIECE lighting"),
            PromptSnippet(id = "2", shortcut = "스타일", content = "anime style, vibrant colors"),
            PromptSnippet(id = "3", shortcut = "디테일", content = "super masterpiece finish")
        )

        val (updated, changedCount) = snippets.replaceContent(
            searchText = "masterpiece",
            replacementText = "best quality"
        )

        assertEquals(2, changedCount)
        assertEquals("best quality, ultra high quality, best quality lighting", updated[0].content)
        assertEquals("anime style, vibrant colors", updated[1].content)
        assertEquals("super best quality finish", updated[2].content)
    }

    @Test
    fun `replaceContent deletes matching text when replacement text is empty`() {
        val snippets = listOf(
            PromptSnippet(id = "1", shortcut = "태그", content = "masterpiece, 8k, best quality")
        )

        val (updated, changedCount) = snippets.replaceContent(
            searchText = ", 8k",
            replacementText = ""
        )

        assertEquals(1, changedCount)
        assertEquals("masterpiece, best quality", updated[0].content)
    }

    @Test
    fun `replaceContent returns original snippets and zero count when search text is same as replacement`() {
        val snippets = listOf(
            PromptSnippet(id = "1", shortcut = "태그", content = "masterpiece")
        )

        val (updated, changedCount) = snippets.replaceContent(
            searchText = "masterpiece",
            replacementText = "masterpiece"
        )

        assertEquals(0, changedCount)
        assertEquals("masterpiece", updated[0].content)
    }

    @Test
    fun `findMatches preserves whitespace in search text and matches exact spacing`() {
        val snippets = listOf(
            PromptSnippet(id = "1", shortcut = "태그1", content = "masterpiece, ultra quality"),
            PromptSnippet(id = "2", shortcut = "태그2", content = "masterpiece: ultra quality"),
            PromptSnippet(id = "3", shortcut = "태그3", content = "masterpiece,ultra quality")
        )

        // "masterpiece, " (trailing space 포함)는 쉼표 뒤 공백이 있는 1번만 일치해야 함
        val results = snippets.findMatches("masterpiece, ")

        assertEquals(1, results.size)
        assertEquals("1", results[0].snippet.id)
        assertEquals(1, results[0].occurrenceCount)
    }

    @Test
    fun `replaceContent allows whitespace modification such as adding trailing space`() {
        val snippets = listOf(
            PromptSnippet(id = "1", shortcut = "태그", content = "masterpiece,ultra quality")
        )

        // 의도적인 공백 추가 ("masterpiece," -> "masterpiece, ")
        val (updated, changedCount) = snippets.replaceContent(
            searchText = "masterpiece,",
            replacementText = "masterpiece, "
        )

        assertEquals(1, changedCount)
        assertEquals("masterpiece, ultra quality", updated[0].content)
    }

    @Test
    fun `replaceContent replaces exact whitespace padding without forced trimming`() {
        val snippets = listOf(
            PromptSnippet(id = "1", shortcut = "태그", content = "high  quality and best  quality")
        )

        // 다중 공백을 단일 공백으로 치환 ("  " -> " ")
        val (updated, changedCount) = snippets.replaceContent(
            searchText = "  ",
            replacementText = " "
        )

        assertEquals(1, changedCount)
        assertEquals("high quality and best quality", updated[0].content)
    }

    @Test
    fun `replaceContent matches and replaces text with leading and trailing spaces`() {
        val snippets = listOf(
            PromptSnippet(id = "1", shortcut = "태그", content = "start masterpiece finish")
        )

        // 앞뒤 공백 패딩이 포함된 검색어 (" masterpiece ")
        val (updated, changedCount) = snippets.replaceContent(
            searchText = " masterpiece ",
            replacementText = " - "
        )

        assertEquals(1, changedCount)
        assertEquals("start - finish", updated[0].content)
    }

    @Test
    fun `findMatches respects ignoreCase false`() {
        val snippets = listOf(
            PromptSnippet(id = "1", shortcut = "s1", content = "Masterpiece, masterpiece, MASTERPIECE"),
            PromptSnippet(id = "2", shortcut = "s2", content = "MASTERPIECE only")
        )

        val results = snippets.findMatches("Masterpiece", ignoreCase = false)

        assertEquals(1, results.size)
        assertEquals("1", results[0].snippet.id)
        assertEquals(1, results[0].occurrenceCount)
    }

    @Test
    fun `replaceContent respects ignoreCase false`() {
        val snippets = listOf(
            PromptSnippet(id = "1", shortcut = "s1", content = "Masterpiece, masterpiece, MASTERPIECE"),
            PromptSnippet(id = "2", shortcut = "s2", content = "masterpiece only")
        )

        val (updated, changedCount) = snippets.replaceContent(
            searchText = "Masterpiece",
            replacementText = "Best",
            ignoreCase = false
        )

        assertEquals(1, changedCount)
        assertEquals("Best, masterpiece, MASTERPIECE", updated[0].content)
        assertEquals("masterpiece only", updated[1].content)
    }
}
