// 역할: 다중 계정 모달의 수직 목록에 표시되는 컴팩트 구글 계정 사용량 카드(토스 침전 바닥형 부유 카드, 대표 계정 6dp 풀높이 플러시 액센트 바, 테마별 원형 체크마크 인디케이터, 8dp 게이지 바, 우측 상단 계정 전환(롱프레스 시 전환 후 자동화 시작)·수신 기기 선행 예약 생성·일반 모드 상대 기기 원격 전환 버튼 유지, 자동화 후 반영 확인 중 표시, 표준 회색 알약 버튼 기반 삭제·사용 금지 사유 메모 입력/표시 UI, 소진 Dim UI)를 제공합니다.
package com.example.gemgemgen.usage.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuButton
import com.example.gemgemgen.ui.theme.NeuCard
import com.example.gemgemgen.ui.theme.NeuDropdownMenu
import com.example.gemgemgen.ui.theme.NeuDropdownMenuDivider
import com.example.gemgemgen.ui.theme.NeuInsetBed
import com.example.gemgemgen.ui.theme.NeuPillButton
import com.example.gemgemgen.ui.theme.appTextFieldColors
import com.example.gemgemgen.usage.domain.GeminiAccountGroup
import com.example.gemgemgen.usage.domain.GeminiAccountUsageEntry
import com.example.gemgemgen.usage.domain.GeminiQuotaExhaustionReason
import com.example.gemgemgen.usage.domain.GeminiUsageParser
import com.example.gemgemgen.usage.domain.GeminiUsageState
import com.example.gemgemgen.usage.domain.GeminiUsageWarningLevel

