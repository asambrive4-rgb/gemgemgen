// 역할: Android 접근성 API 없이 순수 Kotlin으로 Gemini 화면 상태 분류기, 중앙 부정 불변식, 영역 판별, 행동 플래너, 전송 슬롯 상태 머신, 오버레이·FAB 선택 정책 및 정착 정책을 통합 제공합니다.
package com.example.gemgemgen.automation.android

import com.example.gemgemgen.automation.usecase.NewChatMode

internal object GeminiNegativeInvariants {
    private val NON_ALPHANUMERIC_REGEX = Regex("[^\\p{L}\\p{N}]+")

    val TOOLBAR_NEW_CHAT_CANDIDATES = listOf("새 채팅", "New chat")
    val TEMP_CHAT_CANDIDATES = listOf("새 임시 채팅", "New temporary chat", "임시 채팅", "Temporary chat")
    val MORE_OPTIONS_CANDIDATES = listOf("옵션 더보기", "More options")
    val ACTIVE_TEMP_CHAT_BANNER_KEYWORDS = listOf("임시 채팅", "Temporary chat")
    val SEND_KEYWORDS = listOf("보내기", "전송", "Send")
    val SIDEBAR_NEW_CHAT_FAB_LABELS = listOf("채팅", "Chat")
    val EMPTY_INPUT_PLACEHOLDER_SET = setOf(
        "gemini에게 물어보세요",
        "더 많은 기능을 보려면 @을 입력하세요.",
        "ask gemini",
        "type @ for more"
    )

    val FORBIDDEN_OVERLAY_KOREAN_SUBSTRINGS = listOf(
        "업그레이드",
        "구독",
        "무료 체험",
        "결제",
        "구매",
        "자세히",
        "설정"
    )

    val FORBIDDEN_OVERLAY_ENGLISH_TOKENS = setOf(
        "upgrade",
        "subscribe",
        "subscription",
        "trial",
        "buy",
        "purchase",
        "learn",
        "settings"
    )

    private val TEMP_CHAT_CANDIDATE_SET = TEMP_CHAT_CANDIDATES.map { it.trim().lowercase() }.toSet()
    private val THREAD_ITEM_IDS = GeminiNodeDescriptors.AccountSwitch.DEFAULT_SIDEBAR_THREAD_ITEM_IDS

    fun isTempChatLabel(raw: String): Boolean {
        val normalized = raw.trim().lowercase()
        return normalized.isNotEmpty() && normalized in TEMP_CHAT_CANDIDATE_SET
    }

    fun containsActiveTempChatBanner(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        return ACTIVE_TEMP_CHAT_BANNER_KEYWORDS.any { keyword ->
            trimmed.contains(keyword, ignoreCase = true)
        }
    }

    fun isForbiddenOverlayActionLabel(raw: String): Boolean {
        val normalized = raw.trim().lowercase()
        if (normalized.isEmpty()) return false
        if (isTempChatLabel(normalized)) return true
        if (GeminiComposeSendNodeMatcher.isExcludedLabel(normalized)) return true
        if (FORBIDDEN_OVERLAY_KOREAN_SUBSTRINGS.any { normalized.contains(it) }) {
            return true
        }
        val tokens = normalized.split(NON_ALPHANUMERIC_REGEX)
        return tokens.any { it in FORBIDDEN_OVERLAY_ENGLISH_TOKENS }
    }

    fun isThreadItemViewId(viewId: String): Boolean {
        val trimmed = viewId.trim()
        if (trimmed.isEmpty()) return false
        return THREAD_ITEM_IDS.any { id ->
            trimmed.equals(id, ignoreCase = true) || trimmed.endsWith("/$id", ignoreCase = true)
        }
    }

    fun isExpandIconViewId(viewId: String): Boolean {
        return viewId.contains("expand", ignoreCase = true)
    }
}

internal object GeminiToolbarRegionPolicy {
    const val TOP_TOOLBAR_MAX_RATIO = 0.20

