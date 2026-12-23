// 역할: PromptArchive 연동 브릿지 핸들러의 통합 검색 JSON 직렬화, 일괄 치환 및 부분 실패 처리를 검증합니다.
package com.example.gemgemgen.automation.android

import com.example.gemgemgen.automation.domain.PromptInstructionConfig
import com.example.gemgemgen.automation.domain.PromptSnippet
import com.example.gemgemgen.automation.domain.replaceContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveTextBridgeHandlerTest {

    @Test
    fun `find returns combined snippet and instruction matches in json`() = runBlocking {
        val snippets = listOf(
            PromptSnippet(id = "snip-1", shortcut = "품질", category = "기본", content = "Target word, Target"),
            PromptSnippet(id = "snip-2", shortcut = "무관", category = "기타", content = "target lowercase only")
        )
        val instruction = PromptInstructionConfig(
            topInstruction = "Top Target rule",
            bottomInstruction = "Bottom Target note"
        )
        val handler = ArchiveTextBridgeHandler(
            loadSnippets = { snippets },
            replaceSnippets = { _, _ -> 0 },
            loadInstructionConfig = { instruction },
            replaceInstructionConfig = { _, _ -> 0 }
        )

        val outcome = handler.find("Target")
        assertTrue(outcome is ArchiveTextBridgeHandler.FindOutcome.Success)
        outcome as ArchiveTextBridgeHandler.FindOutcome.Success

        assertEquals(1, outcome.snippetMatchCount)
        assertEquals(2, outcome.instructionMatchCount)
        val decoded = Json.decodeFromString<List<BridgeTextMatchDto>>(outcome.matchesJson)
        assertEquals(3, decoded.size)
        assertEquals(ArchiveTextBridgeContract.KIND_SNIPPET, decoded[0].kind)
        assertEquals("snip-1", decoded[0].id)
        assertEquals("품질", decoded[0].title)
        assertEquals("기본", decoded[0].category)
        assertEquals(2, decoded[0].occurrenceCount)
        assertEquals(ArchiveTextBridgeContract.KIND_INSTRUCTION, decoded[1].kind)
        assertEquals("상단 삽입 문구", decoded[1].title)
        assertEquals(ArchiveTextBridgeContract.KIND_INSTRUCTION, decoded[2].kind)
        assertEquals("하단 삽입 문구", decoded[2].title)
    }

    @Test
    fun `replace returns changed counts for both snippets and instructions`() = runBlocking {
        var snippets = listOf(
            PromptSnippet(id = "snip-1", shortcut = "Target", content = "Target body")
        )
        var instruction = PromptInstructionConfig(
            topInstruction = "Top Target",
            bottomInstruction = null
        )
        val handler = ArchiveTextBridgeHandler(
            loadSnippets = { snippets },
            replaceSnippets = { search, replacement ->
                val (updated, count) = snippets.replaceContent(search, replacement, ignoreCase = false)
                snippets = updated
                count
            },
            loadInstructionConfig = { instruction },
            replaceInstructionConfig = { search, replacement ->
                val (updated, count) = instruction.replaceContent(search, replacement, ignoreCase = false)
                instruction = updated
                count
            }
        )

        val outcome = handler.replace("Target", "Updated")
        assertTrue(outcome is ArchiveTextBridgeHandler.ReplaceOutcome.Success)
        outcome as ArchiveTextBridgeHandler.ReplaceOutcome.Success

        assertEquals(1, outcome.snippetChangedCount)
        assertEquals(1, outcome.instructionChangedCount)
        assertEquals("Target", snippets[0].shortcut)
        assertEquals("Updated body", snippets[0].content)
        assertEquals("Top Updated", instruction.topInstruction)
    }

    @Test
    fun `replace reports partial snippet count when instruction update fails`() = runBlocking {
        val handler = ArchiveTextBridgeHandler(
            loadSnippets = { emptyList() },
            replaceSnippets = { _, _ -> 2 },
            loadInstructionConfig = { PromptInstructionConfig(topInstruction = "a", bottomInstruction = null) },
            replaceInstructionConfig = { _, _ -> throw IllegalStateException("인스트럭션 쓰기 오류") }
        )

        val outcome = handler.replace("old", "new")
        assertTrue(outcome is ArchiveTextBridgeHandler.ReplaceOutcome.Failure)
        outcome as ArchiveTextBridgeHandler.ReplaceOutcome.Failure

        assertEquals(2, outcome.partialSnippetChangedCount)
        assertEquals(0, outcome.partialInstructionChangedCount)
        assertEquals("인스트럭션 쓰기 오류", outcome.message)
    }

    @Test
    fun `replace rejects identical search and replacement text`() = runBlocking {
        val handler = ArchiveTextBridgeHandler(
            loadSnippets = { emptyList() },
            replaceSnippets = { _, _ -> 0 },
            loadInstructionConfig = { PromptInstructionConfig(topInstruction = "a", bottomInstruction = null) },
            replaceInstructionConfig = { _, _ -> 0 }
        )

        val outcome = handler.replace("same", "same")
        assertTrue(outcome is ArchiveTextBridgeHandler.ReplaceOutcome.Failure)
    }
}
