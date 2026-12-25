// 역할: 메인 요약 바에서 대표 계정이 5시간 90% 이상 경고 또는 소진·사용 불가 상태일 때 다음 추천 전환 계정을 선정하고, 5시간 초기화 시점까지의 임시 닫기(✕) 억제 시각과 캡슐 짧은 상태 문구를 판정하는 순수 도메인 정책입니다.
package com.example.gemgemgen.usage.domain

/**
 * 메인 요약 바의 추천 전환 캡슐에 노출할 후보 계정과 표시 메타데이터.
 */
data class GeminiRecommendedSwitchCandidate(
    val entry: GeminiAccountUsageEntry,
    val shortStatusText: String,
    val isFallbackOtherGroup: Boolean
)

/**
 * 대표 계정의 5시간 단기 한도 경고(90%+)·소진·사용 불가 상태에서 다음 추천 전환 계정을 선정하는 순수 정책.
 */
object GeminiAccountSwitchRecommendationPolicy {
    const val MAX_RECOMMENDED_FIVE_HOUR_PERCENT_EXCLUSIVE =
        GeminiUsageWarningLevel.CAUTION_THRESHOLD_PERCENT

    /**
     * 대표 계정이 추천 전환 캡슐 노출 조건(5시간 90%+, 5시간/주간 100% 소진, 수동 제외, 사용 금지)인지 판별합니다.
     * 주간 한도만 90~99%이고 5시간 한도가 90% 미만인 경우에는 기존 요약 경고 기준과 동일하게 false를 반환합니다.
     */
    fun isRepresentativeTriggerState(
        multiUsageState: MultiGeminiUsageState,
        nowMillis: Long
    ): Boolean {
        if (multiUsageState.representativeAccount == null) return false
        return multiUsageState.summaryWarningLevel(nowMillis) == GeminiUsageWarningLevel.WARNING
    }

    /**
     * 후보 계정이 추천 전환 대상 조건을 만족하는지 판별합니다.
     * - 대표 계정 본인 제외
     * - 소진·수동 제외·사용 금지 제외
     * - 캐시 포함 유효 사용량이 있는 계정은 5시간 단기 한도 70% 미만(일반)만 허용
     * - 캐시가 전혀 없는 로그인 필요·오류·미조회 계정은 후보에 포함
     */
    fun isEligibleCandidate(
        entry: GeminiAccountUsageEntry,
        representativeAccountId: String,
        nowMillis: Long
    ): Boolean {
        if (entry.profile.id == representativeAccountId) return false
        if (entry.isQuotaExhausted(nowMillis)) return false
        if (entry.displayedSuccess == null) return true
        return entry.effectiveFiveHourPercent(nowMillis) < MAX_RECOMMENDED_FIVE_HOUR_PERCENT_EXCLUSIVE
    }

    /**
     * 좁은 추천 전환 캡슐 안에 표시할 짧은 사용률/상태 문구를 반환합니다.
     */
    fun resolveShortStatusText(
        entry: GeminiAccountUsageEntry,
        nowMillis: Long
    ): String {
        if (entry.displayedSuccess != null) {
            return "${entry.effectiveFiveHourPercent(nowMillis)}%"
        }
        return when (entry.usageState) {
            GeminiUsageState.AuthRequired -> "로그인"
            is GeminiUsageState.Error -> "오류"
            GeminiUsageState.Loading -> "미조회"
            is GeminiUsageState.Success -> "${entry.effectiveFiveHourPercent(nowMillis)}%"
        }
    }

    /**
     * 대표 계정의 추천 캡슐 임시 닫기(✕) 억제가 유지될 시각(epoch millis)을 계산합니다.
     * 해당 계정의 5시간 한도가 초기화되기 전까지는 다시 나타나지 않도록 합니다.
     */
    fun computeDismissUntilMillis(
        representative: GeminiAccountUsageEntry,
        nowMillis: Long
    ): Long {
        representative.remainingMillisUntilFiveHourReset(nowMillis)
            ?.takeIf { it > 0L }
            ?.let { return nowMillis + it }

        if (representative.profile.isManuallyExhausted(nowMillis)) {
            return representative.profile.manualExhaustedUntilMillis
        }

        representative.nextFiveHourResetRemainingMillis(nowMillis)
            ?.takeIf { it > 0L }
            ?.let { return nowMillis + it }

        return nowMillis + GeminiUsageParser.FIVE_HOUR_WINDOW_MILLIS
    }

