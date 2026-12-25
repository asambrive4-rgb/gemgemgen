// 역할: 코루틴 기반 이벤트 반응형 대기로 Google 앱 상세 설정 화면에서 App Info 하단 바 오클릭 방지 및 다이얼로그 컨텍스트 구분을 적용해 강제 중지·완료 확인을 수행하고, 직전 포커스 재검증·실행 후 시각 기반 쿨다운으로 설정 창 닫기 시 GemGemGen 오종료를 차단하며 메모리를 확보합니다.
package com.example.gemgemgen.automation.android

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.example.gemgemgen.automation.domain.AutomationRetryWaitPolicy
import com.example.gemgemgen.automation.usecase.MemoryCleanupResult
import kotlinx.coroutines.delay

internal data class ForceStopNodeLabels(
    val settingsPackageNames: List<String> = listOf("com.android.settings"),
    val forceStopButtonIds: List<String> = GeminiNodeDescriptors.ForceStop.DEFAULT_FORCE_STOP_BUTTON_IDS,
    val forceStopButtonCandidates: List<String> = listOf(
        "강제 중지",
        "강제 종료",
        "Force stop"
    ),
    val confirmDialogButtonIds: List<String> = GeminiNodeDescriptors.ForceStop.DEFAULT_CONFIRM_DIALOG_BUTTON_IDS,
    val confirmDialogCandidates: List<String> = listOf(
        "강제 중지",
        "강제 종료",
        "확인",
        "Force stop",
        "OK"
    ),
    val windowCloseButtonIds: List<String> = GeminiNodeDescriptors.ForceStop.DEFAULT_WINDOW_CLOSE_BUTTON_IDS,
    val windowCloseButtonIdSuffixes: List<String> = listOf(
        ":id/close_window",
        ":id/caption_close_button",
        ":id/freeform_close_button"
    ),
    val windowCloseButtonCandidates: List<String> = listOf(
        "창 닫기",
        "Close window",
        "닫기",
        "Close"
    )
)

internal data class WindowRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
}

internal fun isTopRightCaptionCloseBounds(
    closeRect: WindowRect,
    windowRect: WindowRect
): Boolean {
    if (closeRect.width <= 0 || closeRect.height <= 0 || windowRect.width <= 0 || windowRect.height <= 0) {
        return false
    }
    val horizontalTolerance = 32
    val verticalCaptionBand = 180
    val withinHorizontalBounds = closeRect.left >= windowRect.left - horizontalTolerance &&
        closeRect.right <= windowRect.right + horizontalTolerance
    val onRightHalf = closeRect.centerX >= windowRect.centerX
    val nearTopEdge = closeRect.top >= windowRect.top - verticalCaptionBand &&
        closeRect.bottom <= windowRect.top + verticalCaptionBand
    return withinHorizontalBounds && onRightHalf && nearTopEdge
}

internal sealed interface ForceStopCloseSettingsAction {
    data object Completed : ForceStopCloseSettingsAction
    data object WaitCooldown : ForceStopCloseSettingsAction
    data object ClickWindowClose : ForceStopCloseSettingsAction
    data object PerformBack : ForceStopCloseSettingsAction
    data object WaitUnfocused : ForceStopCloseSettingsAction
    data object GiveUpAsSuccess : ForceStopCloseSettingsAction
}

internal object ForceStopCloseSettingsPolicy {
    const val POST_CONFIRM_MIN_SETTLE_MS = 250L
    const val POST_CONFIRM_FORCE_STOP_SETTLE_MAX_MS = 1_000L
    const val FORCE_STOP_SETTLE_POLL_MS = 100L
    const val CLOSE_ACTION_COOLDOWN_MS = 800L
    const val UNFOCUSED_CLOSE_WAIT_MS = 600L
    const val POST_SETTINGS_CLOSE_SETTLE_MS = 350L
    const val MAX_SETTINGS_BACKS = 3
    const val MAX_WINDOW_CLOSE_ATTEMPTS = 2