    fun isInsideTopToolbarBand(
        nodeBounds: NodeBounds?,
        rootBounds: NodeBounds?
    ): Boolean {
        if (nodeBounds == null || rootBounds == null) return false
        val rootHeight = rootBounds.bottom - rootBounds.top
        if (rootHeight <= 0) return false
        return nodeBounds.bottom <= rootBounds.top + (rootHeight / 5)
    }
}

internal sealed interface GeminiScreenState {
    data object BlockingOverlay : GeminiScreenState
    data object SidebarOpen : GeminiScreenState
    data object TemporaryChat : GeminiScreenState
    data object RegularEmptyZeroState : GeminiScreenState
    data class ActiveThread(val isGenerating: Boolean) : GeminiScreenState
    data object UnknownOrLoading : GeminiScreenState
}

internal data class GeminiScreenObservation(
    val hasBlockingOverlay: Boolean = false,
    val isSidebarOpen: Boolean = false,
    val hasZeroStateContainer: Boolean = false,
    val hasToolbarTempChatButton: Boolean = false,
    val hasToolbarNewChatButton: Boolean = false,
    val hasToolbarMoreOptionsButton: Boolean = false,
    val hasActiveTempChatBanner: Boolean = false,
    val hasInputNode: Boolean = false,
    val hasEmptyInputNode: Boolean = false,
    val hasStopButton: Boolean = false
) {
    companion object {
        val EMPTY = GeminiScreenObservation()
    }
}

internal object GeminiScreenClassifier {
    fun classify(observation: GeminiScreenObservation): GeminiScreenState {
        if (observation.hasBlockingOverlay) {
            return GeminiScreenState.BlockingOverlay
        }
        if (observation.isSidebarOpen) {
            return GeminiScreenState.SidebarOpen
        }
        if (observation.hasActiveTempChatBanner) {
            return GeminiScreenState.TemporaryChat
        }
        if (GeminiZeroStateDetector.isRegularEmptyZeroState(
                GeminiZeroStateSignals(
                    hasZeroStateContainer = observation.hasZeroStateContainer,
                    isSidebarOpen = false,
                    hasToolbarTempChatButton = observation.hasToolbarTempChatButton,
                    hasToolbarNewChatButton = observation.hasToolbarNewChatButton,
                    hasToolbarMoreOptionsButton = observation.hasToolbarMoreOptionsButton,
                    hasActiveTempChatBanner = false,
                    hasEmptyInputNode = observation.hasEmptyInputNode,
                    hasStopButton = observation.hasStopButton
                )
            )
        ) {
            return GeminiScreenState.RegularEmptyZeroState
        }
        if (observation.hasStopButton ||
            observation.hasToolbarNewChatButton ||
            observation.hasToolbarMoreOptionsButton
        ) {
            return GeminiScreenState.ActiveThread(isGenerating = observation.hasStopButton)
        }
        return GeminiScreenState.UnknownOrLoading
    }
}

internal enum class GeminiNewChatPlan {
    DISMISS_OVERLAY_AND_RECLASSIFY,
    SKIP_ALREADY_READY,
    CLICK_SIDEBAR_NEW_CHAT,
    OPEN_SIDEBAR_AND_NEW_CHAT,
    CLICK_TOOLBAR_NEW_CHAT_WITH_SIDEBAR_FALLBACK,
    WAIT_TOOLBAR_OR_ESCALATE_TO_SIDEBAR
}

internal enum class GeminiInputRecoveryPlan {
    DISMISS_OVERLAY,
    CLICK_SIDEBAR_NEW_CHAT,
    ESCAPE_VIA_SIDEBAR_NEW_CHAT,
    TRY_TOOLBAR_THEN_SIDEBAR_NEW_CHAT
}

internal object GeminiPromptActionPlanner {
    const val TOOLBAR_ESCALATE_MIN_ATTEMPT = 4
    const val MAX_OVERLAY_DISMISS_ROUNDS = 2

