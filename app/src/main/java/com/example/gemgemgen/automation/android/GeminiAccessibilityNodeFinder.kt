// 역할: 공통 NodeFinder 기반의 얇은 Android 접근성 어댑터로서 화면 상태 관찰(observeScreen), 3계층 ID 독립 탐색(전송 슬롯·상단 툴바·차단 오버레이), 서브트리 가지치기 적용 사이드바 '채팅' FAB 어댑터를 제공합니다.
package com.example.gemgemgen.automation.android

import android.view.accessibility.AccessibilityNodeInfo
import com.example.gemgemgen.core.AppDefaults

internal class GeminiAccessibilityNodeFinder(
    rootProvider: () -> AccessibilityNodeInfo?,
    private val inputResourceId: String
) : BaseAccessibilityNodeFinder(rootProvider, GEMINI_ACCESSIBILITY_PACKAGES) {
    private val inputViewIds = (listOf(
        inputResourceId
    ) + GeminiNodeDescriptors.Input.DEFAULT_INPUT_VIEW_IDS).distinct()

    fun observeScreen(): GeminiScreenObservation {
        val root = rootProvider() ?: return GeminiScreenObservation.EMPTY
        if (GeminiBlockingOverlayAdapter.hasKnownBlockingOverlay(root, ::isTargetPackage)) {
            return GeminiScreenObservation(hasBlockingOverlay = true)
        }
        if (isSidebarOpenInRoot(root)) {
            return GeminiScreenObservation(isSidebarOpen = true)
        }

        val zeroStateContainer = findFirstNodeByViewIds(root, ZERO_STATE_CONTAINER_IDS)
        val hasZeroStateContainer = zeroStateContainer != null
        val hasStopButton = findFirstNodeByViewIds(root, STOP_CONTAINER_IDS) != null

        val toolbarSignals = readToolbarSignals(root)
        val inputNode = findInputNode()
        val hasInputNode = inputNode != null
        val hasEmptyInputNode = inputNode != null && isInputNodeEffectivelyEmpty(inputNode)

        val isLikelyActiveThread = hasStopButton ||
            toolbarSignals.hasNewChatButton ||
            toolbarSignals.hasMoreOptionsButton
        val hasActiveTempChatBanner = if (isLikelyActiveThread) {
            false
        } else {
            detectActiveTempChatBanner(root, zeroStateContainer)
        }

        return GeminiScreenObservation(
            hasBlockingOverlay = false,
            isSidebarOpen = false,
            hasZeroStateContainer = hasZeroStateContainer,
            hasToolbarTempChatButton = toolbarSignals.hasTempChatButton,
            hasToolbarNewChatButton = toolbarSignals.hasNewChatButton,
            hasToolbarMoreOptionsButton = toolbarSignals.hasMoreOptionsButton,
            hasActiveTempChatBanner = hasActiveTempChatBanner,
            hasInputNode = hasInputNode,
            hasEmptyInputNode = hasEmptyInputNode,
            hasStopButton = hasStopButton
        )
    }

    private data class ToolbarSignals(
        val hasToolbarContainer: Boolean,
        val hasTempChatButton: Boolean = false,
        val hasNewChatButton: Boolean = false,
        val hasMoreOptionsButton: Boolean = false
    )

    private fun readToolbarSignals(root: AccessibilityNodeInfo): ToolbarSignals {
        val toolbarNode = findFirstNodeByViewIds(root, GeminiNodeDescriptors.AccountSwitch.DEFAULT_TOOLBAR_IDS)
        if (toolbarNode != null) {
            var hasTempChat = false
            var hasNewChat = false
            var hasMoreOptions = false
            for (node in AccessibilityNodeTraversal.lazyTraverse(toolbarNode, ::isTargetPackage)) {
                if (!hasTempChat && TEMP_CHAT_CANDIDATES.any { node.matchesExactTextOrDescription(it) }) {
                    hasTempChat = true
                }
                if (!hasNewChat && TOOLBAR_NEW_CHAT_CANDIDATES.any { node.matchesExactTextOrDescription(it) }) {
                    hasNewChat = true
                }
                if (!hasMoreOptions && MORE_OPTIONS_CANDIDATES.any { node.matchesExactTextOrDescription(it) }) {
                    hasMoreOptions = true
                }
                if (hasNewChat && hasMoreOptions) break
            }
            return ToolbarSignals(
                hasToolbarContainer = true,
                hasTempChatButton = hasTempChat,
                hasNewChatButton = hasNewChat,
                hasMoreOptionsButton = hasMoreOptions
            )
        }

        // Tier 2 (툴바 View ID 변경 내성): 상단 20% 영역에서만 네이티브 텍스트 인덱스로 툴바 신호를 판별합니다.
        val rootBounds = root.nodeBounds() ?: return ToolbarSignals(hasToolbarContainer = false)
        val hasTempChat = hasExactCandidateInTopBand(root, rootBounds, TEMP_CHAT_CANDIDATES)
        val hasNewChat = hasExactCandidateInTopBand(root, rootBounds, TOOLBAR_NEW_CHAT_CANDIDATES)
        val hasMoreOptions = hasExactCandidateInTopBand(root, rootBounds, MORE_OPTIONS_CANDIDATES)
        return ToolbarSignals(
            hasToolbarContainer = false,
            hasTempChatButton = hasTempChat,
            hasNewChatButton = hasNewChat,
            hasMoreOptionsButton = hasMoreOptions
        )
    }

    private fun hasExactCandidateInTopBand(
        root: AccessibilityNodeInfo,
        rootBounds: NodeBounds,
        candidates: List<String>
    ): Boolean {
        for (candidate in candidates) {
            val matched = findNodesByText(root, candidate).any { node ->
                node.matchesExactTextOrDescription(candidate) &&
                    GeminiToolbarRegionPolicy.isInsideTopToolbarBand(node.nodeBounds(), rootBounds)
            }
            if (matched) return true
        }
        return false
    }

    private fun detectActiveTempChatBanner(
        root: AccessibilityNodeInfo,
        zeroStateContainer: AccessibilityNodeInfo?
    ): Boolean {
        val contentSheet = findNodeByViewId(root, GeminiNodeDescriptors.ZeroState.ZERO_STATE_CONTENT_SHEET)
            ?: zeroStateContainer
        if (contentSheet != null) {
            return AccessibilityNodeTraversal.lazyTraverse(contentSheet, ::isTargetPackage)
                .any { node ->
                    val text = node.text?.toString().orEmpty()
                    val desc = node.contentDescription?.toString().orEmpty()
                    GeminiNegativeInvariants.containsActiveTempChatBanner(text) ||
                        GeminiNegativeInvariants.containsActiveTempChatBanner(desc)
                }
        }

        // Zero State 컨테이너 ID가 변경된 경우에도 툴바 외부 본문의 임시 채팅 배너를 감지합니다.
        val rootBounds = root.nodeBounds()
        for (keyword in ACTIVE_TEMP_CHAT_BANNER_KEYWORDS) {
            val matched = findNodesByText(root, keyword).any { node ->
                if (GeminiToolbarRegionPolicy.isInsideTopToolbarBand(node.nodeBounds(), rootBounds)) {
                    return@any false
                }
                val text = node.text?.toString().orEmpty()
                val desc = node.contentDescription?.toString().orEmpty()
                GeminiNegativeInvariants.containsActiveTempChatBanner(text) ||
                    GeminiNegativeInvariants.containsActiveTempChatBanner(desc)
            }
            if (matched) return true
        }
        return false
    }

    fun findInputNode(): AccessibilityNodeInfo? =
        findInputNodeBy(viewIds = inputViewIds, keywords = INPUT_KEYWORDS)

    fun findSendNode(attempt: Int = 1): AccessibilityNodeInfo? =
        cachedNode("send") { root ->
            // 1) Fast Path: 정상 전송 가능 상태에서는 Compose 전송 컨테이너 1회 조회만으로 즉시 반환
            for (containerId in COMPOSE_SEND_CONTAINER_IDS) {
                val container = findNodeByViewId(root, containerId) ?: continue
                return@cachedNode findClickableComposeSendChild(container)
            }

            // 2) Slot Inspection: 단일 앵커(INPUT_BUTTON_CONTAINER)로 우측 버튼 슬롯 상태를 정확히 판별
            val slotContainer = findFirstNodeByViewIds(root, SEND_SLOT_CONTAINER_IDS)
            val slotResult = inspectSendSlotContainer(slotContainer)
            when (slotResult.state) {
                GeminiSendSlotState.READY_COMPOSE_SEND -> {
                    val idx = slotResult.readyChildIndex ?: return@cachedNode null
                    return@cachedNode slotResult.clickableNodes.getOrNull(idx)
                }
                GeminiSendSlotState.PENDING_COMPOSE_SEND,
                GeminiSendSlotState.BLOCKED_BY_STOP_BUTTON,
                GeminiSendSlotState.WAITING_VOICE_TO_SEND_TRANSITION -> {
                    // 신규 Compose 슬롯이 존재하지만 아직 전송 불가/전환 대기/중지 상태이므로
                    // 레거시 ID·텍스트 인덱스·전체 화면 DFS 폴백을 완전히 차단합니다.
                    return@cachedNode null
                }
                GeminiSendSlotState.UNKNOWN_LAYOUT -> Unit
            }

            // 3) Scoped & Throttled Fallback: 슬롯 자체가 없는 구형 UI/예외 화면에서만 최소 비용 순서로 탐색
            val inputBarContainer = findFirstNodeByViewIds(root, INPUT_BAR_CONTAINER_IDS)
            val steps = GeminiSendLookupPolicy.allowedFallbackSteps(
                slotState = slotResult.state,
                hasInputBarContainer = inputBarContainer != null,
                attempt = attempt
            )
            for (step in steps) {
                val found = when (step) {
                    GeminiSendFallbackStep.LEGACY_VIEW_ID -> findLegacySendNodeByViewId(root)
                    GeminiSendFallbackStep.INPUT_BAR_SCOPED_KEYWORD ->
                        inputBarContainer?.let { findSendNodeInScope(it, reverse = true) }
                    GeminiSendFallbackStep.NATIVE_TEXT_INDEX -> findSendNodeByNativeTextIndex(root)
                    GeminiSendFallbackStep.REVERSE_FULL_DFS -> findSendNodeInScope(root, reverse = true)
                }
                if (found != null) return@cachedNode found
            }
            null
        }

    private class SendSlotNodeInspection(
        val state: GeminiSendSlotState,
        val readyChildIndex: Int? = null,
        val clickableNodes: List<AccessibilityNodeInfo> = emptyList()
    )

    private fun inspectSendSlotContainer(slotContainer: AccessibilityNodeInfo?): SendSlotNodeInspection {
        if (slotContainer == null) {
            return SendSlotNodeInspection(state = GeminiSendSlotState.UNKNOWN_LAYOUT)
        }
        val slotChildren = mutableListOf<GeminiSendSlotChild>()
        val clickableNodes = mutableListOf<AccessibilityNodeInfo>()

        for (node in AccessibilityNodeTraversal.lazyTraverse(slotContainer, ::isTargetPackage)) {
            if (node === slotContainer) continue
            val viewId = node.viewIdResourceName?.trim().orEmpty()
            val labels = collectNodeLabels(node)
            val isClickableNode = node.isClickable
            val isKnownContainer = viewId in COMPOSE_SEND_CONTAINER_IDS ||
                viewId in STOP_CONTAINER_IDS ||
                viewId in VOICE_CONTAINER_IDS
            if (!isClickableNode && !isKnownContainer && labels.isEmpty()) continue

            slotChildren.add(
                GeminiSendSlotChild(
                    viewId = viewId,
                    labels = labels,
                    isClickable = isClickableNode,
                    isEnabled = node.isEnabled
                )
            )
            clickableNodes.add(node)
        }

        val inspection = GeminiSendSlotInspector.inspect(
            hasSlotContainer = true,
            children = slotChildren
        )
        return SendSlotNodeInspection(
            state = inspection.state,
            readyChildIndex = inspection.readyChildIndex,
            clickableNodes = clickableNodes
        )
    }

    private fun findClickableComposeSendChild(container: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        return AccessibilityNodeTraversal.lazyTraverse(container, ::isTargetPackage)
            .firstOrNull { node ->
                node !== container &&
                    node.isClickable &&
                    node.isEnabled &&
                    !isExcludedComposeSendNode(node)
            }
    }

    private fun isExcludedComposeSendNode(node: AccessibilityNodeInfo): Boolean {
        val labels = AccessibilityNodeTraversal.lazyTraverse(node, ::isTargetPackage)
            .flatMap { candidate ->
                sequenceOf(
                    candidate.text?.toString(),
                    candidate.contentDescription?.toString()
                )
            }
            .filterNotNull()
        return GeminiComposeSendNodeMatcher.isExcluded(labels)
    }

    private fun collectNodeLabels(node: AccessibilityNodeInfo): List<String> {
        val labels = mutableListOf<String>()
        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(labels::add)
        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(labels::add)
        return labels
    }

    private fun findFirstNodeByViewIds(
        root: AccessibilityNodeInfo,
        viewIds: List<String>
    ): AccessibilityNodeInfo? {
        for (viewId in viewIds) {
            findNodeByViewId(root, viewId)?.let { return it }
        }
        return null
    }

    private fun findLegacySendNodeByViewId(root: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        findFirstNodeByViewIds(root, SEND_VIEW_IDS)

    private fun findSendNodeByNativeTextIndex(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (keyword in SEND_KEYWORDS) {
            val match = findNodesByText(root, keyword).firstOrNull { node ->
                node.matchesExactTextOrDescription(keyword) && !isExcludedComposeSendNode(node)
            }
            if (match != null) return match
        }
        return null
    }

    private fun findSendNodeInScope(
        scopeRoot: AccessibilityNodeInfo,
        reverse: Boolean
    ): AccessibilityNodeInfo? {
        return traverseTargetPackage(scopeRoot, reverse = reverse).firstOrNull { node ->
            SEND_KEYWORD_SET.any { keyword ->
                node.matchesExactTextOrDescription(keyword)
            } && !isExcludedComposeSendNode(node)
        }
    }

    fun findNodeByTextOrDescription(value: String): AccessibilityNodeInfo? =
        cachedNode("text_$value") { root ->
            findFirstNodeContainingTextOrDescription(root, value)
        }

    fun findBlockingOverlayDismissNode(allowGenericFallback: Boolean = false): AccessibilityNodeInfo? {
        val root = rootProvider() ?: return null
        GeminiBlockingOverlayAdapter.findDismissNodeInRoots(
            roots = listOf(root),
            isTargetPackage = ::isTargetPackage,
            maxAncestorDepth = MAX_OVERLAY_ANCESTOR_DEPTH,
            allowGenericFallback = false
        )?.let { return it }

        if (!allowGenericFallback || isSidebarOpenInRoot(root) || findInputNode() != null) {
            return null
        }
        return GeminiBlockingOverlayAdapter.findDismissNodeInRoots(
            roots = listOf(root),
            isTargetPackage = ::isTargetPackage,
            maxAncestorDepth = MAX_OVERLAY_ANCESTOR_DEPTH,
            allowGenericFallback = true
        )
    }

    fun isSidebarOpen(): Boolean {
        val root = rootProvider() ?: return false
        return isSidebarOpenInRoot(root)
    }

    fun hasInitialScreenReady(): Boolean {
        val root = rootProvider() ?: return false
        return findFirstNodeByViewIds(root, INITIAL_READY_VIEW_IDS) != null
    }

    fun isRegularEmptyZeroState(): Boolean {
        return GeminiScreenClassifier.classify(observeScreen()) == GeminiScreenState.RegularEmptyZeroState
    }

    private fun isInputNodeEffectivelyEmpty(inputNode: AccessibilityNodeInfo): Boolean {
        val text = inputNode.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return true
        val hint = inputNode.hintText?.toString()?.trim().orEmpty()
        if (hint.isNotEmpty() && text.equals(hint, ignoreCase = true)) return true
        return EMPTY_INPUT_PLACEHOLDER_SET.contains(text.lowercase())
    }

    private fun isSidebarOpenInRoot(root: AccessibilityNodeInfo): Boolean {
        val hasDrawer = GeminiNodeDescriptors.AccountSwitch.DEFAULT_SIDEBAR_DRAWER_CONTAINER_IDS
            .any { viewId -> findNodeByViewId(root, viewId) != null }
        if (hasDrawer) return true

        val closeSidebarNodes = findNodesByText(root, CLOSE_SIDEBAR_DESCRIPTION)
        return closeSidebarNodes.any { it.matchesExactTextOrDescription(CLOSE_SIDEBAR_DESCRIPTION) }
    }

    fun findOpenSidebarNode(): AccessibilityNodeInfo? =
        cachedNode("open_sidebar") { root ->
            for (toolbarId in GeminiNodeDescriptors.AccountSwitch.DEFAULT_TOOLBAR_IDS) {
                val toolbar = findNodeByViewId(root, toolbarId) ?: continue
                val match = AccessibilityNodeTraversal.lazyTraverse(toolbar, ::isTargetPackage)
                    .firstOrNull { node ->
                        node.matchesTextOrDescription(OPEN_SIDEBAR_DESCRIPTION)
                    }
                if (match != null) return@cachedNode match
            }

            findFirstNodeContainingTextOrDescription(root, OPEN_SIDEBAR_DESCRIPTION)
        }

    fun findToolbarNewChatNode(): AccessibilityNodeInfo? =
        cachedNode("toolbar_new_chat") { root ->
            // Tier 1: 알려진 툴바 컨테이너 내부 단일 스캔 (임시 채팅 진입 버튼 노출 시 즉시 null)
            var hasAnyKnownToolbar = false
            for (toolbarId in GeminiNodeDescriptors.AccountSwitch.DEFAULT_TOOLBAR_IDS) {
                val toolbar = findNodeByViewId(root, toolbarId) ?: continue
                hasAnyKnownToolbar = true
                var hasTempChatInToolbar = false
                var newChatMatch: AccessibilityNodeInfo? = null
                for (node in AccessibilityNodeTraversal.lazyTraverse(toolbar, ::isTargetPackage)) {
                    if (TEMP_CHAT_CANDIDATES.any { node.matchesExactTextOrDescription(it) }) {
                        hasTempChatInToolbar = true
                        break
                    }
                    if (newChatMatch == null && TOOLBAR_NEW_CHAT_CANDIDATES.any { candidate ->
                            node.matchesExactTextOrDescription(candidate)
                        }
                    ) {
                        newChatMatch = node
                    }
                }
                if (hasTempChatInToolbar) return@cachedNode null
                if (newChatMatch != null) return@cachedNode newChatMatch
            }
            if (hasAnyKnownToolbar) return@cachedNode null

            // Tier 2 (툴바 View ID 변경 내성): 상단 20% 밴드에서만 임시 채팅 차단 후 '새 채팅' 탐색
            val rootBounds = root.nodeBounds() ?: return@cachedNode null
            if (hasExactCandidateInTopBand(root, rootBounds, TEMP_CHAT_CANDIDATES)) {
                return@cachedNode null
            }
            val drawerIds = GeminiNodeDescriptors.AccountSwitch.DEFAULT_SIDEBAR_DRAWER_CONTAINER_IDS
            for (candidate in TOOLBAR_NEW_CHAT_CANDIDATES) {
                val match = findNodesByText(root, candidate).firstOrNull { node ->
                    node.matchesExactTextOrDescription(candidate) &&
                        GeminiToolbarRegionPolicy.isInsideTopToolbarBand(node.nodeBounds(), rootBounds) &&
                        !hasAncestorWithViewIds(node, drawerIds, MAX_TOOLBAR_ANCESTOR_DEPTH)
                }
                if (match != null) return@cachedNode match
            }
            null
        }

    fun findSidebarNewChatNode(assumeSidebarOpen: Boolean = false): AccessibilityNodeInfo? {
        return SIDEBAR_NEW_CHAT_PRIORITY.firstNotNullOfOrNull { priority ->
            when (priority) {
                GeminiSidebarNewChatPriority.HYDROGEN_CHAT_FAB ->
                    findSidebarChatFabNode(assumeSidebarOpen = assumeSidebarOpen)
                GeminiSidebarNewChatPriority.LEGACY_NEAREST_SEARCH ->
                    findNewChatNearestToSearch()
            }
        }
    }

    private fun findSidebarDrawerContainer(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        return GeminiNodeDescriptors.AccountSwitch.DEFAULT_SIDEBAR_DRAWER_CONTAINER_IDS
            .firstNotNullOfOrNull { viewId -> findNodeByViewId(root, viewId) }
    }

    fun findNewChatNearestToSearch(): AccessibilityNodeInfo? {
        val root = rootProvider() ?: return null
        val drawerNode = findSidebarDrawerContainer(root)
        // 드로어 컨테이너로 탐색 범위를 제한해, 배경 툴바의 숨겨진 '새 채팅' 버튼이
        // '채팅 검색' 아이콘 바로 뒤(근거리)에 겹쳐 오선택되는 현상을 차단합니다.
        val searchRoot = drawerNode ?: root
        val searchNode = findFirstNodeContainingTextOrDescription(searchRoot, SEARCH_CHAT_DESCRIPTION) ?: return null
        val searchBounds = searchNode.nodeBounds() ?: return null

        val nativeCandidates = findNodesByText(searchRoot, NEW_CHAT_DESCRIPTION)
        val candidateSequence = if (nativeCandidates.isNotEmpty()) {
            nativeCandidates.asSequence()
        } else {
            traverseTargetPackage(searchRoot)
        }
        val candidateBoundsSequence = candidateSequence
            .filter { node ->
                node.matchesTextOrDescription(NEW_CHAT_DESCRIPTION) &&
                    (drawerNode != null || !isInsideToolbar(node))
            }
            .mapNotNull { node -> node.nodeBounds()?.let { node to it } }

        return NearestNodeSelector.nearestTo(
            anchor = searchBounds,
            candidates = candidateBoundsSequence
        ) { it.second }?.first
    }

    fun findSidebarChatFabNode(assumeSidebarOpen: Boolean = false): AccessibilityNodeInfo? {
        val root = rootProvider() ?: return null
        val drawerNode = findSidebarDrawerContainer(root)

        if (drawerNode == null && !assumeSidebarOpen) {
            if (!isSidebarOpenInRoot(root)) return null
        }

        val searchRoot = drawerNode ?: root
        return GeminiSidebarNewChatFabAdapter.findInRoot(
            searchRoot = searchRoot,
            isTargetPackage = ::isTargetPackage,
            labelCandidates = SIDEBAR_NEW_CHAT_FAB_LABELS,
            chatModeToggleIds = GeminiNodeDescriptors.Input.CHAT_MODE_TOGGLE_IDS,
            maxFabAncestorDepth = MAX_FAB_ANCESTOR_DEPTH,
            maxChatModeToggleDepth = MAX_CHAT_MODE_TOGGLE_ANCESTOR_DEPTH
        )
    }

    private fun isInsideToolbar(node: AccessibilityNodeInfo): Boolean {
        return hasAncestorWithViewIds(
            node = node,
            viewIds = GeminiNodeDescriptors.AccountSwitch.DEFAULT_TOOLBAR_IDS,
            maxDepth = MAX_TOOLBAR_ANCESTOR_DEPTH
        )
    }

    private fun hasAncestorWithViewIds(
        node: AccessibilityNodeInfo,
        viewIds: List<String>,
        maxDepth: Int
    ): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < maxDepth) {
            val viewId = current.viewIdResourceName?.trim().orEmpty()
            if (viewId.isNotEmpty() && viewIds.any { it.equals(viewId, ignoreCase = true) }) {
                return true
            }
            current = current.parent
            depth++
        }
        return false
    }

    fun findSidebarScrollableNode(assumeSidebarOpen: Boolean = false): AccessibilityNodeInfo? {
        val root = rootProvider() ?: return null
        val rootBounds = root.nodeBounds()

        if (!assumeSidebarOpen) {
            val closeSidebarNodes = findNodesByText(root, CLOSE_SIDEBAR_DESCRIPTION)
            val geminiTitleNodes = findNodesByText(root, "Gemini")
            val hasSidebarSignal = closeSidebarNodes.any { it.matchesTextOrDescription(CLOSE_SIDEBAR_DESCRIPTION) } ||
                geminiTitleNodes.any { it.matchesTextOrDescription("Gemini") && it.nodeBounds()?.isLikelySidebarHeader(rootBounds) == true }

            if (!hasSidebarSignal) return null
        }

        return traverseTargetPackage(root)
            .filter { it.isScrollable }
            .mapNotNull { node -> node.nodeBounds()?.let { node to it } }
            .filter { (_, bounds) -> bounds.isLikelySidebarScrollable(rootBounds = rootBounds) }
            .maxByOrNull { (_, bounds) -> bounds.area }
            ?.first
    }

    private fun NodeBounds.isLikelySidebarScrollable(
        rootBounds: NodeBounds?
    ): Boolean {
        if (width <= 0 || height <= 0) return false
        if (rootBounds == null) return true

        val tallEnoughForSidebarList = height >= rootBounds.height / 3
        val startsNearLeftEdge = left <= rootBounds.left + rootBounds.width / 4
        val centerIsNotOnRightPane = centerX <= rootBounds.centerX + 16

        return tallEnoughForSidebarList && startsNearLeftEdge && centerIsNotOnRightPane
    }

    private fun NodeBounds.isLikelySidebarHeader(rootBounds: NodeBounds?): Boolean {
        if (rootBounds == null) return true

        return top <= rootBounds.top + rootBounds.height / 8 &&
            left <= rootBounds.left + rootBounds.width / 2 &&
            centerX <= rootBounds.centerX
    }

    private val NodeBounds.width: Int
        get() = right - left

    private val NodeBounds.height: Int
        get() = bottom - top

    private val NodeBounds.area: Long
        get() = width.toLong() * height.toLong()

    internal companion object {
        const val OPEN_SIDEBAR_DESCRIPTION = "사이드바 열기"
        const val SEARCH_CHAT_DESCRIPTION = "채팅 검색"
        const val NEW_CHAT_DESCRIPTION = "새 채팅"
        const val CLOSE_SIDEBAR_DESCRIPTION = "사이드바 닫기"
        val TOOLBAR_NEW_CHAT_CANDIDATES = GeminiNegativeInvariants.TOOLBAR_NEW_CHAT_CANDIDATES
        val TEMP_CHAT_CANDIDATES = GeminiNegativeInvariants.TEMP_CHAT_CANDIDATES
        val MORE_OPTIONS_CANDIDATES = GeminiNegativeInvariants.MORE_OPTIONS_CANDIDATES
        val ACTIVE_TEMP_CHAT_BANNER_KEYWORDS = GeminiNegativeInvariants.ACTIVE_TEMP_CHAT_BANNER_KEYWORDS
        val EMPTY_INPUT_PLACEHOLDER_SET = GeminiNegativeInvariants.EMPTY_INPUT_PLACEHOLDER_SET
        val INPUT_KEYWORDS = listOf("프롬프트", "메시지")
        val SEND_KEYWORDS = GeminiNegativeInvariants.SEND_KEYWORDS
        private val SEND_KEYWORD_SET = SEND_KEYWORDS.map { it.trim().lowercase() }.toSet()
        val SEND_VIEW_IDS = GeminiNodeDescriptors.Send.DEFAULT_SEND_VIEW_IDS
        val COMPOSE_SEND_CONTAINER_IDS = GeminiNodeDescriptors.Send.DEFAULT_COMPOSE_SEND_CONTAINER_IDS
        val SEND_SLOT_CONTAINER_IDS = GeminiNodeDescriptors.Send.DEFAULT_SEND_SLOT_CONTAINER_IDS
        val STOP_CONTAINER_IDS = GeminiNodeDescriptors.Send.DEFAULT_STOP_CONTAINER_IDS
        val VOICE_CONTAINER_IDS = GeminiNodeDescriptors.Send.DEFAULT_VOICE_CONTAINER_IDS
        val INPUT_BAR_CONTAINER_IDS = GeminiNodeDescriptors.Input.DEFAULT_INPUT_BAR_CONTAINER_IDS
        val ZERO_STATE_CONTAINER_IDS = GeminiNodeDescriptors.ZeroState.DEFAULT_ZERO_STATE_CONTAINER_IDS
        private val INITIAL_READY_VIEW_IDS = (
            GeminiNodeDescriptors.AccountSwitch.DEFAULT_TOOLBAR_IDS +
                GeminiNodeDescriptors.AccountSwitch.DEFAULT_SIDEBAR_DRAWER_CONTAINER_IDS +
                GeminiNodeDescriptors.Input.DEFAULT_INPUT_VIEW_IDS +
                ZERO_STATE_CONTAINER_IDS
            ).distinct()
        val SIDEBAR_NEW_CHAT_FAB_LABELS = GeminiNegativeInvariants.SIDEBAR_NEW_CHAT_FAB_LABELS
        val SIDEBAR_NEW_CHAT_PRIORITY = listOf(
            GeminiSidebarNewChatPriority.HYDROGEN_CHAT_FAB,
            GeminiSidebarNewChatPriority.LEGACY_NEAREST_SEARCH
        )
        private const val MAX_FAB_ANCESTOR_DEPTH = 4
        private const val MAX_CHAT_MODE_TOGGLE_ANCESTOR_DEPTH = 6
        private const val MAX_TOOLBAR_ANCESTOR_DEPTH = 10
        private const val MAX_OVERLAY_ANCESTOR_DEPTH = 4

        val GEMINI_ACCESSIBILITY_PACKAGES = setOf(
            AppDefaults.GEMINI_PACKAGE_NAME,
            AppDefaults.GOOGLE_QUICK_SEARCH_BOX_PACKAGE_NAME
        )
    }
}

