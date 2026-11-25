// 역할: 와일드카드 뷰모델의 파일 탐색, 편집, 중복 파일 작업 피드백, 자동완성 칩 대상 파일 직행 오픈, 화면 액션 인터페이스 및 폴더 관리 이벤트 흐름을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.analysis.usecase.*
import com.example.gemgemgen.core.credential.domain.GeminiApiKeyRecord
import com.example.gemgemgen.core.credential.usecase.AnalysisAiGateway
import com.example.gemgemgen.core.credential.usecase.GeminiApiKeyRepository
import com.example.gemgemgen.core.credential.usecase.ManageGeminiApiKeysUseCase
import com.example.gemgemgen.core.credential.usecase.ResolveAnalysisCredentialUseCase
import com.example.gemgemgen.core.AppDispatchers
import com.example.gemgemgen.core.ClipboardGateway
import com.example.gemgemgen.wildcard.domain.*
import com.example.gemgemgen.wildcard.ui.*
import com.example.gemgemgen.wildcard.usecase.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlin.coroutines.CoroutineContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WildcardViewModelTest {
    @Test
    fun init_opensFirstFile() {
        val viewModel = viewModel(
            fileManager = FakeWildcardFileManager(
                "hair.txt" to "black hair",
                "color.txt" to "blue"
            )
        )

        assertEquals("color.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
        assertEquals("blue", viewModel.uiState.value.editor.editingText)
    }

    @Test
    fun createNewFile_addsTxtExtensionAndOpensFile() {
        val fileManager = FakeWildcardFileManager()
        val viewModel = viewModel(fileManager = fileManager)

        viewModel.requestNewFile()
        viewModel.onNewFileNameChange("hair")
        viewModel.createNewFile()

        assertEquals("hair.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
        assertEquals(listOf("hair.txt"), viewModel.uiState.value.files.map { it.fileName })
        assertEquals("", fileManager.contentOf("hair.txt"))
    }

    @Test
    fun createNewFile_rejectsDuplicateFileName() {
        val viewModel = viewModel(
            fileManager = FakeWildcardFileManager("hair.txt" to "black hair")
        )

        viewModel.requestNewFile()
        viewModel.onNewFileNameChange("hair")
        viewModel.createNewFile()

        assertEquals("이미 같은 이름의 파일이 있습니다.", viewModel.uiState.value.error)
    }

    @Test
    fun onSaveFile_updatesSavedTextAndFileContent() {
        val fileManager = FakeWildcardFileManager("hair.txt" to "black hair")
        val viewModel = viewModel(fileManager = fileManager)

        viewModel.onTextChange("silver hair")
        assertTrue(viewModel.uiState.value.editor.hasUnsavedChanges)

        viewModel.onSaveFile()

        assertFalse(viewModel.uiState.value.editor.hasUnsavedChanges)
        assertEquals("silver hair", fileManager.contentOf("hair.txt"))
    }

    @Test
    fun trimForInactiveTab_preservesCleanEditorBody() {
        val viewModel = viewModel(
            fileManager = FakeWildcardFileManager("hair.txt" to "black hair")
        )
        assertEquals("black hair", viewModel.uiState.value.editor.editingText)

        viewModel.trimForInactiveTab()

        assertEquals("hair.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
        assertEquals("black hair", viewModel.uiState.value.editor.editingText)
        assertEquals("black hair", viewModel.uiState.value.editor.savedText)
        assertTrue(viewModel.uiState.value.editor.undoStack.isEmpty())
    }

    @Test
    fun selectFile_withUnsavedChangesShowsPendingAction() {
        val fileManager = FakeWildcardFileManager(
            "hair.txt" to "black hair",
            "color.txt" to "blue"
        )
        val viewModel = viewModel(fileManager = fileManager)
        val colorFile = viewModel.uiState.value.files.first { it.fileName == "color.txt" }
        val hairFile = viewModel.uiState.value.files.first { it.fileName == "hair.txt" }

        viewModel.selectFile(hairFile)
        viewModel.onTextChange("silver hair")
        viewModel.selectFile(colorFile)

        assertEquals("hair.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
        assertNotNull(viewModel.uiState.value.pendingAction)
    }

    @Test
    fun pasteBelowAndUndo_restorePreviousText() {
        val viewModel = viewModel(
            fileManager = FakeWildcardFileManager("hair.txt" to "black hair"),
            clipboardText = "silver hair"
        )

        viewModel.pasteBelowFromClipboard()
        assertEquals("black hair\nsilver hair", viewModel.uiState.value.editor.editingText)

        viewModel.undoClipboardEdit()
        assertEquals("black hair", viewModel.uiState.value.editor.editingText)
    }

    @Test
    fun pasteFromClipboard_withEmptyClipboardShowsError() {
        val viewModel = viewModel(
            fileManager = FakeWildcardFileManager("hair.txt" to "black hair"),
            clipboardText = ""
        )

        viewModel.pasteFromClipboard()

        assertEquals("클립보드가 비어 있습니다.", viewModel.uiState.value.error)
        assertEquals("black hair", viewModel.uiState.value.editor.editingText)
    }

    @Test
    fun copyToClipboard_withEmptyTextShowsError() {
        val clipboardGateway = FakeClipboardGateway()
        val viewModel = viewModel(
            fileManager = FakeWildcardFileManager("empty.txt" to ""),
            clipboardGateway = clipboardGateway
        )

        viewModel.copyToClipboard()

        assertEquals("복사할 내용이 없습니다.", viewModel.uiState.value.error)
        assertEquals("", clipboardGateway.writtenText)
    }

    @Test
    fun canModifyFiles_falseDisablesWriteActions() {
        val viewModel = viewModel(
            fileManager = FakeWildcardFileManager("hair.txt" to "black hair"),
            canModifyFiles = false
        )

        assertFalse(viewModel.uiState.value.canCreateFile)
        assertFalse(viewModel.uiState.value.canSave)
        assertFalse(viewModel.uiState.value.canDelete)

        viewModel.onTextChange("silver hair")
        viewModel.onSaveFile()

        assertEquals("파일을 편집하려면 wildcard 폴더를 다시 선택해주세요.", viewModel.uiState.value.error)
    }

    @Test
    fun renameSelectedFile_updatesFileNameAndKeepsContent() {
        val fileManager = FakeWildcardFileManager("hair.txt" to "black hair")
        val viewModel = viewModel(fileManager = fileManager)

        viewModel.requestRenameSelectedFile()
        assertEquals("hair", viewModel.uiState.value.renameFileName)
        assertTrue(viewModel.uiState.value.showRenameDialog)

        viewModel.onRenameFileNameChange("new_hair")
        viewModel.renameSelectedFile()

        assertFalse(viewModel.uiState.value.showRenameDialog)
        assertEquals("new_hair.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
        assertEquals(listOf("new_hair.txt"), viewModel.uiState.value.files.map { it.fileName })
        assertEquals("black hair", viewModel.uiState.value.editor.editingText)
        assertEquals("black hair", fileManager.contentOf("new_hair.txt"))
        assertEquals("", fileManager.contentOf("hair.txt"))
    }

    @Test
    fun renameSelectedFile_rejectsDuplicateFileName() {
        val fileManager = FakeWildcardFileManager(
            "hair.txt" to "black hair",
            "color.txt" to "blue"
        )
        val viewModel = viewModel(fileManager = fileManager)

        viewModel.requestRenameSelectedFile()
        viewModel.onRenameFileNameChange("hair")
        viewModel.renameSelectedFile()

        assertTrue(viewModel.uiState.value.showRenameDialog)
        assertEquals("이미 같은 이름의 파일이 있습니다.", viewModel.uiState.value.error)
    }

    @Test
    fun renameSelectedFile_rejectsEmptyName() {
        val fileManager = FakeWildcardFileManager("hair.txt" to "black hair")
        val viewModel = viewModel(fileManager = fileManager)

        viewModel.requestRenameSelectedFile()
        viewModel.onRenameFileNameChange("")
        viewModel.renameSelectedFile()

        assertTrue(viewModel.uiState.value.showRenameDialog)
        assertEquals("파일 이름을 입력해주세요.", viewModel.uiState.value.error)
    }

    @Test
    fun composeDynamicPrompt_copiesSelectedLinesToClipboard() {
        val clipboardGateway = FakeClipboardGateway()
        val viewModel = viewModel(
            fileManager = FakeWildcardFileManager(
                "hair.txt" to "black hair\nsilver hair\ngold hair"
            ),
            clipboardGateway = clipboardGateway
        )

        viewModel.enterLineSelectionMode()
        assertTrue(viewModel.uiState.value.isLineSelectionMode)
        assertEquals(
            listOf("black hair", "silver hair", "gold hair"),
            viewModel.uiState.value.selectableLines
        )

        viewModel.toggleLineSelection(0)
        viewModel.toggleLineSelection(2)
        viewModel.composeDynamicPromptToClipboard()

        assertEquals("<black hair|gold hair>", clipboardGateway.writtenText)
        assertEquals(
            "다이나믹 프롬프트를 클립보드에 복사했습니다.",
            viewModel.uiState.value.message
        )
        assertTrue(viewModel.uiState.value.isLineSelectionMode)
        assertEquals(setOf(0, 2), viewModel.uiState.value.selectedLineIndices)
    }

    @Test
    fun composeDynamicPrompt_allowsSingleLine() {
        val clipboardGateway = FakeClipboardGateway()
        val viewModel = viewModel(
            fileManager = FakeWildcardFileManager("hair.txt" to "only one"),
            clipboardGateway = clipboardGateway
        )

        viewModel.enterLineSelectionMode()
        viewModel.toggleLineSelection(0)
        viewModel.composeDynamicPromptToClipboard()

        assertEquals("<only one>", clipboardGateway.writtenText)
    }

    @Test
    fun composeDynamicPrompt_rejectsSyntaxChars() {
        val clipboardGateway = FakeClipboardGateway()
        val viewModel = viewModel(
            fileManager = FakeWildcardFileManager("hair.txt" to "a|b\nok"),
            clipboardGateway = clipboardGateway
        )

        viewModel.enterLineSelectionMode()
        viewModel.selectAllLines()
        viewModel.composeDynamicPromptToClipboard()

        assertEquals("| 또는 <> 가 있는 줄은 다이나믹에 넣을 수 없습니다.", viewModel.uiState.value.error)
        assertEquals("", clipboardGateway.writtenText)
    }

    @Test
    fun deriveFile_flow_createsDerivedFileAndKeepsCurrentFile() {
        val fileManager = FakeWildcardFileManager("hair.txt" to "black hair\nblonde hair\nshort hair")
        val viewModel = viewModel(fileManager = fileManager)

        viewModel.enterLineSelectionMode()
        viewModel.toggleLineSelection(0)
        viewModel.toggleLineSelection(2)

        assertTrue(viewModel.uiState.value.canDeriveFile)

        viewModel.requestDeriveFile()
        assertTrue(viewModel.uiState.value.showDeriveFileDialog)

        viewModel.onDeriveFileNameChange("hair_selected")
        viewModel.confirmDeriveFile()

        assertFalse(viewModel.uiState.value.showDeriveFileDialog)
        assertEquals("hair.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
        assertTrue(viewModel.uiState.value.files.any { it.fileName == "hair_selected.txt" })
        assertEquals("black hair\nshort hair", fileManager.contentOf("hair_selected.txt"))
        assertEquals("hair_selected.txt 파일 생성 완료", viewModel.uiState.value.message)
    }

    @Test
    fun confirmDeriveFile_rejectsDuplicateFileName() {
        val fileManager = FakeWildcardFileManager(
            "hair.txt" to "black hair\nblonde hair",
            "existing.txt" to "existing"
        )
        val viewModel = viewModel(fileManager = fileManager)

        viewModel.enterLineSelectionMode()
        viewModel.toggleLineSelection(0)
        viewModel.requestDeriveFile()
        viewModel.onDeriveFileNameChange("existing")
        viewModel.confirmDeriveFile()

        assertTrue(viewModel.uiState.value.showDeriveFileDialog)
        assertEquals("이미 같은 이름의 파일이 있습니다.", viewModel.uiState.value.error)
    }

    @Test
    fun selectFile_exitsLineSelectionMode() {
        val fileManager = FakeWildcardFileManager(
            "a.txt" to "one",
            "b.txt" to "two"
        )
        val viewModel = viewModel(fileManager = fileManager)
        val aFile = viewModel.uiState.value.files.first { it.fileName == "a.txt" }
        val bFile = viewModel.uiState.value.files.first { it.fileName == "b.txt" }

        viewModel.selectFile(aFile)
        viewModel.enterLineSelectionMode()
        viewModel.toggleLineSelection(0)
        assertTrue(viewModel.uiState.value.isLineSelectionMode)

        viewModel.selectFile(bFile)

        assertFalse(viewModel.uiState.value.isLineSelectionMode)
        assertTrue(viewModel.uiState.value.selectedLineIndices.isEmpty())
        assertEquals("b.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
    }

    @Test
    fun enterLineSelectionMode_usesUnsavedEditingText() {
        val viewModel = viewModel(
            fileManager = FakeWildcardFileManager("hair.txt" to "old")
        )

        viewModel.onTextChange("old\nnew line")
        viewModel.enterLineSelectionMode()

        assertEquals(listOf("old", "new line"), viewModel.uiState.value.selectableLines)
    }

    @Test
    fun saveWildcardFolder_success_updatesUiStateAndRefreshesFiles() {
        val folderRepo = FakeWildcardFolderRepository()
        val fileManager = FakeWildcardFileManager("old.txt" to "content")
        val viewModel = viewModel(
            fileManager = fileManager,
            folderRepository = folderRepo
        )

        val result = viewModel.saveWildcardFolder("content://valid/folder")

        assertEquals(FolderSelectionResult.Success, result)
        assertEquals("content://valid/folder", folderRepo.lastSavedUri)
        assertEquals("wildcard 폴더를 선택했습니다.", viewModel.uiState.value.message)
        assertEquals("", viewModel.uiState.value.error)
        assertEquals("old.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
    }

    @Test
    fun saveWildcardFolder_failure_updatesErrorUiState() {
        val folderRepo = FakeWildcardFolderRepository(
            saveResult = FolderSelectionResult.Failure("권한 거부")
        )
        val viewModel = viewModel(folderRepository = folderRepo)

        val result = viewModel.saveWildcardFolder("content://invalid/folder")

        assertTrue(result is FolderSelectionResult.Failure)
        assertEquals("폴더 권한 저장 실패: 권한 거부", viewModel.uiState.value.error)
        assertEquals("", viewModel.uiState.value.message)
    }

    @Test
    fun getInitialWildcardFolderUri_returnsSavedUri() {
        val folderRepo = FakeWildcardFolderRepository(initialFolderUri = "content://initial/folder")
        val viewModel = viewModel(folderRepository = folderRepo)

        assertEquals("content://initial/folder", viewModel.getInitialWildcardFolderUri())
    }

    @Test
    fun saveWildcardFolder_validatesBlankFolder() {
        val repo = FakeWildcardFolderRepository()
        val viewModel = viewModel(folderRepository = repo)

        val blankResult = viewModel.saveWildcardFolder("   ")
        assertTrue(blankResult is FolderSelectionResult.Failure)
        assertEquals("폴더 경로가 비어 있습니다.", (blankResult as FolderSelectionResult.Failure).reason)
        assertEquals(0, repo.saveCallCount)

        val validResult = viewModel.saveWildcardFolder("content://test")
        assertEquals(FolderSelectionResult.Success, validResult)
        assertEquals("content://test", repo.lastSavedUri)
        assertEquals(1, repo.saveCallCount)
    }

    @Test
    fun actions_fileSelect_opensSelectedFile() {
        val fileManager = FakeWildcardFileManager(
            "hair.txt" to "black hair",
            "color.txt" to "blue"
        )
        val viewModel = viewModel(fileManager = fileManager)
        val actions: WildcardScreenActions = viewModel
        val hairFile = viewModel.uiState.value.files.first { it.fileName == "hair.txt" }

        actions.selectFile(hairFile)

        assertEquals("hair.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
        assertEquals("black hair", viewModel.uiState.value.editor.editingText)
    }

    @Test
    fun actions_editorChangeTextAndSave_persistsContent() {
        val fileManager = FakeWildcardFileManager("hair.txt" to "black hair")
        val viewModel = viewModel(fileManager = fileManager)
        val actions: WildcardScreenActions = viewModel

        actions.onTextChange("blonde hair")
        assertTrue(viewModel.uiState.value.editor.hasUnsavedChanges)

        actions.onSaveFile()
        assertFalse(viewModel.uiState.value.editor.hasUnsavedChanges)
        assertEquals("blonde hair", fileManager.contentOf("hair.txt"))
    }

    @Test
    fun actions_lineSelectionActions_enterAndToggle() {
        val fileManager = FakeWildcardFileManager("hair.txt" to "black hair\nblonde hair")
        val viewModel = viewModel(fileManager = fileManager)
        val actions: WildcardScreenActions = viewModel

        actions.enterLineSelectionMode()
        assertTrue(viewModel.uiState.value.isLineSelectionMode)

        actions.toggleLineSelection(0)
        assertEquals(setOf(0), viewModel.uiState.value.selectedLineIndices)

        actions.selectAllLines()
        assertEquals(setOf(0, 1), viewModel.uiState.value.selectedLineIndices)

        actions.exitLineSelectionMode()
        assertFalse(viewModel.uiState.value.isLineSelectionMode)
    }

    @Test
    fun wildcardScreenActions_classifyRequest_opensCriteriaDialog() {
        val fileManager = FakeWildcardFileManager("hair.txt" to "black hair\nblonde hair")
        val viewModel = viewModel(fileManager = fileManager)

        viewModel.classifyCoordinator.requestClassify()
        assertTrue(viewModel.uiState.value.classify.showClassifyCriteriaDialog)
        assertEquals("", viewModel.uiState.value.error)
    }

    @Test
    fun selectFileForAutocomplete_byToken_opensMatchingTxtFile() {
        val fileManager = FakeWildcardFileManager(
            "color.txt" to "blue",
            "여성 의상.txt" to "dress\nskirt"
        )
        val viewModel = viewModel(fileManager = fileManager)
        assertEquals("color.txt", viewModel.uiState.value.editor.selectedFile?.fileName)

        viewModel.selectFileForAutocomplete(tokenOrEmpty = "__여성의상__", categoryOrEmpty = "")

        assertEquals("여성 의상.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
        assertEquals("dress\nskirt", viewModel.uiState.value.editor.editingText)
    }

    @Test
    fun selectFileForAutocomplete_byCategory_opensMatchingTxtFile() {
        val fileManager = FakeWildcardFileManager(
            "color.txt" to "blue",
            "헤어스타일.txt" to "포니테일\n단발"
        )
        val viewModel = viewModel(fileManager = fileManager)
        assertEquals("color.txt", viewModel.uiState.value.editor.selectedFile?.fileName)

        viewModel.selectFileForAutocomplete(tokenOrEmpty = "", categoryOrEmpty = "헤어스타일")

        assertEquals("헤어스타일.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
        assertEquals("포니테일\n단발", viewModel.uiState.value.editor.editingText)
    }

    @Test
    fun selectFileForAutocomplete_withUnsavedChanges_setsPendingOpenAction() {
        val fileManager = FakeWildcardFileManager(
            "color.txt" to "blue",
            "hair.txt" to "black hair"
        )
        val viewModel = viewModel(fileManager = fileManager)
        assertEquals("color.txt", viewModel.uiState.value.editor.selectedFile?.fileName)

        viewModel.onTextChange("navy blue")
        assertTrue(viewModel.uiState.value.editor.hasUnsavedChanges)

        viewModel.selectFileForAutocomplete(tokenOrEmpty = "__hair__", categoryOrEmpty = "")

        assertEquals("color.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
        val pending = viewModel.uiState.value.pendingAction
        assertTrue(pending is WildcardPendingAction.OpenFile)
        assertEquals("hair.txt", (pending as WildcardPendingAction.OpenFile).file.fileName)
    }

    @Test
    fun duplicateFileOperations_whileInProgress_showFeedbackAndDisableActions() {
        val manualIo = ManualDispatcher()
        val fileManager = FakeWildcardFileManager(
            "color.txt" to "blue",
            "hair.txt" to "black hair"
        )
        val viewModel = viewModel(
            fileManager = fileManager,
            clipboardText = "silver",
            ioDispatcher = manualIo
        )
        manualIo.runAll()
        assertEquals("color.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
        val hairFile = viewModel.uiState.value.files.first { it.fileName == "hair.txt" }

        // 저장 작업 시작 -> manualIo에 보류되어 isFileOperationInProgress == true 유지
        viewModel.onTextChange("navy blue")
        viewModel.onSaveFile()
        assertTrue(viewModel.uiState.value.isFileOperationInProgress)
        assertFalse(viewModel.uiState.value.canSave)
        assertFalse(viewModel.uiState.value.canCreateFile)
        assertFalse(viewModel.uiState.value.canDelete)
        assertFalse(viewModel.uiState.value.canEditText)
        assertFalse(viewModel.uiState.value.canPaste)
        assertFalse(viewModel.uiState.value.canCopy)
        assertFalse(viewModel.uiState.value.canEnterLineSelectionMode)
        assertFalse(viewModel.uiState.value.canRequestClassify)

        val expected = "파일 작업이 진행 중입니다. 잠시만 기다려주세요."

        // 중복 저장 요청
        viewModel.onSaveFile()
        assertEquals(expected, viewModel.uiState.value.error)

        // 파일 전환 요청
        viewModel.selectFile(hairFile)
        assertEquals(expected, viewModel.uiState.value.error)
        assertEquals("color.txt", viewModel.uiState.value.editor.selectedFile?.fileName)

        // 새 파일 / 이름 수정 / 삭제 / 폴더 선택 / 새로고침 / 자동완성 직행 요청
        viewModel.requestNewFile()
        assertEquals(expected, viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.showNewFileDialog)

        viewModel.requestRenameSelectedFile()
        assertEquals(expected, viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.showRenameDialog)

        viewModel.requestDeleteSelectedFile()
        assertEquals(expected, viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.showDeleteConfirm)

        assertFalse(viewModel.requestFolderSelection())
        assertEquals(expected, viewModel.uiState.value.error)

        viewModel.refreshFiles()
        assertEquals(expected, viewModel.uiState.value.error)

        viewModel.selectFileForAutocomplete(tokenOrEmpty = "__hair__", categoryOrEmpty = "")
        assertEquals(expected, viewModel.uiState.value.error)

        // 클립보드/줄 선택 진입 요청
        viewModel.pasteFromClipboard()
        assertEquals(expected, viewModel.uiState.value.error)

        viewModel.copyToClipboard()
        assertEquals(expected, viewModel.uiState.value.error)

        viewModel.undoClipboardEdit()
        assertEquals(expected, viewModel.uiState.value.error)

        viewModel.enterLineSelectionMode()
        assertEquals(expected, viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.isLineSelectionMode)

        // 진행 중이던 저장 작업 완료 시 플래그와 경고 자동 해제
        manualIo.runAll()
        assertFalse(viewModel.uiState.value.isFileOperationInProgress)
        assertEquals("", viewModel.uiState.value.error)
        assertEquals("color.txt 저장 완료", viewModel.uiState.value.message)
        assertEquals("navy blue", fileManager.contentOf("color.txt"))
    }

    @Test
    fun confirmPendingWithDiscard_whileInProgress_preservesPendingActionAndShowsFeedback() {
        val manualIo = ManualDispatcher()
        val fileManager = FakeWildcardFileManager(
            "color.txt" to "blue",
            "hair.txt" to "black hair"
        )
        val viewModel = viewModel(
            fileManager = fileManager,
            ioDispatcher = manualIo
        )
        manualIo.runAll()
        val hairFile = viewModel.uiState.value.files.first { it.fileName == "hair.txt" }

        viewModel.onTextChange("navy blue")
        viewModel.selectFile(hairFile)
        assertTrue(viewModel.uiState.value.pendingAction is WildcardPendingAction.OpenFile)

        // 저장 확인으로 파일 작업 시작 (보류 상태)
        assertTrue(viewModel.confirmPendingWithSave())
        assertTrue(viewModel.uiState.value.isFileOperationInProgress)

        // 작업 진행 중 변경 취소 중복 호출 -> 보류 액션을 잃지 않고 안내 메시지 노출
        assertFalse(viewModel.confirmPendingWithDiscard())
        assertEquals("파일 작업이 진행 중입니다. 잠시만 기다려주세요.", viewModel.uiState.value.error)
        assertTrue(viewModel.uiState.value.pendingAction is WildcardPendingAction.OpenFile)

        manualIo.runAll()
        assertFalse(viewModel.uiState.value.isFileOperationInProgress)
        assertEquals("hair.txt", viewModel.uiState.value.editor.selectedFile?.fileName)
    }

    private fun viewModel(
        fileManager: FakeWildcardFileManager = FakeWildcardFileManager(),
        clipboardText: String = "",
        clipboardGateway: FakeClipboardGateway = FakeClipboardGateway(clipboardText),
        canModifyFiles: Boolean = true,
        folderRepository: WildcardFolderRepository? = null,
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined
    ): WildcardViewModel {
        val folderRepo = folderRepository ?: FakeWildcardFolderRepository()
        val dispatchers = AppDispatchers(io = ioDispatcher)
        val fakeAiGateway = AnalysisAiGateway { _, _, _, _ -> "" }
        val fakeKeyRepo = object : GeminiApiKeyRepository {
            override fun listKeys(): List<GeminiApiKeyRecord> = emptyList()
            override fun addKey(label: String, rawKey: String): GeminiApiKeyRecord = error("unused")
            override fun deleteKey(id: String) = Unit
            override fun activateKey(id: String) = Unit
            override fun activeKeyValue(): String? = "fake-key"
            override fun updateKeyLabel(id: String, newLabel: String) = Unit
            override fun getRoleProvider(role: String): String = "gemini"
            override fun setRoleProvider(role: String, providerId: String) = Unit
            override fun getRoleModel(role: String): String = "model"
            override fun setRoleModel(role: String, modelId: String) = Unit
        }
        val fakeGrokGateway = object : GrokAuthGateway {
            override suspend fun startDeviceLogin(): GrokDeviceLoginChallenge = error("unused")
            override suspend fun pollDeviceLogin(challenge: GrokDeviceLoginChallenge): GrokAuthSession? = null
            override suspend fun refreshSession(session: GrokAuthSession): GrokAuthSession = error("unused")
        }
        val fakeGrokRepo = object : GrokAuthRepository {
            override fun loadSession(): GrokAuthSession? = null
            override fun saveSession(session: GrokAuthSession) = Unit
            override fun clearSession() = Unit
        }
        val grokAuth = ManageGrokAuthUseCase(fakeGrokGateway, fakeGrokRepo, dispatchers = dispatchers)
        val resolver = ResolveAnalysisCredentialUseCase(fakeKeyRepo, grokAuth, dispatchers)
        val classifyUseCase = ClassifyWildcardLinesUseCase(fakeAiGateway, resolver, dispatchers)
        val saveUseCase = SaveWildcardClassifyResultUseCase(fileManager, dispatchers)
        val keyManager = ManageGeminiApiKeysUseCase(fakeKeyRepo, dispatchers)

        return WildcardViewModel(
            manageWildcardFiles = ManageWildcardFilesUseCase(
                repository = fileManager,
                dispatchers = dispatchers
            ),
            clipboardGateway = clipboardGateway,
            classifyWildcardLines = classifyUseCase,
            saveWildcardClassifyResult = saveUseCase,
            analysisKeyManager = keyManager,
            coroutineScope = CoroutineScope(Dispatchers.Unconfined),
            saveWildcardFolder = folderRepo
        ).also {
            it.onFolderAccessChanged(canModifyFiles)
        }
    }

    private class FakeWildcardFileManager(
        vararg initialFiles: Pair<String, String>
    ) : WildcardFileRepository {
        private val files = linkedMapOf<String, String>()

        init {
            initialFiles.forEach { (fileName, content) ->
                files[fileName] = content
            }
        }

        override fun listFiles(): List<WildcardTextFile> {
            return files.keys
                .sortedBy { it.lowercase() }
                .map { fileName -> file(fileName) }
        }

        override fun readFile(file: WildcardTextFile): String {
            return files[file.fileName] ?: throw WildcardFileException("파일을 열지 못했습니다.")
        }

        override fun createFile(fileName: String): WildcardTextFile {
            val normalizedName = WildcardFileName.normalize(fileName)
                ?: throw WildcardFileException("파일명을 입력해주세요.")
            if (files.keys.any { it.equals(normalizedName, ignoreCase = true) }) {
                throw WildcardFileException("이미 같은 이름의 파일이 있습니다.")
            }

            files[normalizedName] = ""
            return file(normalizedName)
        }

        override fun writeFile(file: WildcardTextFile, text: String) {
            if (!files.containsKey(file.fileName)) {
                throw WildcardFileException("파일을 저장하지 못했습니다.")
            }
            files[file.fileName] = text
        }

        override fun deleteFile(file: WildcardTextFile) {
            files.remove(file.fileName)
        }

        override fun renameFile(file: WildcardTextFile, newName: String): WildcardTextFile {
            val normalizedName = WildcardFileName.normalize(newName)
                ?: throw WildcardFileException("파일 이름을 입력해주세요.")
            if (files.keys.any { it != file.fileName && it.equals(normalizedName, ignoreCase = true) }) {
                throw WildcardFileException("이미 같은 이름의 파일이 있습니다.")
            }

            val content = files.remove(file.fileName) ?: ""
            files[normalizedName] = content
            return file(normalizedName)
        }

        fun contentOf(fileName: String): String = files[fileName].orEmpty()

        private fun file(fileName: String): WildcardTextFile {
            return WildcardTextFile(
                id = fileName,
                fileName = fileName
            )
        }
    }

    private class FakeClipboardGateway(
        private val readableText: String = ""
    ) : ClipboardGateway {
        var writtenText: String = ""

        override fun readText(): String = readableText

        override fun writeText(text: String) {
            writtenText = text
        }
    }

    private class FakeWildcardFolderRepository(
        private var saveResult: FolderSelectionResult = FolderSelectionResult.Success,
        initialFolderUri: String? = null
    ) : WildcardFolderRepository {
        var storedFolderUri: String? = initialFolderUri
        var lastSavedUri: String? = null
        var saveCallCount: Int = 0

        override fun save(folderUri: String): FolderSelectionResult {
            saveCallCount++
            lastSavedUri = folderUri
            if (saveResult is FolderSelectionResult.Success) {
                this.storedFolderUri = folderUri
            }
            return saveResult
        }

        override fun getFolderUri(): String? = storedFolderUri
    }

    private class ManualDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queue.addLast(block)
        }

        fun runAll() {
            while (queue.isNotEmpty()) {
                queue.removeFirst().run()
            }
        }
    }
}
