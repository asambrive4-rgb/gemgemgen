// 역할: 앱 전반에서 필요한 저장소(다중 계정 제미나이 사용량, 프롬프트 실험 저장소 포함), 유스케이스, 게이트웨이 인스턴스를 주입하는 의존성 컨테이너입니다.
package com.example.gemgemgen.ui.android

import android.app.Activity
import android.content.ComponentCallbacks2
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.gemgemgen.analysis.android.AndroidAnalysisCustomDirectionRepository
import com.example.gemgemgen.analysis.android.evictIdleAnalysisHttpConnections
import com.example.gemgemgen.core.credential.android.AndroidEncryptedGeminiApiKeyRepository
import com.example.gemgemgen.analysis.android.AndroidEncryptedGrokAuthRepository
import com.example.gemgemgen.analysis.android.AndroidGeminiAnalysisGateway
import com.example.gemgemgen.analysis.android.AndroidGrokAnalysisGateway
import com.example.gemgemgen.analysis.android.AndroidGrokOAuthGateway
import com.example.gemgemgen.analysis.android.RoutingAnalysisAiGateway
import com.example.gemgemgen.analysis.ui.AnalysisViewModel
import com.example.gemgemgen.analysis.usecase.ExecuteAnalysisGenerationUseCase
import com.example.gemgemgen.analysis.usecase.GenerateAnalysisTxtUseCase
import com.example.gemgemgen.core.credential.usecase.ManageGeminiApiKeysUseCase
import com.example.gemgemgen.analysis.usecase.ManageGrokAuthUseCase
import com.example.gemgemgen.core.credential.usecase.ResolveAnalysisCredentialUseCase
import com.example.gemgemgen.analysis.usecase.ResolveAnalysisTargetUseCase
import com.example.gemgemgen.analysis.usecase.SaveAnalysisWildcardFileUseCase
import com.example.gemgemgen.automation.android.ActivePromptAutomationGatewayProvider
import com.example.gemgemgen.automation.android.AndroidAutomationRuntimeProvider
import com.example.gemgemgen.automation.android.AndroidGeminiAccountSwitcher
import com.example.gemgemgen.automation.android.AndroidGeminiCotExtractor
import com.example.gemgemgen.automation.android.AndroidMemoryCleanupGateway
import com.example.gemgemgen.automation.android.AndroidDexWindowArranger
import com.example.gemgemgen.automation.android.AndroidTargetAppLauncher
import com.example.gemgemgen.automation.android.DataStoreLastRunSnapshotRepository
import com.example.gemgemgen.automation.android.DataStorePromptHistoryRepository
import com.example.gemgemgen.automation.android.PromptSnippetStore
import com.example.gemgemgen.automation.ui.AutomationViewModel
import com.example.gemgemgen.automation.usecase.AppMaintenanceUseCase
import com.example.gemgemgen.automation.usecase.CoordinateAutomationExecutionUseCase
import com.example.gemgemgen.automation.usecase.CopyGeminiCotUseCase
import com.example.gemgemgen.automation.usecase.LastRunSnapshotStore
import com.example.gemgemgen.automation.usecase.PasteGeminiCotDebugPromptUseCase
import com.example.gemgemgen.automation.usecase.PromptHistoryStore
import com.example.gemgemgen.automation.usecase.RecordAutomationHistoryUseCase
import com.example.gemgemgen.automation.usecase.RunVariationPromptUseCase
import com.example.gemgemgen.core.PromptWorkspace
import com.example.gemgemgen.core.android.AndroidClipboardGateway
import com.example.gemgemgen.core.android.AndroidSoundAlertGateway
import com.example.gemgemgen.environment.android.AndroidEnvironmentGateway
import com.example.gemgemgen.remote.android.AndroidRemoteAutomationGateway
import com.example.gemgemgen.remote.usecase.ManageRemoteAutomationUseCase
import com.example.gemgemgen.usage.android.DataStoreMultiGeminiUsageDataSource
import com.example.gemgemgen.usage.android.MultiProfileGeminiUsageFetcher
import com.example.gemgemgen.usage.usecase.MultiGeminiUsageRepository
import com.example.gemgemgen.wildcard.android.AndroidWildcardDirectStorage
import com.example.gemgemgen.wildcard.android.AndroidWildcardFileRepository
import com.example.gemgemgen.wildcard.android.AndroidWildcardFolderRepository
import com.example.gemgemgen.wildcard.ui.WildcardViewModel
import com.example.gemgemgen.wildcard.usecase.ClassifyWildcardLinesUseCase
import com.example.gemgemgen.wildcard.usecase.ManageWildcardFilesUseCase
import com.example.gemgemgen.wildcard.usecase.SaveWildcardClassifyResultUseCase
import com.example.gemgemgen.wildcard.usecase.WildcardSetRepository
import com.example.gemgemgen.wildcard.usecase.loadWildcardSets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AndroidAppContainer(
    context: Context,
    private val activeActivityProvider: () -> Activity? = { null }
) {
    private val appContext = context.applicationContext
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val storageIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val storageSafetyNotifier = com.example.gemgemgen.core.StorageSafetyNotifier()

    private val lastRunSnapshotStore by lazy {
        LastRunSnapshotStore(
            DataStoreLastRunSnapshotRepository(appContext, safetyNotifier = storageSafetyNotifier)
        )
    }
    private val promptHistoryStore by lazy {
        PromptHistoryStore(
            DataStorePromptHistoryRepository(appContext, safetyNotifier = storageSafetyNotifier)
        )
    }
    private val clipboardGateway by lazy { AndroidClipboardGateway(appContext) }
    private val recordAutomationStart by lazy {
        RecordAutomationHistoryUseCase(
            lastRunSnapshotStore = lastRunSnapshotStore,
            promptHistoryStore = promptHistoryStore
        )
    }
    private val geminiApiKeyRepository by lazy { AndroidEncryptedGeminiApiKeyRepository(appContext) }
    private val analysisAiGateway by lazy {
        RoutingAnalysisAiGateway(
            gemini = AndroidGeminiAnalysisGateway(),
            grok = AndroidGrokAnalysisGateway()
        )
    }
    private val grokAuthManager by lazy {
        ManageGrokAuthUseCase(
            gateway = AndroidGrokOAuthGateway(),
            repository = AndroidEncryptedGrokAuthRepository(appContext)
        )
    }
    private val analysisCredentialResolver by lazy {
        ResolveAnalysisCredentialUseCase(
            apiKeyRepository = geminiApiKeyRepository,
            grokAuth = grokAuthManager
        )
    }
    private val environmentGateway by lazy { AndroidEnvironmentGateway(appContext) }
    private val wildcardFileRepository by lazy { AndroidWildcardFileRepository(appContext) }
    private val wildcardSetRepository: WildcardSetRepository by lazy { WildcardSetRepository { wildcardFileRepository.loadWildcardSets() } }
    internal val wildcardFolderRepository by lazy { AndroidWildcardFolderRepository(appContext, scope = storageIoScope) }

    private val soundAlertGateway by lazy { AndroidSoundAlertGateway(appContext) }
    private val analysisCustomDirectionRepository by lazy {
        AndroidAnalysisCustomDirectionRepository(appContext, scope = storageIoScope)
    }
    private val multiProfileGeminiUsageFetcherLazy = lazy { MultiProfileGeminiUsageFetcher(appContext) }

    val themePaletteStore = com.example.gemgemgen.ui.theme.ThemePaletteStore(appContext, appScope)
    val promptWorkspace = PromptWorkspace()
    val promptSnippetRepository by lazy { PromptSnippetStore(appContext, safetyNotifier = storageSafetyNotifier) }
    val promptExperimentRepository by lazy { com.example.gemgemgen.automation.android.PromptExperimentStore(appContext, safetyNotifier = storageSafetyNotifier) }
    val automationSettingsStore by lazy { com.example.gemgemgen.automation.android.AutomationSettingsStore.getInstance(appContext) }
    val multiGeminiUsageRepository by lazy {
        MultiGeminiUsageRepository(
            remoteDataSource = multiProfileGeminiUsageFetcherLazy.value,
            localDataSource = DataStoreMultiGeminiUsageDataSource(appContext),
            scope = appScope
        )
    }

    /** OS 메모리 회수 신호(백그라운드 전환·메모리 부족) 시 이미 초기화된 유휴 캐시·네트워크 풀·WebView 자원을 정리합니다. */
    fun onTrimMemory(level: Int) {
        if (level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
        AndroidWildcardFileRepository.clearSafCache()
        AndroidWildcardDirectStorage.clearCache()
        evictIdleAnalysisHttpConnections()
        if (multiProfileGeminiUsageFetcherLazy.isInitialized()) {
            appScope.launch {
                runCatching { multiProfileGeminiUsageFetcherLazy.value.releaseIdleResources() }
            }
        }
    }

    init {
        // 앱 시작 직후 핵심 DataStore 저장소들을 백그라운드에서 선로딩해 최초 화면 접근 시 동기 대기를 제거합니다.
        storageIoScope.launch {
            lastRunSnapshotStore
            promptHistoryStore
            promptSnippetRepository
            promptExperimentRepository
            automationSettingsStore
            wildcardFolderRepository
        }
    }

    val automationViewModelFactory: ViewModelProvider.Factory = factory<AutomationViewModel> {
        val automation = AndroidAutomationRuntimeProvider.get(appContext)
        val manageRemoteAutomation = ManageRemoteAutomationUseCase(
            gateway = AndroidRemoteAutomationGateway(appContext),
            automationHistoryRecorder = recordAutomationStart,
            wildcardSetRepository = wildcardSetRepository
        )
        val executeAutomation = CoordinateAutomationExecutionUseCase(
            overlayPermissionGateway = environmentGateway,
            automationHistoryRecorder = recordAutomationStart,
            automation = automation,
            remoteAutomationSenderGateway = manageRemoteAutomation
        )
        val geminiCotExtractor = AndroidGeminiCotExtractor()
        AutomationViewModel(
            checkEnvironmentStatus = environmentGateway,
            clipboardGateway = clipboardGateway,
            lastRunSnapshotStore = lastRunSnapshotStore,
            automation = automation,
            appMaintenance = AppMaintenanceUseCase(
                dexWindowArranger = AndroidDexWindowArranger(
                    context = appContext,
                    activeActivityProvider = activeActivityProvider
                ),
                memoryCleanupGateway = AndroidMemoryCleanupGateway(appContext),
                geminiAccountSwitchGateway = AndroidGeminiAccountSwitcher(appContext),
                remoteSenderGateway = manageRemoteAutomation
            ),
            executeAutomation = executeAutomation,
            wildcardFileRepository = wildcardFileRepository,
            manageRemoteAutomation = manageRemoteAutomation,
            soundAlertGateway = soundAlertGateway,
            promptHistoryStore = promptHistoryStore,
            themePaletteStore = themePaletteStore,
            promptWorkspace = promptWorkspace,
            promptSnippetRepository = promptSnippetRepository,
            promptExperimentRepository = promptExperimentRepository,
            runVariationPrompt = RunVariationPromptUseCase(
                gatewayProvider = ActivePromptAutomationGatewayProvider,
                targetAppLauncher = AndroidTargetAppLauncher(appContext)
            ),
            automationSettingsStore = automationSettingsStore,
            multiGeminiUsageRepository = multiGeminiUsageRepository,
            wildcardLinkedFilesRepository = wildcardFolderRepository,
            storageSafetyNotifier = storageSafetyNotifier,
            copyGeminiCot = CopyGeminiCotUseCase(
                extractGateway = geminiCotExtractor,
                clipboardGateway = clipboardGateway
            ),
            pasteGeminiCotDebugPrompt = PasteGeminiCotDebugPromptUseCase(
                pasteGateway = geminiCotExtractor
            )
        )
    }

    val wildcardViewModelFactory: ViewModelProvider.Factory = factory<WildcardViewModel> {
        val analysisKeyManager = ManageGeminiApiKeysUseCase(geminiApiKeyRepository)
        WildcardViewModel(
            manageWildcardFiles = ManageWildcardFilesUseCase(wildcardFileRepository),
            clipboardGateway = clipboardGateway,
            classifyWildcardLines = ClassifyWildcardLinesUseCase(
                aiGateway = analysisAiGateway,
                credentialResolver = analysisCredentialResolver
            ),
            saveWildcardClassifyResult = SaveWildcardClassifyResultUseCase(
                repository = wildcardFileRepository
            ),
            analysisKeyManager = analysisKeyManager,
            saveWildcardFolder = wildcardFolderRepository,
            linkedFilesRepository = wildcardFolderRepository,
            categoryRepository = wildcardFolderRepository
        )
    }

    val analysisViewModelFactory: ViewModelProvider.Factory = factory<AnalysisViewModel> {
        val resolveTarget = ResolveAnalysisTargetUseCase(
            aiGateway = analysisAiGateway,
            credentialResolver = analysisCredentialResolver
        )
        val generateTxtUseCase = GenerateAnalysisTxtUseCase(
            aiGateway = analysisAiGateway,
            credentialResolver = analysisCredentialResolver
        )
        val executeGeneration = ExecuteAnalysisGenerationUseCase(
            resolveTarget = resolveTarget,
            generateTxtUseCase = generateTxtUseCase
        )
        AnalysisViewModel(
            executeGeneration = executeGeneration,
            keyManager = ManageGeminiApiKeysUseCase(geminiApiKeyRepository),
            grokAuth = grokAuthManager,
            clipboardGateway = clipboardGateway,
            saveWildcardFile = SaveAnalysisWildcardFileUseCase(
                repository = wildcardFileRepository,
                clipboardGateway = clipboardGateway
            ),
            promptWorkspace = promptWorkspace,
            customDirectionRepository = analysisCustomDirectionRepository
        )
    }

    private inline fun <reified T : ViewModel> factory(
        crossinline create: () -> T
    ): ViewModelProvider.Factory {
        return object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM {
                if (!modelClass.isAssignableFrom(T::class.java)) {
                    error("Unknown ViewModel class: ${modelClass.name}")
                }
                return create() as VM
            }
        }
    }
}
