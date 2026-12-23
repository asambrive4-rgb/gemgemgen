// 역할: 와일드카드 파일 목록을 내부 카테고리 탭·다단(Flow) 칩 및 접기/펼치기·검색 필터로 탐색하고 파일 관리 및 에디터 편집을 총괄하는 토스 스타일 메인 탭 화면 UI입니다.
package com.example.gemgemgen.wildcard.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import com.example.gemgemgen.ui.rememberSyncedTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gemgemgen.environment.domain.EnvironmentSetupInfo
import com.example.gemgemgen.environment.domain.EnvironmentStatus
import com.example.gemgemgen.ui.clearFocusOnOutsideTap
import com.example.gemgemgen.ui.rememberIsImeVisible
import com.example.gemgemgen.ui.theme.AppTheme
import com.example.gemgemgen.ui.theme.NeuCard
import com.example.gemgemgen.ui.theme.NeuDropdownMenu
import com.example.gemgemgen.ui.theme.NeuDropdownMenuDivider
import com.example.gemgemgen.ui.theme.NeuInsetBed
import com.example.gemgemgen.ui.theme.NeuPillButton
import com.example.gemgemgen.wildcard.domain.WildcardCategoryDefaults
import com.example.gemgemgen.wildcard.domain.WildcardCategoryPolicy
import com.example.gemgemgen.wildcard.domain.WildcardCategoryState
import com.example.gemgemgen.wildcard.domain.WildcardTextFile

