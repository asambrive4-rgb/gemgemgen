// 역할: 앱 테마(4종 팔레트 · 라이트/다크)에 맞춘 플로팅 알약형 스낵바(NeuSnackbarHost), 상태별 아이콘/컬러 자동 판별, 외부 터치 패스스루 닫힘 및 탭·스와이프 닫힘 수식어를 제공합니다.
package com.example.gemgemgen.ui.theme

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 스낵바 메시지의 의미적 톤(아이콘 및 포인트 컬러 결정).
 */
enum class NeuSnackbarTone {
    INFO,
    SUCCESS,
    WARNING,
    ERROR
}

@Immutable
data class NeuSnackbarVisuals(
    val id: Long,
    val message: String,
    val tone: NeuSnackbarTone
)

private const val DEFAULT_SNACKBAR_DURATION_MS = 2_600L
private const val ALERT_SNACKBAR_DURATION_MS = 3_600L

/**
 * 다크 모드에서 눈부심 없이 배경(#0D1117)·카드(#1C222D)와 자연스럽게 분리되는 엘리베이티드 차콜 서피스.
 */
private val DarkSnackbarContainerColor = Color(0xFF252C38)
private val LightSnackbarContentColor = Color(0xFFF8FAFC)

/**
 * 명시적 톤이 없는 스낵바 메시지에서 성공/경고/오류/안내 톤을 판별합니다.
 */
internal fun resolveNeuSnackbarTone(message: String): NeuSnackbarTone {
    val normalized = message.trim().lowercase()
    if (normalized.isEmpty()) return NeuSnackbarTone.INFO

    val errorKeywords = listOf(
        "실패", "오류", "에러", "불가", "찾지 못했", "못했", "연결되어 있지",
        "차단", "거부", "만료", "초과", "오프라인", "안 됩니다", "없습니다",
        "error", "failed", "fail"
    )
    val warningKeywords = listOf(
        "비어", "주의", "경고", "취소", "중단", "대기", "필요", "입력해", "먼저 "
    )
    val successKeywords = listOf(
        "복사", "저장", "완료", "연결됨", "전환", "예약", "복원", "복구",
        "적용", "성공", "삭제", "추가", "생성", "시작"
    )

    // "클립보드가 비어 있습니다."처럼 경고 표현을 우선 확인한 뒤 오류·성공 순으로 판별
    if (errorKeywords.any { normalized.contains(it) }) return NeuSnackbarTone.ERROR
    if (warningKeywords.any { normalized.contains(it) }) return NeuSnackbarTone.WARNING
    if (successKeywords.any { normalized.contains(it) }) return NeuSnackbarTone.SUCCESS
    return NeuSnackbarTone.INFO
}

/**
 * 플로팅 알약 스낵바의 표시·즉시 닫힘·외부 터치 판정 영역을 관리하는 상태 객체.
 */
@Stable
class NeuSnackbarHostState {
    var currentMessage by mutableStateOf<NeuSnackbarVisuals?>(null)
        private set

    internal var snackbarBoundsInRoot: Rect? = null

    fun show(
        id: Long,
        message: String,
        tone: NeuSnackbarTone = resolveNeuSnackbarTone(message)
    ) {
        currentMessage = NeuSnackbarVisuals(
            id = id,
            message = message,
            tone = tone
        )
    }

    fun dismiss() {
        currentMessage = null
        snackbarBoundsInRoot = null
    }
}

/**
 * 일회성 UI 메시지 ID 변화를 감지해 앱 테마 플로팅 스낵바를 표시하는 공통 상태 헬퍼입니다.
 */