/**
 * 다중 계정 수직 목록 모달의 개별 계정 카드 컴포넌트.
 *
 * 구성 요소:
 * 1. 계정 라벨/별칭 (예: "작업용 1", "개인 본계정") 및 갱신 시각 (긴 이메일은 숨김 처리)
 * 2. 5시간 한도 프로그레스 바 + 리셋 시각 및 남은 시간 ("14:00 (4시간 후)")
 * 3. 주간 한도 프로그레스 바 + 리셋 일시 및 남은 시간 ("10/20/14:00 (4일 후)")
 * 4. 70%/90% 위험 뱃지 (주의/경고)
 * 5. 개별 계정 [전환] 버튼, [새로고침] 아이콘, [계정 삭제] 메뉴 (더보기 메뉴 및 2단계 확인)
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AccountActionPillButton(
    text: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    contentDesc: String,
    stateDesc: String? = null,
    isLoading: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null
) {
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = containerColor,
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(9.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel
            )
            .semantics {
                role = Role.Button
                contentDescription = contentDesc
                if (stateDesc != null) {
                    stateDescription = stateDesc
                }
            }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.8.dp,
                    color = contentColor
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(13.dp)
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = contentColor,
                fontSize = 11.sp,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
fun GeminiAccountRowCard(
    entry: GeminiAccountUsageEntry,
    isRepresentative: Boolean,
    onSelectRepresentative: () -> Unit,
    onRefresh: () -> Unit,
    onOpenLogin: () -> Unit,
    onEditAccount: () -> Unit,
    onDeleteAccount: () -> Unit,
    onSwitchAccount: (() -> Unit)? = null,
    isSwitchAccountEnabled: Boolean = true,
    isSwitchingAccount: Boolean = false,
    onSwitchAndStartAccount: (() -> Unit)? = null,
    onReserveAccount: (() -> Unit)? = null,
    onSwitchNormalPeerAccount: (() -> Unit)? = null,
    isNormalPeerConnected: Boolean = false,
    isSwitchingNormalPeer: Boolean = false,
    isReserveEnabled: Boolean = true,
    onMoveAccountGroup: ((GeminiAccountGroup) -> Unit)? = null,
    onToggleManualExhaustion: ((Boolean) -> Unit)? = null,
    onToggleAccountSuspension: ((Boolean, String) -> Unit)? = null,
    isPendingUsageSync: Boolean = false,
    nowMillis: Long = remember { System.currentTimeMillis() },
    modifier: Modifier = Modifier
) {
    val displayedSuccess = entry.displayedSuccess
    val isLoading = entry.usageState is GeminiUsageState.Loading || entry.isRefreshing
    val fiveHourWarning = entry.fiveHourWarningLevel(nowMillis)
    val brandHighlightColor = resolveGeminiUsageNormalHighlightColor()
    val checkColor = resolveAccountCheckColor()
    val exhaustionReason = entry.quotaExhaustionReason(nowMillis)
    val isExhausted = exhaustionReason != null

    var showMenu by remember { mutableStateOf(false) }
    var isConfirmingDelete by remember { mutableStateOf(false) }
    var isConfirmingSuspend by remember { mutableStateOf(false) }
    var suspendReasonInput by remember(entry.profile.id, entry.profile.suspendedReason) {
        mutableStateOf(entry.profile.suspendedReason)
    }

    NeuCard(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onSelectRepresentative),
        shape = RoundedCornerShape(16.dp),
        backgroundColor = if (isExhausted) AppTheme.colors.card.copy(alpha = 0.65f) else AppTheme.colors.card,
        elevation = if (isExhausted) 0.dp else if (isRepresentative) 4.dp else 2.dp
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            if (isRepresentative && !isExhausted) {
                Box(
                    modifier = Modifier.matchParentSize(),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(6.dp)
                            .clip(RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp))
                            .background(brandHighlightColor)
                    )
                }
            }
            Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (isExhausted) 0.38f else 1f)
                    .padding(
                        start = 14.dp,
                        end = 12.dp,
                        top = 8.dp,
                        bottom = if (entry.profile.isSuspended && entry.profile.suspendedReason.isNotBlank() || isConfirmingSuspend) 4.dp else 8.dp
                    ),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // 1. 상단 1줄 컴팩트 헤더: 별칭, 위험/소진 뱃지, 갱신 시각 + 우측 [전환], 새로고침/메뉴 아이콘
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // 대표 계정 식별 원형 체크마크 인디케이터
                        if (isRepresentative && !isExhausted) {
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(checkColor),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "대표 계정 선택됨",
                                    tint = Color.White,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .border(
                                        width = 1.5.dp,
                                        color = if (isExhausted) AppTheme.colors.cardBorder.copy(alpha = 0.35f) else AppTheme.colors.cardBorder,
                                        shape = CircleShape
                                    )
                            )
                        }

                        Text(
                            text = entry.profile.displayAlias,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = AppTheme.colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )

                        if (exhaustionReason != null) {
                            GeminiQuotaExhaustionBadge(reason = exhaustionReason)
                        } else if (fiveHourWarning != GeminiUsageWarningLevel.NORMAL) {
                            GeminiUsageWarningBadge(
                                warningLevel = fiveHourWarning,
                                color = resolveGeminiUsageWarningColor(fiveHourWarning)
                            )
                        }

                    if (isPendingUsageSync && !isLoading) {
                        Text(
                            text = "· 반영 확인 중",
                            style = MaterialTheme.typography.labelSmall,
                            color = brandHighlightColor,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                }

                // 우측 액션: 개별 계정 [전환]·[예약] 버튼, [새로고침] 아이콘 및 [계정 삭제] 메뉴
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (onSwitchAccount != null) {
                        val isSwitchActiveStyle = isSwitchAccountEnabled || isSwitchingAccount
                        val switchBg = if (isSwitchActiveStyle) {
                            brandHighlightColor.copy(alpha = 0.16f)
                        } else {
                            AppTheme.colors.insetBed
                        }
                        val switchFg = if (isSwitchActiveStyle) {
                            brandHighlightColor
                        } else {
                            AppTheme.colors.textSecondary.copy(alpha = 0.48f)
                        }
                        val switchStateDesc = when {
                            isSwitchingAccount -> "전환 중"
                            isSwitchAccountEnabled -> "사용 가능"
                            else -> "사용 불가"
                        }
                        AccountActionPillButton(
                            text = "전환",
                            icon = Icons.Default.SwapHoriz,
                            containerColor = switchBg,
                            contentColor = switchFg,
                            contentDesc = "${entry.profile.displayAlias} 계정 전환",
                            stateDesc = switchStateDesc,
                            isLoading = isSwitchingAccount,
                            onClick = onSwitchAccount,
                            onLongClick = onSwitchAndStartAccount,
                            onLongClickLabel = if (onSwitchAndStartAccount != null) {
                                "${entry.profile.displayAlias} 계정 전환 후 자동화 시작"
                            } else {
                                null
                            }
                        )
                    }

                    if (onReserveAccount != null) {
                        val reserveBg = if (isReserveEnabled) {
                            AppTheme.colors.accent.copy(alpha = 0.14f)
                        } else {
                            AppTheme.colors.insetBed
                        }
                        val reserveFg = if (isReserveEnabled) {
                            AppTheme.colors.accent
                        } else {
                            AppTheme.colors.textSecondary.copy(alpha = 0.48f)
                        }
                        AccountActionPillButton(
                            text = "예약",
                            icon = Icons.Default.Schedule,
                            containerColor = reserveBg,
                            contentColor = reserveFg,
                            contentDesc = "${entry.profile.displayAlias} 수신 기기 예약 생성",
                            stateDesc = if (isReserveEnabled) "사용 가능" else "사용 불가",
                            onClick = onReserveAccount
                        )
                    }

                    if (onSwitchNormalPeerAccount != null) {
                        val isActivePeerColor = isNormalPeerConnected || isSwitchingNormalPeer
                        val peerBg = if (isActivePeerColor) {
                            AppTheme.colors.accent.copy(alpha = 0.14f)
                        } else {
                            AppTheme.colors.insetBed
                        }
                        val peerFg = if (isActivePeerColor) {
                            AppTheme.colors.accent
                        } else {
                            AppTheme.colors.textSecondary.copy(alpha = 0.48f)
                        }
                        val peerStateDesc = when {
                            isSwitchingNormalPeer -> "전환 중"
                            isNormalPeerConnected -> "상대 기기 연결됨"
                            else -> "상대 기기 미연결"
                        }
                        AccountActionPillButton(
                            text = "원격",
                            icon = Icons.Default.Devices,
                            containerColor = peerBg,
                            contentColor = peerFg,
                            contentDesc = "${entry.profile.displayAlias} 상대 기기 계정 전환",
                            stateDesc = peerStateDesc,
                            isLoading = isSwitchingNormalPeer,
                            onClick = onSwitchNormalPeerAccount
                        )
                    }

                    if (onToggleManualExhaustion != null) {
                        val isSuspended = entry.profile.isSuspended
                        val isManuallyExhausted = entry.profile.isManuallyExhausted(nowMillis)
                        val buttonEnabled = !isSuspended
                        val arrowIcon = if (isManuallyExhausted) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown
                        val buttonDesc = when {
                            isSuspended -> "${entry.profile.displayAlias} 당분간 사용 금지 상태"
                            isManuallyExhausted -> "${entry.profile.displayAlias} 사용 가능으로 복구"
                            else -> "${entry.profile.displayAlias} 사용불가로 내리기"
                        }

                        Surface(
                            shape = CircleShape,
                            color = AppTheme.colors.insetBed,
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .alpha(if (buttonEnabled) 1f else 0.38f)
                                .clickable(enabled = buttonEnabled) {
                                    onToggleManualExhaustion(!isManuallyExhausted)
                                }
                                .semantics {
                                    contentDescription = buttonDesc
                                }
                        ) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = arrowIcon,
                                    contentDescription = null,
                                    tint = if (isManuallyExhausted) brandHighlightColor else AppTheme.colors.textPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = AppTheme.colors.insetBed,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable(enabled = !isLoading, onClick = onRefresh)
                            .semantics {
                                contentDescription = "${entry.profile.displayAlias} 사용량 새로고침"
                            }
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = brandHighlightColor
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    tint = AppTheme.colors.textPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }

                    Box {
                        Surface(
                            shape = CircleShape,
                            color = AppTheme.colors.insetBed,
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .clickable { showMenu = true }
                                .semantics {
                                    contentDescription = "${entry.profile.displayAlias} 계정 메뉴"
                                }
                        ) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = null,
                                    tint = AppTheme.colors.textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }

                        NeuDropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "별칭 수정 / 재로그인",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = AppTheme.colors.textPrimary
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = null,
                                        tint = AppTheme.colors.textSecondary
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    onEditAccount()
                                }
                            )
                            if (onMoveAccountGroup != null) {
                                NeuDropdownMenuDivider()
                                val targetGroup = if (entry.profile.group == GeminiAccountGroup.MAIN) {
                                    GeminiAccountGroup.SUB
                                } else {
                                    GeminiAccountGroup.MAIN
                                }
                                val moveLabel = if (targetGroup == GeminiAccountGroup.SUB) "서브로 이동" else "메인으로 이동"
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = moveLabel,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = AppTheme.colors.textPrimary
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.SwapHoriz,
                                            contentDescription = null,
                                            tint = brandHighlightColor
                                        )
                                    },
                                    onClick = {
                                        showMenu = false
                                        onMoveAccountGroup(targetGroup)
                                    }
                                )
                            }
                            if (onToggleAccountSuspension != null) {
                                NeuDropdownMenuDivider()
                                val isSuspended = entry.profile.isSuspended
                                if (isSuspended) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (entry.profile.suspendedReason.isBlank()) "사용 금지 사유 추가" else "사용 금지 사유 수정",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = AppTheme.colors.textPrimary
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Default.Edit,
                                                contentDescription = null,
                                                tint = AppTheme.colors.textSecondary
                                            )
                                        },
                                        onClick = {
                                            showMenu = false
                                            isConfirmingDelete = false
                                            suspendReasonInput = entry.profile.suspendedReason
                                            isConfirmingSuspend = true
                                        }
                                    )
                                }
                                val suspendText = if (isSuspended) "사용 금지 해제" else "당분간 사용 금지"
                                val suspendIcon = if (isSuspended) Icons.Default.CheckCircle else Icons.Default.Block
                                val suspendColor = if (isSuspended) brandHighlightColor else AppTheme.colors.error
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = suspendText,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = if (isSuspended) AppTheme.colors.textPrimary else AppTheme.colors.error
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = suspendIcon,
                                            contentDescription = null,
                                            tint = suspendColor
                                        )
                                    },
                                    onClick = {
                                        showMenu = false
                                        if (isSuspended) {
                                            isConfirmingSuspend = false
                                            onToggleAccountSuspension(false, "")
                                        } else {
                                            isConfirmingDelete = false
                                            suspendReasonInput = entry.profile.suspendedReason
                                            isConfirmingSuspend = true
                                        }
                                    }
                                )
                            }
                            NeuDropdownMenuDivider(
                                color = AppTheme.colors.insetBorder,
                                thickness = 1.dp
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "계정 삭제",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error,
                                        fontWeight = FontWeight.Bold
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    isConfirmingSuspend = false
                                    isConfirmingDelete = true
                                }
                            )
                        }
                    }
                }
            }

            // 2. 게이지 및 상태 본문
            when (val currentState = entry.usageState) {
                is GeminiUsageState.Success -> {
                    AccountUsageGaugesSection(entry = entry, success = currentState, nowMillis = nowMillis)
                }
                is GeminiUsageState.AuthRequired -> {
                    if (displayedSuccess != null) {
                        AccountUsageGaugesSection(entry = entry, success = displayedSuccess, nowMillis = nowMillis)
                    }
                    AccountAuthRequiredBanner(onOpenLogin = onOpenLogin)
                }
                is GeminiUsageState.Error -> {
                    if (displayedSuccess != null) {
                        AccountUsageGaugesSection(entry = entry, success = displayedSuccess, nowMillis = nowMillis)
                    }
                    AccountErrorBanner(
                        message = currentState.message,
                        onRefresh = onRefresh,
                        onOpenLogin = onOpenLogin
                    )
                }
                GeminiUsageState.Loading -> {
                    if (displayedSuccess != null) {
                        AccountUsageGaugesSection(entry = entry, success = displayedSuccess, nowMillis = nowMillis)
                    } else {
                        AccountLoadingRow()
                    }
                }
            }

            // 3. 삭제 확인 바 (실수 방지 2단계 확인)
            AnimatedVisibility(
                visible = isConfirmingDelete,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "'${entry.profile.displayAlias}' 계정을 삭제할까요?",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            NeuPillButton(
                                onClick = { isConfirmingDelete = false },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text("취소", fontSize = 11.sp, color = AppTheme.colors.textSecondary)
                            }
                            NeuPillButton(
                                onClick = {
                                    isConfirmingDelete = false
                                    onDeleteAccount()
                                },
                                contentColor = AppTheme.colors.error,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text("계정 삭제", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
            }

            // 4. 저장된 사용 금지 사유 표시 (Dim 바깥에 배치해 가독성 유지)
            if (entry.profile.isSuspended && entry.profile.suspendedReason.isNotBlank() && !isConfirmingSuspend) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = AppTheme.colors.insetBed,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 12.dp, top = 2.dp, bottom = 8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Block,
                            contentDescription = null,
                            tint = AppTheme.colors.error.copy(alpha = 0.85f),
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "사유: ${entry.profile.suspendedReason}",
                            style = MaterialTheme.typography.labelSmall,
                            color = AppTheme.colors.textPrimary,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // 5. 사용 금지 사유 메모 입력 바 (인라인 확인)
            AnimatedVisibility(
                visible = isConfirmingSuspend && onToggleAccountSuspension != null,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.2f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 12.dp, top = 2.dp, bottom = 8.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val isAlreadySuspended = entry.profile.isSuspended
                        Text(
                            text = if (isAlreadySuspended) {
                                "'${entry.profile.displayAlias}' 사용 금지 사유 메모"
                            } else {
                                "'${entry.profile.displayAlias}' 사용 금지로 내릴까요?"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = AppTheme.colors.error
                        )
                        OutlinedTextField(
                            value = suspendReasonInput,
                            onValueChange = { suspendReasonInput = it },
                            placeholder = {
                                Text(
                                    text = "사용 금지 사유 (선택, 예: 2단계 인증 필요)",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontSize = 11.sp
                                )
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                color = AppTheme.colors.textPrimary,
                                fontSize = 12.sp
                            ),
                            colors = appTextFieldColors(),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                NeuPillButton(
                                    onClick = {
                                        isConfirmingSuspend = false
                                        suspendReasonInput = entry.profile.suspendedReason
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text("취소", fontSize = 11.sp, color = AppTheme.colors.textSecondary)
                                }
                                NeuPillButton(
                                    onClick = {
                                        isConfirmingSuspend = false
                                        onToggleAccountSuspension?.invoke(true, suspendReasonInput.trim())
                                    },
                                    contentColor = AppTheme.colors.error,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text(
                                        text = if (isAlreadySuspended) "사유 저장" else "사용 금지",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

/**
 * 할당량 소진 사유 뱃지 ([5시간 소진], [주간 소진]).
 */