    fun planNewChatAction(
        state: GeminiScreenState,
        newChatMode: NewChatMode,
        isSidebarOpenModeEnabled: Boolean
    ): GeminiNewChatPlan {
        if (state == GeminiScreenState.BlockingOverlay) {
            return GeminiNewChatPlan.DISMISS_OVERLAY_AND_RECLASSIFY
        }
        if (isSidebarOpenModeEnabled || state == GeminiScreenState.SidebarOpen) {
            return GeminiNewChatPlan.CLICK_SIDEBAR_NEW_CHAT
        }
        if (state == GeminiScreenState.TemporaryChat) {
            return GeminiNewChatPlan.OPEN_SIDEBAR_AND_NEW_CHAT
        }
        return when (newChatMode) {
            NewChatMode.Initial -> {
                if (state == GeminiScreenState.RegularEmptyZeroState) {
                    GeminiNewChatPlan.SKIP_ALREADY_READY
                } else {
                    GeminiNewChatPlan.OPEN_SIDEBAR_AND_NEW_CHAT
                }
            }
            NewChatMode.Subsequent -> {
                if (state is GeminiScreenState.ActiveThread) {
                    GeminiNewChatPlan.CLICK_TOOLBAR_NEW_CHAT_WITH_SIDEBAR_FALLBACK
                } else {
                    GeminiNewChatPlan.WAIT_TOOLBAR_OR_ESCALATE_TO_SIDEBAR
                }
            }
        }
    }

    fun planInputRecoveryAction(
        state: GeminiScreenState,
        isSidebarOpenModeEnabled: Boolean
    ): GeminiInputRecoveryPlan {
        if (state == GeminiScreenState.BlockingOverlay) {
            return GeminiInputRecoveryPlan.DISMISS_OVERLAY
        }
        if (isSidebarOpenModeEnabled || state == GeminiScreenState.SidebarOpen) {
            return GeminiInputRecoveryPlan.CLICK_SIDEBAR_NEW_CHAT
        }
        if (state == GeminiScreenState.TemporaryChat) {
            return GeminiInputRecoveryPlan.ESCAPE_VIA_SIDEBAR_NEW_CHAT
        }
        return GeminiInputRecoveryPlan.TRY_TOOLBAR_THEN_SIDEBAR_NEW_CHAT
    }

    fun shouldEscalateToolbarNewChatToSidebar(attempt: Int): Boolean {
        return attempt >= TOOLBAR_ESCALATE_MIN_ATTEMPT
    }
}

internal data class GeminiZeroStateSignals(
    val hasZeroStateContainer: Boolean,
    val isSidebarOpen: Boolean,
    val hasToolbarTempChatButton: Boolean,
    val hasToolbarNewChatButton: Boolean,
    val hasToolbarMoreOptionsButton: Boolean,
    val hasActiveTempChatBanner: Boolean,
    val hasEmptyInputNode: Boolean,
    val hasStopButton: Boolean
)

internal object GeminiZeroStateDetector {
    /**
     * 6중 AND 조건으로 "임시 채팅이 아닌 정규 빈 새 채팅방"을 확정할 때만 true를 반환합니다.
     * 기존 대화방 상단 '새 채팅'과 빈 새 채팅방 상단 '새 임시 채팅' 좌표가 동일하므로 오진입을 원천 차단합니다.
     */
    fun isRegularEmptyZeroState(signals: GeminiZeroStateSignals): Boolean {
        return signals.hasZeroStateContainer &&
            !signals.isSidebarOpen &&
            signals.hasToolbarTempChatButton &&
            !signals.hasToolbarNewChatButton &&
            !signals.hasToolbarMoreOptionsButton &&
            !signals.hasActiveTempChatBanner &&
            signals.hasEmptyInputNode &&
            !signals.hasStopButton
    }
}

internal enum class GeminiSendSlotState {
    READY_COMPOSE_SEND,
    PENDING_COMPOSE_SEND,
    BLOCKED_BY_STOP_BUTTON,
    WAITING_VOICE_TO_SEND_TRANSITION,
    UNKNOWN_LAYOUT
}

internal enum class GeminiSendFallbackStep {
    LEGACY_VIEW_ID,
    INPUT_BAR_SCOPED_KEYWORD,
    NATIVE_TEXT_INDEX,
    REVERSE_FULL_DFS
}

internal data class GeminiSendSlotChild(
    val viewId: String = "",
    val labels: List<String> = emptyList(),
    val isClickable: Boolean = false,
    val isEnabled: Boolean = false
)

