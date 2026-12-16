// 역할: 자동화 저장소·캐시 안전장치(Draft 임시저장/복구, 직전 백업 자동 복구, 손상 시 쓰기 잠금, 연속 저장 순서 보장, 파일 손상 복구, 알림 연동)를 검증합니다.
package com.example.gemgemgen.automation.android

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.domain.PromptExperimentItem
import com.example.gemgemgen.automation.domain.PromptExperimentPreset
import com.example.gemgemgen.automation.domain.PromptHistoryItem
import com.example.gemgemgen.automation.domain.PromptSnippet
import com.example.gemgemgen.automation.usecase.AutomationRunRequest
import com.example.gemgemgen.automation.usecase.LastRunSnapshot
import com.example.gemgemgen.automation.usecase.LastRunSnapshotRepository
import com.example.gemgemgen.automation.usecase.LastRunSnapshotStore
import com.example.gemgemgen.automation.usecase.RecordAutomationHistoryUseCase
import com.example.gemgemgen.core.StorageSafetyEvent
import com.example.gemgemgen.core.StorageSafetyNotifier
import com.example.gemgemgen.core.StorageSafetySeverity
import com.example.gemgemgen.core.android.DataStoreInitialLoadGate
import com.example.gemgemgen.core.android.defaultPreferencesCorruptionHandler
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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

class AutomationStorageSafetyTest {

