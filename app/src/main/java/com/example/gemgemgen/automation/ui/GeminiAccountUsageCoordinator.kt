// 역할: 제미나이 다중 계정 관리, 사용량 새로고침, 단독·송신 지연·일반 모드 피어 원격 계정 전환 및 자동화 완료 후 사용량 추적 동기화를 전담하는 코디네이터입니다.
package com.example.gemgemgen.automation.ui

import com.example.gemgemgen.automation.domain.AutomationExecutionPolicy
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.usecase.AppMaintenanceUseCase
import com.example.gemgemgen.automation.usecase.MaintenanceResult
import com.example.gemgemgen.core.AppDispatchers
import com.example.gemgemgen.usage.domain.GeminiAccountGroup
import com.example.gemgemgen.usage.domain.GeminiUsagePostRunRefreshPolicy
import com.example.gemgemgen.usage.domain.GeminiUsageState
import com.example.gemgemgen.usage.domain.PostRunUsageSnapshot
import com.example.gemgemgen.usage.usecase.MultiGeminiUsageRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class GeminiAccountUsageCoordinator(
    private val scope: CoroutineScope,
    private val dispatchers: AppDispatchers,
    private val uiState: MutableStateFlow<AutomationUiState>,
    private val appMaintenance: AppMaintenanceUseCase,
    private val multiGeminiUsageRepository: MultiGeminiUsageRepository?,
    private val postAutomationUsageRefreshDelayMillis: Long,
    private val postAutomationFollowUpDelaysMillis: List<Long>,
    private val nowProvider: () -> Long,
    private val createSnackbarMessage: (String) -> AutomationSnackbarMessage,
    private val executeCleanDeviceMemory: () -> Unit,
    private val executeMaintenance: (
        canExecute: (AutomationUiState) -> Boolean,
        unavailableMessage: (AutomationUiState) -> String,
        startingText: String,
        canceledText: String,
        action: suspend () -> MaintenanceResult,
        onSuccess: (() -> Unit)?
    ) -> Unit,
    private val onRefreshNormalPeerDiscovery: () -> Unit = {},
    private val emitSnackbar: (String) -> Unit = { message ->
        uiState.update { it.copy(snackbarMessage = createSnackbarMessage(message)) }
    }
) {
    private val postAutomationUsageRefreshJobs = mutableMapOf<String, Job>()

    fun openMultiGeminiUsageDialog() {
        val currentState = uiState.value
        uiState.update { it.copy(showMultiGeminiUsageDialog = true) }
        if (currentState.automationMode == AutomationMode.NORMAL && !currentState.isNormalPeerConnected) {
            onRefreshNormalPeerDiscovery()
        }
        val multiState = currentState.multiGeminiUsageState
        if (multiState.accounts.isNotEmpty()) {
            val initialTab = multiState.exclusiveAccountGroup
                ?: multiState.representativeAccount?.profile?.group
                ?: GeminiAccountGroup.MAIN
            multiGeminiUsageRepository?.triggerRefreshStaleAccounts(
                group = initialTab,
                includeRepresentative = true
            )
        }
    }

    fun closeMultiGeminiUsageDialog() {
        uiState.update { it.copy(showMultiGeminiUsageDialog = false) }
    }

    fun addGeminiAccount(
        alias: String,
        email: String,
        accountId: String?,
        group: GeminiAccountGroup
    ) {
        multiGeminiUsageRepository?.triggerAddAccount(
            alias = alias,
            email = email,
            accountId = accountId,
            group = group,
            autoRefresh = true
        )
    }

    fun updateGeminiAccount(accountId: String, alias: String, email: String) {
        multiGeminiUsageRepository?.triggerUpdateAccountProfile(
            accountId = accountId,
            alias = alias,
            email = email
        )
    }

    fun removeGeminiAccount(accountId: String) {
        cancelPostAutomationUsageRefresh(accountId)
        uiState.update { current ->
            if (current.pendingSenderAccountSwitch?.accountId == accountId) {
                current.copy(pendingSenderAccountSwitch = null)
            } else {
                current
            }
        }
        multiGeminiUsageRepository?.triggerRemoveAccount(accountId)
    }

    fun moveGeminiAccountGroup(accountId: String, targetGroup: GeminiAccountGroup) {
        multiGeminiUsageRepository?.triggerMoveAccountGroup(accountId, targetGroup)
    }

    fun selectRepresentativeGeminiAccount(accountId: String) {
        multiGeminiUsageRepository?.triggerSelectRepresentativeAccount(accountId)
    }

    fun toggleGeminiAccountManualExhaustion(accountId: String, isExhausted: Boolean) {
        multiGeminiUsageRepository?.triggerSetAccountManuallyExhausted(accountId, isExhausted)
    }

    fun toggleGeminiAccountSuspension(accountId: String, isSuspended: Boolean, reason: String = "") {
        multiGeminiUsageRepository?.triggerSetAccountSuspended(accountId, isSuspended, reason)
    }

    fun switchGeminiAccount(accountId: String) {
        val currentState = uiState.value
        val targetEntry = currentState.multiGeminiUsageState.accounts
            .firstOrNull { it.profile.id == accountId }
        if (targetEntry == null) {
            uiState.update {
                it.copy(
                    maintenanceState = MaintenanceState(
                        isBusy = false,
                        message = "전환할 계정을 찾지 못했습니다."
                    )
                )
            }
            return
        }

        val profile = targetEntry.profile
        val willStartSwitch = currentState.canSwitchGeminiAccount
        selectRepresentativeGeminiAccount(accountId)
        uiState.update {
            it.copy(
                showMultiGeminiUsageDialog = false,
                pendingSenderAccountSwitch = if (willStartSwitch) null else it.pendingSenderAccountSwitch
            )
        }

        val mode = uiState.value.automationMode
        if (mode == AutomationMode.SENDER && willStartSwitch) {
            multiGeminiUsageRepository?.triggerRefreshAccountIfStale(
                accountId = accountId,
                maxAgeMillis = MultiGeminiUsageRepository.DEFAULT_ACCOUNT_SWITCH_STALE_MS
            )
        }
        executeMaintenance(
            AutomationUiState::canSwitchGeminiAccount,
            AutomationUiText::geminiAccountSwitchUnavailableMessage,
            AutomationUiText.geminiAccountSwitchStartingText(profile.displayAlias, mode),
            AutomationUiText.geminiAccountSwitchCanceledText(mode),
            {
                appMaintenance.switchGeminiAccount(
                    email = profile.email,
                    alias = profile.displayAlias,
                    mode = mode
                )
            },
            if (mode != AutomationMode.SENDER) {
                {
                    multiGeminiUsageRepository?.triggerRefreshAccountIfStale(
                        accountId = accountId,
                        maxAgeMillis = MultiGeminiUsageRepository.DEFAULT_ACCOUNT_SWITCH_STALE_MS
                    )
                }
            } else {
                null
            }
        )
    }

    fun switchNormalPeerGeminiAccount(accountId: String) {
        val currentState = uiState.value
        val targetEntry = currentState.multiGeminiUsageState.accounts
            .firstOrNull { it.profile.id == accountId }
        if (targetEntry == null) {
            emitSnackbar("전환할 계정을 찾지 못했습니다.")
            return
        }

        val blockReason = AutomationExecutionPolicy.peerAccountSwitchUnavailableReason(
            mode = currentState.automationMode,
            isPeerSwitchInProgress = currentState.isNormalPeerAccountSwitching
        )
        if (blockReason != null) {
            emitSnackbar(blockReason)
            return
        }

        val profile = targetEntry.profile
        val startingMessage = if (currentState.isNormalPeerConnected) {
            "상대 기기 계정을 '${profile.displayAlias}'(으)로 전환하는 중..."
        } else {
            "상대 기기를 찾는 중..."
        }
        uiState.update {
            it.copy(
                isNormalPeerAccountSwitching = true,
                normalPeerSwitchingAccountId = accountId,
                snackbarMessage = createSnackbarMessage(startingMessage)
            )
        }
        scope.launch {
            try {
                val result = try {
                    withContext(dispatchers.io) {
                        appMaintenance.switchNormalPeerGeminiAccount(
                            email = profile.email,
                            alias = profile.displayAlias
                        )
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    MaintenanceResult.Failure(
                        error.message ?: "상대 기기 계정 전환 중 오류가 발생했습니다."
                    )
                }
                emitSnackbar(result.displayMessage)
            } finally {
                uiState.update {
                    it.copy(
                        isNormalPeerAccountSwitching = false,
                        normalPeerSwitchingAccountId = null
                    )
                }
            }
        }
    }

    fun switchSenderToPendingAccount() {
        val currentState = uiState.value
        val pending = currentState.pendingSenderAccountSwitch ?: return
        val blockReason = currentState.senderLocalSwitchUnavailableReason
        if (blockReason != null) {
            uiState.update {
                it.copy(
                    maintenanceState = MaintenanceState(isBusy = false, message = blockReason),
                    snackbarMessage = createSnackbarMessage(blockReason)
                )
            }
            return
        }

        val targetLabel = pending.displayLabel
        uiState.update {
            it.copy(
                maintenanceState = MaintenanceState(
                    isBusy = true,
                    message = AutomationUiText.senderLocalAccountSwitchStartingText(targetLabel)
                )
            )
        }
        scope.launch {
            val result = try {
                withContext(dispatchers.io) {
                    appMaintenance.switchLocalGeminiAccount(
                        email = pending.email,
                        alias = targetLabel,
                        returnToHostApp = false
                    )
                }
            } catch (error: CancellationException) {
                uiState.update {
                    it.copy(
                        maintenanceState = MaintenanceState(
                            isBusy = false,
                            message = AutomationUiText.senderLocalAccountSwitchCanceledText()
                        )
                    )
                }
                throw error
            } catch (error: Exception) {
                MaintenanceResult.Failure(error.message ?: "송신 기기 계정 전환 중 오류가 발생했습니다.")
            }

            if (result is MaintenanceResult.Success) {
                selectRepresentativeGeminiAccount(pending.accountId)
                multiGeminiUsageRepository?.triggerRefreshAccountIfStale(
                    accountId = pending.accountId,
                    maxAgeMillis = MultiGeminiUsageRepository.DEFAULT_ACCOUNT_SWITCH_STALE_MS
                )
                uiState.update { current ->
                    current.copy(
                        pendingSenderAccountSwitch = if (current.pendingSenderAccountSwitch == pending) {
                            null
                        } else {
                            current.pendingSenderAccountSwitch
                        },
                        maintenanceState = MaintenanceState(
                            isBusy = false,
                            message = result.displayMessage
                        )
                    )
                }
            } else {
                uiState.update {
                    it.copy(
                        maintenanceState = MaintenanceState(
                            isBusy = false,
                            message = result.displayMessage
                        ),
                        snackbarMessage = createSnackbarMessage(result.displayMessage)
                    )
                }
            }
        }
    }

    fun dismissPendingSenderAccountSwitch() {
        uiState.update {
            if (it.pendingSenderAccountSwitch == null) it else it.copy(pendingSenderAccountSwitch = null)
        }
    }

    fun clearPendingSwitchIfMatches(target: PendingSenderAccountSwitch?) {
        if (target == null) return
        uiState.update { current ->
            if (current.pendingSenderAccountSwitch == target) {
                current.copy(pendingSenderAccountSwitch = null)
            } else {
                current
            }
        }
    }

    fun refreshGeminiAccountUsage(accountId: String) {
        multiGeminiUsageRepository?.triggerRefreshAccount(accountId)
    }

    fun refreshRepresentativeGeminiUsage() {
        multiGeminiUsageRepository?.triggerRefreshRepresentativeAccount()
    }

    fun refreshAllGeminiUsage(prioritizedGroup: GeminiAccountGroup?) {
        multiGeminiUsageRepository?.triggerRefreshAll(
            prioritizedGroup = prioritizedGroup,
            skipFreshWithinMillis = 0L
        )
    }

    fun refreshStaleGeminiUsageForGroup(group: GeminiAccountGroup) {
        multiGeminiUsageRepository?.triggerRefreshStaleAccounts(
            group = group,
            includeRepresentative = false
        )
    }

    fun setGeminiExclusiveAccountGroup(group: GeminiAccountGroup?) {
        multiGeminiUsageRepository?.triggerSetExclusiveAccountGroup(group)
    }

    fun cancelPostAutomationUsageRefresh(accountId: String?) {
        if (accountId.isNullOrBlank()) return
        postAutomationUsageRefreshJobs.remove(accountId)?.cancel()
        uiState.update { current ->
            if (accountId in current.pendingPostRunSyncAccountIds) {
                current.copy(pendingPostRunSyncAccountIds = current.pendingPostRunSyncAccountIds - accountId)
            } else {
                current
            }
        }
    }

    fun schedulePostAutomationUsageRefresh(
        accountId: String?,
        baseline: PostRunUsageSnapshot?,
        cleanupFirst: Boolean
    ) {
        val repo = multiGeminiUsageRepository
        if (accountId.isNullOrBlank() || repo == null) {
            if (cleanupFirst) {
                scope.launch {
                    delay(300L)
                    executeCleanDeviceMemory()
                }
            }
            return
        }

        cancelPostAutomationUsageRefresh(accountId)

        val job = scope.launch(start = CoroutineStart.LAZY) {
            val selfJob = coroutineContext[Job]
            try {
                if (cleanupFirst) {
                    delay(300L)
                    executeCleanDeviceMemory()
                    uiState.first { !it.maintenanceState.isBusy }
                }

                var lastSyncReferenceAt = nowProvider()
                val delays = listOf(postAutomationUsageRefreshDelayMillis) + postAutomationFollowUpDelaysMillis
                var previousSuccess: PostRunUsageSnapshot? = null

                for ((attemptIndex, waitMs) in delays.withIndex()) {
                    if (waitMs > 0L) {
                        delay(waitMs)
                    }
                    val latestEntry = uiState.value.multiGeminiUsageState.accounts
                        .firstOrNull { it.profile.id == accountId }
                        ?: return@launch
                    if (latestEntry.profile.isSuspended) {
                        return@launch
                    }

                    val latestSuccess = latestEntry.usageState as? GeminiUsageState.Success
                    val now = nowProvider()
                    val reusedManualResult = if (
                        latestSuccess != null &&
                        latestSuccess.updatedAt > lastSyncReferenceAt &&
                        now >= latestSuccess.updatedAt &&
                        now - latestSuccess.updatedAt < GeminiUsagePostRunRefreshPolicy.RECENT_MANUAL_REFRESH_REUSE_WINDOW_MS
                    ) {
                        latestSuccess
                    } else {
                        null
                    }
                    val result = reusedManualResult ?: repo.refreshAccount(accountId)
                    val resultUpdatedAt = (result as? GeminiUsageState.Success)?.updatedAt ?: 0L
                    lastSyncReferenceAt = maxOf(lastSyncReferenceAt, resultUpdatedAt, nowProvider())

                    val shouldStop = GeminiUsagePostRunRefreshPolicy.shouldStopAfterAttempt(
                        attemptIndex = attemptIndex,
                        totalAttempts = delays.size,
                        baseline = baseline,
                        previousSuccess = previousSuccess,
                        result = result
                    )
                    if (result is GeminiUsageState.Success) {
                        previousSuccess = PostRunUsageSnapshot(
                            fiveHourPercent = result.fiveHourPercent.coerceIn(0, 100),
                            weeklyPercent = result.weeklyPercent.coerceIn(0, 100)
                        )
                    }
                    if (shouldStop) {
                        return@launch
                    }
                }
            } finally {
                if (postAutomationUsageRefreshJobs[accountId] === selfJob) {
                    postAutomationUsageRefreshJobs.remove(accountId)
                    uiState.update { current ->
                        if (accountId in current.pendingPostRunSyncAccountIds) {
                            current.copy(
                                pendingPostRunSyncAccountIds = current.pendingPostRunSyncAccountIds - accountId
                            )
                        } else {
                            current
                        }
                    }
                }
            }
        }

        postAutomationUsageRefreshJobs[accountId] = job
        uiState.update { current ->
            current.copy(pendingPostRunSyncAccountIds = current.pendingPostRunSyncAccountIds + accountId)
        }
        job.start()
    }

    fun clear() {
        postAutomationUsageRefreshJobs.values.forEach { it.cancel() }
        postAutomationUsageRefreshJobs.clear()
    }
}