internal data class GeminiSendSlotInspection(
    val state: GeminiSendSlotState,
    val readyChildIndex: Int? = null
)

internal object GeminiSendSlotInspector {
    private val STOP_IDS = GeminiNodeDescriptors.Send.DEFAULT_STOP_CONTAINER_IDS.toSet()
    private val VOICE_IDS = GeminiNodeDescriptors.Send.DEFAULT_VOICE_CONTAINER_IDS.toSet()
    private val COMPOSE_SEND_IDS = GeminiNodeDescriptors.Send.DEFAULT_COMPOSE_SEND_CONTAINER_IDS.toSet()
    private val SEND_LABELS = GeminiNegativeInvariants.SEND_KEYWORDS.map { it.trim().lowercase() }.toSet()

    fun inspect(
        hasSlotContainer: Boolean,
        children: List<GeminiSendSlotChild>
    ): GeminiSendSlotInspection {
        if (!hasSlotContainer) {
            return GeminiSendSlotInspection(GeminiSendSlotState.UNKNOWN_LAYOUT)
        }
        if (children.isEmpty()) {
            return GeminiSendSlotInspection(GeminiSendSlotState.PENDING_COMPOSE_SEND)
        }

        val hasStopSignal = children.any { child ->
            child.viewId in STOP_IDS || child.labels.any(::isStopLabel)
        }
        if (hasStopSignal) {
            return GeminiSendSlotInspection(GeminiSendSlotState.BLOCKED_BY_STOP_BUTTON)
        }

        val hasSendContainer = children.any { it.viewId in COMPOSE_SEND_IDS }
        val hasSendKeywordLabel = children.any { child ->
            child.labels.any { it.trim().lowercase() in SEND_LABELS }
        }
        val clickableReadyIndices = children.mapIndexedNotNull { index, child ->
            if (child.isClickable && child.isEnabled && !GeminiComposeSendNodeMatcher.isExcluded(child.labels)) {
                index
            } else {
                null
            }
        }
        val hasVoiceSignal = children.any { child ->
            child.viewId in VOICE_IDS || child.labels.any(::isVoiceOrMicLabel)
        }

        // 음성/Live 전환 대기 중이고 명시적 전송 버튼 신호가 없으면 오클릭 방지를 위해 대기합니다.
        if (hasVoiceSignal && !hasSendContainer && !hasSendKeywordLabel) {
            return GeminiSendSlotInspection(GeminiSendSlotState.WAITING_VOICE_TO_SEND_TRANSITION)
        }

        if (clickableReadyIndices.isNotEmpty()) {
            val sendLabeledIndex = clickableReadyIndices.firstOrNull { index ->
                children[index].labels.any { it.trim().lowercase() in SEND_LABELS }
            }
            val selectedIndex = when {
                sendLabeledIndex != null -> sendLabeledIndex
                hasSendContainer -> clickableReadyIndices.first()
                hasSendKeywordLabel -> clickableReadyIndices.first()
                !hasVoiceSignal && clickableReadyIndices.size == 1 -> clickableReadyIndices.first()
                else -> null
            }
            if (selectedIndex != null) {
                return GeminiSendSlotInspection(
                    state = GeminiSendSlotState.READY_COMPOSE_SEND,
                    readyChildIndex = selectedIndex
                )
            }
        }

        if (hasVoiceSignal) {
            return GeminiSendSlotInspection(GeminiSendSlotState.WAITING_VOICE_TO_SEND_TRANSITION)
        }
        return GeminiSendSlotInspection(GeminiSendSlotState.PENDING_COMPOSE_SEND)
    }

    private fun isStopLabel(raw: String): Boolean {
        val normalized = raw.trim().lowercase()
        return normalized.contains("중지") || normalized.contains("stop")
    }

    private fun isVoiceOrMicLabel(raw: String): Boolean {
        val normalized = raw.trim().lowercase()
        if (normalized.isEmpty() || isStopLabel(normalized)) return false
        return GeminiComposeSendNodeMatcher.isExcludedLabel(normalized)
    }
}

internal object GeminiSendLookupPolicy {
    const val FULL_DFS_MIN_ATTEMPT = 3
    const val FULL_DFS_STRIDE = 3

