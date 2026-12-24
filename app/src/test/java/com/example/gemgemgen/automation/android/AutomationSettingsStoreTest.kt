// 역할: AutomationSettingsStore의 Preferences DataStore 기반 설정(사이드바 열림 모드, CoT 디버깅 프롬프트, 자동 메모리 정리·실패 후 정리 플래그 및 구 기본 임계값 25→60 마이그레이션) 읽기/쓰기 및 기본값 복원 동작을 검증합니다.
package com.example.gemgemgen.automation.android

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.example.gemgemgen.automation.domain.CotDebugPromptConfig
import com.example.gemgemgen.automation.domain.PromptInstructionConfig
import com.example.gemgemgen.automation.domain.SystemInstructionPrompt
import com.example.gemgemgen.automation.domain.VariationPromptConfig
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutomationSettingsStoreTest {

    @Rule
    @JvmField
    val temporaryFolder = TemporaryFolder()

    private lateinit var testScope: CoroutineScope
    private lateinit var store: AutomationSettingsStore
    private lateinit var testFile: File

    @Before
    fun setUp() {
        testScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        testFile = temporaryFolder.newFile("test_automation_settings.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = testScope,
            produceFile = { testFile }
        )
        store = AutomationSettingsStore(dataStore, scope = testScope)
    }

    @After
    fun tearDown() {
        testScope.cancel()
    }

    @Test
    fun copyPromptOnStart_defaultsToTrue() = runBlocking {
        val enabled = store.copyPromptOnStart.first()
        assertTrue("기본값은 true여야 합니다.", enabled)
    }

    @Test
    fun setCopyPromptOnStart_updatesValue() = runBlocking {
        store.setCopyPromptOnStart(false)
        val enabled = store.copyPromptOnStart.first()
        assertFalse("설정된 false 값이 반환되어야 합니다.", enabled)

        store.setCopyPromptOnStart(true)
        val reEnabled = store.copyPromptOnStart.first()
        assertTrue("다시 true로 변경되어야 합니다.", reEnabled)
    }

    @Test
    fun geminiSidebarOpenMode_defaultsToFalseAndUpdatesValue() = runBlocking {
        assertFalse("사이드바 열림 모드 기본값은 false(OFF)여야 합니다.", store.geminiSidebarOpenMode.first())

        store.setGeminiSidebarOpenMode(true)
        assertTrue("설정된 true 값이 반환되어야 합니다.", store.geminiSidebarOpenMode.first())

        store.setGeminiSidebarOpenMode(false)
        assertFalse("다시 false로 변경되어야 합니다.", store.geminiSidebarOpenMode.first())
    }

    @Test
    fun promptInstructionConfig_defaultsToSystemPromptAndNullBottom() = runBlocking {
        val config = store.promptInstructionConfig.first()
        assertEquals(SystemInstructionPrompt.text, config.topInstruction)
        assertNull(config.bottomInstruction)
    }

    @Test
    fun setPromptInstructionConfig_savesAndRestores() = runBlocking {
        val customConfig = PromptInstructionConfig(
            topInstruction = "맞춤 상단 인스트럭션",
            bottomInstruction = "맞춤 하단 인스트럭션"
        )
        store.setPromptInstructionConfig(customConfig)

        val restored = store.promptInstructionConfig.first()
        assertEquals("맞춤 상단 인스트럭션", restored.topInstruction)
        assertEquals("맞춤 하단 인스트럭션", restored.bottomInstruction)

        // bottomInstruction을 null로 변경 시 정상 제거되는지 검증
        store.setPromptInstructionConfig(PromptInstructionConfig(topInstruction = "상단만", bottomInstruction = null))
        val restoredNullBottom = store.promptInstructionConfig.first()
        assertEquals("상단만", restoredNullBottom.topInstruction)
        assertNull(restoredNullBottom.bottomInstruction)
    }

    @Test
    fun variationPromptConfig_defaultsToStandardPrompt() = runBlocking {
        val config = store.variationPromptConfig.first()
        assertEquals(VariationPromptConfig.DEFAULT_VARIATION_PROMPT, config.prompt)
    }

    @Test
    fun setVariationPromptConfig_savesAndRestores() = runBlocking {
        val customPrompt = "사용자 정의 변주 프롬프트 지침"
        store.setVariationPromptConfig(VariationPromptConfig(prompt = customPrompt))

        val restored = store.variationPromptConfig.first()
        assertEquals(customPrompt, restored.prompt)
    }

    @Test
    fun cotDebugPromptConfig_defaultsSavesAndRestores() = runBlocking {
        assertEquals(
            CotDebugPromptConfig.DEFAULT_COT_DEBUG_PROMPT,
            store.cotDebugPromptConfig.first().prompt
        )

        val customPrompt = "맞춤 CoT 디버깅 지침\n{{COT}}\n- "
        store.setCotDebugPromptConfig(CotDebugPromptConfig(prompt = customPrompt))

        assertEquals(customPrompt, store.cotDebugPromptConfig.first().prompt)
    }

    @Test
    fun autoMemoryCleanupSettings_defaultValuesAndUpdates() = runBlocking {
        assertTrue(store.autoMemoryCleanupEnabled.first())
        assertEquals(60, store.autoMemoryCleanupThreshold.first())
        assertEquals(0, store.geminiGenerationCountSinceCleanup.first())
        assertFalse(store.geminiMemoryCleanupRequiredAfterFailure.first())

        store.setAutoMemoryCleanupEnabled(false)
        store.setAutoMemoryCleanupThreshold(70)
        store.setGeminiGenerationCountSinceCleanup(18)
        store.setGeminiMemoryCleanupRequiredAfterFailure(true)

        assertFalse(store.autoMemoryCleanupEnabled.first())
        assertEquals(70, store.autoMemoryCleanupThreshold.first())
        assertEquals(18, store.geminiGenerationCountSinceCleanup.first())
        assertTrue(store.geminiMemoryCleanupRequiredAfterFailure.first())

        store.setGeminiMemoryCleanupRequiredAfterFailure(false)
        assertFalse(store.geminiMemoryCleanupRequiredAfterFailure.first())
    }

    @Test
    fun autoMemoryCleanupThreshold_migratesLegacy25To60OnceAndPersists() = runBlocking {
        val migratedFile = temporaryFolder.newFile("legacy_25_settings.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = testScope,
            produceFile = { migratedFile }
        )
        dataStore.edit { prefs ->
            prefs[AutomationSettingsStore.KEY_AUTO_MEMORY_CLEANUP_THRESHOLD] = 25
        }

        val migratedStore = AutomationSettingsStore(dataStore, scope = testScope)
        assertEquals(60, migratedStore.autoMemoryCleanupThreshold.first())

        val persisted = dataStore.data.first {
            it[AutomationSettingsStore.KEY_AUTO_MEMORY_CLEANUP_THRESHOLD_V2_MIGRATED] == true
        }
        assertEquals(60, persisted[AutomationSettingsStore.KEY_AUTO_MEMORY_CLEANUP_THRESHOLD])
    }

    @Test
    fun autoMemoryCleanupThreshold_preservesCustomValueWithoutMigrationFlag() = runBlocking {
        val customFile = temporaryFolder.newFile("custom_45_settings.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = testScope,
            produceFile = { customFile }
        )
        dataStore.edit { prefs ->
            prefs[AutomationSettingsStore.KEY_AUTO_MEMORY_CLEANUP_THRESHOLD] = 45
        }

        val customStore = AutomationSettingsStore(dataStore, scope = testScope)
        assertEquals(45, customStore.autoMemoryCleanupThreshold.first())

        val persisted = dataStore.data.first {
            it[AutomationSettingsStore.KEY_AUTO_MEMORY_CLEANUP_THRESHOLD_V2_MIGRATED] == true
        }
        assertEquals(45, persisted[AutomationSettingsStore.KEY_AUTO_MEMORY_CLEANUP_THRESHOLD])
    }

    @Test
    fun autoMemoryCleanupThreshold_allowsExplicit25AfterMigration() = runBlocking {
        val explicitFile = temporaryFolder.newFile("explicit_25_settings.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = testScope,
            produceFile = { explicitFile }
        )
        val explicitStore = AutomationSettingsStore(dataStore, scope = testScope)
        explicitStore.setAutoMemoryCleanupThreshold(25)

        val reloadedStore = AutomationSettingsStore(dataStore, scope = testScope)
        assertEquals(25, reloadedStore.autoMemoryCleanupThreshold.first())
    }

    @Test
    fun injectedScope_stopsCacheCollectorWhenCancelled() = runBlocking {
        val dedicatedScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val isolatedFile = temporaryFolder.newFile("isolated_scope_settings.preferences_pb")
        val isolatedDataStore = PreferenceDataStoreFactory.create(
            scope = testScope,
            produceFile = { isolatedFile }
        )
        val isolatedStore = AutomationSettingsStore(isolatedDataStore, scope = dedicatedScope)

        dedicatedScope.cancel()
        isolatedStore.setCopyPromptOnStart(false)

        assertFalse(isolatedStore.copyPromptOnStart.first())
        assertTrue(
            "주입된 스코프가 취소되면 백그라운드 캐시 수집 코루틴도 중단되어야 합니다.",
            isolatedStore.isCopyPromptOnStartCached
        )
    }
}
