// 역할: 제미나이 자동화 종료 후 서버 사용량 반영 지연을 추적하기 위한 다단계 수렴 새로고침 지연 시간과 조기 종료 판별 규칙을 정의합니다.
package com.example.gemgemgen.usage.domain

/**
 * 자동화 실행 전후 비교용 사용량 스냅샷(만료 보정 후 5시간·주간 퍼센트).
 */
data class PostRunUsageSnapshot(
    val fiveHourPercent: Int,
    val weeklyPercent: Int
) {
    fun hasIncreasedFrom(baseline: PostRunUsageSnapshot): Boolean =
        fiveHourPercent > baseline.fiveHourPercent || weeklyPercent > baseline.weeklyPercent
}

/**
 * 자동화 완료 후 서버 반영 지연(15~60초)을 안전하게 추적하기 위한 다단계 수렴 새로고침 정책.
 */
object GeminiUsagePostRunRefreshPolicy {
    const val DEFAULT_INITIAL_DELAY_MS = 8_000L
    val DEFAULT_FOLLOW_UP_DELAYS_MS: List<Long> = listOf(20_000L, 30_000L)
    const val RECENT_MANUAL_REFRESH_REUSE_WINDOW_MS = 5_000L

    fun captureBaseline(
        entry: GeminiAccountUsageEntry?,
        nowMillis: Long
    ): PostRunUsageSnapshot? {
        if (entry?.displayedSuccess == null) return null
        return PostRunUsageSnapshot(
            fiveHourPercent = entry.effectiveFiveHourPercent(nowMillis),
            weeklyPercent = entry.effectiveWeeklyPercent(nowMillis)
        )
    }

    /**
     * 자동화 후 다단계 새로고침의 특정 회차([attemptIndex]: 0=1차, 1=2차, 2=3차) 결과를 보고
     * 추가 추적 조회를 중단(조기 종료)할지 판별합니다.
     */
    fun shouldStopAfterAttempt(
        attemptIndex: Int,
        totalAttempts: Int,
        baseline: PostRunUsageSnapshot?,
        previousSuccess: PostRunUsageSnapshot?,
        result: GeminiUsageState?
    ): Boolean {
        if (attemptIndex + 1 >= totalAttempts) return true
        if (result == null || result is GeminiUsageState.AuthRequired) return true
        if (result !is GeminiUsageState.Success) return false

        if (result.fiveHourPercent >= 100 || result.weeklyPercent >= 100) return true

        val current = PostRunUsageSnapshot(
            fiveHourPercent = result.fiveHourPercent.coerceIn(0, 100),
            weeklyPercent = result.weeklyPercent.coerceIn(0, 100)
        )
        // 2차(attemptIndex >= 1) 이상에서 직전 성공 시 baseline 대비 상승이 이미 관측됐고,
        // 이번 조회 결과가 직전 성공과 같다면 서버 집계가 수렴된 것으로 간주하고 조기 종료
        if (attemptIndex >= 1 &&
            baseline != null &&
            previousSuccess != null &&
            previousSuccess.hasIncreasedFrom(baseline) &&
            current == previousSuccess
        ) {
            return true
        }
        return false
    }
}
