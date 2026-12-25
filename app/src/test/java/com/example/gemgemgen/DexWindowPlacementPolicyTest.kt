// 역할: DeX 자유형 창 이동·리사이즈 기하 계산 및 드래그 우선순위 정책을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.domain.DexWindowBounds
import com.example.gemgemgen.automation.domain.DexWindowMoveStep
import com.example.gemgemgen.automation.domain.DexWindowPlacementPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DexWindowPlacementPolicyTest {
    private val displayWidth = 2560
    private val displayHeight = 1600
    private val target = DexWindowPlacementPolicy.DEFAULT_TARGET_BOUNDS // (5, 235, 863, 1497)

    @Test
    fun isAtTarget_allowsSmallTolerance() {
        assertTrue(DexWindowPlacementPolicy.isAtTarget(target, target))
        assertTrue(
            DexWindowPlacementPolicy.isAtTarget(
                DexWindowBounds(left = 6, top = 235, right = 863, bottom = 1497),
                target
            )
        )
        assertFalse(
            DexWindowPlacementPolicy.isAtTarget(
                DexWindowBounds(left = 20, top = 235, right = 863, bottom = 1497),
                target
            )
        )
    }

    @Test
    fun findCaptionBounds_matchesWindowDirectlyAboveApp() {
        val app = DexWindowBounds(left = 5, top = 235, right = 863, bottom = 1497)
        val taskbar = DexWindowBounds(left = 0, top = 1502, right = 2560, bottom = 1600)
        val geminiCaption = DexWindowBounds(left = 0, top = 0, right = 864, bottom = 54)
        val gemgemCaption = DexWindowBounds(left = 5, top = 181, right = 863, bottom = 235)

        assertEquals(
            gemgemCaption,
            DexWindowPlacementPolicy.findCaptionBounds(app, listOf(taskbar, geminiCaption, gemgemCaption))
        )
        assertNull(
            DexWindowPlacementPolicy.findCaptionBounds(app, listOf(taskbar, geminiCaption))
        )
    }

    @Test
    fun planNextStep_returnsDoneWhenAlreadyAtTarget() {
        val step = DexWindowPlacementPolicy.planNextStep(
            current = target,
            target = target,
            displayWidth = displayWidth,
            displayHeight = displayHeight
        )
        assertEquals(DexWindowMoveStep.Done, step)
    }

    @Test
    fun planNextStep_movesFirstWhenPositionDiffersAndFitsScreen() {
        val current = DexWindowBounds(left = 300, top = 235, right = 1158, bottom = 1497)
        val caption = DexWindowBounds(left = 300, top = 181, right = 1158, bottom = 235)

        val step = DexWindowPlacementPolicy.planNextStep(
            current = current,
            target = target,
            captionBounds = caption,
            displayWidth = displayWidth,
            displayHeight = displayHeight
        )

        assertTrue(step is DexWindowMoveStep.Move)
        val gesture = (step as DexWindowMoveStep.Move).gesture
        assertEquals(208f, gesture.startY, 0.5f)
        assertEquals(208f, gesture.endY, 0.5f)
        assertEquals(-295f, gesture.endX - gesture.startX, 0.5f)
        // 캡션 좌측 [←] 및 우측 버튼 영역을 피해야 합니다.
        assertTrue(gesture.startX >= current.left + 110)
        assertTrue(gesture.startX <= current.right - 390)
    }

    @Test
    fun planNextStep_resizesFirstWhenTallWindowWouldHitTaskbarOnMoveDown() {
        // Gemini와 동일하게 top=54..bottom=1502(높이 1448)로 세로로 긴 창은 아래 이동 시 작업표시줄과 충돌하므로 먼저 축소해야 합니다.
        val current = DexWindowBounds(left = 0, top = 54, right = 864, bottom = 1502)

        val step = DexWindowPlacementPolicy.planNextStep(
            current = current,
            target = target,
            displayWidth = displayWidth,
            displayHeight = displayHeight
        )

        assertTrue(step is DexWindowMoveStep.Resize)
        val gesture = (step as DexWindowMoveStep.Resize).gesture
        // DeX 5px 테두리 중앙(+2px)을 잡고 목표 너비/높이(858x1262)로 축소해야 합니다.
        assertEquals(866f, gesture.startX, 0.5f)
        assertEquals(1504f, gesture.startY, 0.5f)
        assertEquals(860f, gesture.endX, 0.5f)
        assertEquals(1318f, gesture.endY, 0.5f)
    }

    @Test
    fun planNextStep_resizesCornerWithBorderOffsetWhenOnlySizeDiffers() {
        val current = DexWindowBounds(left = 5, top = 235, right = 1100, bottom = 1300)

        val step = DexWindowPlacementPolicy.planNextStep(
            current = current,
            target = target,
            displayWidth = displayWidth,
            displayHeight = displayHeight
        )

        assertTrue(step is DexWindowMoveStep.Resize)
        val gesture = (step as DexWindowMoveStep.Resize).gesture
        assertEquals(1102f, gesture.startX, 0.5f)
        assertEquals(1302f, gesture.startY, 0.5f)
        assertEquals(865f, gesture.endX, 0.5f)
        assertEquals(1499f, gesture.endY, 0.5f)
    }

    @Test
    fun planNextStep_avoidsRightEdgeHandleWhenResizingNearScreenEdge() {
        val current = DexWindowBounds(left = 5, top = 235, right = 2520, bottom = 1497)

        val step = DexWindowPlacementPolicy.planNextStep(
            current = current,
            target = target,
            displayWidth = displayWidth,
            displayHeight = displayHeight
        )

        assertTrue(step is DexWindowMoveStep.Resize)
        val gesture = (step as DexWindowMoveStep.Resize).gesture
        // 우측 One Hand Operation+ 핸들(2481..2560) 빈틈인 y=290으로 회피합니다.
        assertEquals(290f, gesture.startY, 0.5f)
        assertEquals(290f, gesture.endY, 0.5f)
        assertEquals(2522f, gesture.startX, 0.5f)
        assertEquals(865f, gesture.endX, 0.5f)
    }

    @Test
    fun isLikelyFullscreenOrMaximized_detectsFullDisplayWindowsOnly() {
        assertFalse(
            DexWindowPlacementPolicy.isLikelyFullscreenOrMaximized(
                current = target,
                displayWidth = displayWidth,
                displayHeight = displayHeight
            )
        )
        assertTrue(
            DexWindowPlacementPolicy.isLikelyFullscreenOrMaximized(
                current = DexWindowBounds(0, 54, 2560, 1502),
                displayWidth = displayWidth,
                displayHeight = displayHeight
            )
        )
        assertTrue(
            DexWindowPlacementPolicy.isLikelyFullscreenOrMaximized(
                current = DexWindowBounds(0, 0, 1080, 2340),
                displayWidth = 1080,
                displayHeight = 2340
            )
        )
        assertNotNull(DexWindowPlacementPolicy.DEFAULT_TARGET_BOUNDS)
    }
}
