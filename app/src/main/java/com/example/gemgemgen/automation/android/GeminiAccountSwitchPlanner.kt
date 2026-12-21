// 역할: Gemini 구글 계정 전환에 필요한 접근성 노드 라벨, 포그라운드 진입·콜드스타트 재실행 정책, 화면 상태별 진입 전략 플래너, 최신 Zero State 툴바 프로필 좌표 계산기 및 구형 사이드바 프로필 매처(추후 삭제 용이하게 격리)를 제공합니다.
package com.example.gemgemgen.automation.android

import com.example.gemgemgen.core.AppDefaults

internal data class GeminiAccountSwitchNodeLabels(
    val geminiPackageNames: List<String> = listOf(
        AppDefaults.GOOGLE_QUICK_SEARCH_BOX_PACKAGE_NAME,
        AppDefaults.GEMINI_PACKAGE_NAME
    ),
    val toolbarViewIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_TOOLBAR_IDS,
    val sidebarDrawerContainerIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_SIDEBAR_DRAWER_CONTAINER_IDS,
    val sidebarThreadItemIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_SIDEBAR_THREAD_ITEM_IDS,
    val profileButtonViewIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_PROFILE_BUTTON_IDS,
    val profileButtonDescriptions: List<String> = listOf(
        "계정 및 설정",
        "Google 계정",
        "Google Account",
        "계정으로 로그인함",
        "Signed in as"
    ),
    val newChatCandidates: List<String> = listOf(
        "새 채팅",
        "New chat"
    ),
    val tempChatCandidates: List<String> = listOf(
        "새 임시 채팅",
        "New temporary chat",
        "임시 채팅",
        "Temporary chat"
    ),
    val sidebarChatFabCandidates: List<String> = listOf(
        "채팅",
        "Chat"
    ),
    val sidebarSettingsCandidates: List<String> = listOf(
        "설정",
        "Settings"
    ),
    val moreOptionsCandidates: List<String> = listOf(
        "옵션 더보기",
        "More options"
    ),
    val chatModeToggleIds: List<String> = GeminiNodeDescriptors.Input.CHAT_MODE_TOGGLE_IDS,
    // [LEGACY FALLBACK] 구형 사이드바 열기/닫기 라벨 (신규 UI에서도 사이드바 열림 판별에 일부 사용)
    val openSidebarCandidates: List<String> = listOf(
        "사이드바 열기",
        "Open navigation drawer",
        "탐색 메뉴 열기",
        "기본 탐색 열기"
    ),
    val closeSidebarCandidates: List<String> = listOf(
        "사이드바 닫기",
        "Close navigation drawer",
        "탐색 메뉴 닫기"
    ),
    val bentoMenuContainerIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_BENTO_MENU_CONTAINER_IDS,
    val bentoCloseButtonIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_BENTO_CLOSE_BUTTON_IDS,
    val bentoCloseButtonCandidates: List<String> = listOf(
        "닫기",
        "Close"
    ),
    val accountHeaderContainerIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_ACCOUNT_HEADER_CONTAINER_IDS,
    val accountHeaderChevronIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_ACCOUNT_HEADER_CHEVRON_IDS,
    val compactHeaderPrimaryTextIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_COMPACT_HEADER_PRIMARY_TEXT_IDS,
    val compactHeaderSecondaryTextIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_COMPACT_HEADER_SECONDARY_TEXT_IDS,
    val compactHeaderTextContainerIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_COMPACT_HEADER_TEXT_CONTAINER_IDS,
    val accountsListContainerIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_ACCOUNTS_LIST_CONTAINER_IDS,
    val bentoScrollContainerIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_BENTO_SCROLL_CONTAINER_IDS,
    val availableAccountRowIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_AVAILABLE_ACCOUNT_ROW_IDS,
    val accountPrimaryInfoIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_ACCOUNT_PRIMARY_INFO_IDS,
    val accountSecondaryInfoIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_ACCOUNT_SECONDARY_INFO_IDS
)

internal sealed interface GeminiForegroundWaitAction {
    data object Ready : GeminiForegroundWaitAction
    data object ReadyFallback : GeminiForegroundWaitAction
    data object Relaunch : GeminiForegroundWaitAction
    data class Wait(val delayMillis: Long) : GeminiForegroundWaitAction
    data object Timeout : GeminiForegroundWaitAction
}