@Composable
fun rememberNeuSnackbarHostState(
    messageId: Long?,
    messageText: String?,
    onConsumed: ((Long) -> Unit)?,
    enabled: Boolean = true,
    tone: NeuSnackbarTone? = null
): NeuSnackbarHostState {
    val hostState = remember { NeuSnackbarHostState() }
    val haptic = LocalHapticFeedback.current

    LaunchedEffect(enabled) {
        if (!enabled && hostState.currentMessage != null) {
            hostState.dismiss()
        }
    }

    LaunchedEffect(messageId, enabled) {
        if (!enabled) return@LaunchedEffect
        val id = messageId ?: return@LaunchedEffect
        val text = messageText ?: return@LaunchedEffect
        onConsumed?.invoke(id)
        val resolvedTone = tone ?: resolveNeuSnackbarTone(text)
        hostState.show(id = id, message = text, tone = resolvedTone)
        haptic.performHapticFeedback(
            if (resolvedTone == NeuSnackbarTone.ERROR) {
                HapticFeedbackType.LongPress
            } else {
                HapticFeedbackType.TextHandleMove
            }
        )
    }

    val activeMessage = hostState.currentMessage
    LaunchedEffect(activeMessage?.id) {
        val current = activeMessage ?: return@LaunchedEffect
        val durationMs = when (current.tone) {
            NeuSnackbarTone.ERROR, NeuSnackbarTone.WARNING -> ALERT_SNACKBAR_DURATION_MS
            NeuSnackbarTone.INFO, NeuSnackbarTone.SUCCESS -> DEFAULT_SNACKBAR_DURATION_MS
        }
        delay(durationMs)
        if (hostState.currentMessage?.id == current.id) {
            hostState.dismiss()
        }
    }

    return hostState
}

/**
 * 스낵바 바깥 영역을 터치하면 터치 이벤트를 소비하지 않고(패스스루) 스낵바만 즉시 닫습니다.
 *
 * `PointerEventPass.Initial`의 다운 이벤트에서 판정하므로 아래 버튼·입력창은 첫 탭 그대로 동작합니다.
 */
fun Modifier.dismissSnackbarOnOutsideTouch(
    hostState: NeuSnackbarHostState
): Modifier = composed {
    var containerCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }

    this
        .onGloballyPositioned { coordinates ->
            containerCoordinates = coordinates
        }
        .pointerInput(hostState) {
            awaitEachGesture {
                val down = awaitFirstDown(
                    requireUnconsumed = false,
                    pass = PointerEventPass.Initial
                )
                if (hostState.currentMessage == null) return@awaitEachGesture
                val snackbarBounds = hostState.snackbarBoundsInRoot
                val coords = containerCoordinates
                val isInsideSnackbar = if (snackbarBounds != null && coords != null && coords.isAttached) {
                    snackbarBounds.contains(coords.localToRoot(down.position))
                } else {
                    false
                }
                if (!isInsideSnackbar) {
                    hostState.dismiss()
                }
            }
        }
}

/**
 * 앱 테마(4종 팔레트 · 라이트/다크)에 맞춘 플로팅 알약(Pill)형 스낵바 호스트.
 *
 * - 라이트 모드: 테마 딥 차콜 배경 + 선명한 화이트 텍스트
 * - 다크 모드: 눈부심 없는 어두운 엘리베이티드 서피스 + 미세 테두리 + 소프트 오프화이트 텍스트
 * - 상태별 아이콘/컬러 배지, 탭/스와이프 닫기, 부드러운 슬라이드·페이드 전환 지원
 */
@Composable
fun NeuSnackbarHost(
    hostState: NeuSnackbarHostState,
    modifier: Modifier = Modifier
) {
    val activeMessage = hostState.currentMessage
    var lastRenderedMessage by remember { mutableStateOf<NeuSnackbarVisuals?>(null) }
    if (activeMessage != null) {
        lastRenderedMessage = activeMessage
    }

    AnimatedVisibility(
        visible = activeMessage != null,
        modifier = modifier,
        enter = slideInVertically(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow
            ),
            initialOffsetY = { it / 2 }
        ) + fadeIn(animationSpec = tween(durationMillis = 180)) + scaleIn(
            initialScale = 0.94f,
            animationSpec = tween(durationMillis = 180)
        ),
        exit = slideOutVertically(
            animationSpec = tween(durationMillis = 150),
            targetOffsetY = { it / 3 }
        ) + fadeOut(animationSpec = tween(durationMillis = 140)) + scaleOut(
            targetScale = 0.96f,
            animationSpec = tween(durationMillis = 140)
        )
    ) {
        val messageToShow = activeMessage ?: lastRenderedMessage ?: return@AnimatedVisibility
        AnimatedContent(
            targetState = messageToShow,
            transitionSpec = {
                (fadeIn(tween(150)) + slideInVertically(tween(170)) { it / 4 }) togetherWith
                    (fadeOut(tween(110)) + slideOutVertically(tween(110)) { -it / 4 })
            },
            label = "NeuSnackbarContent"
        ) { visuals ->
            NeuSnackbarPill(
                visuals = visuals,
                onDismiss = hostState::dismiss,
                onBoundsChanged = { bounds ->
                    hostState.snackbarBoundsInRoot = bounds
                }
            )
        }
    }
}

