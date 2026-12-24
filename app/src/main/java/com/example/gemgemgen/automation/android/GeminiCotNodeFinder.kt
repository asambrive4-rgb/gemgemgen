// 역할: Gemini 모바일 앱의 다중 창(DeX·팝업·바텀시트)에서 사고 단계(CoT) UI 노드와 현재 채팅 입력창을 탐색해 교체 붙여넣기·커서 끝 이동을 수행하는 탐색·제어 어댑터입니다.
package com.example.gemgemgen.automation.android

import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.example.gemgemgen.automation.domain.CotDebugInputTextMatcher

internal data class ThinkingSheetSnapshot(
    val texts: List<String>,
    val containerTop: Int
)

internal interface GeminiCotScreenAdapter {
    fun hasGeminiWindow(): Boolean
    fun isThinkingSheetOpen(): Boolean
    fun readThinkingSheetSnapshot(): ThinkingSheetSnapshot?
    fun hasOptionsButton(): Boolean
    suspend fun clickOptionsButton(useCoordinateFallback: Boolean): Boolean
    suspend fun scrollChatDown(preferScrollToBottom: Boolean): Boolean
    fun isOptionsPopupVisible(): Boolean
    suspend fun clickShowThinkingMenuItem(useCoordinateFallback: Boolean): Boolean
    suspend fun dismissPopupMenuIfOpen()
    fun scrollThinkingSheetBackward(): Boolean
    fun scrollThinkingSheetForwardAction(): Boolean
    suspend fun swipeThinkingSheetUp(): Boolean
    suspend fun dismissThinkingSheetStep(attempt: Int): Boolean
    fun hasChatInputNode(): Boolean
    fun isChatInputEditableAndFocused(): Boolean
    suspend fun clickChatInputNode(useCoordinateFallback: Boolean): Boolean
    fun replaceChatInputText(text: String): Boolean
    suspend fun fallbackClearAndPasteChatInputText(text: String): Boolean
    fun focusChatInputAndMoveCursorToEnd(expectedLength: Int): Boolean
}