internal object GeminiForegroundWaitPolicy {
    const val FOREGROUND_WAIT_TIMEOUT_MS = 15_000L
    const val GEMINI_RELAUNCH_COOLDOWN_MS = 1_800L
    const val MAX_GEMINI_RELAUNCH_ATTEMPTS = 3
    const val FOREGROUND_READY_FALLBACK_MS = 2_500L
    const val COLD_START_READY_FALLBACK_MS = 6_000L
    const val MIN_CONTENT_NODE_COUNT = 4
    private const val FAST_POLL_WINDOW_MS = 3_000L
    private const val FAST_POLL_WAIT_MS = 200L
    private const val SLOW_POLL_WAIT_MS = 500L

    fun decide(
        elapsedMs: Long,
        sinceLastLaunchMs: Long,
        relaunchCount: Int,
        isUiReady: Boolean,
        isGeminiForeground: Boolean,
        isTrampolinePackage: Boolean,
        foregroundElapsedMs: Long,
        nodeCount: Int
    ): GeminiForegroundWaitAction {
        if (isUiReady) {
            return GeminiForegroundWaitAction.Ready
        }
        if (isGeminiForeground && !isTrampolinePackage) {
            val threshold = if (nodeCount > MIN_CONTENT_NODE_COUNT) {
                FOREGROUND_READY_FALLBACK_MS
            } else {
                COLD_START_READY_FALLBACK_MS
            }
            if (foregroundElapsedMs >= threshold) {
                return GeminiForegroundWaitAction.ReadyFallback
            }
        }
        if (!isGeminiForeground &&
            relaunchCount < MAX_GEMINI_RELAUNCH_ATTEMPTS &&
            sinceLastLaunchMs >= GEMINI_RELAUNCH_COOLDOWN_MS
        ) {
            return GeminiForegroundWaitAction.Relaunch
        }
        if (elapsedMs >= FOREGROUND_WAIT_TIMEOUT_MS) {
            return GeminiForegroundWaitAction.Timeout
        }
        val baseWait = if (elapsedMs < FAST_POLL_WINDOW_MS) FAST_POLL_WAIT_MS else SLOW_POLL_WAIT_MS
        var waitMs = minOf(baseWait, (FOREGROUND_WAIT_TIMEOUT_MS - elapsedMs).coerceAtLeast(1L))
        if (!isGeminiForeground && relaunchCount < MAX_GEMINI_RELAUNCH_ATTEMPTS) {
            waitMs = minOf(waitMs, (GEMINI_RELAUNCH_COOLDOWN_MS - sinceLastLaunchMs).coerceAtLeast(1L))
        }
        return GeminiForegroundWaitAction.Wait(waitMs)
    }
}

internal object GeminiToolbarProfileTapCalculator {
    fun calculateZeroStateProfileTapPoint(
        toolbarBounds: NodeBounds,
        tempChatClickableBounds: NodeBounds,
        rightGroupContainerBounds: NodeBounds,
        siblingClickableBoundsInGroup: List<NodeBounds> = emptyList()
    ): Pair<Float, Float>? {
        val toolbarWidth = toolbarBounds.right - toolbarBounds.left
        val groupWidth = rightGroupContainerBounds.right - rightGroupContainerBounds.left
        if (toolbarWidth <= 0 || groupWidth <= 0) return null
        if (groupWidth >= (toolbarWidth * 2) / 3) return null

        // 무료 계정의 '업그레이드' 버튼 등 중간 형제 버튼을 포함한 오른쪽 끝 경계 이후의 프로필 아바타 영역을 산출
        val rightmostClickableEdge = (siblingClickableBoundsInGroup + tempChatClickableBounds)
            .filter { it.left >= tempChatClickableBounds.left - SIBLING_OVERLAP_TOLERANCE_PX }
            .maxOfOrNull { it.right }
            ?: tempChatClickableBounds.right

        if (rightGroupContainerBounds.right <= rightmostClickableEdge + MIN_PROFILE_BUTTON_WIDTH_PX) {
            return null
        }

        val tapX = (rightmostClickableEdge + rightGroupContainerBounds.right) / 2f
        val tapY = (tempChatClickableBounds.top + tempChatClickableBounds.bottom) / 2f
        return tapX to tapY
    }

    private const val MIN_PROFILE_BUTTON_WIDTH_PX = 40
    private const val SIBLING_OVERLAP_TOLERANCE_PX = 8
}

