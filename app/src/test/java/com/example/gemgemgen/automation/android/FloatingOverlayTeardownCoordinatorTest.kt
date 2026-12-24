// 역할: 플로팅 오버레이 바 종료 시 윈도우 분리 완료 전에는 ViewTreeLifecycleOwner와 컴포지션을 해제하지 않도록 보장하는 정리 순서를 검증합니다.
package com.example.gemgemgen.automation.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingOverlayTeardownCoordinatorTest {

    @Test
    fun teardown_whenImmediateRemoveDetachesSynchronously_disposesImmediatelyWithoutFallbackOrDefer() {
        val events = mutableListOf<String>()
        var attached = true
        var deferredCalled = false

        FloatingOverlayTeardownCoordinator.teardown(
            wasAttached = true,
            isAttachedToWindow = { attached },
            removeViewImmediate = {
                events += "removeImmediate"
                attached = false
            },
            removeViewAsync = { events += "removeAsync" },
            deferUntilDetached = { deferredCalled = true },
            disposeViewTree = { events += "dispose" }
        )

        assertEquals(listOf("removeImmediate", "dispose"), events)
        assertFalse(deferredCalled)
    }

    @Test
    fun teardown_whenImmediateThrowsAndStillAttached_defersDisposeUntilDetached() {
        val events = mutableListOf<String>()
        var attached = true
        var pendingOnDetached: (() -> Unit)? = null

        FloatingOverlayTeardownCoordinator.teardown(
            wasAttached = true,
            isAttachedToWindow = { attached },
            removeViewImmediate = {
                events += "removeImmediate"
                throw IllegalStateException("immediate failed")
            },
            removeViewAsync = { events += "removeAsync" },
            deferUntilDetached = { onDetached ->
                events += "defer"
                pendingOnDetached = onDetached
            },
            disposeViewTree = { events += "dispose" }
        )

        assertEquals(listOf("removeImmediate", "removeAsync", "defer"), events)
        assertFalse("윈도우에 붙어 있는 동안에는 dispose가 호출되면 안 됩니다.", "dispose" in events)

        attached = false
        pendingOnDetached?.invoke()

        assertTrue("분리 콜백 이후 dispose가 호출되어야 합니다.", "dispose" in events)
        assertEquals(listOf("removeImmediate", "removeAsync", "defer", "dispose"), events)
    }

    @Test
    fun teardown_whenNeverAttached_skipsRemoveAndDisposesImmediately() {
        val events = mutableListOf<String>()

        FloatingOverlayTeardownCoordinator.teardown(
            wasAttached = false,
            isAttachedToWindow = { false },
            removeViewImmediate = { events += "removeImmediate" },
            removeViewAsync = { events += "removeAsync" },
            deferUntilDetached = { events += "defer" },
            disposeViewTree = { events += "dispose" }
        )

        assertEquals(listOf("dispose"), events)
    }
}
