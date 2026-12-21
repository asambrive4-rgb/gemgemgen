// 역할: DataStoreInitialLoadGate, GeminiAccountCookieVault DataStore 영속성 및 콜드 스타트 레이스 방지를 검증합니다.
package com.example.gemgemgen.core.android

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.gemgemgen.automation.android.DataStorePromptHistoryRepository
import com.example.gemgemgen.automation.domain.PromptHistoryItem
import com.example.gemgemgen.usage.android.GeminiAccountCookieVault
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreModernizationTest {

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
    fun promptHistoryRepository_coldStartLoadWaitsForExistingDataStoreRecords() = runBlocking {
        val file: File = temporaryFolder.newFile("cold_start_history.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = testScope,
            produceFile = { file }
        )
        dataStore.edit { prefs ->
            prefs[DataStorePromptHistoryRepository.KEY_HISTORY_ITEMS] = """["existing prompt 1","existing prompt 2"]"""
        }

        // 콜드 스타트 시뮬레이션: 새 인스턴스 생성 직후 즉시 load() 호출
        val repo = DataStorePromptHistoryRepository(dataStore, testScope)
        val loaded = repo.load()

        assertEquals(
            listOf(
                PromptHistoryItem("existing prompt 1"),
                PromptHistoryItem("existing prompt 2")
            ),
            loaded
        )
    }

    @Test
    fun cookieVault_persistsAndReloadsFromDataStoreAcrossInstances() = runBlocking {
        val file: File = temporaryFolder.newFile("cookie_vault.preferences_pb")
        val dataStore1 = PreferenceDataStoreFactory.create(
            scope = testScope,
            produceFile = { file }
        )
        val vault1 = GeminiAccountCookieVault(dataStore = dataStore1, scope = testScope)
        vault1.saveCookiesForProfile(
            profileName = "acc_test",
            cookiesByOrigin = mapOf(
                "https://gemini.google.com" to listOf("SID=sid_123", "__Secure-1PSID=sec_456")
            )
        )
        // 비동기 edit 반영 대기
        delay(200)

        // 새 인스턴스에서 DataStore로부터 복원 확인 (콜드 스타트 즉시 조회)
        val vault2 = GeminiAccountCookieVault(dataStore = dataStore1, scope = testScope)
        val restored = vault2.loadCookiesForProfile("acc_test")
        assertEquals(
            listOf("SID=sid_123", "__Secure-1PSID=sec_456"),
            restored["https://gemini.google.com"]
        )

        vault2.clearProfile("acc_test")
        delay(200)
        val vault3 = GeminiAccountCookieVault(dataStore = dataStore1, scope = testScope)
        assertTrue(vault3.loadCookiesForProfile("acc_test").isEmpty())
    }

    @Test
    fun safeData_readsExistingPreferencesCleanly() = runBlocking {
        val file: File = temporaryFolder.newFile("safe_data_test.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = testScope,
            produceFile = { file }
        )
        val key = stringPreferencesKey("sample")
        dataStore.edit { it[key] = "ok" }

        val gate = DataStoreInitialLoadGate()
        var valueRead = ""
        gate.awaitLoaded {
            valueRead = dataStore.safeData.first()[key].orEmpty()
        }
        assertEquals("ok", valueRead)
    }

    @Test
    fun serialDataStoreWriter_executesLatestWriteActionWithoutDropping() = runBlocking {
        val writer = SerialDataStoreWriter(testScope)
        val executed = mutableListOf<String>()

        writer.enqueue {
            delay(80)
            executed += "first"
        }
        // 드레인 진행 중 두 번째/세 번째 쓰기 요청이 들어오면 최신 요청이 유실되지 않고 실행되어야 함
        delay(10)
        writer.enqueue {
            executed += "second"
        }
        writer.enqueue {
            executed += "third"
        }

        delay(250)
        assertEquals("first", executed.first())
        assertEquals("third", executed.last())
    }

    @Test
    fun lastRunSnapshotRepository_persistsSnapshotAndDraftTogether() = runBlocking {
        val file: File = temporaryFolder.newFile("last_run_snapshot.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = testScope,
            produceFile = { file }
        )
        val repo1 = com.example.gemgemgen.automation.android.DataStoreLastRunSnapshotRepository(dataStore, testScope)
        val snapshot = com.example.gemgemgen.automation.usecase.LastRunSnapshot(
            promptTemplate = "snapshot prompt",
            repeatCountText = "3",
            targetApp = com.example.gemgemgen.automation.domain.AutomationTargetApp.GEMINI
        )

        repo1.saveAsync(snapshot)
        repo1.saveDraft("draft prompt")
        delay(250)

        val repo2 = com.example.gemgemgen.automation.android.DataStoreLastRunSnapshotRepository(dataStore, testScope)
        assertEquals(snapshot, repo2.load())
        assertEquals("draft prompt", repo2.loadDraft())
    }
}
