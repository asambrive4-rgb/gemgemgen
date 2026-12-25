// 역할: 이벤트 반응형 접근성 신호, windowEventSeq 기반 루트 캐시, 제스처 주입, 자동화 실패 진단 로그 기록 및 코루틴 기반 메모리 정리·계정 자동 전환 인프라 게이트웨이를 제공하는 접근성 서비스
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
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.usecase.GeminiCotCopyResult
import com.example.gemgemgen.automation.usecase.GeminiCotDebugPasteResult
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
    private var windowEventSeq: Long = 0L
    @Volatile
    private var isWindowEventTrackingEnabled: Boolean = false
    private val rootCacheLock = Any()
    private var cachedRoots: List<AccessibilityNodeInfo>? = null
    private var cachedRootsEventSeq: Long = -1L
    private var cachedRootsFetchedAtMillis: Long = 0L
    @Volatile
    private var isPromptAutomationActive: Boolean = false
    private var memoryCleanupJob: Job? = null
    private var memoryCleanupTearDownReason: String? = null
    private var accountSwitchJob: Job? = null
    private var accountSwitchTearDownReason: String? = null
    private var cotExtractJob: Job? = null
    private var cotExtractTearDownReason: String? = null
    private val settingsStore by lazy { AutomationSettingsStore.getInstance(applicationContext) }
    private val failureLogger by lazy {
        AndroidAutomationFailureLogger(
            context = applicationContext,
            scope = serviceScope
        )
    }

    private fun recordAutomationFailure(category: String, step: String?, message: String) {
        val roots = runCatching { freshAllRoots(forceRefresh = true) }.getOrDefault(emptyList())
        val activePackage = roots.firstOrNull()?.packageName?.toString()
        failureLogger.recordFailure(
            category = category,
            step = step,
            message = message,
            activePackage = activePackage,
            roots = roots
        )
    }

    private fun invalidateRootCache() {
        synchronized(rootCacheLock) {
            cachedRoots = null
            cachedRootsEventSeq = -1L
            cachedRootsFetchedAtMillis = 0L
        }
    }

    private fun freshActiveRoot(): AccessibilityNodeInfo? {
        invalidateRootCache()
        runCatching { clearCache() }
        return runCatching { rootInActiveWindow }.getOrNull()
    }

    private fun freshAllRoots(forceRefresh: Boolean = false): List<AccessibilityNodeInfo> {
        val now = SystemClock.uptimeMillis()
        val currentSeq = windowEventSeq
        if (!forceRefresh) {
            synchronized(rootCacheLock) {
                val snapshot = cachedRoots
                if (AccessibilityRootCachePolicy.canReuseCachedRoots(
                        isWindowEventTrackingEnabled = isWindowEventTrackingEnabled,
                        hasCachedRoots = snapshot != null,
                        cachedEventSeq = cachedRootsEventSeq,
                        currentEventSeq = currentSeq,
                        elapsedSinceFetchMs = now - cachedRootsFetchedAtMillis
                    )
                ) {
                    return snapshot!!
                }
            }
        }
        runCatching { clearCache() }
        val activeRoot = runCatching { rootInActiveWindow }.getOrNull()
        val winRoots = runCatching { windows.mapNotNull { it.root } }.getOrNull().orEmpty()
        val result = (listOfNotNull(activeRoot) + winRoots).distinct()
        if (isWindowEventTrackingEnabled) {
            synchronized(rootCacheLock) {
                cachedRoots = result
                cachedRootsEventSeq = windowEventSeq
                cachedRootsFetchedAtMillis = SystemClock.uptimeMillis()
            }
        }
        return result
    }

    private fun isAnyAutomationJobActive(): Boolean {
        return isPromptAutomationActive ||
            memoryCleanupJob?.isActive == true ||
            accountSwitchJob?.isActive == true ||
            cotExtractJob?.isActive == true ||
            ProcessAutomationHolder.current()?.runState?.value is AutomationRunState.Running
    }

    internal fun isBusyForPeerAccountSwitch(): Boolean = isAnyAutomationJobActive()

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
                invalidateRootCache()
                launchTargetAppPackage(
                    context = applicationContext,
                    packageName = AppDefaults.GEMINI_PACKAGE_NAME,
                    fallbackPackageName = AppDefaults.GOOGLE_QUICK_SEARCH_BOX_PACKAGE_NAME,
                    activityStarterContext = this
                )
            },
            onFailureRecorded = { step, message ->
                recordAutomationFailure("PROMPT_GEMINI", step, message)
            },
            onCacheInvalidated = ::invalidateRootCache
        )
    }
    private val chatGptAutomation by lazy {
        ChatGptPromptAutomation(
            coroutineScope = serviceScope,
            rootProvider = { findTargetAppRoot(setOf(AppDefaults.CHATGPT_PACKAGE_NAME)) },
            copyToClipboard = ::copyTextToClipboard,
            onFailureRecorded = { step, message ->
                recordAutomationFailure("PROMPT_CHATGPT", step, message)
            }
        )
    }
    private val flowAutomation by lazy {
        FlowPromptAutomation(
            coroutineScope = serviceScope,
            rootProvider = { findTargetAppRoot(setOf(AppDefaults.FLOW_PACKAGE_NAME)) },
            tapAtCoordinates = { x, y, onCompleted ->
                tapCoordinates(x, y, onCompleted)
            },
            onFailureRecorded = { step, message ->
                recordAutomationFailure("PROMPT_FLOW", step, message)
            }
        )
    }

    override fun onServiceConnected() {
        setInstance(this)
        setWindowEventTracking(enabled = false)
    }

    private fun setWindowEventTracking(enabled: Boolean) {
        isWindowEventTrackingEnabled = enabled
        if (!enabled) {
            invalidateRootCache()
        }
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
            windowEventSeq += 1L
            invalidateRootCache()
            windowChangeEvents.tryEmit(Unit)
        }
    }

    private suspend fun awaitWindowChangeOrTimeout(maxWaitMillis: Long) {
        if (maxWaitMillis <= 0L) return
        withTimeoutOrNull(maxWaitMillis) {
            windowChangeEvents.first()
        }
    }

    private suspend fun awaitWindowChangeSince(sinceSeq: Long, maxWaitMillis: Long) {
        if (maxWaitMillis <= 0L || windowEventSeq > sinceSeq) return
        withTimeoutOrNull(maxWaitMillis) {
            windowChangeEvents.first()
        }
    }

    private fun syncWindowEventTracking() {
        val shouldTrack = isPromptAutomationActive ||
            memoryCleanupJob?.isActive == true ||
            accountSwitchJob?.isActive == true ||
            cotExtractJob?.isActive == true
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
        invalidateRootCache()
        memoryCleanupTearDownReason = reason
        memoryCleanupJob?.cancel()
        memoryCleanupJob = null
        accountSwitchTearDownReason = reason
        accountSwitchJob?.cancel()
        accountSwitchJob = null
        cotExtractTearDownReason = reason
        cotExtractJob?.cancel()
        cotExtractJob = null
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
                    allRootsProvider = { freshAllRoots(forceRefresh = true) },
                    currentPackageProvider = { freshActiveRoot()?.packageName?.toString() },
                    performBack = { performGlobalAction(GLOBAL_ACTION_BACK) },
                    launchDetails = launchDashboard,
                    waitForNextCheck = ::awaitWindowChangeOrTimeout
                ).execute()
            }
            memoryCleanupJob = deferred

            try {
                deferred.await().also { result ->
                    if (result is MemoryCleanupResult.Failure) {
                        recordAutomationFailure("MEMORY_CLEANUP", "GoogleAppForceStop", result.message)
                    }
                }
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
                    performBack = {
                        invalidateRootCache()
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    },
                    tapCoordinates = { x, y, onCompleted -> tapCoordinates(x, y, onCompleted) },
                    launchGemini = {
                        invalidateRootCache()
                        launchGemini()
                    },
                    launchHostApp = {
                        invalidateRootCache()
                        launchHostApp()
                    },
                    waitForNextCheck = ::awaitWindowChangeOrTimeout,
                    onInvalidateRootCache = ::invalidateRootCache
                ).execute()
            }
            accountSwitchJob = deferred

            try {
                deferred.await().also { result ->
                    if (result is SwitchGeminiAccountResult.Failure) {
                        recordAutomationFailure("ACCOUNT_SWITCH", "GeminiAccountSwitch", result.message)
                    }
                }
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

    internal suspend fun extractGeminiCot(): GeminiCotCopyResult = runCotJob(
        busyResult = GeminiCotCopyResult.InProgress,
        tearDownResult = { GeminiCotCopyResult.Failure(it) }
    ) { automation ->
        automation.execute().also { result ->
            when (result) {
                GeminiCotCopyResult.GeminiWindowNotFound ->
                    recordAutomationFailure("COT_EXTRACT", "GeminiCotExtract", "Gemini 창을 찾지 못함")
                GeminiCotCopyResult.CotNotFound ->
                    recordAutomationFailure("COT_EXTRACT", "GeminiCotExtract", "사고 단계 시트를 찾지 못함")
                is GeminiCotCopyResult.Failure ->
                    recordAutomationFailure("COT_EXTRACT", "GeminiCotExtract", result.message)
                else -> Unit
            }
        }
    }

    internal suspend fun extractAndPasteGeminiCotDebugPrompt(
        promptBuilder: (String) -> String
    ): GeminiCotDebugPasteResult = runCotJob(
        busyResult = GeminiCotDebugPasteResult.InProgress,
        tearDownResult = { GeminiCotDebugPasteResult.Failure(it) }
    ) { automation ->
        automation.executeAndPasteDebugPrompt(promptBuilder).also { result ->
            when (result) {
                GeminiCotDebugPasteResult.GeminiWindowNotFound ->
                    recordAutomationFailure("COT_DEBUG_PASTE", "GeminiCotDebugPaste", "Gemini 창을 찾지 못함")
                GeminiCotDebugPasteResult.CotNotFound ->
                    recordAutomationFailure("COT_DEBUG_PASTE", "GeminiCotDebugPaste", "사고 단계 시트를 찾지 못함")
                is GeminiCotDebugPasteResult.PasteFailed ->
                    recordAutomationFailure("COT_DEBUG_PASTE", "GeminiCotDebugPaste", result.message)
                is GeminiCotDebugPasteResult.Failure ->
                    recordAutomationFailure("COT_DEBUG_PASTE", "GeminiCotDebugPaste", result.message)
                else -> Unit
            }
        }
    }

    private suspend fun <T> runCotJob(
        busyResult: T,
        tearDownResult: (String) -> T,
        block: suspend (GeminiCotExtractorAutomation) -> T
    ): T {
        return withContext(Dispatchers.Main.immediate) {
            if (isAnyAutomationJobActive()) {
                return@withContext busyResult
            }

            cotExtractTearDownReason = null
            setWindowEventTracking(enabled = true)
            val deferred = serviceScope.async(Dispatchers.Main.immediate) {
                val screenAdapter = AndroidGeminiCotScreenAdapter(
                    allGeminiRootsProvider = {
                        freshAllRoots().filter {
                            it.packageName?.toString() in GeminiAccessibilityNodeFinder.GEMINI_ACCESSIBILITY_PACKAGES
                        }
                    },
                    tapCoordinates = ::tapCoordinatesSuspend,
                    swipeCoordinates = ::swipeCoordinates,
                    copyToClipboard = ::copyTextToClipboard
                )
                val automation = GeminiCotExtractorAutomation(
                    screen = screenAdapter,
                    currentEventSeq = { windowEventSeq },
                    waitForWindowChangeSince = ::awaitWindowChangeSince
                )
                block(automation)
            }
            cotExtractJob = deferred

            try {
                deferred.await()
            } catch (e: CancellationException) {
                val tearDownReason = cotExtractTearDownReason
                if (tearDownReason != null) {
                    tearDownResult(tearDownReason)
                } else {
                    deferred.cancel()
                    throw e
                }
            } finally {
                if (cotExtractJob === deferred) {
                    cotExtractJob = null
                    cotExtractTearDownReason = null
                }
                syncWindowEventTracking()
            }
        }
    }

    private fun tapCoordinates(x: Float, y: Float, onCompleted: (() -> Unit)? = null): Boolean {
        // 화면 밖(음수/비정상) 좌표는 시스템이 예외로 앱을 죽이므로 탭 자체를 막는다
        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) {
            onCompleted?.invoke()
            return false
        }
        invalidateRootCache()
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

    private suspend fun tapCoordinatesSuspend(x: Float, y: Float): Boolean =
        swipeCoordinates(x, y, x, y, TAP_GESTURE_DURATION_MS)

    private suspend fun swipeCoordinates(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long
    ): Boolean {
        if (!startX.isFinite() || !startY.isFinite() || !endX.isFinite() || !endY.isFinite() ||
            startX < 0f || startY < 0f || endX < 0f || endY < 0f
        ) {
            return false
        }
        invalidateRootCache()
        val path = Path().apply {
            moveTo(startX, startY)
            if (startX != endX || startY != endY) {
                lineTo(endX, endY)
            }
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(1L)))
            .build()

        return suspendCancellableCoroutine { continuation ->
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
    }

    internal fun readInteractiveWindows(): List<AccessibilityWindowInfo> {
        invalidateRootCache()
        runCatching { clearCache() }
        return runCatching { windows }.getOrDefault(emptyList())
    }

    internal suspend fun performWindowDrag(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long
    ): Boolean = swipeCoordinates(startX, startY, endX, endY, durationMs)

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

        private const val TAP_GESTURE_DURATION_MS = 60L
    }
}


