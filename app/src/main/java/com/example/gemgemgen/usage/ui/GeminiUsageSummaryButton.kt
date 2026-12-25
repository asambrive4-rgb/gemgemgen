// 역할: 메인 화면 프롬프트 에디터 하단에 대표 계정의 제미나이 사용률(%·만료 자동 보정·주간 소진/수동 제외/사용 금지 표시)과 70%/90% 주의·경고 컬러를 공통 NeuCard·NeuButton 기반 토스 스타일로 표시하고, 송신(SENDER) 모드 예약 생성 시 대기 중인 송신 기기 계정 전환 캡슐([전환 + X]), 경고/소진 시 요약 바 아래 2번째 줄 미니멀 추천 계정 전환 띠([추천 별칭 상태 | 전환 › | ✕]), 자동화 직후 반영 중 표시, 대표 계정 즉시 강제 새로고침 버튼·다중 계정 모달 진입을 제공하는 요약 바입니다.
package com.example.gemgemgen.usage.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gemgemgen.core.brand.GeminiGradientLogo
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuButton
import com.example.gemgemgen.ui.theme.NeuCard
import com.example.gemgemgen.usage.domain.GeminiAccountSwitchRecommendationPolicy
import com.example.gemgemgen.usage.domain.GeminiRecommendedSwitchCandidate
import com.example.gemgemgen.usage.domain.GeminiUsageWarningLevel
import com.example.gemgemgen.usage.domain.MultiGeminiUsageState
import kotlinx.coroutines.delay

@Composable
internal fun resolveGeminiUsageNormalHighlightColor(): Color {
    return AppTheme.colors.primary
}

@Composable
internal fun resolveGeminiUsageWarningColor(level: GeminiUsageWarningLevel): Color {
    return when (level) {
        GeminiUsageWarningLevel.NORMAL -> resolveGeminiUsageNormalHighlightColor()
        GeminiUsageWarningLevel.CAUTION -> AppTheme.colors.warning
        GeminiUsageWarningLevel.WARNING -> AppTheme.colors.error
    }
}

/**
 * 프롬프트 에디터 하단에 붙는 사용량 요약 바.
 * 기본 1줄에 대표 계정 잔여 한도·초기화 시각·송신 대기 캡슐·새로고침 버튼을 배치하고,
 * 경고/소진 조건에서는 아래에 얇은 추천 전환 띠(시안 C)를 함께 노출합니다.
 */