    /**
     * 현재 상태와 모드에서 추천 전환 캡슐로 제안할 최우선 후보 계정을 계산합니다.
     */
    fun resolveRecommendation(
        multiUsageState: MultiGeminiUsageState,
        isSupportedMode: Boolean,
        nowMillis: Long
    ): GeminiRecommendedSwitchCandidate? {
        if (!isSupportedMode) return null
        val representative = multiUsageState.representativeAccount ?: return null
        if (!isRepresentativeTriggerState(multiUsageState, nowMillis)) return null
        if (representative.profile.isSwitchRecommendationDismissed(nowMillis)) return null

        val representativeId = representative.profile.id
        val exclusiveGroup = multiUsageState.exclusiveAccountGroup
        if (exclusiveGroup != null) {
            val primaryCandidate = multiUsageState
                .availableAccountsSorted(group = exclusiveGroup, nowMillis = nowMillis)
                .firstOrNull { isEligibleCandidate(it, representativeId, nowMillis) }
            if (primaryCandidate != null) {
                return GeminiRecommendedSwitchCandidate(
                    entry = primaryCandidate,
                    shortStatusText = resolveShortStatusText(primaryCandidate, nowMillis),
                    isFallbackOtherGroup = false
                )
            }

            val otherGroup = if (exclusiveGroup == GeminiAccountGroup.MAIN) {
                GeminiAccountGroup.SUB
            } else {
                GeminiAccountGroup.MAIN
            }
            val fallbackCandidate = multiUsageState
                .availableAccountsSorted(group = otherGroup, nowMillis = nowMillis)
                .firstOrNull { isEligibleCandidate(it, representativeId, nowMillis) }
            return fallbackCandidate?.let {
                GeminiRecommendedSwitchCandidate(
                    entry = it,
                    shortStatusText = resolveShortStatusText(it, nowMillis),
                    isFallbackOtherGroup = true
                )
            }
        }

        val candidate = multiUsageState
            .availableAccountsSorted(nowMillis = nowMillis)
            .firstOrNull { isEligibleCandidate(it, representativeId, nowMillis) }
        return candidate?.let {
            GeminiRecommendedSwitchCandidate(
                entry = it,
                shortStatusText = resolveShortStatusText(it, nowMillis),
                isFallbackOtherGroup = false
            )
        }
    }

    /**
     * 실제 요약 바에 표시할 추천 전환 캡슐 후보를 반환합니다.
     * 추천 캡슐에서 전환을 시작한 직후에는 완료 시까지 해당 계정의 '전환 중' 캡슐을 유지합니다.
     */
    fun resolveDisplayedCapsuleCandidate(
        multiUsageState: MultiGeminiUsageState,
        isSupportedMode: Boolean,
        switchingRecommendedAccountId: String?,
        nowMillis: Long
    ): GeminiRecommendedSwitchCandidate? {
        if (!isSupportedMode) return null
        if (switchingRecommendedAccountId != null) {
            val switchingEntry = multiUsageState.accounts
                .firstOrNull { it.profile.id == switchingRecommendedAccountId }
            if (switchingEntry != null) {
                val isFallbackOtherGroup = multiUsageState.exclusiveAccountGroup != null &&
                    switchingEntry.profile.group != multiUsageState.exclusiveAccountGroup
                return GeminiRecommendedSwitchCandidate(
                    entry = switchingEntry,
                    shortStatusText = resolveShortStatusText(switchingEntry, nowMillis),
                    isFallbackOtherGroup = isFallbackOtherGroup
                )
            }
        }
        return resolveRecommendation(
            multiUsageState = multiUsageState,
            isSupportedMode = true,
            nowMillis = nowMillis
        )
    }
}
