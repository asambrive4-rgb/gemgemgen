// 역할: 공통 모듈의 원격 프로토콜(신규 필드·ActionAck·구버전 호환), 수신 기기 이름 일반화 메시지, 이름 축약, 반복 횟수 파서를 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.domain.RepeatCountParser
import com.example.gemgemgen.remote.domain.RemoteAutomationRequest
import com.example.gemgemgen.remote.domain.RemoteExecutionConditions
import com.example.gemgemgen.remote.domain.RemoteExecutionDecision
import com.example.gemgemgen.remote.domain.RemoteStateReason
import com.example.gemgemgen.remote.domain.formatCompactRemoteDeviceName
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedRemoteProtocolTest {
    private fun roundTrip(message: RemoteProtocolMessage) =
        RemoteAutomationProtocol.decode(RemoteAutomationProtocol.encode(message))

    @Test
    fun runRequest_roundTripsDetachFlag() {
        val message = RemoteProtocolMessage.RunRequest(
            senderId = "pc",
            request = RemoteAutomationRequest("r1", "첫 줄\n둘째 줄", "5", AutomationTargetApp.FLOW, flowImageCount = 2),
            detachOnDisconnect = true
        )
        assertEquals(message, roundTrip(message))
    }

    @Test
    fun legacyRunJson_defaultsDetachToFalse() {
        val legacy = """{"type":"run","senderId":"tab","requestId":"r","prompt":"p","repeatCount":"3","targetApp":"gemini","flowImageCount":4}"""
        val decoded = RemoteAutomationProtocol.decode(legacy) as RemoteProtocolMessage.RunRequest
        assertEquals(false, decoded.detachOnDisconnect)
    }

    @Test
    fun stateUpdate_roundTripsReasonAndMetadata() {
        val message = RemoteProtocolMessage.StateUpdate(
            requestId = "r1",
            state = AutomationRunState.Stopped,
            reason = RemoteStateReason.PREEMPTED,
            targetApp = AutomationTargetApp.CHATGPT,
            repeatCount = 7,
            flowImageCount = 3
        )
        assertEquals(message, roundTrip(message))
        val running = RemoteProtocolMessage.StateUpdate("r1", AutomationRunState.Running("전송 중", 2, 7))
        assertEquals(running, roundTrip(running))
    }

    @Test
    fun legacyStateJson_hasNoReason() {
        val legacy = """{"type":"state","requestId":"r","state":"failure","message":"잠김"}"""
        val decoded = RemoteAutomationProtocol.decode(legacy) as RemoteProtocolMessage.StateUpdate
        assertEquals(AutomationRunState.Failure("잠김"), decoded.state)
        assertEquals("", decoded.reason)
        assertNull(decoded.targetApp)
    }

    @Test
    fun actionAck_roundTripsSuccessAndFailure() {
        val success = RemoteProtocolMessage.ActionAck(ok = true)
        val failure = RemoteProtocolMessage.ActionAck(ok = false, message = "요청 없음")
        assertEquals(success, roundTrip(success))
        assertEquals(failure, roundTrip(failure))
    }

    @Test
    fun observeRequest_roundTrips() {
        val message = RemoteProtocolMessage.ObserveRequest(senderId = "pc")
        assertEquals(message, roundTrip(message))
    }

    @Test
    fun pingResult_roundTripsActiveSnapshot() {
        val message = RemoteProtocolMessage.PingResult(
            receiverId = "phone",
            deviceName = "GemGemGen Galaxy S25 FE",
            ready = true,
            activeRequestId = "r1",
            activeState = AutomationRunState.Running("전송 중", 3, 10),
            activeTargetApp = AutomationTargetApp.GEMINI,
            activeRepeatCount = 10,
            activeFlowImageCount = 4
        )
        assertEquals(message, roundTrip(message))
        val legacy = """{"type":"pingResult","receiverId":"p","deviceName":"n","ready":true}"""
        val decoded = RemoteAutomationProtocol.decode(legacy) as RemoteProtocolMessage.PingResult
        assertEquals(AutomationRunState.Idle, decoded.activeState)
        assertNull(decoded.activeRequestId)
    }

    @Test
    fun decide_usesReceiverNameInMessages() {
        val locked = ready().copy(isDeviceLocked = true)
        assertEquals(
            RemoteExecutionDecision.Rejected("수신 기기의 화면이 꺼져 있거나 잠겨 있습니다."),
            locked.decide()
        )
        assertEquals(
            RemoteExecutionDecision.Rejected("S25 FE의 화면이 꺼져 있거나 잠겨 있습니다."),
            locked.decide(receiverName = "S25 FE")
        )
        assertEquals(
            RemoteExecutionDecision.Rejected("S25 FE가 Wi-Fi에 연결되어 있지 않습니다."),
            ready().copy(isWifiConnected = false).decide(receiverName = "S25 FE")
        )
        assertEquals(
            RemoteExecutionDecision.Rejected("스마트폰이 Wi-Fi에 연결되어 있지 않습니다."),
            ready().copy(isWifiConnected = false).decide(receiverName = "스마트폰")
        )
        assertEquals(RemoteExecutionDecision.Allowed, ready().copy(isAutomationBusy = true).decide())
    }

    @Test
    fun formatCompactName_stripsPrefixes() {
        assertEquals("S25 FE", formatCompactRemoteDeviceName("GemGemGen Galaxy S25 FE"))
        assertEquals("연결됨", formatCompactRemoteDeviceName("GemGemGen"))
        assertEquals("수신 기기", formatCompactRemoteDeviceName("GemGemGen", fallback = "수신 기기"))
    }

    @Test
    fun repeatCountParser_clampsAndDefaults() {
        assertEquals(10, RepeatCountParser.parse(""))
        assertEquals(999, RepeatCountParser.parse("5000"))
        assertEquals(1, RepeatCountParser.parse("0"))
        assertEquals(12, RepeatCountParser.parse("1a2"))
    }

    private fun ready() = RemoteExecutionConditions(
        isWifiConnected = true,
        isScreenInteractive = true,
        isDeviceLocked = false,
        isTargetAppInstalled = true,
        isAccessibilityServiceEnabled = true,
        hasWriteSecureSettingsPermission = true,
        isWildcardDirectoryAccessible = true,
        hasOverlayPermission = true,
        isAutomationBusy = false
    )
}
