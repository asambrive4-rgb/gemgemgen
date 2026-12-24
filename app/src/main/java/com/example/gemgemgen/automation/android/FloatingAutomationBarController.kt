// 역할: 비동기로 위치를 복원·저장하고 화면 위 플로팅 제어 바의 표시·부착 실패 예외 감지·안전한 동기 윈도우 분리 및 뷰 트리 정리를 제어합니다.
package com.example.gemgemgen.automation.android

import android.graphics.PixelFormat
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.gemgemgen.automation.ui.AutomationBarUiState
import com.example.gemgemgen.automation.ui.FloatingOverlayBar
import com.example.gemgemgen.ui.theme.AppThemeMode
import com.example.gemgemgen.ui.theme.AppThemePalette
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class FloatingAutomationBarController(
    private val activity: ComponentActivity
) {
    private val appContext = activity.applicationContext
    private val windowManager = appContext.getSystemService(WindowManager::class.java)
    private val positionStore = FloatingBarPositionStore(appContext)
    private val choreographer = Choreographer.getInstance()
    private var overlayView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var overlayLifecycleOwner: FloatingBarLifecycleOwner? = null
    private var isAttached = false
    private var isAttachScheduled = false
    private var attachJob: Job? = null
    private var pendingAttachFrameCallback: Choreographer.FrameCallback? = null
    private var currentPosition: FloatingBarPosition? = null
    private var pendingDragX = 0f
    private var pendingDragY = 0f
    private var isDragFrameScheduled = false
    private val dragFrameCallback = Choreographer.FrameCallback {
        isDragFrameScheduled = false
        applyPendingDrag()
    }

    /**
     * 오버레이용 ComposeView를 미리 생성하고 뷰 트리를 바인딩하여 시작 시 인플레이션 지연을 방지합니다.
     */
    fun warmUp() {
        if (overlayView != null) return
        ensureOverlayViewCreated()
    }

    private fun ensureOverlayViewCreated(): ComposeView {
        val existing = overlayView
        if (existing != null) return existing

        val lifecycleOwner = FloatingBarLifecycleOwner()
        val view = ComposeView(activity).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeViewModelStoreOwner(activity)
            setViewTreeSavedStateRegistryOwner(activity)
        }
        overlayView = view
        overlayLifecycleOwner = lifecycleOwner
        return view
    }

    fun showOrUpdate(
        uiStateFlow: StateFlow<AutomationBarUiState>,
        palette: AppThemePalette = AppThemePalette.DEFAULT,
        themeMode: AppThemeMode = AppThemeMode.DEFAULT,
        onCancelAutomation: () -> Unit,
        onRepeatCountChange: (String) -> Unit,
        onAutomationFinished: () -> Unit,
        onAttachFailed: ((Throwable) -> Unit)? = null
    ) {
        if (isAttached || isAttachScheduled) return

        val view = ensureOverlayViewCreated()
        val lifecycleOwner = overlayLifecycleOwner ?: FloatingBarLifecycleOwner().also {
            overlayLifecycleOwner = it
            view.setViewTreeLifecycleOwner(it)
        }

        view.setContent {
            FloatingOverlayBar(
                uiStateFlow = uiStateFlow,
                palette = palette,
                themeMode = themeMode,
                onCancelAutomation = onCancelAutomation,
                onRepeatCountChange = onRepeatCountChange,
                onAutomationFinished = onAutomationFinished,
                onDrag = ::moveBy,
                onDragEnd = ::savePosition
            )
        }

        isAttachScheduled = true

        attachJob?.cancel()
        attachJob = activity.lifecycleScope.launch {
            currentPosition = currentPosition
                ?: positionStore.load()
                ?: positionStore.defaultPosition()
            if (!isAttachScheduled || overlayView !== view) return@launch

            val params = createLayoutParams()
            layoutParams = params

            // 시작 버튼 클릭 렌더 프레임과 충돌하지 않도록 다음 Vsync 프레임으로 분산
            val frameCallback = Choreographer.FrameCallback {
                pendingAttachFrameCallback = null
                if (!isAttachScheduled) return@FrameCallback
                isAttachScheduled = false
                if (!isAttached && overlayView === view) {
                    try {
                        lifecycleOwner.start()
                        val wm = windowManager ?: throw IllegalStateException("WindowManager service is not available")
                        wm.addView(view, params)
                        isAttached = true
                    } catch (e: Exception) {
                        Log.e("FloatingBarController", "오버레이 윈도우 추가 실패", e)
                        hide()
                        if (onAttachFailed != null) {
                            onAttachFailed(e)
                        } else {
                            onCancelAutomation()
                        }
                    }
                }
            }
            pendingAttachFrameCallback?.let(choreographer::removeFrameCallback)
            pendingAttachFrameCallback = frameCallback
            choreographer.postFrameCallback(frameCallback)
        }
    }

    fun hide() {
        isAttachScheduled = false
        attachJob?.cancel()
        attachJob = null
        pendingAttachFrameCallback?.let(choreographer::removeFrameCallback)
        pendingAttachFrameCallback = null
        choreographer.removeFrameCallback(dragFrameCallback)
        isDragFrameScheduled = false
        pendingDragX = 0f
        pendingDragY = 0f

        val view = overlayView
        val lifecycleOwner = overlayLifecycleOwner
        val wasAttached = isAttached
        overlayView = null
        overlayLifecycleOwner = null
        layoutParams = null
        isAttached = false

        if (view == null) {
            lifecycleOwner?.destroy()
            return
        }

        FloatingOverlayTeardownCoordinator.teardown(
            wasAttached = wasAttached,
            isAttachedToWindow = { view.isAttachedToWindow },
            removeViewImmediate = { windowManager?.removeViewImmediate(view) },
            removeViewAsync = { windowManager?.removeView(view) },
            deferUntilDetached = { onDetached ->
                view.addOnAttachStateChangeListener(
                    object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) = Unit

                        override fun onViewDetachedFromWindow(v: View) {
                            v.removeOnAttachStateChangeListener(this)
                            onDetached()
                        }
                    }
                )
            },
            disposeViewTree = {
                disposeOverlayViewTree(view, lifecycleOwner)
            }
        )
    }

    private fun disposeOverlayViewTree(
        view: ComposeView,
        lifecycleOwner: FloatingBarLifecycleOwner?
    ) {
        runCatching { view.disposeComposition() }
        view.setViewTreeLifecycleOwner(null)
        view.setViewTreeViewModelStoreOwner(null)
        view.setViewTreeSavedStateRegistryOwner(null)
        lifecycleOwner?.destroy()
    }

    private fun createLayoutParams(): WindowManager.LayoutParams {
        val defaultPosition = positionStore.defaultPosition()
        val rawPosition = currentPosition ?: defaultPosition
        val position = FloatingBarPosition(clampX(rawPosition.x), clampY(rawPosition.y))
        currentPosition = position

        return WindowManager.LayoutParams(
            positionStore.barWidthPx(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = position.x
            y = position.y
        }
    }

    private fun moveBy(deltaX: Float, deltaY: Float) {
        pendingDragX += deltaX
        pendingDragY += deltaY
        if (!isDragFrameScheduled) {
            isDragFrameScheduled = true
            choreographer.postFrameCallback(dragFrameCallback)
        }
    }

    private fun applyPendingDrag() {
        val params = layoutParams ?: return
        val view = overlayView ?: return
        val deltaX = pendingDragX
        val deltaY = pendingDragY
        pendingDragX = 0f
        pendingDragY = 0f
        if (deltaX == 0f && deltaY == 0f) return

        params.x = clampX(params.x + deltaX.roundToInt())
        params.y = clampY(params.y + deltaY.roundToInt())
        currentPosition = FloatingBarPosition(params.x, params.y)
        windowManager.updateViewLayout(view, params)
    }

    private fun savePosition() {
        if (isDragFrameScheduled) {
            choreographer.removeFrameCallback(dragFrameCallback)
            isDragFrameScheduled = false
            applyPendingDrag()
        }
        val position = currentPosition ?: return
        activity.lifecycleScope.launch {
            positionStore.save(position)
        }
    }

    private fun clampX(value: Int): Int {
        val screenWidth = positionStore.screenWidthPx()
        val barWidth = positionStore.barWidthPx()
        val minX = min(0, screenWidth - barWidth)
        val maxX = max(0, screenWidth - barWidth)
        return min(max(value, minX), maxX)
    }

    private fun clampY(value: Int): Int {
        val screenHeight = positionStore.screenHeightPx()
        val minVisibleHeight = positionStore.minVisibleHeightPx()
        return min(max(value, 0), max(screenHeight - minVisibleHeight, 0))
    }
}

internal object FloatingOverlayTeardownCoordinator {
    fun teardown(
        wasAttached: Boolean,
        isAttachedToWindow: () -> Boolean,
        removeViewImmediate: () -> Unit,
        removeViewAsync: () -> Unit,
        deferUntilDetached: (onDetached: () -> Unit) -> Unit,
        disposeViewTree: () -> Unit
    ) {
        if (wasAttached || isAttachedToWindow()) {
            try {
                removeViewImmediate()
            } catch (_: Exception) {
                runCatching { removeViewAsync() }
            }
        }
        if (isAttachedToWindow()) {
            deferUntilDetached(disposeViewTree)
        } else {
            disposeViewTree()
        }
    }
}

private class FloatingBarLifecycleOwner : LifecycleOwner {
    private val registry = LifecycleRegistry(this)

    override val lifecycle: Lifecycle
        get() = registry

    fun start() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun destroy() {
        val state = registry.currentState
        if (state == Lifecycle.State.DESTROYED || state == Lifecycle.State.INITIALIZED) return

        if (state.isAtLeast(Lifecycle.State.RESUMED)) {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        if (state.isAtLeast(Lifecycle.State.STARTED)) {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        if (state.isAtLeast(Lifecycle.State.CREATED)) {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
    }
}