@Composable
private fun NeuSnackbarPill(
    visuals: NeuSnackbarVisuals,
    onDismiss: () -> Unit,
    onBoundsChanged: (Rect) -> Unit
) {
    val isDark = LocalAppThemeMode.current.isDark(isSystemInDarkTheme())
    val colors = AppTheme.colors
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()

    val offsetX = remember(visuals.id) { Animatable(0f) }
    val offsetY = remember(visuals.id) { Animatable(0f) }
    val dismissThresholdX = with(density) { 56.dp.toPx() }
    val dismissThresholdY = with(density) { 28.dp.toPx() }

    val containerColor = if (isDark) DarkSnackbarContainerColor else colors.textPrimary
    val contentColor = if (isDark) colors.textPrimary else LightSnackbarContentColor
    val borderColor = if (isDark) {
        colors.cardBorder.copy(alpha = 0.85f)
    } else {
        Color.White.copy(alpha = 0.08f)
    }
    val shadowColor = if (isDark) {
        Color.Black.copy(alpha = 0.55f)
    } else {
        colors.shadowDark.copy(alpha = 0.38f)
    }
    val (toneIcon, toneColor) = resolveToneVisuals(
        tone = visuals.tone,
        isDark = isDark,
        colors = colors
    )
    val pillShape = RoundedCornerShape(24.dp)

    val dragProgress = maxOf(
        (abs(offsetX.value) / (dismissThresholdX * 1.6f)).coerceIn(0f, 1f),
        (offsetY.value.coerceAtLeast(0f) / (dismissThresholdY * 1.8f)).coerceIn(0f, 1f)
    )

    Surface(
        modifier = Modifier
            .widthIn(min = 120.dp, max = 360.dp)
            .onGloballyPositioned { coordinates ->
                onBoundsChanged(coordinates.boundsInRoot())
            }
            .graphicsLayer {
                translationX = offsetX.value
                translationY = offsetY.value
                alpha = (1f - dragProgress * 0.65f).coerceIn(0.35f, 1f)
            }
            .shadow(
                elevation = if (isDark) 10.dp else 8.dp,
                shape = pillShape,
                ambientColor = shadowColor,
                spotColor = shadowColor
            )
            .semantics {
                liveRegion = LiveRegionMode.Polite
            }
            .pointerInput(visuals.id) {
                detectDragGestures(
                    onDragEnd = {
                        val shouldDismiss =
                            abs(offsetX.value) >= dismissThresholdX ||
                                offsetY.value >= dismissThresholdY
                        if (shouldDismiss) {
                            onDismiss()
                        } else {
                            coroutineScope.launch { offsetX.animateTo(0f, spring()) }
                            coroutineScope.launch { offsetY.animateTo(0f, spring()) }
                        }
                    },
                    onDragCancel = {
                        coroutineScope.launch { offsetX.animateTo(0f, spring()) }
                        coroutineScope.launch { offsetY.animateTo(0f, spring()) }
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        coroutineScope.launch {
                            offsetX.snapTo(offsetX.value + dragAmount.x)
                            offsetY.snapTo((offsetY.value + dragAmount.y).coerceAtLeast(-10f))
                        }
                    }
                )
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            ),
        shape = pillShape,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .background(
                        color = toneColor.copy(alpha = 0.18f),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = toneIcon,
                    contentDescription = null,
                    tint = toneColor,
                    modifier = Modifier.size(14.dp)
                )
            }
            Text(
                text = visuals.message,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = contentColor,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun resolveToneVisuals(
    tone: NeuSnackbarTone,
    isDark: Boolean,
    colors: AppColors
): Pair<ImageVector, Color> = when (tone) {
    NeuSnackbarTone.SUCCESS -> {
        Icons.Default.CheckCircleOutline to if (isDark) Color(0xFF34D399) else Color(0xFF22C55E)
    }
    NeuSnackbarTone.ERROR -> {
        Icons.Default.ErrorOutline to if (isDark) colors.error else Color(0xFFF87171)
    }
    NeuSnackbarTone.WARNING -> {
        Icons.Default.WarningAmber to if (isDark) colors.warning else Color(0xFFFBBF24)
    }
    NeuSnackbarTone.INFO -> {
        val infoTint = if (isDark) {
            colors.primary
        } else {
            lerp(colors.primary, Color.White, 0.22f)
        }
        Icons.Default.Info to infoTint
    }
}
