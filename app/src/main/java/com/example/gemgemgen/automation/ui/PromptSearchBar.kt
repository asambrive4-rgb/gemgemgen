// 역할: 프롬프트 에디터 내 TextFieldState 기반 무테두리 인셋 텍스트 검색·바꾸기(Find & Replace) 바와 일치 항목 이동 네비게이션 UI를 제공합니다.
package com.example.gemgemgen.automation.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.gemgemgen.ui.rememberSyncedTextFieldState
import com.example.gemgemgen.ui.theme.AppTheme

@Composable
internal fun PromptSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    matchCount: Int,
    currentMatchIndex: Int,
    onNavigateNext: () -> Unit,
    onNavigatePrevious: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    replaceQuery: String = "",
    onReplaceQueryChange: (String) -> Unit = {},
    isReplaceExpanded: Boolean = false,
    onToggleReplaceExpanded: () -> Unit = {},
    onReplaceCurrent: () -> Unit = {},
    onReplaceAll: () -> Unit = {}
) {
    val queryState = rememberSyncedTextFieldState(
        value = query,
        onValueChange = onQueryChange
    )
    val replaceQueryState = rememberSyncedTextFieldState(
        value = replaceQuery,
        onValueChange = onReplaceQueryChange
    )
    val queryFocusRequester = remember { FocusRequester() }
    val replaceFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        queryFocusRequester.requestFocus()
    }

    LaunchedEffect(isReplaceExpanded) {
        if (isReplaceExpanded && queryState.text.isNotEmpty()) {
            replaceFocusRequester.requestFocus()
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = AppTheme.colors.insetBed
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = AppTheme.colors.accent,
                    modifier = Modifier.size(18.dp)
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (queryState.text.isEmpty()) {
                        Text(
                            text = "문구 찾기...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppTheme.colors.textSecondary.copy(alpha = 0.6f),
                            maxLines = 1
                        )
                    }
                    BasicTextField(
                        state = queryState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = AppTheme.colors.textPrimary
                        ),
                        cursorBrush = SolidColor(AppTheme.colors.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        onKeyboardAction = { onNavigateNext() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(queryFocusRequester)
                    )
                }

                if (queryState.text.isNotEmpty()) {
                    IconButton(
                        onClick = { onQueryChange("") },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "검색어 지우기",
                            tint = AppTheme.colors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                val countText = if (queryState.text.isEmpty() || matchCount == 0) {
                    "0/0"
                } else {
                    "${currentMatchIndex + 1}/$matchCount"
                }
                Text(
                    text = countText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (matchCount > 0) AppTheme.colors.primary else AppTheme.colors.textSecondary,
                    fontWeight = FontWeight.Bold
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    IconButton(
                        onClick = onNavigatePrevious,
                        enabled = matchCount > 0,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowUp,
                            contentDescription = "이전 일치 항목",
                            tint = if (matchCount > 0) AppTheme.colors.textPrimary else AppTheme.colors.textSecondary.copy(alpha = 0.3f),
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    IconButton(
                        onClick = onNavigateNext,
                        enabled = matchCount > 0,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "다음 일치 항목",
                            tint = if (matchCount > 0) AppTheme.colors.textPrimary else AppTheme.colors.textSecondary.copy(alpha = 0.3f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (isReplaceExpanded) {
                                AppTheme.colors.primary.copy(alpha = 0.15f)
                            } else {
                                AppTheme.colors.insetBed
                            }
                        )
                        .clickable(onClick = onToggleReplaceExpanded)
                        .semantics {
                            role = Role.Button
                            contentDescription = if (isReplaceExpanded) "바꾸기 닫기" else "바꾸기 펼치기"
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.FindReplace,
                        contentDescription = null,
                        tint = if (isReplaceExpanded) AppTheme.colors.primary else AppTheme.colors.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "찾기 닫기",
                        tint = AppTheme.colors.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            AnimatedVisibility(
                visible = isReplaceExpanded,
                enter = fadeIn(tween(150)) + expandVertically(tween(150)),
                exit = fadeOut(tween(100)) + shrinkVertically(tween(100))
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = AppTheme.colors.textSecondary.copy(alpha = 0.14f)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SwapHoriz,
                            contentDescription = null,
                            tint = AppTheme.colors.primary,
                            modifier = Modifier.size(18.dp)
                        )

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 4.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (replaceQueryState.text.isEmpty()) {
                                Text(
                                    text = "바꿀 문구...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AppTheme.colors.textSecondary.copy(alpha = 0.6f),
                                    maxLines = 1
                                )
                            }
                            BasicTextField(
                                state = replaceQueryState,
                                lineLimits = TextFieldLineLimits.SingleLine,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = AppTheme.colors.textPrimary
                                ),
                                cursorBrush = SolidColor(AppTheme.colors.primary),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                onKeyboardAction = {
                                    if (matchCount > 0) {
                                        onReplaceCurrent()
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(replaceFocusRequester)
                            )
                        }

                        if (replaceQueryState.text.isNotEmpty()) {
                            IconButton(
                                onClick = { onReplaceQueryChange("") },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "바꿀 문구 지우기",
                                    tint = AppTheme.colors.textSecondary,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }

                        val canReplace = queryState.text.isNotEmpty() && matchCount > 0

                        ReplaceActionPillButton(
                            text = "바꾸기",
                            enabled = canReplace,
                            isPrimary = false,
                            onClick = onReplaceCurrent
                        )

                        ReplaceActionPillButton(
                            text = "모두 바꾸기",
                            enabled = canReplace,
                            isPrimary = true,
                            onClick = onReplaceAll
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplaceActionPillButton(
    text: String,
    enabled: Boolean,
    isPrimary: Boolean,
    onClick: () -> Unit
) {
    val bgColor = when {
        !enabled -> AppTheme.colors.textSecondary.copy(alpha = 0.08f)
        isPrimary -> AppTheme.colors.primary
        else -> AppTheme.colors.primary.copy(alpha = 0.14f)
    }
    val textColor = when {
        !enabled -> AppTheme.colors.textSecondary.copy(alpha = 0.4f)
        isPrimary -> AppTheme.colors.onPrimary
        else -> AppTheme.colors.primary
    }

    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp)
            .semantics { role = Role.Button },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = textColor,
            maxLines = 1,
            softWrap = false
        )
    }
}
