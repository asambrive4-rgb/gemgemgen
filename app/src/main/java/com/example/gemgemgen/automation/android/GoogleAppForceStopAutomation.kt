// 역할: Google 앱 상세 설정 화면에서 강제 중지 및 확인 팝업을 조작하고, 일반/삼성 DeX 창 환경에 맞춰 설정 화면을 닫아 메모리를 확보합니다.
package com.example.gemgemgen.automation.android

import android.graphics.Rect
import android.os.Handler
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.example.gemgemgen.automation.domain.AutomationRetryWaitPolicy
import com.example.gemgemgen.automation.usecase.MemoryCleanupResult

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

internal class GoogleAppForceStopAutomation(
    private val handler: Handler,
    private val rootProvider: () -> AccessibilityNodeInfo?,
    private val allRootsProvider: () -> List<AccessibilityNodeInfo> = { listOfNotNull(rootProvider()) },
    private val currentPackageProvider: () -> String?,
    private val performBack: () -> Boolean,
    private val launchDetails: () -> Boolean,
    private val onFinished: (MemoryCleanupResult) -> Unit,
    private val labels: ForceStopNodeLabels = ForceStopNodeLabels()
) {
    private enum class Phase {
        LAUNCH_SETTINGS,
        FIND_FORCE_STOP,
        CLICK_FORCE_STOP,
        WAIT_CONFIRM_DIALOG,
        CLOSE_SETTINGS
    }

    private var active = false
    private var phase = Phase.LAUNCH_SETTINGS
    private var phaseStartedAtMillis = 0L
    private var backCount = 0
    private var windowCloseCount = 0
    private var unfocusedCloseWaitCount = 0

    fun start() {
        if (active) return
        active = true
        if (!launchDetails()) {
            finish(MemoryCleanupResult.Failure("Google 앱 설정 화면 실행에 실패했습니다."))
            return
        }
        enter(Phase.LAUNCH_SETTINGS)
    }

    fun cancel() {
        active = false
    }

    private fun enter(nextPhase: Phase, initialDelayMillis: Long = 0L) {
        if (!active) return
        phase = nextPhase
        phaseStartedAtMillis = SystemClock.uptimeMillis()
        if (nextPhase == Phase.CLOSE_SETTINGS) {
            backCount = 0
            windowCloseCount = 0
            unfocusedCloseWaitCount = 0
        }
        if (initialDelayMillis > 0L) {
            handler.postDelayed(
                {
                    if (active) checkPhase()
                },
                initialDelayMillis
            )
        } else {
            checkPhase()
        }
    }

    private fun checkPhase() {
        if (!active) return

        when (phase) {
            Phase.LAUNCH_SETTINGS -> {
                if (isSettingsVisible()) {
                    enter(Phase.FIND_FORCE_STOP)
                } else {
                    retryOrFail("설정 화면을 찾지 못했습니다.") { checkPhase() }
                }
            }

            Phase.FIND_FORCE_STOP -> {
                val nodes = allNodes()
                val forceStopNode = findForceStopNode(nodes)
                if (forceStopNode != null) {
                    if (!forceStopNode.isEnabled) {
                        // 이미 비활성화(회색)된 상태면 프로세스가 종료되어 있는 상태이므로 성공 처리 후 복귀
                        enter(Phase.CLOSE_SETTINGS)
                    } else {
                        enter(Phase.CLICK_FORCE_STOP)
                    }
                } else {
                    retryOrFail("강제 중지 버튼을 찾지 못했습니다.") { checkPhase() }
                }
            }

            Phase.CLICK_FORCE_STOP -> {
                val nodes = allNodes()
                val forceStopNode = findForceStopNode(nodes)
                if (forceStopNode != null) {
                    if (!forceStopNode.isEnabled) {
                        enter(Phase.CLOSE_SETTINGS)
                    } else if (AccessibilityNodeTraversal.clickNodeOrParent(forceStopNode, maxDepth = MAX_ANCESTOR_SEARCH_DEPTH)) {
                        enter(Phase.WAIT_CONFIRM_DIALOG)
                    } else {
                        retryOrFail("강제 중지 버튼을 누르지 못했습니다.") { checkPhase() }
                    }
                } else {
                    retryOrFail("강제 중지 버튼을 찾지 못했습니다.") { checkPhase() }
                }
            }

            Phase.WAIT_CONFIRM_DIALOG -> {
                val nodes = allNodes()
                val confirmNode = findConfirmDialogNode(nodes)
                if (confirmNode != null) {
                    if (AccessibilityNodeTraversal.clickNodeOrParent(confirmNode, maxDepth = MAX_ANCESTOR_SEARCH_DEPTH)) {
                        enter(Phase.CLOSE_SETTINGS, initialDelayMillis = POST_CONFIRM_CLOSE_DELAY_MS)
                    } else {
                        retryOrFail("강제 중지 확인 버튼을 누르지 못했습니다.") { checkPhase() }
                    }
                } else {
                    // 확인 다이얼로그가 없는 특수 기기 대비 Fallback:
                    // 충분한 대기 시간(1.5초) 후에도 팝업이 없고 강제 중지 버튼이 비활성화된 경우에만 완료 처리
                    val elapsedMillis = SystemClock.uptimeMillis() - phaseStartedAtMillis
                    val forceStopNode = findForceStopNode(nodes)
                    if (elapsedMillis >= NO_DIALOG_FALLBACK_WAIT_MS && forceStopNode != null && !forceStopNode.isEnabled) {
                        enter(Phase.CLOSE_SETTINGS)
                    } else {
                        retryOrFail("강제 중지 확인 팝업을 찾지 못했습니다.") { checkPhase() }
                    }
                }
            }

            Phase.CLOSE_SETTINGS -> {
                if (!isSettingsVisible()) {
                    finish(MemoryCleanupResult.Success)
                    return
                }

                // 삼성 DeX / 프리폼 창 환경에서는 뒤로가기로 창이 닫히지 않으므로 설정 창 상단 X(닫기) 버튼을 우선 클릭합니다.
                if (windowCloseCount < MAX_WINDOW_CLOSE_ATTEMPTS) {
                    val closeNode = findSettingsWindowCloseNode()
                    if (closeNode != null && AccessibilityNodeTraversal.clickNodeOrParent(closeNode, maxDepth = MAX_ANCESTOR_SEARCH_DEPTH)) {
                        windowCloseCount += 1
                        retryOrFail("설정 화면을 닫지 못했습니다.") { checkPhase() }
                        return
                    }
                }

                if (isSettingsFocused()) {
                    if (backCount >= MAX_SETTINGS_BACKS) {
                        finish(MemoryCleanupResult.Success)
                    } else if (performBack()) {
                        backCount += 1
                        retryOrFail("설정 화면을 닫지 못했습니다.") { checkPhase() }
                    } else {
                        retryOrFail("설정 화면 뒤로 가기에 실패했습니다.") { checkPhase() }
                    }
                } else if (windowCloseCount < MAX_WINDOW_CLOSE_ATTEMPTS && unfocusedCloseWaitCount < MAX_UNFOCUSED_CLOSE_WAITS) {
                    // 확인 팝업 직후 캡션 바나 포커스가 아직 정착되지 않았을 수 있으므로 짧게 재확인합니다.
                    unfocusedCloseWaitCount += 1
                    retryOrFail("설정 화면을 닫지 못했습니다.") { checkPhase() }
                } else {
                    finish(MemoryCleanupResult.Success)
                }
            }
        }
    }

    private fun retryOrFail(failureMessage: String, retry: () -> Unit) {
        if (!active) return

        val elapsedMillis = SystemClock.uptimeMillis() - phaseStartedAtMillis
        val retryWaitMillis = AutomationRetryWaitPolicy.nextDelayMillis(elapsedMillis)
        if (retryWaitMillis == null) {
            finish(MemoryCleanupResult.Failure(failureMessage))
        } else {
            handler.postDelayed(
                {
                    if (active) retry()
                },
                retryWaitMillis
            )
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

    private fun findSettingsWindowCloseNode(): AccessibilityNodeInfo? {
        val settingsRoots = findSettingsRoots()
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

        val nonSettingsRoots = allRootsProvider().filterNot { isSettingsPackage(it.packageName) }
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

    private fun allNodes(): Sequence<AccessibilityNodeInfo> {
        val roots = allRootsProvider().ifEmpty { listOfNotNull(rootProvider()) }
        return roots.asSequence().flatMap { root -> AccessibilityNodeTraversal.lazyTraverse(root) }
    }

    private fun findForceStopNode(nodes: Sequence<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        var labelMatch: AccessibilityNodeInfo? = null
        var idOnlyMatch: AccessibilityNodeInfo? = null
        for (node in nodes) {
            val idMatches = node.viewIdResourceName != null && labels.forceStopButtonIds.contains(node.viewIdResourceName)
            val hasCandidateLabel = hasLabel(node, labels.forceStopButtonCandidates)
            if (idMatches && hasCandidateLabel) {
                return node
            }
            if (labelMatch == null && hasCandidateLabel && isButtonLike(node)) {
                labelMatch = node
            }
            if (idOnlyMatch == null && idMatches) {
                idOnlyMatch = node
            }
        }
        return labelMatch ?: idOnlyMatch
    }

    private fun findConfirmDialogNode(nodes: Sequence<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        var idOnlyMatch: AccessibilityNodeInfo? = null
        var labelMatch: AccessibilityNodeInfo? = null
        for (node in nodes) {
            val idMatches = node.viewIdResourceName != null && labels.confirmDialogButtonIds.contains(node.viewIdResourceName)
            val hasCandidateLabel = hasLabel(node, labels.confirmDialogCandidates)
            if (idMatches && hasCandidateLabel) {
                return node
            }
            if (idOnlyMatch == null && idMatches) {
                idOnlyMatch = node
            }
            if (labelMatch == null) {
                val isCancel = node.viewIdResourceName == GeminiNodeDescriptors.ForceStop.ANDROID_BUTTON2_CANCEL ||
                    nodeValue(node)?.equals("취소", ignoreCase = true) == true
                if (!isCancel && hasCandidateLabel && isButtonLike(node)) {
                    labelMatch = node
                }
            }
        }
        return idOnlyMatch ?: labelMatch
    }

    private fun hasLabel(node: AccessibilityNodeInfo, candidates: List<String>): Boolean {
        val value = nodeValue(node) ?: return false
        return candidates.any { candidate ->
            candidate.isNotBlank() && value.contains(candidate, ignoreCase = true)
        }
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

    private fun finish(result: MemoryCleanupResult) {
        if (!active) return
        active = false
        onFinished(result)
    }

    private companion object {
        const val MAX_SETTINGS_BACKS = 3
        const val MAX_WINDOW_CLOSE_ATTEMPTS = 2
        const val MAX_UNFOCUSED_CLOSE_WAITS = 3
        const val MAX_ANCESTOR_SEARCH_DEPTH = 5
        const val POST_CONFIRM_CLOSE_DELAY_MS = 250L
        const val NO_DIALOG_FALLBACK_WAIT_MS = 1500L
    }
}