@Composable
fun GeminiQuotaExhaustionBadge(
    reason: GeminiQuotaExhaustionReason,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = AppTheme.colors.error.copy(alpha = 0.16f),
        modifier = modifier
    ) {
        Text(
            text = reason.badgeLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = AppTheme.colors.error,
            fontSize = 10.sp,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        )
    }
}

@Composable
private fun AccountUsageGaugesSection(
    entry: GeminiAccountUsageEntry,
    success: GeminiUsageState.Success,
    nowMillis: Long
) {
    val fiveHourPercent = entry.effectiveFiveHourPercent(nowMillis)
    val weeklyPercent = entry.effectiveWeeklyPercent(nowMillis)

    val fiveHourResetText = GeminiUsageParser.formatCompactResetWithRemaining(
        rawText = success.fiveHourResetText,
        nowMillis = nowMillis,
        updatedAt = success.updatedAt,
        isFiveHourWindow = true
    )

    val weeklyResetText = GeminiUsageParser.formatCompactResetWithRemaining(
        rawText = success.weeklyResetText,
        nowMillis = nowMillis,
        updatedAt = success.updatedAt,
        isFiveHourWindow = false
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        AccountUsageGaugeRow(
            title = "5시간",
            percent = fiveHourPercent,
            resetText = fiveHourResetText,
            warningLevel = GeminiUsageWarningLevel.fromPercent(fiveHourPercent),
            exhaustionBadgeText = if (fiveHourPercent >= 100) "5시간 소진" else null
        )

        AccountUsageGaugeRow(
            title = "주간",
            percent = weeklyPercent,
            resetText = weeklyResetText,
            warningLevel = GeminiUsageWarningLevel.fromPercent(weeklyPercent),
            exhaustionBadgeText = if (weeklyPercent >= 100) "주간 소진" else null
        )
    }
}

