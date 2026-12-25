// 역할: 앱·PC 송신기·수신 기기·일반 모드 피어 기기가 함께 쓰는 무인증 원격 메시지 형식(실행, 취소, 횟수 변경, 제어 명령 ACK, 관찰 구독, 메모리 정리, 계정 전환, 핑 및 진행 중 작업 스냅샷)과 서비스 타입·하트비트·패킷 프로토콜을 정의합니다.
package com.example.gemgemgen.remote.protocol

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.core.SharedDefaults
import com.example.gemgemgen.remote.domain.RemoteAutomationRequest
import com.example.gemgemgen.wildcard.domain.WildcardSet
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator

sealed interface RemoteProtocolMessage {
    data class RunRequest(
        val senderId: String,
        val request: RemoteAutomationRequest,
        /** true면 송신 연결이 끊겨도 수신 기기가 자동화를 끝까지 계속 실행합니다(PC 송신기용). */
        val detachOnDisconnect: Boolean = false
    ) : RemoteProtocolMessage
    data class CancelRequest(
        val senderId: String,
        val requestId: String
    ) : RemoteProtocolMessage
    data class UpdateRepeatCountRequest(
        val senderId: String,
        val requestId: String,
        val repeatCount: Int
    ) : RemoteProtocolMessage
    data class ActionAck(
        val ok: Boolean = true,
        val message: String = ""
    ) : RemoteProtocolMessage
    data class DisconnectRequest(
        val senderId: String
    ) : RemoteProtocolMessage
    data class DisconnectResult(
        val success: Boolean,
        val message: String = ""
    ) : RemoteProtocolMessage
    data class StateUpdate(
        val requestId: String,
        val state: AutomationRunState,
        val reason: String = "",
        val targetApp: AutomationTargetApp? = null,
        val repeatCount: Int? = null,
        val flowImageCount: Int? = null
    ) : RemoteProtocolMessage
    data class ObserveRequest(
        val senderId: String
    ) : RemoteProtocolMessage
    data class CleanMemoryRequest(
        val senderId: String
    ) : RemoteProtocolMessage
    data class CleanMemoryResult(
        val success: Boolean,
        val message: String = ""
    ) : RemoteProtocolMessage
    data class SwitchAccountRequest(
        val senderId: String,
        val email: String,
        val alias: String
    ) : RemoteProtocolMessage
    data class SwitchAccountResult(
        val success: Boolean,
        val message: String = ""
    ) : RemoteProtocolMessage
    data class PingRequest(
        val senderId: String,
        val reconnect: Boolean = true
    ) : RemoteProtocolMessage
    data class PingResult(
        val receiverId: String,
        val deviceName: String,
        val ready: Boolean = true,
        val activeRequestId: String? = null,
        val activeState: AutomationRunState = AutomationRunState.Idle,
        val activeTargetApp: AutomationTargetApp? = null,
        val activeRepeatCount: Int? = null,
        val activeFlowImageCount: Int? = null
    ) : RemoteProtocolMessage
}

@OptIn(ExperimentalSerializationApi::class)
private val protocolJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    encodeDefaults = true
    explicitNulls = false
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("type")
private sealed interface ProtocolPacketDto {
    fun toDomain(): RemoteProtocolMessage

    @Serializable
    @SerialName("run")
    data class RunReq(
        val senderId: String = "",
        val requestId: String = "",
        val prompt: String = "",
        val repeatCount: String = "",
        val targetApp: String = "",
        val flowImageCount: Int = SharedDefaults.DEFAULT_FLOW_IMAGE_COUNT,
        val wildcards: List<WildcardDto> = emptyList(),
        val detachOnDisconnect: Boolean = false
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.RunRequest(
                senderId = senderId,
                request = RemoteAutomationRequest(
                    requestId = requestId,
                    promptTemplate = prompt,
                    repeatCountText = repeatCount,
                    targetApp = AutomationTargetApp.fromStorageValue(targetApp),
                    flowImageCount = flowImageCount,
                    wildcards = wildcards.map { it.toDomain() }
                ),
                detachOnDisconnect = detachOnDisconnect
            )

        companion object {
            fun from(req: RemoteProtocolMessage.RunRequest): RunReq = RunReq(
                senderId = req.senderId,
                requestId = req.request.requestId,
                prompt = req.request.promptTemplate,
                repeatCount = req.request.repeatCountText,
                targetApp = req.request.targetApp.storageValue,
                flowImageCount = req.request.flowImageCount,
                wildcards = req.request.wildcards.map { WildcardDto.from(it) },
                detachOnDisconnect = req.detachOnDisconnect
            )
        }
    }

    @Serializable
    @SerialName("cancel")
    data class CancelReq(
        val senderId: String = "",
        val requestId: String = ""
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.CancelRequest(
                senderId = senderId,
                requestId = requestId
            )
    }