internal data class GeminiAccountSwitchScreenSnapshot(
    val isBentoMenuVisible: Boolean = false,
    val isSidebarOpen: Boolean = false,
    val hasSidebarChatFab: Boolean = false,
    // [LEGACY FALLBACK] 구형 사이드바 하단 프로필 카드 존재 여부 (추후 구형 UI 제거 시 삭제 가능)
    val hasSidebarProfileCard: Boolean = false,
    val hasExplicitProfileButton: Boolean = false,
    val hasZeroStateToolbarProfile: Boolean = false,
    val hasToolbarNewChat: Boolean = false,
    // [LEGACY FALLBACK] 구형 UI용 사이드바 열기/툴바 폴백 좌표 (추후 구형 UI 제거 시 삭제 가능)
    val hasOpenSidebarButton: Boolean = false,
    val hasToolbarSidebarTapPoint: Boolean = false,
    val hasFallbackToolbarProfile: Boolean = false
)

internal data class GeminiAccountSwitchEntryState(
    val sidebarHasNoProfileCard: Boolean = false,
    // [LEGACY FALLBACK] 구형 UI 폴백으로 사이드바를 열었는지 여부 (추후 구형 UI 제거 시 삭제 가능)
    val sidebarOpenedForLegacyFallback: Boolean = false,
    val directProfileAttemptCount: Int = 0,
    val toolbarNewChatAttemptCount: Int = 0,
    val sidebarChatFabAttemptCount: Int = 0,
    val newUiObservationElapsedMs: Long = 0L
)

internal sealed interface GeminiAccountSwitchEntryAction {
    data object ProceedToCheckAccounts : GeminiAccountSwitchEntryAction
    data object ClickSidebarChatFab : GeminiAccountSwitchEntryAction
    data object ClickExplicitProfileButton : GeminiAccountSwitchEntryAction
    data object TapZeroStateToolbarProfile : GeminiAccountSwitchEntryAction
    data object ClickToolbarNewChat : GeminiAccountSwitchEntryAction
    data object WaitForNewUiRender : GeminiAccountSwitchEntryAction
    data class Wait(val message: String) : GeminiAccountSwitchEntryAction

    // region [LEGACY FALLBACK: 구형 Gemini UI 진입 액션 — 추후 구형 UI 미지원 시 통째로 삭제 가능]
    data object ClickSidebarProfileCard : GeminiAccountSwitchEntryAction
    data object ClickOpenSidebar : GeminiAccountSwitchEntryAction
    data object TapToolbarSidebar : GeminiAccountSwitchEntryAction
    data object TapFallbackToolbarProfile : GeminiAccountSwitchEntryAction
    // endregion
}

internal object GeminiAccountSwitchEntryPlanner {
    const val NEW_UI_FALLBACK_GRACE_MS = 500L
    const val MAX_ZERO_STATE_PROFILE_ATTEMPTS = 6
    const val MAX_TOOLBAR_NEW_CHAT_ATTEMPTS = 3
    const val MAX_SIDEBAR_CHAT_FAB_ATTEMPTS = 2
    const val INITIAL_PROFILE_TAP_COOLDOWN_MS = 650L
    const val RETRY_PROFILE_TAP_COOLDOWN_MS = 1_000L

    /** 콜드 스타트 직후 아바타 바인딩 지연을 흡수하기 위해 1~2회차는 빠르게, 3회차 이후는 1초 간격으로 재시도합니다. */
    fun profileTapCooldownMillis(attemptCount: Int): Long {
        return if (attemptCount < 2) INITIAL_PROFILE_TAP_COOLDOWN_MS else RETRY_PROFILE_TAP_COOLDOWN_MS
    }

    /** 현재 스냅샷과 누적 시도 횟수 기준으로 아직 실행 가능한 신규 UI 진입 경로가 남아 있는지 판별합니다. */
    fun hasActiveNewUiAction(
        snapshot: GeminiAccountSwitchScreenSnapshot,
        state: GeminiAccountSwitchEntryState
    ): Boolean {
        if (snapshot.isBentoMenuVisible) return true
        if (snapshot.isSidebarOpen &&
            snapshot.hasSidebarChatFab &&
            state.sidebarChatFabAttemptCount < MAX_SIDEBAR_CHAT_FAB_ATTEMPTS
        ) {
            return true
        }
        val canTapDirectProfile = (snapshot.hasExplicitProfileButton || snapshot.hasZeroStateToolbarProfile) &&
            state.directProfileAttemptCount < MAX_ZERO_STATE_PROFILE_ATTEMPTS
        if (canTapDirectProfile && (!snapshot.isSidebarOpen || state.sidebarHasNoProfileCard)) {
            return true
        }
        return !snapshot.isSidebarOpen &&
            snapshot.hasToolbarNewChat &&
            state.toolbarNewChatAttemptCount < MAX_TOOLBAR_NEW_CHAT_ATTEMPTS &&
            !state.sidebarOpenedForLegacyFallback
    }

