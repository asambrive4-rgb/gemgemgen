// 역할: 송신 기기 연결 상태(연결됨·8초 재연결 유예 중·연결 중·끊김)와 UI 표시 투영을 단일 경로로 결정하는 순수 상태 머신입니다.
package com.example.gemgemgen.remote.domain

const val DEFAULT_GRACE_PERIOD_MS = 8_000L

data class ConnectedEndpointInfo(
    val receiverId: String,
    val host: String,
    val port: Int
)

enum class DisconnectReason {
    SEARCHING,
    NOT_FOUND,
    WIFI_OFF,
    USER_DISCONNECTED,
    DISCOVERY_ERROR
}

sealed interface SenderConnectionPhase {
    data class Disconnected(
        val reason: DisconnectReason,
        val discoveredName: String = "",
        val errorMessage: String = "",
        val isReceiverWaitingForReconnect: Boolean = false
    ) : SenderConnectionPhase

    data class Connecting(
        val deviceName: String
    ) : SenderConnectionPhase

    data class Connected(
        val endpoint: ConnectedEndpointInfo,
        val deviceName: String
    ) : SenderConnectionPhase

    data class Reconnecting(
        val endpoint: ConnectedEndpointInfo,
        val deviceName: String,
        val graceStartedAtMs: Long,
        val wifiTemporarilyLost: Boolean = false
    ) : SenderConnectionPhase
}

data class SenderUiProjection(
    val isPaired: Boolean,
    val discoveredDeviceName: String,
    val connectionMessage: String
)

sealed interface SenderConnectionEvent {
    data class Reset(val wifiConnected: Boolean, val userDisconnected: Boolean) : SenderConnectionEvent
    data class SessionEstablished(val endpoint: ConnectedEndpointInfo, val deviceName: String) : SenderConnectionEvent
    data class SessionHeartbeat(val endpoint: ConnectedEndpointInfo, val deviceName: String) : SenderConnectionEvent
    data class SessionDropped(val nowMs: Long) : SenderConnectionEvent
    data class GraceTick(val nowMs: Long, val wifiConnected: Boolean) : SenderConnectionEvent
    data class WifiLost(val nowMs: Long) : SenderConnectionEvent
    data object WifiAvailable : SenderConnectionEvent
    data object UserDisconnected : SenderConnectionEvent
    data object ManualRetryStarted : SenderConnectionEvent
    data class ManualRetryFailed(val wifiConnected: Boolean) : SenderConnectionEvent
    data class CandidateDiscovered(
        val deviceName: String,
        val isReceiverPaired: Boolean,
        val wantsAutoReconnect: Boolean
    ) : SenderConnectionEvent
    data class DiscoveryError(val message: String) : SenderConnectionEvent
}

fun SenderConnectionPhase.toUiProjection(): SenderUiProjection = when (this) {
    is SenderConnectionPhase.Connected -> SenderUiProjection(
        isPaired = true,
        discoveredDeviceName = deviceName,
        connectionMessage = "$deviceName 연결됨"
    )
    is SenderConnectionPhase.Reconnecting -> SenderUiProjection(
        isPaired = true,
        discoveredDeviceName = deviceName,
        connectionMessage = "$deviceName 연결됨"
    )
    is SenderConnectionPhase.Connecting -> SenderUiProjection(
        isPaired = false,
        discoveredDeviceName = deviceName,
        connectionMessage = "$deviceName 연결 중..."
    )
    is SenderConnectionPhase.Disconnected -> when (reason) {
        DisconnectReason.USER_DISCONNECTED -> SenderUiProjection(
            isPaired = false,
            discoveredDeviceName = "",
            connectionMessage = "원격 연결을 끊었습니다."
        )
        DisconnectReason.WIFI_OFF -> SenderUiProjection(
            isPaired = false,
            discoveredDeviceName = "",
            connectionMessage = "Wi-Fi에 연결되어 있지 않습니다."
        )
        DisconnectReason.SEARCHING -> SenderUiProjection(
            isPaired = false,
            discoveredDeviceName = discoveredName,
            connectionMessage = if (isReceiverWaitingForReconnect && discoveredName.isNotBlank()) {
                "$discoveredName 발견됨 · 재연결을 눌러주세요."
            } else {
                "S25 FE를 찾는 중..."
            }
        )
        DisconnectReason.NOT_FOUND -> SenderUiProjection(
            isPaired = false,
            discoveredDeviceName = "",
            connectionMessage = "S25 FE를 찾지 못했습니다. 수신 모드와 Wi-Fi를 확인해주세요."
        )
        DisconnectReason.DISCOVERY_ERROR -> SenderUiProjection(
            isPaired = false,
            discoveredDeviceName = "",
            connectionMessage = errorMessage
        )
    }
}