    @Serializable
    @SerialName("updateRepeatCount")
    data class UpdateRepeatCountReq(
        val senderId: String = "",
        val requestId: String = "",
        val repeatCount: Int
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.UpdateRepeatCountRequest(
                senderId = senderId,
                requestId = requestId,
                repeatCount = repeatCount
            )
    }

    @Serializable
    @SerialName("ack")
    data class AckRes(
        val ok: Boolean = true,
        val message: String = ""
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.ActionAck(
                ok = ok,
                message = message
            )
    }

    @Serializable
    @SerialName("disconnect")
    data class DisconnectReq(
        val senderId: String = ""
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.DisconnectRequest(
                senderId = senderId
            )
    }

    @Serializable
    @SerialName("disconnectResult")
    data class DisconnectRes(
        val success: Boolean = false,
        val message: String = ""
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.DisconnectResult(
                success = success,
                message = message
            )
    }

    @Serializable
    @SerialName("state")
    data class StateUpd(
        val requestId: String = "",
        val state: String = "idle",
        val step: String = "",
        val currentIndex: Int? = null,
        val totalCount: Int? = null,
        val message: String = "",
        val reason: String = "",
        val targetApp: String? = null,
        val repeatCount: Int? = null,
        val flowImageCount: Int? = null
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.StateUpdate(
                requestId = requestId,
                state = decodeRunState(state, step, currentIndex, totalCount, message),
                reason = reason,
                targetApp = targetApp?.let(AutomationTargetApp::fromStorageValue),
                repeatCount = repeatCount,
                flowImageCount = flowImageCount
            )

        companion object {
            fun from(update: RemoteProtocolMessage.StateUpdate): StateUpd {
                val wire = encodeRunState(update.state)
                return StateUpd(
                    requestId = update.requestId,
                    state = wire.state,
                    step = wire.step,
                    currentIndex = wire.currentIndex,
                    totalCount = wire.totalCount,
                    message = wire.message,
                    reason = update.reason,
                    targetApp = update.targetApp?.storageValue,
                    repeatCount = update.repeatCount,
                    flowImageCount = update.flowImageCount
                )
            }
        }
    }

    @Serializable
    @SerialName("observe")
    data class ObserveReq(
        val senderId: String = ""
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.ObserveRequest(senderId = senderId)
    }

    @Serializable
    @SerialName("cleanMemory")
    data class CleanMemReq(
        val senderId: String = ""
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.CleanMemoryRequest(
                senderId = senderId
            )
    }

    @Serializable
    @SerialName("cleanMemoryResult")
    data class CleanMemRes(
        val success: Boolean = false,
        val message: String = ""
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.CleanMemoryResult(
                success = success,
                message = message
            )
    }

    @Serializable
    @SerialName("switchAccount")
    data class SwitchAccReq(
        val senderId: String = "",
        val email: String = "",
        val alias: String = ""
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.SwitchAccountRequest(
                senderId = senderId,
                email = email,
                alias = alias
            )
    }

    @Serializable
    @SerialName("switchAccountResult")
    data class SwitchAccRes(
        val success: Boolean = false,
        val message: String = ""
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.SwitchAccountResult(
                success = success,
                message = message
            )
    }

    @Serializable
    @SerialName("ping")
    data class PingReq(
        val senderId: String = "",
        val reconnect: Boolean = true
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.PingRequest(
                senderId = senderId,
                reconnect = reconnect
            )
    }

    @Serializable
    @SerialName("pingResult")
    data class PingRes(
        val receiverId: String = "",
        val deviceName: String = "",
        val ready: Boolean = true,
        val activeRequestId: String? = null,
        val activeState: String = "idle",
        val activeStep: String = "",
        val activeCurrentIndex: Int? = null,
        val activeTotalCount: Int? = null,
        val activeMessage: String = "",
        val activeTargetApp: String? = null,
        val activeRepeatCount: Int? = null,
        val activeFlowImageCount: Int? = null
    ) : ProtocolPacketDto {
        override fun toDomain(): RemoteProtocolMessage =
            RemoteProtocolMessage.PingResult(
                receiverId = receiverId,
                deviceName = deviceName,
                ready = ready,
                activeRequestId = activeRequestId,
                activeState = decodeRunState(activeState, activeStep, activeCurrentIndex, activeTotalCount, activeMessage),
                activeTargetApp = activeTargetApp?.let(AutomationTargetApp::fromStorageValue),
                activeRepeatCount = activeRepeatCount,
                activeFlowImageCount = activeFlowImageCount
            )
    }