    fun decide(
        isSettingsVisible: Boolean,
        isSettingsFocused: Boolean,
        hasWindowCloseNode: Boolean,
        windowCloseCount: Int,
        backCount: Int,
        lastCloseActionAtMillis: Long,
        unfocusedCloseStartedAtMillis: Long,
        nowMillis: Long
    ): ForceStopCloseSettingsAction {
        if (!isSettingsVisible) {
            return ForceStopCloseSettingsAction.Completed
        }
        if (lastCloseActionAtMillis > 0L && (nowMillis - lastCloseActionAtMillis) < CLOSE_ACTION_COOLDOWN_MS) {
            return ForceStopCloseSettingsAction.WaitCooldown
        }
        if (windowCloseCount < MAX_WINDOW_CLOSE_ATTEMPTS && hasWindowCloseNode) {
            return ForceStopCloseSettingsAction.ClickWindowClose
        }
        return if (isSettingsFocused) {
            if (backCount >= MAX_SETTINGS_BACKS) {
                ForceStopCloseSettingsAction.GiveUpAsSuccess
            } else {
                ForceStopCloseSettingsAction.PerformBack
            }
        } else {
            if (unfocusedCloseStartedAtMillis == 0L ||
                (nowMillis - unfocusedCloseStartedAtMillis) < UNFOCUSED_CLOSE_WAIT_MS
            ) {
                ForceStopCloseSettingsAction.WaitUnfocused
            } else {
                ForceStopCloseSettingsAction.GiveUpAsSuccess
            }
        }
    }

    fun remainingCooldownMillis(
        lastCloseActionAtMillis: Long,
        nowMillis: Long
    ): Long {
        if (lastCloseActionAtMillis <= 0L) return 0L
        val elapsed = nowMillis - lastCloseActionAtMillis
        return if (elapsed < CLOSE_ACTION_COOLDOWN_MS) {
            (CLOSE_ACTION_COOLDOWN_MS - elapsed).coerceAtLeast(1L)
        } else {
            0L
        }
    }
}

internal data class ForceStopCandidateNode(
    val viewId: String?,
    val label: String?,
    val isButtonLike: Boolean,
    val isEnabled: Boolean = true,
    val isInAppInfoActionBar: Boolean = false,
    val isInAlertDialog: Boolean = false
)

internal object ForceStopNodeMatcher {
    private val DIALOG_BUTTON_IDS = setOf(
        GeminiNodeDescriptors.ForceStop.ANDROID_BUTTON1,
        GeminiNodeDescriptors.ForceStop.ANDROID_BUTTON2_CANCEL
    )

    fun selectForceStopCandidateIndex(
        nodes: List<ForceStopCandidateNode>,
        labels: ForceStopNodeLabels = ForceStopNodeLabels()
    ): Int? {
        var labelMatchIndex: Int? = null
        var idOnlyMatchIndex: Int? = null
        for ((index, node) in nodes.withIndex()) {
            if (node.isInAlertDialog) continue
            val viewId = node.viewId
            if (viewId != null && viewId in DIALOG_BUTTON_IDS) continue
            val idMatches = viewId != null && labels.forceStopButtonIds.contains(viewId)
            val hasCandidateLabel = containsCandidateLabel(node.label, labels.forceStopButtonCandidates)
            if (idMatches && hasCandidateLabel) {
                return index
            }
            if (labelMatchIndex == null && hasCandidateLabel && node.isButtonLike) {
                labelMatchIndex = index
            }
            if (idOnlyMatchIndex == null && idMatches && node.label.isNullOrBlank()) {
                idOnlyMatchIndex = index
            }
        }
        return labelMatchIndex ?: idOnlyMatchIndex
    }

    fun selectConfirmDialogCandidateIndex(
        nodes: List<ForceStopCandidateNode>,
        labels: ForceStopNodeLabels = ForceStopNodeLabels()
    ): Int? {
        var dialogIdMatchIndex: Int? = null
        var dialogLabelMatchIndex: Int? = null
        var blankIdMatchIndex: Int? = null
        for ((index, node) in nodes.withIndex()) {
            if (node.isInAppInfoActionBar) continue
            val viewId = node.viewId
            val trimmedLabel = node.label?.trim()
            val isCancel = viewId == GeminiNodeDescriptors.ForceStop.ANDROID_BUTTON2_CANCEL ||
                trimmedLabel.equals("취소", ignoreCase = true) ||
                trimmedLabel.equals("Cancel", ignoreCase = true)
            if (isCancel) continue

            val idMatches = viewId != null && labels.confirmDialogButtonIds.contains(viewId)
            val hasCandidateLabel = containsCandidateLabel(node.label, labels.confirmDialogCandidates)

            // Priority 1: Standard AlertDialog positive button ID + confirmation label
            if (idMatches && hasCandidateLabel) {
                return index
            }
            // Priority 2: Standard AlertDialog positive button ID inside an AlertDialog container (any locale)
            if (dialogIdMatchIndex == null && node.isInAlertDialog && idMatches) {
                dialogIdMatchIndex = index
            }
            // Priority 3: Custom/Material/Compose AlertDialog confirm button by label inside dialog container
            if (dialogLabelMatchIndex == null && node.isInAlertDialog && hasCandidateLabel && node.isButtonLike) {
                dialogLabelMatchIndex = index
            }
            // Priority 4: Standard AlertDialog positive button ID with blank label
            if (blankIdMatchIndex == null && idMatches && trimmedLabel.isNullOrEmpty()) {
                blankIdMatchIndex = index
            }
        }
        return dialogIdMatchIndex ?: dialogLabelMatchIndex ?: blankIdMatchIndex
    }

