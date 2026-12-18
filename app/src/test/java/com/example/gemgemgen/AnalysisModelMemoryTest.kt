// 역할: 분석 모델 사용량 및 메모리 보관 상태를 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.core.credential.domain.AnalysisModelRole
import com.example.gemgemgen.core.credential.domain.AnalysisProvider
import com.example.gemgemgen.core.credential.domain.DEFAULT_ANALYSIS_MODEL
import com.example.gemgemgen.core.credential.domain.MODEL_GEMINI_3_5_FLASH_LITE
import com.example.gemgemgen.core.credential.domain.MODEL_GEMINI_4_HYDROGEN
import com.example.gemgemgen.core.credential.domain.MODEL_GROK_4_5
import com.example.gemgemgen.core.credential.domain.GeminiApiKeyRecord
import com.example.gemgemgen.core.credential.usecase.GeminiApiKeyRepository
import com.example.gemgemgen.core.credential.usecase.ManageGeminiApiKeysUseCase
import com.example.gemgemgen.core.AppDispatchers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class AnalysisModelMemoryTest {
    @Test
    fun roleSettings_areIndependent() = runBlocking {
        val repository = MemorySettingsRepository()
        val manager = ManageGeminiApiKeysUseCase(
            repository = repository,
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined)
        )

        manager.setRoleProvider(AnalysisModelRole.MASKING, AnalysisProvider.GEMINI)
        manager.setRoleModel(AnalysisModelRole.MASKING, MODEL_GEMINI_3_5_FLASH_LITE)
        manager.setRoleProvider(AnalysisModelRole.GENERATION, AnalysisProvider.GROK)
        manager.setRoleModel(AnalysisModelRole.GENERATION, MODEL_GROK_4_5)

        val masking = manager.getRoleSetting(AnalysisModelRole.MASKING)
        val generation = manager.getRoleSetting(AnalysisModelRole.GENERATION)

        assertEquals(AnalysisProvider.GEMINI, masking.provider)
        assertEquals(MODEL_GEMINI_3_5_FLASH_LITE, masking.modelId)
        assertEquals(AnalysisProvider.GROK, generation.provider)
        assertEquals(MODEL_GROK_4_5, generation.modelId)
    }

    @Test
    fun legacy37FlashSetting_autoMigratesToHydrogen() = runBlocking {
        val repository = MemorySettingsRepository()
        repository.setRoleModel("generation", "gemini-3.7-flash")
        val manager = ManageGeminiApiKeysUseCase(
            repository = repository,
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined)
        )

        val generation = manager.getRoleSetting(AnalysisModelRole.GENERATION)

        assertEquals(MODEL_GEMINI_4_HYDROGEN, generation.modelId)
    }

    private class MemorySettingsRepository : GeminiApiKeyRepository {
        private val providers = mutableMapOf(
            "masking" to "gemini",
            "generation" to "gemini"
        )
        private val models = mutableMapOf(
            "masking" to DEFAULT_ANALYSIS_MODEL,
            "generation" to DEFAULT_ANALYSIS_MODEL
        )

        override fun listKeys(): List<GeminiApiKeyRecord> = emptyList()
        override fun addKey(label: String, rawKey: String) = error("unused")
        override fun deleteKey(id: String) = Unit
        override fun activateKey(id: String) = Unit
        override fun activeKeyValue(): String? = null
        override fun updateKeyLabel(id: String, newLabel: String) = Unit
        override fun getRoleProvider(role: String): String = providers[role] ?: "gemini"
        override fun setRoleProvider(role: String, providerId: String) {
            providers[role] = providerId
        }
        override fun getRoleModel(role: String): String =
            models[role] ?: DEFAULT_ANALYSIS_MODEL
        override fun setRoleModel(role: String, modelId: String) {
            models[role] = modelId
        }
    }
}