internal object GeminiSidebarNewChatFabAdapter {
    fun findInRoot(
        searchRoot: AccessibilityNodeInfo,
        isTargetPackage: (CharSequence?) -> Boolean,
        labelCandidates: List<String> = GeminiNegativeInvariants.SIDEBAR_NEW_CHAT_FAB_LABELS,
        chatModeToggleIds: List<String> = GeminiNodeDescriptors.Input.CHAT_MODE_TOGGLE_IDS,
        maxFabAncestorDepth: Int = 4,
        maxChatModeToggleDepth: Int = 6
    ): AccessibilityNodeInfo? {
        val normalizedLabels = labelCandidates.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        if (normalizedLabels.isEmpty()) return null

        val containerBounds = searchRoot.nodeBounds()
        val candidateToClickable = LinkedHashMap<GeminiSidebarNewChatFabCandidate, AccessibilityNodeInfo>()
        val candidates = mutableListOf<GeminiSidebarNewChatFabCandidate>()

        for (node in AccessibilityNodeTraversal.lazyTraverseReverse(
            root = searchRoot,
            packageFilter = isTargetPackage,
            pruneSubtree = { current ->
                GeminiNegativeInvariants.isThreadItemViewId(current.viewIdResourceName?.trim().orEmpty())
            }
        )) {
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (text.lowercase() !in normalizedLabels && desc.lowercase() !in normalizedLabels) continue

            val clickable = AccessibilityNodeTraversal.findClickableNodeOrParent(node, maxFabAncestorDepth)
            val candidate = GeminiSidebarNewChatFabCandidate(
                text = text,
                contentDescription = desc,
                clickableViewId = clickable?.viewIdResourceName?.trim().orEmpty(),
                isClickable = clickable?.isClickable == true,
                isCheckable = clickable?.isCheckable == true,
                isInsideChatModeToggle = hasAncestorWithIds(node, chatModeToggleIds, maxChatModeToggleDepth),
                bounds = (clickable ?: node).nodeBounds()
            )
            if (clickable != null) {
                candidateToClickable[candidate] = clickable
            }
            candidates.add(candidate)
        }

        val matched = GeminiSidebarNewChatFabPolicy.findSidebarChatFabCandidate(
            candidates = candidates,
            containerBounds = containerBounds,
            labelCandidates = labelCandidates
        ) ?: return null

        return candidateToClickable[matched]
    }