    internal fun containsCandidateLabel(label: String?, candidates: List<String>): Boolean {
        if (label.isNullOrBlank()) return false
        return candidates.any { candidate ->
            candidate.isNotBlank() && label.contains(candidate, ignoreCase = true)
        }
    }
}

internal class GoogleAppForceStopAutomation(
    private val rootProvider: () -> AccessibilityNodeInfo?,
    private val allRootsProvider: () -> List<AccessibilityNodeInfo> = { listOfNotNull(rootProvider()) },
    private val currentPackageProvider: () -> String?,
    private val performBack: () -> Boolean,
    private val launchDetails: () -> Boolean,
    private val labels: ForceStopNodeLabels = ForceStopNodeLabels(),
    private val waitForNextCheck: suspend (Long) -> Unit = { delay(it) },
    private val settleDelay: suspend (Long) -> Unit = { delay(it) },
    private val uptimeMillisProvider: () -> Long = { SystemClock.uptimeMillis() }
) {
    private enum class Phase {
        LAUNCH_SETTINGS,
        FIND_FORCE_STOP,
        CLICK_FORCE_STOP,
        WAIT_CONFIRM_DIALOG,
        WAIT_FORCE_STOP_SETTLED,
        CLOSE_SETTINGS
    }

    suspend fun execute(): MemoryCleanupResult {
        if (!launchDetails()) {
            return MemoryCleanupResult.Failure("Google 앱 설정 화면 실행에 실패했습니다.")
        }

        var phase = Phase.LAUNCH_SETTINGS
        var phaseStartedAtMillis = uptimeMillisProvider()

        fun transitionTo(nextPhase: Phase) {
            phase = nextPhase
            phaseStartedAtMillis = uptimeMillisProvider()
        }

        suspend fun waitOrFail(
            failureMessage: String,
            maxDelayMillis: Long? = null
        ): MemoryCleanupResult.Failure? {
            val elapsedMillis = uptimeMillisProvider() - phaseStartedAtMillis
            val retryWaitMillis = AutomationRetryWaitPolicy.nextDelayMillis(elapsedMillis)
                ?: return MemoryCleanupResult.Failure(failureMessage)
            val effectiveWaitMillis = if (maxDelayMillis != null) {
                minOf(retryWaitMillis, maxDelayMillis.coerceAtLeast(1L))
            } else {
                retryWaitMillis
            }
            waitForNextCheck(effectiveWaitMillis)
            return null
        }

        while (true) {
            when (phase) {
                Phase.LAUNCH_SETTINGS -> {
                    if (isSettingsVisible()) {
                        transitionTo(Phase.FIND_FORCE_STOP)
                    } else {
                        waitOrFail("설정 화면을 찾지 못했습니다.")?.let { return it }
                    }
                }

                Phase.FIND_FORCE_STOP -> {
                    val nodes = settingsNodes()
                    val forceStopNode = findForceStopNode(nodes)
                    if (forceStopNode != null) {
                        if (!forceStopNode.isEnabled) {
                            // 이미 비활성화(회색)된 상태면 프로세스가 종료되어 있는 상태이므로 성공 처리 후 복귀
                            transitionTo(Phase.CLOSE_SETTINGS)
                        } else {
                            transitionTo(Phase.CLICK_FORCE_STOP)
                        }
                    } else {
                        waitOrFail("강제 중지 버튼을 찾지 못했습니다.")?.let { return it }
                    }
                }

                Phase.CLICK_FORCE_STOP -> {
                    val nodes = settingsNodes()
                    val forceStopNode = findForceStopNode(nodes)
                    if (forceStopNode != null) {
                        if (!forceStopNode.isEnabled) {
                            transitionTo(Phase.CLOSE_SETTINGS)
                        } else if (AccessibilityNodeTraversal.clickNodeOrParent(forceStopNode, maxDepth = MAX_ANCESTOR_SEARCH_DEPTH)) {
                            transitionTo(Phase.WAIT_CONFIRM_DIALOG)
                        } else {
                            waitOrFail("강제 중지 버튼을 누르지 못했습니다.")?.let { return it }
                        }
                    } else {
                        waitOrFail("강제 중지 버튼을 찾지 못했습니다.")?.let { return it }
                    }
                }

                Phase.WAIT_CONFIRM_DIALOG -> {
                    val nodes = settingsNodes().toList().asSequence()
                    val confirmNode = findConfirmDialogNode(nodes)
                    if (confirmNode != null) {
                        if (AccessibilityNodeTraversal.clickNodeOrParent(confirmNode, maxDepth = MAX_ANCESTOR_SEARCH_DEPTH)) {
                            transitionTo(Phase.WAIT_FORCE_STOP_SETTLED)
                            settleDelay(ForceStopCloseSettingsPolicy.POST_CONFIRM_MIN_SETTLE_MS)
                        } else {
                            waitOrFail("강제 중지 확인 버튼을 누르지 못했습니다.")?.let { return it }
                        }
                    } else {
                        // 확인 다이얼로그가 없는 특수 기기 대비 Fallback:
                        // 충분한 대기 시간(1.5초) 후에도 팝업이 없고 강제 중지 버튼이 비활성화된 경우에만 완료 처리
                        val elapsedMillis = uptimeMillisProvider() - phaseStartedAtMillis
                        val forceStopNode = findForceStopNode(nodes)
                        if (elapsedMillis >= NO_DIALOG_FALLBACK_WAIT_MS && forceStopNode != null && !forceStopNode.isEnabled) {
                            transitionTo(Phase.CLOSE_SETTINGS)
                        } else {
                            waitOrFail("강제 중지 확인 팝업을 찾지 못했습니다.")?.let { return it }
                        }
                    }
                }

                Phase.WAIT_FORCE_STOP_SETTLED -> {
                    if (!isSettingsVisible()) {
                        settleDelay(ForceStopCloseSettingsPolicy.POST_SETTINGS_CLOSE_SETTLE_MS)
                        return MemoryCleanupResult.Success
                    }
                    val nodes = settingsNodes().toList().asSequence()
                    val confirmNode = findConfirmDialogNode(nodes)
                    val forceStopNode = findForceStopNode(nodes)
                    val elapsedMillis = uptimeMillisProvider() - phaseStartedAtMillis
                    if ((confirmNode == null && forceStopNode != null && !forceStopNode.isEnabled) ||
                        elapsedMillis >= ForceStopCloseSettingsPolicy.POST_CONFIRM_FORCE_STOP_SETTLE_MAX_MS
                    ) {
                        transitionTo(Phase.CLOSE_SETTINGS)
                    } else {
                        val waitMs = minOf(
                            ForceStopCloseSettingsPolicy.FORCE_STOP_SETTLE_POLL_MS,
                            (ForceStopCloseSettingsPolicy.POST_CONFIRM_FORCE_STOP_SETTLE_MAX_MS - elapsedMillis).coerceAtLeast(1L)
                        )
                        waitForNextCheck(waitMs)
                    }
                }

                Phase.CLOSE_SETTINGS -> {
                    return closeSettingsLoop(phaseStartedAtMillis)
                }
            }
        }
    }

    internal suspend fun closeSettingsLoop(
        phaseStartedAtMillis: Long = uptimeMillisProvider()
    ): MemoryCleanupResult {
        var backCount = 0
        var windowCloseCount = 0
        var lastCloseActionAtMillis = 0L
        var unfocusedCloseStartedAtMillis = 0L

        suspend fun waitOrFail(
            failureMessage: String,
            maxDelayMillis: Long? = null
        ): MemoryCleanupResult.Failure? {
            val elapsedMillis = uptimeMillisProvider() - phaseStartedAtMillis
            val retryWaitMillis = AutomationRetryWaitPolicy.nextDelayMillis(elapsedMillis)
                ?: return MemoryCleanupResult.Failure(failureMessage)
            val effectiveWaitMillis = if (maxDelayMillis != null) {
                minOf(retryWaitMillis, maxDelayMillis.coerceAtLeast(1L))
            } else {
                retryWaitMillis
            }
            waitForNextCheck(effectiveWaitMillis)
            return null
        }

        while (true) {
            val now = uptimeMillisProvider()
            val settingsFocused = isSettingsFocused()
            val inCooldown = lastCloseActionAtMillis > 0L &&
                (now - lastCloseActionAtMillis) < ForceStopCloseSettingsPolicy.CLOSE_ACTION_COOLDOWN_MS
            val shouldFetchAllRoots = !settingsFocused ||
                (!inCooldown && windowCloseCount < ForceStopCloseSettingsPolicy.MAX_WINDOW_CLOSE_ATTEMPTS)
            val currentRoots = if (shouldFetchAllRoots) {
                allRootsProvider().ifEmpty { listOfNotNull(rootProvider()) }
            } else {
                emptyList()
            }
            val settingsVisible = settingsFocused || currentRoots.any { isSettingsPackage(it.packageName) }
            // 삼성 DeX / 프리폼 창 환경에서는 뒤로가기로 창이 닫히지 않으므로 쿨다운 경과 후 상단 X(닫기) 버튼을 우선 탐색합니다.
            val closeNode = if (
                settingsVisible &&
                !inCooldown &&
                windowCloseCount < ForceStopCloseSettingsPolicy.MAX_WINDOW_CLOSE_ATTEMPTS
            ) {
                findSettingsWindowCloseNode(currentRoots)
            } else {
                null
            }
            val action = ForceStopCloseSettingsPolicy.decide(
                isSettingsVisible = settingsVisible,
                isSettingsFocused = settingsFocused,
                hasWindowCloseNode = closeNode != null,
                windowCloseCount = windowCloseCount,
                backCount = backCount,
                lastCloseActionAtMillis = lastCloseActionAtMillis,
                unfocusedCloseStartedAtMillis = unfocusedCloseStartedAtMillis,
                nowMillis = now
            )
            when (action) {
                ForceStopCloseSettingsAction.Completed,
                ForceStopCloseSettingsAction.GiveUpAsSuccess -> {
                    settleDelay(ForceStopCloseSettingsPolicy.POST_SETTINGS_CLOSE_SETTLE_MS)
                    return MemoryCleanupResult.Success
                }

                ForceStopCloseSettingsAction.WaitCooldown -> {
                    val remainingMs = ForceStopCloseSettingsPolicy.remainingCooldownMillis(
                        lastCloseActionAtMillis = lastCloseActionAtMillis,
                        nowMillis = now
                    )
                    waitOrFail("설정 화면을 닫지 못했습니다.", maxDelayMillis = remainingMs)?.let { return it }
                }

                ForceStopCloseSettingsAction.ClickWindowClose -> {
                    if (closeNode != null && AccessibilityNodeTraversal.clickNodeOrParent(closeNode, maxDepth = MAX_ANCESTOR_SEARCH_DEPTH)) {
                        windowCloseCount += 1
                        lastCloseActionAtMillis = uptimeMillisProvider()
                        unfocusedCloseStartedAtMillis = 0L
                    }
                    waitOrFail(
                        "설정 화면을 닫지 못했습니다.",
                        maxDelayMillis = ForceStopCloseSettingsPolicy.CLOSE_ACTION_COOLDOWN_MS
                    )?.let { return it }
                }

                ForceStopCloseSettingsAction.PerformBack -> {
                    // 창 목록 IPC 조회 중 설정 창이 이미 닫히고 호스트 앱(GemGemGen)으로 포커스가 돌아온 경우 뒤로가기 오입력을 차단합니다.
                    if (!isSettingsFocused()) {
                        if (unfocusedCloseStartedAtMillis == 0L) {
                            unfocusedCloseStartedAtMillis = uptimeMillisProvider()
                        }
                        waitOrFail(
                            "설정 화면을 닫지 못했습니다.",
                            maxDelayMillis = ForceStopCloseSettingsPolicy.FORCE_STOP_SETTLE_POLL_MS
                        )?.let { return it }
                    } else if (performBack()) {
                        backCount += 1
                        lastCloseActionAtMillis = uptimeMillisProvider()
                        unfocusedCloseStartedAtMillis = 0L
                        waitOrFail(
                            "설정 화면을 닫지 못했습니다.",
                            maxDelayMillis = ForceStopCloseSettingsPolicy.CLOSE_ACTION_COOLDOWN_MS
                        )?.let { return it }
                    } else {
                        waitOrFail("설정 화면 뒤로 가기에 실패했습니다.")?.let { return it }
                    }
                }

                ForceStopCloseSettingsAction.WaitUnfocused -> {
                    if (unfocusedCloseStartedAtMillis == 0L) {
                        unfocusedCloseStartedAtMillis = uptimeMillisProvider()
                    }
                    waitOrFail("설정 화면을 닫지 못했습니다.")?.let { return it }
                }
            }
        }
    }

    private fun isSettingsPackage(packageName: CharSequence?): Boolean {
        val pkg = packageName?.toString() ?: return false
        return labels.settingsPackageNames.any { it.equals(pkg, ignoreCase = true) }
    }

    private fun isSettingsFocused(): Boolean {
        return isSettingsPackage(currentPackageProvider())
    }

    private fun isSettingsVisible(): Boolean {
        return isSettingsFocused() || findSettingsRoots().isNotEmpty()
    }

    private fun findSettingsRoots(): List<AccessibilityNodeInfo> {
        val roots = allRootsProvider().ifEmpty { listOfNotNull(rootProvider()) }
        return roots.filter { isSettingsPackage(it.packageName) }
    }

    private fun findSettingsWindowCloseNode(
        allRoots: List<AccessibilityNodeInfo>
    ): AccessibilityNodeInfo? {
        val (settingsRoots, nonSettingsRoots) = allRoots.partition { isSettingsPackage(it.packageName) }
        if (settingsRoots.isEmpty()) return null

        // 1순위: 설정 창 자체 루트(DecorCaptionView 등) 내부의 창 닫기 버튼
        for (root in settingsRoots) {
            val match = findWindowCloseCandidate(AccessibilityNodeTraversal.lazyTraverse(root))
            if (match != null) return match
        }

        // 2순위: One UI 6+/WM Shell 환경에서 별도 systemui 캡션 창으로 분리된 경우
        // 설정 창 우측 상단 경계와 일치하는 close_window 노드만 허용해 다른 DeX 창 오클릭을 차단합니다.
        val settingsRects = settingsRoots.mapNotNull(::nodeBoundsOrNull)
        if (settingsRects.isEmpty()) return null

        for (root in nonSettingsRoots) {
            val pkg = root.packageName?.toString().orEmpty()
            if (!pkg.equals("com.android.systemui", ignoreCase = true) && !pkg.equals("android", ignoreCase = true)) {
                continue
            }
            for (node in AccessibilityNodeTraversal.lazyTraverse(root)) {
                if (!matchesWindowCloseId(node) && !matchesWindowCloseExactLabel(node)) continue
                val nodeRect = nodeBoundsOrNull(node) ?: continue
                if (settingsRects.any { settingsRect -> isTopRightCaptionCloseBounds(nodeRect, settingsRect) }) {
                    return node
                }
            }
        }
        return null
    }

    private fun findWindowCloseCandidate(nodes: Sequence<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        var exactLabelMatch: AccessibilityNodeInfo? = null
        for (node in nodes) {
            if (matchesWindowCloseId(node)) {
                return node
            }
            if (exactLabelMatch == null && matchesWindowCloseExactLabel(node) && isButtonLike(node)) {
                exactLabelMatch = node
            }
        }
        return exactLabelMatch
    }

    private fun matchesWindowCloseId(node: AccessibilityNodeInfo): Boolean {
        val id = node.viewIdResourceName ?: return false
        if (labels.windowCloseButtonIds.any { it.equals(id, ignoreCase = true) }) {
            return true
        }
        return labels.windowCloseButtonIdSuffixes.any { id.endsWith(it, ignoreCase = true) }
    }

    private fun matchesWindowCloseExactLabel(node: AccessibilityNodeInfo): Boolean {
        val value = nodeValue(node)?.trim() ?: return false
        return labels.windowCloseButtonCandidates.any { it.equals(value, ignoreCase = true) }
    }

    private fun nodeBoundsOrNull(node: AccessibilityNodeInfo): WindowRect? {
        val rect = Rect()
        return runCatching {
            node.getBoundsInScreen(rect)
            WindowRect(rect.left, rect.top, rect.right, rect.bottom)
        }.getOrNull()
    }

    private fun settingsNodes(): Sequence<AccessibilityNodeInfo> {
        val allRoots = allRootsProvider().ifEmpty { listOfNotNull(rootProvider()) }
        val targetRoots = allRoots.filter { isSettingsPackage(it.packageName) }.ifEmpty { allRoots }
        return targetRoots.asSequence().flatMap { root -> AccessibilityNodeTraversal.lazyTraverse(root) }
    }

    private fun findForceStopNode(nodes: Sequence<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        return findMatchingNode(
            nodes = nodes,
            targetIds = labels.forceStopButtonIds,
            targetLabels = labels.forceStopButtonCandidates,
            selector = { candidates -> ForceStopNodeMatcher.selectForceStopCandidateIndex(candidates, labels) }
        )
    }

    private fun findConfirmDialogNode(nodes: Sequence<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        return findMatchingNode(
            nodes = nodes,
            targetIds = labels.confirmDialogButtonIds,
            targetLabels = labels.confirmDialogCandidates,
            selector = { candidates -> ForceStopNodeMatcher.selectConfirmDialogCandidateIndex(candidates, labels) }
        )
    }

    private fun findMatchingNode(
        nodes: Sequence<AccessibilityNodeInfo>,
        targetIds: List<String>,
        targetLabels: List<String>,
        selector: (List<ForceStopCandidateNode>) -> Int?
    ): AccessibilityNodeInfo? {
        val rawNodes = mutableListOf<AccessibilityNodeInfo>()
        val candidates = mutableListOf<ForceStopCandidateNode>()
        for (node in nodes) {
            val viewId = node.viewIdResourceName
            val label = nodeValue(node)
            val idPotentiallyMatches = viewId != null && targetIds.contains(viewId)
            val labelPotentiallyMatches = ForceStopNodeMatcher.containsCandidateLabel(label, targetLabels)
            if (!idPotentiallyMatches && !labelPotentiallyMatches) {
                continue
            }
            val (isInAppInfoActionBar, isInAlertDialog) = resolveAncestorContext(node)
            rawNodes.add(node)
            candidates.add(
                ForceStopCandidateNode(
                    viewId = viewId,
                    label = label,
                    isButtonLike = isButtonLike(node),
                    isEnabled = node.isEnabled,
                    isInAppInfoActionBar = isInAppInfoActionBar,
                    isInAlertDialog = isInAlertDialog
                )
            )
        }
        val selectedIndex = selector(candidates) ?: return null
        return rawNodes.getOrNull(selectedIndex)
    }

    private fun resolveAncestorContext(node: AccessibilityNodeInfo): Pair<Boolean, Boolean> {
        var isInAppInfoActionBar = false
        var isInAlertDialog = false
        var current = node.parent
        var depth = 0
        while (current != null && depth < MAX_ANCESTOR_SEARCH_DEPTH) {
            val id = current.viewIdResourceName
            if (id != null) {
                if (!isInAppInfoActionBar &&
                    GeminiNodeDescriptors.ForceStop.APP_INFO_ACTION_BAR_CONTAINER_IDS.any { it.equals(id, ignoreCase = true) }
                ) {
                    isInAppInfoActionBar = true
                }
                if (!isInAlertDialog &&
                    GeminiNodeDescriptors.ForceStop.ALERT_DIALOG_CONTAINER_ID_SUFFIXES.any { id.endsWith(it, ignoreCase = true) }
                ) {
                    isInAlertDialog = true
                }
            }
            if (isInAppInfoActionBar && isInAlertDialog) break
            current = current.parent
            depth += 1
        }
        return isInAppInfoActionBar to isInAlertDialog
    }

    private fun nodeValue(node: AccessibilityNodeInfo): String? {
        return listOfNotNull(
            node.text?.toString(),
            node.contentDescription?.toString()
        ).firstOrNull { it.isNotBlank() }
    }

    private fun isButtonLike(node: AccessibilityNodeInfo): Boolean {
        val className = node.className?.toString().orEmpty()
        return className.endsWith("Button") || node.isClickable
    }

    private companion object {
        const val MAX_ANCESTOR_SEARCH_DEPTH = 5
        const val NO_DIALOG_FALLBACK_WAIT_MS = 1500L
    }
}
