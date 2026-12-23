// 역할: 원격 제어 요청 데이터, 연결 상태 모델(일반 모드 피어 연결 상태 포함), 수신 기기 이름 표시 규칙 및 수신 기기 실행 인가 정책(기기 이름 일반화 포함)을 정의합니다.
package com.example.gemgemgen.remote.domain

import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.core.SharedDefaults
import com.example.gemgemgen.wildcard.domain.WildcardSet

data class RemoteAutomationRequest(
    val requestId: String,
    val promptTemplate: String,
    val repeatCountText: String,
    val targetApp: AutomationTargetApp,
    val flowImageCount: Int = SharedDefaults.DEFAULT_FLOW_IMAGE_COUNT,
    val wildcards: List<WildcardSet> = emptyList()
)

data class RemoteAutomationStatus(
    val mode: AutomationMode = AutomationMode.NORMAL,
    val isReceiverRunning: Boolean = false,
    val discoveredDeviceName: String = "",
    val isPaired: Boolean = false,
    val connectionMessage: String = "",
    val message: String = "",
    val automationState: AutomationRunState = AutomationRunState.Idle,
    val receiverEndpointAddress: String = "",
    val isNormalPeerConnected: Boolean = false,
    val normalPeerDeviceName: String = ""
) {
    val canSend: Boolean
        get() = mode == AutomationMode.SENDER &&
            discoveredDeviceName.isNotBlank() &&
            isPaired

    val canSwitchNormalPeerAccount: Boolean
        get() = mode == AutomationMode.NORMAL && isNormalPeerConnected
}

/** 상태 업데이트에 실려 가는 종료 사유 표식(선점/취소). */
object RemoteStateReason {
    const val PREEMPTED = "preempted"
    const val CANCELED = "canceled"
}

const val DEFAULT_RECEIVER_LABEL = "수신 기기"

fun formatCompactRemoteDeviceName(rawName: String, fallback: String = "연결됨"): String {
    var name = rawName.trim()
    if (name.equals("GemGemGen", ignoreCase = true)) {
        return fallback
    }
    if (name.startsWith("GemGemGen ", ignoreCase = true)) {
        name = name.substring("GemGemGen ".length).trimStart()
    }
    if (name.startsWith("Galaxy ", ignoreCase = true)) {
        val withoutGalaxy = name.substring("Galaxy ".length).trimStart()
        if (withoutGalaxy.isNotBlank()) {
            name = withoutGalaxy
        }
    }
    return name.ifBlank { fallback }
}

/** 한글 받침 유무에 따라 '이/가' 주격 조사를 붙입니다(한글이 아니면 '가'). */
internal fun withSubjectParticle(label: String): String {
    val last = label.lastOrNull() ?: return label
    val hasFinalConsonant = last in '\uAC00'..'\uD7A3' && (last.code - 0xAC00) % 28 != 0
    return label + if (hasFinalConsonant) "이" else "가"
}

data class RemoteExecutionConditions(
    val isWifiConnected: Boolean,
    val isScreenInteractive: Boolean,
    val isDeviceLocked: Boolean,
    val isTargetAppInstalled: Boolean,
    val isAccessibilityServiceEnabled: Boolean,
    val hasWriteSecureSettingsPermission: Boolean,
    val isWildcardDirectoryAccessible: Boolean,
    val hasOverlayPermission: Boolean,
    val isAutomationBusy: Boolean
) {
    fun decide(
        requiresWildcardDirectory: Boolean = true,
        receiverName: String = DEFAULT_RECEIVER_LABEL
    ): RemoteExecutionDecision {
        val label = receiverName.trim().ifBlank { DEFAULT_RECEIVER_LABEL }
        return when {
            !isWifiConnected -> RemoteExecutionDecision.Rejected("${withSubjectParticle(label)} Wi-Fi에 연결되어 있지 않습니다.")
            !isScreenInteractive || isDeviceLocked ->
                RemoteExecutionDecision.Rejected("${label}의 화면이 꺼져 있거나 잠겨 있습니다.")
            !isTargetAppInstalled -> RemoteExecutionDecision.Rejected("${label}에 대상 앱이 설치되어 있지 않습니다.")
            !isAccessibilityServiceEnabled ->
                RemoteExecutionDecision.Rejected("${label}의 접근성 서비스를 먼저 켜주세요.")
            !hasWriteSecureSettingsPermission ->
                RemoteExecutionDecision.Rejected("${label}에 입력기 변경 권한이 없습니다.")
            requiresWildcardDirectory && !isWildcardDirectoryAccessible ->
                RemoteExecutionDecision.Rejected("${label}의 wildcard 폴더에 접근할 수 없습니다.")
            !hasOverlayPermission ->
                RemoteExecutionDecision.Rejected("${label}의 다른 앱 위에 표시 권한을 먼저 허용해주세요.")
            else -> RemoteExecutionDecision.Allowed
        }
    }
}

sealed interface RemoteExecutionDecision {
    data object Allowed : RemoteExecutionDecision
    data class Rejected(val message: String) : RemoteExecutionDecision
}