    /** 활성 신규 UI 경로가 없거나 소진됐고 유예 시간이 지나면 구형 UI(사이드바·폴백) 탐색을 허용합니다. */
    fun shouldProbeLegacyUi(
        snapshot: GeminiAccountSwitchScreenSnapshot,
        state: GeminiAccountSwitchEntryState
    ): Boolean {
        if (hasActiveNewUiAction(snapshot, state)) return false
        return state.sidebarOpenedForLegacyFallback ||
            (snapshot.isSidebarOpen && !snapshot.hasSidebarChatFab) ||
            state.newUiObservationElapsedMs >= NEW_UI_FALLBACK_GRACE_MS
    }

    fun decide(
        snapshot: GeminiAccountSwitchScreenSnapshot,
        state: GeminiAccountSwitchEntryState
    ): GeminiAccountSwitchEntryAction {
        if (snapshot.isBentoMenuVisible) {
            return GeminiAccountSwitchEntryAction.ProceedToCheckAccounts
        }

        if (snapshot.isSidebarOpen) {
            // 사이드바 항상 열림 모드(태블릿 등)에서 '채팅' FAB 전환 후 우측 Zero State 프로필이 이미 노출되었다면 바로 탭
            if (state.sidebarHasNoProfileCard && state.directProfileAttemptCount < MAX_ZERO_STATE_PROFILE_ATTEMPTS) {
                if (snapshot.hasExplicitProfileButton) {
                    return GeminiAccountSwitchEntryAction.ClickExplicitProfileButton
                }
                if (snapshot.hasZeroStateToolbarProfile) {
                    return GeminiAccountSwitchEntryAction.TapZeroStateToolbarProfile
                }
            }

            // 1순위 (신규 UI): 사이드바 우측 하단 '채팅' 플로팅 버튼
            if (snapshot.hasSidebarChatFab && state.sidebarChatFabAttemptCount < MAX_SIDEBAR_CHAT_FAB_ATTEMPTS) {
                return GeminiAccountSwitchEntryAction.ClickSidebarChatFab
            }

            // [LEGACY FALLBACK] 2순위 (구형 UI): 사이드바 하단 프로필 카드
            if (snapshot.hasSidebarProfileCard) {
                return GeminiAccountSwitchEntryAction.ClickSidebarProfileCard
            }

            return GeminiAccountSwitchEntryAction.Wait("사이드바 내 프로필 또는 '채팅' 버튼을 찾고 있습니다.")
        }

        // 1순위 (신규 UI Idle / 첫 화면): 상단 우측 프로필 아바타 직접 탭
        if (state.directProfileAttemptCount < MAX_ZERO_STATE_PROFILE_ATTEMPTS) {
            if (snapshot.hasExplicitProfileButton) {
                return GeminiAccountSwitchEntryAction.ClickExplicitProfileButton
            }
            if (snapshot.hasZeroStateToolbarProfile) {
                return GeminiAccountSwitchEntryAction.TapZeroStateToolbarProfile
            }
        }

        // 1순위 (신규 UI 대화방): 상단 툴바 '새 채팅' 클릭으로 첫 화면 이동 후 프로필 탭
        if (snapshot.hasToolbarNewChat &&
            state.toolbarNewChatAttemptCount < MAX_TOOLBAR_NEW_CHAT_ATTEMPTS &&
            !state.sidebarOpenedForLegacyFallback
        ) {
            return GeminiAccountSwitchEntryAction.ClickToolbarNewChat
        }

        // region [LEGACY FALLBACK: 구형 UI 사이드바 열기 및 최후 좌표 안전망 — 추후 구형 UI 제거 시 통째로 삭제 가능]
        // 신규 UI 렌더링 지연 시 성급히 구형 UI 사이드바로 넘어가지 않도록 짧은 유예(약 500ms) 부여
        if (!state.sidebarHasNoProfileCard &&
            !state.sidebarOpenedForLegacyFallback &&
            state.newUiObservationElapsedMs < NEW_UI_FALLBACK_GRACE_MS
        ) {
            return GeminiAccountSwitchEntryAction.WaitForNewUiRender
        }

        // 2순위 (구형 UI Fallback): 사이드바를 열어 하단 고정 프로필 카드 탐색
        if (!state.sidebarHasNoProfileCard) {
            if (snapshot.hasOpenSidebarButton) {
                return GeminiAccountSwitchEntryAction.ClickOpenSidebar
            }
            if (snapshot.hasToolbarSidebarTapPoint) {
                return GeminiAccountSwitchEntryAction.TapToolbarSidebar
            }
        }

        // 최후 안전망: 툴바 우측 영역 좌표 Fallback
        if (snapshot.hasFallbackToolbarProfile) {
            return GeminiAccountSwitchEntryAction.TapFallbackToolbarProfile
        }
        // endregion

        return GeminiAccountSwitchEntryAction.Wait("Gemini 프로필 메뉴 또는 사이드바를 찾지 못했습니다.")
    }
}

