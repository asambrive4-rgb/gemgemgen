// 역할: AndroidSelfAppCloser가 접근성 우회 없이 Activity/Task 종료 API와 지연 프로세스 정리로 자기 앱을 종료하는 동작을 검증합니다.
package com.example.gemgemgen.automation.android

import com.example.gemgemgen.automation.usecase.CloseGeminiAppResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

class AndroidSelfAppCloserTest {

    @Test
    fun closeGeminiApp_finishesActiveActivityFirst_andSkipsAppTasksFallback() = runBlocking {
        val events = mutableListOf<String>()
        var appTasksCalled = false
        val closer = AndroidSelfAppCloser(
            finishActiveActivity = {
                events += "activity"
                true
            },
            finishAppTasks = {
                appTasksCalled = true
                events += "appTasks"
                2
            },
            scheduleProcessTermination = {
                events += "scheduleKill"
            },
            mainDispatcher = Dispatchers.Unconfined
        )

        val result = closer.closeGeminiApp()

        assertEquals(CloseGeminiAppResult.Success(closedCount = 1), result)
        assertFalse(appTasksCalled)
        assertEquals(listOf("activity", "scheduleKill"), events)
    }

    @Test
    fun closeGeminiApp_whenNoActiveActivity_fallsBackToAppTasks() = runBlocking {
        val events = mutableListOf<String>()
        val closer = AndroidSelfAppCloser(
            finishActiveActivity = {
                events += "activity"
                false
            },
            finishAppTasks = {
                events += "appTasks"
                2
            },
            scheduleProcessTermination = {
                events += "scheduleKill"
            },
            mainDispatcher = Dispatchers.Unconfined
        )

        val result = closer.closeGeminiApp()

        assertEquals(CloseGeminiAppResult.Success(closedCount = 2), result)
        assertEquals(listOf("activity", "appTasks", "scheduleKill"), events)
    }

    @Test
    fun closeGeminiApp_whenActiveActivityThrows_fallsBackToAppTasks() = runBlocking {
        var appTasksCalled = false
        var killScheduled = false
        val closer = AndroidSelfAppCloser(
            finishActiveActivity = {
                throw IllegalStateException("activity already detached")
            },
            finishAppTasks = {
                appTasksCalled = true
                1
            },
            scheduleProcessTermination = {
                killScheduled = true
            },
            mainDispatcher = Dispatchers.Unconfined
        )

        val result = closer.closeGeminiApp()

        assertEquals(CloseGeminiAppResult.Success(closedCount = 1), result)
        assertTrue(appTasksCalled)
        assertTrue(killScheduled)
    }

    @Test
    fun closeGeminiApp_whenNoActivityAndNoAppTasks_stillSchedulesProcessTermination() = runBlocking {
        var killScheduled = false
        val closer = AndroidSelfAppCloser(
            finishActiveActivity = { false },
            finishAppTasks = { 0 },
            scheduleProcessTermination = { killScheduled = true },
            mainDispatcher = Dispatchers.Unconfined
        )

        val result = closer.closeGeminiApp()

        assertEquals(CloseGeminiAppResult.Success(closedCount = 1), result)
        assertTrue(killScheduled)
    }

    @Test
    fun closeGeminiApp_whenTerminationThrows_returnsFailure() = runBlocking {
        val closer = AndroidSelfAppCloser(
            finishActiveActivity = { false },
            finishAppTasks = { throw IllegalStateException("task manager unavailable") },
            scheduleProcessTermination = {},
            mainDispatcher = Dispatchers.Unconfined
        )

        val result = closer.closeGeminiApp()

        assertEquals(
            CloseGeminiAppResult.Failure("task manager unavailable"),
            result
        )
    }

    @Test
    fun closeGeminiApp_rethrowsCancellationException() = runBlocking {
        val closer = AndroidSelfAppCloser(
            finishActiveActivity = { throw CancellationException("canceled") },
            finishAppTasks = { 0 },
            scheduleProcessTermination = {},
            mainDispatcher = Dispatchers.Unconfined
        )

        var caughtCancellation = false
        try {
            closer.closeGeminiApp()
        } catch (_: CancellationException) {
            caughtCancellation = true
        }

        assertTrue(caughtCancellation)
    }

    @Test
    fun closeGeminiApp_dispatchesActivityAndTaskCleanupOnMainDispatcher() = runBlocking {
        var dispatchCount = 0
        val recordingMainDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatchCount += 1
                block.run()
            }
        }
        val closer = AndroidSelfAppCloser(
            finishActiveActivity = { true },
            finishAppTasks = { 0 },
            scheduleProcessTermination = {},
            mainDispatcher = recordingMainDispatcher
        )

        val result = closer.closeGeminiApp()

        assertEquals(CloseGeminiAppResult.Success(closedCount = 1), result)
        assertTrue(dispatchCount >= 1)
    }
}