class SenderConnectionStateMachine(
    private val gracePeriodMs: Long = DEFAULT_GRACE_PERIOD_MS
) {
    var phase: SenderConnectionPhase = SenderConnectionPhase.Disconnected(DisconnectReason.SEARCHING)
        private set

    val isLogicallyConnected: Boolean
        get() = phase is SenderConnectionPhase.Connected || phase is SenderConnectionPhase.Reconnecting

    fun remainingGraceMs(nowMs: Long): Long {
        val current = phase as? SenderConnectionPhase.Reconnecting ?: return 0L
        return (gracePeriodMs - (nowMs - current.graceStartedAtMs)).coerceAtLeast(0L)
    }

    fun onEvent(event: SenderConnectionEvent): SenderConnectionPhase {
        val next = reduce(phase, event)
        phase = next
        return next
    }

    private fun reduce(
        current: SenderConnectionPhase,
        event: SenderConnectionEvent
    ): SenderConnectionPhase = when (event) {
        is SenderConnectionEvent.Reset -> when {
            event.userDisconnected -> SenderConnectionPhase.Disconnected(DisconnectReason.USER_DISCONNECTED)
            !event.wifiConnected -> SenderConnectionPhase.Disconnected(DisconnectReason.WIFI_OFF)
            else -> SenderConnectionPhase.Disconnected(DisconnectReason.SEARCHING)
        }
        is SenderConnectionEvent.SessionEstablished -> {
            SenderConnectionPhase.Connected(
                endpoint = event.endpoint,
                deviceName = event.deviceName
            )
        }
        is SenderConnectionEvent.SessionHeartbeat -> {
            if (current is SenderConnectionPhase.Disconnected &&
                current.reason == DisconnectReason.USER_DISCONNECTED
            ) {
                current
            } else {
                SenderConnectionPhase.Connected(
                    endpoint = event.endpoint,
                    deviceName = event.deviceName
                )
            }
        }
        is SenderConnectionEvent.SessionDropped -> when (current) {
            is SenderConnectionPhase.Connected -> SenderConnectionPhase.Reconnecting(
                endpoint = current.endpoint,
                deviceName = current.deviceName,
                graceStartedAtMs = event.nowMs
            )
            is SenderConnectionPhase.Reconnecting -> {
                if (event.nowMs - current.graceStartedAtMs >= gracePeriodMs) {
                    SenderConnectionPhase.Disconnected(
                        reason = if (current.wifiTemporarilyLost) {
                            DisconnectReason.WIFI_OFF
                        } else {
                            DisconnectReason.NOT_FOUND
                        }
                    )
                } else {
                    current
                }
            }
            else -> current
        }
        is SenderConnectionEvent.GraceTick -> {
            if (current is SenderConnectionPhase.Reconnecting &&
                event.nowMs - current.graceStartedAtMs >= gracePeriodMs
            ) {
                SenderConnectionPhase.Disconnected(
                    reason = if (event.wifiConnected) DisconnectReason.NOT_FOUND else DisconnectReason.WIFI_OFF
                )
            } else {
                current
            }
        }
        is SenderConnectionEvent.WifiLost -> when (current) {
            is SenderConnectionPhase.Connected -> SenderConnectionPhase.Reconnecting(
                endpoint = current.endpoint,
                deviceName = current.deviceName,
                graceStartedAtMs = event.nowMs,
                wifiTemporarilyLost = true
            )
            is SenderConnectionPhase.Reconnecting -> current.copy(wifiTemporarilyLost = true)
            is SenderConnectionPhase.Disconnected -> {
                if (current.reason == DisconnectReason.USER_DISCONNECTED) {
                    current
                } else {
                    SenderConnectionPhase.Disconnected(DisconnectReason.WIFI_OFF)
                }
            }
            is SenderConnectionPhase.Connecting -> SenderConnectionPhase.Disconnected(DisconnectReason.WIFI_OFF)
        }
        SenderConnectionEvent.WifiAvailable -> when (current) {
            is SenderConnectionPhase.Reconnecting -> current.copy(wifiTemporarilyLost = false)
            is SenderConnectionPhase.Disconnected -> {
                if (current.reason == DisconnectReason.WIFI_OFF) {
                    SenderConnectionPhase.Disconnected(DisconnectReason.SEARCHING)
                } else {
                    current
                }
            }
            else -> current
        }
        SenderConnectionEvent.UserDisconnected -> {
            SenderConnectionPhase.Disconnected(DisconnectReason.USER_DISCONNECTED)
        }
        SenderConnectionEvent.ManualRetryStarted -> {
            SenderConnectionPhase.Disconnected(DisconnectReason.SEARCHING)
        }
        is SenderConnectionEvent.ManualRetryFailed -> {
            if (current is SenderConnectionPhase.Connected) {
                current
            } else {
                SenderConnectionPhase.Disconnected(
                    reason = if (event.wifiConnected) DisconnectReason.NOT_FOUND else DisconnectReason.WIFI_OFF
                )
            }
        }
        is SenderConnectionEvent.CandidateDiscovered -> {
            if (current is SenderConnectionPhase.Connected ||
                current is SenderConnectionPhase.Reconnecting ||
                (current is SenderConnectionPhase.Disconnected &&
                    current.reason == DisconnectReason.USER_DISCONNECTED)
            ) {
                current
            } else if (event.isReceiverPaired || event.wantsAutoReconnect) {
                SenderConnectionPhase.Connecting(deviceName = event.deviceName)
            } else {
                SenderConnectionPhase.Disconnected(
                    reason = DisconnectReason.SEARCHING,
                    discoveredName = event.deviceName,
                    isReceiverWaitingForReconnect = true
                )
            }
        }
        is SenderConnectionEvent.DiscoveryError -> {
            if (current is SenderConnectionPhase.Disconnected &&
                current.reason != DisconnectReason.USER_DISCONNECTED
            ) {
                SenderConnectionPhase.Disconnected(
                    reason = DisconnectReason.DISCOVERY_ERROR,
                    errorMessage = event.message
                )
            } else {
                current
            }
        }
    }
}