    fun allowedFallbackSteps(
        slotState: GeminiSendSlotState,
        hasInputBarContainer: Boolean,
        attempt: Int
    ): List<GeminiSendFallbackStep> {
        if (slotState != GeminiSendSlotState.UNKNOWN_LAYOUT) {
            return emptyList()
        }
        val steps = mutableListOf(GeminiSendFallbackStep.LEGACY_VIEW_ID)
        if (hasInputBarContainer) {
            steps.add(GeminiSendFallbackStep.INPUT_BAR_SCOPED_KEYWORD)
        }
        steps.add(GeminiSendFallbackStep.NATIVE_TEXT_INDEX)
        if (shouldRunFullDfs(attempt)) {
            steps.add(GeminiSendFallbackStep.REVERSE_FULL_DFS)
        }
        return steps
    }

    fun shouldRunFullDfs(attempt: Int): Boolean {
        return attempt >= FULL_DFS_MIN_ATTEMPT &&
            (attempt - FULL_DFS_MIN_ATTEMPT) % FULL_DFS_STRIDE == 0
    }
}

internal enum class GeminiSidebarNewChatPriority {
    HYDROGEN_CHAT_FAB,
    LEGACY_NEAREST_SEARCH
}

internal data class GeminiSidebarNewChatFabCandidate(
    val text: String = "",
    val contentDescription: String = "",
    val clickableViewId: String = "",
    val isClickable: Boolean = false,
    val isCheckable: Boolean = false,
    val isInsideChatModeToggle: Boolean = false,
    val bounds: NodeBounds? = null
)

internal object GeminiSidebarNewChatFabPolicy {
    fun findSidebarChatFabCandidate(
        candidates: List<GeminiSidebarNewChatFabCandidate>,
        containerBounds: NodeBounds?,
        labelCandidates: List<String> = GeminiNegativeInvariants.SIDEBAR_NEW_CHAT_FAB_LABELS
    ): GeminiSidebarNewChatFabCandidate? {
        val normalizedLabels = labelCandidates.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        if (normalizedLabels.isEmpty()) return null

        val containerBottomHalfTop = containerBounds?.let {
            it.top + (it.bottom - it.top) / 2
        }

        return candidates
            .filter { candidate ->
                val textMatched = candidate.text.trim().lowercase() in normalizedLabels
                val descMatched = candidate.contentDescription.trim().lowercase() in normalizedLabels
                if (!textMatched && !descMatched) return@filter false
                if (!candidate.isClickable || candidate.isCheckable || candidate.isInsideChatModeToggle) {
                    return@filter false
                }
                if (GeminiNegativeInvariants.isThreadItemViewId(candidate.clickableViewId)) {
                    return@filter false
                }
                if (containerBottomHalfTop != null && candidate.bounds != null &&
                    candidate.bounds.top < containerBottomHalfTop
                ) {
                    return@filter false
                }
                true
            }
            .maxByOrNull { it.bounds?.bottom ?: 0 }
    }
}

internal object GeminiComposeSendNodeMatcher {
    private val NON_ALPHANUMERIC_REGEX = Regex("[^\\p{L}\\p{N}]+")

    val EXCLUDED_KOREAN_SUBSTRINGS = listOf(
        "마이크",
        "음성",
        "녹음",
        "중지"
    )

    val EXCLUDED_ENGLISH_TOKENS = setOf(
        "mic",
        "microphone",
        "voice",
        "live",
        "stop"
    )

    fun isExcluded(labels: Sequence<String>): Boolean {
        return labels.any(::isExcludedLabel)
    }

    fun isExcluded(labels: Iterable<String>): Boolean {
        return labels.any(::isExcludedLabel)
    }

    fun isExcludedLabel(rawLabel: String): Boolean {
        val normalized = rawLabel.trim().lowercase()
        if (normalized.isEmpty()) return false

        if (EXCLUDED_KOREAN_SUBSTRINGS.any { normalized.contains(it) }) {
            return true
        }

        val tokens = normalized.split(NON_ALPHANUMERIC_REGEX)
        return tokens.any { it in EXCLUDED_ENGLISH_TOKENS }
    }
}

