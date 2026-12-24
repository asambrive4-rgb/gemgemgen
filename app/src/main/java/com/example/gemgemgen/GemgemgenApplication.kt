// 역할: 앱 프로세스 단위로 단일 AndroidAppContainer를 보유하고 활성 Activity 추적 및 OS 메모리 회수(onTrimMemory) 신호를 전달합니다.
package com.example.gemgemgen

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.example.gemgemgen.ui.android.AndroidAppContainer
import java.lang.ref.WeakReference

class GemgemgenApplication : Application() {
    @Volatile
    private var activeActivityRef: WeakReference<Activity>? = null

    private val appContainerLazy: Lazy<AndroidAppContainer> = lazy {
        AndroidAppContainer(
            context = this,
            activeActivityProvider = { activeActivityRef?.get() }
        )
    }

    val appContainer: AndroidAppContainer
        get() = appContainerLazy.value

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                activeActivityRef = WeakReference(activity)
            }

            override fun onActivityStarted(activity: Activity) {
                activeActivityRef = WeakReference(activity)
            }

            override fun onActivityResumed(activity: Activity) {
                activeActivityRef = WeakReference(activity)
            }

            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivityStopped(activity: Activity) = Unit

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

            override fun onActivityDestroyed(activity: Activity) {
                if (activeActivityRef?.get() === activity) {
                    activeActivityRef = null
                }
            }
        })
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (appContainerLazy.isInitialized()) {
            appContainerLazy.value.onTrimMemory(level)
        }
    }
}
