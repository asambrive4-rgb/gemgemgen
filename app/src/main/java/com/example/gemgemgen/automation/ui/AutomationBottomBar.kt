// 역할: 자동화 화면 하단에 고정되어 시작·중지·원격 실행과 실행 중 다음 시작 예약 칩을 제어하고 송신 모드 원터치 연결·새로고침 알약 또는 최신 실행·유지보수 상태를 단일 행으로 표시하는 무테두리 플로팅 액션 독 UI를 제공합니다.
package com.example.gemgemgen.automation.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.remote.domain.formatCompactRemoteDeviceName
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuButton
import com.example.gemgemgen.ui.theme.NeuCard

@Composable
internal fun AutomationBottomBar(
    repeatCountText: String,
    onRepeatCountChange: (String) -> Unit,
    onRunMvp: () -> Unit,
    onCancelAutomation: () -> Unit,
    canRun: Boolean,
    isRunning: Boolean,
    automationState: AutomationRunState,
    isRemoteSendMode: Boolean = false,
    isRemoteConnected: Boolean = false,
    remoteDeviceName: String = "",
    isRetryingRemote: Boolean = false,
    onRetryRemoteConnection: () -> Unit = {},
    hasPreStartMemoryCleanup: Boolean = false,
    isStartScheduled: Boolean = false,
    hasScheduledStartMemoryCleanup: Boolean = false,
    onToggleStartSchedule: () -> Unit = {},
    footerStatus: FooterStatusInfo? = null,
    modifier: Modifier = Modifier
) {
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
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            AutomationRunButton(
                canRun = canRun,
                isRunning = isRunning,
                onRunMvp = onRunMvp,
                onCancelAutomation = onCancelAutomation,
                isRemoteSendMode = isRemoteSendMode,
                hasPreStartMemoryCleanup = hasPreStartMemoryCleanup
            )

            Spacer(modifier = Modifier.width(8.dp))

            RepeatCountStepper(
                repeatCountText = repeatCountText,
                onRepeatCountChange = onRepeatCountChange
            )

            Spacer(modifier = Modifier.width(8.dp))

            val isTerminalCompletionState = automationState is AutomationRunState.Success ||
                automationState is AutomationRunState.Stopped
            val showRemoteReconnectPill = isRemoteSendMode &&
                !isRunning &&
                (!isTerminalCompletionState || !isRemoteConnected) &&
                (automationState is AutomationRunState.Failure || footerStatus?.isRemoteConnectionStatus == true)

            if (showRemoteReconnectPill) {
                RemoteConnectionActionPill(
                    isConnected = isRemoteConnected,
                    remoteDeviceName = remoteDeviceName,
                    isRetrying = isRetryingRemote,
                    failureMessage = (automationState as? AutomationRunState.Failure)?.message,
                    onClick = onRetryRemoteConnection,
                    modifier = Modifier.weight(1f)
                )
            } else {
                AutomationStatusSection(
                    automationState = automationState,
                    footerStatus = footerStatus,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 4.dp)
                )
                if (isRunning) {
                    Spacer(modifier = Modifier.width(6.dp))
                    AutomationScheduleStartChip(
                        isScheduled = isStartScheduled,
                        hasPreStartMemoryCleanup = hasScheduledStartMemoryCleanup,
                        onClick = onToggleStartSchedule
                    )
                }
            }
        }
    }
}

