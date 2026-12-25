// 역할: AppMultilineTextField의 뷰포트 스크롤 추적 및 문단 편집 진입 시 스크롤 복원 위치 결정 로직을 검증합니다.
package com.example.gemgemgen.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewportScrollTrackerTest {

    @Test
    fun touchDragAndFling_updatesViewportScrollAndRestoresOnEnter() {
        val tracker = ViewportScrollTracker(initialScroll = 0)

        tracker.onUserDragStart()
        tracker.onScrollObserved(
            scrollValue = 240,
            isScrollInProgress = true,
            isDragged = true,
            isViewportLockActive = false,
            nowMillis = 100L
        )
        // 플링 중(손 뗀 뒤에도 isScrollInProgress = true)
        tracker.onScrollObserved(
            scrollValue = 520,
            isScrollInProgress = true,
            isDragged = false,
            isViewportLockActive = false,
            nowMillis = 180L
        )
        // 플링 정착
        tracker.onScrollObserved(
            scrollValue = 600,
            isScrollInProgress = false,
            isDragged = false,
            isViewportLockActive = false,
            nowMillis = 260L
        )

        val target = tracker.resolveRestoreTargetOnEnter(currentScrollValue = 600, nowMillis = 300L)
        assertEquals(600, tracker.lastViewportScroll)
        assertEquals(600, target)
    }

    @Test
    fun nonDragScroll_updatesViewportScrollAndPreservesCurrentOnEnter() {
        val tracker = ViewportScrollTracker(initialScroll = 0)

        tracker.onScrollObserved(
            scrollValue = 450,
            isScrollInProgress = false,
            isDragged = false,
            isViewportLockActive = false,
            nowMillis = 100L
        )

        assertEquals(450, tracker.lastViewportScroll)
        val target = tracker.resolveRestoreTargetOnEnter(currentScrollValue = 480, nowMillis = 150L)
        assertEquals(480, target)
        assertEquals(480, tracker.lastViewportScroll)
    }

    @Test
    fun focusLoss_guardsAgainstSpuriousJumpWithinWindow() {
        val tracker = ViewportScrollTracker(initialScroll = 0)
        tracker.onScrollObserved(
            scrollValue = 700,
            isScrollInProgress = false,
            isDragged = false,
            isViewportLockActive = false,
            nowMillis = 1_000L
        )

        tracker.onFocusLost(isDragged = false, nowMillis = 1_010L)
        // 포커스 해제 직후 1프레임 내 최상단(0)으로 튀는 비정상 스크롤 관찰
        tracker.onScrollObserved(
            scrollValue = 0,
            isScrollInProgress = false,
            isDragged = false,
            isViewportLockActive = false,
            nowMillis = 1_020L
        )

        val restoreDuringGuard = tracker.resolveRestoreTargetOnEnter(
            currentScrollValue = 0,
            nowMillis = 1_050L
        )
        assertEquals(700, restoreDuringGuard)
        assertEquals(700, tracker.lastViewportScroll)

        // 보호 구간 경과 후에는 정상 스크롤로 다시 반영된다.
        val afterGuardMillis = 1_010L + UNFOCUS_SCROLL_GUARD_MILLIS + 1L
        tracker.onScrollObserved(
            scrollValue = 300,
            isScrollInProgress = false,
            isDragged = false,
            isViewportLockActive = false,
            nowMillis = afterGuardMillis
        )
        assertEquals(300, tracker.lastViewportScroll)
    }

    @Test
    fun userDragRightAfterFocusLoss_cancelsGuardImmediately() {
        val tracker = ViewportScrollTracker(initialScroll = 700)
        tracker.onFocusLost(isDragged = false, nowMillis = 1_000L)

        tracker.onUserDragStart()
        tracker.onScrollObserved(
            scrollValue = 320,
            isScrollInProgress = true,
            isDragged = true,
            isViewportLockActive = false,
            nowMillis = 1_020L
        )

        assertEquals(320, tracker.lastViewportScroll)
        assertEquals(320, tracker.resolveRestoreTargetOnEnter(currentScrollValue = 320, nowMillis = 1_030L))
    }

    @Test
    fun viewportLockActive_ignoresNonDragBounceButTracksUserDrag() {
        val tracker = ViewportScrollTracker(initialScroll = 500)

        tracker.onScrollObserved(
            scrollValue = 0,
            isScrollInProgress = false,
            isDragged = false,
            isViewportLockActive = true,
            nowMillis = 100L
        )
        assertEquals(500, tracker.lastViewportScroll)

        tracker.onScrollObserved(
            scrollValue = 650,
            isScrollInProgress = true,
            isDragged = true,
            isViewportLockActive = true,
            nowMillis = 120L
        )
        assertEquals(650, tracker.lastViewportScroll)
    }

    @Test
    fun explicitViewportMove_clearsUnfocusGuardAndUpdatesScroll() {
        val tracker = ViewportScrollTracker(initialScroll = 100)
        tracker.onFocusLost(isDragged = false, nowMillis = 500L)

        tracker.onExplicitViewportMove(950)

        assertEquals(950, tracker.lastViewportScroll)
        assertEquals(950, tracker.resolveRestoreTargetOnEnter(currentScrollValue = 950, nowMillis = 550L))
    }

    @Test
    fun negativeMonotonicTimestamps_workSafely() {
        val tracker = ViewportScrollTracker(initialScroll = 800)
        val negativeNow = -5_000L

        tracker.onFocusLost(isDragged = false, nowMillis = negativeNow)
        tracker.onScrollObserved(
            scrollValue = 0,
            isScrollInProgress = false,
            isDragged = false,
            isViewportLockActive = false,
            nowMillis = negativeNow + 20L
        )
        assertEquals(800, tracker.resolveRestoreTargetOnEnter(currentScrollValue = 0, nowMillis = negativeNow + 50L))

        val expired = negativeNow + UNFOCUS_SCROLL_GUARD_MILLIS
        tracker.onScrollObserved(
            scrollValue = 210,
            isScrollInProgress = false,
            isDragged = false,
            isViewportLockActive = false,
            nowMillis = expired
        )
        assertEquals(210, tracker.lastViewportScroll)
    }
}
