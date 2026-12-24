// 역할: PasteGeminiCotDebugPromptUseCase가 지침 조립 전달, 빈 지침 차단, 실패 결과 전파를 정확히 수행하는지 검증하는 단위 테스트입니다.
package com.example.gemgemgen.automation.usecase

import com.example.gemgemgen.automation.domain.CotDebugPromptConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasteGeminiCotDebugPromptUseCaseTest {

    @Test
    fun execute_withValidConfig_passesBuiltPromptToGateway() = runBlocking {
        var builtPrompt: String? = null
        val useCase = PasteGeminiCotDebugPromptUseCase(
            pasteGateway = object : GeminiCotDebugPasteGateway {
                override suspend fun extractCotAndPasteToCurrentChat(
                    promptBuilder: (extractedCot: String) -> String
                ): GeminiCotDebugPasteResult {
                    builtPrompt = promptBuilder("**Step 1**\nBody")
                    return GeminiCotDebugPasteResult.Success(stepCount = 1)
                }
            }
        )

        val result = useCase.execute(CotDebugPromptConfig("HEADER\n{{COT}}\nFOOTER- "))

        assertEquals(GeminiCotDebugPasteResult.Success(1), result)
        assertEquals("HEADER\n**Step 1**\nBody\nFOOTER- ", builtPrompt)
    }

    @Test
    fun execute_withBlankConfig_failsWithoutCallingGateway() = runBlocking {
        var gatewayCalled = false
        val useCase = PasteGeminiCotDebugPromptUseCase(
            pasteGateway = object : GeminiCotDebugPasteGateway {
                override suspend fun extractCotAndPasteToCurrentChat(
                    promptBuilder: (extractedCot: String) -> String
                ): GeminiCotDebugPasteResult {
                    gatewayCalled = true
                    return GeminiCotDebugPasteResult.Success(stepCount = 1)
                }
            }
        )

        val result = useCase.execute(CotDebugPromptConfig("   "))

        assertFalse(gatewayCalled)
        assertTrue(result is GeminiCotDebugPasteResult.Failure)
    }

    @Test
    fun execute_whenGatewayReportsError_propagatesResult() = runBlocking {
        val failures = listOf(
            GeminiCotDebugPasteResult.AccessibilityUnavailable,
            GeminiCotDebugPasteResult.GeminiWindowNotFound,
            GeminiCotDebugPasteResult.CotNotFound,
            GeminiCotDebugPasteResult.InProgress,
            GeminiCotDebugPasteResult.PasteFailed("no input"),
            GeminiCotDebugPasteResult.Failure("boom")
        )

        for (failure in failures) {
            val useCase = PasteGeminiCotDebugPromptUseCase(
                pasteGateway = object : GeminiCotDebugPasteGateway {
                    override suspend fun extractCotAndPasteToCurrentChat(
                        promptBuilder: (extractedCot: String) -> String
                    ): GeminiCotDebugPasteResult = failure
                }
            )

            assertEquals(failure, useCase.execute(CotDebugPromptConfig.DEFAULT))
        }
    }
}
