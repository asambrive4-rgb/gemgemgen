// 역할: 반복 실행 횟수를 무테두리 증감 버튼과 길게 누르기 가속으로 조절하는 UI를 제공합니다.
package com.example.gemgemgen.automation.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gemgemgen.automation.domain.RepeatCountParser
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuInsetBed
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val STEPPER_HOLD_INITIAL_DELAY_MS = 380L
private const val STEPPER_REPEAT_SLOW_INTERVAL_MS = 120L
private const val STEPPER_REPEAT_MEDIUM_INTERVAL_MS = 70L
private const val STEPPER_REPEAT_FAST_INTERVAL_MS = 40L

@Composable
internal fun RepeatCountStepper(
    repeatCountText: String,
    onRepeatCountChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentVal = RepeatCountParser.parse(repeatCountText)

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        NeuInsetBed(
            shape = RoundedCornerShape(12.dp),
            backgroundColor = AppTheme.colors.insetBed
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 3.dp)
            ) {
                StepperButton(
                    symbol = "—",
                    contentDescriptionLabel = "반복 횟수 감소",
                    enabled = currentVal > 1,
                    onClick = { onRepeatCountChange((currentVal - 1).coerceAtLeast(1).toString()) }
                )

                Text(
                    text = repeatCountText,
                    modifier = Modifier
                        .widthIn(min = 32.dp)
                        .padding(horizontal = 4.dp),
                    color = AppTheme.colors.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    textAlign = TextAlign.Center
                )

                StepperButton(
                    symbol = "＋",
                    contentDescriptionLabel = "반복 횟수 증가",
                    enabled = currentVal < 999,
                    onClick = { onRepeatCountChange((currentVal + 1).coerceAtMost(999).toString()) }
                )
            }
        }
    }
}

@Composable
private fun StepperButton(
    symbol: String,
    contentDescriptionLabel: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val buttonShape = RoundedCornerShape(9.dp)
    val coroutineScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnClick by rememberUpdatedState(onClick)

    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(buttonShape)
            .indication(interactionSource, LocalIndication.current)
            .semantics {
                role = Role.Button
                contentDescription = contentDescriptionLabel
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = { offset ->
                        if (!currentEnabled) return@detectTapGestures
                        val press = PressInteraction.Press(offset)
                        interactionSource.emit(press)
                        var didRepeat = false
                        val repeatJob = coroutineScope.launch {
                            delay(STEPPER_HOLD_INITIAL_DELAY_MS)
                            var tick = 0
                            while (isActive && currentEnabled) {
                                if (!didRepeat) {
                                    didRepeat = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                                currentOnClick()
                                tick += 1
                                val nextDelay = when {
                                    tick < 6 -> STEPPER_REPEAT_SLOW_INTERVAL_MS
                                    tick < 14 -> STEPPER_REPEAT_MEDIUM_INTERVAL_MS
                                    else -> STEPPER_REPEAT_FAST_INTERVAL_MS
                                }
                                delay(nextDelay)
                            }
                        }
                        val released = try {
                            tryAwaitRelease()
                        } finally {
                            repeatJob.cancel()
                        }
                        interactionSource.emit(
                            if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press)
                        )
                        if (released && !didRepeat && currentEnabled) {
                            currentOnClick()
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(buttonShape)
                .background(
                    color = if (enabled) {
                        AppTheme.colors.card
                    } else {
                        AppTheme.colors.card.copy(alpha = 0.45f)
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = symbol,
                color = if (enabled) {
                    AppTheme.colors.primary
                } else {
                    AppTheme.colors.textSecondary.copy(alpha = 0.4f)
                },
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}
