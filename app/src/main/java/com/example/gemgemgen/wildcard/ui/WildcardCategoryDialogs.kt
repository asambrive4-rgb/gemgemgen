// 역할: 와일드카드 파일의 카테고리 지정 다이얼로그와 카테고리 추가·이름 변경·순서 변경·삭제 관리 다이얼로그 UI를 제공합니다.
package com.example.gemgemgen.wildcard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gemgemgen.ui.rememberSyncedTextFieldState
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuButton
import com.example.gemgemgen.ui.theme.NeuInsetBed
import com.example.gemgemgen.ui.theme.NeuPillButton
import com.example.gemgemgen.ui.theme.NeuPillChip
import com.example.gemgemgen.ui.theme.appTextFieldColors
import com.example.gemgemgen.wildcard.domain.WildcardCategoryDefaults

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssignCategoryDialogContent(
    dialog: WildcardDialogType.AssignCategory,
    onSelectCategory: (fileName: String, category: String?) -> Unit,
    onManageCategories: () -> Unit,
    onDismiss: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "카테고리 지정",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = AppTheme.colors.textPrimary
            )
            Text(
                text = dialog.file.fileName.removeSuffix(".txt"),
                style = MaterialTheme.typography.bodySmall,
                color = AppTheme.colors.textSecondary
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            dialog.categories.forEach { category ->
                NeuPillChip(
                    text = category,
                    selected = dialog.currentCategory == category,
                    onClick = { onSelectCategory(dialog.file.fileName, category) },
                    shape = RoundedCornerShape(14.dp)
                )
            }
            NeuPillChip(
                text = WildcardCategoryDefaults.FILTER_UNCATEGORIZED,
                selected = dialog.currentCategory == null,
                onClick = { onSelectCategory(dialog.file.fileName, null) },
                shape = RoundedCornerShape(14.dp)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            NeuButton(
                onClick = onManageCategories,
                isPrimary = false,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f),
                contentModifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "카테고리 관리",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
            NeuButton(
                onClick = onDismiss,
                isPrimary = false,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f),
                contentModifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "닫기",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
internal fun ManageCategoriesDialogContent(
    dialog: WildcardDialogType.ManageCategories,
    onAddCategory: (String) -> Unit,
    onRenameCategory: (oldName: String, newName: String) -> Unit,
    onDeleteCategory: (String) -> Unit,
    onMoveCategory: (name: String, delta: Int) -> Unit,
    onDismiss: () -> Unit
) {
    var newCategoryName by remember { mutableStateOf("") }
    var editingTarget by remember { mutableStateOf<String?>(null) }
    var editingName by remember { mutableStateOf("") }

    val newCategoryState = rememberSyncedTextFieldState(
        value = newCategoryName,
        onValueChange = { newCategoryName = it }
    )

    fun submitNewCategory() {
        val trimmed = newCategoryState.text.toString().trim()
        if (trimmed.isNotBlank()) {
            onAddCategory(trimmed)
            newCategoryName = ""
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "카테고리 관리",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = AppTheme.colors.textPrimary
            )
            Text(
                text = "실제 파일은 이동하지 않으며, 삭제 시 파일은 '미분류'로 유지됩니다.",
                style = MaterialTheme.typography.bodySmall,
                fontSize = 11.sp,
                color = AppTheme.colors.textSecondary
            )
        }

        // 새 카테고리 추가 입력 줄
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                state = newCategoryState,
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                colors = appTextFieldColors(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                onKeyboardAction = { submitNewCategory() },
                placeholder = { Text("새 카테고리 이름", fontSize = 13.sp) }
            )
            NeuPillButton(
                onClick = ::submitNewCategory,
                enabled = newCategoryState.text.isNotBlank(),
                isHighlighted = true,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "추가",
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // 기존 카테고리 목록
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 280.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (dialog.categories.isEmpty()) {
                Text(
                    text = "등록된 카테고리가 없습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppTheme.colors.textSecondary,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                dialog.categories.forEachIndexed { index, category ->
                    val count = dialog.categoryCounts[category] ?: 0
                    val isEditing = editingTarget == category

                    NeuInsetBed(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (isEditing) {
                            val editState = rememberSyncedTextFieldState(
                                value = editingName,
                                onValueChange = { editingName = it },
                                resetKey = category
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                OutlinedTextField(
                                    state = editState,
                                    lineLimits = TextFieldLineLimits.SingleLine,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = appTextFieldColors(),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    onKeyboardAction = {
                                        val next = editState.text.toString().trim()
                                        if (next.isNotBlank()) onRenameCategory(category, next)
                                        editingTarget = null
                                    }
                                )
                                IconButton(
                                    onClick = {
                                        val next = editState.text.toString().trim()
                                        if (next.isNotBlank()) onRenameCategory(category, next)
                                        editingTarget = null
                                    },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "저장",
                                        tint = AppTheme.colors.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { editingTarget = null },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "취소",
                                        tint = AppTheme.colors.textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "$category ($count)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AppTheme.colors.textPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { onMoveCategory(category, -1) },
                                    enabled = index > 0,
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.KeyboardArrowUp,
                                        contentDescription = "위로 이동",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { onMoveCategory(category, 1) },
                                    enabled = index < dialog.categories.lastIndex,
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.KeyboardArrowDown,
                                        contentDescription = "아래로 이동",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        editingTarget = category
                                        editingName = category
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = "이름 변경",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { onDeleteCategory(category) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = "삭제",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        NeuButton(
            onClick = onDismiss,
            isPrimary = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
            contentModifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "완료",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
