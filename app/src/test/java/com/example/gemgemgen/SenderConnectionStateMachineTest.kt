// 역할: 송신 연결 상태 머신(8초 유예 무깜빡임 복구, Wi-Fi 순간 끊김 흡수, mDNS 덮어쓰기 차단 및 수동 해제/재시도 전이)을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.remote.domain.ConnectedEndpointInfo
import com.example.gemgemgen.remote.domain.DEFAULT_GRACE_PERIOD_MS
import com.example.gemgemgen.remote.domain.DisconnectReason
import com.example.gemgemgen.remote.domain.SenderConnectionEvent
import com.example.gemgemgen.remote.domain.SenderConnectionPhase
import com.example.gemgemgen.remote.domain.SenderConnectionStateMachine
import com.example.gemgemgen.remote.domain.toUiProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderConnectionStateMachineTest {
    private val sampleEndpoint = ConnectedEndpointInfo(
        receiverId = "phone-1",
        host = "192.168.0.50",
        port = 18423
    )

    @Test
    fun sessionDropped_staysPairedDuringGrace_andRecoversWithoutFlicker() {
        val sm = SenderConnectionStateMachine(gracePeriodMs = DEFAULT_GRACE_PERIOD_MS)
        sm.onEvent(SenderConnectionEvent.SessionEstablished(sampleEndpoint, "S25 FE"))
        assertTrue(sm.phase.toUiProjection().isPaired)

        val droppedPhase = sm.onEvent(SenderConnectionEvent.SessionDropped(nowMs = 1_000L))
        assertTrue(droppedPhase is SenderConnectionPhase.Reconnecting)
        assertTrue(droppedPhase.toUiProjection().isPaired)
        assertEquals("S25 FE 연결됨", droppedPhase.toUiProjection().connectionMessage)
        assertEquals(3_000L, sm.remainingGraceMs(nowMs = 6_000L))

        val recovered = sm.onEvent(SenderConnectionEvent.SessionHeartbeat(sampleEndpoint, "S25 FE"))
        assertTrue(recovered is SenderConnectionPhase.Connected)
        assertTrue(recovered.toUiProjection().isPaired)
        assertEquals("S25 FE 연결됨", recovered.toUiProjection().connectionMessage)
    }

    @Test
    fun sessionDropped_transitionsToNotFoundAfterGraceExpires() {
        val sm = SenderConnectionStateMachine(gracePeriodMs = 8_000L)
        sm.onEvent(SenderConnectionEvent.SessionEstablished(sampleEndpoint, "S25 FE"))
        sm.onEvent(SenderConnectionEvent.SessionDropped(nowMs = 10_000L))

        val beforeExpiry = sm.onEvent(SenderConnectionEvent.GraceTick(nowMs = 17_999L, wifiConnected = true))
        assertTrue(beforeExpiry is SenderConnectionPhase.Reconnecting)
        assertTrue(beforeExpiry.toUiProjection().isPaired)

        val afterExpiry = sm.onEvent(SenderConnectionEvent.GraceTick(nowMs = 18_000L, wifiConnected = true))
        assertEquals(SenderConnectionPhase.Disconnected(DisconnectReason.NOT_FOUND), afterExpiry)
        assertFalse(afterExpiry.toUiProjection().isPaired)
        assertEquals("S25 FE를 찾지 못했습니다. 수신 모드와 Wi-Fi를 확인해주세요.", afterExpiry.toUiProjection().connectionMessage)
    }

    @Test
    fun wifiLostWhileConnected_keepsPairedDuringGrace_andRecoversWhenWifiReturns() {
        val sm = SenderConnectionStateMachine(gracePeriodMs = 8_000L)
        sm.onEvent(SenderConnectionEvent.SessionEstablished(sampleEndpoint, "S25 FE"))

        val wifiLost = sm.onEvent(SenderConnectionEvent.WifiLost(nowMs = 5_000L))
        assertTrue(wifiLost is SenderConnectionPhase.Reconnecting)
        assertTrue((wifiLost as SenderConnectionPhase.Reconnecting).wifiTemporarilyLost)
        assertTrue(wifiLost.toUiProjection().isPaired)

        // Wi-Fi 재연결 시 타이머 없이 복구 진행 가능하며 UI는 단 한 번도 false로 떨어지지 않음
        val wifiBack = sm.onEvent(SenderConnectionEvent.WifiAvailable)
        assertTrue(wifiBack is SenderConnectionPhase.Reconnecting)
        assertFalse((wifiBack as SenderConnectionPhase.Reconnecting).wifiTemporarilyLost)
        assertTrue(wifiBack.toUiProjection().isPaired)

        val established = sm.onEvent(SenderConnectionEvent.SessionEstablished(sampleEndpoint, "S25 FE"))
        assertTrue(established is SenderConnectionPhase.Connected)
        assertTrue(established.toUiProjection().isPaired)
    }

    @Test
    fun wifiLost_transitionsToWifiOffAfterGraceExpires() {
        val sm = SenderConnectionStateMachine(gracePeriodMs = 8_000L)
        sm.onEvent(SenderConnectionEvent.SessionEstablished(sampleEndpoint, "S25 FE"))
        sm.onEvent(SenderConnectionEvent.WifiLost(nowMs = 1_000L))

        val afterExpiry = sm.onEvent(SenderConnectionEvent.GraceTick(nowMs = 9_000L, wifiConnected = false))
        assertEquals(SenderConnectionPhase.Disconnected(DisconnectReason.WIFI_OFF), afterExpiry)
        assertFalse(afterExpiry.toUiProjection().isPaired)
        assertEquals("Wi-Fi에 연결되어 있지 않습니다.", afterExpiry.toUiProjection().connectionMessage)
    }

    @Test
    fun candidateDiscoveredAndDiscoveryError_areIgnoredWhileConnectedOrReconnecting() {
        val sm = SenderConnectionStateMachine(gracePeriodMs = 8_000L)
        val connected = sm.onEvent(SenderConnectionEvent.SessionEstablished(sampleEndpoint, "S25 FE"))

        assertEquals(
            connected,
            sm.onEvent(SenderConnectionEvent.CandidateDiscovered("Other", isReceiverPaired = false, wantsAutoReconnect = false))
        )
        assertEquals(connected, sm.onEvent(SenderConnectionEvent.DiscoveryError("mDNS error")))

        val reconnecting = sm.onEvent(SenderConnectionEvent.SessionDropped(nowMs = 2_000L))
        assertEquals(
            reconnecting,
            sm.onEvent(SenderConnectionEvent.CandidateDiscovered("S25 FE", isReceiverPaired = false, wantsAutoReconnect = false))
        )
        assertEquals(reconnecting, sm.onEvent(SenderConnectionEvent.DiscoveryError("mDNS error")))
    }

    @Test
    fun userDisconnectAndManualRetry_transitionImmediately() {
        val sm = SenderConnectionStateMachine(gracePeriodMs = 8_000L)
        sm.onEvent(SenderConnectionEvent.SessionEstablished(sampleEndpoint, "S25 FE"))

        val disconnected = sm.onEvent(SenderConnectionEvent.UserDisconnected)
        assertEquals(SenderConnectionPhase.Disconnected(DisconnectReason.USER_DISCONNECTED), disconnected)
        assertFalse(disconnected.toUiProjection().isPaired)
        assertEquals("원격 연결을 끊었습니다.", disconnected.toUiProjection().connectionMessage)

        // 사용자 해제 상태에서는 백그라운드 하트비트나 발견 이벤트로 자동 복귀하지 않음
        assertEquals(disconnected, sm.onEvent(SenderConnectionEvent.SessionHeartbeat(sampleEndpoint, "S25 FE")))
        assertEquals(
            disconnected,
            sm.onEvent(SenderConnectionEvent.CandidateDiscovered("S25 FE", isReceiverPaired = true, wantsAutoReconnect = true))
        )

        val retrying = sm.onEvent(SenderConnectionEvent.ManualRetryStarted)
        assertEquals(SenderConnectionPhase.Disconnected(DisconnectReason.SEARCHING), retrying)
        assertEquals("S25 FE를 찾는 중...", retrying.toUiProjection().connectionMessage)

        val failed = sm.onEvent(SenderConnectionEvent.ManualRetryFailed(wifiConnected = true))
        assertEquals(SenderConnectionPhase.Disconnected(DisconnectReason.NOT_FOUND), failed)
    }
}
