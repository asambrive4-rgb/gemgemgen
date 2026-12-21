// 역할: Gemini 앱 접근성 트리에서 단일 패스 포그라운드 프로브, 프로필 버튼, OneGoogle Bento 계정 메뉴·헤더·행·스크롤 영역 및 구형 사이드바 폴백 노드(추후 삭제 용이하게 격리)를 탐색합니다.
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
    fun currentPackageName(): String? = currentPackageProvider()

    fun isGeminiForeground(): Boolean {
        val pkg = currentPackageProvider() ?: return false
        return labels.geminiPackageNames.any { it.equals(pkg, ignoreCase = true) }
    }

    fun isGeminiScreenVisible(nodes: Sequence<AccessibilityNodeInfo>): Boolean {
        return nodes.any { node ->
            val pkg = node.packageName?.toString()
            pkg != null && labels.geminiPackageNames.any { it.equals(pkg, ignoreCase = true) }
        }
    }

    /**
     * 반투명 런처(BardEntryPointActivity)만 뜬 콜드 스타트 초기를 건너뛰고,
     * 실제 조작 가능한 Gemini UI 요소가 접근성 트리에 올라왔는지 확인합니다.
     */
    fun isGeminiUiReady(nodes: Sequence<AccessibilityNodeInfo>): Boolean {
        return nodes.any(::isGeminiUiReadyNode)
    }

    /**
     * 현재 패키지명 조회와 트리 순회를 단 1회로 합쳐 UI 준비 여부·포그라운드 여부·노드 수를 산출합니다.
     * UI 준비 노드를 발견하는 즉시 조기 종료(Early-Exit)합니다.
     */
    fun probeForegroundState(): GeminiForegroundProbe {
        val currentPkg = currentPackageProvider()
        val isForegroundPkg = isGeminiPackage(currentPkg)
        val isTrampolinePackage = currentPkg.equals(AppDefaults.GEMINI_PACKAGE_NAME, ignoreCase = true)
        var hasGeminiNode = false
        var nodeCount = 0

        for (node in allNodes()) {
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
                    GeminiNodeDescriptors.Input.DEFAULT_INPUT_VIEW_IDS.contains(viewId)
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

    fun allNodes(): Sequence<AccessibilityNodeInfo> {
        val roots = allRootsProvider().ifEmpty { listOfNotNull(rootProvider()) }
        val geminiRoots = roots.filter { isGeminiPackage(it.packageName) }
        val targetRoots = geminiRoots.ifEmpty { roots }
        return targetRoots.asSequence().flatMap { root ->
            AccessibilityNodeTraversal.lazyTraverse(root, ::isGeminiPackage)
        }
    }

    fun isBentoMenuVisible(nodes: Sequence<AccessibilityNodeInfo>): Boolean {
        return nodes.any { node ->
            val id = node.viewIdResourceName ?: return@any false
            labels.bentoMenuContainerIds.contains(id) ||
                labels.accountHeaderContainerIds.contains(id) ||
                labels.compactHeaderPrimaryTextIds.contains(id) ||
                labels.compactHeaderSecondaryTextIds.contains(id) ||
                labels.bentoCloseButtonIds.contains(id) ||
                labels.availableAccountRowIds.contains(id)
        }
    }

    fun isAccountListExpanded(nodes: Sequence<AccessibilityNodeInfo>): Boolean {
        var compactHeaderTextDesc: String? = null
        var compactHeaderDesc: String? = null
        for (node in nodes) {
            val id = node.viewIdResourceName
            if (id != null) {
                if (labels.accountsListContainerIds.contains(id) || labels.availableAccountRowIds.contains(id)) {
                    return true
                }
                if (compactHeaderTextDesc == null && id in labels.compactHeaderTextContainerIds) {
                    compactHeaderTextDesc = node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                }
                if (compactHeaderDesc == null && id in labels.accountHeaderContainerIds) {
                    compactHeaderDesc = node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                }
            }
        }
        val desc = compactHeaderTextDesc ?: compactHeaderDesc.orEmpty()
        return desc.contains("계정 목록을 펼쳤습니다") ||
            desc.contains("계정 목록을 접습니다") ||
            desc.contains("collapse account list", ignoreCase = true) ||
            desc.contains("account list expanded", ignoreCase = true)
    }

    fun isSidebarCurrentlyOpen(nodes: Sequence<AccessibilityNodeInfo>): Boolean {
        for (node in nodes) {
            val viewId = node.viewIdResourceName?.trim().orEmpty()
            if (viewId.isNotEmpty() && labels.sidebarDrawerContainerIds.any { it.equals(viewId, ignoreCase = true) }) {
                return true
            }
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (desc.isNotEmpty() && labels.closeSidebarCandidates.any { desc.equals(it, ignoreCase = true) }) {
                return true
            }
        }
        return false
    }

    fun findExplicitProfileButtonNode(nodes: Sequence<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        var descMatch: AccessibilityNodeInfo? = null
        for (node in nodes) {
            val viewId = node.viewIdResourceName
            if (viewId != null && labels.profileButtonViewIds.contains(viewId)) {
                return node
            }
            if (descMatch == null) {
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (desc.isNotBlank() &&
                    labels.profileButtonDescriptions.any { desc.contains(it, ignoreCase = true) } &&
                    node.viewIdResourceName !in labels.accountHeaderContainerIds &&
                    node.viewIdResourceName !in labels.compactHeaderTextContainerIds
                ) {
                    descMatch = node
                }
            }
        }
        return descMatch
    }

    fun findZeroStateToolbarProfileTapPoint(nodes: Sequence<AccessibilityNodeInfo>): Pair<Float, Float>? {
        val toolbarNode = nodes.firstOrNull { node ->
            node.viewIdResourceName != null && labels.toolbarViewIds.contains(node.viewIdResourceName)
        } ?: return null
        val toolbarBounds = toolbarNode.nodeBounds() ?: return null
        return findZeroStateToolbarProfileTapPointFromToolbar(toolbarNode, toolbarBounds)
    }

    fun findToolbarNewChatNode(nodes: Sequence<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val toolbarNode = nodes.firstOrNull { node ->
            node.viewIdResourceName != null && labels.toolbarViewIds.contains(node.viewIdResourceName)
        } ?: return null

        return AccessibilityNodeTraversal.lazyTraverse(toolbarNode, ::isGeminiPackage).firstOrNull { node ->
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val text = node.text?.toString()?.trim().orEmpty()
            labels.newChatCandidates.any { candidate ->
                desc.equals(candidate, ignoreCase = true) || text.equals(candidate, ignoreCase = true)
            }
        }
    }

    fun findSidebarChatFabNode(
        nodeList: List<AccessibilityNodeInfo>,
        assumeSidebarOpen: Boolean = false
    ): AccessibilityNodeInfo? {
        if (!assumeSidebarOpen && !isSidebarCurrentlyOpen(nodeList.asSequence())) return null

        val drawerNode = nodeList.firstOrNull { node ->
            val viewId = node.viewIdResourceName?.trim().orEmpty()
            viewId.isNotEmpty() && labels.sidebarDrawerContainerIds.any { it.equals(viewId, ignoreCase = true) }
        }
        val searchNodes: Sequence<AccessibilityNodeInfo> = if (drawerNode != null) {
            AccessibilityNodeTraversal.lazyTraverseReverse(drawerNode, ::isGeminiPackage)
        } else {
            nodeList.asSequence()
        }
        val drawerBounds = drawerNode?.nodeBounds()
        val drawerBottomHalfTop = drawerBounds?.let { it.top + (it.bottom - it.top) / 2 }

        var bestCandidate: AccessibilityNodeInfo? = null
        var bestBottom = Int.MIN_VALUE

        for (node in searchNodes) {
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val labelMatched = labels.sidebarChatFabCandidates.any { candidate ->
                text.equals(candidate, ignoreCase = true) || desc.equals(candidate, ignoreCase = true)
            }
            if (!labelMatched || isInsideChatModeToggle(node)) continue

            val clickable = AccessibilityNodeTraversal.findClickableNodeOrParent(node, MAX_ANCESTOR_SEARCH_DEPTH)
                ?: continue
            if (!clickable.isClickable || clickable.isCheckable) continue

            val viewId = clickable.viewIdResourceName?.trim().orEmpty()
            if (viewId.isNotEmpty() && labels.sidebarThreadItemIds.any {
                    viewId.equals(it, ignoreCase = true) || viewId.endsWith("/$it", ignoreCase = true)
                }
            ) {
                continue
            }

            val bounds = clickable.nodeBounds()
            if (drawerBottomHalfTop != null && bounds != null && bounds.top < drawerBottomHalfTop) {
                continue
            }

            val bottom = bounds?.bottom ?: 0
            if (bottom > bestBottom) {
                bestBottom = bottom
                bestCandidate = clickable
            }
        }
        return bestCandidate
    }

    fun extractCurrentHeaderCandidate(nodes: Sequence<AccessibilityNodeInfo>): GeminiAccountNodeCandidate? {
        var primaryNode: AccessibilityNodeInfo? = null
        var secondaryNode: AccessibilityNodeInfo? = null
        var headerTextNode: AccessibilityNodeInfo? = null
        var headerNode: AccessibilityNodeInfo? = null

        for (node in nodes) {
            val id = node.viewIdResourceName ?: continue
            if (primaryNode == null && labels.compactHeaderPrimaryTextIds.contains(id)) {
                primaryNode = node
            }
            if (secondaryNode == null && labels.compactHeaderSecondaryTextIds.contains(id)) {
                secondaryNode = node
            }
            if (headerTextNode == null && labels.compactHeaderTextContainerIds.contains(id)) {
                headerTextNode = node
            }
            if (headerNode == null && labels.accountHeaderContainerIds.contains(id)) {
                headerNode = node
            }
            if (primaryNode != null && secondaryNode != null && headerTextNode != null && headerNode != null) {
                break
            }
        }
        if (primaryNode == null && secondaryNode == null && headerTextNode == null && headerNode == null) return null

        val resolvedDescription = headerTextNode?.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: headerNode?.contentDescription?.toString().orEmpty()

        return GeminiAccountNodeCandidate(
            primaryText = primaryNode?.text?.toString().orEmpty(),
            secondaryText = secondaryNode?.text?.toString().orEmpty(),
            contentDescription = resolvedDescription
        )
    }

    fun findAccountHeaderContainerNode(nodes: Sequence<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        return nodes.firstOrNull { node ->
            node.viewIdResourceName != null && labels.accountHeaderContainerIds.contains(node.viewIdResourceName)
        }
    }

    /**
     * 계정 목록을 펼칠 때 실제 클릭 가능한 헤더 텍스트 컨테이너(og_compact_header_text_container)를
     * 1순위로, 기존 헤더 컨테이너를 2순위로 반환합니다.
     */
    fun findExpandableHeaderClickNode(nodes: Sequence<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        var headerContainerFallback: AccessibilityNodeInfo? = null
        for (node in nodes) {
            val viewId = node.viewIdResourceName ?: continue
            if (labels.compactHeaderTextContainerIds.contains(viewId)) {
                return node
            }
            if (headerContainerFallback == null && labels.accountHeaderContainerIds.contains(viewId)) {
                headerContainerFallback = node
            }
        }
        return headerContainerFallback
    }

    fun findExpandHeaderTapPoint(
        nodes: Sequence<AccessibilityNodeInfo>,
        headerContainer: AccessibilityNodeInfo?
    ): Pair<Float, Float>? {
        var chevronBounds: NodeBounds? = null
        var secondaryTextBounds: NodeBounds? = null

        for (node in nodes) {
            val id = node.viewIdResourceName ?: continue
            if (chevronBounds == null && labels.accountHeaderChevronIds.contains(id)) {
                chevronBounds = node.nodeBounds()
                if (chevronBounds != null) {
                    return chevronBounds.centerX.toFloat() to chevronBounds.centerY.toFloat()
                }
            }
            if (secondaryTextBounds == null && labels.compactHeaderSecondaryTextIds.contains(id)) {
                secondaryTextBounds = node.nodeBounds()
            }
        }

        val headerBounds = headerContainer?.nodeBounds() ?: secondaryTextBounds
        if (headerBounds != null) {
            return headerBounds.centerX.toFloat() to headerBounds.centerY.toFloat()
        }
        return null
    }

    fun findAvailableAccountRows(
        nodes: Sequence<AccessibilityNodeInfo>
    ): List<Pair<AccessibilityNodeInfo, GeminiAccountNodeCandidate>> {
        val rowNodes = nodes.filter { node ->
            node.viewIdResourceName != null && labels.availableAccountRowIds.contains(node.viewIdResourceName)
        }.toList()
        return rowNodes.map { rowNode ->
            var primaryText: String? = null
            var secondaryText: String? = null
            val fallbackTexts = mutableListOf<String>()

            for (child in AccessibilityNodeTraversal.lazyTraverse(rowNode)) {
                val id = child.viewIdResourceName
                if (id != null) {
                    if (primaryText == null && labels.accountPrimaryInfoIds.contains(id)) {
                        primaryText = child.text?.toString()
                    }
                    if (secondaryText == null && labels.accountSecondaryInfoIds.contains(id)) {
                        secondaryText = child.text?.toString()
                    }
                }
                val t = child.text?.toString()?.trim()
                if (!t.isNullOrBlank()) {
                    fallbackTexts.add(t)
                }
            }

            val resolvedSecondary = secondaryText?.ifBlank { null }
                ?: fallbackTexts.firstOrNull { it.contains("@") }.orEmpty()
            val resolvedPrimary = primaryText?.ifBlank { null }
                ?: fallbackTexts.firstOrNull { !it.contains("@") }.orEmpty()

            rowNode to GeminiAccountNodeCandidate(
                primaryText = resolvedPrimary,
                secondaryText = resolvedSecondary,
                contentDescription = rowNode.contentDescription?.toString().orEmpty()
            )
        }
    }

    fun findBentoScrollableNode(nodes: Sequence<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        var generalScrollable: AccessibilityNodeInfo? = null
        for (node in nodes) {
            if (!node.isScrollable) continue
            val id = node.viewIdResourceName
            if (id != null) {
                if (labels.bentoScrollContainerIds.contains(id) || labels.accountsListContainerIds.contains(id)) {
                    return node
                }
            }
            if (generalScrollable == null) {
                generalScrollable = node
            }
        }
        return generalScrollable
    }

    fun findBentoCloseButtonNode(nodes: Sequence<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        var fallbackClose: AccessibilityNodeInfo? = null
        for (node in nodes) {
            val id = node.viewIdResourceName
            if (id != null && labels.bentoCloseButtonIds.contains(id)) {
                return node
            }
            if (fallbackClose == null) {
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (labels.bentoCloseButtonCandidates.any { desc.equals(it, ignoreCase = true) }) {
                    fallbackClose = node
                }
            }
        }
        return fallbackClose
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
    fun findSidebarProfileNode(nodes: Sequence<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val nodeList = nodes.toList()
        if (nodeList.isEmpty()) return null

        var drawerNode: AccessibilityNodeInfo? = null
        var isSidebarOpen = false
        for (node in nodeList) {
            val viewId = node.viewIdResourceName?.trim().orEmpty()
            if (drawerNode == null && viewId.isNotEmpty() &&
                labels.sidebarDrawerContainerIds.any { it.equals(viewId, ignoreCase = true) }
            ) {
                drawerNode = node
                isSidebarOpen = true
            }
            if (!isSidebarOpen) {
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (desc.isNotEmpty() && labels.closeSidebarCandidates.any { desc.equals(it, ignoreCase = true) }) {
                    isSidebarOpen = true
                }
            }
        }
        if (!isSidebarOpen) return null

        val searchNodes: List<AccessibilityNodeInfo> = if (drawerNode != null) {
            AccessibilityNodeTraversal.lazyTraverse(drawerNode, ::isGeminiPackage).toList()
        } else {
            nodeList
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

    fun findOpenSidebarNode(nodes: Sequence<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        var toolbarNode: AccessibilityNodeInfo? = null
        for (node in nodes) {
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (desc.isNotBlank() && labels.openSidebarCandidates.any { desc.equals(it, ignoreCase = true) }) {
                return node
            }
            val text = node.text?.toString()?.trim().orEmpty()
            if (text.isNotBlank() && labels.openSidebarCandidates.any { text.equals(it, ignoreCase = true) }) {
                return node
            }
            if (toolbarNode == null && node.viewIdResourceName != null && labels.toolbarViewIds.contains(node.viewIdResourceName)) {
                toolbarNode = node
            }
        }
        if (toolbarNode != null) {
            val toolbarBounds = toolbarNode.nodeBounds()
            if (toolbarBounds != null) {
                return AccessibilityNodeTraversal.lazyTraverse(toolbarNode).firstOrNull { node ->
                    val b = node.nodeBounds()
                    b != null && b.left < toolbarBounds.left + 250 && (node.isClickable || node.isFocusable)
                }
            }
        }
        return null
    }

    fun findToolbarSidebarTapPoint(nodes: Sequence<AccessibilityNodeInfo>): Pair<Float, Float>? {
        val toolbarNode = nodes.firstOrNull { node ->
            node.viewIdResourceName != null && labels.toolbarViewIds.contains(node.viewIdResourceName)
        } ?: return null
        val toolbarBounds = toolbarNode.nodeBounds() ?: return null

        val toolbarHeight = (toolbarBounds.bottom - toolbarBounds.top).toFloat()
        val tapX = toolbarBounds.left + (toolbarHeight / 2f)
        val tapY = (toolbarBounds.top + toolbarBounds.bottom) / 2f
        return tapX to tapY
    }

    fun findToolbarProfileTapPoint(nodes: Sequence<AccessibilityNodeInfo>): Pair<Float, Float>? {
        val toolbarNode = nodes.firstOrNull { node ->
            node.viewIdResourceName != null && labels.toolbarViewIds.contains(node.viewIdResourceName)
        } ?: return null
        val toolbarBounds = toolbarNode.nodeBounds() ?: return null

        // 대화방 상단에 '옵션 더보기'가 존재하면 프로필 아바타가 없는 화면이므로 오클릭 방지를 위해 즉시 null 반환
        val hasMoreOptions = AccessibilityNodeTraversal.lazyTraverse(toolbarNode, ::isGeminiPackage).any { node ->
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val text = node.text?.toString()?.trim().orEmpty()
            labels.moreOptionsCandidates.any { candidate ->
                desc.equals(candidate, ignoreCase = true) || text.equals(candidate, ignoreCase = true)
            }
        }
        if (hasMoreOptions) return null

        // 1순위: 툴바 내부의 '새 채팅' 버튼과 그 우측 그룹 컨테이너를 이용해 프로필 아바타 중심 좌표 산출
        val newChatNode = AccessibilityNodeTraversal.lazyTraverse(toolbarNode).firstOrNull { node ->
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

        findZeroStateToolbarProfileTapPointFromToolbar(toolbarNode, toolbarBounds)?.let { return it }

        // 2순위: 툴바 내부 우측 끝 액션 컨테이너의 오른쪽 정사각형 영역 중심 좌표 산출
        val rightContainerBounds = AccessibilityNodeTraversal.lazyTraverse(toolbarNode)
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

    private fun isInsideChatModeToggle(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < MAX_CHAT_MODE_TOGGLE_ANCESTOR_DEPTH) {
            val viewId = current.viewIdResourceName?.trim().orEmpty()
            if (viewId.isNotEmpty() && labels.chatModeToggleIds.any { it.equals(viewId, ignoreCase = true) }) {
                return true
            }
            current = current.parent
            depth++
        }
        return false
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
