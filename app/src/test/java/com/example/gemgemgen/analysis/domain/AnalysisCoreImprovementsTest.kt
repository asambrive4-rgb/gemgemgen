// 역할: 분석 생성 P0·P1 개선 사항(중복 문구 치환 안전성, 역할별 온도·프롬프트 최적화, 원자적 엔진 전환)을 검증합니다.
package com.example.gemgemgen.analysis.domain

import com.example.gemgemgen.analysis.usecase.GenerateAnalysisTxtUseCase
import com.example.gemgemgen.core.credential.domain.AnalysisModelRole
import com.example.gemgemgen.core.credential.domain.AnalysisProvider
import com.example.gemgemgen.core.credential.domain.GeminiApiKeyRecord
import com.example.gemgemgen.core.credential.domain.MODEL_GEMINI_3_8_FLASH
import com.example.gemgemgen.core.credential.domain.MODEL_GROK_4_5
import com.example.gemgemgen.core.credential.usecase.AnalysisAiGateway
import com.example.gemgemgen.core.credential.usecase.GeminiApiKeyRepository
import com.example.gemgemgen.core.credential.usecase.GrokTokenProvider
import com.example.gemgemgen.core.credential.usecase.ManageGeminiApiKeysUseCase
import com.example.gemgemgen.core.credential.usecase.ResolveAnalysisCredentialUseCase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisCoreImprovementsTest {

    private class FakeGeminiApiKeyRepository : GeminiApiKeyRepository {
        private val providers = mutableMapOf<String, String>()
        private val models = mutableMapOf<String, String>()

        override fun listKeys(): List<GeminiApiKeyRecord> = listOf(
            GeminiApiKeyRecord(id = "k1", label = "test", preview = "****1234", isActive = true)
        )

        override fun addKey(label: String, rawKey: String): GeminiApiKeyRecord = error("unused")
        override fun deleteKey(id: String) = Unit
        override fun activateKey(id: String) = Unit
        override fun activeKeyValue(): String = "fake-api-key"
        override fun updateKeyLabel(id: String, newLabel: String) = Unit

        override fun getRoleProvider(role: String): String = providers[role] ?: AnalysisProvider.GEMINI.storageValue
        override fun setRoleProvider(role: String, providerId: String) {
            providers[role] = providerId
            models[role] = AnalysisProvider.defaultModel(AnalysisProvider.fromStorage(providerId))
        }

        override fun getRoleModel(role: String): String = models[role] ?: MODEL_GEMINI_3_8_FLASH
        override fun setRoleModel(role: String, modelId: String) {
            models[role] = modelId
        }
    }

    @Test
    fun sourceLocator_usesVerifiedIndicesEvenWhenSubstringRepeats() {
        val source = "흰 티셔츠를 입은 여성, 배경에도 흰 티셔츠가 걸려 있다"
        val firstIndex = source.indexOf("흰 티셔츠")
        val verified = AnalysisSourceRange(
            startIndex = firstIndex,
            endIndex = firstIndex + "흰 티셔츠".length,
            exactText = "흰 티셔츠"
        )

        val resolved = AnalysisSourceLocator.resolve(source, verified)
        assertEquals(firstIndex, resolved.startIndex)
        assertEquals(firstIndex + "흰 티셔츠".length, resolved.endIndex)
    }

    @Test
    fun sourceLocator_resolvesRepeatedSubstringWithinPreferredTargetBounds() {
        val source = "흰 티셔츠를 입은 여성, 배경에도 흰 티셔츠가 걸려 있다"
        val secondIndex = source.lastIndexOf("흰 티셔츠")
        val requested = AnalysisSourceRange(
            startIndex = -1,
            endIndex = -1,
            exactText = "흰 티셔츠"
        )

        val resolved = AnalysisSourceLocator.resolve(
            source = source,
            requested = requested,
            preferredStart = secondIndex - 3,
            preferredEnd = source.length
        )
        assertEquals(secondIndex, resolved.startIndex)
    }

    @Test
    fun generateTxt_nonFreeEditSucceedsWhenTargetTextRepeatsAndSanitizesNewlines() = runBlocking {
        val source = "흰 티셔츠를 입은 여성, 배경에도 흰 티셔츠가 걸려 있다"
        val start = source.indexOf("흰 티셔츠")
        val target = AnalysisTargetSegment(
            text = "흰 티셔츠",
            startIndex = start,
            endIndex = start + "흰 티셔츠".length,
            category = AnalysisCategory.WOMEN_CLOTHING
        )
        val fakeRepo = FakeGeminiApiKeyRepository()
        val credentialResolver = ResolveAnalysisCredentialUseCase(
            apiKeyRepository = fakeRepo,
            grokAuth = GrokTokenProvider { "grok-token" }
        )
        val gateway = AnalysisAiGateway { _, _, _, _ ->
            """[{"text":"검정 크롭티\n슬림핏"},{"text":"아이보리 니트 탑"}]"""
        }
        val useCase = GenerateAnalysisTxtUseCase(
            aiGateway = gateway,
            credentialResolver = credentialResolver
        )

        val result = useCase.generate(
            sourcePrompt = source,
            category = AnalysisCategory.WOMEN_CLOTHING,
            targetSegment = target,
            analysisReport = AnalysisReport(),
            count = 2,
            selectedDirection = null
        )

        assertEquals(listOf("검정 크롭티 슬림핏", "아이보리 니트 탑"), result.candidates)
    }

    @Test
    fun setRoleEngine_atomicallyAppliesProviderAndSpecificModel() = runBlocking {
        val fakeRepo = FakeGeminiApiKeyRepository()
        fakeRepo.setRoleProvider(AnalysisModelRole.GENERATION.storageValue, AnalysisProvider.GROK.storageValue)
        val manager = ManageGeminiApiKeysUseCase(repository = fakeRepo)

        val updated = manager.setRoleEngine(
            role = AnalysisModelRole.GENERATION,
            provider = AnalysisProvider.GEMINI,
            modelId = MODEL_GEMINI_3_8_FLASH
        )

        assertEquals(AnalysisProvider.GEMINI, updated.provider)
        assertEquals(MODEL_GEMINI_3_8_FLASH, updated.modelId)

        val backToGrok = manager.setRoleEngine(
            role = AnalysisModelRole.GENERATION,
            provider = AnalysisProvider.GROK,
            modelId = MODEL_GROK_4_5
        )
        assertEquals(AnalysisProvider.GROK, backToGrok.provider)
        assertEquals(MODEL_GROK_4_5, backToGrok.modelId)
    }

    @Test
    fun promptBuilder_appliesRoleTemperatureAndEliminatesRedundantRules() {
        val detailChip = AnalysisDefaultDirections.findById(AnalysisDefaultDirectionId.DETAIL_ADD)!!
        val analysisPayload = AnalysisPromptBuilder.buildAnalysisPrompt(
            sourcePrompt = "흰 티셔츠, 청바지",
            category = AnalysisCategory.WOMEN_CLOTHING,
            selectedDirection = detailChip
        )
        assertEquals(AnalysisPromptBuilder.ANALYSIS_TEMPERATURE, analysisPayload.temperature)
        assertFalse(analysisPayload.systemInstruction.contains("More overwhelming"))

        val target = AnalysisTargetSegment("흰 티셔츠", 0, 5, AnalysisCategory.WOMEN_CLOTHING)
        val cardPayload = AnalysisPromptBuilder.buildTxtPrompt(
            sourcePrompt = "흰 티셔츠, 청바지",
            category = AnalysisCategory.WOMEN_CLOTHING,
            targetSegment = target,
            analysisReport = AnalysisReport(variationGoal = "디테일 강화"),
            count = 6,
            selectedDirection = detailChip
        )
        assertEquals(AnalysisPromptBuilder.CARD_GENERATION_TEMPERATURE, cardPayload.temperature)
        assertFalse(cardPayload.userPrompt.contains("User directive:"))
        assertTrue(cardPayload.systemInstruction.contains("|, <, >"))
        assertTrue(cardPayload.systemInstruction.contains("Category Reference (SECONDARY"))
        assertFalse(cardPayload.systemInstruction.contains("Variation goal (from analysis):"))

        val bulkTxtPayload = AnalysisPromptBuilder.buildTxtPrompt(
            sourcePrompt = "흰 티셔츠, 청바지",
            category = AnalysisCategory.WOMEN_CLOTHING,
            targetSegment = target,
            analysisReport = AnalysisReport(variationGoal = "디테일 강화"),
            count = 50,
            selectedDirection = detailChip
        )
        assertEquals(AnalysisPromptBuilder.BULK_TXT_GENERATION_TEMPERATURE, bulkTxtPayload.temperature)
        assertTrue(bulkTxtPayload.systemInstruction.contains("Spread all 50 candidates"))

        val freeEditPayload = AnalysisPromptBuilder.buildTxtPrompt(
            sourcePrompt = "흰 티셔츠, 청바지",
            category = AnalysisCategory.FREE_EDIT,
            targetSegment = target.copy(category = AnalysisCategory.FREE_EDIT),
            analysisReport = AnalysisReport(variationGoal = "원본 보존 수정"),
            count = 6,
            selectedDirection = null
        )
        assertTrue(freeEditPayload.systemInstruction.contains("More overwhelming"))
        assertTrue(freeEditPayload.systemInstruction.contains("Default free-variation policy"))
        assertFalse(freeEditPayload.systemInstruction.contains("[0, 5)"))
    }
}