@Composable
private fun AccountUsageGaugeRow(
    title: String,
    percent: Int,
    resetText: String,
    warningLevel: GeminiUsageWarningLevel,
    exhaustionBadgeText: String? = null
) {
    val clampedPercent = percent.coerceIn(0, 100)
    val animatedProgress by animateFloatAsState(
        targetValue = clampedPercent / 100f,
        animationSpec = tween(durationMillis = 300),
        label = "AccountUsageGaugeProgress"
    )
    val gaugeColor = resolveGeminiUsageWarningColor(warningLevel)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = AppTheme.colors.textPrimary
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = gaugeColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = "${clampedPercent}%",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = gaugeColor,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
                if (exhaustionBadgeText != null) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = AppTheme.colors.error.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = exhaustionBadgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = AppTheme.colors.error,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                } else if (warningLevel != GeminiUsageWarningLevel.NORMAL) {
                    GeminiUsageWarningBadge(
                        warningLevel = warningLevel,
                        color = gaugeColor
                    )
                }
            }

            Text(
                text = resetText,
                style = MaterialTheme.typography.labelMedium,
                color = AppTheme.colors.textPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp)
            )
        }

        NeuInsetBed(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp),
            shape = RoundedCornerShape(999.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedProgress.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(999.dp))
                    .background(gaugeColor)
            )
        }
    }
}

