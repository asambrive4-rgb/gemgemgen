// 역할: 일반 모드 피어 기기로 수신된 원격 Gemini 계정 전환 명령의 수락·거절 조건을 판별하는 도메인 정책입니다.
package com.example.gemgemgen.remote.domain

data class NormalPeerReceiverConditions(
    val isNormalMode: Boolean,
    val isLocalAutomationRunning: Boolean,
    val isAccessibilityBusy: Boolean,
    val isScreenInteractive: Boolean,
    val isDeviceLocked: Boolean,
    val isGeminiInstalled: Boolean,
    val isAccessibilityServiceEnabled: Boolean
)

sealed interface NormalPeerSwitchDecision {
    data object Allowed : NormalPeerSwitchDecision
    data class Rejected(val message: String) : NormalPeerSwitchDecision
}

object NormalPeerSwitchPolicy {
    fun decide(conditions: NormalPeerReceiverConditions): NormalPeerSwitchDecision = when {
        !conditions.isNormalMode ->
            NormalPeerSwitchDecision.Rejected("상대 기기가 일반 모드가 아닙니다.")
        conditions.isLocalAutomationRunning ->
            NormalPeerSwitchDecision.Rejected("상대 기기에서 자동화가 실행 중입니다.")
        conditions.isAccessibilityBusy ->
            NormalPeerSwitchDecision.Rejected("상대 기기에서 다른 작업이 실행 중입니다.")
        !conditions.isScreenInteractive || conditions.isDeviceLocked ->
            NormalPeerSwitchDecision.Rejected("상대 기기의 화면이 꺼져 있거나 잠겨 있습니다.")
        !conditions.isGeminiInstalled ->
            NormalPeerSwitchDecision.Rejected("상대 기기에 Gemini 앱이 설치되어 있지 않습니다.")
        !conditions.isAccessibilityServiceEnabled ->
            NormalPeerSwitchDecision.Rejected("상대 기기의 접근성 서비스가 꺼져 있습니다.")
        else -> NormalPeerSwitchDecision.Allowed
    }
}