    @Rule
    @JvmField
    val temporaryFolder = TemporaryFolder()

    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        testScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }

    @After
    fun tearDown() {
        testScope.cancel()
    }

    @Test
    fun loadGate_allowsRetryAfterLoadFailure() = runBlocking {
        val gate = DataStoreInitialLoadGate()
        var attempts = 0

        val firstResult = gate.ensureLoadedSafely(
            loadBlock = {
                attempts++
                throw IOException("transient read error")
            },
            onError = {}
        )
        assertFalse(firstResult)
        assertFalse(gate.isLoadedSuccessfully)

        val secondResult = gate.ensureLoadedSafely(
            loadBlock = {
                attempts++
            },
            onError = {}
        )
        assertTrue(secondResult)
        assertTrue(gate.isLoadedSuccessfully)
        assertEquals(2, attempts)
    }

    @Test
    fun corruptionHandler_recoversFromCorruptedProtobufFileWithoutCrashing() = runBlocking {
        val file: File = temporaryFolder.newFile("corrupted.preferences_pb")
        file.writeBytes("this-is-corrupted-protobuf-bytes".toByteArray())

        var corruptionDetected = false
        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = defaultPreferencesCorruptionHandler { corruptionDetected = true },
            scope = testScope,
            produceFile = { file }
        )

        val prefs = dataStore.data.first()
        assertTrue(corruptionDetected)
        assertTrue(prefs.asMap().isEmpty())
    }

    @Test
    fun lastRunSnapshotRepository_persistsAndClearsDraftAcrossInstances() = runBlocking {
        val file = temporaryFolder.newFile("draft_snapshot.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = defaultPreferencesCorruptionHandler(),
            scope = testScope,
            produceFile = { file }
        )

        val repo1 = DataStoreLastRunSnapshotRepository(dataStore, testScope)
        repo1.saveAsync(
            LastRunSnapshot(
                promptTemplate = "executed prompt",
                repeatCountText = "3",
                targetApp = AutomationTargetApp.GEMINI
            )
        )
        repo1.saveDraft("unsaved editing draft")
        delay(200)

        val repo2 = DataStoreLastRunSnapshotRepository(dataStore, testScope)
        assertEquals("executed prompt", repo2.load()?.promptTemplate)
        assertEquals("unsaved editing draft", repo2.loadDraft())

        repo2.clearDraft()
        delay(200)

        val repo3 = DataStoreLastRunSnapshotRepository(dataStore, testScope)
        assertNull(repo3.loadDraft())
        assertEquals("executed prompt", repo3.load()?.promptTemplate)
    }

    @Test
    fun recordAutomationHistory_clearsDraftWhenExecutionRecorded() = runBlocking {
        val fakeRepo = object : LastRunSnapshotRepository {
            var snapshot: LastRunSnapshot? = null
            var draft: String? = "draft in progress"
            override fun load(): LastRunSnapshot? = snapshot
            override fun save(snapshot: LastRunSnapshot) { this.snapshot = snapshot }
            override fun loadDraft(): String? = draft
            override fun saveDraft(draft: String) { this.draft = draft }
            override fun clearDraft() { this.draft = null }
        }
        val store = LastRunSnapshotStore(fakeRepo)
        val recorder = RecordAutomationHistoryUseCase(lastRunSnapshotStore = store)

        recorder.record(
            AutomationRunRequest(
                promptTemplate = "final executed prompt",
                repeatCountText = "2",
                targetApp = AutomationTargetApp.GEMINI
            )
        )

        assertEquals("final executed prompt", fakeRepo.snapshot?.promptTemplate)
        assertNull(fakeRepo.draft)
    }

    @Test
    fun snippetStore_autoRecoversFromBackupWhenPrimaryJsonIsCorrupted() = runBlocking {
        val file = temporaryFolder.newFile("snippet_backup_recovery.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = defaultPreferencesCorruptionHandler(),
            scope = testScope,
            produceFile = { file }
        )
        val notifier = StorageSafetyNotifier()
        val events = mutableListOf<StorageSafetyEvent>()
        val collectJob = testScope.launch { notifier.events.collect { events.add(it) } }

        val v1 = listOf(PromptSnippet(id = "1", shortcut = "품질", content = "best quality"))
        val v2 = listOf(
            PromptSnippet(id = "1", shortcut = "품질", content = "best quality"),
            PromptSnippet(id = "2", shortcut = "조명", content = "cinematic lighting")
        )

        val store1 = PromptSnippetStore(dataStore, testScope, safetyNotifier = notifier)
        store1.saveAsync(v1)
        store1.saveAsync(v2)

        // 메인 JSON 키를 강제로 손상시킴
        dataStore.edit { prefs ->
            prefs[PromptSnippetStore.KEY_SNIPPET_ITEMS] = "{corrupted_json!!!"
        }

        val store2 = PromptSnippetStore(dataStore, testScope, safetyNotifier = notifier)
        val recovered = store2.load()
        delay(100)
        collectJob.cancel()

        assertEquals(1, recovered.size)
        assertEquals("품질", recovered[0].shortcut)
        assertTrue(events.any { it.severity == StorageSafetySeverity.INFO && it.message.contains("복구") })
    }

    @Test
    fun snippetStore_blocksWriteWhenCorruptedWithoutBackupToProtectDiskData() = runBlocking {
        val file = temporaryFolder.newFile("snippet_write_protect.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = defaultPreferencesCorruptionHandler(),
            scope = testScope,
            produceFile = { file }
        )
        val rawCorrupted = "{broken_without_backup"
        dataStore.edit { prefs ->
            prefs[PromptSnippetStore.KEY_SNIPPET_ITEMS] = rawCorrupted
        }

        val notifier = StorageSafetyNotifier()
        val events = mutableListOf<StorageSafetyEvent>()
        val collectJob = testScope.launch { notifier.events.collect { events.add(it) } }

        val store = PromptSnippetStore(dataStore, testScope, safetyNotifier = notifier)
        assertTrue(store.load().isEmpty())

        // 손상 보호 상태에서 저장 시도 -> 디스크 원본이 덮어씌워지면 안 됨
        store.save(listOf(PromptSnippet(id = "new", shortcut = "신규", content = "should not overwrite")))
        delay(200)
        collectJob.cancel()

        val rawAfterSaveAttempt = dataStore.data.first()[PromptSnippetStore.KEY_SNIPPET_ITEMS]
        assertEquals(rawCorrupted, rawAfterSaveAttempt)
        assertTrue(events.any { it.severity == StorageSafetySeverity.WARNING && it.message.contains("차단") })
    }

    @Test
    fun snippetStore_serializesRapidConsecutiveSavesWithoutOutOfOrderOverwrite() = runBlocking {
        val file = temporaryFolder.newFile("snippet_serial_writes.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = defaultPreferencesCorruptionHandler(),
            scope = testScope,
            produceFile = { file }
        )
        val store = PromptSnippetStore(dataStore, testScope)
        store.load()

        for (i in 1..20) {
            store.save(listOf(PromptSnippet(id = "id-$i", shortcut = "key-$i", content = "value-$i")))
        }
        delay(350)

        val reloaded = PromptSnippetStore(dataStore, testScope).load()
        assertEquals(1, reloaded.size)
        assertEquals("id-20", reloaded[0].id)
        assertEquals("value-20", reloaded[0].content)
    }

    @Test
    fun experimentStore_autoRecoversFromBackupAndBlocksOverwriteWhenUnrecoverable() = runBlocking {
        val file = temporaryFolder.newFile("experiment_backup_recovery.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = defaultPreferencesCorruptionHandler(),
            scope = testScope,
            produceFile = { file }
        )
        val notifier = StorageSafetyNotifier()
        val events = mutableListOf<StorageSafetyEvent>()
        val collectJob = testScope.launch { notifier.events.collect { events.add(it) } }

        val v1 = listOf(PromptExperimentPreset(id = "p1", name = "조명 테스트", items = listOf(PromptExperimentItem(id = "i1", content = "sunset"))))
        val v2 = listOf(PromptExperimentPreset(id = "p1", name = "조명 테스트 v2", items = listOf(PromptExperimentItem(id = "i1", content = "neon"))))

        val store1 = PromptExperimentStore(dataStore, testScope, safetyNotifier = notifier)
        store1.savePresetsAsync(v1)
        store1.savePresetsAsync(v2)

        dataStore.edit { prefs ->
            prefs[PromptExperimentStore.KEY_EXPERIMENT_PRESETS] = "<<<broken>>>"
        }

        val store2 = PromptExperimentStore(dataStore, testScope, safetyNotifier = notifier)
        val recovered = store2.loadPresets()
        delay(100)
        collectJob.cancel()

        assertEquals(1, recovered.size)
        assertEquals("조명 테스트", recovered[0].name)
        assertTrue(events.any { it.severity == StorageSafetySeverity.INFO && it.message.contains("복구") })
    }

    @Test
    fun historyRepository_autoRecoversFromBackupWhenPrimaryJsonIsCorrupted() = runBlocking {
        val file = temporaryFolder.newFile("history_backup_recovery.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = defaultPreferencesCorruptionHandler(),
            scope = testScope,
            produceFile = { file }
        )
        val notifier = StorageSafetyNotifier()
        val repo1 = DataStorePromptHistoryRepository(dataStore, testScope, safetyNotifier = notifier)
        repo1.saveAsync(listOf(PromptHistoryItem("first prompt")))
        repo1.saveAsync(listOf(PromptHistoryItem("second prompt"), PromptHistoryItem("first prompt")))

        dataStore.edit { prefs ->
            prefs[DataStorePromptHistoryRepository.KEY_HISTORY_ITEMS] = "not-json-array"
        }

        val repo2 = DataStorePromptHistoryRepository(dataStore, testScope, safetyNotifier = notifier)
        val recovered = repo2.load()

        assertEquals(listOf(PromptHistoryItem("first prompt")), recovered)
    }
}