internal data class GeminiBlockingOverlayCandidate(
    val viewId: String = "",
    val text: String = "",
    val contentDescription: String = "",
    val isClickable: Boolean = false,
    val isEnabled: Boolean = true,
    val isInsideDiscoveryCard: Boolean = false,
    val isInsideOnboardingFooter: Boolean = false,
    val bounds: NodeBounds? = null
)

internal object OverlayDismissTriggerPolicy {
    const val MIN_OVERLAY_DISMISS_ATTEMPT = 2

    fun shouldCheckOverlay(attempt: Int): Boolean = attempt >= MIN_OVERLAY_DISMISS_ATTEMPT
}

internal object GeminiBlockingOverlayPolicy {
    val DISCOVERY_DISMISS_SECONDARY_LABELS = listOf(
        "나중에",
        "아니요",
        "닫기",
        "건너뛰기",
        "Not now",
        "No thanks",
        "Dismiss",
        "Close",
        "Skip"
    )

    val DISCOVERY_CONFIRM_PRIMARY_LABELS = listOf(
        "확인",
        "알겠습니다",
        "계속",
        "닫기",
        "OK",
        "Got it",
        "Continue",
        "Dismiss",
        "Close"
    )

    val ONBOARDING_PROGRESS_LABELS = listOf(
        "더보기",
        "동의",
        "사용",
        "시작하기",
        "계속",
        "확인",
        "More",
        "I agree",
        "Agree",
        "Use Gemini",
        "Get started",
        "Continue",
        "OK"
    )

    val GENERIC_OVERLAY_NATIVE_SEARCH_LABELS: List<String> = (
        DISCOVERY_DISMISS_SECONDARY_LABELS +
            DISCOVERY_CONFIRM_PRIMARY_LABELS +
            ONBOARDING_PROGRESS_LABELS
        ).distinct()

    private val SECONDARY_LABEL_SET = DISCOVERY_DISMISS_SECONDARY_LABELS.map { it.lowercase() }.toSet()
    private val PRIMARY_LABEL_SET = DISCOVERY_CONFIRM_PRIMARY_LABELS.map { it.lowercase() }.toSet()
    private val ONBOARDING_LABEL_SET = ONBOARDING_PROGRESS_LABELS.map { it.lowercase() }.toSet()
    private val SECONDARY_BUTTON_IDS = GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_SECONDARY_BUTTON_IDS
        .map { it.lowercase() }.toSet()
    private val PRIMARY_BUTTON_IDS = GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_PRIMARY_BUTTON_IDS
        .map { it.lowercase() }.toSet()

    fun selectDismissCandidate(
        candidates: List<GeminiBlockingOverlayCandidate>
    ): GeminiBlockingOverlayCandidate? {
        val actionable = candidates.filter {
            it.isClickable &&
                it.isEnabled &&
                !isForbiddenOverlayCandidate(it)
        }
        if (actionable.isEmpty()) return null

        // 1순위: 디스커버리/프로모션 카드의 부정/닫기(secondary) 버튼 우선 선택 (결제/업그레이드 오클릭 방지)
        actionable.firstOrNull { candidate ->
            val idLower = candidate.viewId.trim().lowercase()
            (candidate.isInsideDiscoveryCard || idLower in SECONDARY_BUTTON_IDS) &&
                (idLower in SECONDARY_BUTTON_IDS || !candidate.isInsideOnboardingFooter) &&
                matchesAnyExact(candidate, SECONDARY_LABEL_SET)
        }?.let { return it }

        // 2순위: 디스커버리/정책 위반 카드의 안전한 확인(primary) 버튼 선택 (업그레이드/구독 문구는 제외)
        actionable.firstOrNull { candidate ->
            val idLower = candidate.viewId.trim().lowercase()
            (candidate.isInsideDiscoveryCard || idLower in PRIMARY_BUTTON_IDS) &&
                matchesAnyExact(candidate, PRIMARY_LABEL_SET)
        }?.let { return it }

        // 3순위: 온보딩 화면 하단 푸터 바 내부 버튼만 허용 (본문 카드 펼치기 아이콘 desc='더보기' 오클릭 차단)
        return actionable.firstOrNull { candidate ->
            candidate.isInsideOnboardingFooter &&
                matchesAnyExact(candidate, ONBOARDING_LABEL_SET)
        }
    }