    companion object {
        fun fromDomain(message: RemoteProtocolMessage): ProtocolPacketDto = when (message) {
            is RemoteProtocolMessage.RunRequest -> RunReq.from(message)
            is RemoteProtocolMessage.CancelRequest -> CancelReq(
                senderId = message.senderId,
                requestId = message.requestId
            )
            is RemoteProtocolMessage.UpdateRepeatCountRequest -> UpdateRepeatCountReq(
                senderId = message.senderId,
                requestId = message.requestId,
                repeatCount = message.repeatCount
            )
            is RemoteProtocolMessage.ActionAck -> AckRes(
                ok = message.ok,
                message = message.message
            )
            is RemoteProtocolMessage.DisconnectRequest -> DisconnectReq(
                senderId = message.senderId
            )
            is RemoteProtocolMessage.DisconnectResult -> DisconnectRes(
                success = message.success,
                message = message.message
            )
            is RemoteProtocolMessage.StateUpdate -> StateUpd.from(message)
            is RemoteProtocolMessage.CleanMemoryRequest -> CleanMemReq(
                senderId = message.senderId
            )
            is RemoteProtocolMessage.CleanMemoryResult -> CleanMemRes(
                success = message.success,
                message = message.message
            )
            is RemoteProtocolMessage.SwitchAccountRequest -> SwitchAccReq(
                senderId = message.senderId,
                email = message.email,
                alias = message.alias
            )
            is RemoteProtocolMessage.SwitchAccountResult -> SwitchAccRes(
                success = message.success,
                message = message.message
            )
            is RemoteProtocolMessage.PingRequest -> PingReq(
                senderId = message.senderId,
                reconnect = message.reconnect
            )
            is RemoteProtocolMessage.PingResult -> {
                val wire = encodeRunState(message.activeState)
                PingRes(
                    receiverId = message.receiverId,
                    deviceName = message.deviceName,
                    ready = message.ready,
                    activeRequestId = message.activeRequestId,
                    activeState = wire.state,
                    activeStep = wire.step,
                    activeCurrentIndex = wire.currentIndex,
                    activeTotalCount = wire.totalCount,
                    activeMessage = wire.message,
                    activeTargetApp = message.activeTargetApp?.storageValue,
                    activeRepeatCount = message.activeRepeatCount,
                    activeFlowImageCount = message.activeFlowImageCount
                )
            }
            is RemoteProtocolMessage.ObserveRequest -> ObserveReq(senderId = message.senderId)
        }
    }
}

private data class WireRunState(
    val state: String,
    val step: String = "",
    val currentIndex: Int? = null,
    val totalCount: Int? = null,
    val message: String = ""
)

private fun encodeRunState(runState: AutomationRunState): WireRunState = when (runState) {
    AutomationRunState.Idle -> WireRunState(state = "idle")
    is AutomationRunState.Running -> WireRunState(
        state = "running",
        step = runState.step,
        currentIndex = runState.currentIndex,
        totalCount = runState.totalCount
    )
    AutomationRunState.Success -> WireRunState(state = "success")
    AutomationRunState.Stopped -> WireRunState(state = "stopped")
    is AutomationRunState.Failure -> WireRunState(state = "failure", message = runState.message)
}

private fun decodeRunState(
    state: String,
    step: String,
    currentIndex: Int?,
    totalCount: Int?,
    message: String
): AutomationRunState = when (state) {
    "running" -> AutomationRunState.Running(step = step, currentIndex = currentIndex, totalCount = totalCount)
    "success" -> AutomationRunState.Success
    "stopped" -> AutomationRunState.Stopped
    "failure" -> AutomationRunState.Failure(message)
    else -> AutomationRunState.Idle
}

@Serializable
private data class WildcardDto(
    val token: String = "",
    val fileName: String = "",
    val items: List<String> = emptyList()
) {
    fun toDomain(): WildcardSet = WildcardSet(
        token = token,
        fileName = fileName,
        items = items
    )

    companion object {
        fun from(set: WildcardSet): WildcardDto = WildcardDto(
            token = set.token,
            fileName = set.fileName,
            items = set.items
        )
    }
}

object RemoteAutomationProtocol {
    const val SERVICE_TYPE = "_gemgemgen._tcp."
    const val NORMAL_PEER_SERVICE_TYPE = "_gemgemgen-peer._tcp."
    const val MAX_MESSAGE_CHARS = 1_000_000
    const val SOCKET_TIMEOUT_MS = 10_000
    const val STREAM_SOCKET_TIMEOUT_MS = 30_000
    const val FAST_PROBE_TIMEOUT_MS = 1_500
    const val OBSERVE_HEARTBEAT_INTERVAL_MS = 6_000L
    const val OBSERVE_READ_TIMEOUT_MS = 15_000

    fun encode(message: RemoteProtocolMessage): String {
        val dto = ProtocolPacketDto.fromDomain(message)
        return protocolJson.encodeToString(dto)
    }

    fun decode(text: String): RemoteProtocolMessage? {
        if (text.length > MAX_MESSAGE_CHARS) return null
        return runCatching {
            protocolJson.decodeFromString<ProtocolPacketDto>(text).toDomain()
        }.getOrNull()
    }
}