    private fun hasAncestorWithIds(
        node: AccessibilityNodeInfo,
        viewIds: List<String>,
        maxDepth: Int
    ): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < maxDepth) {
            val viewId = current.viewIdResourceName?.trim().orEmpty()
            if (viewId.isNotEmpty() && viewIds.any { it.equals(viewId, ignoreCase = true) }) {
                return true
            }
            current = current.parent
            depth++
        }
        return false
    }
}

internal object GeminiBlockingOverlayAdapter {
    fun hasKnownBlockingOverlay(
        root: AccessibilityNodeInfo,
        isTargetPackage: (CharSequence?) -> Boolean
    ): Boolean {
        return findFirstByViewId(
            root = root,
            viewId = GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_BOTTOM_BUTTONS,
            isTargetPackage = isTargetPackage
        ) != null || findFirstByViewId(
            root = root,
            viewId = GeminiNodeDescriptors.Overlay.ONBOARDING_FOOTER_BUTTON_BAR,
            isTargetPackage = isTargetPackage
        ) != null
    }

    /**
     * Tier 1: 디스커버리 버튼 바 컨테이너와 온보딩 푸터 바 2개 ID만 네이티브 선확인해 정상 화면 비용을 최소화합니다.
     * Tier 2: allowGenericFallback=true 일 때만 ID 변경에 대비해 하단 영역의 안전한 닫기/확인 버튼을 탐색합니다.
     */
    fun findDismissNodeInRoots(
        roots: List<AccessibilityNodeInfo>,
        isTargetPackage: (CharSequence?) -> Boolean,
        maxAncestorDepth: Int = 4,
        allowGenericFallback: Boolean = false
    ): AccessibilityNodeInfo? {
        if (roots.isEmpty()) return null

        var discoveryBottom: AccessibilityNodeInfo? = null
        var onboardingFooter: AccessibilityNodeInfo? = null
        for (root in roots) {
            if (discoveryBottom == null) {
                discoveryBottom = findFirstByViewId(
                    root = root,
                    viewId = GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_BOTTOM_BUTTONS,
                    isTargetPackage = isTargetPackage
                )
            }
            if (onboardingFooter == null) {
                onboardingFooter = findFirstByViewId(
                    root = root,
                    viewId = GeminiNodeDescriptors.Overlay.ONBOARDING_FOOTER_BUTTON_BAR,
                    isTargetPackage = isTargetPackage
                )
            }
            if (discoveryBottom != null && onboardingFooter != null) break
        }

        if (discoveryBottom != null || onboardingFooter != null) {
            val candidateToClickable = LinkedHashMap<GeminiBlockingOverlayCandidate, AccessibilityNodeInfo>()
            val candidates = mutableListOf<GeminiBlockingOverlayCandidate>()

            fun collectFromContainer(
                container: AccessibilityNodeInfo,
                isInsideDiscoveryCard: Boolean,
                isInsideOnboardingFooter: Boolean
            ) {
                for (node in AccessibilityNodeTraversal.lazyTraverse(container, isTargetPackage)) {
                    val viewId = node.viewIdResourceName?.trim().orEmpty()
                    val text = node.text?.toString()?.trim().orEmpty()
                    val desc = node.contentDescription?.toString()?.trim().orEmpty()
                    if (viewId.isEmpty() && text.isEmpty() && desc.isEmpty()) continue

                    val clickable = AccessibilityNodeTraversal.findClickableNodeOrParent(node, maxAncestorDepth)
                        ?: continue
                    val candidate = GeminiBlockingOverlayCandidate(
                        viewId = viewId,
                        text = text,
                        contentDescription = desc,
                        isClickable = clickable.isClickable,
                        isEnabled = clickable.isEnabled,
                        isInsideDiscoveryCard = isInsideDiscoveryCard,
                        isInsideOnboardingFooter = isInsideOnboardingFooter,
                        bounds = clickable.nodeBounds()
                    )
                    candidateToClickable[candidate] = clickable
                    candidates.add(candidate)
                }
            }

            discoveryBottom?.let { collectFromContainer(it, isInsideDiscoveryCard = true, isInsideOnboardingFooter = false) }
            onboardingFooter?.let { collectFromContainer(it, isInsideDiscoveryCard = false, isInsideOnboardingFooter = true) }

            val matched = GeminiBlockingOverlayPolicy.selectDismissCandidate(candidates)
            if (matched != null) {
                return candidateToClickable[matched]
            }
        }

        if (!allowGenericFallback) return null
        return findGenericFallbackDismissNode(
            roots = roots,
            isTargetPackage = isTargetPackage,
            maxAncestorDepth = maxAncestorDepth
        )
    }

