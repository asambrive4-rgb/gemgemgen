// 역할: 와일드카드 관리 화면 표시용 UI 상태와 다이얼로그 모델을 정의합니다.
package com.example.gemgemgen.wildcard.ui

import com.example.gemgemgen.wildcard.domain.WildcardCategoryDefaults
import com.example.gemgemgen.wildcard.domain.WildcardCategoryState
import com.example.gemgemgen.wildcard.domain.WildcardEditorSession
import com.example.gemgemgen.wildcard.domain.WildcardTextFile

internal const val WILDCARD_FILE_OPERATION_IN_PROGRESS_MESSAGE =
    "파일 작업이 진행 중입니다. 잠시만 기다려주세요."

data class WildcardFileUiItem(
    val file: WildcardTextFile,
    val displayName: String,
    val isSelected: Boolean,
    val isLinkedToAutocomplete: Boolean = false
)

data class WildcardUiState(
    val files: List<WildcardTextFile> = emptyList(),
    val editor: WildcardEditorSession = WildcardEditorSession(),
    val canModifyFiles: Boolean = false,
    val message: String = "",
    val error: String = "",
    val isFileOperationInProgress: Boolean = false,
    val pendingAction: WildcardPendingAction? = null,
    val showNewFileDialog: Boolean = false,
    val newFileName: String = "",
    val showDeleteConfirm: Boolean = false,
    val showRenameDialog: Boolean = false,
    val renameFileName: String = "",
    val showDeriveFileDialog: Boolean = false,
    val deriveFileName: String = "",
    /** 줄 선택 모드 (다이나믹 프롬프트 구성). */
    val isLineSelectionMode: Boolean = false,
    /** [selectableLines] 인덱스 집합. 파일 순서로 조립한다. */
    val selectedLineIndices: Set<Int> = emptySet(),
    val classify: WildcardClassifyUiState = WildcardClassifyUiState(),
    /** 상용구 자동완성 칩 연동 대상 와일드카드 파일명 집합 */
    val linkedFileNames: Set<String> = emptySet(),
    /** 내부 탭 카테고리 목록 및 파일별 카테고리 매핑 */
    val categoryState: WildcardCategoryState = WildcardCategoryState(),
    /** 현재 선택된 카테고리 필터 ('전체', '미분류' 또는 사용자 카테고리명) */
    val selectedCategoryFilter: String = WildcardCategoryDefaults.FILTER_ALL,
    /** 카테고리 지정 다이얼로그 대상 파일 (null이면 닫힘) */
    val categoryAssignTarget: WildcardTextFile? = null,
    val showCategoryManageDialog: Boolean = false
) {
    val selectableLines: List<String>
        get() = editor.selectableLines

    val isCurrentFileLinkedToAutocomplete: Boolean
        get() = editor.selectedFile?.let { it.fileName in linkedFileNames } ?: false

    val canCreateFile: Boolean
        get() = canModifyFiles && !isFileOperationInProgress && !isLineSelectionMode && !classify.isBusy

    val canSave: Boolean
        get() = canModifyFiles && editor.selectedFile != null && !isFileOperationInProgress &&
            !isLineSelectionMode && !classify.isClassifying

    val canDelete: Boolean
        get() = canModifyFiles && editor.selectedFile != null && !isFileOperationInProgress &&
            !isLineSelectionMode && !classify.isBusy

    val canPaste: Boolean
        get() = canModifyFiles && editor.selectedFile != null && !isFileOperationInProgress &&
            !isLineSelectionMode && !classify.isClassifying

    val canCopy: Boolean
        get() = editor.selectedFile != null && !isFileOperationInProgress &&
            !isLineSelectionMode && !classify.isClassifying

    val canEditText: Boolean
        get() = canModifyFiles && editor.selectedFile != null && !isFileOperationInProgress &&
            !isLineSelectionMode && !classify.isClassifying && classify.classifyPreview == null

    val canUndo: Boolean
        get() = canModifyFiles && editor.undoStack.isNotEmpty() && !isFileOperationInProgress &&
            !isLineSelectionMode && !classify.isClassifying

    val canEnterLineSelectionMode: Boolean
        get() = editor.selectedFile != null && !isFileOperationInProgress &&
            !isLineSelectionMode && !classify.isBusy

    val canExitLineSelectionMode: Boolean
        get() = isLineSelectionMode && !isFileOperationInProgress && !classify.isClassifying

    val canSelectAllLines: Boolean
        get() = isLineSelectionMode &&
            selectableLines.isNotEmpty() &&
            selectedLineIndices.size < selectableLines.size &&
            !isFileOperationInProgress

    val canDeselectAllLines: Boolean
        get() = isLineSelectionMode && selectedLineIndices.isNotEmpty() && !isFileOperationInProgress

    val canComposeDynamicPrompt: Boolean
        get() = isLineSelectionMode && selectedLineIndices.isNotEmpty() && !isFileOperationInProgress

    val canDeriveFile: Boolean
        get() = canModifyFiles && isLineSelectionMode && selectedLineIndices.isNotEmpty() && !isFileOperationInProgress

    val canRequestClassify: Boolean
        get() = canModifyFiles &&
            editor.selectedFile != null &&
            editor.hasSelectableLines &&
            !isFileOperationInProgress &&
            !isLineSelectionMode &&
            !classify.isBusy

    /** 기준 입력 다이얼로그 또는 미리보기에서 전체 재분류 가능 */
    val canRunClassify: Boolean
        get() = classify.canRunClassify(isFileOperationInProgress)

    val canRerunClassifyFromPreview: Boolean
        get() = classify.classifyPreview != null && canRunClassify

    val canSaveClassifyResult: Boolean
        get() = classify.canSaveClassifyResult(canModifyFiles, isFileOperationInProgress)
}

sealed interface WildcardPendingAction {
    data class OpenFile(val file: WildcardTextFile) : WildcardPendingAction
    data object CreateFile : WildcardPendingAction
    data object SelectFolder : WildcardPendingAction
}