    /**
     * 알려진 오버레이 컨테이너 ID가 바뀐 미래 UI에 대비한 Tier 2 ID 독립 폴백 선택기입니다.
     * 화면 하단 절반(온보딩 진행 문구는 하단 25% 푸터 밴드)의 안전한 닫기/확인 버튼만 허용하고
     * 업그레이드/구독/설정/펼치기 아이콘 오클릭을 엄격히 차단합니다.
     */
    fun selectGenericFallbackCandidate(
        candidates: List<GeminiBlockingOverlayCandidate>,
        rootBounds: NodeBounds?
    ): GeminiBlockingOverlayCandidate? {
        if (rootBounds == null) return null
        val rootHeight = rootBounds.bottom - rootBounds.top
        if (rootHeight <= 0) return null

        val bottomHalfTop = rootBounds.top + rootHeight / 2
        val bottomFooterTop = rootBounds.top + (rootHeight * 3) / 4

        val actionable = candidates.filter { candidate ->
            val bounds = candidate.bounds ?: return@filter false
            candidate.isClickable &&
                candidate.isEnabled &&
                bounds.top >= bottomHalfTop &&
                !isForbiddenOverlayCandidate(candidate) &&
                !GeminiNegativeInvariants.isExpandIconViewId(candidate.viewId)
        }
        if (actionable.isEmpty()) return null

        actionable
            .filter { matchesAnyExact(it, SECONDARY_LABEL_SET) }
            .maxByOrNull { it.bounds?.bottom ?: 0 }
            ?.let { return it }

        actionable
            .filter { matchesAnyExact(it, PRIMARY_LABEL_SET) }
            .maxByOrNull { it.bounds?.bottom ?: 0 }
            ?.let { return it }

        return actionable
            .filter { candidate ->
                val bounds = candidate.bounds ?: return@filter false
                bounds.top >= bottomFooterTop && matchesAnyExact(candidate, ONBOARDING_LABEL_SET)
            }
            .maxByOrNull { it.bounds?.bottom ?: 0 }
    }

    private fun isForbiddenOverlayCandidate(candidate: GeminiBlockingOverlayCandidate): Boolean {
        return GeminiNegativeInvariants.isForbiddenOverlayActionLabel(candidate.text) ||
            GeminiNegativeInvariants.isForbiddenOverlayActionLabel(candidate.contentDescription)
    }

    private fun matchesAnyExact(
        candidate: GeminiBlockingOverlayCandidate,
        normalizedLabels: Set<String>
    ): Boolean {
        val text = candidate.text.trim().lowercase()
        if (text.isNotEmpty() && text in normalizedLabels) return true
        val desc = candidate.contentDescription.trim().lowercase()
        return desc.isNotEmpty() && desc in normalizedLabels
    }
}

internal object NewChatTransitionSettlePolicy {
    const val MIN_SETTLE_MS = 80L
    const val MAX_SETTLE_MS = 260L
    const val FALLBACK_READY_MIN_MS = 120L
    const val POLL_INTERVAL_MS = 40L

    /**
     * '새 채팅' 클릭 직후 고정 대기 대신 실제 빈 새 채팅방(Zero State) 전환 완료를 확인해 즉시 통과합니다.
     * 클릭 직후 Zero State ViewModel 리셋 과도기 오판을 막기 위해 최소 80ms를 보장하고, 상한(260ms)을 넘기면 통과합니다.
     */
    fun isTransitionSettled(
        elapsedMs: Long,
        isRegularZeroState: Boolean,
        hasToolbarNewChat: Boolean,
        hasInputNode: Boolean
    ): Boolean {
        if (elapsedMs < MIN_SETTLE_MS) return false
        if (isRegularZeroState) return true
        if (!hasToolbarNewChat && hasInputNode && elapsedMs >= FALLBACK_READY_MIN_MS) return true
        return elapsedMs >= MAX_SETTLE_MS
    }
}
