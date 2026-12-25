// 역할: 메인 요약 바의 추천 띠 탭 시 추천 계정의 소속 그룹·5시간/주간 사용률·초기화 시각·로그인/오류/캐시 상태와 전환·예약 불가 사유를 확인하고, 송신 모드에서는 [전환]·[예약]을, 일반 모드에서는 [취소]·[전환]을 실행하는 확인 팝업을 제공합니다.
package com.example.gemgemgen.usage.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.core.brand.GeminiGradientLogo
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuButton
import com.example.gemgemgen.ui.theme.NeuInsetBed
import com.example.gemgemgen.ui.theme.NeuModalDialogFrame
import com.example.gemgemgen.usage.domain.GeminiAccountUsageEntry
import com.example.gemgemgen.usage.domain.GeminiUsageParser
import com.example.gemgemgen.usage.domain.GeminiUsageState
import com.example.gemgemgen.usage.domain.GeminiUsageWarningLevel
import kotlinx.coroutines.delay

/**
 * 추천 전환 캡슐 탭 시 즉시 전환을 방지하고, 전환 대상 계정의 상태와 불가 사유를 명확히 보여준 뒤
 * 확인 버튼을 눌렀을 때만 계정 전환을 수행하는 모달 다이얼로그.
 */
@Composable
fun RecommendedSwitchConfirmDialog(
    entry: GeminiAccountUsageEntry,
    automationMode: AutomationMode,
    isFallbackOtherGroup: Boolean,
    canSwitch: Boolean,
    isSwitching: Boolean,
    unavailableReason: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    reserveUnavailableReason: String? = null,
    onReserve: (() -> Unit)? = null
) {
    var nowMillis by remember(entry.profile.id) {
        mutableLongStateOf(System.currentTimeMillis())
    }
    LaunchedEffect(entry.profile.id) {
        while (true) {
            delay(30_000L)
            nowMillis = System.currentTimeMillis()
        }
    }

    val displayedSuccess = entry.displayedSuccess
    val statusNotice = resolveRecommendedStatusNotice(entry)
    val showReserveAction = automationMode == AutomationMode.SENDER && onReserve != null
    val canReserve = showReserveAction && reserveUnavailableReason == null
    val titleText = if (showReserveAction) "추천 계정 전환 · 예약" else "추천 계정으로 전환"
    val modeDescription = when {
        showReserveAction ->
            "전환: 송신·수신 기기 계정만 전환 (자동화 미시작)\n예약: 수신 기기만 전환 후 현재 프롬프트 즉시 시작"
        automationMode == AutomationMode.SENDER ->
            "송신·수신 기기의 Gemini 계정만 전환합니다. (자동화 미시작)"
        else ->
            "현재 기기의 Gemini 계정만 전환합니다. (자동화 미시작)"
    }

    NeuModalDialogFrame(
        onDismiss = { if (!isSwitching) onDismiss() },
        widthFraction = 0.92f
    ) {
        // 헤더: 로고 + 제목 + 닫기(✕)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.weight(1f)
            ) {
                Image(
                    imageVector = GeminiGradientLogo,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = AppTheme.colors.textPrimary
                )
            }

            Surface(
                shape = CircleShape,
                color = AppTheme.colors.insetBed,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(enabled = !isSwitching, onClick = onDismiss)
                    .semantics {
                        role = Role.Button
                        contentDescription = "추천 전환 확인 팝업 닫기"
                    }
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = null,
                        tint = AppTheme.colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // 모드 안내
        Text(
            text = modeDescription,
            style = MaterialTheme.typography.bodySmall,
            color = AppTheme.colors.textSecondary
        )

        // 추천 계정 상세 상태 카드
        NeuInsetBed(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 별칭 + 그룹 배지 + 비상 타 그룹 배지
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = entry.profile.displayAlias,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = AppTheme.colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = AppTheme.colors.primary.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = entry.profile.group.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = AppTheme.colors.primary,
                                fontSize = 10.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        if (isFallbackOtherGroup) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = AppTheme.colors.warning.copy(alpha = 0.16f)
                            ) {
                                Text(
                                    text = "비상 타 그룹",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = AppTheme.colors.warning,
                                    fontSize = 10.sp,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                    if (entry.profile.email.isNotBlank()) {
                        Text(
                            text = entry.profile.email,
                            style = MaterialTheme.typography.bodySmall,
                            color = AppTheme.colors.textSecondary,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // 로그인 필요 / 오류 / 미조회 / 이전 캐시 안내 배너
                if (statusNotice != null) {
                    val noticeColor = when (statusNotice.isError) {
                        true -> AppTheme.colors.error
                        false -> AppTheme.colors.warning
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = noticeColor.copy(alpha = 0.13f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = statusNotice.message,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = noticeColor,
                            fontSize = 11.5.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                }

                // 5시간 / 주간 한도 요약
                if (displayedSuccess != null) {
                    val fiveHourPercent = entry.effectiveFiveHourPercent(nowMillis)
                    val weeklyPercent = entry.effectiveWeeklyPercent(nowMillis)
                    val fiveHourResetText = GeminiUsageParser.formatCompactResetWithRemaining(
                        rawText = displayedSuccess.fiveHourResetText,
                        nowMillis = nowMillis,
                        updatedAt = displayedSuccess.updatedAt,
                        isFiveHourWindow = true
                    )
                    val weeklyResetText = GeminiUsageParser.formatCompactResetWithRemaining(
                        rawText = displayedSuccess.weeklyResetText,
                        nowMillis = nowMillis,
                        updatedAt = displayedSuccess.updatedAt,
                        isFiveHourWindow = false
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        RecommendedSwitchUsageRow(
                            label = "5시간",
                            percent = fiveHourPercent,
                            resetText = fiveHourResetText
                        )
                        RecommendedSwitchUsageRow(
                            label = "주간",
                            percent = weeklyPercent,
                            resetText = weeklyResetText
                        )
                    }
                }
            }
        }

        // 전환·예약 불가 사유 안내
        val unavailableBanner = when {
            unavailableReason != null && (!showReserveAction || reserveUnavailableReason == null || reserveUnavailableReason == unavailableReason) ->
                unavailableReason to AppTheme.colors.error
            unavailableReason != null && showReserveAction && reserveUnavailableReason != null ->
                "전환 불가 · $unavailableReason\n예약 불가 · $reserveUnavailableReason" to AppTheme.colors.error
            showReserveAction && reserveUnavailableReason != null ->
                "예약 불가 · $reserveUnavailableReason" to AppTheme.colors.warning
            else -> null
        }
        if (unavailableBanner != null) {
            val (bannerText, bannerColor) = unavailableBanner
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = bannerColor.copy(alpha = 0.12f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = bannerText,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = bannerColor,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                )
            }
        }

        // 하단 버튼: 송신 모드 [전환]·[예약], 일반 모드 [취소]·[전환]
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (showReserveAction) {
                NeuButton(
                    onClick = onConfirm,
                    enabled = canSwitch && !isSwitching,
                    isPrimary = true,
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .semantics {
                            role = Role.Button
                            contentDescription = "${entry.profile.displayAlias} 계정으로 전환 확인"
                        }
                ) {
                    if (isSwitching) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = AppTheme.colors.card
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "전환 중",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.SwapHoriz,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "전환",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                val isReserveActive = canReserve && !isSwitching
                NeuButton(
                    onClick = { onReserve?.invoke() },
                    enabled = isReserveActive,
                    isPrimary = false,
                    containerColor = if (isReserveActive) {
                        AppTheme.colors.accent.copy(alpha = 0.14f)
                    } else {
                        AppTheme.colors.insetBed
                    },
                    contentColor = if (isReserveActive) {
                        AppTheme.colors.accent
                    } else {
                        AppTheme.colors.textSecondary
                    },
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .semantics {
                            role = Role.Button
                            contentDescription = "${entry.profile.displayAlias} 수신 기기 예약 생성"
                        }
                ) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "예약",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                NeuButton(
                    onClick = onDismiss,
                    enabled = !isSwitching,
                    isPrimary = false,
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                ) {
                    Text(
                        text = "취소",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = AppTheme.colors.textPrimary
                    )
                }

                NeuButton(
                    onClick = onConfirm,
                    enabled = canSwitch && !isSwitching,
                    isPrimary = true,
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .semantics {
                            role = Role.Button
                            contentDescription = "${entry.profile.displayAlias} 계정으로 전환 확인"
                        }
                ) {
                    if (isSwitching) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = AppTheme.colors.card
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "전환 중",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.SwapHoriz,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "전환",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

private data class RecommendedStatusNotice(
    val message: String,
    val isError: Boolean
)

private fun resolveRecommendedStatusNotice(entry: GeminiAccountUsageEntry): RecommendedStatusNotice? {
    val hasCache = entry.displayedSuccess != null
    return when (val usageState = entry.usageState) {
        is GeminiUsageState.Success -> null
        GeminiUsageState.AuthRequired -> RecommendedStatusNotice(
            message = if (hasCache) "로그인 필요 · 이전 캐시 기준" else "로그인 필요 · 사용량 미확인",
            isError = true
        )
        is GeminiUsageState.Error -> RecommendedStatusNotice(
            message = if (hasCache) {
                "조회 오류 · 이전 캐시 기준 (${usageState.message})"
            } else {
                "조회 오류 · 사용량 미확인 (${usageState.message})"
            },
            isError = true
        )
        GeminiUsageState.Loading -> RecommendedStatusNotice(
            message = if (hasCache) "새로고침 중 · 이전 캐시 기준" else "미조회 · 사용량 미확인",
            isError = false
        )
    }
}

@Composable
private fun RecommendedSwitchUsageRow(
    label: String,
    percent: Int,
    resetText: String
) {
    val clamped = percent.coerceIn(0, 100)
    val level = GeminiUsageWarningLevel.fromPercent(clamped)
    val color = resolveGeminiUsageWarningColor(level)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = AppTheme.colors.textPrimary
            )
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = color.copy(alpha = 0.16f)
            ) {
                Text(
                    text = "${clamped}%",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = color,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        Text(
            text = resetText,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = AppTheme.colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
