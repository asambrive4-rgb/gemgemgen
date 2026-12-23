// 역할: 제미나이 사용량 DOM 본문 파싱, 영문·한국어 리셋 시간 계산·만료 시 경고/뱃지 0% 자동 보정, 주간 소진·수동 제외·사용 금지 요약 상태, 다단계 수렴 폴링 정책, 불필요 리소스 차단, 계정 정렬 및 신선도 판별을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.usage.android.MultiProfileGeminiUsageFetcher
import com.example.gemgemgen.usage.domain.GeminiAccountGroup
import com.example.gemgemgen.usage.domain.GeminiAccountProfile
import com.example.gemgemgen.usage.domain.GeminiAccountUsageEntry
import com.example.gemgemgen.usage.domain.GeminiQuotaExhaustionReason
import com.example.gemgemgen.usage.domain.GeminiUsageParser
import com.example.gemgemgen.usage.domain.GeminiUsagePostRunRefreshPolicy
import com.example.gemgemgen.usage.domain.GeminiUsageState
import com.example.gemgemgen.usage.domain.GeminiUsageWarningLevel
import com.example.gemgemgen.usage.domain.MultiGeminiUsageState
import com.example.gemgemgen.usage.domain.PostRunUsageSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiUsageParserTest {

    @Test
    fun parse_koreanRenderedDomText_extractsFiveHourAndWeeklyLimitsAndResetTexts() {
        val bodyText = """
            Google Gemini
            사용량 한도
            5시간 한도
            42% 사용
            2시간 18분 후 초기화
            주간 한도
            78% 사용
            10월 19일 (월) 오전 9:00에 초기화
        """.trimIndent()

        val result = GeminiUsageParser.parse(bodyText = bodyText, updatedAt = 1_760_000_000_000L)

        assertNotNull(result)
        requireNotNull(result)
        assertEquals(42, result.fiveHourPercent)
        assertEquals("2시간 18분 후 초기화", result.fiveHourResetText)
        assertEquals(78, result.weeklyPercent)
        assertEquals("10월 19일 (월) 오전 9:00에 초기화", result.weeklyResetText)
        assertEquals(1_760_000_000_000L, result.updatedAt)
        assertEquals(GeminiUsageWarningLevel.NORMAL, result.fiveHourWarningLevel)
        assertEquals(GeminiUsageWarningLevel.CAUTION, result.weeklyWarningLevel)
        assertEquals(GeminiUsageWarningLevel.CAUTION, result.overallWarningLevel)
    }

    @Test
    fun parse_englishRenderedDomText_extractsPercentagesAndResetPhrases() {
        val bodyText = """
            Gemini usage
            Current limit (5-hour rolling window)
            35% used
            Resets in 3 hr 12 min
            Weekly limit
            92% used
            Resets Mon, Oct 19, 9:00 AM
        """.trimIndent()

        val result = GeminiUsageParser.parse(bodyText = bodyText, updatedAt = 1_760_000_123_000L)

        assertNotNull(result)
        requireNotNull(result)
        assertEquals(35, result.fiveHourPercent)
        assertEquals("Resets in 3 hr 12 min", result.fiveHourResetText)
        assertEquals(92, result.weeklyPercent)
        assertEquals("Resets Mon, Oct 19, 9:00 AM", result.weeklyResetText)
        assertEquals(GeminiUsageWarningLevel.NORMAL, result.fiveHourWarningLevel)
        assertEquals(GeminiUsageWarningLevel.WARNING, result.weeklyWarningLevel)
        assertEquals(GeminiUsageWarningLevel.WARNING, result.overallWarningLevel)
    }

    @Test
    fun parse_compactSlashDateAndRemainingTime_extractsResetStrings() {
        val bodyText = """
            Gemini Pro
            5시간 단기
            74%
            2시간 15분 후
            주간 누적
            91%
            10/19 오전 9시
        """.trimIndent()

        val result = GeminiUsageParser.parse(bodyText = bodyText, updatedAt = 1_760_500_000_000L)

        assertNotNull(result)
        requireNotNull(result)
        assertEquals(74, result.fiveHourPercent)
        assertEquals("2시간 15분 후", result.fiveHourResetText)
        assertEquals(91, result.weeklyPercent)
        assertEquals("10/19 오전 9시", result.weeklyResetText)
        assertEquals(GeminiUsageWarningLevel.CAUTION, result.fiveHourWarningLevel)
        assertEquals(GeminiUsageWarningLevel.WARNING, result.weeklyWarningLevel)
    }

    @Test
    fun parse_whenLessThanTwoPercentagesRendered_returnsNull() {
        val singlePercentDom = """
            Gemini usage
            Loading limits...
            25% used
        """.trimIndent()

        assertFalse(GeminiUsageParser.hasMinimumPercentageTokens(singlePercentDom))
        assertNull(GeminiUsageParser.parse(bodyText = singlePercentDom, updatedAt = 1000L))
    }

    @Test
    fun extractAccountEmail_detectsGoogleEmailInDomText() {
        val domWithEmail = """
            Google 계정: WorkUser.01@gmail.com
            5시간 한도 42%
        """.trimIndent()

        assertEquals("workuser.01@gmail.com", GeminiUsageParser.extractAccountEmail(domWithEmail))
        assertNull(GeminiUsageParser.extractAccountEmail("이메일이 없는 일반 텍스트"))
        assertNull(GeminiUsageParser.extractAccountEmail(null))
    }

    @Test
    fun isAuthRedirectUrl_detectsGoogleAccountsLoginRedirect() {
        assertTrue(
            GeminiUsageParser.isAuthRedirectUrl(
                "https://accounts.google.com/v3/signin/identifier?continue=https://gemini.google.com/usage"
            )
        )
        assertTrue(
            GeminiUsageParser.isAuthRedirectUrl(
                "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fgemini.google.com%2Fusage"
            )
        )
        assertFalse(GeminiUsageParser.isAuthRedirectUrl("https://gemini.google.com/usage"))
        assertFalse(GeminiUsageParser.isAuthRedirectUrl(null))
    }

    @Test
    fun warningLevel_follows70And90PercentThresholds() {
        assertEquals(GeminiUsageWarningLevel.NORMAL, GeminiUsageWarningLevel.fromPercent(0))
        assertEquals(GeminiUsageWarningLevel.NORMAL, GeminiUsageWarningLevel.fromPercent(69))
        assertEquals(GeminiUsageWarningLevel.CAUTION, GeminiUsageWarningLevel.fromPercent(70))
        assertEquals(GeminiUsageWarningLevel.CAUTION, GeminiUsageWarningLevel.fromPercent(89))
        assertEquals(GeminiUsageWarningLevel.WARNING, GeminiUsageWarningLevel.fromPercent(90))
        assertEquals(GeminiUsageWarningLevel.WARNING, GeminiUsageWarningLevel.fromPercent(100))
    }

    @Test
    fun multiGeminiUsageState_formatsRepresentativeSummaryButtonTextAndWarningLevel() {
        val nowMillis = 1_760_000_000_000L
        val emptyState = MultiGeminiUsageState()
        assertEquals("계정 추가 ▾", emptyState.summaryButtonText(nowMillis))
        assertEquals(GeminiUsageWarningLevel.NORMAL, emptyState.summaryWarningLevel(nowMillis))

        val account1 = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_1", alias = "본계정", email = "main@gmail.com", sortOrder = 0),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 42,
                fiveHourResetText = "2시간 15분 후",
                weeklyPercent = 30,
                weeklyResetText = "3일 후 초기화",
                updatedAt = nowMillis
            )
        )
        val account2 = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_2", alias = "작업용 1", email = "work1@gmail.com", sortOrder = 1),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 75,
                fiveHourResetText = "1시간 10분 후",
                weeklyPercent = 50,
                weeklyResetText = "3일 후 초기화",
                updatedAt = nowMillis
            )
        )
        val account3 = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_3", alias = "작업용 2", email = "work2@gmail.com", sortOrder = 2),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 94,
                fiveHourResetText = "25분 후",
                weeklyPercent = 88,
                weeklyResetText = "3일 후 초기화",
                updatedAt = nowMillis
            )
        )

        val stateWithMainSelected = MultiGeminiUsageState(
            accounts = listOf(account1, account2, account3),
            selectedAccountId = "acc_1"
        )
        assertEquals("본계정 42% ▾", stateWithMainSelected.summaryButtonText(nowMillis))
        assertEquals(GeminiUsageWarningLevel.NORMAL, stateWithMainSelected.summaryWarningLevel(nowMillis))

        val stateWithCautionSelected = stateWithMainSelected.copy(selectedAccountId = "acc_2")
        assertEquals("작업용 1 75% ▾", stateWithCautionSelected.summaryButtonText(nowMillis))
        assertEquals(GeminiUsageWarningLevel.CAUTION, stateWithCautionSelected.summaryWarningLevel(nowMillis))

        val stateWithWarningSelected = stateWithMainSelected.copy(selectedAccountId = "acc_3")
        assertEquals("작업용 2 94% ▾", stateWithWarningSelected.summaryButtonText(nowMillis))
        assertEquals(GeminiUsageWarningLevel.WARNING, stateWithWarningSelected.summaryWarningLevel(nowMillis))

        // 주간 누적이 95%이더라도 5시간 한도가 40%이면 summaryWarningLevel은 주간 누적에 영향받지 않고 NORMAL 유지
        val accountHighWeekly = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_hw", alias = "주간높음", email = "hw@gmail.com", sortOrder = 3),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 40,
                fiveHourResetText = "2시간 후",
                weeklyPercent = 95,
                weeklyResetText = "1일 후 초기화",
                updatedAt = nowMillis
            )
        )
        val stateWithHighWeekly = stateWithMainSelected.copy(
            accounts = listOf(accountHighWeekly),
            selectedAccountId = "acc_hw"
        )
        assertEquals(GeminiUsageWarningLevel.NORMAL, stateWithHighWeekly.summaryWarningLevel(nowMillis))
        assertEquals(GeminiUsageWarningLevel.NORMAL, accountHighWeekly.fiveHourWarningLevel(nowMillis))
        assertEquals(GeminiUsageWarningLevel.WARNING, accountHighWeekly.weeklyWarningLevel(nowMillis))
    }

    @Test
    fun sanitizeWebViewUserAgent_andSubresourceBlocker_workAsExpected() {
        val rawUa =
            "Mozilla/5.0 (Linux; Android 14; SM-S711N Build/UP1A.231005.007; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/130.0.6723.106 Mobile Safari/537.36"
        val multiSanitized = MultiProfileGeminiUsageFetcher.sanitizeWebViewUserAgent(rawUa)

        assertFalse(multiSanitized.contains("; wv"))
        assertFalse(multiSanitized.contains("Version/4.0"))
        assertTrue(multiSanitized.contains("Chrome/130.0.6723.106"))

        // 불필요한 폰트·이미지·애널리틱스 요청은 차단하고 문서/스크립트는 허용하는지 검증
        assertTrue(MultiProfileGeminiUsageFetcher.shouldBlockSubresourceRequest("https://fonts.gstatic.com/s/googlesans/v58/font.woff2"))
        assertTrue(MultiProfileGeminiUsageFetcher.shouldBlockSubresourceRequest("https://www.google-analytics.com/collect?v=2"))
        assertTrue(MultiProfileGeminiUsageFetcher.shouldBlockSubresourceRequest("https://lh3.googleusercontent.com/a/avatar.png"))
        assertFalse(MultiProfileGeminiUsageFetcher.shouldBlockSubresourceRequest("https://gemini.google.com/usage"))
        assertFalse(MultiProfileGeminiUsageFetcher.shouldBlockSubresourceRequest("https://www.gstatic.com/_/mss/boq-bard/_/js/main.js"))
    }

    @Test
    fun parse_whenWeeklySectionHasNoResetLine_doesNotDuplicateFiveHourResetText() {
        val bodyText = """
            Gemini 사용량
            5시간 단기 한도
            0% 사용
            오전 8:00에 초기화
            주간 누적 한도
            19% 사용
        """.trimIndent()

        val result = GeminiUsageParser.parse(bodyText = bodyText, updatedAt = 1_760_000_000_000L)

        assertNotNull(result)
        requireNotNull(result)
        assertEquals(0, result.fiveHourPercent)
        assertEquals("오전 8:00에 초기화", result.fiveHourResetText)
        assertEquals(19, result.weeklyPercent)
        assertEquals("주간 주기 자동 초기화", result.weeklyResetText)
    }

    @Test
    fun isCookieMismatchUrl_detectsGoogleCookieMismatchPages() {
        assertTrue(GeminiUsageParser.isCookieMismatchUrl("https://accounts.google.com/CookieMismatch"))
        assertTrue(GeminiUsageParser.isCookieMismatchUrl("https://accounts.google.com/v3/signin/nocookies"))
        assertFalse(GeminiUsageParser.isCookieMismatchUrl("https://gemini.google.com/usage"))
        assertFalse(GeminiUsageParser.isCookieMismatchUrl(null))
    }

    @Test
    fun formatResetHelpers_stripsNoiseAndComputesRemainingDuration() {
        assertEquals("14:00", GeminiUsageParser.formatShortResetTime("오후 2:00에 초기화"))
        assertEquals("10/20/14:00", GeminiUsageParser.formatShortResetTime("10월 20일 오후 2:00에 초기화"))
        assertEquals("5/3/09:05", GeminiUsageParser.formatShortResetTime("5월 3일 오전 9:05에 초기화"))

        // 기준 시각: 2026년 10월 16일 오전 10:00
        val baseCal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.OCTOBER, 16, 10, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMillis = baseCal.timeInMillis

        assertEquals(
            "14:00 (4시간 후)",
            GeminiUsageParser.formatCompactResetWithRemaining("오후 2:00에 초기화", nowMillis)
        )
        assertEquals(
            "10/20/14:00 (4일 4시간 후)",
            GeminiUsageParser.formatCompactResetWithRemaining("10월 20일 오후 2:00에 초기화", nowMillis)
        )
        assertEquals(
            "2시간 15분 후",
            GeminiUsageParser.formatCompactResetWithRemaining("2시간 15분 후", nowMillis)
        )
    }

    @Test
    fun computeRemainingResetMillis_handlesRelativeAndAbsoluteTimes() {
        val baseCal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.OCTOBER, 16, 10, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMillis = baseCal.timeInMillis

        // 1. 기본 문구는 null
        assertNull(GeminiUsageParser.computeRemainingResetMillis("5시간 주기 자동 초기화", nowMillis))
        assertNull(GeminiUsageParser.computeRemainingResetMillis("주간 주기 자동 초기화", nowMillis))

        // 2. 상대 시간 (updatedAt 없음)
        assertEquals(
            (2 * 3600_000L + 18 * 60_000L),
            GeminiUsageParser.computeRemainingResetMillis("2시간 18분 후 초기화", nowMillis)
        )
        assertEquals(
            (3 * 3600_000L + 12 * 60_000L),
            GeminiUsageParser.computeRemainingResetMillis("Resets in 3 hr 12 min", nowMillis)
        )
        assertEquals(
            45 * 60_000L,
            GeminiUsageParser.computeRemainingResetMillis("45 min", nowMillis)
        )

        // 3. 상대 시간 (updatedAt 있음)
        val updatedAt = nowMillis - 18 * 60_000L // 18분 전에 2시간 18분 후라고 조회됨
        assertEquals(
            2 * 3600_000L, // 2시간 남음
            GeminiUsageParser.computeRemainingResetMillis("2시간 18분 후 초기화", nowMillis, updatedAt = updatedAt)
        )

        // 4. 절대 시각 (오후 2:00 = 14:00, 현재 10:00이므로 4시간 후)
        assertEquals(
            4 * 3600_000L,
            GeminiUsageParser.computeRemainingResetMillis("오후 2:00에 초기화", nowMillis)
        )
    }

    @Test
    fun accountsSorting_userScenario_sortsUsableAndExhaustedCorrectly() {
        // 기준 시각: 2026-10-16 12:00
        val baseCal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.OCTOBER, 16, 12, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMillis = baseCal.timeInMillis

        // 계정 1: 4시간 뒤 초기화, 5시간 40%, 주간 20%, sortOrder=0
        val account1 = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_1", alias = "계정 1", email = "acc1@gmail.com", sortOrder = 0),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 40,
                fiveHourResetText = "4시간 후 초기화",
                weeklyPercent = 20,
                weeklyResetText = "3일 후 초기화",
                updatedAt = nowMillis
            )
        )

        // 계정 2: 2시간 뒤 초기화, 5시간 40%, 주간 20%, sortOrder=1
        val account2 = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_2", alias = "계정 2", email = "acc2@gmail.com", sortOrder = 1),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 40,
                fiveHourResetText = "2시간 후 초기화",
                weeklyPercent = 20,
                weeklyResetText = "3일 후 초기화",
                updatedAt = nowMillis
            )
        )

        // 계정 3: 1시간 뒤 5시간 초기화지만, 주간 100% 소진 (3일 뒤 초기화), sortOrder=2
        val account3 = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_3", alias = "계정 3", email = "acc3@gmail.com", sortOrder = 2),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 30,
                fiveHourResetText = "1시간 후 초기화",
                weeklyPercent = 100,
                weeklyResetText = "3일 후 초기화",
                updatedAt = nowMillis
            )
        )

        // 계정 4: 30분 뒤 초기화, 5시간 100% 소진, 주간 30%, sortOrder=3
        val account4 = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_4", alias = "계정 4", email = "acc4@gmail.com", sortOrder = 3),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 100,
                fiveHourResetText = "30분 후 초기화",
                weeklyPercent = 30,
                weeklyResetText = "3일 후 초기화",
                updatedAt = nowMillis
            )
        )

        val state = MultiGeminiUsageState(
            accounts = listOf(account1, account2, account3, account4)
        )

        // 1. 소진 사유 판별 검증
        assertNull(account1.quotaExhaustionReason(nowMillis))
        assertNull(account2.quotaExhaustionReason(nowMillis))
        assertEquals(GeminiQuotaExhaustionReason.WEEKLY_EXHAUSTED, account3.quotaExhaustionReason(nowMillis))
        assertEquals(GeminiQuotaExhaustionReason.FIVE_HOUR_EXHAUSTED, account4.quotaExhaustionReason(nowMillis))

        // 2. 섹션 분리 검증
        val available = state.availableAccountsSorted(nowMillis)
        val exhausted = state.exhaustedAccountsSorted(nowMillis)
        assertEquals(listOf("acc_2", "acc_1"), available.map { it.profile.id })
        assertEquals(listOf("acc_4", "acc_3"), exhausted.map { it.profile.id })

        // 3. 전체 정렬 순서 검증: [계정 2 -> 계정 1 -> 계정 4 -> 계정 3]
        val sorted = state.sortedAccountsForUsage(nowMillis)
        assertEquals(listOf("acc_2", "acc_1", "acc_4", "acc_3"), sorted.map { it.profile.id })
    }

    @Test
    fun accountsSorting_resetImminentOrder_expiredAccountPlacedByNextResetTimeAndUnstartedAtBottom() {
        val baseCal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.OCTOBER, 16, 12, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMillis = baseCal.timeInMillis

        // 계정 0: 미시작 계정 (0%, "5시간 주기 자동 초기화", 주간 10%) - 타이머 없음
        val account0 = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_0", alias = "미시작 계정", email = "acc0@gmail.com", sortOrder = 0),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 0,
                fiveHourResetText = "5시간 주기 자동 초기화",
                weeklyPercent = 10,
                weeklyResetText = "주간 주기 자동 초기화",
                updatedAt = nowMillis
            )
        )

        // 계정 1: 과거 시각 캐시 만료로 0% 리셋된 계정 (과거 10:00 초기화 -> 롤오버 15:00, 3시간 남음)
        val account1 = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_1", alias = "만료 계정", email = "acc1@gmail.com", sortOrder = 1),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 80,
                fiveHourResetText = "오전 10:00에 초기화",
                weeklyPercent = 20,
                weeklyResetText = "주간 주기 자동 초기화",
                updatedAt = nowMillis - 3 * 3600_000L // 3시간 전(09:00) 갱신
            )
        )

        // 계정 2: 1시간 후 초기화되는 계정 (13:00, 1시간 남음)
        val account2 = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_2", alias = "타이머 진행중 1시간 남음", email = "acc2@gmail.com", sortOrder = 2),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 40,
                fiveHourResetText = "1시간 후 초기화",
                weeklyPercent = 5,
                weeklyResetText = "주간 주기 자동 초기화",
                updatedAt = nowMillis
            )
        )

        assertTrue(account0.isFiveHourTimerUnstarted(nowMillis))
        assertTrue(account1.isFiveHourTimerUnstarted(nowMillis))
        assertFalse(account2.isFiveHourTimerUnstarted(nowMillis))
        assertEquals(0, account1.effectiveFiveHourPercent(nowMillis)) // 캐시 만료로 0%

        val state = MultiGeminiUsageState(accounts = listOf(account0, account1, account2))
        val sorted = state.availableAccountsSorted(nowMillis)

        // 옵션 A 검증:
        // 1등: acc_2 (1시간 후 초기화로 가장 임박!)
        // 2등: acc_1 (방금 만료되어 다음 리셋까지 3시간 남아 acc_2보다 뒤에 배치!)
        // 3등: acc_0 (타이머가 없는 순수 미시작 계정은 맨 뒤에 배치!)
        assertEquals(listOf("acc_2", "acc_1", "acc_0"), sorted.map { it.profile.id })
    }

    @Test
    fun accountsSorting_tieBreaking_resolvesByFiveHourPercentThenSortOrder() {
        val baseCal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.OCTOBER, 16, 12, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMillis = baseCal.timeInMillis

        // 둘 다 2시간 후 초기화지만, acc_a는 30%, acc_b는 60%
        val accountA = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_a", alias = "잔여 많은 계정", email = "a@gmail.com", sortOrder = 1),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 30,
                fiveHourResetText = "2시간 후 초기화",
                weeklyPercent = 20,
                weeklyResetText = "주간 주기 자동 초기화",
                updatedAt = nowMillis
            )
        )
        val accountB = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_b", alias = "잔여 적은 계정", email = "b@gmail.com", sortOrder = 0),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 60,
                fiveHourResetText = "2시간 후 초기화",
                weeklyPercent = 20,
                weeklyResetText = "주간 주기 자동 초기화",
                updatedAt = nowMillis
            )
        )

        val state = MultiGeminiUsageState(accounts = listOf(accountB, accountA))
        val sorted = state.availableAccountsSorted(nowMillis)
        // fiveHourPercent가 30%로 더 낮은(잔여량이 많은) accountA가 먼저 와야 함
        assertEquals(listOf("acc_a", "acc_b"), sorted.map { it.profile.id })
    }

    @Test
    fun computeRemainingResetMillis_fiveHourExpiredCacheDoesNotRollOverToNextDay() {
        // 오전 10:30 기준
        val cal1030 = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.OCTOBER, 16, 10, 30, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMillis = cal1030.timeInMillis

        // 오전 8:00에 조회된 "오전 10:00에 초기화" (45% 사용)
        val cal0800 = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.OCTOBER, 16, 8, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val updatedAt = cal0800.timeInMillis

        val remainingWithUpdated = GeminiUsageParser.computeRemainingResetMillis(
            rawText = "오전 10:00에 초기화",
            nowMillis = nowMillis,
            updatedAt = updatedAt,
            isFiveHourWindow = true
        )
        assertNotNull(remainingWithUpdated)
        requireNotNull(remainingWithUpdated)
        assertTrue("8시에 본 10시 초기화는 10:30에 이미 지난 시각이므로 <= 0L이어야 함", remainingWithUpdated <= 0L)

        // updatedAt이 0L이어도 isFiveHourWindow == true이면 내일 10시(23.5시간 후)로 밀리지 않고 <= 0L로 보정되어야 함
        val remainingWithoutUpdated = GeminiUsageParser.computeRemainingResetMillis(
            rawText = "오전 10:00에 초기화",
            nowMillis = nowMillis,
            updatedAt = 0L,
            isFiveHourWindow = true
        )
        assertNotNull(remainingWithoutUpdated)
        requireNotNull(remainingWithoutUpdated)
        assertTrue("updatedAt=0L이어도 5시간 윈도우에서 6시간 초과 미래 시각은 당일 만료(<= 0L)로 보정되어야 함", remainingWithoutUpdated <= 0L)

        // formatCompactResetWithRemaining 검증: "초기화됨" 대신 다음 5시간 주기 시각(15:00) 및 잔여 시간 확인
        assertEquals(
            "15:00 (4시간 30분 후)",
            GeminiUsageParser.formatCompactResetWithRemaining(
                rawText = "오전 10:00에 초기화",
                nowMillis = nowMillis,
                updatedAt = updatedAt,
                isFiveHourWindow = true
            )
        )

        // 주간 주기 만료 시 +7일 다음 주기 시각으로 롤오버 확인 (10/16 10:30 기준 과거 10/12 10:00 -> 10/19 10:00)
        assertEquals(
            "10/19/10:00 (2일 23시간 후)",
            GeminiUsageParser.formatCompactResetWithRemaining(
                rawText = "10월 12일 오전 10:00에 초기화",
                nowMillis = nowMillis,
                updatedAt = updatedAt,
                isFiveHourWindow = false
            )
        )

        // 구체적 시간 정보가 없는 기본 주기 문구는 주기 텍스트 그대로 반환 확인 (선택지 B)
        assertEquals(
            "5시간 주기",
            GeminiUsageParser.formatCompactResetWithRemaining(
                rawText = "5시간 주기 자동 초기화",
                nowMillis = nowMillis,
                isFiveHourWindow = true
            )
        )
        assertEquals(
            "주간 주기",
            GeminiUsageParser.formatCompactResetWithRemaining(
                rawText = "주간 주기 자동 초기화",
                nowMillis = nowMillis,
                isFiveHourWindow = false
            )
        )
    }

    @Test
    fun expiredFiveHourAndWeeklyCaches_resetSummaryWarningBadgeAndCardLevelsToNormal() {
        val nowMillis = 1_760_500_000_000L

        // 1. 5시간 한도가 95%(경고)였으나 초기화 예정 시각("25분 후")이 이미 지난 경우 (1시간 전 갱신)
        val expiredByResetTimeAccount = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_1", alias = "본계정", email = "main@gmail.com", sortOrder = 0),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 95,
                fiveHourResetText = "25분 후 초기화",
                weeklyPercent = 30,
                weeklyResetText = "3일 후 초기화",
                updatedAt = nowMillis - 60 * 60_000L
            )
        )
        val state1 = MultiGeminiUsageState(
            accounts = listOf(expiredByResetTimeAccount),
            selectedAccountId = "acc_1"
        )
        assertTrue(expiredByResetTimeAccount.isFiveHourWindowExpired(nowMillis))
        assertEquals(0, expiredByResetTimeAccount.effectiveFiveHourPercent(nowMillis))
        assertEquals(GeminiUsageWarningLevel.NORMAL, expiredByResetTimeAccount.fiveHourWarningLevel(nowMillis))
        assertEquals(GeminiUsageWarningLevel.NORMAL, expiredByResetTimeAccount.overallWarningLevel(nowMillis))
        assertEquals(GeminiUsageWarningLevel.NORMAL, state1.summaryWarningLevel(nowMillis))
        assertEquals("0%", state1.summaryBadgeText(nowMillis))
        assertEquals("본계정 0% ▾", state1.summaryButtonText(nowMillis))
        assertNull(state1.summaryResetTimeText(nowMillis))

        // 2. 리셋 문구가 기본 문구("5시간 주기 자동 초기화")여도 갱신 후 5시간 이상 경과한 경우 자동 만료
        val expiredByFiveHourElapsedAccount = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_2", alias = "작업용 1", email = "work1@gmail.com", sortOrder = 1),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 98,
                fiveHourResetText = "5시간 주기 자동 초기화",
                weeklyPercent = 96,
                weeklyResetText = "주간 주기 자동 초기화",
                updatedAt = nowMillis - GeminiUsageParser.WEEKLY_WINDOW_MILLIS - 1_000L
            )
        )
        val state2 = MultiGeminiUsageState(
            accounts = listOf(expiredByFiveHourElapsedAccount),
            selectedAccountId = "acc_2"
        )
        assertTrue(expiredByFiveHourElapsedAccount.isFiveHourWindowExpired(nowMillis))
        assertTrue(expiredByFiveHourElapsedAccount.isWeeklyWindowExpired(nowMillis))
        assertEquals(0, expiredByFiveHourElapsedAccount.effectiveFiveHourPercent(nowMillis))
        assertEquals(0, expiredByFiveHourElapsedAccount.effectiveWeeklyPercent(nowMillis))
        assertEquals(GeminiUsageWarningLevel.NORMAL, expiredByFiveHourElapsedAccount.overallWarningLevel(nowMillis))
        assertEquals(GeminiUsageWarningLevel.NORMAL, state2.summaryWarningLevel(nowMillis))
        assertEquals("0%", state2.summaryBadgeText(nowMillis))
        assertNull(expiredByFiveHourElapsedAccount.quotaExhaustionReason(nowMillis))
    }

    @Test
    fun parseTargetTime_englishAmPmAndMonthFormats_formatsAndExpiresCorrectly() {
        assertEquals("14:00", GeminiUsageParser.formatShortResetTime("Resets at 2:00 PM"))
        assertEquals("14:00", GeminiUsageParser.formatShortResetTime("Resets at 2 PM"))
        assertEquals("12:00", GeminiUsageParser.formatShortResetTime("12:00 PM"))
        assertEquals("00:00", GeminiUsageParser.formatShortResetTime("12:00 AM"))
        assertEquals("10/19/09:00", GeminiUsageParser.formatShortResetTime("Resets Mon, Oct 19, 9:00 AM"))
        assertEquals("10/19/14:00", GeminiUsageParser.formatShortResetTime("Oct 19, 14:00"))

        val cal1500 = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.OCTOBER, 16, 15, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val cal1100 = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.OCTOBER, 16, 11, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val remainingPast = GeminiUsageParser.computeRemainingResetMillis(
            rawText = "Resets at 2:00 PM",
            nowMillis = cal1500.timeInMillis,
            updatedAt = cal1100.timeInMillis,
            isFiveHourWindow = true
        )
        assertNotNull(remainingPast)
        assertTrue("11시에 조회한 2:00 PM 초기화는 15:00 기준 이미 만료(<= 0)여야 함", remainingPast!! <= 0L)

        val remainingOct19 = GeminiUsageParser.computeRemainingResetMillis(
            rawText = "Resets Mon, Oct 19, 9:00 AM",
            nowMillis = cal1500.timeInMillis,
            updatedAt = cal1100.timeInMillis,
            isFiveHourWindow = false
        )
        assertNotNull(remainingOct19)
        assertTrue(remainingOct19!! > 2L * 24L * 3600_000L)
    }

    @Test
    fun summaryBadgeAndWarning_reflectsWeeklyExhaustedManualExhaustedAndSuspended() {
        val nowMillis = 1_760_000_000_000L
        val weeklyExhausted = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_w", alias = "주간소진", sortOrder = 0),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 25,
                fiveHourResetText = "2시간 후",
                weeklyPercent = 100,
                weeklyResetText = "10월 19일 오전 9:00에 초기화",
                updatedAt = nowMillis
            )
        )
        val weeklyState = MultiGeminiUsageState(accounts = listOf(weeklyExhausted), selectedAccountId = "acc_w")
        assertEquals("주간 100%", weeklyState.summaryBadgeText(nowMillis))
        assertEquals(GeminiUsageWarningLevel.WARNING, weeklyState.summaryWarningLevel(nowMillis))
        assertEquals("10/19/09:00", weeklyState.summaryResetTimeText(nowMillis))

        val manualExhausted = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(
                id = "acc_m",
                alias = "수동제외",
                sortOrder = 0,
                manualExhaustedUntilMillis = nowMillis + 3600_000L
            ),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 70,
                fiveHourResetText = "2시간 후",
                weeklyPercent = 50,
                weeklyResetText = "3일 후",
                updatedAt = nowMillis
            )
        )
        val manualState = MultiGeminiUsageState(accounts = listOf(manualExhausted), selectedAccountId = "acc_m")
        assertEquals("수동 제외", manualState.summaryBadgeText(nowMillis))
        assertEquals(GeminiUsageWarningLevel.WARNING, manualState.summaryWarningLevel(nowMillis))

        val suspended = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "acc_s", alias = "금지", sortOrder = 0, isSuspended = true),
            usageState = GeminiUsageState.Success(
                fiveHourPercent = 10,
                fiveHourResetText = "2시간 후",
                weeklyPercent = 20,
                weeklyResetText = "3일 후",
                updatedAt = nowMillis
            )
        )
        val suspendedState = MultiGeminiUsageState(accounts = listOf(suspended), selectedAccountId = "acc_s")
        assertEquals("사용 금지", suspendedState.summaryBadgeText(nowMillis))
        assertEquals(GeminiUsageWarningLevel.WARNING, suspendedState.summaryWarningLevel(nowMillis))
        assertNull(suspendedState.summaryResetTimeText(nowMillis))
    }

    @Test
    fun accountsSectionSeparation_separatesAvailableExhaustedAndSuspended_andExcludesSuspendedFromActiveCounts() {
        val nowMillis = 1_760_000_000_000L
        val available = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "main_avail", alias = "메인가능", sortOrder = 0, group = GeminiAccountGroup.MAIN),
            usageState = GeminiUsageState.Success(20, "2시간 후", 30, "3일 후", nowMillis)
        )
        val fiveHourExhausted = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "main_5h", alias = "메인5시간소진", sortOrder = 1, group = GeminiAccountGroup.MAIN),
            usageState = GeminiUsageState.Success(100, "1시간 후", 40, "3일 후", nowMillis)
        )
        val manualExhausted = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(
                id = "main_manual",
                alias = "메인수동제외",
                sortOrder = 2,
                group = GeminiAccountGroup.MAIN,
                manualExhaustedUntilMillis = nowMillis + 3600_000L
            ),
            usageState = GeminiUsageState.Success(50, "2시간 후", 20, "3일 후", nowMillis)
        )
        val suspendedMain = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(
                id = "main_suspended",
                alias = "메인금지",
                sortOrder = 3,
                group = GeminiAccountGroup.MAIN,
                isSuspended = true
            ),
            usageState = GeminiUsageState.Success(10, "2시간 후", 10, "3일 후", nowMillis)
        )
        val suspendedSubOnly = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(
                id = "sub_suspended",
                alias = "서브금지",
                sortOrder = 4,
                group = GeminiAccountGroup.SUB,
                isSuspended = true
            ),
            usageState = GeminiUsageState.Success(0, "5시간 주기", 0, "주간 주기", nowMillis)
        )

        val state = MultiGeminiUsageState(
            accounts = listOf(suspendedMain, manualExhausted, fiveHourExhausted, available, suspendedSubOnly)
        )

        // 1. 3단 섹션 분리 검증 (메인 그룹)
        assertEquals(
            listOf("main_avail"),
            state.availableAccountsSorted(GeminiAccountGroup.MAIN, nowMillis).map { it.profile.id }
        )
        assertEquals(
            listOf("main_5h", "main_manual"),
            state.exhaustedAccountsSorted(GeminiAccountGroup.MAIN, nowMillis).map { it.profile.id }
        )
        assertEquals(
            listOf("main_suspended"),
            state.suspendedAccountsSorted(GeminiAccountGroup.MAIN).map { it.profile.id }
        )

        // 2. 전체 정렬 순서: 사용 가능 -> 사용 불가 -> 사용 금지
        assertEquals(
            listOf("main_avail", "main_5h", "main_manual", "main_suspended"),
            state.sortedAccountsForUsage(GeminiAccountGroup.MAIN, nowMillis).map { it.profile.id }
        )

        // 3. 활성 카운트에서 사용 금지 계정 제외 (총 카운트/빈 상태 판별은 유지)
        assertEquals(5, state.accountCount)
        assertEquals(4, state.mainAccountCount)
        assertEquals(1, state.subAccountCount)
        assertEquals(3, state.activeAccountCount)
        assertEquals(3, state.activeMainAccountCount)
        assertEquals(0, state.activeSubAccountCount)
        assertEquals(3, state.activeAccountCountForGroup(GeminiAccountGroup.MAIN))
        assertEquals(0, state.activeAccountCountForGroup(GeminiAccountGroup.SUB))
        assertFalse(state.isGroupEmpty(GeminiAccountGroup.SUB))
    }

    @Test
    fun postRunRefreshPolicy_handlesEarlyStopErrorRetryAndAuthRequired() {
        val baseline = PostRunUsageSnapshot(fiveHourPercent = 50, weeklyPercent = 40)
        // 1차(0번)에서 100% 도달 시 즉시 종료
        assertTrue(
            GeminiUsagePostRunRefreshPolicy.shouldStopAfterAttempt(
                attemptIndex = 0,
                totalAttempts = 3,
                baseline = baseline,
                previousSuccess = null,
                result = GeminiUsageState.Success(100, "2시간 후", 45, "3일 후", 1000L)
            )
        )
        // 1차(0번)에서 Error 발생 시 다음 회차 재시도를 위해 계속 진행
        assertFalse(
            GeminiUsagePostRunRefreshPolicy.shouldStopAfterAttempt(
                attemptIndex = 0,
                totalAttempts = 3,
                baseline = baseline,
                previousSuccess = null,
                result = GeminiUsageState.Error("일시 오류")
            )
        )
        // AuthRequired 시 즉시 종료
        assertTrue(
            GeminiUsagePostRunRefreshPolicy.shouldStopAfterAttempt(
                attemptIndex = 0,
                totalAttempts = 3,
                baseline = baseline,
                previousSuccess = null,
                result = GeminiUsageState.AuthRequired
            )
        )
        // 1차 80%(상승) -> 2차 80%(동일 수렴) 시 조기 종료
        val firstSuccess = PostRunUsageSnapshot(fiveHourPercent = 80, weeklyPercent = 45)
        assertTrue(
            GeminiUsagePostRunRefreshPolicy.shouldStopAfterAttempt(
                attemptIndex = 1,
                totalAttempts = 3,
                baseline = baseline,
                previousSuccess = firstSuccess,
                result = GeminiUsageState.Success(80, "2시간 후", 45, "3일 후", 2000L)
            )
        )
        // 1차 50%(아직 미반영) -> 2차 50%(여전히 미반영) 시에는 3차까지 계속 확인
        val unchangedFirst = PostRunUsageSnapshot(fiveHourPercent = 50, weeklyPercent = 40)
        assertFalse(
            GeminiUsagePostRunRefreshPolicy.shouldStopAfterAttempt(
                attemptIndex = 1,
                totalAttempts = 3,
                baseline = baseline,
                previousSuccess = unchangedFirst,
                result = GeminiUsageState.Success(50, "2시간 후", 40, "3일 후", 2000L)
            )
        )
    }

    @Test
    fun needsBackgroundRefresh_checksFreshnessErrorsExpiryAuthAndSuspension() {
        val nowMillis = 1_760_500_000_000L
        val fresh = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "a", alias = "A"),
            usageState = GeminiUsageState.Success(30, "2시간 후", 40, "3일 후", updatedAt = nowMillis - 10_000L)
        )
        assertFalse(fresh.needsBackgroundRefresh(nowMillis, maxAgeMillis = 30_000L))
        assertTrue(fresh.needsBackgroundRefresh(nowMillis, maxAgeMillis = 5_000L))

        val errorWithCache = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "b", alias = "B"),
            usageState = GeminiUsageState.Error("timeout"),
            cachedSuccess = GeminiUsageState.Success(30, "2시간 후", 40, "3일 후", updatedAt = nowMillis)
        )
        assertTrue(errorWithCache.needsBackgroundRefresh(nowMillis, maxAgeMillis = 60_000L))

        val authReq = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "c", alias = "C"),
            usageState = GeminiUsageState.AuthRequired
        )
        assertFalse(authReq.needsBackgroundRefresh(nowMillis, maxAgeMillis = 0L))

        val suspended = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "d", alias = "D", isSuspended = true),
            usageState = GeminiUsageState.Loading
        )
        assertFalse(suspended.needsBackgroundRefresh(nowMillis, maxAgeMillis = 0L))
    }

    @Test
    fun authUrlClassification_distinguishesSilentRefreshFromInteractiveSignIn() {
        val checkCookieUrl = "https://accounts.google.com/CheckCookie"
        val rotateCookiesUrl = "https://accounts.google.com/RotateCookiesPage"
        val passiveLoginUrl = "${GeminiUsageParser.LOGIN_URL}&passive=true"
        val interactiveIdentifierUrl = "https://accounts.google.com/v3/signin/identifier"
        val interactiveChallengeUrl = "https://accounts.google.com/v3/signin/challenge/pwd"
        val accountChooserUrl = "https://accounts.google.com/v3/signin/accountchooser"

        assertTrue(GeminiUsageParser.isSilentAuthRefreshUrl(checkCookieUrl))
        assertTrue(GeminiUsageParser.isSilentAuthRefreshUrl(rotateCookiesUrl))
        assertTrue(GeminiUsageParser.isSilentAuthRefreshUrl(passiveLoginUrl))
        assertFalse(GeminiUsageParser.isInteractiveSignInUrl(checkCookieUrl))
        assertFalse(GeminiUsageParser.isInteractiveSignInUrl(passiveLoginUrl))

        assertTrue(GeminiUsageParser.isInteractiveSignInUrl(interactiveIdentifierUrl))
        assertTrue(GeminiUsageParser.isInteractiveSignInUrl(interactiveChallengeUrl))
        assertTrue(GeminiUsageParser.isInteractiveSignInUrl(accountChooserUrl))
        assertFalse(GeminiUsageParser.isInteractiveSignInUrl(GeminiUsageParser.USAGE_URL))
    }
}