    private fun findGenericFallbackDismissNode(
        roots: List<AccessibilityNodeInfo>,
        isTargetPackage: (CharSequence?) -> Boolean,
        maxAncestorDepth: Int
    ): AccessibilityNodeInfo? {
        for (root in roots) {
            val rootBounds = root.nodeBounds() ?: continue
            val candidateToClickable = LinkedHashMap<GeminiBlockingOverlayCandidate, AccessibilityNodeInfo>()
            val candidates = mutableListOf<GeminiBlockingOverlayCandidate>()
            for (label in GeminiBlockingOverlayPolicy.GENERIC_OVERLAY_NATIVE_SEARCH_LABELS) {
                val matchedNodes = try {
                    root.findAccessibilityNodeInfosByText(label)
                        ?.filter { isTargetPackage(it.packageName) }
                        .orEmpty()
                } catch (_: RuntimeException) {
                    emptyList()
                }
                for (node in matchedNodes) {
                    val clickable = AccessibilityNodeTraversal.findClickableNodeOrParent(node, maxAncestorDepth)
                        ?: continue
                    val candidate = GeminiBlockingOverlayCandidate(
                        viewId = node.viewIdResourceName?.trim().orEmpty(),
                        text = node.text?.toString()?.trim().orEmpty(),
                        contentDescription = node.contentDescription?.toString()?.trim().orEmpty(),
                        isClickable = clickable.isClickable,
                        isEnabled = clickable.isEnabled,
                        bounds = clickable.nodeBounds()
                    )
                    if (!candidateToClickable.containsKey(candidate)) {
                        candidateToClickable[candidate] = clickable
                        candidates.add(candidate)
                    }
                }
            }
            val matched = GeminiBlockingOverlayPolicy.selectGenericFallbackCandidate(
                candidates = candidates,
                rootBounds = rootBounds
            ) ?: continue
            return candidateToClickable[matched]
        }
        return null
    }

    private fun findFirstByViewId(
        root: AccessibilityNodeInfo,
        viewId: String,
        isTargetPackage: (CharSequence?) -> Boolean
    ): AccessibilityNodeInfo? {
        return try {
            root.findAccessibilityNodeInfosByViewId(viewId)
                ?.firstOrNull { isTargetPackage(it.packageName) }
        } catch (_: RuntimeException) {
            null
        }
    }
}