internal class AndroidGeminiCotScreenAdapter(
    private val allGeminiRootsProvider: () -> List<AccessibilityNodeInfo>,
    private val tapCoordinates: suspend (Float, Float) -> Boolean,
    private val swipeCoordinates: suspend (Float, Float, Float, Float, Long) -> Boolean,
    private val copyToClipboard: (String) -> Unit = {}
) : GeminiCotScreenAdapter {

    override fun hasGeminiWindow(): Boolean = allGeminiRootsProvider().isNotEmpty()

    override fun isThinkingSheetOpen(): Boolean =
        findThinkingStepsContainer(allGeminiRootsProvider()) != null

    override fun readThinkingSheetSnapshot(): ThinkingSheetSnapshot? {
        val roots = allGeminiRootsProvider()
        val container = findThinkingStepsContainer(roots) ?: return null
        val rect = Rect()
        container.getBoundsInScreen(rect)
        val texts = mutableListOf<String>()
        for (node in AccessibilityNodeTraversal.lazyTraverse(container)) {
            val text = node.text?.toString()?.trim()
            if (!text.isNullOrEmpty()) {
                texts.add(text)
            }
        }
        return ThinkingSheetSnapshot(
            texts = texts,
            containerTop = rect.top
        )
    }

    override fun hasOptionsButton(): Boolean =
        findBottomMostOptionsButton(allGeminiRootsProvider()) != null

    override suspend fun clickOptionsButton(useCoordinateFallback: Boolean): Boolean {
        val node = findBottomMostOptionsButton(allGeminiRootsProvider()) ?: return false
        return clickOrTapNode(node, useCoordinateFallback)
    }

    override suspend fun scrollChatDown(preferScrollToBottom: Boolean): Boolean {
        val roots = allGeminiRootsProvider()
        if (preferScrollToBottom) {
            val scrollToBottom = findFirstNodeById(
                roots,
                GeminiNodeDescriptors.ThinkingSteps.SCROLL_TO_BOTTOM_BUTTON
            )
            if (scrollToBottom != null &&
                AccessibilityNodeTraversal.clickNodeOrParent(scrollToBottom, MAX_CLICKABLE_PARENT_DEPTH)
            ) {
                return true
            }
        }

        val chatList = findFirstNodeById(
            roots,
            GeminiNodeDescriptors.ThinkingSteps.CHAT_HISTORY_LIST
        )
        if (chatList != null) {
            if (chatList.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                return true
            }
            val rect = Rect()
            chatList.getBoundsInScreen(rect)
            if (rect.height() > 160 && rect.width() > 40) {
                val centerX = rect.exactCenterX()
                val startY = rect.bottom - rect.height() * 0.2f
                val endY = rect.top + rect.height() * 0.25f
                return swipeCoordinates(centerX, startY, centerX, endY, SWIPE_DURATION_MS)
            }
        }

        val scrollToBottomFallback = findFirstNodeById(
            roots,
            GeminiNodeDescriptors.ThinkingSteps.SCROLL_TO_BOTTOM_BUTTON
        )
        if (scrollToBottomFallback != null) {
            return AccessibilityNodeTraversal.clickNodeOrParent(
                scrollToBottomFallback,
                MAX_CLICKABLE_PARENT_DEPTH
            )
        }
        return false
    }

    override fun isOptionsPopupVisible(): Boolean {
        val roots = allGeminiRootsProvider()
        return findFirstNodeByExactLabels(roots, POPUP_MENU_MARKER_LABELS, includeDescription = false) != null
    }

    override suspend fun clickShowThinkingMenuItem(useCoordinateFallback: Boolean): Boolean {
        val roots = allGeminiRootsProvider()
        val menuItem = findFirstNodeByExactLabels(
            roots,
            SHOW_THINKING_LABELS,
            includeDescription = true
        ) ?: return false
        return clickOrTapNode(menuItem, useCoordinateFallback)
    }

    override suspend fun dismissPopupMenuIfOpen() {
        val roots = allGeminiRootsProvider()
        val touchOutside = findFirstNodeById(
            roots,
            GeminiNodeDescriptors.ThinkingSteps.BOTTOM_SHEET_TOUCH_OUTSIDE
        )
        if (touchOutside != null &&
            touchOutside.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        ) {
            return
        }

        val marker = findFirstNodeByExactLabels(
            roots,
            POPUP_MENU_MARKER_LABELS,
            includeDescription = false
        ) ?: return
        val rect = Rect()
        marker.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) {
            val tapX = (rect.left - 120f).coerceAtLeast(16f)
            val tapY = rect.centerY().toFloat().coerceAtLeast(16f)
            tapCoordinates(tapX, tapY)
        }
    }

    override fun scrollThinkingSheetBackward(): Boolean {
        val container = findThinkingStepsContainer(allGeminiRootsProvider()) ?: return false
        val scrollable = findScrollableDescendant(container) ?: return false
        return scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    }

    override fun scrollThinkingSheetForwardAction(): Boolean {
        val container = findThinkingStepsContainer(allGeminiRootsProvider()) ?: return false
        val scrollable = findScrollableDescendant(container) ?: return false
        return scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    override suspend fun swipeThinkingSheetUp(): Boolean {
        val container = findThinkingStepsContainer(allGeminiRootsProvider()) ?: return false
        val rect = Rect()
        container.getBoundsInScreen(rect)
        if (rect.height() <= 80 || rect.width() <= 40) return false

        val centerX = rect.exactCenterX()
        val startY = rect.bottom - rect.height() * 0.18f
        val endY = rect.top + rect.height() * 0.22f
        if (startY <= endY) return false
        return swipeCoordinates(centerX, startY, centerX, endY, SWIPE_DURATION_MS)
    }

    override suspend fun dismissThinkingSheetStep(attempt: Int): Boolean {
        val roots = allGeminiRootsProvider()
        if (attempt == 0) {
            val touchOutside = findFirstNodeById(
                roots,
                GeminiNodeDescriptors.ThinkingSteps.BOTTOM_SHEET_TOUCH_OUTSIDE
            )
            return touchOutside?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }

        val sheetPair = findFirstNodeWithRootById(
            roots,
            GeminiNodeDescriptors.ThinkingSteps.BOTTOM_SHEET_CONTAINER
        )
        val sheetRect = Rect()
        sheetPair?.first?.getBoundsInScreen(sheetRect)

        if (attempt == 1 && sheetPair != null && sheetRect.width() > 0 && sheetRect.height() > 0) {
            val windowRect = Rect()
            sheetPair.second.getBoundsInScreen(windowRect)
            if (sheetRect.top > windowRect.top + 80) {
                val tapX = sheetRect.exactCenterX()
                val tapY = (sheetRect.top - 50f).coerceAtLeast(windowRect.top + 16f).coerceAtLeast(16f)
                return tapCoordinates(tapX, tapY)
            }
        }

        return swipeDownSheet(roots, sheetRect)
    }

    private suspend fun swipeDownSheet(
        roots: List<AccessibilityNodeInfo>,
        sheetRect: Rect
    ): Boolean {
        val handle = findFirstNodeById(
            roots,
            GeminiNodeDescriptors.ThinkingSteps.BOTTOM_SHEET_DRAG_HANDLE
        )
        val handleRect = Rect()
        handle?.getBoundsInScreen(handleRect)

        val startX = when {
            handleRect.width() > 0 -> handleRect.exactCenterX()
            sheetRect.width() > 0 -> sheetRect.exactCenterX()
            else -> return false
        }
        val startY = when {
            handleRect.height() > 0 -> handleRect.exactCenterY()
            sheetRect.height() > 80 -> sheetRect.top + 40f
            else -> return false
        }
        val endY = if (sheetRect.height() > 80) {
            sheetRect.bottom - 40f
        } else {
            startY + 900f
        }
        if (endY <= startY + 80f) return false

        return swipeCoordinates(startX, startY, startX, endY, DISMISS_SWIPE_DURATION_MS)
    }

    override fun hasChatInputNode(): Boolean =
        findChatInputNode(allGeminiRootsProvider()) != null

    override fun isChatInputEditableAndFocused(): Boolean {
        val node = findChatInputNode(allGeminiRootsProvider()) ?: return false
        return node.isEditable && node.isFocused
    }

    override suspend fun clickChatInputNode(useCoordinateFallback: Boolean): Boolean {
        val node = findChatInputNode(allGeminiRootsProvider()) ?: return false
        return clickOrTapNode(node, useCoordinateFallback)
    }

    override fun replaceChatInputText(text: String): Boolean {
        val node = findChatInputNode(allGeminiRootsProvider()) ?: return false
        runCatching { node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val setResult = runCatching {
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)

        if (!setResult) return false

        val directMatched = runCatching {
            node.refresh()
            CotDebugInputTextMatcher.isReplacedTextApplied(
                actualText = node.text?.toString(),
                hintText = node.hintText?.toString(),
                expectedPrompt = text
            )
        }.getOrDefault(false)
        if (directMatched) return true

        val refreshedNode = findChatInputNode(allGeminiRootsProvider()) ?: return false
        return CotDebugInputTextMatcher.isReplacedTextApplied(
            actualText = refreshedNode.text?.toString(),
            hintText = refreshedNode.hintText?.toString(),
            expectedPrompt = text
        )
    }

    override suspend fun fallbackClearAndPasteChatInputText(text: String): Boolean {
        val targetNode = findChatInputNode(allGeminiRootsProvider()) ?: return false
        runCatching { targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }

        val clearArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
        }
        runCatching { targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs) }

        val remainingText = runCatching {
            targetNode.refresh()
            val t = targetNode.text?.toString()
            val h = targetNode.hintText?.toString()
            if (h != null && t == h) "" else t.orEmpty()
        }.getOrDefault("")

        if (remainingText.isNotEmpty()) {
            val selectAllArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, remainingText.length)
            }
            runCatching {
                targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectAllArgs)
            }
        }

        copyToClipboard(text)
        val pasteResult = runCatching {
            targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)
        if (!pasteResult) return false

        val directMatched = runCatching {
            targetNode.refresh()
            CotDebugInputTextMatcher.isReplacedTextApplied(
                actualText = targetNode.text?.toString(),
                hintText = targetNode.hintText?.toString(),
                expectedPrompt = text
            )
        }.getOrDefault(false)
        if (directMatched) return true

        val refreshedNode = findChatInputNode(allGeminiRootsProvider()) ?: return false
        return CotDebugInputTextMatcher.isReplacedTextApplied(
            actualText = refreshedNode.text?.toString(),
            hintText = refreshedNode.hintText?.toString(),
            expectedPrompt = text
        )
    }

    override fun focusChatInputAndMoveCursorToEnd(expectedLength: Int): Boolean {
        val node = findChatInputNode(allGeminiRootsProvider()) ?: return false
        if (!node.isFocused) {
            runCatching { node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        }
        val endPos = runCatching {
            node.refresh()
            node.text?.length ?: expectedLength
        }.getOrDefault(expectedLength).coerceAtLeast(0)
        val selectionArgs = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, endPos)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, endPos)
        }
        return runCatching {
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectionArgs)
        }.getOrDefault(false)
    }

    private fun findChatInputNode(
        roots: List<AccessibilityNodeInfo>
    ): AccessibilityNodeInfo? {
        // 1순위: 확장된 채팅 입력창
        findBottomMostInputByViewId(
            roots,
            GeminiNodeDescriptors.Input.CHAT_INPUT_TEXT
        )?.let { return it }

        // 2순위: 축소된 채팅 입력창
        findBottomMostInputByViewId(
            roots,
            GeminiNodeDescriptors.Input.COLLAPSED_INPUT_HALF_SHEET
        )?.let { return it }

        // 3순위 폴백: 사이드바·바텀시트 바깥의 가장 아래쪽 편집 가능 입력창
        var bestNode: AccessibilityNodeInfo? = null
        var bestBottom = Int.MIN_VALUE
        val rect = Rect()
        for (root in roots) {
            for (node in AccessibilityNodeTraversal.lazyTraverseReverse(root)) {
                if (!node.isInputLike()) continue
                if (isInsideExcludedInputContainer(node)) continue
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0 && rect.bottom > bestBottom) {
                    bestBottom = rect.bottom
                    bestNode = node
                }
            }
        }
        return bestNode
    }

    private fun findBottomMostInputByViewId(
        roots: List<AccessibilityNodeInfo>,
        viewId: String
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestBottom = Int.MIN_VALUE
        val rect = Rect()

        for (root in roots) {
            val candidates = findNodesByIdInRootPass1(root, viewId)
            for (node in candidates) {
                if (isInsideExcludedInputContainer(node)) continue
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0 && rect.bottom > bestBottom) {
                    bestBottom = rect.bottom
                    bestNode = node
                }
            }
        }
        if (bestNode != null) return bestNode

        for (root in roots) {
            for (node in AccessibilityNodeTraversal.lazyTraverseReverse(root)) {
                if (node.viewIdResourceName != viewId) continue
                if (isInsideExcludedInputContainer(node)) continue
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0 && rect.bottom > bestBottom) {
                    bestBottom = rect.bottom
                    bestNode = node
                }
            }
        }
        return bestNode
    }

    private fun isInsideExcludedInputContainer(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < MAX_EXCLUDED_CONTAINER_DEPTH) {
            val viewId = current.viewIdResourceName
            if (viewId != null && viewId in EXCLUDED_INPUT_CONTAINER_IDS) {
                return true
            }
            current = current.parent
            depth += 1
        }
        return false
    }

    private suspend fun clickOrTapNode(
        node: AccessibilityNodeInfo,
        useCoordinateFallback: Boolean
    ): Boolean {
        if (!useCoordinateFallback) {
            return AccessibilityNodeTraversal.clickNodeOrParent(node, MAX_CLICKABLE_PARENT_DEPTH)
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) {
            return false
        }
        return tapCoordinates(rect.exactCenterX(), rect.exactCenterY())
    }

    private fun findBottomMostOptionsButton(
        roots: List<AccessibilityNodeInfo>
    ): AccessibilityNodeInfo? {
        // Tier 1: 정확한 리소스 ID 탐색 (네이티브 인덱스 우선)
        findBottomMostByViewId(
            roots,
            GeminiNodeDescriptors.ThinkingSteps.MESSAGE_ACTIONS_OPTIONS_BUTTON
        )?.let { return it }

        // Tier 2: 응답 하단 액션 바 컨테이너 내부의 '옵션 더보기' 버튼
        val actionContainers = findAllNodesByIds(
            roots,
            listOf(
                GeminiNodeDescriptors.ThinkingSteps.MESSAGE_ACTIONS_ROW,
                GeminiNodeDescriptors.ThinkingSteps.MESSAGE_ACTIONS_SECTION
            )
        )
        pickBottomMostMatching(actionContainers) { node ->
            node.isClickable && matchesOptionsDescription(node)
        }?.let { return it }

        // Tier 3: 대화 목록 내 이미지 오버레이가 아닌 Button '옵션 더보기'
        val chatLists = findAllNodesByIds(
            roots,
            listOf(GeminiNodeDescriptors.ThinkingSteps.CHAT_HISTORY_LIST)
        )
        return pickBottomMostMatching(chatLists) { node ->
            node.isClickable &&
                node.viewIdResourceName != GeminiNodeDescriptors.ThinkingSteps.IMAGE_OVERFLOW_OVERLAY_BUTTON &&
                node.className?.toString()?.endsWith("Button") == true &&
                matchesOptionsDescription(node)
        }
    }

    private fun findThinkingStepsContainer(
        roots: List<AccessibilityNodeInfo>
    ): AccessibilityNodeInfo? {
        // Tier 1: 정확한 리소스 ID 탐색
        findFirstNodeById(
            roots,
            GeminiNodeDescriptors.ThinkingSteps.THINKING_STEPS_COMPOSE_VIEW
        )?.let { return it }

        // Tier 2: 바텀시트 헤더가 사고 단계 제목일 때 내부 스크롤 컨테이너 반환
        for (root in roots) {
            val sheets = findNodesByIdInRootPass1(
                root,
                GeminiNodeDescriptors.ThinkingSteps.BOTTOM_SHEET_CONTAINER
            )
            for (sheet in sheets) {
                val hasThinkingHeader = AccessibilityNodeTraversal.lazyTraverse(sheet).any { node ->
                    val text = node.text?.toString()?.trim()
                    val desc = node.contentDescription?.toString()?.trim()
                    (text != null && THINKING_HEADER_LABELS.any { it.equals(text, ignoreCase = true) }) ||
                        (desc != null && THINKING_HEADER_LABELS.any { it.equals(desc, ignoreCase = true) })
                }
                if (hasThinkingHeader) {
                    return findScrollableDescendant(sheet) ?: sheet
                }
            }
        }
        return null
    }

    private fun findScrollableDescendant(container: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (container.isScrollable) return container
        return AccessibilityNodeTraversal.lazyTraverse(container)
            .firstOrNull { it.isScrollable }
    }

    private fun findBottomMostByViewId(
        roots: List<AccessibilityNodeInfo>,
        viewId: String
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestBottom = Int.MIN_VALUE
        val rect = Rect()

        // Pass 1: 모든 창에서 네이티브 View ID 인덱스 우선 탐색
        for (root in roots) {
            val candidates = findNodesByIdInRootPass1(root, viewId)
            for (node in candidates) {
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0 && rect.bottom > bestBottom) {
                    bestBottom = rect.bottom
                    bestNode = node
                }
            }
        }
        if (bestNode != null) return bestNode

        // Pass 2: 네이티브 인덱스 미검출 시 역방향 DFS 폴백
        for (root in roots) {
            for (node in AccessibilityNodeTraversal.lazyTraverseReverse(root)) {
                if (node.viewIdResourceName == viewId) {
                    node.getBoundsInScreen(rect)
                    if (rect.width() > 0 && rect.height() > 0 && rect.bottom > bestBottom) {
                        bestBottom = rect.bottom
                        bestNode = node
                    }
                }
            }
        }
        return bestNode
    }

    private fun findAllNodesByIds(
        roots: List<AccessibilityNodeInfo>,
        viewIds: List<String>
    ): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        for (root in roots) {
            for (viewId in viewIds) {
                result.addAll(findNodesByIdInRootPass1(root, viewId))
            }
        }
        return result
    }

    private fun pickBottomMostMatching(
        containers: List<AccessibilityNodeInfo>,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestBottom = Int.MIN_VALUE
        val rect = Rect()
        for (container in containers) {
            for (node in AccessibilityNodeTraversal.lazyTraverseReverse(container)) {
                if (!predicate(node)) continue
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0 && rect.bottom > bestBottom) {
                    bestBottom = rect.bottom
                    bestNode = node
                }
            }
        }
        return bestNode
    }

    private fun findFirstNodeById(
        roots: List<AccessibilityNodeInfo>,
        viewId: String
    ): AccessibilityNodeInfo? = findFirstNodeWithRootById(roots, viewId)?.first

    private fun findFirstNodeWithRootById(
        roots: List<AccessibilityNodeInfo>,
        viewId: String
    ): Pair<AccessibilityNodeInfo, AccessibilityNodeInfo>? {
        // Pass 1: 모든 창에 대해 네이티브 인덱스 먼저 조회
        for (root in roots) {
            val found = findNodesByIdInRootPass1(root, viewId)
            if (found.isNotEmpty()) {
                return found.first() to root
            }
        }
        // Pass 2: DFS 폴백
        for (root in roots) {
            AccessibilityNodeTraversal.lazyTraverse(root)
                .firstOrNull { it.viewIdResourceName == viewId }
                ?.let { return it to root }
        }
        return null
    }

    private fun findNodesByIdInRootPass1(
        root: AccessibilityNodeInfo,
        viewId: String
    ): List<AccessibilityNodeInfo> {
        return runCatching { root.findAccessibilityNodeInfosByViewId(viewId) }
            .getOrNull()
            .orEmpty()
    }

    private fun findFirstNodeByExactLabels(
        roots: List<AccessibilityNodeInfo>,
        labels: List<String>,
        includeDescription: Boolean
    ): AccessibilityNodeInfo? {
        // Pass 1: 모든 창에서 네이티브 텍스트 인덱스 먼저 조회
        for (root in roots) {
            for (label in labels) {
                val found = runCatching { root.findAccessibilityNodeInfosByText(label) }
                    .getOrNull()
                    .orEmpty()
                found.firstOrNull { node ->
                    matchesExactLabel(node, label, includeDescription)
                }?.let { return it }
            }
        }
        // Pass 2: DFS 폴백
        for (root in roots) {
            AccessibilityNodeTraversal.lazyTraverse(root).firstOrNull { node ->
                labels.any { label -> matchesExactLabel(node, label, includeDescription) }
            }?.let { return it }
        }
        return null
    }

    private fun matchesExactLabel(
        node: AccessibilityNodeInfo,
        label: String,
        includeDescription: Boolean
    ): Boolean {
        val text = node.text?.toString()?.trim()
        if (text != null && text.equals(label, ignoreCase = true)) return true
        if (includeDescription) {
            val desc = node.contentDescription?.toString()?.trim()
            if (desc != null && desc.equals(label, ignoreCase = true)) return true
        }
        return false
    }

    private fun matchesOptionsDescription(node: AccessibilityNodeInfo): Boolean {
        val desc = node.contentDescription?.toString()?.trim() ?: return false
        return OPTIONS_BUTTON_DESCS.any { it.equals(desc, ignoreCase = true) }
    }

    private companion object {
        val OPTIONS_BUTTON_DESCS = listOf("옵션 더보기", "More options")

        val THINKING_HEADER_LABELS = listOf(
            "사고 단계",
            "생각 과정",
            "Thinking",
            "Thought process"
        )

        val SHOW_THINKING_LABELS = listOf(
            "사고 단계 보기",
            "생각 과정 보기",
            "생각 과정 표시",
            "Show thinking",
            "View thinking",
            "Show thought process"
        )

        val POPUP_MENU_MARKER_LABELS = listOf(
            "법적 문제 신고",
            "새 채팅에서 브랜치 생성",
            "Docs로 내보내기",
            "이미지 복사",
            "Report legal issue",
            "Export to Docs",
            "Draft in Gmail"
        )

        val EXCLUDED_INPUT_CONTAINER_IDS = setOf(
            GeminiNodeDescriptors.AccountSwitch.SIDEBAR_DRAWER_CONTAINER,
            GeminiNodeDescriptors.ThinkingSteps.BOTTOM_SHEET_CONTAINER
        )

        const val MAX_CLICKABLE_PARENT_DEPTH = 4
        const val MAX_EXCLUDED_CONTAINER_DEPTH = 14
        const val SWIPE_DURATION_MS = 240L
        const val DISMISS_SWIPE_DURATION_MS = 220L
    }
}
