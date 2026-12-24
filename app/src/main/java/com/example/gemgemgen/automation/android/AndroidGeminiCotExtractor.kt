// 역할: 활성화된 GeminiAccessibilityService를 통해 Gemini 모바일 앱의 사고 단계(CoT) 추출 및 현재 채팅방 디버깅 프롬프트 붙여넣기를 수행하는 안드로이드 게이트웨이입니다.
package com.example.gemgemgen.automation.android

import com.example.gemgemgen.automation.usecase.GeminiCotCopyResult
import com.example.gemgemgen.automation.usecase.GeminiCotDebugPasteGateway
import com.example.gemgemgen.automation.usecase.GeminiCotDebugPasteResult
import com.example.gemgemgen.automation.usecase.GeminiCotExtractGateway

class AndroidGeminiCotExtractor : GeminiCotExtractGateway, GeminiCotDebugPasteGateway {
    override suspend fun extractCurrentTurnCot(): GeminiCotCopyResult {
        val service = GeminiAccessibilityService.activeService
            ?: return GeminiCotCopyResult.AccessibilityUnavailable
        return service.extractGeminiCot()
    }

    override suspend fun extractCotAndPasteToCurrentChat(
        promptBuilder: (extractedCot: String) -> String
    ): GeminiCotDebugPasteResult {
        val service = GeminiAccessibilityService.activeService
            ?: return GeminiCotDebugPasteResult.AccessibilityUnavailable
        return service.extractAndPasteGeminiCotDebugPrompt(promptBuilder)
    }
}
