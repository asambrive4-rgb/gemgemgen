// 역할: 삼성 DeX 자유형 창을 기억된 목표 위치·크기로 이동·리사이즈하기 위한 순수 Kotlin 기하 계산 및 드래그 계획 정책입니다.
package com.example.gemgemgen.automation.domain

import kotlin.math.abs
import kotlin.math.roundToInt

data class DexWindowBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

data class DexDragGesture(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val durationMs: Long
)

sealed interface DexWindowMoveStep {
    data object Done : DexWindowMoveStep
    data class Move(val gesture: DexDragGesture) : DexWindowMoveStep
    data class Resize(val gesture: DexDragGesture) : DexWindowMoveStep
}

object DexWindowPlacementPolicy {
    // 갤럭시 탭 S7 FE (SM-T733, 2560x1600, 280dpi, 클래식 DeX) 실측 목표 좌표 (앱 콘텐츠 영역)
    val DEFAULT_TARGET_BOUNDS = DexWindowBounds(
        left = 5,
        top = 235,
        right = 863,
        bottom = 1497
    )

    // DeX 외곽 테두리(5px)의 정중앙을 잡아 리사이즈하기 위한 오프셋 (실측: +2px 성공, 0px/-2px 미반응)
    const val DEFAULT_BORDER_OFFSET_PX = 2
    const val DEFAULT_CAPTION_HEIGHT_PX = 54
    const val DEFAULT_TASKBAR_HEIGHT_PX = 98
    const val TOLERANCE_PX = 3
    const val MOVE_DURATION_MS = 380L
    const val RESIZE_DURATION_MS = 380L
    const val MAX_STEPS = 5

    // One Hand Operation+ 등 좌우 가장자리 제스처 핸들러 회피 기준 (실측: 우측 2481..2560)
    private const val RIGHT_EDGE_HANDLE_MARGIN_PX = 85
    private const val SAFE_RIGHT_HANDLE_GAP_Y_TOP = 290
    private const val SAFE_RIGHT_HANDLE_GAP_Y_BOTTOM = 1098

    // DeX 캡션 바 좌측([←]) 및 우측([?][📌][_][↗][×]) 버튼 회피 여백
    private const val CAPTION_LEFT_BUTTON_MARGIN_PX = 110
    private const val CAPTION_RIGHT_BUTTON_MARGIN_PX = 390

    fun isAtTarget(
        current: DexWindowBounds,
        target: DexWindowBounds = DEFAULT_TARGET_BOUNDS,
        tolerancePx: Int = TOLERANCE_PX
    ): Boolean =
        abs(current.left - target.left) <= tolerancePx &&
            abs(current.top - target.top) <= tolerancePx &&
            abs(current.right - target.right) <= tolerancePx &&
            abs(current.bottom - target.bottom) <= tolerancePx

    fun isLikelyFullscreenOrMaximized(
        current: DexWindowBounds,
        displayWidth: Int,
        displayHeight: Int
    ): Boolean {
        if (displayWidth <= 0 || displayHeight <= 0) return false
        val coversWidth = current.width >= displayWidth - 20
        val coversHeight = current.height >= displayHeight - (DEFAULT_TASKBAR_HEIGHT_PX + DEFAULT_CAPTION_HEIGHT_PX + 20)
        return coversWidth && coversHeight
    }

    /**
     * 앱 콘텐츠 창 바로 위에 붙어 있는 DeX 캡션 바 창 영역을 식별합니다.
     */
    fun findCaptionBounds(
        appBounds: DexWindowBounds,
        candidateBoundsList: List<DexWindowBounds>,
        tolerancePx: Int = 2
    ): DexWindowBounds? = candidateBoundsList.firstOrNull { candidate ->
        val height = candidate.height
        candidate != appBounds &&
            height in 20..120 &&
            abs(candidate.left - appBounds.left) <= tolerancePx &&
            abs(candidate.right - appBounds.right) <= tolerancePx &&
            abs(candidate.bottom - appBounds.top) <= tolerancePx
    }