@Composable
private fun AccountAuthRequiredBanner(
    onOpenLogin: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(AppTheme.colors.insetBed)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "세션이 만료되었거나 Google 로그인이 필요합니다.",
            style = MaterialTheme.typography.bodySmall,
            color = AppTheme.colors.textSecondary,
            fontSize = 11.sp,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        )

        NeuButton(
            onClick = onOpenLogin,
            isPrimary = true,
            shape = RoundedCornerShape(10.dp),
            contentModifier = Modifier.padding(PaddingValues(0.dp)),
            modifier = Modifier.height(34.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Login,
                contentDescription = null,
                modifier = Modifier.size(13.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "로그인",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun AccountErrorBanner(
    message: String,
    onRefresh: () -> Unit,
    onOpenLogin: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(AppTheme.colors.insetBed)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            fontSize = 11.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AccountCompactActionButton(
                label = "로그인",
                icon = Icons.AutoMirrored.Filled.Login,
                onClick = onOpenLogin
            )
            AccountCompactActionButton(
                label = "재시도",
                icon = Icons.Default.Refresh,
                onClick = onRefresh
            )
        }
    }
}

@Composable
private fun AccountCompactActionButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    val brandHighlightColor = resolveGeminiUsageNormalHighlightColor()
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = AppTheme.colors.card,
        modifier = Modifier
            .height(34.dp)
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = brandHighlightColor,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = AppTheme.colors.textPrimary,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun AccountLoadingRow() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 2.dp,
            color = resolveGeminiUsageNormalHighlightColor()
        )
        Text(
            text = "해당 계정의 사용량 한도를 조회하는 중…",
            style = MaterialTheme.typography.bodySmall,
            color = AppTheme.colors.textSecondary,
            fontSize = 11.sp
        )
    }
}

/**
 * 테마별 대표 계정 체크마크 전용 컬러.
 * 테마 시스템(AppTheme.colors.accent)에 정의된 산뜻한 포인트 액센트 컬러를 반환합니다.
 */
@Composable
private fun resolveAccountCheckColor(): Color = AppTheme.colors.accent

