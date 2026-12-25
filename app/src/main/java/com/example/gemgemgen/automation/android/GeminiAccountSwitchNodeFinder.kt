// 역할: Gemini 앱 접근성 트리에서 네이티브 ViewId·텍스트 인덱스 우선 조회(전체 트리 .toList() 실체화 제거), 공용 FAB·오버레이 매처 위임, 단일 패스 포그라운드 프로브 및 격리된 구형 사이드바 폴백 탐색을 수행합니다.
package com.example.gemgemgen.automation.android

import android.view.accessibility.AccessibilityNodeInfo
import com.example.gemgemgen.automation.domain.GeminiAccountNodeCandidate
import com.example.gemgemgen.core.AppDefaults

internal data class GeminiForegroundProbe(
    val isUiReady: Boolean,
    val isGeminiForeground: Boolean,
    val isTrampolinePackage: Boolean,
    val nodeCount: Int
)

internal class GeminiAccountSwitchNodeFinder(
    private val labels: GeminiAccountSwitchNodeLabels,
    private val rootProvider: () -> AccessibilityNodeInfo?,
    private val allRootsProvider: () -> List<AccessibilityNodeInfo>,
    private val currentPackageProvider: () -> String?
) {
    private val bentoPresenceIds: List<String> = (
        labels.bentoMenuContainerIds +
            labels.accountHeaderContainerIds +
            labels.compactHeaderPrimaryTextIds +
            labels.compactHeaderSecondaryTextIds +
            labels.bentoCloseButtonIds +
            labels.availableAccountRowIds
        ).distinct()

    private val expandedAccountContainerIds: List<String> = (
        labels.accountsListContainerIds + labels.availableAccountRowIds
        ).distinct()

    private val bentoScrollableIds: List<String> = (
        labels.bentoScrollContainerIds + labels.accountsListContainerIds
        ).distinct()

    fun currentPackageName(): String? = currentPackageProvider()

    fun currentTargetRoots(): List<AccessibilityNodeInfo> {
        val roots = allRootsProvider().ifEmpty { listOfNotNull(rootProvider()) }
        val geminiRoots = roots.filter { isGeminiPackage(it.packageName) }
        return geminiRoots.ifEmpty { roots }
    }

    fun isGeminiForeground(): Boolean {
        val pkg = currentPackageProvider() ?: return false
        return labels.geminiPackageNames.any { it.equals(pkg, ignoreCase = true) }
    }

    fun isGeminiScreenVisible(roots: List<AccessibilityNodeInfo>): Boolean {
        return roots.any { isGeminiPackage(it.packageName) }
    }

    fun hasMoreNodesThan(roots: List<AccessibilityNodeInfo>, threshold: Int): Boolean {
        if (roots.isEmpty()) return false
        var count = 0
        for (node in allNodesFrom(roots)) {
            count += 1
            if (count > threshold) return true
        }
        return false
    }

    /**
     * 현재 패키지명 조회와 트리 순회를 단 1회로 합쳐 UI 준비 여부·포그라운드 여부·노드 수를 산출합니다.
     * UI 준비 노드를 발견하는 즉시 조기 종료(Early-Exit)합니다.
     */
    fun probeForegroundState(): GeminiForegroundProbe {
        val currentPkg = currentPackageProvider()
        val isForegroundPkg = isGeminiPackage(currentPkg)
        val isTrampolinePackage = currentPkg.equals(AppDefaults.GEMINI_PACKAGE_NAME, ignoreCase = true)
        val roots = currentTargetRoots()
        var hasGeminiNode = false
        var nodeCount = 0

        for (node in allNodesFrom(roots)) {
            nodeCount += 1
            if (!hasGeminiNode && isGeminiPackage(node.packageName)) {
                hasGeminiNode = true
            }
            if (isGeminiUiReadyNode(node)) {
                return GeminiForegroundProbe(
                    isUiReady = true,
                    isGeminiForeground = true,
                    isTrampolinePackage = isTrampolinePackage,
                    nodeCount = nodeCount
                )
            }
        }
        return GeminiForegroundProbe(
            isUiReady = false,
            isGeminiForeground = isForegroundPkg || hasGeminiNode,
            isTrampolinePackage = isTrampolinePackage,
            nodeCount = nodeCount
        )
    }

    private fun isGeminiUiReadyNode(node: AccessibilityNodeInfo): Boolean {
        val viewId = node.viewIdResourceName?.trim().orEmpty()
        if (viewId.isNotEmpty() && (
                labels.toolbarViewIds.contains(viewId) ||
                    labels.sidebarDrawerContainerIds.contains(viewId) ||
                    labels.bentoMenuContainerIds.contains(viewId) ||
                    labels.accountHeaderContainerIds.contains(viewId) ||
                    GeminiNodeDescriptors.Input.DEFAULT_INPUT_VIEW_IDS.contains(viewId) ||
                    GeminiNodeDescriptors.Overlay.ONBOARDING_CONTAINER_IDS.contains(viewId) ||
                    GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_CONTAINER_IDS.contains(viewId)
                )
        ) {
            return true
        }
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        return desc.isNotEmpty() && (
            labels.openSidebarCandidates.any { desc.equals(it, ignoreCase = true) } ||
                labels.closeSidebarCandidates.any { desc.equals(it, ignoreCase = true) }
            )
    }

    private fun allNodesFrom(roots: List<AccessibilityNodeInfo>): Sequence<AccessibilityNodeInfo> {
        return roots.asSequence().flatMap { root ->
            AccessibilityNodeTraversal.lazyTraverse(root, ::isGeminiPackage)
        }
    }

    fun findToolbarNode(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        return findFirstNodeByViewIds(roots, labels.toolbarViewIds)
    }

    fun findSidebarDrawerNode(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        return findFirstNodeByViewIds(roots, labels.sidebarDrawerContainerIds)
    }

    fun isBentoMenuVisible(roots: List<AccessibilityNodeInfo>): Boolean {
        return findFirstNodeByViewIds(roots, bentoPresenceIds) != null
    }

    fun isAccountListExpanded(roots: List<AccessibilityNodeInfo>): Boolean {
        if (findFirstNodeByViewIds(roots, expandedAccountContainerIds) != null) {
            return true
        }
        val headerTextDesc = findFirstNodeByViewIds(roots, labels.compactHeaderTextContainerIds)
            ?.contentDescription?.toString()?.takeIf { it.isNotBlank() }
        val headerDesc = headerTextDesc
            ?: findFirstNodeByViewIds(roots, labels.accountHeaderContainerIds)
                ?.contentDescription?.toString().orEmpty()
        return headerDesc.contains("계정 목록을 펼쳤습니다") ||
            headerDesc.contains("계정 목록을 접습니다") ||
            headerDesc.contains("collapse account list", ignoreCase = true) ||
            headerDesc.contains("account list expanded", ignoreCase = true)
    }

    fun isSidebarCurrentlyOpen(
        roots: List<AccessibilityNodeInfo>,
        drawerNode: AccessibilityNodeInfo? = findSidebarDrawerNode(roots)
    ): Boolean {
        if (drawerNode != null) return true
        return findFirstExactDescriptionByCandidates(roots, labels.closeSidebarCandidates) != null
    }

    fun findExplicitProfileButtonNode(
        roots: List<AccessibilityNodeInfo>,
        toolbarNode: AccessibilityNodeInfo? = null
    ): AccessibilityNodeInfo? {
        findFirstNodeByViewIds(roots, labels.profileButtonViewIds)?.let { return it }

        val searchSequence = if (toolbarNode != null) {
            AccessibilityNodeTraversal.lazyTraverse(toolbarNode, ::isGeminiPackage)
        } else {
            allNodesFrom(roots)
        }
        return searchSequence.firstOrNull { node ->
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            desc.isNotBlank() &&
                labels.profileButtonDescriptions.any { desc.contains(it, ignoreCase = true) } &&
                node.viewIdResourceName !in labels.accountHeaderContainerIds &&
                node.viewIdResourceName !in labels.compactHeaderTextContainerIds
        }
    }

    fun findBlockingOverlayDismissNode(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        return GeminiBlockingOverlayAdapter.findDismissNodeInRoots(
            roots = roots,
            isTargetPackage = ::isGeminiPackage,
            maxAncestorDepth = MAX_ANCESTOR_SEARCH_DEPTH
        )
    }

    fun findZeroStateToolbarProfileTapPoint(toolbarNode: AccessibilityNodeInfo?): Pair<Float, Float>? {
        val targetToolbar = toolbarNode ?: return null
        val toolbarBounds = targetToolbar.nodeBounds() ?: return null
        return findZeroStateToolbarProfileTapPointFromToolbar(targetToolbar, toolbarBounds)
    }

    fun findToolbarNewChatNode(toolbarNode: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val targetToolbar = toolbarNode ?: return null
        return AccessibilityNodeTraversal.lazyTraverse(targetToolbar, ::isGeminiPackage).firstOrNull { node ->
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val text = node.text?.toString()?.trim().orEmpty()
            labels.newChatCandidates.any { candidate ->
                desc.equals(candidate, ignoreCase = true) || text.equals(candidate, ignoreCase = true)
            }
        }
    }

    fun findSidebarChatFabNode(
        roots: List<AccessibilityNodeInfo>,
        drawerNode: AccessibilityNodeInfo? = findSidebarDrawerNode(roots),
        assumeSidebarOpen: Boolean = false
    ): AccessibilityNodeInfo? {
        if (drawerNode == null && !assumeSidebarOpen && !isSidebarCurrentlyOpen(roots, drawerNode = null)) {
            return null
        }
        val searchRoots = if (drawerNode != null) listOf(drawerNode) else roots
        for (searchRoot in searchRoots) {
            GeminiSidebarNewChatFabAdapter.findInRoot(
                searchRoot = searchRoot,
                isTargetPackage = ::isGeminiPackage,
                labelCandidates = labels.sidebarChatFabCandidates,
                chatModeToggleIds = labels.chatModeToggleIds,
                maxFabAncestorDepth = MAX_ANCESTOR_SEARCH_DEPTH,
                maxChatModeToggleDepth = MAX_CHAT_MODE_TOGGLE_ANCESTOR_DEPTH
            )?.let { return it }
        }
        return null
    }

    fun extractCurrentHeaderCandidate(roots: List<AccessibilityNodeInfo>): GeminiAccountNodeCandidate? {
        val primaryNode = findFirstNodeByViewIds(roots, labels.compactHeaderPrimaryTextIds)
        val secondaryNode = findFirstNodeByViewIds(roots, labels.compactHeaderSecondaryTextIds)
        val headerTextNode = findFirstNodeByViewIds(roots, labels.compactHeaderTextContainerIds)
        val headerNode = findFirstNodeByViewIds(roots, labels.accountHeaderContainerIds)
        if (primaryNode == null && secondaryNode == null && headerTextNode == null && headerNode == null) {
            return null
        }
        val resolvedDescription = headerTextNode?.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: headerNode?.contentDescription?.toString().orEmpty()
        return GeminiAccountNodeCandidate(
            primaryText = primaryNode?.text?.toString().orEmpty(),
            secondaryText = secondaryNode?.text?.toString().orEmpty(),
            contentDescription = resolvedDescription
        )
    }

    fun findAccountHeaderContainerNode(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        return findFirstNodeByViewIds(roots, labels.accountHeaderContainerIds)
    }

    /**
     * 계정 목록을 펼칠 때 실제 클릭 가능한 헤더 텍스트 컨테이너(og_compact_header_text_container)를
     * 1순위로, 기존 헤더 컨테이너를 2순위로 반환합니다.
     */
    fun findExpandableHeaderClickNode(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        return findFirstNodeByViewIds(roots, labels.compactHeaderTextContainerIds)
            ?: findFirstNodeByViewIds(roots, labels.accountHeaderContainerIds)
    }

    fun findExpandHeaderTapPoint(
        roots: List<AccessibilityNodeInfo>,
        headerContainer: AccessibilityNodeInfo?
    ): Pair<Float, Float>? {
        val chevronBounds = findFirstNodeByViewIds(roots, labels.accountHeaderChevronIds)?.nodeBounds()
        if (chevronBounds != null) {
            return chevronBounds.centerX.toFloat() to chevronBounds.centerY.toFloat()
        }
        val headerBounds = headerContainer?.nodeBounds()
            ?: findFirstNodeByViewIds(roots, labels.compactHeaderSecondaryTextIds)?.nodeBounds()
        if (headerBounds != null) {
            return headerBounds.centerX.toFloat() to headerBounds.centerY.toFloat()
        }
        return null
    }

    fun findAvailableAccountRows(
        roots: List<AccessibilityNodeInfo>
    ): List<Pair<AccessibilityNodeInfo, GeminiAccountNodeCandidate>> {
        val rowNodes = findAllNodesByViewIds(roots, labels.availableAccountRowIds)
        return rowNodes.map { rowNode ->
            var primaryText = findFirstNodeByViewIds(listOf(rowNode), labels.accountPrimaryInfoIds)
                ?.text?.toString()
            var secondaryText = findFirstNodeByViewIds(listOf(rowNode), labels.accountSecondaryInfoIds)
                ?.text?.toString()

            if (primaryText.isNullOrBlank() || secondaryText.isNullOrBlank()) {
                val fallbackTexts = mutableListOf<String>()
                for (child in AccessibilityNodeTraversal.lazyTraverse(rowNode)) {
                    val t = child.text?.toString()?.trim()
                    if (!t.isNullOrBlank()) {
                        fallbackTexts.add(t)
                    }
                }
                if (secondaryText.isNullOrBlank()) {
                    secondaryText = fallbackTexts.firstOrNull { it.contains("@") }
                }
                if (primaryText.isNullOrBlank()) {
                    primaryText = fallbackTexts.firstOrNull { !it.contains("@") }
                }
            }

            rowNode to GeminiAccountNodeCandidate(
                primaryText = primaryText.orEmpty(),
                secondaryText = secondaryText.orEmpty(),
                contentDescription = rowNode.contentDescription?.toString().orEmpty()
            )
        }
    }

    fun findBentoScrollableNode(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        findAllNodesByViewIds(roots, bentoScrollableIds)
            .firstOrNull { it.isScrollable }
            ?.let { return it }
        return allNodesFrom(roots).firstOrNull { it.isScrollable }
    }

    fun findBentoCloseButtonNode(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        findFirstNodeByViewIds(roots, labels.bentoCloseButtonIds)?.let { return it }
        return findFirstExactDescriptionByCandidates(roots, labels.bentoCloseButtonCandidates)
    }

    fun isRowSufficientlyVisible(
        rowNode: AccessibilityNodeInfo,
        scrollContainerBounds: NodeBounds? = null
    ): Boolean {
        val bounds = rowNode.nodeBounds() ?: return true
        if ((bounds.bottom - bounds.top) < MIN_VISIBLE_ROW_HEIGHT_PX) {
            return false
        }
        if (scrollContainerBounds != null) {
            return GeminiAccountRowVisibilityPolicy.isRowCenterWithinSafeViewport(bounds, scrollContainerBounds)
        }
        return true
    }

    // region [LEGACY FALLBACK: 구형 Gemini UI 사이드바 열기·하단 프로필 카드·툴바 폴백 탐색 — 추후 구형 UI 제거 시 이 region 통째로 삭제 가능]
    fun findSidebarProfileNode(
        roots: List<AccessibilityNodeInfo>,
        drawerNode: AccessibilityNodeInfo? = findSidebarDrawerNode(roots)
    ): AccessibilityNodeInfo? {
        val isSidebarOpen = isSidebarCurrentlyOpen(roots, drawerNode = drawerNode)
        if (!isSidebarOpen) return null

        val searchNodes: List<AccessibilityNodeInfo> = if (drawerNode != null) {
            AccessibilityNodeTraversal.lazyTraverse(drawerNode, ::isGeminiPackage).toList()
        } else {
            allNodesFrom(roots).toList()
        }

        val scrollableBoundsList = searchNodes
            .filter { it.isScrollable }
            .mapNotNull { it.nodeBounds() }

        val candidateToNode = LinkedHashMap<GeminiSidebarProfileCandidate, AccessibilityNodeInfo>()
        val candidates = ArrayList<GeminiSidebarProfileCandidate>(searchNodes.size)

        for (node in searchNodes) {
            val isClickable = node.isClickable
            val isCheckable = node.isCheckable
            val isRadioButton = node.className?.toString()?.contains("RadioButton", ignoreCase = true) == true
            val bounds = if (isClickable || isCheckable || isRadioButton) node.nodeBounds() else null

            val isInsideScrollable = bounds != null && scrollableBoundsList.any { scrollBounds ->
                bounds.top >= scrollBounds.top - 4 && bounds.bottom <= scrollBounds.bottom + 4
            }

            val childTexts = mutableListOf<String>()
            val childDescs = mutableListOf<String>()
            if (isClickable || isCheckable) {
                for (child in AccessibilityNodeTraversal.lazyTraverse(node, ::isGeminiPackage)) {
                    if (child === node) continue
                    val t = child.text?.toString()?.trim()
                    if (!t.isNullOrEmpty()) childTexts.add(t)
                    val d = child.contentDescription?.toString()?.trim()
                    if (!d.isNullOrEmpty()) childDescs.add(d)
                }
            }

            val parentCandidate = if (isRadioButton) {
                val p = node.parent
                if (p != null) {
                    GeminiSidebarProfileCandidate(
                        className = p.className?.toString().orEmpty(),
                        viewIdResourceName = p.viewIdResourceName?.trim().orEmpty(),
                        contentDescription = p.contentDescription?.toString()?.trim().orEmpty(),
                        isClickable = p.isClickable,
                        isCheckable = p.isCheckable,
                        bounds = p.nodeBounds()
                    ).also { candidateToNode[it] = p }
                } else {
                    null
                }
            } else {
                null
            }

            val candidate = GeminiSidebarProfileCandidate(
                className = node.className?.toString().orEmpty(),
                viewIdResourceName = node.viewIdResourceName?.trim().orEmpty(),
                contentDescription = node.contentDescription?.toString()?.trim().orEmpty(),
                childTexts = childTexts,
                childDescriptions = childDescs,
                isClickable = isClickable,
                isCheckable = isCheckable,
                isInsideScrollable = isInsideScrollable,
                bounds = bounds,
                parent = parentCandidate
            )
            candidates.add(candidate)
            candidateToNode[candidate] = node
        }

        val matchedCandidate = GeminiSidebarProfileMatcher.findSidebarProfileCandidate(
            candidates = candidates,
            closeSidebarCandidates = labels.closeSidebarCandidates,
            sidebarDrawerContainerIds = labels.sidebarDrawerContainerIds,
            sidebarThreadItemIds = labels.sidebarThreadItemIds
        ) ?: return null

        return candidateToNode[matchedCandidate]
    }

    fun findSidebarProfileTapPoint(profileNode: AccessibilityNodeInfo): Pair<Float, Float>? {
        val bounds = profileNode.nodeBounds() ?: return null
        val tapX = bounds.left + ((bounds.right - bounds.left) * 0.35f)
        val tapY = bounds.centerY.toFloat()
        return tapX to tapY
    }

    fun findOpenSidebarNode(
        roots: List<AccessibilityNodeInfo>,
        toolbarNode: AccessibilityNodeInfo? = findToolbarNode(roots)
    ): AccessibilityNodeInfo? {
        findFirstExactLabelByCandidates(roots, labels.openSidebarCandidates)?.let { return it }

        val targetToolbar = toolbarNode ?: return null
        val toolbarBounds = targetToolbar.nodeBounds() ?: return null
        return AccessibilityNodeTraversal.lazyTraverse(targetToolbar, ::isGeminiPackage).firstOrNull { node ->
            val b = node.nodeBounds()
            b != null && b.left < toolbarBounds.left + 250 && (node.isClickable || node.isFocusable)
        }
    }

    fun findToolbarSidebarTapPoint(toolbarNode: AccessibilityNodeInfo?): Pair<Float, Float>? {
        val targetToolbar = toolbarNode ?: return null
        val toolbarBounds = targetToolbar.nodeBounds() ?: return null

        val toolbarHeight = (toolbarBounds.bottom - toolbarBounds.top).toFloat()
        val tapX = toolbarBounds.left + (toolbarHeight / 2f)
        val tapY = (toolbarBounds.top + toolbarBounds.bottom) / 2f
        return tapX to tapY
    }

    fun findToolbarProfileTapPoint(toolbarNode: AccessibilityNodeInfo?): Pair<Float, Float>? {
        val targetToolbar = toolbarNode ?: return null
        val toolbarBounds = targetToolbar.nodeBounds() ?: return null

        // 대화방 상단에 '옵션 더보기'가 존재하면 프로필 아바타가 없는 화면이므로 오클릭 방지를 위해 즉시 null 반환
        val hasMoreOptions = AccessibilityNodeTraversal.lazyTraverse(targetToolbar, ::isGeminiPackage).any { node ->
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val text = node.text?.toString()?.trim().orEmpty()
            labels.moreOptionsCandidates.any { candidate ->
                desc.equals(candidate, ignoreCase = true) || text.equals(candidate, ignoreCase = true)
            }
        }
        if (hasMoreOptions) return null

        // 1순위: 툴바 내부의 '새 채팅' 버튼과 그 우측 그룹 컨테이너를 이용해 프로필 아바타 중심 좌표 산출
        val newChatNode = AccessibilityNodeTraversal.lazyTraverse(targetToolbar, ::isGeminiPackage).firstOrNull { node ->
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val text = node.text?.toString()?.trim().orEmpty()
            labels.newChatCandidates.any { candidate ->
                desc.equals(candidate, ignoreCase = true) || text.equals(candidate, ignoreCase = true)
            }
        }
        val newChatBounds = newChatNode?.nodeBounds()
        val parentBounds = newChatNode?.parent?.nodeBounds()
        val hasSiblingOnRight = newChatNode?.parent?.let { parent ->
            newChatBounds != null && AccessibilityNodeTraversal.lazyTraverse(parent, ::isGeminiPackage).any { sibling ->
                sibling !== newChatNode && sibling.isClickable &&
                    (sibling.nodeBounds()?.left ?: Int.MIN_VALUE) >= newChatBounds.right - 8
            }
        } == true
        if (newChatBounds != null && parentBounds != null &&
            !hasSiblingOnRight &&
            parentBounds.right > newChatBounds.right + MIN_PROFILE_BUTTON_WIDTH_PX
        ) {
            val tapX = (newChatBounds.right + parentBounds.right) / 2f
            val tapY = (newChatBounds.top + newChatBounds.bottom) / 2f
            return tapX to tapY
        }

        findZeroStateToolbarProfileTapPointFromToolbar(targetToolbar, toolbarBounds)?.let { return it }

        // 2순위: 툴바 내부 우측 끝 액션 컨테이너의 오른쪽 정사각형 영역 중심 좌표 산출
        val rightContainerBounds = AccessibilityNodeTraversal.lazyTraverse(targetToolbar, ::isGeminiPackage)
            .mapNotNull { it.nodeBounds() }
            .filter { bounds ->
                val height = bounds.bottom - bounds.top
                val width = bounds.right - bounds.left
                height in 60..220 &&
                    width >= height &&
                    bounds.right >= toolbarBounds.right - 80 &&
                    bounds.left > toolbarBounds.centerX
            }
            .maxByOrNull { it.right }

        if (rightContainerBounds != null) {
            val height = (rightContainerBounds.bottom - rightContainerBounds.top).toFloat()
            val tapX = rightContainerBounds.right - (height / 2f)
            val tapY = (rightContainerBounds.top + rightContainerBounds.bottom) / 2f
            return tapX to tapY
        }

        // 3순위: 툴바 자체의 우측 하단 영역 Fallback
        val toolbarHeight = (toolbarBounds.bottom - toolbarBounds.top).toFloat()
        val estimatedButtonSize = (toolbarHeight * 0.48f).coerceIn(80f, 150f)
        val tapX = toolbarBounds.right - (estimatedButtonSize * 0.75f)
        val tapY = toolbarBounds.bottom - (estimatedButtonSize * 0.65f)
        return tapX to tapY
    }
    // endregion

    private fun findZeroStateToolbarProfileTapPointFromToolbar(
        toolbarNode: AccessibilityNodeInfo,
        toolbarBounds: NodeBounds
    ): Pair<Float, Float>? {
        val tempChatNode = AccessibilityNodeTraversal.lazyTraverse(toolbarNode, ::isGeminiPackage).firstOrNull { node ->
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val text = node.text?.toString()?.trim().orEmpty()
            labels.tempChatCandidates.any { candidate ->
                desc.equals(candidate, ignoreCase = true) || text.equals(candidate, ignoreCase = true)
            }
        } ?: return null

        val tempChatClickable = AccessibilityNodeTraversal.findClickableNodeOrParent(
            tempChatNode,
            MAX_ANCESTOR_SEARCH_DEPTH
        ) ?: tempChatNode
        val tempChatBounds = tempChatClickable.nodeBounds() ?: return null
        val toolbarWidth = toolbarBounds.right - toolbarBounds.left

        var current: AccessibilityNodeInfo? = tempChatClickable.parent
        var depth = 0
        var rightGroupContainer: AccessibilityNodeInfo? = null
        var rightGroupBounds: NodeBounds? = null
        while (current != null && depth < 3) {
            val bounds = current.nodeBounds()
            if (bounds != null) {
                val width = bounds.right - bounds.left
                if (width < (toolbarWidth * 2) / 3 && bounds.right > tempChatBounds.right + MIN_PROFILE_BUTTON_WIDTH_PX) {
                    rightGroupContainer = current
                    rightGroupBounds = bounds
                    break
                }
            }
            current = current.parent
            depth++
        }

        if (rightGroupContainer == null || rightGroupBounds == null) return null

        val siblingClickableBounds = AccessibilityNodeTraversal.lazyTraverse(rightGroupContainer, ::isGeminiPackage)
            .filter { it !== tempChatClickable && it.isClickable }
            .mapNotNull { it.nodeBounds() }
            .toList()

        return GeminiToolbarProfileTapCalculator.calculateZeroStateProfileTapPoint(
            toolbarBounds = toolbarBounds,
            tempChatClickableBounds = tempChatBounds,
            rightGroupContainerBounds = rightGroupBounds,
            siblingClickableBoundsInGroup = siblingClickableBounds
        )
    }

    private fun findFirstNodeByViewIds(
        roots: List<AccessibilityNodeInfo>,
        viewIds: List<String>
    ): AccessibilityNodeInfo? {
        for (viewId in viewIds) {
            for (root in roots) {
                val found = runCatching { root.findAccessibilityNodeInfosByViewId(viewId) }
                    .getOrNull()
                    ?.firstOrNull { isGeminiPackage(it.packageName) }
                if (found != null) return found
            }
        }
        return null
    }

    private fun findAllNodesByViewIds(
        roots: List<AccessibilityNodeInfo>,
        viewIds: List<String>
    ): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        for (viewId in viewIds) {
            for (root in roots) {
                val found = runCatching { root.findAccessibilityNodeInfosByViewId(viewId) }
                    .getOrNull()
                    ?.filter { isGeminiPackage(it.packageName) }
                    .orEmpty()
                result.addAll(found)
            }
        }
        return result
    }

    private fun findNodesByTextNative(
        roots: List<AccessibilityNodeInfo>,
        query: String
    ): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        for (root in roots) {
            val found = runCatching { root.findAccessibilityNodeInfosByText(query) }
                .getOrNull()
                ?.filter { isGeminiPackage(it.packageName) }
                .orEmpty()
            result.addAll(found)
        }
        return result
    }

    private fun findFirstExactDescriptionByCandidates(
        roots: List<AccessibilityNodeInfo>,
        candidates: List<String>
    ): AccessibilityNodeInfo? {
        for (candidate in candidates) {
            findNodesByTextNative(roots, candidate)
                .firstOrNull { it.matchesExactDescription(candidate) }
                ?.let { return it }
        }
        val normalized = candidates.map { it.trim().lowercase() }.toSet()
        return allNodesFrom(roots).firstOrNull { node ->
            val desc = node.contentDescription?.toString()?.trim()?.lowercase()
            desc != null && desc in normalized
        }
    }

    private fun findFirstExactLabelByCandidates(
        roots: List<AccessibilityNodeInfo>,
        candidates: List<String>
    ): AccessibilityNodeInfo? {
        for (candidate in candidates) {
            findNodesByTextNative(roots, candidate)
                .firstOrNull { it.matchesExactTextOrDescription(candidate) }
                ?.let { return it }
        }
        val normalized = candidates.map { it.trim().lowercase() }.toSet()
        return allNodesFrom(roots).firstOrNull { node ->
            node.matchesExactCandidateSet(normalized)
        }
    }

    fun isGeminiPackage(packageName: CharSequence?): Boolean {
        val pkg = packageName?.toString() ?: return false
        return labels.geminiPackageNames.any { it.equals(pkg, ignoreCase = true) }
    }

    private companion object {
        const val MAX_ANCESTOR_SEARCH_DEPTH = 5
        const val MAX_CHAT_MODE_TOGGLE_ANCESTOR_DEPTH = 6
        const val MIN_PROFILE_BUTTON_WIDTH_PX = 40
        const val MIN_VISIBLE_ROW_HEIGHT_PX = 24
    }
}

internal object GeminiAccountRowVisibilityPolicy {
    private const val SAFE_TOP_MARGIN_PX = 24
    private const val SAFE_BOTTOM_NAV_MARGIN_PX = 140

    /**
     * 하단 네비게이션 바 영역에 걸친 계정 행을 탭해 홈 화면으로 이탈하지 않도록,
     * 스크롤 컨테이너 내부의 안전한 가시 범위 안에 중심이 들어온 행만 허용합니다.
     */
    fun isRowCenterWithinSafeViewport(
        rowBounds: NodeBounds,
        scrollContainerBounds: NodeBounds
    ): Boolean {
        val safeTop = scrollContainerBounds.top + SAFE_TOP_MARGIN_PX
        val safeBottom = scrollContainerBounds.bottom - SAFE_BOTTOM_NAV_MARGIN_PX
        if (safeBottom <= safeTop) return true
        return rowBounds.centerY in safeTop..safeBottom
    }

    /** 이메일이 명시된 경우 오선택을 막기 위해 부분 일치 폴백을 차단합니다. */
    fun shouldAllowPartialFallback(targetEmail: String): Boolean {
        return targetEmail.isBlank()
    }
}
