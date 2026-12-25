// 역할: 에디터 헤더용 컴팩트 자동화 모드(일반/송신/수신) 3단 토글과 수신 모드 하단 고정 상태·PC 수동 연결용 수신 주소·원터치 새로고침 바를 표시합니다.
package com.example.gemgemgen.remote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.core.SharedDefaults
import com.example.gemgemgen.remote.domain.RemoteAutomationStatus
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuButton
import com.example.gemgemgen.ui.theme.NeuCard
import com.example.gemgemgen.ui.theme.NeuInsetBed

/**
 * 프롬프트 에디터 헤더의 대상 앱 선택 칩 우측에 작게 배치되는 3단 세그먼트 캡슐 토글 ([일반 | 송신 | 수신]).
 */
@Composable
fun CompactAutomationModeToggle(
    selectedMode: AutomationMode,
    enabled: Boolean,
    onModeSelected: (AutomationMode) -> Unit,
    modifier: Modifier = Modifier,
    onReselectActiveMode: ((AutomationMode) -> Unit)? = null
) {
    val containerShape = RoundedCornerShape(10.dp)
    val pillShape = RoundedCornerShape(8.dp)
    val haptic = LocalHapticFeedback.current

    NeuInsetBed(
        modifier = modifier
            .height(38.dp)
            .semantics {
                contentDescription = "자동화 동작 모드 선택: 현재 ${modeDisplayLabel(selectedMode)}"
            },
        shape = containerShape,
        backgroundColor = AppTheme.colors.insetBed
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            AutomationMode.entries.forEach { mode ->
                val isSelected = mode == selectedMode
                val label = modeDisplayLabel(mode)
                Box(
                    modifier = Modifier
                        .size(width = 40.dp, height = 32.dp)
                        .then(
                            if (isSelected) {
                                Modifier.shadow(
                                    elevation = 2.dp,
                                    shape = pillShape,
                                    ambientColor = AppTheme.colors.primary.copy(alpha = 0.35f),
                                    spotColor = AppTheme.colors.primary.copy(alpha = 0.25f)
                                )
                            } else {
                                Modifier
                            }
                        )
                        .clip(pillShape)
                        .background(
                            if (isSelected) AppTheme.colors.primary else Color.Transparent
                        )
                        .clickable(enabled = enabled) {
                            if (mode != selectedMode) {
                                onModeSelected(mode)
                            } else if (mode != AutomationMode.NORMAL && onReselectActiveMode != null) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onReselectActiveMode(mode)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = when {
                            isSelected -> AppTheme.colors.onPrimary
                            enabled -> AppTheme.colors.textSecondary
                            else -> AppTheme.colors.textSecondary.copy(alpha = 0.5f)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

private fun modeDisplayLabel(mode: AutomationMode): String = when (mode) {
    AutomationMode.NORMAL -> "일반"
    AutomationMode.SENDER -> "송신"
    AutomationMode.RECEIVER -> "수신"
}

/**
 * 수신 모드일 때 시작 바 대신 화면 하단에 고정 표시되는 수신 대기/연결 상태 및 원터치 새로고침 카드.
 */
@Composable
fun AutomationReceiverBottomBar(
    status: RemoteAutomationStatus,
    modifier: Modifier = Modifier,
    isRetryingRemote: Boolean = false,
    onRetryRemoteConnection: () -> Unit = {}
) {
    val message = resolveConnectionText(AutomationMode.RECEIVER, status)
    val haptic = LocalHapticFeedback.current
    val isConnected = status.isPaired && status.isReceiverRunning
    val isErrorState = !status.isPaired && (
        status.message.contains("끊") ||
            status.message.contains("실패") ||
            status.message.contains("중단") ||
            status.message.contains("연결되어 있지") ||
            status.message.contains("알리지 못")
        )
    val dotColor = when {
        isConnected -> AppTheme.colors.accent
        isErrorState -> AppTheme.colors.error
        else -> AppTheme.colors.cardBorder
    }

    NeuCard(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer(),
        shape = RoundedCornerShape(18.dp),
        elevation = 5.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Surface(
                    modifier = Modifier.size(8.dp),
                    shape = RoundedCornerShape(50),
                    color = dotColor
                ) {}

                val endpointLabel = receiverEndpointLabel(status)
                if (endpointLabel.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = AppTheme.colors.insetBed
                    ) {
                        Text(
                            text = endpointLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            color = AppTheme.colors.textPrimary,
                            modifier = Modifier
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                .semantics { contentDescription = "PC 수동 연결 주소 $endpointLabel" }
                        )
                    }
                }
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = AppTheme.colors.textSecondary
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            NeuButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onRetryRemoteConnection()
                },
                enabled = !isRetryingRemote,
                isPrimary = false,
                elevation = 0.dp,
                containerColor = AppTheme.colors.primary.copy(alpha = 0.14f),
                contentColor = AppTheme.colors.primary,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier
                    .height(38.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = "수신 연결 새로고침"
                    }
            ) {
                if (isRetryingRemote) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = AppTheme.colors.primary
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "연결 중",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "새로고침",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

internal fun resolveConnectionText(
    selectedMode: AutomationMode,
    status: RemoteAutomationStatus
): String {
    if (selectedMode == AutomationMode.NORMAL) return ""
    if (selectedMode == AutomationMode.SENDER && status.automationState is AutomationRunState.Running) return ""

    return when (selectedMode) {
        AutomationMode.SENDER -> status.connectionMessage
        AutomationMode.RECEIVER -> status.message
        AutomationMode.NORMAL -> ""
    }.ifBlank {
        if (selectedMode == AutomationMode.SENDER) {
            "S25 FE를 찾는 중입니다."
        } else {
            "수신 대기를 시작하는 중입니다."
        }
    }
}

/** PC 수동 연결용 수신 주소 라벨. 기본 포트면 IP만, 다른 포트면 IP:포트로 표시합니다. */
internal fun receiverEndpointLabel(status: RemoteAutomationStatus): String {
    val address = status.receiverEndpointAddress.trim()
    if (!status.isReceiverRunning || address.isBlank()) return ""
    return address.removeSuffix(":${SharedDefaults.DEFAULT_RECEIVER_PORT}")
}
