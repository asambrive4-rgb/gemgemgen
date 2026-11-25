// 역할: 최근 앱 목록을 통해 Gemini 앱을 재시작하고, 안드로이드 공식 Activity/Task 종료 API로 자기 앱(GemGemGen)을 즉시 종료합니다.
package com.example.gemgemgen.automation.android

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.example.gemgemgen.automation.usecase.CloseGeminiAppResult
import com.example.gemgemgen.automation.usecase.GeminiAppCloser
import com.example.gemgemgen.core.AppDefaults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidGeminiAppCloser(
    private val context: Context
) : GeminiAppCloser {
    override suspend fun closeGeminiApp(): CloseGeminiAppResult {
        val service = GeminiAccessibilityService.activeService
            ?: return CloseGeminiAppResult.AccessibilityUnavailable

        val result = service.closeGeminiFromRecents()
        if (result !is CloseGeminiAppResult.Success) return result

        return if (launchGemini()) {
            result
        } else {
            CloseGeminiAppResult.Failure("Gemini 앱 재실행에 실패했습니다.")
        }
    }

    private fun launchGemini(): Boolean {
        val launchIntent = context.packageManager
            .getLaunchIntentForPackage(AppDefaults.GEMINI_PACKAGE_NAME)
            ?: return false

        context.startActivity(
            launchIntent
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        return true
    }
}

/**
 * 안드로이드 공식 Activity/Task 종료 API(`finishAndRemoveTask`)와
 * 지연 프로세스 정리(`Process.killProcess`)를 통해 자기 앱(GemGemGen)을 즉시 종료합니다.
 * 활성 Activity가 없거나 백그라운드 서비스만 살아있는 경우에도 `ActivityManager.appTasks`와
 * 지연 프로세스 종료를 통해 안전하게 정리합니다.
 */
class AndroidSelfAppCloser internal constructor(
    private val finishActiveActivity: () -> Boolean,
    private val finishAppTasks: () -> Int,
    private val scheduleProcessTermination: () -> Unit,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) : GeminiAppCloser {

    constructor(
        context: Context,
        activeActivityProvider: () -> Activity? = { null }
    ) : this(
        finishActiveActivity = {
            val activity = activeActivityProvider()
            if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
                activity.finishAndRemoveTask()
                true
            } else {
                false
            }
        },
        finishAppTasks = {
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val appTasks = activityManager?.appTasks.orEmpty()
            var closed = 0
            appTasks.forEach { task ->
                try {
                    task.finishAndRemoveTask()
                    closed += 1
                } catch (_: Exception) {
                    // 개별 태스크 종료 실패는 무시하고 다음 태스크 정리를 계속합니다.
                }
            }
            closed
        },
        scheduleProcessTermination = {
            Handler(Looper.getMainLooper()).postDelayed(
                { Process.killProcess(Process.myPid()) },
                PROCESS_KILL_DELAY_MS
            )
        }
    )

    override suspend fun closeGeminiApp(): CloseGeminiAppResult {
        return try {
            val closedTaskCount = withContext(mainDispatcher) {
                val closedActive = try {
                    finishActiveActivity()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    false
                }
                if (closedActive) {
                    1
                } else {
                    finishAppTasks()
                }
            }

            scheduleProcessTermination()
            CloseGeminiAppResult.Success(closedCount = maxOf(closedTaskCount, 1))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            CloseGeminiAppResult.Failure(error.message ?: "앱 종료 중 오류가 발생했습니다.")
        }
    }

    companion object {
        private const val PROCESS_KILL_DELAY_MS = 150L
    }
}
