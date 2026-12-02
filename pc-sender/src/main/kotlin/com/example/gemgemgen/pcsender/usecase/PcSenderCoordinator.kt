// 역할: PC 송신기의 기기 탐색·선택·전환, 수동 주소 연결, 지속 관찰 구독, 자동화 제어, 원격 메모리 정리(예약 포함), 원격 Gemini 계정 전환, PC 계정 목록 저장 및 JSON 내보내기·가져오기를 조율합니다.
package com.example.gemgemgen.pcsender.usecase

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.automation.domain.RepeatCountParser
import com.example.gemgemgen.automation.domain.isTerminal
import com.example.gemgemgen.core.SharedDefaults
import com.example.gemgemgen.pcsender.domain.AccountImportMode
import com.example.gemgemgen.pcsender.domain.AccountImportParseResult
import com.example.gemgemgen.pcsender.domain.DeviceConnectionStatus
import com.example.gemgemgen.pcsender.domain.DeviceSource
import com.example.gemgemgen.pcsender.domain.MaintenanceOperation
import com.example.gemgemgen.pcsender.domain.MaintenanceOutcome
import com.example.gemgemgen.pcsender.domain.MaintenanceStateDto
import com.example.gemgemgen.pcsender.domain.ManualAddressParseResult
import com.example.gemgemgen.pcsender.domain.ManualAddressParser
import com.example.gemgemgen.pcsender.domain.NoticeKind
import com.example.gemgemgen.pcsender.domain.PcGeminiAccount
import com.example.gemgemgen.pcsender.domain.PcGeminiAccountGroup
import com.example.gemgemgen.pcsender.domain.PcGeminiAccountPolicy
import com.example.gemgemgen.pcsender.domain.PersistedPcState
import com.example.gemgemgen.pcsender.domain.PcSenderSnapshot
import com.example.gemgemgen.pcsender.domain.ReceiverDevice
import com.example.gemgemgen.pcsender.domain.RunStateDto
import com.example.gemgemgen.pcsender.domain.SavedDeviceRecord
import com.example.gemgemgen.pcsender.domain.SenderNotice
import com.example.gemgemgen.pcsender.domain.UiPreferences
import com.example.gemgemgen.remote.domain.RemoteAutomationRequest
import com.example.gemgemgen.remote.domain.RemoteStateReason
import com.example.gemgemgen.remote.domain.formatCompactRemoteDeviceName
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import java.io.Closeable
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PcSenderCoordinator(
    private val discovery: ReceiverDiscoveryGateway,
    private val transport: ReceiverTransportGateway,
    private val configStore: PcSenderConfigStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() }
) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val stateMutex = Mutex()
    private val _snapshot = MutableStateFlow(PcSenderSnapshot())
    val snapshot: StateFlow<PcSenderSnapshot> = _snapshot.asStateFlow()

    private var senderId: String = ""
    private var lastSelectedDeviceId: String? = null
    private var lastStartedRequestId: String? = null
    private var observerJob: Job? = null
    private var observerGeneration: Long = 0L
    private var started = false
    private val devices = LinkedHashMap<String, ReceiverDevice>()
    private val terminalRequestIds = LinkedHashSet<String>()
    private val accountBook = PcGeminiAccountBook()

    suspend fun start() {
        val initialSavedDevices: List<ReceiverDevice>
        stateMutex.withLock {
            if (started) return
            started = true
            val persisted = configStore.load()
            senderId = persisted.senderId.ifBlank { idGenerator() }
            lastSelectedDeviceId = persisted.lastSelectedDeviceId
            persisted.savedDevices.forEach { saved ->
                devices[saved.id] = ReceiverDevice(
                    id = saved.id,
                    rawName = saved.rawName,
                    displayName = saved.displayName,
                    host = saved.host,
                    port = saved.port,
                    source = if (saved.isManual) DeviceSource.MANUAL else DeviceSource.SAVED,
                    status = DeviceConnectionStatus.OFFLINE,
                    isRunning = false,
                    lastSeenMs = saved.lastSeenMs
                )
            }
            accountBook.restore(
                savedAccounts = persisted.geminiAccounts,
                savedActiveByDevice = persisted.activeGeminiAccountIdByDevice,
                savedLastActiveId = persisted.lastActiveGeminiAccountId
            )

            initialSavedDevices = devices.values.toList()
            _snapshot.value = PcSenderSnapshot(
                devices = sortedDevicesLocked(),
                selectedDeviceId = null,
                connectionStatus = DeviceConnectionStatus.OFFLINE,
                connectionMessage = if (initialSavedDevices.isEmpty()) {
                    "수신 모드를 켠 안드로이드 기기를 찾는 중입니다..."
                } else {
                    "저장된 수신 기기의 연결 상태를 확인하는 중입니다..."
                },
                preferences = persisted.preferences,
                geminiAccounts = accountBook.allAccounts(),
                activeGeminiAccountId = accountBook.resolveActiveAccountId(null)
            )
            persistLocked()
        }

        discovery.start(
            onResolved = { endpoint ->
                scope.launch { handleDiscoveredEndpoint(endpoint) }
            },
            onLost = { rawName ->
                scope.launch { handleLostEndpoint(rawName) }
            }
        )

        if (initialSavedDevices.isNotEmpty()) {
            scope.launch {
                probeSavedDevices(initialSavedDevices)
            }
        }
    }

    suspend fun refreshDevices() {
        val targets = stateMutex.withLock {
            _snapshot.value = _snapshot.value.copy(isRefreshing = true)
            devices.values.toList()
        }
        try {
            runCatching { discovery.refresh() }
            probeSavedDevices(targets)
            val selectedId = stateMutex.withLock { _snapshot.value.selectedDeviceId }
            if (selectedId != null) {
                startObserverFor(selectedId)
            }
        } finally {
            stateMutex.withLock {
                _snapshot.value = _snapshot.value.copy(isRefreshing = false)
            }
        }
    }

    suspend fun selectDevice(deviceId: String): RemoteActionResult {
        val exists = stateMutex.withLock {
            val target = devices[deviceId] ?: return@withLock false
            lastSelectedDeviceId = deviceId
            lastStartedRequestId = null
            devices.replaceAll { id, device ->
                when {
                    id == deviceId -> device.copy(status = DeviceConnectionStatus.CONNECTING)
                    device.status == DeviceConnectionStatus.CONNECTED ||
                        device.status == DeviceConnectionStatus.CONNECTING ->
                        device.copy(status = DeviceConnectionStatus.ONLINE)
                    else -> device
                }
            }
            val snap = _snapshot.value
            val isSameDevice = snap.selectedDeviceId == deviceId
            val nextMaintenance = when {
                isSameDevice -> snap.maintenance
                snap.maintenance.isBusy -> snap.maintenance
                else -> MaintenanceStateDto()
            }
            _snapshot.value = snap.copy(
                devices = sortedDevicesLocked(),
                selectedDeviceId = deviceId,
                connectionStatus = DeviceConnectionStatus.CONNECTING,
                connectionMessage = "${target.displayName} 연결 중...",
                activeRequestId = null,
                automationState = RunStateDto(),
                activeTargetApp = null,
                activeRepeatCount = null,
                activeFlowImageCount = null,
                maintenance = nextMaintenance,
                activeGeminiAccountId = accountBook.resolveActiveAccountId(deviceId)
            )
            persistLocked()
            true
        }
        if (!exists) {
            return RemoteActionResult.Failure("선택한 수신 기기를 찾을 수 없습니다.")
        }
        startObserverFor(deviceId)
        return RemoteActionResult.Success
    }

    suspend fun addManualDevice(rawAddress: String): RemoteActionResult {
        val parsed = when (val result = ManualAddressParser.parse(rawAddress)) {
            is ManualAddressParseResult.Invalid -> return RemoteActionResult.Failure(result.message)
            is ManualAddressParseResult.Valid -> result.address
        }

        val currentSenderId = stateMutex.withLock { senderId }
        val ping = transport.ping(
            host = parsed.host,
            port = parsed.port,
            senderId = currentSenderId,
            reconnect = true
        ) ?: return RemoteActionResult.Failure(
            "${parsed.host}:${parsed.port} 기기에 연결할 수 없습니다. 수신 모드와 같은 Wi-Fi 여부를 확인해주세요."
        )

        if (ping.receiverId.isBlank()) {
            return RemoteActionResult.Failure("수신 기기 식별 정보를 확인하지 못했습니다.")
        }

        val now = clock()
        val displayName = formatCompactRemoteDeviceName(ping.deviceName, fallback = "수신 기기")
        stateMutex.withLock {
            devices[ping.receiverId] = ReceiverDevice(
                id = ping.receiverId,
                rawName = ping.deviceName,
                displayName = displayName,
                host = parsed.host,
                port = parsed.port,
                source = DeviceSource.MANUAL,
                status = DeviceConnectionStatus.ONLINE,
                isRunning = ping.activeState is AutomationRunState.Running,
                lastSeenMs = now
            )
            _snapshot.value = _snapshot.value.copy(devices = sortedDevicesLocked())
            persistLocked()
        }
        selectDevice(ping.receiverId)
        return RemoteActionResult.Success
    }

    suspend fun removeManualDevice(deviceId: String): RemoteActionResult {
        var shouldCancelObserver = false
        stateMutex.withLock {
            val target = devices.remove(deviceId)
                ?: return RemoteActionResult.Failure("목록에 없는 기기입니다.")
            accountBook.removeDeviceMapping(deviceId)
            if (_snapshot.value.selectedDeviceId == deviceId) {
                shouldCancelObserver = true
                lastSelectedDeviceId = null
                lastStartedRequestId = null
                val snap = _snapshot.value
                val nextMaintenance = if (snap.maintenance.isBusy && snap.maintenance.targetDeviceId != deviceId) {
                    snap.maintenance
                } else {
                    MaintenanceStateDto()
                }
                _snapshot.value = snap.copy(
                    selectedDeviceId = null,
                    connectionStatus = DeviceConnectionStatus.OFFLINE,
                    connectionMessage = "${target.displayName} 목록에서 제거됨",
                    activeRequestId = null,
                    automationState = RunStateDto(),
                    activeTargetApp = null,
                    activeRepeatCount = null,
                    activeFlowImageCount = null,
                    maintenance = nextMaintenance,
                    activeGeminiAccountId = accountBook.resolveActiveAccountId(null)
                )
            }
            _snapshot.value = _snapshot.value.copy(devices = sortedDevicesLocked())
            persistLocked()
        }
        if (shouldCancelObserver) {
            observerJob?.cancel()
            observerJob = null
        }
        return RemoteActionResult.Success
    }

    suspend fun startAutomation(
        promptTemplate: String,
        repeatCountText: String,
        targetAppStorageValue: String,
        flowImageCount: Int
    ): RemoteActionResult {
        if (promptTemplate.isBlank()) {
            return RemoteActionResult.Failure("프롬프트를 입력해주세요.")
        }
        val normalizedRepeat = RepeatCountParser.parse(repeatCountText)
        val targetApp = AutomationTargetApp.fromStorageValue(targetAppStorageValue)
        val safeFlowCount = flowImageCount.coerceIn(1, 4)

        val (device, currentSenderId, requestId) = stateMutex.withLock {
            val snap = _snapshot.value
            val selectedId = snap.selectedDeviceId
                ?: return RemoteActionResult.Failure("먼저 송신할 수신 기기를 선택해주세요.")
            val targetDevice = devices[selectedId]
                ?: return RemoteActionResult.Failure("선택한 수신 기기를 찾을 수 없습니다.")
            if (snap.connectionStatus != DeviceConnectionStatus.CONNECTED) {
                return RemoteActionResult.Failure("${targetDevice.displayName}에 연결되지 않았습니다. 연결 상태를 확인해주세요.")
            }
            if (snap.maintenance.isBusy) {
                return RemoteActionResult.Failure("원격 유지보수 작업이 끝난 뒤 자동화를 시작해주세요.")
            }

            val reqId = idGenerator()
            lastStartedRequestId = reqId
            val updatedPrefs = snap.preferences.copy(
                targetApp = targetApp.storageValue,
                repeatCountText = normalizedRepeat.toString(),
                flowImageCount = safeFlowCount
            )
            val clearedMaintenance = if (snap.maintenance.isMemoryCleanupScheduled) {
                MaintenanceStateDto()
            } else {
                snap.maintenance
            }
            _snapshot.value = snap.copy(
                activeRequestId = reqId,
                automationState = RunStateDto(
                    kind = "running",
                    step = "${targetDevice.displayName}로 요청 전송 중",
                    totalCount = normalizedRepeat
                ),
                activeTargetApp = targetApp.storageValue,
                activeRepeatCount = normalizedRepeat,
                activeFlowImageCount = safeFlowCount,
                preferences = updatedPrefs,
                maintenance = clearedMaintenance
            )
            persistLocked()
            Triple(targetDevice, senderId, reqId)
        }

        val request = RemoteAutomationRequest(
            requestId = requestId,
            promptTemplate = promptTemplate,
            repeatCountText = normalizedRepeat.toString(),
            targetApp = targetApp,
            flowImageCount = safeFlowCount
        )

        scope.launch {
            val sendResult = transport.sendRun(
                host = device.host,
                port = device.port,
                senderId = currentSenderId,
                request = request,
                detachOnDisconnect = true
            ) { update ->
                applyStateUpdate(device.id, update)
            }
            if (sendResult.isFailure) {
                val errorMessage = sendResult.exceptionOrNull()?.message ?: "요청 전송에 실패했습니다."
                handleSendRunFailure(device.id, requestId, errorMessage)
            }
        }
        return RemoteActionResult.Success
    }

    suspend fun stopAutomation(): RemoteActionResult {
        val (device, currentSenderId, requestId) = stateMutex.withLock {
            val snap = _snapshot.value
            val selectedId = snap.selectedDeviceId
                ?: return RemoteActionResult.Failure("선택된 수신 기기가 없습니다.")
            val targetDevice = devices[selectedId]
                ?: return RemoteActionResult.Failure("선택한 수신 기기를 찾을 수 없습니다.")
            val reqId = snap.activeRequestId ?: lastStartedRequestId ?: ""
            Triple(targetDevice, senderId, reqId)
        }
        val result = transport.cancel(
            host = device.host,
            port = device.port,
            senderId = currentSenderId,
            requestId = requestId
        )
        return if (result.isSuccess) {
            RemoteActionResult.Success
        } else {
            RemoteActionResult.Failure(result.exceptionOrNull()?.message ?: "중지 요청을 보내지 못했습니다.")
        }
    }

    suspend fun updateRepeatCount(requestedCount: Int): RemoteActionResult {
        val clamped = requestedCount.coerceIn(SharedDefaults.MIN_REPEAT_COUNT, SharedDefaults.MAX_REPEAT_COUNT)
        val activeTarget = stateMutex.withLock {
            val snap = _snapshot.value
            val updatedPrefs = snap.preferences.copy(repeatCountText = clamped.toString())
            _snapshot.value = snap.copy(preferences = updatedPrefs)
            persistLocked()
            val selectedId = snap.selectedDeviceId
            val device = selectedId?.let(devices::get)
            val isRunning = snap.automationState.kind == "running" && snap.activeRequestId != null
            if (isRunning && device != null && snap.connectionStatus == DeviceConnectionStatus.CONNECTED) {
                Triple(device, senderId, snap.activeRequestId!!)
            } else {
                null
            }
        } ?: return RemoteActionResult.Success

        val (device, currentSenderId, requestId) = activeTarget
        val result = transport.updateRepeatCount(
            host = device.host,
            port = device.port,
            senderId = currentSenderId,
            requestId = requestId,
            repeatCount = clamped
        )
        return if (result.isSuccess) {
            RemoteActionResult.Success
        } else {
            RemoteActionResult.Failure(result.exceptionOrNull()?.message ?: "반복 횟수를 변경하지 못했습니다.")
        }
    }

    suspend fun updatePreferences(
        themeMode: String? = null,
        targetApp: String? = null,
        repeatCountText: String? = null,
        flowImageCount: Int? = null
    ) {
        stateMutex.withLock {
            val cur = _snapshot.value.preferences
            val next = cur.copy(
                themeMode = themeMode?.takeIf { it == "light" || it == "dark" } ?: cur.themeMode,
                targetApp = targetApp?.let { AutomationTargetApp.fromStorageValue(it).storageValue } ?: cur.targetApp,
                repeatCountText = repeatCountText?.let { RepeatCountParser.parse(it).toString() } ?: cur.repeatCountText,
                flowImageCount = flowImageCount?.coerceIn(1, 4) ?: cur.flowImageCount
            )
            _snapshot.value = _snapshot.value.copy(preferences = next)
            persistLocked()
        }
    }

    suspend fun dismissNotice() {
        stateMutex.withLock {
            _snapshot.value = _snapshot.value.copy(notice = null)
        }
    }

    suspend fun requestCleanMemory(): RemoteActionResult {
        val dispatchTarget = stateMutex.withLock {
            val snap = _snapshot.value
            val selectedId = snap.selectedDeviceId
                ?: return RemoteActionResult.Failure("연결된 수신 기기가 없습니다. 수신 기기를 먼저 선택·연결해주세요.")
            val device = devices[selectedId]
                ?: return RemoteActionResult.Failure("선택한 수신 기기를 찾을 수 없습니다.")
            if (snap.connectionStatus != DeviceConnectionStatus.CONNECTED) {
                return RemoteActionResult.Failure("${device.displayName}에 연결되지 않았습니다. 연결 상태를 확인해주세요.")
            }
            if (snap.maintenance.isBusy) {
                val busyMsg = if (snap.maintenance.operation == MaintenanceOperation.CLEAN_MEMORY) {
                    "메모리 정리가 이미 진행 중입니다."
                } else {
                    "계정 전환이 진행 중입니다. 완료 후 다시 시도해주세요."
                }
                return RemoteActionResult.Failure(busyMsg)
            }

            if (snap.automationState.kind == "running") {
                val nextScheduled = !snap.maintenance.isMemoryCleanupScheduled
                _snapshot.value = snap.copy(
                    maintenance = MaintenanceStateDto(
                        operation = MaintenanceOperation.CLEAN_MEMORY,
                        outcome = if (nextScheduled) MaintenanceOutcome.SCHEDULED else MaintenanceOutcome.IDLE,
                        isBusy = false,
                        isMemoryCleanupScheduled = nextScheduled,
                        targetDeviceId = device.id,
                        message = if (nextScheduled) {
                            "자동화가 끝나면 ${device.displayName} 메모리를 자동 정리합니다."
                        } else {
                            "메모리 정리 예약을 취소했습니다."
                        },
                        updatedAtMs = clock()
                    )
                )
                return RemoteActionResult.Success
            }

            _snapshot.value = snap.copy(
                maintenance = MaintenanceStateDto(
                    operation = MaintenanceOperation.CLEAN_MEMORY,
                    outcome = MaintenanceOutcome.RUNNING,
                    isBusy = true,
                    isMemoryCleanupScheduled = false,
                    targetDeviceId = device.id,
                    message = "${device.displayName} 메모리 정리 중...",
                    updatedAtMs = clock()
                )
            )
            device to senderId
        }

        val (device, currentSenderId) = dispatchTarget
        scope.launch {
            runCleanMemory(device, currentSenderId)
        }
        return RemoteActionResult.Success
    }

    suspend fun requestSwitchGeminiAccount(accountId: String): RemoteActionResult {
        val dispatchTarget = stateMutex.withLock {
            val account = accountBook.findById(accountId)
                ?: return RemoteActionResult.Failure("전환할 Gemini 계정을 찾을 수 없습니다.")
            val snap = _snapshot.value
            val selectedId = snap.selectedDeviceId
                ?: return RemoteActionResult.Failure("연결된 수신 기기가 없습니다. 수신 기기를 먼저 선택·연결해주세요.")
            val device = devices[selectedId]
                ?: return RemoteActionResult.Failure("선택한 수신 기기를 찾을 수 없습니다.")
            if (snap.connectionStatus != DeviceConnectionStatus.CONNECTED) {
                return RemoteActionResult.Failure("${device.displayName}에 연결되지 않았습니다. 연결 상태를 확인해주세요.")
            }
            if (snap.automationState.kind == "running") {
                return RemoteActionResult.Failure("자동화가 실행 중입니다. 자동화를 중지하거나 끝난 뒤 계정 전환을 시도해주세요.")
            }
            if (snap.maintenance.isBusy) {
                val busyMsg = if (snap.maintenance.operation == MaintenanceOperation.SWITCH_ACCOUNT) {
                    "계정 전환이 이미 진행 중입니다."
                } else {
                    "메모리 정리가 진행 중입니다. 완료 후 다시 시도해주세요."
                }
                return RemoteActionResult.Failure(busyMsg)
            }

            _snapshot.value = snap.copy(
                maintenance = MaintenanceStateDto(
                    operation = MaintenanceOperation.SWITCH_ACCOUNT,
                    outcome = MaintenanceOutcome.RUNNING,
                    isBusy = true,
                    isMemoryCleanupScheduled = false,
                    targetDeviceId = device.id,
                    targetAccountId = account.id,
                    targetAccountLabel = account.displayLabel,
                    message = "${device.displayName} Gemini 계정을 '${account.displayLabel}'(으)로 전환 중...",
                    updatedAtMs = clock()
                )
            )
            Triple(device, senderId, account)
        }

        val (device, currentSenderId, account) = dispatchTarget
        scope.launch {
            runSwitchGeminiAccount(device, currentSenderId, account)
        }
        return RemoteActionResult.Success
    }

    suspend fun addGeminiAccount(
        alias: String,
        email: String,
        group: PcGeminiAccountGroup
    ): RemoteActionResult = stateMutex.withLock {
        accountBook.add(alias, email, group, clock(), idGenerator).also {
            if (it is RemoteActionResult.Success) publishAccountsLocked()
        }
    }

    suspend fun updateGeminiAccount(
        accountId: String,
        alias: String,
        email: String,
        group: PcGeminiAccountGroup
    ): RemoteActionResult = stateMutex.withLock {
        accountBook.update(accountId, alias, email, group).also {
            if (it is RemoteActionResult.Success) publishAccountsLocked()
        }
    }

    suspend fun removeGeminiAccount(accountId: String): RemoteActionResult = stateMutex.withLock {
        accountBook.remove(accountId).also {
            if (it is RemoteActionResult.Success) publishAccountsLocked()
        }
    }

    suspend fun toggleGeminiAccountExhausted(
        accountId: String,
        isExhausted: Boolean
    ): RemoteActionResult = stateMutex.withLock {
        accountBook.toggleExhausted(accountId, isExhausted).also {
            if (it is RemoteActionResult.Success) publishAccountsLocked()
        }
    }

    suspend fun moveGeminiAccountGroup(
        accountId: String,
        group: PcGeminiAccountGroup
    ): RemoteActionResult = stateMutex.withLock {
        accountBook.moveGroup(accountId, group).also {
            if (it is RemoteActionResult.Success) publishAccountsLocked()
        }
    }

    suspend fun exportGeminiAccountsJson(): String = stateMutex.withLock {
        accountBook.exportJson(clock())
    }

    suspend fun importGeminiAccountsJson(
        rawJson: String,
        mode: AccountImportMode
    ): Pair<Boolean, String> {
        val parsed = when (val result = PcGeminiAccountPolicy.parseImportJson(rawJson)) {
            is AccountImportParseResult.Failure -> return false to result.message
            is AccountImportParseResult.Success -> result.accounts
        }
        stateMutex.withLock {
            val outcome = accountBook.applyImport(
                imported = parsed,
                mode = mode,
                nowMs = clock(),
                idGenerator = idGenerator
            )
            publishAccountsLocked()
            val message = when (mode) {
                AccountImportMode.REPLACE ->
                    "계정 목록을 덮어썼습니다. (총 ${outcome.totalCount}개)"
                AccountImportMode.MERGE ->
                    "계정 목록을 병합했습니다. (추가 ${outcome.addedCount}개 · 갱신 ${outcome.updatedCount}개 · 총 ${outcome.totalCount}개)"
            }
            return true to message
        }
    }

    private suspend fun runCleanMemory(device: ReceiverDevice, currentSenderId: String) {
        val result = transport.cleanMemory(
            host = device.host,
            port = device.port,
            senderId = currentSenderId
        )
        stateMutex.withLock {
            val snap = _snapshot.value
            if (snap.selectedDeviceId != device.id && snap.selectedDeviceId != null) {
                if (snap.maintenance.targetDeviceId == device.id && snap.maintenance.isBusy) {
                    _snapshot.value = snap.copy(maintenance = MaintenanceStateDto())
                }
                return
            }
            val nextMaintenance = when (result) {
                RemoteActionResult.Success -> MaintenanceStateDto(
                    operation = MaintenanceOperation.CLEAN_MEMORY,
                    outcome = MaintenanceOutcome.SUCCESS,
                    isBusy = false,
                    isMemoryCleanupScheduled = false,
                    targetDeviceId = device.id,
                    message = "${device.displayName} 메모리를 정리했습니다.",
                    updatedAtMs = clock()
                )
                is RemoteActionResult.Failure -> MaintenanceStateDto(
                    operation = MaintenanceOperation.CLEAN_MEMORY,
                    outcome = MaintenanceOutcome.FAILURE,
                    isBusy = false,
                    isMemoryCleanupScheduled = false,
                    targetDeviceId = device.id,
                    message = result.message,
                    updatedAtMs = clock()
                )
            }
            _snapshot.value = snap.copy(maintenance = nextMaintenance)
        }
    }

    private suspend fun runSwitchGeminiAccount(
        device: ReceiverDevice,
        currentSenderId: String,
        account: PcGeminiAccount
    ) {
        val result = transport.switchGeminiAccount(
            host = device.host,
            port = device.port,
            senderId = currentSenderId,
            email = account.email,
            alias = account.displayLabel
        )
        stateMutex.withLock {
            if (result is RemoteActionResult.Success && accountBook.recordActiveForDevice(device.id, account.id)) {
                persistLocked()
            }
            val snap = _snapshot.value
            val nextActiveId = accountBook.resolveActiveAccountId(snap.selectedDeviceId)
            if (snap.selectedDeviceId != device.id && snap.selectedDeviceId != null) {
                val nextMaintenance = if (snap.maintenance.targetDeviceId == device.id && snap.maintenance.isBusy) {
                    MaintenanceStateDto()
                } else {
                    snap.maintenance
                }
                _snapshot.value = snap.copy(
                    maintenance = nextMaintenance,
                    activeGeminiAccountId = nextActiveId
                )
                return
            }
            val nextMaintenance = when (result) {
                RemoteActionResult.Success -> MaintenanceStateDto(
                    operation = MaintenanceOperation.SWITCH_ACCOUNT,
                    outcome = MaintenanceOutcome.SUCCESS,
                    isBusy = false,
                    isMemoryCleanupScheduled = false,
                    targetDeviceId = device.id,
                    targetAccountId = account.id,
                    targetAccountLabel = account.displayLabel,
                    message = "${device.displayName} Gemini 계정을 '${account.displayLabel}'(으)로 전환했습니다. (수신 기기 Gemini 화면에서 확인)",
                    updatedAtMs = clock()
                )
                is RemoteActionResult.Failure -> MaintenanceStateDto(
                    operation = MaintenanceOperation.SWITCH_ACCOUNT,
                    outcome = MaintenanceOutcome.FAILURE,
                    isBusy = false,
                    isMemoryCleanupScheduled = false,
                    targetDeviceId = device.id,
                    targetAccountId = account.id,
                    targetAccountLabel = account.displayLabel,
                    message = result.message,
                    updatedAtMs = clock()
                )
            }
            _snapshot.value = snap.copy(
                maintenance = nextMaintenance,
                activeGeminiAccountId = nextActiveId
            )
        }
    }

    private fun publishAccountsLocked() {
        val snap = _snapshot.value
        _snapshot.value = snap.copy(
            geminiAccounts = accountBook.allAccounts(),
            activeGeminiAccountId = accountBook.resolveActiveAccountId(snap.selectedDeviceId)
        )
        persistLocked()
    }

    private suspend fun probeSavedDevices(targets: List<ReceiverDevice>) {
        val currentSenderId = stateMutex.withLock { senderId }
        val results = coroutineScope {
            targets.map { device ->
                async {
                    val ping = transport.ping(
                        host = device.host,
                        port = device.port,
                        senderId = currentSenderId,
                        reconnect = false
                    )
                    device.id to ping
                }
            }.awaitAll()
        }
        val toAutoSelect = stateMutex.withLock {
            val now = clock()
            results.forEach { (id, ping) ->
                val existing = devices[id] ?: return@forEach
                if (ping != null) {
                    val compact = formatCompactRemoteDeviceName(ping.deviceName, fallback = existing.displayName)
                    val isSelected = _snapshot.value.selectedDeviceId == id
                    devices[id] = existing.copy(
                        rawName = ping.deviceName.ifBlank { existing.rawName },
                        displayName = compact,
                        status = if (isSelected && _snapshot.value.connectionStatus == DeviceConnectionStatus.CONNECTED) {
                            DeviceConnectionStatus.CONNECTED
                        } else {
                            DeviceConnectionStatus.ONLINE
                        },
                        isRunning = ping.activeState is AutomationRunState.Running,
                        lastSeenMs = now
                    )
                } else if (_snapshot.value.selectedDeviceId != id ||
                    _snapshot.value.connectionStatus != DeviceConnectionStatus.CONNECTED
                ) {
                    devices[id] = existing.copy(
                        status = DeviceConnectionStatus.OFFLINE,
                        isRunning = false
                    )
                }
            }
            _snapshot.value = _snapshot.value.copy(devices = sortedDevicesLocked())
            persistLocked()
            pickAutoSelectCandidateLocked()
        }
        if (toAutoSelect != null) {
            selectDevice(toAutoSelect)
        }
    }

    private suspend fun handleDiscoveredEndpoint(endpoint: DiscoveredReceiverEndpoint) {
        if (endpoint.receiverId.isBlank()) return
        val toAutoSelect = stateMutex.withLock {
            val existing = devices[endpoint.receiverId]
            val compact = formatCompactRemoteDeviceName(endpoint.rawName, fallback = "수신 기기")
            val isSelected = _snapshot.value.selectedDeviceId == endpoint.receiverId
            val nextStatus = when {
                isSelected && _snapshot.value.connectionStatus == DeviceConnectionStatus.CONNECTED ->
                    DeviceConnectionStatus.CONNECTED
                isSelected && _snapshot.value.connectionStatus == DeviceConnectionStatus.CONNECTING ->
                    DeviceConnectionStatus.CONNECTING
                else -> DeviceConnectionStatus.ONLINE
            }
            devices[endpoint.receiverId] = ReceiverDevice(
                id = endpoint.receiverId,
                rawName = endpoint.rawName,
                displayName = compact,
                host = endpoint.host,
                port = endpoint.port,
                source = if (existing?.source == DeviceSource.MANUAL) DeviceSource.MANUAL else DeviceSource.MDNS,
                status = nextStatus,
                isRunning = existing?.isRunning ?: false,
                lastSeenMs = clock()
            )
            _snapshot.value = _snapshot.value.copy(devices = sortedDevicesLocked())
            persistLocked()
            val hostOrPortChanged = existing != null &&
                (existing.host != endpoint.host || existing.port != endpoint.port)
            when {
                isSelected && hostOrPortChanged -> endpoint.receiverId
                _snapshot.value.selectedDeviceId == null -> pickAutoSelectCandidateLocked()
                else -> null
            }
        }
        if (toAutoSelect != null) {
            if (stateMutex.withLock { _snapshot.value.selectedDeviceId == toAutoSelect }) {
                startObserverFor(toAutoSelect)
            } else {
                selectDevice(toAutoSelect)
            }
        }
    }

    private suspend fun handleLostEndpoint(rawName: String) {
        val candidatesToPing = stateMutex.withLock {
            devices.values.filter { it.rawName == rawName }
        }
        if (candidatesToPing.isEmpty()) return
        val currentSenderId = stateMutex.withLock { senderId }
        for (candidate in candidatesToPing) {
            val ping = transport.ping(
                host = candidate.host,
                port = candidate.port,
                senderId = currentSenderId,
                reconnect = false
            )
            if (ping == null) {
                stateMutex.withLock {
                    val existing = devices[candidate.id] ?: return@withLock
                    if (_snapshot.value.selectedDeviceId == candidate.id &&
                        _snapshot.value.connectionStatus == DeviceConnectionStatus.CONNECTED
                    ) {
                        return@withLock
                    }
                    devices[candidate.id] = existing.copy(
                        status = DeviceConnectionStatus.OFFLINE,
                        isRunning = false
                    )
                    _snapshot.value = _snapshot.value.copy(devices = sortedDevicesLocked())
                }
            }
        }
    }

    private fun pickAutoSelectCandidateLocked(): String? {
        if (_snapshot.value.selectedDeviceId != null) return null
        val online = devices.values.filter { it.status == DeviceConnectionStatus.ONLINE }
        if (online.isEmpty()) return null
        val preferred = lastSelectedDeviceId?.let { prefId -> online.firstOrNull { it.id == prefId } }
        return (preferred ?: online.first()).id
    }

    private fun startObserverFor(deviceId: String) {
        observerJob?.cancel()
        val generation = ++observerGeneration
        observerJob = scope.launch {
            var backoffMs = 1_000L
            while (isActive) {
                val (device, currentSenderId) = stateMutex.withLock {
                    if (_snapshot.value.selectedDeviceId != deviceId || observerGeneration != generation) {
                        return@launch
                    }
                    val target = devices[deviceId] ?: return@launch
                    target to senderId
                }

                val ping = transport.ping(
                    host = device.host,
                    port = device.port,
                    senderId = currentSenderId,
                    reconnect = true
                )

                if (ping == null) {
                    markSelectedDeviceDisconnected(deviceId, generation)
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(5_000L)
                    continue
                }

                backoffMs = 1_000L
                applyPingConnectedSnapshot(deviceId, generation, ping)

                transport.observe(
                    host = device.host,
                    port = device.port,
                    senderId = currentSenderId
                ) { event ->
                    when (event) {
                        is RemoteProtocolMessage.StateUpdate -> applyStateUpdate(deviceId, event)
                        is RemoteProtocolMessage.PingResult -> applyPingConnectedSnapshot(deviceId, generation, event)
                        else -> Unit
                    }
                }

                if (!isActive) break
                markSelectedDeviceReconnecting(deviceId, generation)
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(5_000L)
            }
        }
    }

    private suspend fun applyPingConnectedSnapshot(
        deviceId: String,
        generation: Long,
        ping: RemoteProtocolMessage.PingResult
    ) {
        var scheduledCleanupTarget: Pair<ReceiverDevice, String>? = null
        stateMutex.withLock {
            if (_snapshot.value.selectedDeviceId != deviceId || observerGeneration != generation) return
            val existing = devices[deviceId] ?: return
            val displayName = formatCompactRemoteDeviceName(ping.deviceName, fallback = existing.displayName)
            val isRunning = ping.activeState is AutomationRunState.Running
            val updatedDevice = existing.copy(
                rawName = ping.deviceName.ifBlank { existing.rawName },
                displayName = displayName,
                status = DeviceConnectionStatus.CONNECTED,
                isRunning = isRunning,
                lastSeenMs = clock()
            )
            devices[deviceId] = updatedDevice
            var notice = _snapshot.value.notice
            val activeReq = ping.activeRequestId
            if (isRunning &&
                lastStartedRequestId != null &&
                activeReq != null &&
                activeReq != lastStartedRequestId
            ) {
                lastStartedRequestId = null
                notice = SenderNotice(
                    id = idGenerator(),
                    kind = NoticeKind.PREEMPTED,
                    message = "다른 송신기가 새 작업을 시작해 기존 작업이 중단되었습니다.",
                    timestampMs = clock()
                )
            }
            val currentSnap = _snapshot.value
            val shouldPreserveTerminal = !isRunning &&
                currentSnap.automationState.kind in listOf("success", "stopped", "failure") &&
                currentSnap.activeRequestId == null
            var nextMaintenance = currentSnap.maintenance
            if (!isRunning &&
                currentSnap.maintenance.isMemoryCleanupScheduled &&
                currentSnap.maintenance.targetDeviceId == deviceId
            ) {
                val outcome = resolveScheduledCleanupOnTerminalLocked(
                    device = updatedDevice,
                    terminalState = ping.activeState,
                    preempted = false
                )
                nextMaintenance = outcome.first
                scheduledCleanupTarget = outcome.second
            }
            _snapshot.value = currentSnap.copy(
                devices = sortedDevicesLocked(),
                connectionStatus = DeviceConnectionStatus.CONNECTED,
                connectionMessage = "$displayName 연결됨",
                activeRequestId = if (isRunning) activeReq else null,
                automationState = if (shouldPreserveTerminal) currentSnap.automationState else ping.activeState.toDto(),
                activeTargetApp = if (isRunning) ping.activeTargetApp?.storageValue else null,
                activeRepeatCount = if (isRunning) ping.activeRepeatCount else null,
                activeFlowImageCount = if (isRunning) ping.activeFlowImageCount else null,
                notice = notice,
                maintenance = nextMaintenance
            )
        }
        scheduledCleanupTarget?.let { (dev, sId) ->
            scope.launch { runCleanMemory(dev, sId) }
        }
    }

    private suspend fun markSelectedDeviceDisconnected(deviceId: String, generation: Long) {
        stateMutex.withLock {
            if (_snapshot.value.selectedDeviceId != deviceId || observerGeneration != generation) return
            val existing = devices[deviceId] ?: return
            devices[deviceId] = existing.copy(status = DeviceConnectionStatus.OFFLINE, isRunning = false)
            val snap = _snapshot.value
            val nextMaintenance = if (snap.maintenance.isMemoryCleanupScheduled && snap.maintenance.targetDeviceId == deviceId) {
                MaintenanceStateDto(
                    operation = MaintenanceOperation.CLEAN_MEMORY,
                    outcome = MaintenanceOutcome.IDLE,
                    isBusy = false,
                    isMemoryCleanupScheduled = false,
                    targetDeviceId = deviceId,
                    message = "${existing.displayName} 연결이 끊어져 메모리 정리 예약이 해제되었습니다.",
                    updatedAtMs = clock()
                )
            } else {
                snap.maintenance
            }
            _snapshot.value = snap.copy(
                devices = sortedDevicesLocked(),
                connectionStatus = DeviceConnectionStatus.OFFLINE,
                connectionMessage = "${existing.displayName} 연결 끊김 · 수신 모드와 Wi-Fi를 확인해주세요.",
                activeRequestId = null,
                maintenance = nextMaintenance
            )
        }
    }

    private suspend fun markSelectedDeviceReconnecting(deviceId: String, generation: Long) {
        stateMutex.withLock {
            if (_snapshot.value.selectedDeviceId != deviceId || observerGeneration != generation) return
            val existing = devices[deviceId] ?: return
            devices[deviceId] = existing.copy(status = DeviceConnectionStatus.CONNECTING)
            _snapshot.value = _snapshot.value.copy(
                devices = sortedDevicesLocked(),
                connectionStatus = DeviceConnectionStatus.CONNECTING,
                connectionMessage = "${existing.displayName} 재연결 중..."
            )
        }
    }

    private suspend fun applyStateUpdate(deviceId: String, update: RemoteProtocolMessage.StateUpdate) {
        var scheduledCleanupTarget: Pair<ReceiverDevice, String>? = null
        stateMutex.withLock {
            if (_snapshot.value.selectedDeviceId != deviceId) return
            val snap = _snapshot.value
            val reqId = update.requestId
            val isTerminal = update.state.isTerminal()
            val isRunningNow = update.state is AutomationRunState.Running

            // 다른 작업이 이미 진행 중일 때 이전 작업의 뒤늦은 종료 신호는 무시합니다.
            if (isTerminal &&
                snap.activeRequestId != null &&
                reqId.isNotBlank() &&
                snap.activeRequestId != reqId &&
                snap.automationState.kind == "running"
            ) {
                return
            }

            if (isTerminal && reqId.isNotBlank() && !terminalRequestIds.add(reqId)) {
                // 이미 동일 요청의 종료 상태를 처리했음
                return
            }
            if (terminalRequestIds.size > 64) {
                val iterator = terminalRequestIds.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }

            var notice = snap.notice
            val hadOwnRun = lastStartedRequestId != null &&
                (lastStartedRequestId == reqId || snap.activeRequestId == lastStartedRequestId)
            val preemptedByReason = update.reason == RemoteStateReason.PREEMPTED &&
                (hadOwnRun || snap.automationState.kind == "running")
            val preemptedByOtherStart = lastStartedRequestId != null &&
                reqId.isNotBlank() &&
                reqId != lastStartedRequestId &&
                isRunningNow

            if (preemptedByReason || preemptedByOtherStart) {
                lastStartedRequestId = null
                notice = SenderNotice(
                    id = idGenerator(),
                    kind = NoticeKind.PREEMPTED,
                    message = "다른 송신기의 새 요청으로 기존 작업이 중단되었습니다.",
                    timestampMs = clock()
                )
            } else if (isTerminal && reqId == lastStartedRequestId) {
                lastStartedRequestId = null
            }

            val updatedDevice = devices[deviceId]?.let { existing ->
                existing.copy(
                    isRunning = isRunningNow,
                    status = DeviceConnectionStatus.CONNECTED,
                    lastSeenMs = clock()
                ).also { devices[deviceId] = it }
            }

            var nextMaintenance = snap.maintenance
            if (snap.maintenance.isMemoryCleanupScheduled && snap.maintenance.targetDeviceId == deviceId) {
                if (isTerminal && updatedDevice != null) {
                    val outcome = resolveScheduledCleanupOnTerminalLocked(
                        device = updatedDevice,
                        terminalState = update.state,
                        preempted = preemptedByReason || preemptedByOtherStart
                    )
                    nextMaintenance = outcome.first
                    scheduledCleanupTarget = outcome.second
                } else if (preemptedByOtherStart) {
                    nextMaintenance = MaintenanceStateDto(
                        operation = MaintenanceOperation.CLEAN_MEMORY,
                        outcome = MaintenanceOutcome.IDLE,
                        isBusy = false,
                        isMemoryCleanupScheduled = false,
                        targetDeviceId = deviceId,
                        message = "다른 송신기의 새 작업이 시작되어 메모리 정리 예약이 해제되었습니다.",
                        updatedAtMs = clock()
                    )
                }
            }

            _snapshot.value = snap.copy(
                devices = sortedDevicesLocked(),
                connectionStatus = DeviceConnectionStatus.CONNECTED,
                activeRequestId = if (isRunningNow) reqId.ifBlank { snap.activeRequestId } else null,
                automationState = update.state.toDto(),
                activeTargetApp = if (isRunningNow) {
                    update.targetApp?.storageValue ?: snap.activeTargetApp
                } else {
                    null
                },
                activeRepeatCount = if (isRunningNow) {
                    update.repeatCount ?: (update.state as? AutomationRunState.Running)?.totalCount ?: snap.activeRepeatCount
                } else {
                    null
                },
                activeFlowImageCount = if (isRunningNow) {
                    update.flowImageCount ?: snap.activeFlowImageCount
                } else {
                    null
                },
                notice = notice,
                maintenance = nextMaintenance
            )
        }
        scheduledCleanupTarget?.let { (dev, sId) ->
            scope.launch { runCleanMemory(dev, sId) }
        }
    }

    private fun resolveScheduledCleanupOnTerminalLocked(
        device: ReceiverDevice,
        terminalState: AutomationRunState,
        preempted: Boolean
    ): Pair<MaintenanceStateDto, Pair<ReceiverDevice, String>?> {
        val shouldExecute = (terminalState == AutomationRunState.Success ||
            terminalState is AutomationRunState.Failure) && !preempted
        return if (shouldExecute) {
            MaintenanceStateDto(
                operation = MaintenanceOperation.CLEAN_MEMORY,
                outcome = MaintenanceOutcome.RUNNING,
                isBusy = true,
                isMemoryCleanupScheduled = false,
                targetDeviceId = device.id,
                message = "자동화 완료 후 ${device.displayName} 메모리를 자동 정리하는 중...",
                updatedAtMs = clock()
            ) to (device to senderId)
        } else {
            val reasonMessage = if (preempted) {
                "다른 송신기의 작업으로 메모리 정리 예약이 해제되었습니다."
            } else {
                "자동화가 종료되어 메모리 정리 예약이 해제되었습니다."
            }
            MaintenanceStateDto(
                operation = MaintenanceOperation.CLEAN_MEMORY,
                outcome = MaintenanceOutcome.IDLE,
                isBusy = false,
                isMemoryCleanupScheduled = false,
                targetDeviceId = device.id,
                message = reasonMessage,
                updatedAtMs = clock()
            ) to null
        }
    }

    private suspend fun handleSendRunFailure(deviceId: String, requestId: String, errorMessage: String) {
        stateMutex.withLock {
            if (_snapshot.value.selectedDeviceId != deviceId) return
            if (lastStartedRequestId != requestId) return
            if (!terminalRequestIds.add(requestId)) return
            lastStartedRequestId = null
            devices[deviceId]?.let { existing ->
                devices[deviceId] = existing.copy(isRunning = false)
            }
            _snapshot.value = _snapshot.value.copy(
                devices = sortedDevicesLocked(),
                activeRequestId = null,
                automationState = RunStateDto(kind = "failure", message = errorMessage),
                activeTargetApp = null,
                activeRepeatCount = null,
                activeFlowImageCount = null
            )
        }
    }

    private fun sortedDevicesLocked(): List<ReceiverDevice> {
        return devices.values.sortedWith(
            compareBy<ReceiverDevice> { statusOrder(it.status) }
                .thenBy { it.displayName.lowercase() }
        )
    }

    private fun statusOrder(status: DeviceConnectionStatus): Int = when (status) {
        DeviceConnectionStatus.CONNECTED -> 0
        DeviceConnectionStatus.CONNECTING -> 1
        DeviceConnectionStatus.ONLINE -> 2
        DeviceConnectionStatus.OFFLINE -> 3
    }

    private fun persistLocked() {
        val state = PersistedPcState(
            senderId = senderId,
            lastSelectedDeviceId = lastSelectedDeviceId,
            savedDevices = devices.values.map {
                SavedDeviceRecord(
                    id = it.id,
                    rawName = it.rawName,
                    displayName = it.displayName,
                    host = it.host,
                    port = it.port,
                    isManual = it.source == DeviceSource.MANUAL,
                    lastSeenMs = it.lastSeenMs
                )
            },
            preferences = _snapshot.value.preferences,
            geminiAccounts = accountBook.allAccounts(),
            activeGeminiAccountIdByDevice = accountBook.activeByDeviceMap(),
            lastActiveGeminiAccountId = accountBook.lastActiveId()
        )
        runCatching { configStore.save(state) }
    }

    private fun AutomationRunState.toDto(): RunStateDto = when (this) {
        AutomationRunState.Idle -> RunStateDto(kind = "idle")
        is AutomationRunState.Running -> RunStateDto(
            kind = "running",
            step = step,
            currentIndex = currentIndex,
            totalCount = totalCount
        )
        AutomationRunState.Success -> RunStateDto(kind = "success")
        AutomationRunState.Stopped -> RunStateDto(kind = "stopped")
        is AutomationRunState.Failure -> RunStateDto(kind = "failure", message = message)
    }

    override fun close() {
        observerJob?.cancel()
        runCatching { discovery.stop() }
        scope.cancel()
    }
}
