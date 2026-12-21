// 역할: 이벤트 반응형 접근성 신호, 최근 앱 제어, 제스처 주입, 코루틴 기반 메모리 정리·계정 자동 전환 및 안정적인 싱글톤 인프라 게이트웨이를 제공하는 접근성 인프라 서비스
package com.example.gemgemgen.automation.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipDescription
import android.os.PersistableBundle
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.usecase.CloseGeminiAppResult
import com.example.gemgemgen.automation.usecase.MemoryCleanupResult
import com.example.gemgemgen.automation.usecase.NewChatMode
import com.example.gemgemgen.automation.usecase.PromptAutomationGateway
import com.example.gemgemgen.automation.usecase.SwitchGeminiAccountResult
import com.example.gemgemgen.core.AppDefaults
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class GeminiAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val windowChangeEvents = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    @Volatile
    private var isPromptAutomationActive: Boolean = false
    private var closeAppJob: Job? = null
    private var closeAppTearDownReason: String? = null
    private var memoryCleanupJob: Job? = null
    private var memoryCleanupTearDownReason: String? = null
    private var accountSwitchJob: Job? = null
    private var accountSwitchTearDownReason: String? = null
    private var closeTaskTitle: String = GEMINI_TASK_TITLE
    private var closeTaskDescription: String = GEMINI_CLOSE_DESCRIPTION
    private val settingsStore by lazy { AutomationSettingsStore(applicationContext) }

    private fun freshActiveRoot(): AccessibilityNodeInfo? {
        runCatching { clearCache() }
        return runCatching { rootInActiveWindow }.getOrNull()
    }

    private fun freshAllRoots(): List<AccessibilityNodeInfo> {
        runCatching { clearCache() }
        val activeRoot = runCatching { rootInActiveWindow }.getOrNull()
        val winRoots = runCatching { windows.mapNotNull { it.root } }.getOrNull().orEmpty()
        return (listOfNotNull(activeRoot) + winRoots).distinct()
    }

    private fun isAnyAutomationJobActive(): Boolean {
        return memoryCleanupJob?.isActive == true ||
            accountSwitchJob?.isActive == true ||
            closeAppJob?.isActive == true ||
            ProcessAutomationHolder.current()?.runState?.value is AutomationRunState.Running
    }

    private fun findTargetAppRoot(targetPackages: Set<String>): AccessibilityNodeInfo? {
        val roots = freshAllRoots()
        return roots.firstOrNull { it.packageName?.toString() in targetPackages } ?: roots.firstOrNull()
    }

    private val geminiAutomation by lazy {
        GeminiPromptAutomation(
            coroutineScope = serviceScope,
            rootProvider = { findTargetAppRoot(GeminiAccessibilityNodeFinder.GEMINI_ACCESSIBILITY_PACKAGES) },
            copyToClipboard = ::copyTextToClipboard,
            isSidebarOpenModeEnabled = { settingsStore.geminiSidebarOpenMode.first() },
            waitForRetry = ::awaitWindowChangeOrTimeout,
            onActiveStateChanged = { active ->
                isPromptAutomationActive = active
                syncWindowEventTracking()
            },
            isTargetAppForeground = {
                freshAllRoots().any {
                    it.packageName?.toString() in GeminiAccessibilityNodeFinder.GEMINI_ACCESSIBILITY_PACKAGES
                }
            },
            relaunchTargetApp = {
                launchTargetAppPackage(
                    context = applicationContext,
                    packageName = AppDefaults.GEMINI_PACKAGE_NAME,
                    fallbackPackageName = AppDefaults.GOOGLE_QUICK_SEARCH_BOX_PACKAGE_NAME,
                    activityStarterContext = this
                )
            }
        )
    }
    private val chatGptAutomation by lazy {
        ChatGptPromptAutomation(
            coroutineScope = serviceScope,
            rootProvider = { findTargetAppRoot(setOf(AppDefaults.CHATGPT_PACKAGE_NAME)) },
            copyToClipboard = ::copyTextToClipboard
        )
    }
    private val flowAutomation by lazy {
        FlowPromptAutomation(
            coroutineScope = serviceScope,
            rootProvider = { findTargetAppRoot(setOf(AppDefaults.FLOW_PACKAGE_NAME)) },
            tapAtCoordinates = { x, y, onCompleted ->
                tapCoordinates(x, y, onCompleted)
            }
        )
    }

    override fun onServiceConnected() {
        setInstance(this)
        setWindowEventTracking(enabled = false)
    }

    private fun setWindowEventTracking(enabled: Boolean) {
        runCatching {
            serviceInfo = serviceInfo?.apply {
                eventTypes = if (enabled) {
                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                        AccessibilityEvent.TYPE_WINDOWS_CHANGED or
                        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                } else {
                    0
                }
                notificationTimeout = if (enabled) 50L else 0L
                flags = flags or
                    AccessibilityServiceInfo.DEFAULT or
                    AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                    AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null) {
            windowChangeEvents.tryEmit(Unit)
        }
    }

    private suspend fun awaitWindowChangeOrTimeout(maxWaitMillis: Long) {
        if (maxWaitMillis <= 0L) return
        withTimeoutOrNull(maxWaitMillis) {
            windowChangeEvents.first()
        }
    }

    private fun syncWindowEventTracking() {
        val shouldTrack = isPromptAutomationActive ||
            memoryCleanupJob?.isActive == true ||
            accountSwitchJob?.isActive == true
        if (Looper.myLooper() == Looper.getMainLooper()) {
            setWindowEventTracking(enabled = shouldTrack)
        } else {
            handler.post { setWindowEventTracking(enabled = shouldTrack) }
        }
    }

    override fun onInterrupt() {
        // onInterrupt는 화면/다이얼로그 전환 시 시스템이 음성 피드백 중단을 요청할 때도 호출되므로,
        // 진행 중인 접근성 자동화 핸들러(accountSwitch 등)를 강제 종료하지 않습니다.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        // 접근성 서비스는 OS 프로세스가 바인딩 상태를 변경하더라도 앱 컴포넌트 간 통신(activeService)을 유지해야 하므로
        // onUnbind에서 인스턴스를 조기 해제하지 않고 onDestroy에서 안전하게 자원을 정리합니다.
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        tearDownService("접근성 서비스가 종료되었습니다.")
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun tearDownService(reason: String) {
        clearInstance(this)
        isPromptAutomationActive = false
        setWindowEventTracking(enabled = false)
        memoryCleanupTearDownReason = reason
        memoryCleanupJob?.cancel()
        memoryCleanupJob = null
        accountSwitchTearDownReason = reason
        accountSwitchJob?.cancel()
        accountSwitchJob = null
        closeAppTearDownReason = reason
        closeAppJob?.cancel()
        closeAppJob = null
        ProcessAutomationHolder.onAccessibilityLost()
        serviceScope.coroutineContext.cancelChildren()
        handler.removeCallbacksAndMessages(null)
    }

    internal fun gatewayFor(targetApp: AutomationTargetApp): PromptAutomationGateway {
        return when (targetApp) {
            AutomationTargetApp.GEMINI -> geminiAutomation
            AutomationTargetApp.CHATGPT -> chatGptAutomation
            AutomationTargetApp.FLOW -> flowAutomation
        }
    }

    internal suspend fun closeGeminiFromRecents(): CloseGeminiAppResult {
        return closeAppFromRecents(
            taskTitle = GEMINI_TASK_TITLE,
            closeDescription = GEMINI_CLOSE_DESCRIPTION
        )
    }

    internal suspend fun cleanDeviceMemory(
        launchDashboard: () -> Boolean
    ): MemoryCleanupResult {
        return withContext(Dispatchers.Main.immediate) {
            if (isAnyAutomationJobActive()) {
                return@withContext MemoryCleanupResult.InProgress
            }

            memoryCleanupTearDownReason = null
            setWindowEventTracking(enabled = true)
            val deferred = serviceScope.async(Dispatchers.Main.immediate) {
                GoogleAppForceStopAutomation(
                    rootProvider = ::freshActiveRoot,
                    allRootsProvider = ::freshAllRoots,
                    currentPackageProvider = { freshActiveRoot()?.packageName?.toString() },
                    performBack = { performGlobalAction(GLOBAL_ACTION_BACK) },
                    launchDetails = launchDashboard,
                    waitForNextCheck = ::awaitWindowChangeOrTimeout
                ).execute()
            }
            memoryCleanupJob = deferred

            try {
                deferred.await()
            } catch (e: CancellationException) {
                val tearDownReason = memoryCleanupTearDownReason
                if (tearDownReason != null) {
                    MemoryCleanupResult.Failure(tearDownReason)
                } else {
                    deferred.cancel()
                    throw e
                }
            } finally {
                if (memoryCleanupJob === deferred) {
                    memoryCleanupJob = null
                    memoryCleanupTearDownReason = null
                }
                syncWindowEventTracking()
            }
        }
    }

    internal suspend fun switchGeminiAccount(
        targetEmail: String,
        targetAlias: String,
        returnToHostApp: Boolean,
        launchGemini: () -> Boolean,
        launchHostApp: () -> Boolean
    ): SwitchGeminiAccountResult {
        return withContext(Dispatchers.Main.immediate) {
            if (isAnyAutomationJobActive()) {
                return@withContext SwitchGeminiAccountResult.InProgress
            }

            accountSwitchTearDownReason = null
            setWindowEventTracking(enabled = true)
            val deferred = serviceScope.async(Dispatchers.Main.immediate) {
                val nodeFinder = GeminiAccountSwitchNodeFinder(
                    labels = GeminiAccountSwitchNodeLabels(),
                    rootProvider = { findTargetAppRoot(GeminiAccessibilityNodeFinder.GEMINI_ACCESSIBILITY_PACKAGES) },
                    allRootsProvider = {
                        val combined = freshAllRoots()
                        val geminiRoots = combined.filter {
                            it.packageName?.toString() in GeminiAccessibilityNodeFinder.GEMINI_ACCESSIBILITY_PACKAGES
                        }
                        geminiRoots.ifEmpty { combined }
                    },
                    currentPackageProvider = {
                        runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
                    }
                )
                GeminiAccountSwitchAutomation(
                    targetEmail = targetEmail,
                    targetAlias = targetAlias,
                    returnToHostApp = returnToHostApp,
                    nodeFinder = nodeFinder,
                    performBack = { performGlobalAction(GLOBAL_ACTION_BACK) },
                    tapCoordinates = { x, y, onCompleted -> tapCoordinates(x, y, onCompleted) },
                    launchGemini = launchGemini,
                    launchHostApp = launchHostApp,
                    waitForNextCheck = ::awaitWindowChangeOrTimeout
                ).execute()
            }
            accountSwitchJob = deferred

            try {
                deferred.await()
            } catch (e: CancellationException) {
                val tearDownReason = accountSwitchTearDownReason
                if (tearDownReason != null) {
                    SwitchGeminiAccountResult.Failure(tearDownReason)
                } else {
                    deferred.cancel()
                    throw e
                }
            } finally {
                if (accountSwitchJob === deferred) {
                    accountSwitchJob = null
                    accountSwitchTearDownReason = null
                }
                syncWindowEventTracking()
            }
        }
    }

    /**
     * 최근 앱에서 [taskTitle] 카드의 닫기 버튼을 눌러 앱을 종료한다.
     * Gemini 종료와 같은 제스처/탐색 경로를 재사용한다.
     */
    internal suspend fun closeAppFromRecents(
        taskTitle: String,
        closeDescription: String
    ): CloseGeminiAppResult {
        return withContext(Dispatchers.Main.immediate) {
            if (closeAppJob?.isActive == true) {
                return@withContext CloseGeminiAppResult.Failure("앱 종료가 이미 진행 중입니다.")
            }

            closeTaskTitle = taskTitle
            closeTaskDescription = closeDescription
            closeAppTearDownReason = null

            val deferred = serviceScope.async(Dispatchers.Default) {
                val opened = withContext(Dispatchers.Main.immediate) {
                    tapDexRecentsButtonAndAwait()
                }
                if (!opened) {
                    return@async CloseGeminiAppResult.RecentsUnavailable
                }

                delay(RECENTS_OPEN_WAIT_MS)

                var closedCount = 0
                var clickCount = 0
                var result: CloseGeminiAppResult? = null
                while (result == null) {
                    if (clickCount >= MAX_TASK_CLOSE_CLICKS) {
                        result = if (closedCount > 0) {
                            CloseGeminiAppResult.Success(closedCount)
                        } else {
                            CloseGeminiAppResult.Failure("${closeTaskTitle} 닫기 버튼을 누르지 못했습니다.")
                        }
                        break
                    }

                    val closeNode = findTaskCloseNode()
                    if (closeNode == null) {
                        result = if (closedCount > 0) {
                            CloseGeminiAppResult.Success(closedCount)
                        } else {
                            CloseGeminiAppResult.NotFound
                        }
                        break
                    }

                    val clicked = withContext(Dispatchers.Main.immediate) {
                        AccessibilityNodeTraversal.clickNodeOrParent(closeNode, MAX_CLICKABLE_PARENT_DEPTH)
                    }
                    if (!clicked) {
                        result = CloseGeminiAppResult.Failure("${closeTaskTitle} 닫기 버튼을 누르지 못했습니다.")
                        break
                    }

                    closedCount += 1
                    clickCount += 1
                    delay(CARD_CLOSE_WAIT_MS)
                }

                withContext(Dispatchers.Main.immediate) {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
                delay(RECENTS_DISMISS_WAIT_MS)
                result ?: CloseGeminiAppResult.NotFound
            }
            closeAppJob = deferred

            try {
                deferred.await()
            } catch (e: CancellationException) {
                val tearDownReason = closeAppTearDownReason
                if (tearDownReason != null) {
                    CloseGeminiAppResult.Failure(tearDownReason)
                } else {
                    deferred.cancel()
                    throw e
                }
            } finally {
                if (closeAppJob === deferred) {
                    closeAppJob = null
                    closeAppTearDownReason = null
                }
            }
        }
    }

    private fun tapCoordinates(x: Float, y: Float, onCompleted: (() -> Unit)? = null): Boolean {
        // 화면 밖(음수/비정상) 좌표는 시스템이 예외로 앱을 죽이므로 탭 자체를 막는다
        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) {
            onCompleted?.invoke()
            return false
        }
        val tapPath = Path().apply {
            moveTo(x, y)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(tapPath, 0L, TAP_GESTURE_DURATION_MS))
            .build()

        return dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onCompleted?.invoke()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onCompleted?.invoke()
                }
            },
            handler
        )
    }

    private suspend fun tapDexRecentsButtonAndAwait(): Boolean = suspendCancellableCoroutine { continuation ->
        val windowMetrics = getSystemService(WindowManager::class.java).currentWindowMetrics
        val displayBounds = windowMetrics.bounds
        val navigationInsets = windowMetrics.windowInsets.getInsets(WindowInsets.Type.navigationBars())
        val navigationBarHeight = navigationInsets.bottom.takeIf { it > 0 }
            ?: (displayBounds.height() * NAVIGATION_BAR_HEIGHT_RATIO).toInt()
        val density = resources.displayMetrics.density
        val tapX = RECENTS_BUTTON_X_DP * density
        val tapY = displayBounds.bottom - (navigationBarHeight / 2f)
        val tapPath = Path().apply {
            moveTo(tapX, tapY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(tapPath, 0L, RECENTS_BUTTON_TAP_MS))
            .build()

        val dispatched = dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) continuation.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) continuation.resume(false)
                }
            },
            handler
        )
        if (!dispatched && continuation.isActive) {
            continuation.resume(false)
        }
    }

    private fun findTaskCloseNode(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null

        // 1) 네이티브 텍스트 인덱스로 닫기 버튼 1순위 탐색 (IPC 극소화)
        val nativeClose = runCatching {
            root.findAccessibilityNodeInfosByText(closeTaskDescription)
        }.getOrNull().orEmpty()
        nativeClose.firstOrNull { it.isClickable }?.let { return it }

        // 2) 지연 평가 조기 종료로 닫기 설명 노드 탐색
        AccessibilityNodeTraversal.lazyTraverse(root).firstOrNull { node ->
            node.contentDescription?.toString() == closeTaskDescription && node.isClickable
        }?.let { return it }

        // 3) 태스크 타이틀 기반 상위 탐색
        val titleNodes = runCatching {
            root.findAccessibilityNodeInfosByText(closeTaskTitle)
        }.getOrNull()?.filter { it.text?.toString() == closeTaskTitle }
            ?: AccessibilityNodeTraversal.lazyTraverse(root).filter { it.text?.toString() == closeTaskTitle }.toList()

        for (titleNode in titleNodes) {
            var current = titleNode.parent
            repeat(TITLE_ANCESTOR_SEARCH_DEPTH) {
                val closeNode = current?.let(::findCloseNodeInSubtree)
                if (closeNode != null) return closeNode
                current = current?.parent
            }
        }

        return null
    }

    private fun findCloseNodeInSubtree(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isClickable && (
                node.viewIdResourceName?.endsWith(GeminiNodeDescriptors.SystemUi.TASK_CLOSE_SUFFIX) == true ||
                    node.contentDescription?.toString() == closeTaskDescription
            )
        ) {
            return node
        }

        for (index in 0 until node.childCount) {
            val closeNode = node.getChild(index)?.let(::findCloseNodeInSubtree)
            if (closeNode != null) {
                return closeNode
            }
        }

        return null
    }

    private fun copyTextToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = ClipData.newPlainText("prompt", text).apply {
            description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard?.setPrimaryClip(clip)
    }

    companion object {
        @Volatile
        var activeService: GeminiAccessibilityService? = null
            private set

        internal fun setInstance(service: GeminiAccessibilityService) {
            activeService = service
        }

        internal fun clearInstance(service: GeminiAccessibilityService) {
            if (activeService === service) {
                activeService = null
            }
        }

        internal fun clearForTesting() {
            activeService = null
        }

        private const val GEMINI_TASK_TITLE = "Gemini"
        private const val GEMINI_CLOSE_DESCRIPTION = "Gemini 앱 종료"
        private const val RECENTS_OPEN_WAIT_MS = 700L
        private const val RECENTS_DISMISS_WAIT_MS = 250L
        private const val RECENTS_BUTTON_X_DP = 132f
        private const val RECENTS_BUTTON_TAP_MS = 80L
        private const val NAVIGATION_BAR_HEIGHT_RATIO = 0.06125f
        private const val CARD_CLOSE_WAIT_MS = 450L
        private const val MAX_TASK_CLOSE_CLICKS = 10
        private const val MAX_CLICKABLE_PARENT_DEPTH = 8
        private const val TITLE_ANCESTOR_SEARCH_DEPTH = 4
        private const val TAP_GESTURE_DURATION_MS = 60L
    }
}