    /**
     * 현재 창 위치/크기에서 목표 위치/크기로 도달하기 위한 다음 단일 드래그 단계를 계산합니다.
     * 화면 경계/작업표시줄 간섭을 피하기 위해 이동 우선 vs 리사이즈 우선 순서를 자동으로 결정합니다.
     */
    fun planNextStep(
        current: DexWindowBounds,
        target: DexWindowBounds = DEFAULT_TARGET_BOUNDS,
        captionBounds: DexWindowBounds? = null,
        displayWidth: Int,
        displayHeight: Int,
        taskbarHeightPx: Int = DEFAULT_TASKBAR_HEIGHT_PX,
        borderOffsetPx: Int = DEFAULT_BORDER_OFFSET_PX,
        tolerancePx: Int = TOLERANCE_PX
    ): DexWindowMoveStep {
        if (isAtTarget(current, target, tolerancePx)) return DexWindowMoveStep.Done

        val needsMove = abs(current.left - target.left) > tolerancePx ||
            abs(current.top - target.top) > tolerancePx
        val needsWidthResize = abs(current.width - target.width) > tolerancePx
        val needsHeightResize = abs(current.height - target.height) > tolerancePx
        val usableBottom = (displayHeight - taskbarHeightPx).coerceAtLeast(1)

        if (!needsMove) {
            return planResizeStep(
                current = current,
                targetWidth = target.width,
                targetHeight = target.height,
                needsWidth = needsWidthResize,
                needsHeight = needsHeightResize,
                displayWidth = displayWidth,
                displayHeight = displayHeight,
                borderOffsetPx = borderOffsetPx
            )?.let { DexWindowMoveStep.Resize(it) } ?: DexWindowMoveStep.Done
        }

        if (!needsWidthResize && !needsHeightResize) {
            return DexWindowMoveStep.Move(
                planMoveDrag(
                    current = current,
                    targetLeft = target.left,
                    targetTop = target.top,
                    captionBounds = captionBounds,
                    displayWidth = displayWidth,
                    displayHeight = displayHeight
                )
            )
        }

        val moveFitsInScreen =
            target.left + current.width <= displayWidth &&
                target.top + current.height <= usableBottom
        val resizeFitsInScreen =
            current.left + target.width <= displayWidth - borderOffsetPx &&
                current.top + target.height <= usableBottom

        return when {
            moveFitsInScreen -> DexWindowMoveStep.Move(
                planMoveDrag(
                    current = current,
                    targetLeft = target.left,
                    targetTop = target.top,
                    captionBounds = captionBounds,
                    displayWidth = displayWidth,
                    displayHeight = displayHeight
                )
            )
            resizeFitsInScreen -> planResizeStep(
                current = current,
                targetWidth = target.width,
                targetHeight = target.height,
                needsWidth = needsWidthResize,
                needsHeight = needsHeightResize,
                displayWidth = displayWidth,
                displayHeight = displayHeight,
                borderOffsetPx = borderOffsetPx
            )?.let { DexWindowMoveStep.Resize(it) } ?: DexWindowMoveStep.Done
            else -> {
                // 둘 다 경계를 넘을 때는 현재 위치에서 화면 안쪽으로 축소한 뒤 다음 스텝에서 이동합니다.
                val clampedTargetWidth = target.width.coerceAtMost(displayWidth - current.left - borderOffsetPx)
                val clampedTargetHeight = target.height.coerceAtMost(usableBottom - current.top - borderOffsetPx)
                val canShrinkInPlace =
                    (current.width > clampedTargetWidth + tolerancePx) ||
                        (current.height > clampedTargetHeight + tolerancePx)
                if (canShrinkInPlace) {
                    planResizeStep(
                        current = current,
                        targetWidth = clampedTargetWidth,
                        targetHeight = clampedTargetHeight,
                        needsWidth = abs(current.width - clampedTargetWidth) > tolerancePx,
                        needsHeight = abs(current.height - clampedTargetHeight) > tolerancePx,
                        displayWidth = displayWidth,
                        displayHeight = displayHeight,
                        borderOffsetPx = borderOffsetPx
                    )?.let { DexWindowMoveStep.Resize(it) }
                        ?: DexWindowMoveStep.Move(
                            planMoveDrag(
                                current = current,
                                targetLeft = target.left,
                                targetTop = target.top,
                                captionBounds = captionBounds,
                                displayWidth = displayWidth,
                                displayHeight = displayHeight
                            )
                        )
                } else {
                    DexWindowMoveStep.Move(
                        planMoveDrag(
                            current = current,
                            targetLeft = target.left,
                            targetTop = target.top,
                            captionBounds = captionBounds,
                            displayWidth = displayWidth,
                            displayHeight = displayHeight
                        )
                    )
                }
            }
        }
    }

