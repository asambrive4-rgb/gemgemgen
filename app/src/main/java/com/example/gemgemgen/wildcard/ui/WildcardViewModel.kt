// 역할: 와일드카드 세트·단어 편집, 폴더 관리, 카테고리 필터/편집, 상용구 자동완성 칩 연동 토글 및 자동완성 후보 기반 파일 즉시 열기, AI 분류 조율 및 화면 액션 처리를 총괄하는 뷰모델입니다.
package com.example.gemgemgen.wildcard.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.gemgemgen.core.credential.usecase.ManageGeminiApiKeysUseCase
import com.example.gemgemgen.core.ClipboardGateway
import com.example.gemgemgen.wildcard.domain.WildcardCategoryDefaults
import com.example.gemgemgen.wildcard.domain.WildcardCategoryPolicy
import com.example.gemgemgen.wildcard.domain.WildcardCategoryState
import com.example.gemgemgen.wildcard.domain.WildcardDynamicPromptComposer
import com.example.gemgemgen.wildcard.domain.WildcardEditorSession
import com.example.gemgemgen.wildcard.domain.WildcardTextEditPolicy
import com.example.gemgemgen.wildcard.domain.WildcardTextEditResult
import com.example.gemgemgen.wildcard.domain.WildcardTextFile
import com.example.gemgemgen.wildcard.usecase.ClassifyWildcardLinesUseCase
import com.example.gemgemgen.wildcard.usecase.FolderSelectionResult
import com.example.gemgemgen.wildcard.usecase.ManageWildcardFilesUseCase
import com.example.gemgemgen.wildcard.usecase.SaveWildcardClassifyResultUseCase
import com.example.gemgemgen.wildcard.usecase.WildcardCategoryRepository
import com.example.gemgemgen.wildcard.usecase.WildcardFolderRepository
import com.example.gemgemgen.wildcard.usecase.WildcardLinkedFilesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class WildcardViewModel(
    private val manageWildcardFiles: ManageWildcardFilesUseCase,
    private val clipboardGateway: ClipboardGateway,
    classifyWildcardLines: ClassifyWildcardLinesUseCase,
    saveWildcardClassifyResult: SaveWildcardClassifyResultUseCase,
    analysisKeyManager: ManageGeminiApiKeysUseCase,
    coroutineScope: CoroutineScope? = null,
    private val saveWildcardFolder: WildcardFolderRepository,
    private val linkedFilesRepository: WildcardLinkedFilesRepository? = null,
    private val categoryRepository: WildcardCategoryRepository? = null
) : ViewModel(), WildcardScreenActions {
    private val scope = coroutineScope ?: viewModelScope
    private val _uiState = MutableStateFlow(WildcardUiState())
    val uiState: StateFlow<WildcardUiState> = _uiState.asStateFlow()

    val classifyCoordinator: WildcardClassifyCoordinator =
        WildcardClassifyCoordinator(
            classifyWildcardLines = classifyWildcardLines,
            saveWildcardClassifyResult = saveWildcardClassifyResult,
            analysisKeyManager = analysisKeyManager,
            scope = scope,
            currentState = { _uiState.value },
            updateState = { transform -> _uiState.update(transform) },
            onFilesSaved = {
                val workspace = manageWildcardFiles.refreshWorkspace(
                    selectedFile = _uiState.value.editor.selectedFile,
                    openFirstFile = false
                )
                _uiState.update { it.copy(files = workspace.files) }
            },
            beginFileOperation = ::beginFileOperation,
            endFileOperation = ::endFileOperation
        )

    override val classify: WildcardClassifyActions
        get() = classifyCoordinator


    init {
        refreshFiles(openFirstFile = true)
        observeLinkedFiles()
        observeCategoryState()
    }

    private fun observeLinkedFiles() {
        linkedFilesRepository?.let { repo ->
            scope.launch {
                repo.observeLinkedFileNames().collect { linked ->
                    _uiState.update { it.copy(linkedFileNames = linked) }
                }
            }
        }
    }

    private fun observeCategoryState() {
        categoryRepository?.let { repo ->
            scope.launch {
                repo.observeCategoryState().collect { categoryState ->
                    _uiState.update { state ->
                        val nextFilter = if (
                            state.selectedCategoryFilter == WildcardCategoryDefaults.FILTER_ALL ||
                            state.selectedCategoryFilter == WildcardCategoryDefaults.FILTER_UNCATEGORIZED ||
                            state.selectedCategoryFilter in categoryState.categories
                        ) {
                            state.selectedCategoryFilter
                        } else {
                            WildcardCategoryDefaults.FILTER_ALL
                        }
                        state.copy(
                            categoryState = categoryState,
                            selectedCategoryFilter = nextFilter
                        )
                    }
                }
            }
        }
    }

    private fun updateCategoryState(transform: (WildcardCategoryState) -> WildcardCategoryState) {
        val current = _uiState.value.categoryState
        val next = transform(current)
        if (next == current) return
        _uiState.update { state ->
            val nextFilter = if (
                state.selectedCategoryFilter == WildcardCategoryDefaults.FILTER_ALL ||
                state.selectedCategoryFilter == WildcardCategoryDefaults.FILTER_UNCATEGORIZED ||
                state.selectedCategoryFilter in next.categories
            ) {
                state.selectedCategoryFilter
            } else {
                WildcardCategoryDefaults.FILTER_ALL
            }
            state.copy(
                categoryState = next,
                selectedCategoryFilter = nextFilter
            )
        }
        categoryRepository?.let { repo ->
            scope.launch {
                runCatching { repo.saveCategoryState(next) }
            }
        }
    }

    fun onFolderAccessChanged(canModifyFiles: Boolean) {
        if (uiState.value.canModifyFiles == canModifyFiles) return
        _uiState.update { it.copy(canModifyFiles = canModifyFiles) }
    }

    fun trimForInactiveTab() {
        classifyCoordinator.cancelJob()
        _uiState.update { state ->
            val trimmed = state.editor.trimForInactiveTab()
            val isAlreadyTrimmed = trimmed == state.editor && !state.isLineSelectionMode && !state.classify.isBusy
            if (isAlreadyTrimmed) return@update state
            state.copy(
                editor = trimmed,
                isLineSelectionMode = false,
                selectedLineIndices = emptySet(),
                classify = WildcardClassifyUiState(),
                message = "",
                error = ""
            )
        }
    }

    override fun enterLineSelectionMode() {
        val state = uiState.value
        if (state.isFileOperationInProgress) return notifyFileOperationInProgress()
        if (state.isLineSelectionMode) return
        state.editor.selectedFile ?: return showError("먼저 txt 파일을 선택하거나 새로 만들어주세요.")
        _uiState.update {
            it.copy(isLineSelectionMode = true, selectedLineIndices = emptySet(), message = "", error = "")
        }
    }

    override fun exitLineSelectionMode() {
        if (!uiState.value.isLineSelectionMode) return
        _uiState.update {
            it.copy(
                isLineSelectionMode = false,
                selectedLineIndices = emptySet(),
                showDeriveFileDialog = false,
                deriveFileName = "",
                message = "",
                error = ""
            )
        }
    }

    override fun toggleLineSelection(index: Int) {
        val state = uiState.value
        if (!state.isLineSelectionMode || index !in state.selectableLines.indices) return
        if (state.isFileOperationInProgress) return notifyFileOperationInProgress()
        _uiState.update {
            val next = if (index in it.selectedLineIndices) it.selectedLineIndices - index else it.selectedLineIndices + index
            it.copy(selectedLineIndices = next, message = "", error = "")
        }
    }

    override fun selectAllLines() {
        val state = uiState.value
        if (!state.isLineSelectionMode || state.selectableLines.isEmpty()) return
        if (state.isFileOperationInProgress) return notifyFileOperationInProgress()
        _uiState.update { it.copy(selectedLineIndices = state.selectableLines.indices.toSet(), message = "", error = "") }
    }

    override fun deselectAllLines() {
        val state = uiState.value
        if (!state.isLineSelectionMode) return
        if (state.isFileOperationInProgress) return notifyFileOperationInProgress()
        _uiState.update { it.copy(selectedLineIndices = emptySet(), message = "", error = "") }
    }

    override fun composeDynamicPromptToClipboard() {
        val state = uiState.value
        if (!state.isLineSelectionMode) return
        if (state.isFileOperationInProgress) return notifyFileOperationInProgress()
        when (val result = WildcardDynamicPromptComposer.composeFromIndices(state.selectableLines, state.selectedLineIndices)) {
            WildcardDynamicPromptComposer.ComposeResult.NoSelection -> showError("한 줄 이상 선택하세요.")
            is WildcardDynamicPromptComposer.ComposeResult.InvalidCharacters -> showError("| 또는 <> 가 있는 줄은 다이나믹에 넣을 수 없습니다.")
            is WildcardDynamicPromptComposer.ComposeResult.Success -> {
                if (result.dynamicPrompt.isEmpty()) {
                    showError("클립보드에 복사하지 못했습니다.")
                    return
                }
                clipboardGateway.writeText(result.dynamicPrompt)
                showMessage("다이나믹 프롬프트를 클립보드에 복사했습니다.")
            }
        }
    }

    override fun requestDeriveFile() {
        val state = uiState.value
        if (!state.isLineSelectionMode) return
        if (state.isFileOperationInProgress) return notifyFileOperationInProgress()
        if (!state.canModifyFiles) return showError("새 파일을 만들려면 wildcard 폴더를 다시 선택해주세요.")
        if (state.selectedLineIndices.isEmpty()) return showError("한 줄 이상 선택하세요.")
        _uiState.update { it.copy(showDeriveFileDialog = true, deriveFileName = "", error = "") }
    }

    override fun onDeriveFileNameChange(name: String) {
        _uiState.update { it.copy(deriveFileName = name, error = "") }
    }

    override fun dismissDeriveFileDialog() {
        _uiState.update { it.copy(showDeriveFileDialog = false, deriveFileName = "", error = "") }
    }

    override fun confirmDeriveFile() {
        val state = uiState.value
        val input = state.deriveFileName
        if (input.isBlank()) return showError("파일명을 입력해주세요.")
        if (state.selectedLineIndices.isEmpty()) return showError("한 줄 이상 선택하세요.")

        val selectedLines = state.selectedLineIndices.sorted().map { state.selectableLines[it] }
        val content = selectedLines.joinToString("\n")
        val currentSelectedFile = state.editor.selectedFile

        launchFileOperation(errorMessage = "새 파일을 만들지 못했습니다.") {
            val workspace = manageWildcardFiles.createDerivedFile(
                fileName = input,
                content = content,
                keepSelectedFile = currentSelectedFile
            )
            val normalizedName = com.example.gemgemgen.wildcard.domain.WildcardFileName.normalize(input) ?: input
            _uiState.update {
                it.copy(
                    files = workspace.files,
                    showDeriveFileDialog = false,
                    deriveFileName = "",
                    message = "$normalizedName 파일 생성 완료",
                    error = ""
                )
            }
        }
    }

    // WildcardScreenActions 어댑터/오버라이드 지점
    override fun onRefresh() { refreshFiles(openFirstFile = true) }
    override fun onSelectFolder() { requestFolderSelection() }
    override fun onSaveFile() { saveCurrent(afterSave = null) }
    override fun onConfirmPendingSave() { confirmPendingWithSave() }
    override fun onConfirmPendingDiscard() { confirmPendingWithDiscard() }

    fun refreshFiles(openFirstFile: Boolean = false, keepMessage: Boolean = false) {
        launchFileOperation(errorMessage = "파일 목록을 불러오지 못했습니다.", onError = ::showFileListError) {
            val workspace = manageWildcardFiles.refreshWorkspace(
                selectedFile = uiState.value.editor.selectedFile,
                openFirstFile = openFirstFile
            )
            val openedFile = workspace.selectedFile
            val openedText = workspace.selectedText

            _uiState.update { state ->
                if (openedFile != null && openedText != null) {
                    state.copy(
                        files = workspace.files,
                        editor = state.editor.open(openedFile, openedText),
                        isLineSelectionMode = false,
                        selectedLineIndices = emptySet(),
                        message = if (keepMessage) state.message else "${openedFile.fileName} 열기 완료",
                        error = ""
                    )
                } else {
                    state.copy(
                        files = workspace.files,
                        editor = openedFile?.let(state.editor::rename) ?: state.editor,
                        error = ""
                    )
                }
            }

            if (workspace.previousSelectionMissing && workspace.selectedFile == null) {
                val emptyMessage = if (workspace.files.isEmpty()) "txt 파일이 없습니다." else "선택했던 파일을 찾지 못했습니다."
                clearSelectedFile(emptyMessage)
            }
        }
    }

    fun getInitialWildcardFolderUri(): String? =
        saveWildcardFolder.getFolderUri()

    fun saveWildcardFolder(folderUri: String): FolderSelectionResult {
        val normalized = folderUri.trim()
        val result = if (normalized.isBlank()) {
            FolderSelectionResult.Failure("폴더 경로가 비어 있습니다.")
        } else {
            saveWildcardFolder.save(normalized)
        }
        when (result) {
            FolderSelectionResult.Success -> {
                onFolderChanged()
            }
            is FolderSelectionResult.Failure -> {
                _uiState.update {
                    it.copy(
                        message = "",
                        error = "폴더 권한 저장 실패: ${result.reason ?: "다시 선택해주세요."}"
                    )
                }
            }
        }
        return result
    }

    fun onFolderChanged() {
        classifyCoordinator.reset()
        _uiState.update {
            it.copy(
                files = emptyList(),
                editor = WildcardEditorSession(),
                isFileOperationInProgress = false,
                pendingAction = null,
                isLineSelectionMode = false,
                selectedLineIndices = emptySet(),
                showDeriveFileDialog = false,
                deriveFileName = "",
                classify = WildcardClassifyUiState(),
                message = "wildcard 폴더를 선택했습니다.",
                error = ""
            )
        }
        refreshFiles(openFirstFile = true, keepMessage = true)
    }

    fun requestFolderSelection(): Boolean {
        val state = uiState.value
        if (state.isFileOperationInProgress) {
            notifyFileOperationInProgress()
            return false
        }
        if (!state.editor.hasUnsavedChanges) return true

        _uiState.update {
            it.copy(pendingAction = WildcardPendingAction.SelectFolder, message = "", error = "")
        }
        return false
    }

    override fun selectFile(file: WildcardTextFile) {
        val state = uiState.value
        if (state.editor.selectedFile?.id == file.id) return
        if (state.isFileOperationInProgress) return notifyFileOperationInProgress()
        if (state.editor.hasUnsavedChanges) {
            _uiState.update {
                it.copy(pendingAction = WildcardPendingAction.OpenFile(file), message = "", error = "")
            }
            return
        }
        openFile(file)
    }

    /**
     * 자동완성 추천 칩(와일드카드 토큰 또는 연동 와일드카드 개별 항목) 롱프레스 시
     * 해당 와일드카드 .txt 파일을 찾아 에디터에 엽니다.
     * 현재 파일에 미저장 변경사항이 있으면 기존 저장 확인 다이얼로그를 먼저 표시합니다.
     */
    fun selectFileForAutocomplete(
        tokenOrEmpty: String,
        categoryOrEmpty: String
    ) {
        val state = uiState.value
        if (state.isFileOperationInProgress) return notifyFileOperationInProgress()

        fun matchesTarget(file: WildcardTextFile): Boolean {
            if (categoryOrEmpty.isNotBlank()) {
                val baseName = file.fileName.removeSuffix(".txt")
                if (baseName.equals(categoryOrEmpty.trim(), ignoreCase = true) ||
                    file.fileName.equals("${categoryOrEmpty.trim()}.txt", ignoreCase = true)
                ) {
                    return true
                }
            }
            if (tokenOrEmpty.isNotBlank()) {
                val fileToken = com.example.gemgemgen.wildcard.domain.WildcardFileParser.tokenFromFileName(file.fileName)
                if (fileToken != null && fileToken.equals(tokenOrEmpty.trim(), ignoreCase = true)) {
                    return true
                }
            }
            return false
        }

        val existingTarget = state.files.firstOrNull(::matchesTarget)
        if (existingTarget != null) {
            selectFile(existingTarget)
            return
        }

        launchFileOperation(errorMessage = "파일 목록을 불러오지 못했습니다.", onError = ::showFileListError) {
            val workspace = manageWildcardFiles.refreshWorkspace(
                selectedFile = uiState.value.editor.selectedFile,
                openFirstFile = false
            )
            _uiState.update { it.copy(files = workspace.files, error = "") }
            val refreshedTarget = workspace.files.firstOrNull(::matchesTarget) ?: return@launchFileOperation
            val currentState = uiState.value
            if (currentState.editor.selectedFile?.id == refreshedTarget.id) return@launchFileOperation
            if (currentState.editor.hasUnsavedChanges) {
                _uiState.update {
                    it.copy(pendingAction = WildcardPendingAction.OpenFile(refreshedTarget), message = "", error = "")
                }
            } else {
                openFileInCurrentOperation(refreshedTarget)
            }
        }
    }

    override fun onTextChange(value: String) {
        _uiState.update { it.copy(editor = it.editor.edit(value), message = "", error = "") }
    }

    override fun requestNewFile() {
        val state = uiState.value
        if (state.isFileOperationInProgress) return notifyFileOperationInProgress()
        if (!state.canModifyFiles) return showError("새 파일을 만들려면 wildcard 폴더를 다시 선택해주세요.")
        if (state.editor.hasUnsavedChanges) {
            _uiState.update {
                it.copy(pendingAction = WildcardPendingAction.CreateFile, message = "", error = "")
            }
            return
        }
        showNewFileDialog()
    }

    override fun onNewFileNameChange(name: String) {
        _uiState.update { it.copy(newFileName = name, error = "") }
    }

    override fun dismissNewFileDialog() {
        _uiState.update { it.copy(showNewFileDialog = false, newFileName = "", error = "") }
    }

    override fun createNewFile() {
        val input = uiState.value.newFileName
        if (input.isBlank()) return showError("파일명을 입력해주세요.")
        launchFileOperation(errorMessage = "새 파일을 만들지 못했습니다.") {
            val workspace = manageWildcardFiles.createFile(input)
            val createdFile = checkNotNull(workspace.selectedFile)
            val activeFilter = _uiState.value.selectedCategoryFilter
            if (activeFilter != WildcardCategoryDefaults.FILTER_ALL &&
                activeFilter != WildcardCategoryDefaults.FILTER_UNCATEGORIZED &&
                activeFilter in _uiState.value.categoryState.categories
            ) {
                updateCategoryState { WildcardCategoryPolicy.assignFileCategory(it, createdFile.fileName, activeFilter) }
            }
            _uiState.update {
                it.copy(
                    files = workspace.files,
                    editor = it.editor.open(createdFile, workspace.selectedText.orEmpty()),
                    showNewFileDialog = false,
                    newFileName = "",
                    isLineSelectionMode = false,
                    selectedLineIndices = emptySet(),
                    message = "${createdFile.fileName} 생성 완료",
                    error = ""
                )
            }
        }
    }

    override fun requestRenameSelectedFile() {
        val state = uiState.value
        if (state.isFileOperationInProgress) return notifyFileOperationInProgress()
        if (!state.canModifyFiles) return showError("파일 이름을 수정하려면 wildcard 폴더를 다시 선택해주세요.")
        val file = state.editor.selectedFile ?: return showError("수정할 파일을 선택해주세요.")
        val baseName = file.fileName.removeSuffix(".txt")
        _uiState.update {
            it.copy(showRenameDialog = true, renameFileName = baseName, message = "", error = "")
        }
    }

    override fun onRenameFileNameChange(name: String) {
        _uiState.update { it.copy(renameFileName = name, error = "") }
    }

    override fun dismissRenameDialog() {
        _uiState.update { it.copy(showRenameDialog = false, renameFileName = "", error = "") }
    }

    override fun toggleAutocompleteLink(file: WildcardTextFile) {
        val repo = linkedFilesRepository ?: return
        val current = _uiState.value.linkedFileNames
        val next = if (file.fileName in current) {
            current - file.fileName
        } else {
            current + file.fileName
        }
        _uiState.update { it.copy(linkedFileNames = next) }
        scope.launch {
            runCatching { repo.saveLinkedFileNames(next) }
        }
    }

    override fun selectCategoryFilter(filter: String) {
        _uiState.update { state ->
            val valid = filter == WildcardCategoryDefaults.FILTER_ALL ||
                filter == WildcardCategoryDefaults.FILTER_UNCATEGORIZED ||
                filter in state.categoryState.categories
            if (!valid) state else state.copy(selectedCategoryFilter = filter)
        }
    }

    override fun requestAssignCategory(file: WildcardTextFile) {
        _uiState.update { it.copy(categoryAssignTarget = file, message = "", error = "") }
    }

    override fun assignFileCategory(fileName: String, category: String?) {
        updateCategoryState { WildcardCategoryPolicy.assignFileCategory(it, fileName, category) }
        val label = category?.takeIf { it.isNotBlank() } ?: WildcardCategoryDefaults.FILTER_UNCATEGORIZED
        _uiState.update {
            it.copy(
                categoryAssignTarget = null,
                message = "$fileName → '$label' 분류 완료",
                error = ""
            )
        }
    }

    override fun dismissCategoryAssignDialog() {
        _uiState.update { it.copy(categoryAssignTarget = null) }
    }

    override fun requestManageCategories() {
        _uiState.update { it.copy(showCategoryManageDialog = true, message = "", error = "") }
    }

    override fun dismissManageCategoriesDialog() {
        _uiState.update { it.copy(showCategoryManageDialog = false) }
    }

    override fun addCategory(name: String) {
        updateCategoryState { WildcardCategoryPolicy.addCategory(it, name) }
    }

    override fun renameCategory(oldName: String, newName: String) {
        val selectedBefore = _uiState.value.selectedCategoryFilter
        updateCategoryState { WildcardCategoryPolicy.renameCategory(it, oldName, newName) }
        val trimmed = newName.trim()
        if (selectedBefore == oldName && trimmed in _uiState.value.categoryState.categories) {
            _uiState.update { it.copy(selectedCategoryFilter = trimmed) }
        }
    }

    override fun deleteCategory(name: String) {
        updateCategoryState { WildcardCategoryPolicy.deleteCategory(it, name) }
    }

    override fun moveCategory(name: String, delta: Int) {
        updateCategoryState { WildcardCategoryPolicy.moveCategory(it, name, delta) }
    }

    override fun renameSelectedFile() {
        val file = uiState.value.editor.selectedFile ?: return showError("수정할 파일을 선택해주세요.")
        val newName = uiState.value.renameFileName
        if (newName.isBlank()) return showError("파일 이름을 입력해주세요.")
        launchFileOperation(errorMessage = "파일 이름을 수정하지 못했습니다.") {
            val workspace = manageWildcardFiles.renameFile(file, newName)
            val updatedFile = checkNotNull(workspace.selectedFile)
            val currentLinked = _uiState.value.linkedFileNames
            val nextLinked = if (file.fileName in currentLinked) {
                (currentLinked - file.fileName) + updatedFile.fileName
            } else {
                currentLinked
            }
            if (nextLinked != currentLinked) {
                linkedFilesRepository?.let { repo ->
                    runCatching { repo.saveLinkedFileNames(nextLinked) }
                }
            }
            updateCategoryState { WildcardCategoryPolicy.renameFile(it, file.fileName, updatedFile.fileName) }
            _uiState.update {
                it.copy(
                    files = workspace.files,
                    editor = it.editor.rename(updatedFile),
                    showRenameDialog = false,
                    renameFileName = "",
                    linkedFileNames = nextLinked,
                    message = "${updatedFile.fileName}으로 이름 수정 완료",
                    error = ""
                )
            }
        }
    }

    override fun requestDeleteSelectedFile() {
        val state = uiState.value
        if (state.isFileOperationInProgress) return notifyFileOperationInProgress()
        if (!state.canModifyFiles) return showError("파일을 삭제하려면 wildcard 폴더를 다시 선택해주세요.")
        if (state.editor.selectedFile == null) return showError("삭제할 파일을 선택해주세요.")
        _uiState.update { it.copy(showDeleteConfirm = true, message = "", error = "") }
    }

    override fun dismissDeleteConfirm() {
        _uiState.update { it.copy(showDeleteConfirm = false) }
    }

    override fun confirmDeleteSelectedFile() {
        val file = uiState.value.editor.selectedFile ?: return showError("삭제할 파일을 선택해주세요.")
        launchFileOperation(
            errorMessage = "파일을 삭제하지 못했습니다.",
            onError = { error ->
                _uiState.update {
                    it.copy(showDeleteConfirm = false, message = "", error = error.message ?: "파일을 삭제하지 못했습니다.")
                }
            }
        ) {
            val workspace = manageWildcardFiles.deleteFile(file, uiState.value.files)
            val nextFile = workspace.selectedFile
            val currentLinked = _uiState.value.linkedFileNames
            val nextLinked = if (file.fileName in currentLinked) {
                currentLinked - file.fileName
            } else {
                currentLinked
            }
            if (nextLinked != currentLinked) {
                linkedFilesRepository?.let { repo ->
                    runCatching { repo.saveLinkedFileNames(nextLinked) }
                }
            }
            updateCategoryState { WildcardCategoryPolicy.removeFile(it, file.fileName) }
            _uiState.update {
                it.copy(
                    files = workspace.files,
                    showDeleteConfirm = false,
                    linkedFileNames = nextLinked,
                    message = "${file.fileName} 삭제 완료",
                    error = ""
                )
            }
            if (nextFile == null) {
                clearSelectedFile("txt 파일이 없습니다.")
                return@launchFileOperation
            }
            _uiState.update {
                it.copy(
                    editor = it.editor.open(nextFile, workspace.selectedText.orEmpty()),
                    isLineSelectionMode = false,
                    selectedLineIndices = emptySet()
                )
            }
        }
    }

    override fun pasteFromClipboard() = pasteInternal(WildcardTextEditPolicy::replaceText)
    override fun pasteBelowFromClipboard() = pasteInternal(WildcardTextEditPolicy::pasteBelow)

    private fun pasteInternal(
        editAction: (currentText: String, undoStack: List<String>, pastedText: String) -> WildcardTextEditResult
    ) {
        if (uiState.value.isFileOperationInProgress) return notifyFileOperationInProgress()
        if (!ensureCanModifyFiles() || !ensureFileSelected()) return
        val pastedText = clipboardGateway.readText()
        if (pastedText.isEmpty()) return showError("클립보드가 비어 있습니다.")
        val editor = uiState.value.editor
        val result = editAction(editor.editingText, editor.undoStack, pastedText)
        _uiState.update { it.copy(editor = it.editor.apply(result), message = "클립보드 내용을 반영했습니다.", error = "") }
    }

    override fun copyToClipboard() {
        if (uiState.value.isFileOperationInProgress) return notifyFileOperationInProgress()
        val text = uiState.value.editor.editingText.takeIf { it.isNotEmpty() } ?: return showError("복사할 내용이 없습니다.")
        clipboardGateway.writeText(text)
        showMessage("클립보드에 복사했습니다.")
    }

    override fun undoClipboardEdit() {
        if (uiState.value.isFileOperationInProgress) return notifyFileOperationInProgress()
        val result = WildcardTextEditPolicy.undo(uiState.value.editor.undoStack) ?: return showError("되돌릴 붙여넣기 기록이 없습니다.")
        _uiState.update {
            it.copy(editor = it.editor.apply(result), message = "붙여넣기 전 상태로 되돌렸습니다.", error = "")
        }
    }

    fun confirmPendingWithSave(onSelectFolder: () -> Unit = {}): Boolean {
        val action = uiState.value.pendingAction ?: return false
        return saveCurrent {
            clearPendingAction()
            runPendingActionInCurrentOperation(action, onSelectFolder)
        }
    }

    fun confirmPendingWithDiscard(onSelectFolder: () -> Unit = {}): Boolean {
        val action = uiState.value.pendingAction ?: return false
        if (uiState.value.isFileOperationInProgress) {
            notifyFileOperationInProgress()
            return false
        }
        clearPendingAction()
        return runPendingAction(action, onSelectFolder)
    }

    override fun cancelPendingAction() = clearPendingAction()

    private fun saveCurrent(afterSave: (suspend () -> Unit)?): Boolean {
        val state = uiState.value
        if (state.isFileOperationInProgress) {
            notifyFileOperationInProgress()
            return false
        }
        if (!state.canModifyFiles) {
            showError("파일을 편집하려면 wildcard 폴더를 다시 선택해주세요.")
            return false
        }
        val file = state.editor.selectedFile ?: run {
            showError("저장할 파일을 선택해주세요.")
            return false
        }
        launchFileOperation(errorMessage = "파일을 저장하지 못했습니다.") {
            manageWildcardFiles.saveFile(file, state.editor.editingText)
            _uiState.update { it.copy(editor = it.editor.markSaved(), message = "${file.fileName} 저장 완료", error = "") }
            afterSave?.invoke()
        }
        return true
    }

    private fun openFile(file: WildcardTextFile, keepMessage: Boolean = false) {
        launchFileOperation(errorMessage = "파일을 열지 못했습니다.") {
            openFileInCurrentOperation(file, keepMessage)
        }
    }

    private suspend fun openFileInCurrentOperation(file: WildcardTextFile, keepMessage: Boolean = false) {
        try {
            val text = manageWildcardFiles.openFile(file)
            classifyCoordinator.reset()
            _uiState.update {
                it.copy(
                    editor = it.editor.open(file, text),
                    isLineSelectionMode = false,
                    selectedLineIndices = emptySet(),
                    classify = WildcardClassifyUiState(),
                    message = if (keepMessage) it.message else "${file.fileName} 열기 완료",
                    error = ""
                )
            }
        } catch (error: RuntimeException) {
            if (error is CancellationException) throw error
            showError(error.message ?: "파일을 열지 못했습니다.")
        }
    }

    private fun runPendingAction(action: WildcardPendingAction, onSelectFolder: () -> Unit): Boolean = when (action) {
        is WildcardPendingAction.OpenFile -> { openFile(action.file); false }
        WildcardPendingAction.CreateFile -> { showNewFileDialog(); false }
        WildcardPendingAction.SelectFolder -> { onSelectFolder(); true }
    }

    private suspend fun runPendingActionInCurrentOperation(action: WildcardPendingAction, onSelectFolder: () -> Unit) = when (action) {
        is WildcardPendingAction.OpenFile -> openFileInCurrentOperation(action.file)
        WildcardPendingAction.CreateFile -> showNewFileDialog()
        WildcardPendingAction.SelectFolder -> onSelectFolder()
    }

    private fun showNewFileDialog() {
        _uiState.update { it.copy(showNewFileDialog = true, newFileName = "", message = "", error = "") }
    }

    private fun clearSelectedFile(message: String) {
        classifyCoordinator.reset()
        _uiState.update {
            it.copy(
                editor = it.editor.clear(),
                isLineSelectionMode = false,
                selectedLineIndices = emptySet(),
                classify = WildcardClassifyUiState(),
                message = message,
                error = ""
            )
        }
    }

    private fun ensureFileSelected(): Boolean =
        (uiState.value.editor.selectedFile != null).also { selected ->
            if (!selected) showError("먼저 txt 파일을 선택하거나 새로 만들어주세요.")
        }

    private fun ensureCanModifyFiles(): Boolean =
        uiState.value.canModifyFiles.also { canModify ->
            if (!canModify) showError("파일을 편집하려면 wildcard 폴더를 다시 선택해주세요.")
        }

    private fun beginFileOperation(): Boolean {
        if (uiState.value.isFileOperationInProgress) {
            notifyFileOperationInProgress()
            return false
        }
        _uiState.update { it.copy(isFileOperationInProgress = true) }
        return true
    }

    private fun notifyFileOperationInProgress() {
        showError(WILDCARD_FILE_OPERATION_IN_PROGRESS_MESSAGE)
    }

    private fun endFileOperation() {
        _uiState.update { it.copy(isFileOperationInProgress = false) }
    }

    private fun launchFileOperation(
        errorMessage: String,
        onError: ((RuntimeException) -> Unit)? = null,
        block: suspend () -> Unit
    ) {
        if (!beginFileOperation()) return
        scope.launch {
            try {
                block()
            } catch (error: RuntimeException) {
                if (error is CancellationException) throw error
                onError?.invoke(error) ?: showError(error.message ?: errorMessage)
            } finally {
                endFileOperation()
            }
        }
    }

    private fun showFileListError(error: RuntimeException) {
        _uiState.update {
            it.copy(
                files = emptyList(),
                editor = it.editor.clear(),
                isLineSelectionMode = false,
                selectedLineIndices = emptySet(),
                error = error.message ?: "파일 목록을 불러오지 못했습니다."
            )
        }
    }

    private fun showError(message: String) {
        _uiState.update { it.copy(message = "", error = message) }
    }

    private fun showMessage(message: String) {
        _uiState.update { it.copy(message = message, error = "") }
    }

    private fun clearPendingAction() {
        _uiState.update { it.copy(pendingAction = null, message = "", error = "") }
    }
}
