// 역할: 현재 기기의 접근성 자동화 런타임 인스턴스, 게이트웨이 제공자, 공통 BAL 안전 앱 실행기 및 대상 앱 실행기를 제공하는 안드로이드 연결부입니다.
package com.example.gemgemgen.automation.android

import android.content.Context
import android.content.Intent
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.usecase.ExecuteAutomationLoopUseCase
import com.example.gemgemgen.automation.usecase.ManageAnimationScaleUseCase
import com.example.gemgemgen.automation.usecase.ManageImeUseCase
import com.example.gemgemgen.automation.usecase.PromptAutomationGateway
import com.example.gemgemgen.automation.usecase.PromptAutomationGatewayProvider
import com.example.gemgemgen.automation.usecase.TargetAppLauncher
// 미사용 import 정리
import com.example.gemgemgen.core.AppDefaults
import com.example.gemgemgen.wildcard.android.AndroidWildcardFileRepository
import com.example.gemgemgen.wildcard.usecase.WildcardSetRepository
import com.example.gemgemgen.wildcard.usecase.loadWildcardSets

internal object ProcessAutomationHolder {
    @Volatile
    private var instance: ExecuteAutomationLoopUseCase? = null
    private val lock = Any()

    fun getOrCreate(create: () -> ExecuteAutomationLoopUseCase): ExecuteAutomationLoopUseCase {
        instance?.let { return it }
        return synchronized(lock) {
            instance ?: create().also { instance = it }
        }
    }

    fun current(): ExecuteAutomationLoopUseCase? = instance

    fun onAccessibilityLost() {
        current()?.onAccessibilityLost()
    }
}

object AndroidAutomationRuntimeProvider {
    fun get(context: Context): ExecuteAutomationLoopUseCase {
        val appContext = context.applicationContext
        return ProcessAutomationHolder.getOrCreate {
            val settingsStore = AutomationSettingsStore.getInstance(appContext)
            ExecuteAutomationLoopUseCase(
                manageImeUseCase = ManageImeUseCase(AndroidImeSettings(appContext)),
                wildcardSetRepository = WildcardSetRepository {
                    AndroidWildcardFileRepository(appContext).loadWildcardSets()
                },
                promptGatewayProvider = ActivePromptAutomationGatewayProvider,
                targetAppLauncher = AndroidTargetAppLauncher(appContext),
                manageAnimationScaleUseCase = ManageAnimationScaleUseCase(
                    settings = AndroidAnimationScaleSettings(appContext),
                    backupStore = DataStoreAnimationScaleBackupStore(appContext)
                ),
                clipboardGateway = com.example.gemgemgen.core.android.AndroidClipboardGateway(appContext),
                isCopyPromptOnStartEnabled = { settingsStore.isCopyPromptOnStartCached }
            )
        }
    }
}

object ActivePromptAutomationGatewayProvider : PromptAutomationGatewayProvider {
    override fun current(targetApp: AutomationTargetApp): PromptAutomationGateway? {
        return GeminiAccessibilityService.activeService?.gatewayFor(targetApp)
    }
}

internal fun launchTargetAppPackage(
    context: Context,
    packageName: String,
    fallbackPackageName: String? = null,
    activityStarterContext: Context? = GeminiAccessibilityService.activeService,
    extraFlags: Int = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
): Boolean {
    val packageManager = context.packageManager
    val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        ?: fallbackPackageName?.let { packageManager.getLaunchIntentForPackage(it) }
        ?: return false

    val starterContext: Context = activityStarterContext ?: context
    return try {
        starterContext.startActivity(
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or extraFlags)
        )
        true
    } catch (_: Exception) {
        false
    }
}

class AndroidTargetAppLauncher(
    private val context: Context
) : TargetAppLauncher {
    override fun launch(targetApp: AutomationTargetApp): Boolean {
        val packageName = when (targetApp) {
            AutomationTargetApp.GEMINI -> AppDefaults.GEMINI_PACKAGE_NAME
            AutomationTargetApp.CHATGPT -> AppDefaults.CHATGPT_PACKAGE_NAME
            AutomationTargetApp.FLOW -> AppDefaults.FLOW_PACKAGE_NAME
        }
        val fallbackPackage = if (targetApp == AutomationTargetApp.GEMINI) {
            AppDefaults.GOOGLE_QUICK_SEARCH_BOX_PACKAGE_NAME
        } else {
            null
        }
        return launchTargetAppPackage(
            context = context,
            packageName = packageName,
            fallbackPackageName = fallbackPackage
        )
    }
}
