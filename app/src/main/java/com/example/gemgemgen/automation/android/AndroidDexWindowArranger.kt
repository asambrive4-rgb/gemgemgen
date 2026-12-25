// 역할: 활성 접근성 서비스로 현재 GemGemGen 자유형 창과 캡션 바 영역을 조회해 기억된 DeX 목표 위치·크기로 드래그 정렬합니다.
package com.example.gemgemgen.automation.android

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import com.example.gemgemgen.automation.domain.DexWindowBounds
import com.example.gemgemgen.automation.domain.DexWindowMoveStep
import com.example.gemgemgen.automation.domain.DexWindowPlacementPolicy
import com.example.gemgemgen.automation.usecase.DexWindowArrangeResult
import com.example.gemgemgen.automation.usecase.DexWindowArranger
import kotlinx.coroutines.delay

class AndroidDexWindowArranger(
    private val context: Context,
    private val activeActivityProvider: () -> Activity? = { null },
    private val targetBounds: DexWindowBounds = DexWindowPlacementPolicy.DEFAULT_TARGET_BOUNDS,
    private val serviceProvider: () -> GeminiAccessibilityService? = { GeminiAccessibilityService.activeService }
) : DexWindowArranger {

    override suspend fun arrangeWindow(): DexWindowArrangeResult {
        val service = serviceProvider() ?: return DexWindowArrangeResult.AccessibilityUnavailable
        val (displayWidth, displayHeight) = readDisplaySize(service)
        if (displayWidth <= 0 || displayHeight <= 0) {
            return DexWindowArrangeResult.Failure("화면 해상도를 읽지 못했습니다.")
        }

        val initialSnapshot = readWindowSnapshot(service)
            ?: return DexWindowArrangeResult.WindowNotFound

        if (DexWindowPlacementPolicy.isLikelyFullscreenOrMaximized(
                current = initialSnapshot.appBounds,
                displayWidth = displayWidth,
                displayHeight = displayHeight
            )
        ) {
            return DexWindowArrangeResult.NotFreeform
        }

        if (DexWindowPlacementPolicy.isAtTarget(initialSnapshot.appBounds, targetBounds)) {
            return DexWindowArrangeResult.Success(alreadyAligned = true)
        }

        var snapshot = initialSnapshot
        repeat(DexWindowPlacementPolicy.MAX_STEPS) {
            val nextStep = DexWindowPlacementPolicy.planNextStep(
                current = snapshot.appBounds,
                target = targetBounds,
                captionBounds = snapshot.captionBounds,
                displayWidth = displayWidth,
                displayHeight = displayHeight
            )
            val gesture = when (nextStep) {
                DexWindowMoveStep.Done -> return DexWindowArrangeResult.Success(alreadyAligned = false)
                is DexWindowMoveStep.Move -> nextStep.gesture
                is DexWindowMoveStep.Resize -> nextStep.gesture
            }

            val dispatched = service.performWindowDrag(
                startX = gesture.startX,
                startY = gesture.startY,
                endX = gesture.endX,
                endY = gesture.endY,
                durationMs = gesture.durationMs
            )
            if (!dispatched) {
                return DexWindowArrangeResult.Failure("창 드래그 제스처가 취소되었습니다.")
            }

            delay(POST_DRAG_SETTLE_DELAY_MS)
            val updated = readWindowSnapshot(service)
                ?: return DexWindowArrangeResult.WindowNotFound
            if (DexWindowPlacementPolicy.isAtTarget(updated.appBounds, targetBounds)) {
                return DexWindowArrangeResult.Success(alreadyAligned = false)
            }
            if (updated.appBounds == snapshot.appBounds) {
                return DexWindowArrangeResult.Failure("창 위치/크기가 변하지 않았습니다. DeX 자유형 창 상태인지 확인해주세요.")
            }
            snapshot = updated
        }

        val finalBounds = readWindowSnapshot(service)?.appBounds
        return if (finalBounds != null && DexWindowPlacementPolicy.isAtTarget(finalBounds, targetBounds)) {
            DexWindowArrangeResult.Success(alreadyAligned = false)
        } else {
            DexWindowArrangeResult.Failure("목표 위치까지 정렬을 마치지 못했습니다.")
        }
    }

    private fun readDisplaySize(service: GeminiAccessibilityService): Pair<Int, Int> {
        val windowManager = (activeActivityProvider()?.getSystemService(Context.WINDOW_SERVICE)
            ?: service.getSystemService(Context.WINDOW_SERVICE)
            ?: context.getSystemService(Context.WINDOW_SERVICE)) as? WindowManager
        val bounds = windowManager?.maximumWindowMetrics?.bounds
        return if (bounds != null) {
            bounds.width() to bounds.height()
        } else {
            val metrics = context.resources.displayMetrics
            metrics.widthPixels to metrics.heightPixels
        }
    }

    private fun readWindowSnapshot(service: GeminiAccessibilityService): WindowSnapshot? {
        val windows = service.readInteractiveWindows()
        val targetPackage = context.packageName
        val appWindows = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }

        val appWindow = appWindows.firstOrNull { window ->
            runCatching { window.root?.packageName?.toString() }.getOrNull() == targetPackage &&
                (window.isFocused || window.isActive)
        } ?: appWindows.firstOrNull { window ->
            runCatching { window.root?.packageName?.toString() }.getOrNull() == targetPackage
        } ?: appWindows.firstOrNull { window ->
            window.title?.toString()?.equals(APP_TITLE, ignoreCase = true) == true
        } ?: return null

        val appBounds = appWindow.toDexBounds()
        val captionCandidates = windows
            .filter { it.displayId == appWindow.displayId && it.id != appWindow.id }
            .map { it.toDexBounds() }
        val captionBounds = DexWindowPlacementPolicy.findCaptionBounds(appBounds, captionCandidates)
        return WindowSnapshot(appBounds = appBounds, captionBounds = captionBounds)
    }

    private fun AccessibilityWindowInfo.toDexBounds(): DexWindowBounds {
        val rect = Rect()
        getBoundsInScreen(rect)
        return DexWindowBounds(
            left = rect.left,
            top = rect.top,
            right = rect.right,
            bottom = rect.bottom
        )
    }

    private data class WindowSnapshot(
        val appBounds: DexWindowBounds,
        val captionBounds: DexWindowBounds?
    )

    companion object {
        private const val APP_TITLE = "GemGemGen"
        private const val POST_DRAG_SETTLE_DELAY_MS = 220L
    }
}