@Composable
private fun RemoteConnectionActionPill(
    isConnected: Boolean,
    remoteDeviceName: String,
    isRetrying: Boolean,
    failureMessage: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val isFailure = failureMessage != null && !isRetrying
    val containerColor = when {
        isRetrying -> AppTheme.colors.primary.copy(alpha = 0.14f)
        isFailure -> AppTheme.colors.error.copy(alpha = 0.12f)
        isConnected -> AppTheme.colors.insetBed
        else -> AppTheme.colors.primary.copy(alpha = 0.14f)
    }
    val contentColor = when {
        isRetrying -> AppTheme.colors.primary
        isFailure -> AppTheme.colors.error
        isConnected -> AppTheme.colors.textPrimary
        else -> AppTheme.colors.primary
    }
    val description = when {
        isRetrying -> "수신 기기 연결 중"
        isFailure -> "원격 오류: $failureMessage. 탭하여 재연결"
        isConnected -> "${formatCompactRemoteDeviceName(remoteDeviceName)} 연결됨. 탭하여 연결 새로고침"
        else -> "수신 기기 재연결"
    }

    NeuButton(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        enabled = !isRetrying,
        isPrimary = false,
        elevation = 0.dp,
        containerColor = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(13.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        modifier = modifier
            .height(42.dp)
            .semantics {
                role = Role.Button
                contentDescription = description
            }
    ) {
        when {
            isRetrying -> {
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
                    maxLines = 1,
                    softWrap = false
                )
            }
            isFailure -> {
                Surface(
                    modifier = Modifier.size(7.dp),
                    shape = RoundedCornerShape(50),
                    color = AppTheme.colors.error
                ) {}
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = failureMessage.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    tint = AppTheme.colors.error,
                    modifier = Modifier.size(15.dp)
                )
            }
            isConnected -> {
                Surface(
                    modifier = Modifier.size(8.dp),
                    shape = RoundedCornerShape(50),
                    color = AppTheme.colors.accent
                ) {}
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = formatCompactRemoteDeviceName(remoteDeviceName),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    tint = AppTheme.colors.textSecondary,
                    modifier = Modifier.size(15.dp)
                )
            }
            else -> {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    tint = AppTheme.colors.primary,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "재연결",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun AutomationStatusSection(
    automationState: AutomationRunState,
    footerStatus: FooterStatusInfo? = null,
    modifier: Modifier = Modifier
) {
    val isRunning = automationState is AutomationRunState.Running
    val isAutomationFailure = automationState is AutomationRunState.Failure
    val isTerminalCompletionState = automationState is AutomationRunState.Success ||
        automationState is AutomationRunState.Stopped
    val effectiveFooterStatus = footerStatus?.takeUnless {
        isTerminalCompletionState && it.isRemoteConnectionStatus
    }

    val (displayText, isError, dotColor) = when {
        isRunning -> Triple(
            AutomationUiText.statusText(automationState),
            false,
            AppTheme.colors.primary
        )
        isAutomationFailure -> Triple(
            AutomationUiText.statusText(automationState),
            true,
            MaterialTheme.colorScheme.error
        )
        effectiveFooterStatus != null -> Triple(
            effectiveFooterStatus.text,
            effectiveFooterStatus.isError,
            if (effectiveFooterStatus.isError) MaterialTheme.colorScheme.error else AppTheme.colors.primary
        )
        else -> Triple(
            AutomationUiText.statusText(automationState),
            false,
            when (automationState) {
                is AutomationRunState.Success -> AppTheme.colors.primary
                else -> AppTheme.colors.cardBorder
            }
        )
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.graphicsLayer()
    ) {
        Surface(
            modifier = Modifier.size(8.dp),
            shape = RoundedCornerShape(50),
            color = dotColor
        ) {}

        if (isRunning) {
            val currentIndex = automationState.currentIndex
            val totalCount = automationState.totalCount
            if (currentIndex != null && totalCount != null) {
                ProgressBadge(
                    currentIndex = currentIndex,
                    totalCount = totalCount
                )
            }
        }

        Text(
            text = displayText,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            color = if (isError) {
                MaterialTheme.colorScheme.error
            } else {
                AppTheme.colors.textSecondary
            },
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}

@Composable
internal fun AutomationProgressBadge(
    text: String,
    modifier: Modifier = Modifier
) {
    Surface(
        color = AppTheme.colors.primary.copy(alpha = 0.14f),
        contentColor = AppTheme.colors.primary,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun ProgressBadge(
    currentIndex: Int,
    totalCount: Int,
    modifier: Modifier = Modifier
) {
    AutomationProgressBadge(
        text = "[$currentIndex/$totalCount]",
        modifier = modifier
    )
}

@Composable
internal fun AutomationRunButton(
    canRun: Boolean,
    isRunning: Boolean,
    onRunMvp: () -> Unit,
    onCancelAutomation: () -> Unit,
    isRemoteSendMode: Boolean = false,
    hasPreStartMemoryCleanup: Boolean = false,
    modifier: Modifier = Modifier
) {
    val buttonShape = RoundedCornerShape(13.dp)
    val buttonModifier = modifier
        .width(88.dp)
        .height(42.dp)

    if (!isRunning) {
        NeuButton(
            onClick = onRunMvp,
            enabled = canRun,
            isPrimary = true,
            elevation = 3.dp,
            shape = buttonShape,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            modifier = buttonModifier
        ) {
            if (isRemoteSendMode) {
                Icon(
                    imageVector = Icons.Default.Wifi,
                    contentDescription = "Wi-Fi 송신",
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
            } else {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "시작",
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(2.dp))
            }
            Text(
                text = "시작",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
            if (hasPreStartMemoryCleanup) {
                Spacer(modifier = Modifier.width(3.dp))
                Icon(
                    imageVector = Icons.Default.CleaningServices,
                    contentDescription = "시작 전 메모리 정리 예정",
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    } else {
        NeuButton(
            onClick = onCancelAutomation,
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
            elevation = 3.dp,
            shape = buttonShape,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            modifier = buttonModifier
        ) {
            Icon(
                imageVector = Icons.Default.Stop,
                contentDescription = "중지",
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = "중지",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun AutomationScheduleStartChip(
    isScheduled: Boolean,
    hasPreStartMemoryCleanup: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val containerColor = if (isScheduled) {
        AppTheme.colors.scheduledStart
    } else {
        AppTheme.colors.insetBed.copy(alpha = 0.65f)
    }
    val contentColor = if (isScheduled) {
        AppTheme.colors.onScheduledStart
    } else {
        AppTheme.colors.textSecondary.copy(alpha = 0.62f)
    }
    val description = when {
        isScheduled && hasPreStartMemoryCleanup -> "다음 시작 예약됨, 시작 전 메모리 정리 예정. 탭하여 예약 취소"
        isScheduled -> "다음 시작 예약됨. 탭하여 예약 취소"
        hasPreStartMemoryCleanup -> "완료 후 다음 시작 예약, 시작 전 메모리 정리 예정"
        else -> "완료 후 다음 시작 예약"
    }

    NeuButton(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        isPrimary = false,
        elevation = if (isScheduled) 2.dp else 0.dp,
        containerColor = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
        modifier = modifier
            .height(34.dp)
            .semantics {
                role = Role.Button
                contentDescription = description
            }
    ) {
        Text(
            text = "예약",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (isScheduled) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false
        )
        if (hasPreStartMemoryCleanup) {
            Spacer(modifier = Modifier.width(3.dp))
            Icon(
                imageVector = Icons.Default.CleaningServices,
                contentDescription = null,
                modifier = Modifier.size(13.dp)
            )
        }
    }
}