@Composable
internal fun WildcardScreen(
    uiState: WildcardUiState,
    environmentStatus: EnvironmentStatus,
    environmentSetupInfo: EnvironmentSetupInfo,
    actions: WildcardScreenActions,
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    val editingText = uiState.editor.editingText
    val selectedFile = uiState.editor.selectedFile
    val isKeyboardVisible = rememberIsImeVisible()
    val isDirty = uiState.editor.hasUnsavedChanges
    val fileItems = remember(uiState.files, selectedFile?.id, isDirty, uiState.linkedFileNames) {
        uiState.files.map { file ->
            val isSelected = selectedFile?.id == file.id
            val isLinked = file.fileName in uiState.linkedFileNames
            WildcardFileUiItem(
                file = file,
                displayName = if (isSelected && isDirty) "${file.fileName} *" else file.fileName,
                isSelected = isSelected,
                isLinkedToAutocomplete = isLinked
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AppTheme.colors.canvas)
            .imePadding()
            .clearFocusOnOutsideTap {
                focusManager.clearFocus(force = true)
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1구역: Top Strip (카테고리 탭 + 파일 탭 목록 + 새 파일/삭제/더보기 버튼)
            FileTabsSection(
                fileItems = fileItems,
                categoryState = uiState.categoryState,
                selectedCategoryFilter = uiState.selectedCategoryFilter,
                onSelectCategoryFilter = actions::selectCategoryFilter,
                onFileClick = actions::selectFile,
                onFileLongClick = actions::requestAssignCategory,
                onManageCategories = actions::requestManageCategories,
                isFileOperationInProgress = uiState.isFileOperationInProgress,
                canCreateFile = uiState.canCreateFile,
                canDelete = uiState.canDelete,
                onRequestNewFile = actions::requestNewFile,
                onRequestDelete = actions::requestDeleteSelectedFile,
                environmentStatus = environmentStatus,
                setupInfo = environmentSetupInfo,
                onRefresh = actions::onRefresh,
                onSelectFolder = actions::onSelectFolder
            )

            // 2구역: 에디터 카드 (헤더 + 텍스트 입력창 일체화)
            val fileLabel = selectedFile?.fileName?.removeSuffix(".txt") ?: "선택된 파일 없음"
            val statusText = if (isDirty) "$fileLabel *" else fileLabel
            val editorCardShape = RoundedCornerShape(20.dp)

            NeuCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                shape = editorCardShape,
                elevation = 4.dp
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // 에디터 일체형 헤더 (부드러운 톤온톤 배경 띠)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                AppTheme.colors.primary.copy(alpha = 0.15f),
                                RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
                            )
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (uiState.isLineSelectionMode) {
                                "선택 ${uiState.selectedLineIndices.size}/${uiState.selectableLines.size}"
                            } else {
                                statusText
                            },
                            color = AppTheme.colors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        if (selectedFile != null && !uiState.isLineSelectionMode) {
                            val isLinked = uiState.isCurrentFileLinkedToAutocomplete
                            NeuPillButton(
                                onClick = { actions.toggleAutocompleteLink(selectedFile) },
                                enabled = !uiState.isFileOperationInProgress,
                                isHighlighted = isLinked,
                                containerColor = if (isLinked) {
                                    AppTheme.colors.wildcardItemPrimary.copy(alpha = 0.15f)
                                } else {
                                    AppTheme.colors.insetBed
                                },
                                contentColor = if (isLinked) {
                                    AppTheme.colors.wildcardItemPrimary
                                } else {
                                    AppTheme.colors.textSecondary
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 36.dp)
                                    .padding(end = 4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Bookmarks,
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (isLinked) "상용구 연동 됨" else "상용구 연동",
                                    fontSize = 11.sp,
                                    fontWeight = if (isLinked) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                            NeuPillButton(
                                onClick = actions.classify::requestClassify,
                                enabled = uiState.canRequestClassify,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.padding(end = 4.dp)
                            ) {
                                Text(
                                    text = "분류",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            NeuPillButton(
                                onClick = actions::enterLineSelectionMode,
                                enabled = uiState.canEnterLineSelectionMode,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.padding(end = 4.dp)
                            ) {
                                Text(
                                    text = "선택",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            NeuPillButton(
                                onClick = actions::requestRenameSelectedFile,
                                enabled = !uiState.isFileOperationInProgress && !uiState.classify.isClassifying,
                                contentPadding = PaddingValues(0.dp),
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = "이름 수정",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        if (uiState.isLineSelectionMode) {
                            NeuPillButton(
                                onClick = actions::exitLineSelectionMode,
                                enabled = uiState.canExitLineSelectionMode,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = "편집으로",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    if (uiState.isLineSelectionMode) {
                        LineSelectionList(
                            lines = uiState.selectableLines,
                            selectedIndices = uiState.selectedLineIndices,
                            onToggle = actions::toggleLineSelection,
                            enabled = !uiState.isFileOperationInProgress,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    } else {
                        WildcardEditorTextField(
                            fileKey = selectedFile?.id,
                            editingText = editingText,
                            canEditText = uiState.canEditText,
                            onTextChange = actions::onTextChange,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }
                }
            }

            // 3구역: 고정형 하단 액션 버튼 바
            if (uiState.isLineSelectionMode) {
                LineSelectionActionBar(
                    uiState = uiState,
                    onSelectAll = actions::selectAllLines,
                    onDeselectAll = actions::deselectAllLines,
                    onCompose = actions::composeDynamicPromptToClipboard,
                    onDeriveFile = actions::requestDeriveFile,
                    onExit = actions::exitLineSelectionMode
                )
            } else {
                ActionButtonsBar(
                    uiState = uiState,
                    onSave = actions::onSaveFile,
                    onPaste = actions::pasteFromClipboard,
                    onPasteBelow = actions::pasteBelowFromClipboard,
                    onCopy = actions::copyToClipboard,
                    onUndo = actions::undoClipboardEdit
                )
            }



            if (uiState.message.isNotBlank()) {
                Text(
                    text = uiState.message,
                    color = AppTheme.colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            if (uiState.error.isNotBlank()) {
                Text(
                    text = uiState.error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }

    val activeDialog = deriveActiveWildcardDialog(uiState)
    if (activeDialog !is WildcardDialogType.None) {
        WildcardDialogHost(
            activeDialog = activeDialog,
            isFileOperationInProgress = uiState.isFileOperationInProgress,
            actions = actions
        )
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun FileTabsSection(
    fileItems: List<WildcardFileUiItem>,
    categoryState: WildcardCategoryState,
    selectedCategoryFilter: String,
    onSelectCategoryFilter: (String) -> Unit,
    onFileClick: (WildcardTextFile) -> Unit,
    onFileLongClick: (WildcardTextFile) -> Unit,
    onManageCategories: () -> Unit,
    isFileOperationInProgress: Boolean,
    canCreateFile: Boolean,
    canDelete: Boolean,
    onRequestNewFile: () -> Unit,
    onRequestDelete: () -> Unit,
    environmentStatus: EnvironmentStatus,
    setupInfo: EnvironmentSetupInfo,
    onRefresh: () -> Unit,
    onSelectFolder: () -> Unit
) {
    var isExpanded by rememberSaveable { mutableStateOf(true) }
    var isSearchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var isMoreMenuOpen by remember { mutableStateOf(false) }

    val hasFolderIssue = !environmentStatus.isWildcardDirectoryAccessible || !environmentStatus.isWildcardDirectoryWritable
    val folderPathDesc = WildcardFolderPathFormatter.summaryPath(setupInfo.wildcardDirectoryPath)

    val allFiles = remember(fileItems) { fileItems.map { it.file } }
    val uncategorizedCount = remember(allFiles, categoryState) {
        WildcardCategoryPolicy.countFiles(
            allFiles,
            categoryState,
            WildcardCategoryDefaults.FILTER_UNCATEGORIZED
        )
    }
    val categoryTabs = remember(allFiles, categoryState, uncategorizedCount, selectedCategoryFilter) {
        buildList {
            add(WildcardCategoryDefaults.FILTER_ALL to allFiles.size)
            categoryState.categories.forEach { category ->
                add(category to WildcardCategoryPolicy.countFiles(allFiles, categoryState, category))
            }
            if (uncategorizedCount > 0 || selectedCategoryFilter == WildcardCategoryDefaults.FILTER_UNCATEGORIZED) {
                add(WildcardCategoryDefaults.FILTER_UNCATEGORIZED to uncategorizedCount)
            }
        }
    }

    val filteredItems = remember(fileItems, categoryState, selectedCategoryFilter, searchQuery) {
        val byCategory = when (selectedCategoryFilter) {
            WildcardCategoryDefaults.FILTER_ALL -> fileItems
            WildcardCategoryDefaults.FILTER_UNCATEGORIZED -> fileItems.filter {
                WildcardCategoryPolicy.categoryOf(categoryState, it.file.fileName) == null
            }
            else -> if (selectedCategoryFilter !in categoryState.categories) {
                fileItems
            } else {
                fileItems.filter {
                    WildcardCategoryPolicy.categoryOf(categoryState, it.file.fileName) == selectedCategoryFilter
                }
            }
        }
        if (searchQuery.isBlank()) {
            byCategory
        } else {
            val query = searchQuery.trim()
            byCategory.filter {
                it.file.fileName.contains(query, ignoreCase = true)
            }
        }
    }

    NeuCard(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(),
        shape = RoundedCornerShape(18.dp),
        elevation = 3.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 헤더: [파일 목록 (N) ▼/▲]  ...  [검색 🔍] [새 파일 ➕] [삭제 🗑️] [더보기 ⋮]
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // 좌측: 라벨 + 접기/펼치기 토글
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { isExpanded = !isExpanded }
                        .padding(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "와일드카드 (${fileItems.size})",
                        color = AppTheme.colors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (isFileOperationInProgress) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = AppTheme.colors.primary
                        )
                    }
                    Icon(
                        imageVector = if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = if (isExpanded) "접기" else "펼치기",
                        tint = AppTheme.colors.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // 우측 액션 버튼들 (검색, 새 파일, 삭제, 더보기)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    FileTabIconActionButton(
                        icon = Icons.Default.Search,
                        contentDescription = "검색",
                        enabled = fileItems.isNotEmpty(),
                        activeTint = if (isSearchActive) AppTheme.colors.primary else AppTheme.colors.textSecondary,
                        onClick = {
                            isSearchActive = !isSearchActive
                            if (!isSearchActive) searchQuery = ""
                            if (isSearchActive) isExpanded = true
                        }
                    )
                    FileTabIconActionButton(
                        icon = Icons.Default.Add,
                        contentDescription = "새 파일",
                        enabled = canCreateFile,
                        activeTint = AppTheme.colors.primary,
                        onClick = onRequestNewFile
                    )
                    FileTabIconActionButton(
                        icon = Icons.Default.Delete,
                        contentDescription = "삭제",
                        enabled = canDelete,
                        activeTint = MaterialTheme.colorScheme.error,
                        onClick = onRequestDelete
                    )
                    Box {
                        FileTabIconActionButton(
                            icon = Icons.Default.MoreVert,
                            contentDescription = "더보기",
                            enabled = true,
                            activeTint = if (hasFolderIssue) MaterialTheme.colorScheme.error else AppTheme.colors.textSecondary,
                            onClick = { isMoreMenuOpen = true }
                        )

                        NeuDropdownMenu(
                            expanded = isMoreMenuOpen,
                            onDismissRequest = { isMoreMenuOpen = false }
                        ) {
                            Column(
                                modifier = Modifier
                                    .padding(horizontal = 14.dp, vertical = 8.dp)
                                    .widthIn(max = 240.dp)
                            ) {
                                Text(
                                    text = "와일드카드 저장소",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AppTheme.colors.textSecondary,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = folderPathDesc,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AppTheme.colors.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (!environmentStatus.isWildcardDirectoryAccessible) {
                                    Text(
                                        text = "와일드카드 폴더를 선택해주세요.",
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                } else if (!environmentStatus.isWildcardDirectoryWritable) {
                                    Text(
                                        text = "파일 편집을 위해 폴더를 다시 선택해주세요.",
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                            NeuDropdownMenuDivider()
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (setupInfo.wildcardDirectoryPath.isBlank()) "폴더 선택" else "폴더 변경",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = AppTheme.colors.textPrimary
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.FolderOpen,
                                        contentDescription = null,
                                        tint = AppTheme.colors.textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                enabled = !isFileOperationInProgress,
                                onClick = {
                                    isMoreMenuOpen = false
                                    onSelectFolder()
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "카테고리 관리",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = AppTheme.colors.textPrimary
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Label,
                                        contentDescription = null,
                                        tint = AppTheme.colors.textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                enabled = !isFileOperationInProgress,
                                onClick = {
                                    isMoreMenuOpen = false
                                    onManageCategories()
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "새로고침",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = AppTheme.colors.textPrimary
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = null,
                                        tint = AppTheme.colors.textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                enabled = !isFileOperationInProgress,
                                onClick = {
                                    isMoreMenuOpen = false
                                    onRefresh()
                                }
                            )
                        }
                    }
                }
            }

            // 인셋 검색창 (검색 활성화 시 노출)
            if (isSearchActive) {
                NeuInsetBed(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = AppTheme.colors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        val searchQueryState = rememberSyncedTextFieldState(
                            value = searchQuery,
                            onValueChange = { searchQuery = it }
                        )
                        BasicTextField(
                            state = searchQueryState,
                            modifier = Modifier.weight(1f),
                            lineLimits = TextFieldLineLimits.SingleLine,
                            textStyle = TextStyle(
                                color = AppTheme.colors.textPrimary,
                                fontSize = 13.sp
                            ),
                            cursorBrush = SolidColor(AppTheme.colors.primary),
                            decorator = { innerTextField ->
                                if (searchQueryState.text.isEmpty()) {
                                    Text(
                                        text = "파일명 검색...",
                                        color = AppTheme.colors.textSecondary.copy(alpha = 0.6f),
                                        fontSize = 13.sp
                                    )
                                }
                                innerTextField()
                            }
                        )
                        if (searchQuery.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clickable { searchQuery = "" },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "검색어 지우기",
                                    tint = AppTheme.colors.textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 카테고리 탭 바: 배경 없는 언더라인 탭 + 구분선으로 파일 칩과 명확히 분리
            if (fileItems.isNotEmpty()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        items(
                            items = categoryTabs,
                            key = { it.first }
                        ) { (name, count) ->
                            WildcardCategoryTab(
                                name = name,
                                count = count,
                                selected = selectedCategoryFilter == name,
                                enabled = !isFileOperationInProgress,
                                onClick = { onSelectCategoryFilter(name) }
                            )
                        }
                    }
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = AppTheme.colors.textSecondary.copy(alpha = 0.14f)
                    )
                }
            }

            // 칩 목록 영역
            if (fileItems.isEmpty()) {
                Text(
                    text = "표시할 txt 파일이 없습니다.",
                    color = AppTheme.colors.textSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else if (filteredItems.isEmpty()) {
                val emptyText = if (searchQuery.isNotBlank()) {
                    "'$searchQuery' 일치하는 파일이 없습니다."
                } else {
                    "'$selectedCategoryFilter' 카테고리에 파일이 없습니다."
                }
                Text(
                    text = emptyText,
                    color = AppTheme.colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            } else if (isExpanded) {
                // 펼침 상태: FlowRow 다단 칩 (최대 높이 160dp 내 스크롤, 길게 누르면 카테고리 지정)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 160.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        filteredItems.forEach { item ->
                            key(item.file.id) {
                                val baseName = item.displayName.removeSuffix(".txt")
                                val label = if (item.isLinkedToAutocomplete) "🔖 $baseName" else baseName
                                WildcardFileChip(
                                    text = label,
                                    selected = item.isSelected,
                                    enabled = !isFileOperationInProgress,
                                    onClick = { onFileClick(item.file) },
                                    onLongClick = { onFileLongClick(item.file) }
                                )
                            }
                        }
                    }
                }
            } else {
                // 접힘 상태: 가로 1줄 스크롤 (길게 누르면 카테고리 지정)
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(
                        items = filteredItems,
                        key = { it.file.id }
                    ) { item ->
                        val baseName = item.displayName.removeSuffix(".txt")
                        val label = if (item.isLinkedToAutocomplete) "🔖 $baseName" else baseName
                        WildcardFileChip(
                            text = label,
                            selected = item.isSelected,
                            enabled = !isFileOperationInProgress,
                            onClick = { onFileClick(item.file) },
                            onLongClick = { onFileLongClick(item.file) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WildcardCategoryTab(
    name: String,
    count: Int,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val labelColor = if (selected) {
        AppTheme.colors.primary
    } else {
        AppTheme.colors.textSecondary
    }
    val countColor = if (selected) {
        AppTheme.colors.primary.copy(alpha = 0.78f)
    } else {
        AppTheme.colors.textSecondary.copy(alpha = 0.55f)
    }

    Column(
        modifier = Modifier
            .width(IntrinsicSize.Max)
            .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp)
            .padding(top = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = name,
                color = labelColor,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1
            )
            Text(
                text = "$count",
                color = countColor,
                fontSize = 10.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.5.dp)
                .background(
                    color = if (selected) AppTheme.colors.primary else Color.Transparent,
                    shape = RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp)
                )
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WildcardFileChip(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val containerColor = if (selected) AppTheme.colors.primary else AppTheme.colors.insetBed
    val contentColor = if (selected) AppTheme.colors.onPrimary else AppTheme.colors.textSecondary
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(containerColor)
            .combinedClickable(
                enabled = enabled,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = contentColor,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun FileTabIconActionButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    activeTint: Color,
    onClick: () -> Unit
) {
    val actionBtnShape = RoundedCornerShape(10.dp)
    val bgColor = if (enabled) {
        activeTint.copy(alpha = 0.14f)
    } else {
        AppTheme.colors.insetBed.copy(alpha = 0.6f)
    }
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(actionBtnShape)
            .background(bgColor)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) activeTint else AppTheme.colors.textSecondary.copy(alpha = 0.4f),
            modifier = Modifier.size(20.dp)
        )
    }
}

