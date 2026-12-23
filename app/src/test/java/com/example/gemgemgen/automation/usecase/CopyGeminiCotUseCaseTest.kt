// 역할: CopyGeminiCotUseCase가 추출 성공 시에만 클립보드에 텍스트를 기록하는지 검증하는 단위 테스트입니다.
package com.example.gemgemgen.automation.usecase

import com.example.gemgemgen.core.ClipboardGateway
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CopyGeminiCotUseCaseTest {

    private class FakeClipboardGateway : ClipboardGateway {
        var lastWritten: String? = null
        override fun readText(): String = lastWritten.orEmpty()
        override fun writeText(text: String) {
            lastWritten = text
        }
    }

    @Test
    fun execute_whenExtractionSucceeds_writesFormattedTextToClipboard() = runBlocking {
        val clipboard = FakeClipboardGateway()
        val expected = "**Title**\nBody"
        val useCase = CopyGeminiCotUseCase(
            extractGateway = object : GeminiCotExtractGateway {
                override suspend fun extractCurrentTurnCot(): GeminiCotCopyResult =
                    GeminiCotCopyResult.Success(formattedText = expected, stepCount = 1)
            },
            clipboardGateway = clipboard
        )

        val result = useCase.execute()

        assertEquals(GeminiCotCopyResult.Success(expected, 1), result)
        assertEquals(expected, clipboard.lastWritten)
    }

    @Test
    fun execute_whenExtractionFailsOrMissing_doesNotTouchClipboard() = runBlocking {
        val nonSuccessResults = listOf(
            GeminiCotCopyResult.AccessibilityUnavailable,
            GeminiCotCopyResult.GeminiWindowNotFound,
            GeminiCotCopyResult.CotNotFound,
            GeminiCotCopyResult.InProgress,
            GeminiCotCopyResult.Failure("boom")
        )

        for (failure in nonSuccessResults) {
            val clipboard = FakeClipboardGateway()
            val useCase = CopyGeminiCotUseCase(
                extractGateway = object : GeminiCotExtractGateway {
                    override suspend fun extractCurrentTurnCot(): GeminiCotCopyResult = failure
                },
                clipboardGateway = clipboard
            )

            val result = useCase.execute()

            assertEquals(failure, result)
            assertNull(clipboard.lastWritten)
        }
    }
}