// region [LEGACY FALLBACK: 구형 Gemini 사이드바 하단 프로필 카드 매처 — 추후 구형 UI 제거 시 이 region 통째로 삭제 가능]
internal data class GeminiSidebarProfileCandidate(
    val className: String = "",
    val viewIdResourceName: String = "",
    val contentDescription: String = "",
    val childTexts: List<String> = emptyList(),
    val childDescriptions: List<String> = emptyList(),
    val isClickable: Boolean = false,
    val isCheckable: Boolean = false,
    val isInsideScrollable: Boolean = false,
    val bounds: NodeBounds? = null,
    val parent: GeminiSidebarProfileCandidate? = null
) {
    val isClickableOrCheckable: Boolean
        get() = isClickable || isCheckable
}

internal object GeminiSidebarProfileMatcher {
    private val BADGE_EXACT_TOKENS = setOf("pro", "plus", "ultra", "advanced")
    private val PROFILE_SUBSTRING_KEYWORDS = listOf(
        "google 계정",
        "google account",
        "계정 및 설정",
        "signed in"
    )
    private val NON_PROFILE_MENU_TEXTS = setOf(
        "새 채팅",
        "new chat",
        "채팅",
        "chat",
        "채팅 검색",
        "search chats",
        "spark",
        "예약",
        "학생",
        "이미지",
        "동영상",
        "더보기",
        "라이브러리",
        "notebooks",
        "새 노트북",
        "전체",
        "최근",
        "설정",
        "settings"
    )
    private val NON_PROFILE_MENU_DESCRIPTIONS = setOf(
        "설정",
        "settings",
        "채팅 검색",
        "search chats",
        "채팅 필터링"
    )

    fun isSidebarOpen(
        candidates: List<GeminiSidebarProfileCandidate>,
        closeSidebarCandidates: List<String>,
        sidebarDrawerContainerIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_SIDEBAR_DRAWER_CONTAINER_IDS
    ): Boolean {
        return candidates.any { candidate ->
            val desc = candidate.contentDescription.trim()
            val viewId = candidate.viewIdResourceName.trim()
            (viewId.isNotEmpty() && sidebarDrawerContainerIds.any { it.equals(viewId, ignoreCase = true) }) ||
                closeSidebarCandidates.any { desc.equals(it, ignoreCase = true) }
        }
    }

