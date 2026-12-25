// 역할: 5개 이상의 다중 제미나이 계정 추가·삭제(CRUD), 메인/서브 그룹 분리, 메인/서브 그룹 전용 사용 모드(메인만 사용·서브만 사용) 및 비상 예외 허용, 수동 소진/복구 및 당분간 사용 금지·추천 전환 임시 닫기 억제 영속화, 대표 자동 위임, 선택 탭 우선 스마트·강제 새로고침, 유휴 WebView 메모리 즉시 해제 및 독립 쿠키 세션/이메일 오염 방지 규칙을 검증합니다.
package com.example.gemgemgen

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.example.gemgemgen.core.AppDispatchers
import com.example.gemgemgen.usage.android.DataStoreMultiGeminiUsageDataSource
import com.example.gemgemgen.usage.android.GeminiAccountCookieVault
import com.example.gemgemgen.usage.domain.GeminiAccountGroup
import com.example.gemgemgen.usage.domain.GeminiAccountProfile
import com.example.gemgemgen.usage.domain.GeminiAccountUsageEntry
import com.example.gemgemgen.usage.domain.GeminiQuotaExhaustionReason
import com.example.gemgemgen.usage.domain.GeminiUsageState
import com.example.gemgemgen.usage.domain.GeminiUsageWarningLevel
import com.example.gemgemgen.usage.usecase.GeminiUsageFetchResult
import com.example.gemgemgen.usage.usecase.MultiGeminiUsageLocalDataSource
import com.example.gemgemgen.usage.usecase.MultiGeminiUsageRepository
import com.example.gemgemgen.usage.usecase.MultiProfileGeminiUsageRemoteDataSource
import com.example.gemgemgen.usage.usecase.PersistedMultiGeminiUsageSnapshot
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MultiGeminiUsageRepositoryTest {

    @Rule
    @JvmField
    val temporaryFolder = TemporaryFolder()

    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var testFile: File

    @Before
    fun setUp() {
        dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        testFile = temporaryFolder.newFile("test_multi_gemini_usage.preferences_pb")
    }

    @After
    fun tearDown() {
        dataStoreScope.cancel()
    }

    @Test
    fun addAndRemoveFivePlusAccounts_maintainsSortOrderAndClearsRemovedSession() = runBlocking {
        val baseNow = System.currentTimeMillis()
        val clearedProfiles = mutableListOf<String>()
        val fakeRemote = object : MultiProfileGeminiUsageRemoteDataSource {
            override suspend fun fetchUsage(profile: GeminiAccountProfile): GeminiUsageFetchResult {
                val basePct = (profile.sortOrder + 1) * 15
                return GeminiUsageFetchResult(
                    usageState = GeminiUsageState.Success(
                        fiveHourPercent = basePct.coerceAtMost(95),
                        fiveHourResetText = "2시간 15분 후",
                        weeklyPercent = (basePct + 10).coerceAtMost(99),
                        weeklyResetText = "3일 후 초기화",
                        updatedAt = baseNow + profile.sortOrder
                    )
                )
            }

            override suspend fun clearAccountSession(profile: GeminiAccountProfile) {
                clearedProfiles.add(profile.webViewProfileName)
            }
        }
        val fakeLocal = InMemoryMultiUsageLocalDataSource()
        val repoScope = CoroutineScope(Dispatchers.Unconfined)

        val repository = MultiGeminiUsageRepository(
            remoteDataSource = fakeRemote,
            localDataSource = fakeLocal,
            scope = repoScope,
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            autoRefreshOnInit = false
        )

        // 5개 이상의 계정 등록 검증 (총 6개 계정 추가)
        val aliases = listOf("개인 본계정", "작업용 1", "작업용 2", "작업용 3", "서브 계정 4", "서브 계정 5")
        aliases.forEachIndexed { index, alias ->
            repository.addAccount(
                alias = alias,
                email = "user${index + 1}@gmail.com",
                accountId = "acc_${index + 1}",
                autoRefresh = true
            )
        }

        val stateAfterAdd = repository.state.value
        assertEquals(6, stateAfterAdd.accountCount)
        assertEquals("acc_1", stateAfterAdd.selectedAccountId)
        assertEquals("개인 본계정 ▾", stateAfterAdd.summaryAccountLabel)
        assertEquals("15%", stateAfterAdd.summaryBadgeText)
        assertEquals("2시간 15분 후", stateAfterAdd.summaryResetTimeText)
        assertEquals("개인 본계정 15% ▾", stateAfterAdd.summaryButtonText)

        // 각 계정이 서로 다른 독립 WebView 프로필명을 가지는지 검증
        val distinctProfileNames = stateAfterAdd.accounts.map { it.profile.webViewProfileName }.toSet()
        assertEquals(6, distinctProfileNames.size)

        // 대표 계정을 5번째 계정(75% - 주의 단계)으로 변경
        repository.selectRepresentativeAccount("acc_5")
        assertEquals("서브 계정 4 ▾", repository.state.value.summaryAccountLabel)
        assertEquals("75%", repository.state.value.summaryBadgeText)
        assertEquals("서브 계정 4 75% ▾", repository.state.value.summaryButtonText)
        assertEquals(GeminiUsageWarningLevel.CAUTION, repository.state.value.summaryWarningLevel)

        // 5번째 계정 삭제 시 대표 계정이 첫 번째 계정으로 안전하게 폴백되고, 정렬 순서가 재정규화되는지 검증
        assertTrue(repository.removeAccount("acc_5"))
        val stateAfterRemove = repository.state.value
        assertEquals(5, stateAfterRemove.accountCount)
        assertEquals("acc_1", stateAfterRemove.selectedAccountId)
        assertEquals(listOf(0, 1, 2, 3, 4), stateAfterRemove.accounts.map { it.profile.sortOrder })
        assertTrue(clearedProfiles.contains("gemini_profile_acc_5"))
    }

    @Test
    fun warmStart_withFiveCachedAccounts_immediatelyEmitsSnapshotsBeforeNetworkSync() = runBlocking {
        val initialUpdatedAt = System.currentTimeMillis() - 10_000L
        val syncedUpdatedAt = initialUpdatedAt + 5_000L
        val initialProfiles = (1..5).map { idx ->
            GeminiAccountProfile(
                id = "acc_$idx",
                alias = if (idx == 1) "본계정" else "작업용 ${idx - 1}",
                email = "account$idx@gmail.com",
                sortOrder = idx - 1,
                createdAt = 1000L * idx
            )
        }
        val initialCachedMap = initialProfiles.associate { profile ->
            profile.id to GeminiUsageState.Success(
                fiveHourPercent = 42 + profile.sortOrder * 10,
                fiveHourResetText = "2시간 15분 후",
                weeklyPercent = 50 + profile.sortOrder * 10,
                weeklyResetText = "3일 후 초기화",
                updatedAt = initialUpdatedAt
            )
        }

        val networkBarrier = CompletableDeferred<Unit>()
        val fakeLocal = InMemoryMultiUsageLocalDataSource(
            PersistedMultiGeminiUsageSnapshot(
                profiles = initialProfiles,
                cachedUsageByAccountId = initialCachedMap,
                selectedAccountId = "acc_1"
            )
        )
        val repoScope = CoroutineScope(Dispatchers.Unconfined)

        val repository = MultiGeminiUsageRepository(
            remoteDataSource = { profile ->
                networkBarrier.await()
                GeminiUsageFetchResult(
                    usageState = GeminiUsageState.Success(
                        fiveHourPercent = 50 + profile.sortOrder * 10,
                        fiveHourResetText = "1시간 50분 후",
                        weeklyPercent = 60 + profile.sortOrder * 10,
                        weeklyResetText = "3일 후 초기화",
                        updatedAt = syncedUpdatedAt
                    )
                )
            },
            localDataSource = fakeLocal,
            scope = repoScope,
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            autoRefreshOnInit = true
        )

        // 네트워크 응답 전에도 Warm Start로 5개 계정의 로컬 캐시가 즉시 표시되어야 함
        val warmState = repository.state.value
        assertTrue(warmState.isInitialized)
        assertEquals(5, warmState.accountCount)
        assertEquals("본계정 42% ▾", warmState.summaryButtonText)
        assertEquals(42, warmState.accounts[0].displayedSuccess?.fiveHourPercent)
        assertEquals(82, warmState.accounts[4].displayedSuccess?.fiveHourPercent)
        // 앱 시작 시에는 대표 계정(acc_1) 1개만 백그라운드 새로고침됨
        assertFalse(warmState.isRefreshingAll)
        assertTrue(warmState.accounts[0].isRefreshing)
        assertTrue(warmState.accounts.drop(1).none { it.isRefreshing })

        // 백그라운드 동기화 완료 후 대표 계정만 최신 수치로 갱신되고 나머지는 캐시 유지
        networkBarrier.complete(Unit)

        val syncedState = repository.state.value
        assertFalse(syncedState.isRefreshingAll)
        assertEquals("본계정 50% ▾", syncedState.summaryButtonText)
        assertEquals(50, syncedState.accounts[0].displayedSuccess?.fiveHourPercent)
        assertEquals(82, syncedState.accounts[4].displayedSuccess?.fiveHourPercent)
        assertEquals(initialUpdatedAt, syncedState.accounts[4].displayedSuccess?.updatedAt)
    }

    @Test
    fun refreshAll_executesSequentiallyStartingWithRepresentativeAccount() = runBlocking {
        val profiles = (1..5).map { idx ->
            GeminiAccountProfile(
                id = "acc_$idx",
                alias = "계정 $idx",
                email = "account$idx@gmail.com",
                sortOrder = idx - 1,
                createdAt = 1000L * idx
            )
        }
        val fakeLocal = InMemoryMultiUsageLocalDataSource(
            PersistedMultiGeminiUsageSnapshot(
                profiles = profiles,
                selectedAccountId = "acc_3"
            )
        )
        val fetchOrder = java.util.Collections.synchronizedList(mutableListOf<String>())
        val concurrent = java.util.concurrent.atomic.AtomicInteger(0)
        val maxConcurrent = java.util.concurrent.atomic.AtomicInteger(0)

        val repository = MultiGeminiUsageRepository(
            remoteDataSource = { profile ->
                val now = concurrent.incrementAndGet()
                maxConcurrent.updateAndGet { maxOf(it, now) }
                fetchOrder.add(profile.id)
                kotlinx.coroutines.delay(20L)
                concurrent.decrementAndGet()
                GeminiUsageFetchResult(
                    usageState = GeminiUsageState.Success(
                        fiveHourPercent = 10,
                        fiveHourResetText = "1시간 후",
                        weeklyPercent = 20,
                        weeklyResetText = "10/19 오전 9시",
                        updatedAt = 1L
                    )
                )
            },
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            autoRefreshOnInit = false
        )

        val results = repository.refreshAll(skipFreshWithinMillis = 0L)

        assertEquals(5, results.size)
        assertEquals(1, maxConcurrent.get())
        assertEquals(listOf("acc_3", "acc_1", "acc_2", "acc_4", "acc_5"), fetchOrder.toList())
    }

    @Test
    fun dataStoreMultiUsageDataSource_serializesAndRestoresFiveAccountsAndSnapshots() = runBlocking {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { testFile }
        )
        val dataSource = DataStoreMultiGeminiUsageDataSource(dataStore)

        val profiles = (1..5).map { idx ->
            GeminiAccountProfile(
                id = "acc_$idx",
                alias = "계정별칭_$idx",
                email = "user$idx@gmail.com",
                sortOrder = idx - 1,
                createdAt = 1_760_000_000_000L + idx
            )
        }
        dataSource.saveProfiles(profiles = profiles, selectedAccountId = "acc_3")

        profiles.forEachIndexed { index, profile ->
            dataSource.saveAccountSuccess(
                accountId = profile.id,
                state = GeminiUsageState.Success(
                    fiveHourPercent = 20 + index * 18,
                    fiveHourResetText = "${index + 1}시간 15분 후",
                    weeklyPercent = 30 + index * 15,
                    weeklyResetText = "10/19 오전 9시",
                    updatedAt = 1_760_500_000_000L + index
                )
            )
        }

        val restored = dataSource.loadSnapshot()
        assertEquals(5, restored.profiles.size)
        assertEquals("acc_3", restored.selectedAccountId)
        assertEquals(profiles, restored.profiles)
        assertEquals(5, restored.cachedUsageByAccountId.size)
        assertEquals(92, restored.cachedUsageByAccountId["acc_5"]?.fiveHourPercent)
        assertEquals("5시간 15분 후", restored.cachedUsageByAccountId["acc_5"]?.fiveHourResetText)

        // 특정 계정 삭제 후 DataStore 상태 검증
        dataSource.removeAccountData("acc_3")
        val afterRemove = dataSource.loadSnapshot()
        assertEquals(4, afterRemove.profiles.size)
        assertNull(afterRemove.cachedUsageByAccountId["acc_3"])
        assertEquals("acc_1", afterRemove.selectedAccountId)
    }

    @Test
    fun cookieVault_isolatesCookiesAcrossFiveAccountsWithoutOverwriting() {
        val vault = GeminiAccountCookieVault()

        for (i in 1..5) {
            val profileName = GeminiAccountProfile.buildWebViewProfileName("acc_$i")
            vault.saveCookiesForProfile(
                profileName = profileName,
                cookiesByOrigin = mapOf(
                    "https://gemini.google.com" to listOf("SID=sid_token_$i", "__Secure-1PSID=sec_$i"),
                    "https://accounts.google.com" to listOf("LSID=lsid_token_$i")
                )
            )
        }

        for (i in 1..5) {
            val profileName = GeminiAccountProfile.buildWebViewProfileName("acc_$i")
            val restored = vault.loadCookiesForProfile(profileName)
            assertEquals(
                listOf("SID=sid_token_$i", "__Secure-1PSID=sec_$i"),
                restored["https://gemini.google.com"]
            )
            assertEquals(
                listOf("LSID=lsid_token_$i"),
                restored["https://accounts.google.com"]
            )
        }

        // 3번 계정 세션 삭제 시 다른 계정(1, 2, 4, 5번)의 쿠키는 그대로 보존되어야 함
        vault.clearProfile(GeminiAccountProfile.buildWebViewProfileName("acc_3"))
        assertTrue(vault.loadCookiesForProfile(GeminiAccountProfile.buildWebViewProfileName("acc_3")).isEmpty())
        assertNotNull(vault.loadCookiesForProfile(GeminiAccountProfile.buildWebViewProfileName("acc_1"))["https://gemini.google.com"])
        assertNotNull(vault.loadCookiesForProfile(GeminiAccountProfile.buildWebViewProfileName("acc_5"))["https://gemini.google.com"])
    }

    @Test
    fun cookieVault_deduplicatesPollutedCookiesAndSeparatesDomainFromHostOnlyCookies() {
        val pollutedHeader = "SID=sid_old; SIDCC=sidcc_stale; LSID=lsid_host; SID=sid_latest; SIDCC=sidcc_fresh"
        assertTrue(GeminiAccountCookieVault.hasDuplicateCookieNames(pollutedHeader))

        val split = GeminiAccountCookieVault.splitCookieHeader(pollutedHeader)
        assertEquals(listOf("LSID=lsid_host", "SID=sid_latest", "SIDCC=sidcc_fresh"), split)
        assertFalse(GeminiAccountCookieVault.hasDuplicateCookieNames(split.joinToString("; ")))

        val commands = GeminiAccountCookieVault.buildSetCookieCommands(
            mapOf(
                "https://gemini.google.com" to listOf(
                    "SID=sid_latest",
                    "SID=sid_latest",
                    "COMPASS=compass_gemini",
                    "LSID=lsid_leaked",
                    "SIDCC=sidcc_fresh"
                ),
                "https://accounts.google.com" to listOf(
                    "SID=sid_latest",
                    "LSID=lsid_accounts",
                    "__Host-GAPS=gaps_token"
                )
            )
        )

        // SID, SIDCC는 .google.com 도메인 쿠키로 단 1회씩만 설정되어야 함
        val sidCommands = commands.filter { it.second.startsWith("SID=") }
        assertEquals(1, sidCommands.size)
        assertEquals("https://www.google.com" to "SID=sid_latest; Domain=.google.com; Path=/; Secure", sidCommands.single())

        // __Host-GAPS 및 LSID는 Domain 속성 없이 accounts.google.com 호스트 전용으로만 설정되어야 함
        val gapsCommand = commands.single { it.second.startsWith("__Host-GAPS=") }
        assertEquals("https://accounts.google.com" to "__Host-GAPS=gaps_token; Path=/; Secure", gapsCommand)
        assertFalse(gapsCommand.second.contains("Domain="))

        val lsidCommand = commands.single { it.second.startsWith("LSID=") }
        assertEquals("https://accounts.google.com" to "LSID=lsid_accounts; Path=/; Secure", lsidCommand)
        assertFalse(lsidCommand.second.contains("Domain="))

        // COMPASS는 Domain 속성 없이 gemini.google.com 호스트 전용으로만 설정되어야 함
        val compassCommand = commands.single { it.second.startsWith("COMPASS=") }
        assertEquals("https://gemini.google.com" to "COMPASS=compass_gemini; Path=/; Secure", compassCommand)
        assertFalse(compassCommand.second.contains("Domain="))
    }

    @Test
    fun legacyJsonWithoutGroup_migratesAutomaticallyToMainGroup() {
        // 'group' 필드가 아예 없는 구버전 DataStore JSON 데이터
        val legacyJson = """
            [
              {"id":"acc_1","alias":"본계정","email":"main@gmail.com","sort_order":0,"created_at":1000},
              {"id":"acc_2","alias":"작업용 1","email":"work@gmail.com","sort_order":1,"created_at":2000}
            ]
        """.trimIndent()

        val parsed = DataStoreMultiGeminiUsageDataSource.parseProfilesJson(legacyJson)
        assertEquals(2, parsed.size)
        // 두 계정 모두 자동으로 MAIN 그룹으로 마이그레이션되어야 함
        assertEquals(GeminiAccountGroup.MAIN, parsed[0].group)
        assertEquals(GeminiAccountGroup.MAIN, parsed[1].group)
    }

    @Test
    fun addAccountsWithMainAndSubGroups_filtersAndSortsPerGroup() = runBlocking {
        val fakeRemote = MultiProfileGeminiUsageRemoteDataSource { profile ->
            GeminiUsageFetchResult(
                usageState = GeminiUsageState.Success(
                    fiveHourPercent = 10,
                    fiveHourResetText = "2시간 후",
                    weeklyPercent = 20,
                    weeklyResetText = "내일",
                    updatedAt = 1000L
                )
            )
        }
        val fakeLocal = InMemoryMultiUsageLocalDataSource()
        val repository = MultiGeminiUsageRepository(
            remoteDataSource = fakeRemote,
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            autoRefreshOnInit = false
        )

        // 메인 계정 2개, 서브 계정 3개 등록
        repository.addAccount(alias = "메인1", email = "m1@gmail.com", group = GeminiAccountGroup.MAIN)
        repository.addAccount(alias = "메인2", email = "m2@gmail.com", group = GeminiAccountGroup.MAIN)
        repository.addAccount(alias = "서브1", email = "s1@gmail.com", group = GeminiAccountGroup.SUB)
        repository.addAccount(alias = "서브2", email = "s2@gmail.com", group = GeminiAccountGroup.SUB)
        repository.addAccount(alias = "서브3", email = "s3@gmail.com", group = GeminiAccountGroup.SUB)

        val state = repository.state.value
        assertEquals(5, state.accountCount)
        assertEquals(2, state.mainAccountCount)
        assertEquals(3, state.subAccountCount)

        val mainList = state.availableAccountsSorted(group = GeminiAccountGroup.MAIN)
        assertEquals(2, mainList.size)
        assertTrue(mainList.all { it.profile.group == GeminiAccountGroup.MAIN })

        val subList = state.availableAccountsSorted(group = GeminiAccountGroup.SUB)
        assertEquals(3, subList.size)
        assertTrue(subList.all { it.profile.group == GeminiAccountGroup.SUB })
    }

    @Test
    fun moveAccountGroup_updatesTargetGroupAndPersists() = runBlocking {
        val fakeRemote = MultiProfileGeminiUsageRemoteDataSource {
            GeminiUsageFetchResult(usageState = GeminiUsageState.Loading)
        }
        val fakeLocal = InMemoryMultiUsageLocalDataSource()
        val repository = MultiGeminiUsageRepository(
            remoteDataSource = fakeRemote,
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            autoRefreshOnInit = false
        )

        val created = repository.addAccount(alias = "테스트 계정", group = GeminiAccountGroup.MAIN)
        assertEquals(GeminiAccountGroup.MAIN, repository.state.value.accounts.single().profile.group)

        // 메인 -> 서브로 이동
        val moved = repository.moveAccountGroup(created.id, GeminiAccountGroup.SUB)
        assertNotNull(moved)
        assertEquals(GeminiAccountGroup.SUB, moved!!.group)
        assertEquals(GeminiAccountGroup.SUB, repository.state.value.accounts.single().profile.group)
        assertEquals(0, repository.state.value.mainAccountCount)
        assertEquals(1, repository.state.value.subAccountCount)
    }

    @Test
    fun refreshAll_prioritizesSelectedGroup_skipsFreshAccounts_andReleasesIdleResources() = runBlocking {
        val nowMillis = System.currentTimeMillis()
        val profiles = listOf(
            GeminiAccountProfile(id = "main_1", alias = "메인1", sortOrder = 0, group = GeminiAccountGroup.MAIN),
            GeminiAccountProfile(id = "main_2", alias = "메인2(최신)", sortOrder = 1, group = GeminiAccountGroup.MAIN),
            GeminiAccountProfile(id = "sub_1", alias = "서브1", sortOrder = 2, group = GeminiAccountGroup.SUB),
            GeminiAccountProfile(id = "sub_2", alias = "서브2", sortOrder = 3, group = GeminiAccountGroup.SUB),
            GeminiAccountProfile(id = "sub_3", alias = "서브3(금지)", sortOrder = 4, group = GeminiAccountGroup.SUB, isSuspended = true)
        )
        // main_2는 5초 전에 이미 새로고침됨 (45초 이내이므로 스킵 대상)
        val cachedMap = mapOf(
            "main_2" to GeminiUsageState.Success(
                fiveHourPercent = 12,
                fiveHourResetText = "4시간 후",
                weeklyPercent = 20,
                weeklyResetText = "5일 후",
                updatedAt = nowMillis - 5_000L
            )
        )
        val fakeLocal = InMemoryMultiUsageLocalDataSource(
            PersistedMultiGeminiUsageSnapshot(
                profiles = profiles,
                cachedUsageByAccountId = cachedMap,
                selectedAccountId = "main_1"
            )
        )
        val fetchedIds = mutableListOf<String>()
        val releaseCalls = java.util.concurrent.atomic.AtomicInteger(0)

        val fakeRemote = object : MultiProfileGeminiUsageRemoteDataSource {
            override suspend fun fetchUsage(profile: GeminiAccountProfile): GeminiUsageFetchResult {
                fetchedIds.add(profile.id)
                return GeminiUsageFetchResult(
                    usageState = GeminiUsageState.Success(
                        fiveHourPercent = 25,
                        fiveHourResetText = "3시간 후",
                        weeklyPercent = 40,
                        weeklyResetText = "4일 후",
                        updatedAt = nowMillis
                    )
                )
            }

            override suspend fun releaseIdleResources() {
                releaseCalls.incrementAndGet()
            }
        }

        val repository = MultiGeminiUsageRepository(
            remoteDataSource = fakeRemote,
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            autoRefreshOnInit = false
        )

        // 서브 탭(SUB) 우선 새로고침 실행:
        // 기대 순서: 대표 계정(main_1) -> 우선 그룹(sub_1, sub_2) -> 나머지 그룹 중 신선하지 않은 계정(main_2는 5초 전 갱신이므로 스킵!)
        val results = repository.refreshAll(
            prioritizedGroup = GeminiAccountGroup.SUB,
            skipFreshWithinMillis = 45_000L
        )

        assertEquals(listOf("main_1", "sub_1", "sub_2"), fetchedIds)
        assertEquals(12, (results["main_2"] as? GeminiUsageState.Success)?.fiveHourPercent)
        assertTrue("새로고침 완료 후 유휴 WebView 리소스 해제가 호출되어야 함", releaseCalls.get() >= 1)
    }

    @Test
    fun setAccountManuallyExhausted_movesAccountToExhaustedAndDelegatesRepresentative() = runBlocking {
        val fakeRemote = object : MultiProfileGeminiUsageRemoteDataSource {
            override suspend fun fetchUsage(profile: GeminiAccountProfile): GeminiUsageFetchResult {
                return GeminiUsageFetchResult(
                    usageState = GeminiUsageState.Success(
                        fiveHourPercent = 10,
                        fiveHourResetText = "3시간 후",
                        weeklyPercent = 20,
                        weeklyResetText = "4일 후",
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
        val fakeLocal = InMemoryMultiUsageLocalDataSource()
        val repository = MultiGeminiUsageRepository(
            remoteDataSource = fakeRemote,
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            autoRefreshOnInit = false
        )

        repository.addAccount(alias = "계정 1", accountId = "acc_1", autoRefresh = true)
        repository.addAccount(alias = "계정 2", accountId = "acc_2", autoRefresh = true)

        assertEquals("acc_1", repository.state.value.selectedAccountId)

        // acc_1을 수동 사용불가(내림) 처리
        val updated = repository.setAccountManuallyExhausted("acc_1", true)
        assertNotNull(updated)
        assertTrue(updated!!.isManuallyExhausted(System.currentTimeMillis()))

        val state = repository.state.value
        // 방안 X: 대표 계정이었던 acc_1이 소진 목록으로 내려가면서, 사용 가능한 1위 계정인 acc_2로 대표 계정 자동 위임
        assertEquals("acc_2", state.selectedAccountId)

        val acc1Entry = state.accounts.first { it.profile.id == "acc_1" }
        assertTrue(acc1Entry.isQuotaExhausted())
        assertEquals(GeminiQuotaExhaustionReason.MANUAL_EXHAUSTED, acc1Entry.quotaExhaustionReason())

        // acc_1을 다시 사용 가능으로 복구
        val recovered = repository.setAccountManuallyExhausted("acc_1", false)
        assertNotNull(recovered)
        assertFalse(recovered!!.isManuallyExhausted(System.currentTimeMillis()))
        assertFalse(repository.state.value.accounts.first { it.profile.id == "acc_1" }.isQuotaExhausted())
    }

    @Test
    fun manualExhaustion_automaticallyRecoversWhenResetTimeExpires() = runBlocking {
        val now = 1_000_000L
        val entry = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(
                id = "acc_test",
                alias = "테스트",
                sortOrder = 0,
                manualExhaustedUntilMillis = now + 60 * 60 * 1000L
            ),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 95,
                fiveHourResetText = "1시간 후",
                weeklyPercent = 30,
                weeklyResetText = "3일 후",
                updatedAt = now
            )
        )

        // 1시간 뒤 초기화 전 (30분 경과) -> 여전히 수동 소진 상태
        val duringWindow = now + 30 * 60 * 1000L
        assertTrue(entry.isQuotaExhausted(duringWindow))
        assertEquals(GeminiQuotaExhaustionReason.MANUAL_EXHAUSTED, entry.quotaExhaustionReason(duringWindow))

        // 방안 A: 1시간 10분 경과하여 5시간 리셋 시간이 지남 -> 자동 복구되어 정상(null) 반환
        val afterReset = now + 70 * 60 * 1000L
        assertFalse(entry.isQuotaExhausted(afterReset))
        assertNull(entry.quotaExhaustionReason(afterReset))
    }

    @Test
    fun setAccountSuspended_movesAccountToSuspendedAndDoesNotAutoRecoverUntilManuallyReleased() = runBlocking {
        val fakeRemote = object : MultiProfileGeminiUsageRemoteDataSource {
            override suspend fun fetchUsage(profile: GeminiAccountProfile): GeminiUsageFetchResult {
                return GeminiUsageFetchResult(
                    usageState = GeminiUsageState.Success(
                        fiveHourPercent = 10,
                        fiveHourResetText = "1시간 후",
                        weeklyPercent = 20,
                        weeklyResetText = "4일 후",
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
        val fakeLocal = InMemoryMultiUsageLocalDataSource()
        val repository = MultiGeminiUsageRepository(
            remoteDataSource = fakeRemote,
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            autoRefreshOnInit = false
        )

        repository.addAccount(alias = "계정 1", accountId = "acc_1", autoRefresh = true)
        repository.addAccount(alias = "계정 2", accountId = "acc_2", autoRefresh = true)

        assertEquals("acc_1", repository.state.value.selectedAccountId)

        // acc_1을 '당분간 사용 금지' 처리
        val updated = repository.setAccountSuspended("acc_1", true)
        assertNotNull(updated)
        assertTrue(updated!!.isSuspended)

        val state = repository.state.value
        // 대표 계정이었던 acc_1이 금지되면서 acc_2로 대표 자동 위임
        assertEquals("acc_2", state.selectedAccountId)

        val acc1Entry = state.accounts.first { it.profile.id == "acc_1" }
        assertTrue(acc1Entry.isQuotaExhausted())
        assertEquals(GeminiQuotaExhaustionReason.SUSPENDED, acc1Entry.quotaExhaustionReason())
        assertEquals(Long.MAX_VALUE, acc1Entry.remainingMillisUntilUsable())

        // 1시간 뒤, 10일 뒤가 되어도 여전히 금지 상태 유지 (자동 복구 없음!)
        val tenDaysLater = System.currentTimeMillis() + 10L * 24 * 3600 * 1000L
        assertTrue(acc1Entry.isQuotaExhausted(tenDaysLater))
        assertEquals(GeminiQuotaExhaustionReason.SUSPENDED, acc1Entry.quotaExhaustionReason(tenDaysLater))

        // 사용자가 명시적으로 금지를 해제했을 때만 정상 복구됨
        val recovered = repository.setAccountSuspended("acc_1", false)
        assertNotNull(recovered)
        assertFalse(recovered!!.isSuspended)
        assertEquals("", recovered.suspendedReason)
        assertFalse(repository.state.value.accounts.first { it.profile.id == "acc_1" }.isQuotaExhausted())
    }

    @Test
    fun setAccountSuspended_savesTrimsUpdatesAndClearsReason_andPreservesInJson() = runBlocking {
        val fakeLocal = InMemoryMultiUsageLocalDataSource()
        val repository = MultiGeminiUsageRepository(
            remoteDataSource = { GeminiUsageFetchResult(GeminiUsageState.Loading) },
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            autoRefreshOnInit = false
        )

        repository.addAccount(alias = "계정 1", accountId = "acc_1", autoRefresh = false)

        val suspended = repository.setAccountSuspended("acc_1", true, "  2단계 인증 필요  ")
        assertNotNull(suspended)
        assertTrue(suspended!!.isSuspended)
        assertEquals("2단계 인증 필요", suspended.suspendedReason)

        // 이미 사용 금지 상태에서도 사유 메모만 수정 가능해야 함
        val reasonUpdated = repository.setAccountSuspended("acc_1", true, "비밀번호 변경 대기")
        assertNotNull(reasonUpdated)
        assertTrue(reasonUpdated!!.isSuspended)
        assertEquals("비밀번호 변경 대기", reasonUpdated.suspendedReason)

        // DataStore 직렬화/역직렬화 왕복 보존 확인
        val json = com.example.gemgemgen.usage.android.DataStoreMultiGeminiUsageDataSource
            .serializeProfilesJson(listOf(reasonUpdated))
        val parsed = com.example.gemgemgen.usage.android.DataStoreMultiGeminiUsageDataSource
            .parseProfilesJson(json)
        assertEquals("비밀번호 변경 대기", parsed.single().suspendedReason)

        // 이전 버전 JSON(suspended_reason 필드 없음)은 빈 문자열로 안전 복원
        val legacyParsed = com.example.gemgemgen.usage.android.DataStoreMultiGeminiUsageDataSource
            .parseProfilesJson("""[{"id":"legacy_1","alias":"기존계정","is_suspended":true}]""")
        assertEquals("", legacyParsed.single().suspendedReason)

        // 사용 금지 해제 시 사유 메모 초기화
        val released = repository.setAccountSuspended("acc_1", false)
        assertNotNull(released)
        assertFalse(released!!.isSuspended)
        assertEquals("", released.suspendedReason)
    }

    @Test
    fun refreshAccount_whenDetectedEmailConflictsWithConfiguredEmail_preservesEmailAndMarksAuthRequired() = runBlocking {
        val clearedProfiles = mutableListOf<String>()
        val fakeRemote = object : MultiProfileGeminiUsageRemoteDataSource {
            override suspend fun fetchUsage(profile: GeminiAccountProfile): GeminiUsageFetchResult {
                return GeminiUsageFetchResult(
                    usageState = GeminiUsageState.Success(
                        fiveHourPercent = 94,
                        fiveHourResetText = "2시간 후",
                        weeklyPercent = 10,
                        weeklyResetText = "1일 후",
                        updatedAt = 1000L
                    ),
                    // 계정 B(jjjoa31) 조회 중 계정 A(asambrive50) 세션이 잘못 읽힌 상황 재현
                    detectedEmail = "asambrive50@gmail.com"
                )
            }

            override suspend fun clearAccountSession(profile: GeminiAccountProfile) {
                clearedProfiles.add(profile.webViewProfileName)
            }
        }
        val fakeLocal = InMemoryMultiUsageLocalDataSource()
        val repository = MultiGeminiUsageRepository(
            remoteDataSource = fakeRemote,
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            autoRefreshOnInit = false
        )

        repository.addAccount(
            alias = "asam50",
            email = "asambrive50@gmail.com",
            accountId = "acc_a",
            autoRefresh = false
        )
        repository.addAccount(
            alias = "jjjoa31",
            email = "jjjoajjjoajjjoa31@gmail.com",
            accountId = "acc_b",
            autoRefresh = false
        )

        val stateAfterRefresh = repository.refreshAccount("acc_b")
        assertEquals(GeminiUsageState.AuthRequired, stateAfterRefresh)

        val entryB = repository.state.value.accounts.first { it.profile.id == "acc_b" }
        // 계정 B의 이메일이 계정 A의 이메일로 덮어써지지 않고 원래대로 유지되어야 함
        assertEquals("jjjoajjjoajjjoa31@gmail.com", entryB.profile.email)
        assertEquals(GeminiUsageState.AuthRequired, entryB.usageState)
        assertNull(entryB.cachedSuccess)
        assertTrue(clearedProfiles.contains(entryB.profile.webViewProfileName))
    }

    @Test
    fun refreshAccount_whenEmailBlank_rejectsDuplicateOrAliasMismatchedEmailAndAcceptsMatchingEmail() = runBlocking {
        var nextDetectedEmail = "asambrive50@gmail.com"
        val fakeRemote = MultiProfileGeminiUsageRemoteDataSource {
            GeminiUsageFetchResult(
                usageState = GeminiUsageState.Success(
                    fiveHourPercent = 20,
                    fiveHourResetText = "1시간 후",
                    weeklyPercent = 30,
                    weeklyResetText = "3일 후",
                    updatedAt = 2000L
                ),
                detectedEmail = nextDetectedEmail
            )
        }
        val fakeLocal = InMemoryMultiUsageLocalDataSource()
        val repository = MultiGeminiUsageRepository(
            remoteDataSource = fakeRemote,
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            autoRefreshOnInit = false
        )

        repository.addAccount(
            alias = "asam50",
            email = "asambrive50@gmail.com",
            accountId = "acc_a",
            autoRefresh = false
        )
        repository.addAccount(
            alias = "jjjoa31",
            email = "",
            accountId = "acc_b",
            autoRefresh = false
        )

        // 1) 다른 계정(acc_a)이 이미 쓰거나 별칭(jjjoa31)과 맞지 않는 이메일은 채우지 않음
        repository.refreshAccount("acc_b")
        assertEquals("", repository.state.value.accounts.first { it.profile.id == "acc_b" }.profile.email)

        // 2) 다른 계정이 쓰지 않더라도 별칭(jjjoa31)과 숫자/접두사가 충돌하는 이메일(jjjoajjjoajjjoa32@gmail.com)은 채우지 않음
        nextDetectedEmail = "jjjoajjjoajjjoa32@gmail.com"
        repository.refreshAccount("acc_b")
        assertEquals("", repository.state.value.accounts.first { it.profile.id == "acc_b" }.profile.email)

        // 3) 별칭(jjjoa31)과 부합하는 고유 이메일은 안전하게 자동 보충함
        nextDetectedEmail = "jjjoajjjoajjjoa31@gmail.com"
        repository.refreshAccount("acc_b")
        assertEquals(
            "jjjoajjjoajjjoa31@gmail.com",
            repository.state.value.accounts.first { it.profile.id == "acc_b" }.profile.email
        )
    }

    @Test
    fun setExclusiveAccountGroup_mainAndSub_prioritizesSelectedGroupForRepresentativeAndDelegation() = runBlocking {
        val fakeRemote = MultiProfileGeminiUsageRemoteDataSource {
            GeminiUsageFetchResult(
                usageState = GeminiUsageState.Success(
                    fiveHourPercent = 20,
                    fiveHourResetText = "2시간 후",
                    weeklyPercent = 30,
                    weeklyResetText = "5일 후",
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
        val fakeLocal = InMemoryMultiUsageLocalDataSource()
        val repository = MultiGeminiUsageRepository(
            remoteDataSource = fakeRemote,
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            autoRefreshOnInit = false
        )

        // 메인 2개, 서브 2개 계정 등록
        repository.addAccount(alias = "메인1", email = "main1@gmail.com", accountId = "main_1", group = GeminiAccountGroup.MAIN)
        repository.addAccount(alias = "메인2", email = "main2@gmail.com", accountId = "main_2", group = GeminiAccountGroup.MAIN)
        repository.addAccount(alias = "서브1", email = "sub1@gmail.com", accountId = "sub_1", group = GeminiAccountGroup.SUB)
        repository.addAccount(alias = "서브2", email = "sub2@gmail.com", accountId = "sub_2", group = GeminiAccountGroup.SUB)

        // 초기 상태: 전용 모드 꺼짐, 서브 계정을 대표로 수동 선택
        assertEquals(null, repository.state.value.exclusiveAccountGroup)
        repository.selectRepresentativeAccount("sub_1")
        assertEquals("sub_1", repository.state.value.selectedAccountId)
        assertEquals("sub_1", repository.state.value.representativeAccount?.profile?.id)

        // 1. '메인만 사용' 모드 ON: 대표 계정이 서브에서 메인의 사용 가능 1위 계정(main_1)으로 자동 교체됨
        repository.setExclusiveAccountGroup(GeminiAccountGroup.MAIN)
        assertEquals(GeminiAccountGroup.MAIN, repository.state.value.exclusiveAccountGroup)
        assertEquals("main_1", repository.state.value.selectedAccountId)
        assertEquals("main_1", repository.state.value.representativeAccount?.profile?.id)

        // 2. 현재 대표인 main_1이 소진될 때: 다음 대표가 서브(sub_1)가 아닌 다음 메인(main_2)으로 위임됨
        repository.setAccountManuallyExhausted("main_1", true)
        assertEquals("main_2", repository.state.value.selectedAccountId)
        assertEquals("main_2", repository.state.value.representativeAccount?.profile?.id)

        // 3. '서브만 사용' 모드로 전환: 메인만 사용이 해제되고 대표 계정이 서브 1위 계정(sub_1)으로 자동 교체됨
        repository.setExclusiveAccountGroup(GeminiAccountGroup.SUB)
        assertEquals(GeminiAccountGroup.SUB, repository.state.value.exclusiveAccountGroup)
        assertEquals("sub_1", repository.state.value.selectedAccountId)
        assertEquals("sub_1", repository.state.value.representativeAccount?.profile?.id)

        // 4. 현재 대표인 sub_1이 소진될 때: 다음 대표가 메인(main_2)이 아닌 다음 서브(sub_2)로 위임됨
        repository.setAccountManuallyExhausted("sub_1", true)
        assertEquals("sub_2", repository.state.value.selectedAccountId)
        assertEquals("sub_2", repository.state.value.representativeAccount?.profile?.id)
    }

    @Test
    fun setExclusiveAccountGroup_emergencyFallback_allowsOtherGroupWhenTargetGroupExhausted() = runBlocking {
        val fakeRemote = MultiProfileGeminiUsageRemoteDataSource {
            GeminiUsageFetchResult(usageState = GeminiUsageState.Loading)
        }
        val fakeLocal = InMemoryMultiUsageLocalDataSource()
        val repository = MultiGeminiUsageRepository(
            remoteDataSource = fakeRemote,
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            autoRefreshOnInit = false
        )

        repository.addAccount(alias = "메인1", email = "main1@gmail.com", accountId = "main_1", group = GeminiAccountGroup.MAIN)
        repository.addAccount(alias = "서브1", email = "sub1@gmail.com", accountId = "sub_1", group = GeminiAccountGroup.SUB)

        // 메인만 사용 ON -> 메인1 소진 시 비상 예외로 서브1 반환
        repository.setExclusiveAccountGroup(GeminiAccountGroup.MAIN)
        assertEquals(GeminiAccountGroup.MAIN, repository.state.value.exclusiveAccountGroup)
        repository.setAccountManuallyExhausted("main_1", true)
        val availableAfterMainExhausted = repository.state.value.availableAccountsSorted()
        assertEquals(1, availableAfterMainExhausted.size)
        assertEquals("sub_1", availableAfterMainExhausted.first().profile.id)

        // 메인1 복구 후 서브만 사용 ON -> 서브1 소진 시 비상 예외로 메인1 반환
        repository.setAccountManuallyExhausted("main_1", false)
        repository.setExclusiveAccountGroup(GeminiAccountGroup.SUB)
        assertEquals(GeminiAccountGroup.SUB, repository.state.value.exclusiveAccountGroup)
        repository.setAccountManuallyExhausted("sub_1", true)
        val availableAfterSubExhausted = repository.state.value.availableAccountsSorted()
        assertEquals(1, availableAfterSubExhausted.size)
        assertEquals("main_1", availableAfterSubExhausted.first().profile.id)
    }

    @Test
    fun refreshStaleAccounts_refreshesOnlyStaleOrExpiredInTargetGroupAndRepresentative() = runBlocking {
        val nowMillis = 1_760_500_000_000L
        val profiles = listOf(
            GeminiAccountProfile(id = "rep", alias = "대표(오래됨)", sortOrder = 0, group = GeminiAccountGroup.MAIN),
            GeminiAccountProfile(id = "main_fresh", alias = "메인(신선)", sortOrder = 1, group = GeminiAccountGroup.MAIN),
            GeminiAccountProfile(id = "main_expired", alias = "메인(만료)", sortOrder = 2, group = GeminiAccountGroup.MAIN),
            GeminiAccountProfile(id = "sub_stale", alias = "서브(오래됨)", sortOrder = 3, group = GeminiAccountGroup.SUB),
            GeminiAccountProfile(id = "main_suspended", alias = "메인(금지)", sortOrder = 4, group = GeminiAccountGroup.MAIN, isSuspended = true)
        )
        val cachedMap = mapOf(
            "rep" to GeminiUsageState.Success(20, "2시간 후", 10, "3일 후", updatedAt = nowMillis - 40_000L),
            "main_fresh" to GeminiUsageState.Success(30, "2시간 후", 20, "3일 후", updatedAt = nowMillis - 10_000L),
            "main_expired" to GeminiUsageState.Success(80, "10분 후", 20, "3일 후", updatedAt = nowMillis - 20 * 60_000L),
            "sub_stale" to GeminiUsageState.Success(10, "2시간 후", 20, "3일 후", updatedAt = nowMillis - 500_000L)
        )
        val fakeLocal = InMemoryMultiUsageLocalDataSource(
            PersistedMultiGeminiUsageSnapshot(
                profiles = profiles,
                cachedUsageByAccountId = cachedMap,
                selectedAccountId = "rep"
            )
        )
        val fetchedIds = mutableListOf<String>()
        val repository = MultiGeminiUsageRepository(
            remoteDataSource = { profile ->
                fetchedIds.add(profile.id)
                GeminiUsageFetchResult(
                    GeminiUsageState.Success(50, "3시간 후", 30, "4일 후", updatedAt = nowMillis)
                )
            },
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            nowProvider = { nowMillis },
            autoRefreshOnInit = false
        )

        repository.refreshStaleAccounts(
            group = GeminiAccountGroup.MAIN,
            includeRepresentative = true,
            representativeMaxAgeMillis = 30_000L,
            groupAccountMaxAgeMillis = 120_000L
        )

        // rep(40s >= 30s)와 main_expired(만료됨)만 조회되고, main_fresh/sub_stale/main_suspended는 제외되어야 함
        assertEquals(listOf("rep", "main_expired"), fetchedIds)
    }

    @Test
    fun refreshAccountIfStale_andTriggerRefreshAllForceMode_behaveAsExpected() = runBlocking {
        var nowMillis = 1_760_500_000_000L
        val profiles = listOf(
            GeminiAccountProfile(id = "acc_1", alias = "계정1", sortOrder = 0),
            GeminiAccountProfile(id = "acc_2", alias = "계정2", sortOrder = 1)
        )
        val cachedMap = mapOf(
            "acc_1" to GeminiUsageState.Success(20, "2시간 후", 10, "3일 후", updatedAt = nowMillis - 10_000L),
            "acc_2" to GeminiUsageState.Success(30, "2시간 후", 20, "3일 후", updatedAt = nowMillis - 10_000L)
        )
        val fetchedIds = mutableListOf<String>()
        val repository = MultiGeminiUsageRepository(
            remoteDataSource = { profile ->
                fetchedIds.add(profile.id)
                GeminiUsageFetchResult(
                    GeminiUsageState.Success(25, "2시간 후", 15, "3일 후", updatedAt = nowMillis)
                )
            },
            localDataSource = InMemoryMultiUsageLocalDataSource(
                PersistedMultiGeminiUsageSnapshot(
                    profiles = profiles,
                    cachedUsageByAccountId = cachedMap,
                    selectedAccountId = "acc_1"
                )
            ),
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            nowProvider = { nowMillis },
            autoRefreshOnInit = false
        )

        // 10초 전 갱신이므로 60초 기준에서는 스킵
        repository.refreshRepresentativeIfStale(maxAgeMillis = 60_000L)
        assertTrue(fetchedIds.isEmpty())

        // 70초 경과 후에는 대표 계정만 재조회
        nowMillis += 70_000L
        repository.refreshRepresentativeIfStale(maxAgeMillis = 60_000L)
        assertEquals(listOf("acc_1"), fetchedIds)

        // 수동 전체 새로고침(triggerRefreshAll 기본값 skipFreshWithinMillis = 0L)은 방금 갱신된 acc_1도 스킵하지 않고 모두 재조회
        fetchedIds.clear()
        repository.triggerRefreshAll()
        assertEquals(listOf("acc_1", "acc_2"), fetchedIds)
    }

    @Test
    fun refreshAll_runsRepresentativeFirstAndBoundsRemainingConcurrency() = runBlocking {
        val inFlight = java.util.concurrent.atomic.AtomicInteger(0)
        val maxObservedConcurrency = java.util.concurrent.atomic.AtomicInteger(0)
        val startedOrder = java.util.Collections.synchronizedList(mutableListOf<String>())

        val fakeRemote = object : MultiProfileGeminiUsageRemoteDataSource {
            override val maxConcurrentFetches: Int = 2

            override suspend fun fetchUsage(profile: GeminiAccountProfile): GeminiUsageFetchResult {
                startedOrder.add(profile.id)
                val active = inFlight.incrementAndGet()
                maxObservedConcurrency.accumulateAndGet(active, ::maxOf)
                try {
                    kotlinx.coroutines.delay(40L)
                } finally {
                    inFlight.decrementAndGet()
                }
                return GeminiUsageFetchResult(
                    usageState = GeminiUsageState.Success(
                        fiveHourPercent = 20,
                        fiveHourResetText = "4시간 후",
                        weeklyPercent = 10,
                        weeklyResetText = "5일 후",
                        updatedAt = 1_760_500_000_000L
                    )
                )
            }
        }

        val profiles = listOf(
            GeminiAccountProfile(id = "rep", alias = "대표", sortOrder = 0, group = GeminiAccountGroup.MAIN),
            GeminiAccountProfile(id = "acc_2", alias = "계정2", sortOrder = 1, group = GeminiAccountGroup.MAIN),
            GeminiAccountProfile(id = "acc_3", alias = "계정3", sortOrder = 2, group = GeminiAccountGroup.MAIN),
            GeminiAccountProfile(id = "acc_4", alias = "계정4", sortOrder = 3, group = GeminiAccountGroup.SUB)
        )
        val fakeLocal = InMemoryMultiUsageLocalDataSource(
            PersistedMultiGeminiUsageSnapshot(
                profiles = profiles,
                selectedAccountId = "rep"
            )
        )
        val repository = MultiGeminiUsageRepository(
            remoteDataSource = fakeRemote,
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Default),
            dispatchers = AppDispatchers(io = Dispatchers.Default, main = Dispatchers.Default),
            autoRefreshOnInit = false
        )
        kotlinx.coroutines.delay(30L)

        val results = repository.refreshAll(skipFreshWithinMillis = 0L)

        assertEquals(4, results.size)
        assertEquals("rep", startedOrder.first())
        assertTrue(maxObservedConcurrency.get() <= 2)
        assertEquals(false, repository.state.value.isRefreshingAll)
        assertTrue(repository.state.value.accounts.none { it.isRefreshing })
    }

    @Test
    fun dismissSwitchRecommendation_persistsSuppressionAndResetsOnManualOrSuspensionRelease() = runBlocking {
        val nowMillis = 1_760_500_000_000L
        val profiles = listOf(
            GeminiAccountProfile(id = "rep", alias = "대표", sortOrder = 0, group = GeminiAccountGroup.MAIN),
            GeminiAccountProfile(id = "cand", alias = "후보", sortOrder = 1, group = GeminiAccountGroup.MAIN)
        )
        val cached = mapOf(
            "rep" to GeminiUsageState.Success(
                fiveHourPercent = 95,
                fiveHourResetText = "20분 후",
                weeklyPercent = 30,
                weeklyResetText = "5일 후",
                updatedAt = nowMillis
            )
        )
        val fakeLocal = InMemoryMultiUsageLocalDataSource(
            PersistedMultiGeminiUsageSnapshot(
                profiles = profiles,
                cachedUsageByAccountId = cached,
                selectedAccountId = "rep"
            )
        )
        val repository = MultiGeminiUsageRepository(
            remoteDataSource = MultiProfileGeminiUsageRemoteDataSource {
                GeminiUsageFetchResult(GeminiUsageState.Loading)
            },
            localDataSource = fakeLocal,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            nowProvider = { nowMillis },
            autoRefreshOnInit = false
        )

        val updated = repository.dismissSwitchRecommendation("rep")
        val expectedUntil = nowMillis + 20 * 60_000L
        assertEquals(expectedUntil, updated?.switchRecommendationDismissedUntilMillis)
        assertEquals(
            expectedUntil,
            fakeLocal.loadSnapshot().profiles.first { it.id == "rep" }.switchRecommendationDismissedUntilMillis
        )

        // 수동 제외 후 복구 시 억제 시각 초기화
        repository.setAccountManuallyExhausted("rep", true)
        repository.setAccountManuallyExhausted("rep", false)
        assertEquals(
            0L,
            repository.state.value.accounts.first { it.profile.id == "rep" }.profile.switchRecommendationDismissedUntilMillis
        )

        // 다시 억제 후 사용 금지 해제 시 억제 시각 초기화
        repository.dismissSwitchRecommendation("rep")
        repository.setAccountSuspended("rep", true, "테스트")
        repository.setAccountSuspended("rep", false, "")
        assertEquals(
            0L,
            repository.state.value.accounts.first { it.profile.id == "rep" }.profile.switchRecommendationDismissedUntilMillis
        )
    }

    private class InMemoryMultiUsageLocalDataSource(
        initial: PersistedMultiGeminiUsageSnapshot = PersistedMultiGeminiUsageSnapshot()
    ) : MultiGeminiUsageLocalDataSource {
        private var snapshot: PersistedMultiGeminiUsageSnapshot = initial

        override suspend fun loadSnapshot(): PersistedMultiGeminiUsageSnapshot = snapshot

        override suspend fun saveProfiles(
            profiles: List<GeminiAccountProfile>,
            selectedAccountId: String?
        ) {
            snapshot = snapshot.copy(
                profiles = profiles,
                selectedAccountId = selectedAccountId
            )
        }

        override suspend fun saveAccountSuccess(accountId: String, state: GeminiUsageState.Success) {
            val map = snapshot.cachedUsageByAccountId.toMutableMap()
            map[accountId] = state
            snapshot = snapshot.copy(cachedUsageByAccountId = map)
        }

        override suspend fun removeAccountData(accountId: String) {
            val map = snapshot.cachedUsageByAccountId.toMutableMap()
            map.remove(accountId)
            val remaining = snapshot.profiles.filterNot { it.id == accountId }
            snapshot = snapshot.copy(
                profiles = remaining,
                cachedUsageByAccountId = map
            )
        }

        override suspend fun saveSelectedAccountId(accountId: String?) {
            snapshot = snapshot.copy(selectedAccountId = accountId)
        }

        override suspend fun saveExclusiveAccountGroup(group: GeminiAccountGroup?) {
            snapshot = snapshot.copy(exclusiveAccountGroup = group)
        }
    }
}
