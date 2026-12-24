// 역할: 현재 Gemini 채팅방의 CoT를 추출해 디버깅 지침과 결합한 뒤 같은 채팅방 입력창에 붙여넣는 유스케이스와 게이트웨이 계약을 정의합니다.
package com.example.gemgemgen.automation.usecase

import com.example.gemgemgen.automation.domain.CotDebugPromptConfig

sealed interface GeminiCotDebugPasteResult {
    data class Success(val stepCount: Int) : GeminiCotDebugPasteResult
    data object AccessibilityUnavailable : GeminiCotDebugPasteResult
    data object GeminiWindowNotFound : GeminiCotDebugPasteResult
    data object CotNotFound : GeminiCotDebugPasteResult
    data object InProgress : GeminiCotDebugPasteResult
    data class PasteFailed(val message: String) : GeminiCotDebugPasteResult
    data class Failure(val message: String) : GeminiCotDebugPasteResult
}

interface GeminiCotDebugPasteGateway {
    suspend fun extractCotAndPasteToCurrentChat(
        promptBuilder: (extractedCot: String) -> String
    ): GeminiCotDebugPasteResult
}

class PasteGeminiCotDebugPromptUseCase(
    private val pasteGateway: GeminiCotDebugPasteGateway
) {
    suspend fun execute(config: CotDebugPromptConfig): GeminiCotDebugPasteResult {
        if (config.prompt.isBlank()) {
            return GeminiCotDebugPasteResult.Failure("CoT 디버깅 지침이 비어 있습니다.")
        }
        return pasteGateway.extractCotAndPasteToCurrentChat { extractedCot ->
            config.buildPrompt(extractedCot)
        }
    }
}