    /**
     * 사이드바가 실제로 열려 있음이 확인된 경우에만 하단 고정 프로필 노드를 감지합니다.
     * - 최근 대화 항목(`thread_item`), 체크 가능(`isCheckable`) 메뉴, 스크롤 목록 내부 항목,
     *   그리고 '사이드바 닫기' 버튼을 철저히 배제하여 사이드바가 다시 닫히거나 엉뚱한 대화가 열리는 현상을 방지합니다.
     */
    fun findSidebarProfileCandidate(
        candidates: List<GeminiSidebarProfileCandidate>,
        closeSidebarCandidates: List<String>,
        sidebarDrawerContainerIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_SIDEBAR_DRAWER_CONTAINER_IDS,
        sidebarThreadItemIds: List<String> = GeminiNodeDescriptors.AccountSwitch.DEFAULT_SIDEBAR_THREAD_ITEM_IDS
    ): GeminiSidebarProfileCandidate? {
        val isSidebarOpen = isSidebarOpen(candidates, closeSidebarCandidates, sidebarDrawerContainerIds)
        if (!isSidebarOpen) return null

        // 1순위: 구형 RadioButton 기반 프로필 노드
        val radioButtonNode = candidates.firstOrNull { candidate ->
            candidate.className.contains("RadioButton", ignoreCase = true) &&
                !isExcludedSidebarCandidate(candidate, closeSidebarCandidates, sidebarThreadItemIds)
        }
        if (radioButtonNode != null) {
            val parent = radioButtonNode.parent
            if (parent != null && parent.isClickableOrCheckable &&
                !isExcludedSidebarCandidate(parent, closeSidebarCandidates, sidebarThreadItemIds)
            ) {
                return parent
            }
            return radioButtonNode
        }

        // 2순위: 스크롤 영역 바깥(하단 고정 푸터)의 클릭 가능한 프로필 후보
        val footerCandidates = candidates.filter { candidate ->
            candidate.isClickable &&
                !candidate.isCheckable &&
                !candidate.isInsideScrollable &&
                !isExcludedSidebarCandidate(candidate, closeSidebarCandidates, sidebarThreadItemIds) &&
                isValidProfileRowBounds(candidate.bounds)
        }

        // 2-A: 명확한 프로필 배지("PRO", "PLUS" 등 단독 토큰)나 계정 설명 키워드를 가진 하단 고정 행
        val badgeMatched = footerCandidates
            .filter { hasExplicitProfileBadgeOrKeyword(it) }
            .maxByOrNull { it.bounds?.bottom ?: 0 }
        if (badgeMatched != null) {
            return badgeMatched
        }

        // 2-B: 사이드바 하단 고정 영역에서 가장 아래에 위치한 넓은 클릭 가능 카드
        return footerCandidates
            .filter { (it.bounds?.let { b -> b.right - b.left } ?: 0) >= MIN_SIDEBAR_PROFILE_WIDTH_PX }
            .maxByOrNull { it.bounds?.bottom ?: 0 }
    }

    internal fun isExcludedSidebarCandidate(
        candidate: GeminiSidebarProfileCandidate,
        closeSidebarCandidates: List<String>,
        sidebarThreadItemIds: List<String>
    ): Boolean {
        val viewId = candidate.viewIdResourceName.trim()
        if (viewId.isNotEmpty() && sidebarThreadItemIds.any {
                viewId.equals(it, ignoreCase = true) || viewId.endsWith("/$it", ignoreCase = true)
            }
        ) {
            return true
        }
        val selfDesc = candidate.contentDescription.trim()
        if (selfDesc.isNotEmpty() && (
                closeSidebarCandidates.any { selfDesc.equals(it, ignoreCase = true) } ||
                    NON_PROFILE_MENU_DESCRIPTIONS.contains(selfDesc.lowercase())
                )
        ) {
            return true
        }
        val hasExplicitProfile = hasExplicitProfileBadgeOrKeyword(candidate)
        if (candidate.childDescriptions.any { childDesc ->
                val trimmed = childDesc.trim()
                closeSidebarCandidates.any { trimmed.equals(it, ignoreCase = true) } ||
                    (!hasExplicitProfile && NON_PROFILE_MENU_DESCRIPTIONS.contains(trimmed.lowercase()))
            }
        ) {
            return true
        }
        if (candidate.childTexts.any { childText ->
                NON_PROFILE_MENU_TEXTS.contains(childText.trim().lowercase())
            }
        ) {
            return true
        }
        return false
    }

    internal fun hasExplicitProfileBadgeOrKeyword(candidate: GeminiSidebarProfileCandidate): Boolean {
        val hasBadgeToken = candidate.childTexts.any { text ->
            val normalized = text.trim().lowercase()
            normalized in BADGE_EXACT_TOKENS || normalized.contains("@")
        }
        if (hasBadgeToken) return true

        val allTextsAndDescs = (candidate.childTexts + candidate.childDescriptions + listOf(candidate.contentDescription))
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

        return allTextsAndDescs.any { item ->
            PROFILE_SUBSTRING_KEYWORDS.any { keyword -> item.contains(keyword) }
        }
    }

    private fun isValidProfileRowBounds(bounds: NodeBounds?): Boolean {
        if (bounds == null) return false
        val height = bounds.bottom - bounds.top
        return height in 48..320
    }

    private const val MIN_SIDEBAR_PROFILE_WIDTH_PX = 250
}
// endregion
