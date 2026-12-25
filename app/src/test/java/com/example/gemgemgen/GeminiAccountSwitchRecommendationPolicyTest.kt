// 역할: 메인 요약 바 추천 계정 전환 정책의 모드 범위, 대표 트리거 조건, 5시간 70% 미만 필터, 정렬 우선순위, 그룹 전용 모드 및 비상 타 그룹 폴백/대표 스냅백 방지, 무캐시·캐시 상태 표기, 5시간 초기화 시점까지의 임시 닫기(✕) 억제 및 전환 중 캡슐 유지 규칙을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.usage.domain.GeminiAccountGroup
import com.example.gemgemgen.usage.domain.GeminiAccountProfile
import com.example.gemgemgen.usage.domain.GeminiAccountSwitchRecommendationPolicy
import com.example.gemgemgen.usage.domain.GeminiAccountUsageEntry
import com.example.gemgemgen.usage.domain.GeminiUsageParser
import com.example.gemgemgen.usage.domain.GeminiUsageState
import com.example.gemgemgen.usage.domain.MultiGeminiUsageState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiAccountSwitchRecommendationPolicyTest {
    private val baseNow = System.currentTimeMillis()

    @Test
    fun resolveRecommendation_respectsSupportedModeAndRepresentativeTriggers() {
        val repWarning = accountEntry(
            id = "rep",
            alias = "대표",
            fiveHour = 90,
            fiveHourReset = "1시간 후"
        )
        val candidate = accountEntry(
            id = "cand",
            alias = "여유",
            sortOrder = 1,
            fiveHour = 20,
            fiveHourReset = "2시간 후"
        )
        val warningState = MultiGeminiUsageState(
            accounts = listOf(repWarning, candidate),
            selectedAccountId = "rep",
            isInitialized = true
        )

        // 수신(RECEIVER) 등 미지원 모드에서는 항상 숨김
        assertNull(
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                multiUsageState = warningState,
                isSupportedMode = false,
                nowMillis = baseNow
            )
        )
        // 지원 모드(SENDER/NORMAL)에서 5시간 90% 이상이면 노출
        assertEquals(
            "cand",
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                multiUsageState = warningState,
                isSupportedMode = true,
                nowMillis = baseNow
            )?.entry?.profile?.id
        )

        // 5시간 89% (주의)에서는 숨김
        val rep89 = accountEntry(id = "rep", alias = "대표", fiveHour = 89, fiveHourReset = "1시간 후")
        assertNull(
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                multiUsageState = warningState.copy(accounts = listOf(rep89, candidate)),
                isSupportedMode = true,
                nowMillis = baseNow
            )
        )

        // 주간만 99%이고 5시간이 50%이면 숨김
        val repWeekly99Only = accountEntry(
            id = "rep",
            alias = "대표",
            fiveHour = 50,
            weekly = 99,
            fiveHourReset = "1시간 후"
        )
        assertNull(
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                multiUsageState = warningState.copy(accounts = listOf(repWeekly99Only, candidate)),
                isSupportedMode = true,
                nowMillis = baseNow
            )
        )

        // 5시간 100%, 주간 100%, 수동 제외, 사용 금지 모두 노출
        val triggerReps = listOf(
            accountEntry(id = "rep", alias = "대표", fiveHour = 100, fiveHourReset = "1시간 후"),
            accountEntry(id = "rep", alias = "대표", fiveHour = 10, weekly = 100, fiveHourReset = "1시간 후"),
            accountEntry(
                id = "rep",
                alias = "대표",
                fiveHour = 10,
                fiveHourReset = "1시간 후",
                manualExhaustedUntil = baseNow + 3_600_000L
            ),
            accountEntry(
                id = "rep",
                alias = "대표",
                fiveHour = 10,
                fiveHourReset = "1시간 후",
                isSuspended = true
            )
        )
        for (triggerRep in triggerReps) {
            assertEquals(
                "cand",
                GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                    multiUsageState = warningState.copy(accounts = listOf(triggerRep, candidate)),
                    isSupportedMode = true,
                    nowMillis = baseNow
                )?.entry?.profile?.id
            )
        }

        // 등록된 계정이 없으면 숨김
        assertNull(
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                multiUsageState = MultiGeminiUsageState(isInitialized = true),
                isSupportedMode = true,
                nowMillis = baseNow
            )
        )

        // 시간이 지나 5시간 초기화가 도래하면 자동 보정(0%)되어 추천 캡슐 숨김
        val expiredNow = baseNow + 2 * 3_600_000L
        assertNull(
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                multiUsageState = warningState,
                isSupportedMode = true,
                nowMillis = expiredNow
            )
        )
    }

    @Test
    fun resolveRecommendation_filtersFiveHourBelow70AllowsWeekly99AndFollowsModalSortOrder() {
        val rep = accountEntry(id = "rep", alias = "대표", fiveHour = 95, fiveHourReset = "1시간 후")
        val fiveHour70 = accountEntry(id = "c70", alias = "주의70", sortOrder = 1, fiveHour = 70, fiveHourReset = "10분 후")
        val fiveHour89 = accountEntry(id = "c89", alias = "주의89", sortOrder = 2, fiveHour = 89, fiveHourReset = "5분 후")
        val weeklyExhausted = accountEntry(id = "cw100", alias = "주간소진", sortOrder = 3, fiveHour = 0, weekly = 100, fiveHourReset = "5분 후")
        val manualOut = accountEntry(id = "cm", alias = "수동제외", sortOrder = 4, fiveHour = 0, fiveHourReset = "5분 후", manualExhaustedUntil = baseNow + 3_600_000L)
        val suspended = accountEntry(id = "cs", alias = "금지", sortOrder = 5, fiveHour = 0, fiveHourReset = "5분 후", isSuspended = true)
        val weekly99Unstarted = accountEntry(id = "cu99", alias = "미시작99", sortOrder = 6, fiveHour = 0, weekly = 99, fiveHourReset = "5시간 주기")
        val weekly20Unstarted = accountEntry(id = "cu20", alias = "미시작20", sortOrder = 7, fiveHour = 0, weekly = 20, fiveHourReset = "5시간 주기")
        val timerLater = accountEntry(id = "ct_later", alias = "타이머2h", sortOrder = 8, fiveHour = 69, weekly = 99, fiveHourReset = "2시간 후")
        val timerSooner = accountEntry(id = "ct_soon", alias = "타이머30m", sortOrder = 9, fiveHour = 69, weekly = 99, fiveHourReset = "30분 후")

        val stateAll = MultiGeminiUsageState(
            accounts = listOf(rep, fiveHour70, fiveHour89, weeklyExhausted, manualOut, suspended, weekly99Unstarted, weekly20Unstarted, timerLater, timerSooner),
            selectedAccountId = "rep",
            isInitialized = true
        )
        // 타이머 임박 1순위 (5시간 69% + 주간 99% 허용)
        val firstPick = GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(stateAll, true, baseNow)
        assertEquals("ct_soon", firstPick?.entry?.profile?.id)
        assertEquals("69%", firstPick?.shortStatusText)

        // 타이머 계정이 없으면 미시작 중 주간 사용률 낮은 순
        val stateNoTimer = MultiGeminiUsageState(
            accounts = listOf(rep, fiveHour70, fiveHour89, weeklyExhausted, manualOut, suspended, weekly99Unstarted, weekly20Unstarted),
            selectedAccountId = "rep",
            isInitialized = true
        )
        assertEquals(
            "cu20",
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(stateNoTimer, true, baseNow)?.entry?.profile?.id
        )

        // 주간 99%만 남아도 5시간 70% 미만이면 후보로 추천
        val stateOnlyWeekly99 = MultiGeminiUsageState(
            accounts = listOf(rep, fiveHour70, fiveHour89, weekly99Unstarted),
            selectedAccountId = "rep",
            isInitialized = true
        )
        assertEquals(
            "cu99",
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(stateOnlyWeekly99, true, baseNow)?.entry?.profile?.id
        )

        // 70% 이상/소진만 남으면 추천 숨김
        val stateNoEligible = MultiGeminiUsageState(
            accounts = listOf(rep, fiveHour70, fiveHour89, weeklyExhausted, manualOut, suspended),
            selectedAccountId = "rep",
            isInitialized = true
        )
        assertNull(
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(stateNoEligible, true, baseNow)
        )
    }

    @Test
    fun resolveRecommendation_respectsExclusiveGroupFallbackAndPreventsRepresentativeSnapBack() {
        val mainRep = accountEntry(id = "m1", alias = "메인1", sortOrder = 0, group = GeminiAccountGroup.MAIN, fiveHour = 95, fiveHourReset = "1시간 후")
        val mainHealthy = accountEntry(id = "m2", alias = "메인2", sortOrder = 1, group = GeminiAccountGroup.MAIN, fiveHour = 40, fiveHourReset = "2시간 후")
        val subHealthy = accountEntry(id = "s1", alias = "서브1", sortOrder = 2, group = GeminiAccountGroup.SUB, fiveHour = 10, fiveHourReset = "10분 후")

        // 메인 전용 모드에서 메인에 여유 후보가 있으면 메인 우선
        val stateWithMainCandidate = MultiGeminiUsageState(
            accounts = listOf(mainRep, mainHealthy, subHealthy),
            selectedAccountId = "m1",
            exclusiveAccountGroup = GeminiAccountGroup.MAIN,
            isInitialized = true
        )
        val primaryPick = GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(stateWithMainCandidate, true, baseNow)
        assertEquals("m2", primaryPick?.entry?.profile?.id)
        assertEquals(false, primaryPick?.isFallbackOtherGroup)

        // 메인에 70% 미만 후보가 전혀 없을 때만 비상 타 그룹(서브) 폴백
        val mainCaution = accountEntry(id = "m2", alias = "메인2", sortOrder = 1, group = GeminiAccountGroup.MAIN, fiveHour = 75, fiveHourReset = "2시간 후")
        val stateEmergencyFallback = MultiGeminiUsageState(
            accounts = listOf(mainRep, mainCaution, subHealthy),
            selectedAccountId = "m1",
            exclusiveAccountGroup = GeminiAccountGroup.MAIN,
            isInitialized = true
        )
        val fallbackPick = GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(stateEmergencyFallback, true, baseNow)
        assertEquals("s1", fallbackPick?.entry?.profile?.id)
        assertEquals(true, fallbackPick?.isFallbackOtherGroup)

        // 비상 폴백으로 서브 계정(s1)을 대표로 전환한 뒤, 메인에 75%/95% 계정이 남아 있어도 대표가 메인으로 되돌아가지 않음
        val afterFallbackSwitch = stateEmergencyFallback.copy(selectedAccountId = "s1")
        assertEquals("s1", afterFallbackSwitch.representativeAccount?.profile?.id)
    }

    @Test
    fun resolveRecommendation_handlesCachedAndUncachedAuthErrorLoadingStates() {
        val rep = accountEntry(id = "rep", alias = "대표", fiveHour = 95, fiveHourReset = "1시간 후")
        val authWithHighCache = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "auth_hi", alias = "인증높음", sortOrder = 1),
            usageState = GeminiUsageState.AuthRequired,
            cachedSuccess = success(fiveHour = 80, resetText = "1시간 후")
        )
        val authWithLowCache = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "auth_lo", alias = "인증낮음", sortOrder = 2),
            usageState = GeminiUsageState.AuthRequired,
            cachedSuccess = success(fiveHour = 35, resetText = "1시간 후")
        )
        val stateWithCache = MultiGeminiUsageState(
            accounts = listOf(rep, authWithHighCache, authWithLowCache),
            selectedAccountId = "rep",
            isInitialized = true
        )
        val lowCachePick = GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(stateWithCache, true, baseNow)
        assertEquals("auth_lo", lowCachePick?.entry?.profile?.id)
        assertEquals("35%", lowCachePick?.shortStatusText)

        // 캐시 높은 인증 필요 계정만 있으면 70% 필터에 걸려 제외
        assertNull(
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                stateWithCache.copy(accounts = listOf(rep, authWithHighCache)),
                true,
                baseNow
            )
        )

        // 캐시 없는 AuthRequired / Error / Loading 계정은 포함되고 짧은 문구로 표시
        val authNoCache = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "auth_none", alias = "인증없음", sortOrder = 1),
            usageState = GeminiUsageState.AuthRequired
        )
        val errorNoCache = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "err_none", alias = "오류없음", sortOrder = 2),
            usageState = GeminiUsageState.Error("timeout")
        )
        val loadingNoCache = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "load_none", alias = "미조회", sortOrder = 3),
            usageState = GeminiUsageState.Loading
        )

        assertEquals(
            "로그인",
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                MultiGeminiUsageState(listOf(rep, authNoCache), selectedAccountId = "rep", isInitialized = true),
                true,
                baseNow
            )?.shortStatusText
        )
        assertEquals(
            "오류",
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                MultiGeminiUsageState(listOf(rep, errorNoCache), selectedAccountId = "rep", isInitialized = true),
                true,
                baseNow
            )?.shortStatusText
        )
        assertEquals(
            "미조회",
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                MultiGeminiUsageState(listOf(rep, loadingNoCache), selectedAccountId = "rep", isInitialized = true),
                true,
                baseNow
            )?.shortStatusText
        )
    }

    @Test
    fun dismissSuppression_persistsUntilFiveHourResetAndKeepsSwitchingCapsuleVisible() {
        val rep = accountEntry(id = "rep", alias = "대표", fiveHour = 92, fiveHourReset = "20분 후")
        val cand = accountEntry(id = "cand", alias = "후보", sortOrder = 1, fiveHour = 15, fiveHourReset = "2시간 후")
        val dismissUntil = GeminiAccountSwitchRecommendationPolicy.computeDismissUntilMillis(rep, baseNow)
        assertEquals(baseNow + 20 * 60_000L, dismissUntil)

        val dismissedRep = rep.copy(
            profile = rep.profile.copy(switchRecommendationDismissedUntilMillis = dismissUntil),
            // 경고(92%) -> 소진(100%) 악화되어도 초기화 전까지 숨김 유지
            usageState = success(fiveHour = 100, resetText = "20분 후"),
            cachedSuccess = success(fiveHour = 100, resetText = "20분 후")
        )
        val dismissedState = MultiGeminiUsageState(
            accounts = listOf(dismissedRep, cand),
            selectedAccountId = "rep",
            isInitialized = true
        )
        // 19분 후: 여전히 억제
        assertNull(
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                dismissedState,
                true,
                baseNow + 19 * 60_000L
            )
        )
        // 다른 대표 계정이 경고 상태이면 정상 노출
        val otherRep = accountEntry(id = "rep2", alias = "대표2", sortOrder = 2, fiveHour = 95, fiveHourReset = "1시간 후")
        assertEquals(
            "cand",
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                MultiGeminiUsageState(listOf(dismissedRep, cand, otherRep), selectedAccountId = "rep2", isInitialized = true),
                true,
                baseNow + 5 * 60_000L
            )?.entry?.profile?.id
        )

        // 20분 경과 후에는 억제 해제되어, 다시 95%(새 창 또는 갱신) 상태가 되면 노출 가능
        val postResetNow = baseNow + 20 * 60_000L
        assertFalse(dismissedRep.profile.isSwitchRecommendationDismissed(postResetNow))
        val reWarningRep = dismissedRep.copy(
            usageState = success(fiveHour = 95, resetText = "4시간 후", updatedAt = postResetNow),
            cachedSuccess = success(fiveHour = 95, resetText = "4시간 후", updatedAt = postResetNow)
        )
        assertNotNull(
            GeminiAccountSwitchRecommendationPolicy.resolveRecommendation(
                MultiGeminiUsageState(listOf(reWarningRep, cand), selectedAccountId = "rep", isInitialized = true),
                true,
                postResetNow
            )
        )

        // 전환 진행 중이면 대표 상태/닫기 상태와 무관하게 캡슐 유지
        val switchingCandidate = GeminiAccountSwitchRecommendationPolicy.resolveDisplayedCapsuleCandidate(
            multiUsageState = dismissedState,
            isSupportedMode = true,
            switchingRecommendedAccountId = "cand",
            nowMillis = baseNow + 5 * 60_000L
        )
        assertEquals("cand", switchingCandidate?.entry?.profile?.id)

        // 수신 모드에서는 전환 중 ID가 있어도 항상 숨김
        assertNull(
            GeminiAccountSwitchRecommendationPolicy.resolveDisplayedCapsuleCandidate(
                multiUsageState = dismissedState,
                isSupportedMode = false,
                switchingRecommendedAccountId = "cand",
                nowMillis = baseNow
            )
        )

        // 타이머 없는 사용 금지 계정은 5시간 폴백 시각 반환
        val suspendedNoTimer = GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(id = "sus", alias = "금지", isSuspended = true),
            usageState = GeminiUsageState.Loading
        )
        assertEquals(
            baseNow + GeminiUsageParser.FIVE_HOUR_WINDOW_MILLIS,
            GeminiAccountSwitchRecommendationPolicy.computeDismissUntilMillis(suspendedNoTimer, baseNow)
        )
        assertTrue(suspendedNoTimer.profile.copy(switchRecommendationDismissedUntilMillis = baseNow + 1_000L).isSwitchRecommendationDismissed(baseNow))
    }

    private fun success(
        fiveHour: Int,
        weekly: Int = 20,
        resetText: String = "2시간 후",
        updatedAt: Long = baseNow
    ) = GeminiUsageState.Success(
        fiveHourPercent = fiveHour,
        fiveHourResetText = resetText,
        weeklyPercent = weekly,
        weeklyResetText = "5일 후",
        updatedAt = updatedAt
    )

    private fun accountEntry(
        id: String,
        alias: String,
        sortOrder: Int = 0,
        group: GeminiAccountGroup = GeminiAccountGroup.MAIN,
        fiveHour: Int,
        weekly: Int = 20,
        fiveHourReset: String = "2시간 후",
        manualExhaustedUntil: Long = 0L,
        isSuspended: Boolean = false
    ): GeminiAccountUsageEntry {
        val snapshot = success(fiveHour = fiveHour, weekly = weekly, resetText = fiveHourReset)
        return GeminiAccountUsageEntry(
            profile = GeminiAccountProfile(
                id = id,
                alias = alias,
                email = "$id@gmail.com",
                sortOrder = sortOrder,
                group = group,
                manualExhaustedUntilMillis = manualExhaustedUntil,
                isSuspended = isSuspended
            ),
            usageState = snapshot,
            cachedSuccess = snapshot
        )
    }
}
