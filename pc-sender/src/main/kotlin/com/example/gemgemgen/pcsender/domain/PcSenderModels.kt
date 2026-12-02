// 역할: PC 송신기 상태 스냅샷, 수신 기기 목록, 원격 유지보수 상태, 알림, UI 설정 및 로컬 영속 상태(Gemini 계정 목록 포함) 모델을 정의합니다.
package com.example.gemgemgen.pcsender.domain

import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.core.SharedDefaults
import kotlinx.serialization.Serializable

@Serializable
enum class DeviceSource {
    MDNS,
    MANUAL,
    SAVED
}

@Serializable
enum class DeviceConnectionStatus {
    ONLINE,
    CONNECTING,
    CONNECTED,
    OFFLINE
}

@Serializable
enum class NoticeKind {
    INFO,
    WARNING,
    ERROR,
    PREEMPTED
}

@Serializable
data class ReceiverDevice(
    val id: String,
    val rawName: String,
    val displayName: String,
    val host: String,
    val port: Int,
    val source: DeviceSource,
    val status: DeviceConnectionStatus,
    val isRunning: Boolean = false,
    val lastSeenMs: Long = 0L
)

@Serializable
data class SenderNotice(
    val id: String,
    val kind: NoticeKind,
    val message: String,
    val timestampMs: Long
)

@Serializable
data class UiPreferences(
    val themeMode: String = "light",
    val targetApp: String = AutomationTargetApp.GEMINI.storageValue,
    val repeatCountText: String = SharedDefaults.DEFAULT_REPEAT_COUNT.toString(),
    val flowImageCount: Int = SharedDefaults.DEFAULT_FLOW_IMAGE_COUNT
)

@Serializable
data class TargetAppOptionDto(
    val value: String,
    val label: String
)

@Serializable
data class SharedUiMetadata(
    val defaultRepeatCount: Int = SharedDefaults.DEFAULT_REPEAT_COUNT,
    val minRepeatCount: Int = SharedDefaults.MIN_REPEAT_COUNT,
    val maxRepeatCount: Int = SharedDefaults.MAX_REPEAT_COUNT,
    val defaultFlowImageCount: Int = SharedDefaults.DEFAULT_FLOW_IMAGE_COUNT,
    val flowImageCountOptions: List<Int> = SharedDefaults.FLOW_IMAGE_COUNT_OPTIONS,
    val defaultReceiverPort: Int = SharedDefaults.DEFAULT_RECEIVER_PORT,
    val targetApps: List<TargetAppOptionDto> = AutomationTargetApp.entries.map {
        TargetAppOptionDto(value = it.storageValue, label = it.displayName)
    }
)

@Serializable
data class RunStateDto(
    val kind: String = "idle",
    val step: String = "",
    val currentIndex: Int? = null,
    val totalCount: Int? = null,
    val message: String = ""
)

@Serializable
enum class MaintenanceOperation {
    NONE,
    CLEAN_MEMORY,
    SWITCH_ACCOUNT
}

@Serializable
enum class MaintenanceOutcome {
    IDLE,
    RUNNING,
    SCHEDULED,
    SUCCESS,
    FAILURE
}

@Serializable
data class MaintenanceStateDto(
    val operation: MaintenanceOperation = MaintenanceOperation.NONE,
    val outcome: MaintenanceOutcome = MaintenanceOutcome.IDLE,
    val isBusy: Boolean = false,
    val isMemoryCleanupScheduled: Boolean = false,
    val targetDeviceId: String? = null,
    val targetAccountId: String? = null,
    val targetAccountLabel: String = "",
    val message: String = "",
    val updatedAtMs: Long = 0L
)

@Serializable
data class PcSenderSnapshot(
    val devices: List<ReceiverDevice> = emptyList(),
    val selectedDeviceId: String? = null,
    val connectionStatus: DeviceConnectionStatus = DeviceConnectionStatus.OFFLINE,
    val connectionMessage: String = "수신 기기를 찾는 중입니다...",
    val activeRequestId: String? = null,
    val automationState: RunStateDto = RunStateDto(),
    val activeTargetApp: String? = null,
    val activeRepeatCount: Int? = null,
    val activeFlowImageCount: Int? = null,
    val notice: SenderNotice? = null,
    val isRefreshing: Boolean = false,
    val preferences: UiPreferences = UiPreferences(),
    val metadata: SharedUiMetadata = SharedUiMetadata(),
    val maintenance: MaintenanceStateDto = MaintenanceStateDto(),
    val geminiAccounts: List<PcGeminiAccount> = emptyList(),
    val activeGeminiAccountId: String? = null
)

@Serializable
data class SavedDeviceRecord(
    val id: String,
    val rawName: String,
    val displayName: String,
    val host: String,
    val port: Int,
    val isManual: Boolean = false,
    val lastSeenMs: Long = 0L
)

@Serializable
data class PersistedPcState(
    val senderId: String = "",
    val lastSelectedDeviceId: String? = null,
    val savedDevices: List<SavedDeviceRecord> = emptyList(),
    val preferences: UiPreferences = UiPreferences(),
    val geminiAccounts: List<PcGeminiAccount> = emptyList(),
    val activeGeminiAccountIdByDevice: Map<String, String> = emptyMap(),
    val lastActiveGeminiAccountId: String? = null
)
