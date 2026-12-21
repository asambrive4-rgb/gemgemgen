// 역할: 공통 NodeFinder 기반 위에서 신규 Hydrogen UI(Compose 전송·사이드바 하단 '채팅' FAB)를 1순위로, 구형 UI를 2순위로 하여 Gemini 전용 노드를 탐색합니다.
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

    fun findInputNode(): AccessibilityNodeInfo? =
        findInputNodeBy(viewIds = inputViewIds, keywords = INPUT_KEYWORDS)

    fun findSendNode(): AccessibilityNodeInfo? =
        cachedNode("send") { root ->
            SEND_LOOKUP_PRIORITY.firstNotNullOfOrNull { priority ->
                when (priority) {
                    GeminiSendLookupPriority.COMPOSE_INNER_CLICKABLE -> findComposeInnerSendNode(root)
                    GeminiSendLookupPriority.LEGACY_VIEW_ID -> findLegacySendNodeByViewId(root)
                    GeminiSendLookupPriority.EXACT_KEYWORD -> findFirstNodeByExactCandidates(root, SEND_KEYWORDS) { node, keyword ->
                        node.matchesExactTextOrDescription(keyword)
                    }
                }
            }
        }

    private fun findComposeInnerSendNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (containerId in COMPOSE_SEND_CONTAINER_IDS) {
            val container = findNodeByViewId(root, containerId) ?: continue
            val clickableChild = AccessibilityNodeTraversal.lazyTraverse(container, ::isTargetPackage)
                .firstOrNull { node ->
                    node !== container &&
                        node.isClickable &&
                        node.isEnabled &&
                        !isExcludedComposeSendNode(node)
                }
            if (clickableChild != null) {
                return clickableChild
            }
        }
        return null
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

    private fun findLegacySendNodeByViewId(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (viewId in SEND_VIEW_IDS) {
            findNodeByViewId(root, viewId)?.let { return it }
        }
        return null
    }

    fun findNodeByTextOrDescription(value: String): AccessibilityNodeInfo? =
        cachedNode("text_$value") { root ->
            findFirstNodeContainingTextOrDescription(root, value)
        }

    fun isSidebarOpen(): Boolean {
        val root = rootProvider() ?: return false
        return isSidebarOpenInRoot(root)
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
            for (toolbarId in GeminiNodeDescriptors.AccountSwitch.DEFAULT_TOOLBAR_IDS) {
                val toolbar = findNodeByViewId(root, toolbarId) ?: continue
                val match = AccessibilityNodeTraversal.lazyTraverse(toolbar, ::isTargetPackage)
                    .firstOrNull { node ->
                        TOOLBAR_NEW_CHAT_CANDIDATES.any { candidate ->
                            node.matchesExactTextOrDescription(candidate)
                        }
                    }
                if (match != null) return@cachedNode match
            }

            findFirstNodeByExactCandidates(root, TOOLBAR_NEW_CHAT_CANDIDATES)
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
        // Compose 드로어 가상 노드는 findAccessibilityNodeInfosByText(searchRoot, ...)로 누락될 수 있어
        // 역방향 지연 순회로 하단 끝의 '채팅' FAB부터 직접 탐색합니다.
        val containerBounds = searchRoot.nodeBounds()

        val candidateToClickable = LinkedHashMap<GeminiSidebarNewChatFabCandidate, AccessibilityNodeInfo>()
        val candidates = mutableListOf<GeminiSidebarNewChatFabCandidate>()

        for (node in traverseTargetPackage(searchRoot, reverse = true)) {
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (text.lowercase() !in SIDEBAR_NEW_CHAT_FAB_LABEL_SET &&
                desc.lowercase() !in SIDEBAR_NEW_CHAT_FAB_LABEL_SET
            ) continue

            val clickable = AccessibilityNodeTraversal.findClickableNodeOrParent(node, MAX_FAB_ANCESTOR_DEPTH)
            val candidate = GeminiSidebarNewChatFabCandidate(
                text = text,
                contentDescription = desc,
                clickableViewId = clickable?.viewIdResourceName?.trim().orEmpty(),
                isClickable = clickable?.isClickable == true,
                isCheckable = clickable?.isCheckable == true,
                isInsideChatModeToggle = isInsideChatModeToggle(node),
                bounds = (clickable ?: node).nodeBounds()
            )
            if (clickable != null) {
                candidateToClickable[candidate] = clickable
            }
            candidates.add(candidate)
        }

        val matched = GeminiSidebarNewChatFabMatcher.findSidebarChatFabCandidate(
            candidates = candidates,
            containerBounds = containerBounds,
            labelCandidates = SIDEBAR_NEW_CHAT_FAB_LABELS
        ) ?: return null

        return candidateToClickable[matched]
    }

    private fun isInsideToolbar(node: AccessibilityNodeInfo): Boolean {
        return hasAncestorWithViewIds(
            node = node,
            viewIds = GeminiNodeDescriptors.AccountSwitch.DEFAULT_TOOLBAR_IDS,
            maxDepth = MAX_TOOLBAR_ANCESTOR_DEPTH
        )
    }

    private fun isInsideChatModeToggle(node: AccessibilityNodeInfo): Boolean {
        return hasAncestorWithViewIds(
            node = node,
            viewIds = GeminiNodeDescriptors.Input.CHAT_MODE_TOGGLE_IDS,
            maxDepth = MAX_CHAT_MODE_TOGGLE_ANCESTOR_DEPTH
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
            // 1) 사이드바 신호를 네이티브 텍스트 인덱스로 먼저 고속 확인 (.toList() 전수 순회 완전 차단)
            val closeSidebarNodes = findNodesByText(root, "사이드바 닫기")
            val geminiTitleNodes = findNodesByText(root, "Gemini")
            val hasSidebarSignal = closeSidebarNodes.any { it.matchesTextOrDescription("사이드바 닫기") } ||
                geminiTitleNodes.any { it.matchesTextOrDescription("Gemini") && it.nodeBounds()?.isLikelySidebarHeader(rootBounds) == true }

            if (!hasSidebarSignal) return null
        }

        // 2) 사이드바 신호가 확인되었을 때만 지연 순회로 적합한 스크롤 영역 선택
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
        val TOOLBAR_NEW_CHAT_CANDIDATES = listOf("새 채팅", "New chat")
        val INPUT_KEYWORDS = listOf("프롬프트", "메시지")
        val SEND_KEYWORDS = listOf("보내기", "전송", "Send")
        val SEND_VIEW_IDS = GeminiNodeDescriptors.Send.DEFAULT_SEND_VIEW_IDS
        val COMPOSE_SEND_CONTAINER_IDS = GeminiNodeDescriptors.Send.DEFAULT_COMPOSE_SEND_CONTAINER_IDS
        val SIDEBAR_NEW_CHAT_FAB_LABELS = listOf("채팅", "Chat")
        private val SIDEBAR_NEW_CHAT_FAB_LABEL_SET = SIDEBAR_NEW_CHAT_FAB_LABELS.map { it.trim().lowercase() }.toSet()
        val SEND_LOOKUP_PRIORITY = listOf(
            GeminiSendLookupPriority.COMPOSE_INNER_CLICKABLE,
            GeminiSendLookupPriority.LEGACY_VIEW_ID,
            GeminiSendLookupPriority.EXACT_KEYWORD
        )
        val SIDEBAR_NEW_CHAT_PRIORITY = listOf(
            GeminiSidebarNewChatPriority.HYDROGEN_CHAT_FAB,
            GeminiSidebarNewChatPriority.LEGACY_NEAREST_SEARCH
        )
        private const val MAX_FAB_ANCESTOR_DEPTH = 4
        private const val MAX_CHAT_MODE_TOGGLE_ANCESTOR_DEPTH = 6
        private const val MAX_TOOLBAR_ANCESTOR_DEPTH = 10

        val GEMINI_ACCESSIBILITY_PACKAGES = setOf(
            AppDefaults.GEMINI_PACKAGE_NAME,
            AppDefaults.GOOGLE_QUICK_SEARCH_BOX_PACKAGE_NAME
        )
    }
}

internal enum class GeminiSendLookupPriority {
    COMPOSE_INNER_CLICKABLE,
    LEGACY_VIEW_ID,
    EXACT_KEYWORD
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

internal object GeminiSidebarNewChatFabMatcher {
    fun findSidebarChatFabCandidate(
        candidates: List<GeminiSidebarNewChatFabCandidate>,
        containerBounds: NodeBounds?,
        labelCandidates: List<String> = GeminiAccessibilityNodeFinder.SIDEBAR_NEW_CHAT_FAB_LABELS
    ): GeminiSidebarNewChatFabCandidate? {
        val normalizedLabels = labelCandidates.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        if (normalizedLabels.isEmpty()) return null

        val threadItemIds = GeminiNodeDescriptors.AccountSwitch.DEFAULT_SIDEBAR_THREAD_ITEM_IDS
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
                val viewId = candidate.clickableViewId.trim()
                if (viewId.isNotEmpty() && threadItemIds.any {
                        viewId.equals(it, ignoreCase = true) || viewId.endsWith("/$it", ignoreCase = true)
                    }
                ) {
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