    internal fun planMoveDrag(
        current: DexWindowBounds,
        targetLeft: Int,
        targetTop: Int,
        captionBounds: DexWindowBounds?,
        displayWidth: Int,
        displayHeight: Int
    ): DexDragGesture {
        val safeLeft = current.left + CAPTION_LEFT_BUTTON_MARGIN_PX
        val safeRight = current.right - CAPTION_RIGHT_BUTTON_MARGIN_PX
        val rawStartX = if (safeLeft <= safeRight) {
            safeLeft + ((safeRight - safeLeft) * 0.45f).roundToInt()
        } else {
            (current.left + (current.width * 0.35f).roundToInt())
                .coerceIn(current.left + 80, (current.right - 220).coerceAtLeast(current.left + 80))
        }
        val rawStartY = captionBounds?.let { (it.top + it.bottom) / 2 }
            ?: (current.top - DEFAULT_CAPTION_HEIGHT_PX / 2)

        val maxX = (displayWidth - 1).coerceAtLeast(0).toFloat()
        val maxY = (displayHeight - 1).coerceAtLeast(0).toFloat()
        val dx = targetLeft - current.left
        val dy = targetTop - current.top

        val startX = rawStartX.toFloat().coerceIn(0f, maxX)
        val startY = rawStartY.toFloat().coerceIn(0f, maxY)
        val endX = (startX + dx).coerceIn(0f, maxX)
        val endY = (startY + dy).coerceIn(0f, maxY)
        return DexDragGesture(
            startX = startX,
            startY = startY,
            endX = endX,
            endY = endY,
            durationMs = MOVE_DURATION_MS
        )
    }

    private fun planResizeStep(
        current: DexWindowBounds,
        targetWidth: Int,
        targetHeight: Int,
        needsWidth: Boolean,
        needsHeight: Boolean,
        displayWidth: Int,
        displayHeight: Int,
        borderOffsetPx: Int
    ): DexDragGesture? {
        if (!needsWidth && !needsHeight) return null
        val maxX = (displayWidth - 1).coerceAtLeast(0).toFloat()
        val maxY = (displayHeight - 1).coerceAtLeast(0).toFloat()
        val desiredRight = current.left + targetWidth
        val desiredBottom = current.top + targetHeight
        val isNearRightEdgeHandle = current.right >= displayWidth - RIGHT_EDGE_HANDLE_MARGIN_PX

        return when {
            needsWidth && needsHeight && !isNearRightEdgeHandle -> {
                val startX = (current.right + borderOffsetPx).toFloat().coerceIn(0f, maxX)
                val startY = (current.bottom + borderOffsetPx).toFloat().coerceIn(0f, maxY)
                DexDragGesture(
                    startX = startX,
                    startY = startY,
                    endX = (desiredRight + borderOffsetPx).toFloat().coerceIn(0f, maxX),
                    endY = (desiredBottom + borderOffsetPx).toFloat().coerceIn(0f, maxY),
                    durationMs = RESIZE_DURATION_MS
                )
            }
            needsWidth -> {
                val startX = (current.right + borderOffsetPx).toFloat().coerceIn(0f, maxX)
                val startY = pickSafeRightEdgeY(current, isNearRightEdgeHandle)
                    .toFloat()
                    .coerceIn(0f, maxY)
                DexDragGesture(
                    startX = startX,
                    startY = startY,
                    endX = (desiredRight + borderOffsetPx).toFloat().coerceIn(0f, maxX),
                    endY = startY,
                    durationMs = RESIZE_DURATION_MS
                )
            }
            else -> {
                val startX = (current.left + current.width / 2).toFloat().coerceIn(0f, maxX)
                val startY = (current.bottom + borderOffsetPx).toFloat().coerceIn(0f, maxY)
                DexDragGesture(
                    startX = startX,
                    startY = startY,
                    endX = startX,
                    endY = (desiredBottom + borderOffsetPx).toFloat().coerceIn(0f, maxY),
                    durationMs = RESIZE_DURATION_MS
                )
            }
        }
    }

    private fun pickSafeRightEdgeY(
        current: DexWindowBounds,
        isNearRightEdgeHandle: Boolean
    ): Int {
        val midY = current.top + current.height / 2
        if (!isNearRightEdgeHandle) return midY
        val minY = current.top + 30
        val maxY = current.bottom - 30
        return when {
            SAFE_RIGHT_HANDLE_GAP_Y_TOP in minY..maxY -> SAFE_RIGHT_HANDLE_GAP_Y_TOP
            SAFE_RIGHT_HANDLE_GAP_Y_BOTTOM in minY..maxY -> SAFE_RIGHT_HANDLE_GAP_Y_BOTTOM
            else -> midY
        }
    }
}