@Composable
fun GeminiUsageSummaryButton(
    multiUsageState: MultiGeminiUsageState,
    onClick: () -> Unit,
    onRefreshClick: () -> Unit,
    modifier: Modifier = Modifier,
    isPendingUsageSync: Boolean = false,
    pendingSwitchAlias: String? = null,
    isPendingSwitchEnabled: Boolean = true,
    isSwitchingPendingAccount: Boolean = false,
    onSwitchPendingSenderAccount: () -> Unit = {},
    onDismissPendingSenderAccount: () -> Unit = {},
    isRecommendedSwitchSupportedMode: Boolean = false,
    isRecommendedSwitchEnabled: Boolean = true,
    switchingRecommendedAccountId: String? = null,
    onRecommendedSwitchClick: (accountId: String) -> Unit = {},
    onDismissRecommendedSwitch: () -> Unit = {}
) {
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowMillis = System.currentTimeMillis()
        }
    }

    val warningLevel = multiUsageState.summaryWarningLevel(nowMillis)
    val isWarningOrCaution = warningLevel != GeminiUsageWarningLevel.NORMAL
    val accentColor = resolveGeminiUsageWarningColor(warningLevel)

    val badgeText = multiUsageState.summaryBadgeText(nowMillis)
    val resetTimeText = multiUsageState.summaryResetTimeText(nowMillis)
    val summaryButtonText = multiUsageState.summaryButtonText(nowMillis)
    val isRepresentativeRefreshing = multiUsageState.representativeAccount?.isRefreshing == true
    val hasTrailingSummaryInfo = resetTimeText != null || (isPendingUsageSync && !isRepresentativeRefreshing)
    val recommendedCandidate = remember(
        multiUsageState,
        isRecommendedSwitchSupportedMode,
        switchingRecommendedAccountId,
        nowMillis
    ) {
        GeminiAccountSwitchRecommendationPolicy.resolveDisplayedCapsuleCandidate(
            multiUsageState = multiUsageState,
            isSupportedMode = isRecommendedSwitchSupportedMode,
            switchingRecommendedAccountId = switchingRecommendedAccountId,
            nowMillis = nowMillis
        )
    }
    val containerColor = when (warningLevel) {
        GeminiUsageWarningLevel.WARNING -> AppTheme.colors.error.copy(alpha = 0.14f)
        GeminiUsageWarningLevel.CAUTION -> AppTheme.colors.warning.copy(alpha = 0.13f)
        GeminiUsageWarningLevel.NORMAL -> AppTheme.colors.card
    }

    val shape = RoundedCornerShape(16.dp)

    val aliasText = multiUsageState.representativeAccount?.profile?.displayAlias ?: "계정 추가"
    val rowSpacing = if (pendingSwitchAlias != null) 6.dp else 8.dp
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(rowSpacing),
            verticalAlignment = Alignment.CenterVertically
        ) {
            NeuCard(
                shape = shape,
                backgroundColor = containerColor,
                elevation = 2.dp,
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .clip(shape)
                    .clickable(onClick = onClick)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Gemini 계정별 사용량 모달 열기: $summaryButtonText"
                    }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (pendingSwitchAlias != null) 12.dp else 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = if (hasTrailingSummaryInfo) 6.dp else 0.dp)
                    ) {
                        Image(
                            imageVector = GeminiGradientLogo,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )

                        Text(
                            text = aliasText,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = AppTheme.colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )

                        Text(
                            text = "▾",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = AppTheme.colors.textPrimary,
                            maxLines = 1,
                            softWrap = false
                        )

                        badgeText?.let { badge ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = accentColor.copy(alpha = 0.15f)
                            ) {
                                Text(
                                    text = badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = accentColor,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }

                        if (isWarningOrCaution) {
                            GeminiUsageWarningBadge(
                                warningLevel = warningLevel,
                                color = accentColor
                            )
                        }
                    }

                    if (hasTrailingSummaryInfo) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (isPendingUsageSync && !isRepresentativeRefreshing) {
                                Text(
                                    text = "반영 중",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AppTheme.colors.primary,
                                    fontSize = 10.5.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            resetTimeText?.let { resetTime ->
                                Text(
                                    text = resetTime,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AppTheme.colors.textSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }

            if (pendingSwitchAlias != null) {
                PendingSenderSwitchCapsule(
                    targetAlias = pendingSwitchAlias,
                    isEnabled = isPendingSwitchEnabled,
                    isSwitching = isSwitchingPendingAccount,
                    shape = shape,
                    onSwitchClick = onSwitchPendingSenderAccount,
                    onDismissClick = onDismissPendingSenderAccount
                )
            }

            NeuButton(
                onClick = onRefreshClick,
                enabled = !multiUsageState.isEmpty && !isRepresentativeRefreshing,
                isPrimary = false,
                shape = shape,
                elevation = 2.dp,
                containerColor = AppTheme.colors.card,
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier
                    .size(42.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Gemini 사용량 즉시 새로고침"
                    }
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    if (isRepresentativeRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = accentColor
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            tint = AppTheme.colors.textPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        if (recommendedCandidate != null) {
            val isSwitchingThis = switchingRecommendedAccountId == recommendedCandidate.entry.profile.id
            RecommendedSwitchStrip(
                candidate = recommendedCandidate,
                isEnabled = isRecommendedSwitchEnabled,
                isSwitching = isSwitchingThis,
                onClick = { onRecommendedSwitchClick(recommendedCandidate.entry.profile.id) },
                onDismissClick = onDismissRecommendedSwitch
            )
        }
    }
}

@Composable
internal fun GeminiUsageWarningBadge(
    warningLevel: GeminiUsageWarningLevel,
    color: Color,
    modifier: Modifier = Modifier
) {
    val label = when (warningLevel) {
        GeminiUsageWarningLevel.CAUTION -> "주의"
        GeminiUsageWarningLevel.WARNING -> "경고"
        GeminiUsageWarningLevel.NORMAL -> return
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.15f),
        modifier = modifier
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = color,
            fontSize = 10.sp,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        )
    }
}

@Composable
private fun RecommendedSwitchStrip(
    candidate: GeminiRecommendedSwitchCandidate,
    isEnabled: Boolean,
    isSwitching: Boolean,
    onClick: () -> Unit,
    onDismissClick: () -> Unit
) {
    val activeTint = if (isEnabled || isSwitching) AppTheme.colors.primary else AppTheme.colors.textSecondary
    val targetAlias = candidate.entry.profile.displayAlias
    val badgeText = if (isSwitching) "전환 중" else candidate.shortStatusText
    val stripShape = RoundedCornerShape(12.dp)

    Surface(
        shape = stripShape,
        color = activeTint.copy(alpha = 0.14f),
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp))
                    .clickable(enabled = !isSwitching, onClick = onClick)
                    .alpha(if (isEnabled || isSwitching) 1f else 0.58f)
                    .padding(start = 12.dp, end = 10.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = if (isSwitching) {
                            "$targetAlias 계정으로 전환 중"
                        } else {
                            "추천 계정 $targetAlias (${candidate.shortStatusText}) 전환 확인 열기"
                        }
                        stateDescription = when {
                            isSwitching -> "전환 중"
                            isEnabled -> "전환 가능"
                            else -> "전환 불가"
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isSwitching) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 2.dp,
                        color = activeTint
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.SwapHoriz,
                        contentDescription = null,
                        tint = activeTint,
                        modifier = Modifier.size(14.dp)
                    )
                }
                Text(
                    text = "추천",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = AppTheme.colors.textSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = targetAlias,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = activeTint,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = AppTheme.colors.card.copy(alpha = 0.85f)
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = activeTint,
                        fontSize = 10.sp,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                if (candidate.isFallbackOtherGroup) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = AppTheme.colors.warning.copy(alpha = 0.18f)
                    ) {
                        Text(
                            text = "타 그룹",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = AppTheme.colors.warning,
                            fontSize = 10.sp,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = if (isSwitching) "진행 중…" else "전환 ›",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = activeTint,
                    fontSize = 11.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(16.dp)
                    .background(activeTint.copy(alpha = 0.25f))
            )

            Box(
                modifier = Modifier
                    .width(36.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(topEnd = 12.dp, bottomEnd = 12.dp))
                    .clickable(enabled = !isSwitching, onClick = onDismissClick)
                    .alpha(if (isSwitching) 0.4f else 1f)
                    .semantics {
                        role = Role.Button
                        contentDescription = "추천 계정 전환 띠 닫기"
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    tint = AppTheme.colors.textSecondary,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
private fun PendingSenderSwitchCapsule(
    targetAlias: String,
    isEnabled: Boolean,
    isSwitching: Boolean,
    shape: RoundedCornerShape,
    onSwitchClick: () -> Unit,
    onDismissClick: () -> Unit
) {
    val activeTint = if (isEnabled) AppTheme.colors.primary else AppTheme.colors.textSecondary
    NeuCard(
        shape = shape,
        backgroundColor = AppTheme.colors.card,
        elevation = 2.dp,
        modifier = Modifier.height(42.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp))
                    .clickable(enabled = !isSwitching, onClick = onSwitchClick)
                    .alpha(if (isEnabled && !isSwitching) 1f else 0.55f)
                    .padding(start = 10.dp, end = 8.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = "송신 기기도 $targetAlias 계정으로 전환"
                        stateDescription = if (isEnabled) "사용 가능" else "사용 불가"
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (isSwitching) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = activeTint
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.SwapHoriz,
                        contentDescription = null,
                        tint = activeTint,
                        modifier = Modifier.size(15.dp)
                    )
                }
                Text(
                    text = "$targetAlias 전환",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = activeTint,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 88.dp)
                )
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(18.dp)
                    .background(AppTheme.colors.cardBorder.copy(alpha = 0.55f))
            )

            Box(
                modifier = Modifier
                    .width(34.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp))
                    .clickable(onClick = onDismissClick)
                    .semantics {
                        role = Role.Button
                        contentDescription = "송신 기기 계정 전환 대기 버튼 닫기"
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    tint = AppTheme.colors.textSecondary,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}
