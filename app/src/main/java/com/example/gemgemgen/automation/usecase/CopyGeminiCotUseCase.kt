// 역할: 현재 화면의 Gemini 앱에서 사고 단계(CoT) 텍스트를 추출해 클립보드에 복사하는 유스케이스와 게이트웨이 계약을 정의합니다.
package com.example.gemgemgen.automation.usecase

import com.example.gemgemgen.core.ClipboardGateway

sealed interface GeminiCotCopyResult {
    data class Success(val formattedText: String, val stepCount: Int) : GeminiCotCopyResult
    data object AccessibilityUnavailable : GeminiCotCopyResult
    data object GeminiWindowNotFound : GeminiCotCopyResult
    data object CotNotFound : GeminiCotCopyResult
    data object InProgress : GeminiCotCopyResult
    data class Failure(val message: String) : GeminiCotCopyResult
}

interface GeminiCotExtractGateway {
    suspend fun extractCurrentTurnCot(): GeminiCotCopyResult
}

class CopyGeminiCotUseCase(
    private val extractGateway: GeminiCotExtractGateway,
    private val clipboardGateway: ClipboardGateway
) {
    suspend fun execute(): GeminiCotCopyResult {
        val result = extractGateway.extractCurrentTurnCot()
        if (result is GeminiCotCopyResult.Success) {
            clipboardGateway.writeText(result.formattedText)
        }
        return result
    }
}
