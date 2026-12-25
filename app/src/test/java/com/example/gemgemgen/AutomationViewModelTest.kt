// 역할: 자동화 뷰모델의 상태 변경, 화면 액션 인터페이스, 자동완성 상용구 칩 롱프레스 직행 수정, 수신 기기 선행 예약 생성·송신 단독 계정 전환·추천 전환 확인/임시 닫기/불가 차단 및 진행 중 유지 흐름 및 비즈니스 이벤트 흐름을 검증합니다.
package com.example.gemgemgen

import androidx.compose.ui.text.TextRange
import com.example.gemgemgen.automation.android.*
import com.example.gemgemgen.automation.domain.*
import com.example.gemgemgen.automation.usecase.*
import com.example.gemgemgen.core.*
import com.example.gemgemgen.environment.android.*
import com.example.gemgemgen.environment.domain.*
import com.example.gemgemgen.environment.usecase.*
import com.example.gemgemgen.ui.*
import com.example.gemgemgen.automation.ui.*
import com.example.gemgemgen.wildcard.ui.*
import com.example.gemgemgen.wildcard.domain.*
import com.example.gemgemgen.wildcard.usecase.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.gemgemgen.remote.domain.*
import com.example.gemgemgen.remote.usecase.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AutomationViewModelTest {
    @Test
    fun importPromptFromClipboard_updatesPromptTemplate() {
        val viewModel = viewModel(clipboardText = "clipboard prompt")

        viewModel.promptEditor.importPromptFromClipboard()

        assertEquals("clipboard prompt", viewModel.uiState.value.promptTemplate)
        assertEquals(
            "clipboard prompt",
            viewModel.promptTemplateTextFieldState.text.toString()
        )
    }

    @Test
    fun insertTopInstruction_prependsWithBlankLineBeforeExistingBody() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("user body")

        viewModel.insertTopInstruction()

        val expected = SystemInstructionPrompt.text + "\n\n" + "user body"
        assertEquals(expected, viewModel.uiState.value.promptTemplate)
        assertEquals(
            expected,
            viewModel.promptTemplateTextFieldState.text.toString()
        )
        assertEquals(
            TextRange(SystemInstructionPrompt.text.length + 2),
            viewModel.promptTemplateTextFieldState.selection
        )
    }

    @Test
    fun insertTopInstruction_doubleTapPrependsAgain() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("body")

        viewModel.insertTopInstruction()
        val once = viewModel.uiState.value.promptTemplate
        viewModel.insertTopInstruction()
        val twice = viewModel.uiState.value.promptTemplate

        assertEquals(
            SystemInstructionPrompt.text + "\n\n" + once,
            twice
        )
    }

    @Test
    fun insertTopInstruction_prependsToEmptyPrompt() {
        val viewModel = viewModel()

        viewModel.insertTopInstruction()

        assertEquals(
            SystemInstructionPrompt.text,
            viewModel.uiState.value.promptTemplate
        )
        assertEquals(
            SystemInstructionPrompt.text,
            viewModel.promptTemplateTextFieldState.text.toString()
        )
        assertEquals(
            TextRange(SystemInstructionPrompt.text.length),
            viewModel.promptTemplateTextFieldState.selection
        )
    }

    @Test
    fun insertBottomInstruction_whenBottomNull_opensInstructionConfigDialogWithBottomTab() {
        val viewModel = viewModel()

        viewModel.insertBottomInstruction()

        assertTrue(viewModel.uiState.value.showInstructionConfigDialog)
        assertEquals(InstructionTab.BOTTOM, viewModel.uiState.value.instructionConfigDialogInitialTab)
    }

    @Test
    fun insertBottomInstruction_withConfiguredBottom_appendsToExistingPrompt() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("user body")
        viewModel.saveInstructionConfig(
            PromptInstructionConfig(
                topInstruction = "Custom Top",
                bottomInstruction = "Custom Bottom"
            )
        )

        viewModel.insertBottomInstruction()

        val expected = "user body\n\nCustom Bottom"
        assertEquals(expected, viewModel.uiState.value.promptTemplate)
        assertEquals(expected, viewModel.promptTemplateTextFieldState.text.toString())
        assertEquals(TextRange(expected.length), viewModel.promptTemplateTextFieldState.selection)
    }

    @Test
    fun saveInstructionConfig_updatesConfigAndClosesDialog() {
        val viewModel = viewModel()
        viewModel.openInstructionConfigDialog(InstructionTab.TOP)
        assertTrue(viewModel.uiState.value.showInstructionConfigDialog)

        val newConfig = PromptInstructionConfig(
            topInstruction = "New Top",
            bottomInstruction = "New Bottom"
        )
        viewModel.saveInstructionConfig(newConfig)

        assertFalse(viewModel.uiState.value.showInstructionConfigDialog)
        assertEquals(newConfig, viewModel.uiState.value.promptInstructionConfig)
    }

    @Test
    fun copyPromptToClipboard_writesPromptTemplate() {
        val clipboardGateway = FakeClipboardGateway()
        val viewModel = viewModel(clipboardGateway = clipboardGateway)

        viewModel.promptEditor.onPromptTemplateChange("prompt to copy")
        viewModel.promptEditor.copyPromptToClipboard()

        assertEquals("prompt to copy", clipboardGateway.writtenText)
    }

    @Test
    fun copyPromptToClipboard_withBlankPromptDoesNothing() {
        val clipboardGateway = FakeClipboardGateway()
        val viewModel = viewModel(clipboardGateway = clipboardGateway)

        viewModel.promptEditor.onPromptTemplateChange("   ")
        viewModel.promptEditor.copyPromptToClipboard()

        assertEquals("", clipboardGateway.writtenText)
    }

    @Test
    fun replacePromptTemplateSegment_preservesOtherEditsAndReplacesSegment() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("quality, red hair and blue dress, masterpiece")

        val replacedStart = viewModel.promptEditor.replacePromptTemplateSegment(
            expectedSegment = "blue dress",
            replacement = "검은 원피스",
            preferredStartIndex = 13
        )

        assertEquals(22, replacedStart)
        assertEquals(
            "quality, red hair and 검은 원피스, masterpiece",
            viewModel.uiState.value.promptTemplate
        )
    }

    @Test
    fun replacePromptTemplateSegment_doesNotChangePromptWhenSegmentIsMissing() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("사용자가 수정한 프롬프트")

        val replacedStart = viewModel.promptEditor.replacePromptTemplateSegment(
            expectedSegment = "blue dress",
            replacement = "검은 원피스",
            preferredStartIndex = 13
        )

        assertEquals(null, replacedStart)
        assertEquals("사용자가 수정한 프롬프트", viewModel.uiState.value.promptTemplate)
    }

    @Test
    fun onPromptTemplateChange_withSameText_preservesSelection() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("abcdef")
        viewModel.promptTemplateTextFieldState.edit {
            selection = TextRange(1, 4)
        }

        viewModel.promptEditor.onPromptTemplateChange("abcdef")

        assertEquals(
            TextRange(1, 4),
            viewModel.promptTemplateTextFieldState.selection
        )
    }

    @Test
    fun onPromptTemplateChange_withDifferentText_placesCursorAtEnd() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("before")
        viewModel.promptTemplateTextFieldState.edit {
            selection = TextRange(1, 3)
        }

        viewModel.promptEditor.onPromptTemplateChange("after")

        assertEquals(
            TextRange("after".length),
            viewModel.promptTemplateTextFieldState.selection
        )
    }

    @Test
    fun navigatePromptHistoryBackAndForward_traversesExecutionHistory() {
        val repo = FakePromptHistoryRepository()
        val store = PromptHistoryStore(repo)
        store.record("과거 프롬프트 1")
        store.record("과거 프롬프트 2 (최신)")
        val viewModel = viewModel(promptHistoryStore = store)
        viewModel.promptEditor.onPromptTemplateChange("현재 작성 중인 글")

        assertTrue(viewModel.uiState.value.editor.canNavigateHistoryBack)
        assertTrue(!viewModel.uiState.value.editor.canNavigateHistoryForward)

        // 뒤로 1단계: 최신 실행기록 복원
        viewModel.promptEditor.navigatePromptHistoryBack()
        assertEquals("과거 프롬프트 2 (최신)", viewModel.uiState.value.promptTemplate)
        assertEquals("과거 프롬프트 2 (최신)", viewModel.promptTemplateTextFieldState.text.toString())
        assertTrue(viewModel.uiState.value.editor.isHistoryIndicatorVisible)
        assertTrue(viewModel.uiState.value.editor.canNavigateHistoryForward)

        // 뒤로 2단계: 그 전 실행기록 복원
        viewModel.promptEditor.navigatePromptHistoryBack()
        assertEquals("과거 프롬프트 1", viewModel.uiState.value.promptTemplate)
        assertEquals("과거 프롬프트 1", viewModel.promptTemplateTextFieldState.text.toString())
        assertTrue(!viewModel.uiState.value.editor.canNavigateHistoryBack)

        // 앞으로 1단계: 최신 실행기록 복원
        viewModel.promptEditor.navigatePromptHistoryForward()
        assertEquals("과거 프롬프트 2 (최신)", viewModel.uiState.value.promptTemplate)

        // 앞으로 2단계: 원래 초안(Draft) 복원 & 인디케이터 숨김
        viewModel.promptEditor.navigatePromptHistoryForward()
        assertEquals("현재 작성 중인 글", viewModel.uiState.value.promptTemplate)
        assertEquals("현재 작성 중인 글", viewModel.promptTemplateTextFieldState.text.toString())
        assertTrue(!viewModel.uiState.value.editor.isHistoryIndicatorVisible)
        assertTrue(!viewModel.uiState.value.editor.canNavigateHistoryForward)
    }

    @Test
    fun runAutomation_recordsCurrentPromptAndHidesHistoryIndicator() {
        val repo = FakePromptHistoryRepository()
        val store = PromptHistoryStore(repo)
        store.record("과거 기록 1")
        val viewModel = viewModel(promptHistoryStore = store)
        viewModel.promptEditor.onPromptTemplateChange("신규 실행 프롬프트")

        // 네비게이션으로 과거 기록을 보던 중 (인디케이터 노출 상태)
        viewModel.promptEditor.navigatePromptHistoryBack()
        assertTrue(viewModel.uiState.value.editor.isHistoryIndicatorVisible)

        // 다시 신규 프롬프트 작성 후 자동화 시작
        viewModel.promptEditor.onPromptTemplateChange("신규 실행 프롬프트")
        val decision = viewModel.runAutomation()
        assertTrue(decision is AutomationStartDecision.Started)

        // 인디케이터가 즉시 닫히고, 방금 실행한 프롬프트가 히스토리 1순위로 저장 및 편집기에 반영됨
        assertTrue(!viewModel.uiState.value.editor.isHistoryIndicatorVisible)
        assertEquals(2, viewModel.uiState.value.editor.historyDotCount)
        assertEquals("신규 실행 프롬프트", store.load().first().prompt)
        assertEquals(2, store.load().size)
        assertEquals(1, repo.loadCallCount)
    }

    @Test
    fun toggleParagraphSelectionMode_enablesAndClearsMode() {
        val viewModel = viewModel()

        viewModel.promptEditor.toggleParagraphSelectionMode()

        assertTrue(viewModel.uiState.value.editor.isParagraphSelectionMode)
        assertEquals("", viewModel.uiState.value.editor.paragraphSelectionMessage)

        viewModel.promptEditor.toggleParagraphSelectionMode()

        assertTrue(!viewModel.uiState.value.editor.isParagraphSelectionMode)
        assertEquals(null, viewModel.uiState.value.editor.selectedParagraphRange)
    }

    @Test
    fun selectPromptParagraphAt_selectsTouchedNonBlankLine() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("첫째\n둘째\n셋째")
        viewModel.promptEditor.toggleParagraphSelectionMode()

        viewModel.promptEditor.selectPromptParagraphAt(4)

        assertEquals(
            PromptParagraphRange(3, 5),
            viewModel.uiState.value.editor.selectedParagraphRange
        )
    }

    @Test
    fun selectPromptParagraphAt_blankLine_clearsSelection() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("첫째\n\n셋째")
        viewModel.promptEditor.toggleParagraphSelectionMode()

        viewModel.promptEditor.selectPromptParagraphAt(3)

        assertEquals(null, viewModel.uiState.value.editor.selectedParagraphRange)
        assertTrue(viewModel.uiState.value.editor.paragraphSelectionMessage.contains("빈 줄"))
    }

    @Test
    fun importPromptFromClipboard_inSelectionMode_replacesOnlySelectedParagraph() {
        val viewModel = viewModel(clipboardText = "새 장소\n보조 설명")
        viewModel.promptEditor.onPromptTemplateChange("인물\n장소\n조명")
        viewModel.promptEditor.toggleParagraphSelectionMode()
        viewModel.promptEditor.selectPromptParagraphAt(4)

        viewModel.promptEditor.importPromptFromClipboard()

        assertEquals(
            "인물\n새 장소\n보조 설명\n조명",
            viewModel.uiState.value.promptTemplate
        )
        assertTrue(!viewModel.uiState.value.editor.isParagraphSelectionMode)
        assertEquals(
            TextRange("인물\n새 장소\n보조 설명".length),
            viewModel.promptTemplateTextFieldState.selection
        )
    }

    @Test
    fun replaceSelectedPromptParagraph_replacesOnlySelectedParagraph() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("인물\n장소\n조명")
        viewModel.promptEditor.toggleParagraphSelectionMode()
        viewModel.promptEditor.selectPromptParagraphAt(4)

        viewModel.promptEditor.replaceSelectedPromptParagraph("새 장소\n보조 설명")

        assertEquals(
            "인물\n새 장소\n보조 설명\n조명",
            viewModel.uiState.value.promptTemplate
        )
        assertTrue(!viewModel.uiState.value.editor.isParagraphSelectionMode)
        assertEquals(
            TextRange("인물\n새 장소\n보조 설명".length),
            viewModel.promptTemplateTextFieldState.selection
        )
    }

    @Test
    fun replaceSelectedPromptParagraph_blankText_keepsSelectedParagraph() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("인물\n장소")
        viewModel.promptEditor.toggleParagraphSelectionMode()
        viewModel.promptEditor.selectPromptParagraphAt(4)

        viewModel.promptEditor.replaceSelectedPromptParagraph("   ")

        assertEquals("인물\n장소", viewModel.uiState.value.promptTemplate)
        assertTrue(viewModel.uiState.value.editor.isParagraphSelectionMode)
        assertEquals(
            PromptParagraphRange(3, 5),
            viewModel.uiState.value.editor.selectedParagraphRange
        )
    }

    @Test
    fun importPromptFromClipboard_withoutSelection_keepsTextAndMode() {
        val viewModel = viewModel(clipboardText = "새 장소")
        viewModel.promptEditor.onPromptTemplateChange("인물\n장소")
        viewModel.promptEditor.toggleParagraphSelectionMode()

        viewModel.promptEditor.importPromptFromClipboard()

        assertEquals("인물\n장소", viewModel.uiState.value.promptTemplate)
        assertTrue(viewModel.uiState.value.editor.isParagraphSelectionMode)
        assertTrue(viewModel.uiState.value.editor.paragraphSelectionMessage.contains("먼저"))
    }

    @Test
    fun importPromptFromClipboard_blankClipboard_keepsSelectedParagraph() {
        val viewModel = viewModel(clipboardText = "   ")
        viewModel.promptEditor.onPromptTemplateChange("인물\n장소")
        viewModel.promptEditor.toggleParagraphSelectionMode()
        viewModel.promptEditor.selectPromptParagraphAt(4)

        viewModel.promptEditor.importPromptFromClipboard()

        assertEquals("인물\n장소", viewModel.uiState.value.promptTemplate)
        assertTrue(viewModel.uiState.value.editor.isParagraphSelectionMode)
        assertEquals(
            PromptParagraphRange(3, 5),
            viewModel.uiState.value.editor.selectedParagraphRange
        )
    }

    @Test
    fun deleteSelectedPromptParagraph_deletesTextButKeepsLineBreaks() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("인물\n장소\n조명")
        viewModel.promptEditor.toggleParagraphSelectionMode()
        viewModel.promptEditor.selectPromptParagraphAt(4)

        viewModel.promptEditor.deleteSelectedPromptParagraph()

        assertEquals("인물\n\n조명", viewModel.uiState.value.promptTemplate)
        assertEquals(
            TextRange("인물\n".length),
            viewModel.promptTemplateTextFieldState.selection
        )
        assertTrue(!viewModel.uiState.value.editor.isParagraphSelectionMode)
    }

    @Test
    fun cancelParagraphSelection_clearsSelectionState() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("인물\n장소")
        viewModel.promptEditor.toggleParagraphSelectionMode()
        viewModel.promptEditor.selectPromptParagraphAt(4)

        viewModel.promptEditor.cancelParagraphSelection()

        assertTrue(!viewModel.uiState.value.editor.isParagraphSelectionMode)
        assertEquals(null, viewModel.uiState.value.editor.selectedParagraphRange)
        assertEquals("", viewModel.uiState.value.editor.paragraphSelectionMessage)
    }

    @Test
    fun onRepeatCountChange_usesSharedNormalizationRule() {
        val viewModel = viewModel()

        viewModel.onRepeatCountChange("a12b")

        assertEquals("12", viewModel.uiState.value.repeatCountText)
    }

    @Test
    fun refreshStatus_updatesEnvironmentStatus() {
        val environment = FakeEnvironmentStatusReader(EnvironmentStatus())
        val viewModel = viewModel(environmentStatusReader = environment)

        environment.status = readyEnvironment()
        viewModel.refreshStatus()

        assertTrue(
            viewModel.uiState.value.environmentStatus.isReadyFor(AutomationTargetApp.GEMINI)
        )
    }

    @Test
    fun init_restoresLastRunSnapshot() {
        val snapshotStorage = FakeLastRunSnapshotStorage(
            promptTemplate = "saved prompt",
            repeatCountText = "12",
            targetApp = AutomationTargetApp.CHATGPT.storageValue
        )

        val viewModel = viewModel(
            lastRunSnapshotStore = LastRunSnapshotStore(snapshotStorage)
        )

        assertEquals("saved prompt", viewModel.uiState.value.promptTemplate)
        assertEquals("12", viewModel.uiState.value.repeatCountText)
        assertEquals(AutomationTargetApp.CHATGPT, viewModel.uiState.value.selectedTargetApp)
    }

    @Test
    fun refreshStatus_keepsSetupDisplayInfoSeparateFromReadinessStatus() {
        val setupInfo = EnvironmentSetupInfo(
            wildcardDirectoryPath = "content://wildcard",
            nullKeyboardTargetImeId = "null/.Ime",
            adbGrantCommand = "adb grant command"
        )
        val environment = FakeEnvironmentStatusReader(
            status = readyEnvironment(),
            setupInfo = setupInfo
        )
        val viewModel = viewModel(environmentStatusReader = environment)

        viewModel.refreshStatus()

        assertEquals(setupInfo, viewModel.uiState.value.environmentSetupInfo)
        assertTrue(
            viewModel.uiState.value.environmentStatus
                .isReadyFor(AutomationTargetApp.GEMINI)
        )
    }

    @Test
    fun init_missingTargetAppInOldSnapshotDefaultsToGemini() {
        val viewModel = viewModel(
            lastRunSnapshotStore = LastRunSnapshotStore(
                FakeLastRunSnapshotStorage(
                    promptTemplate = "saved prompt",
                    repeatCountText = "3",
                    targetApp = ""
                )
            )
        )

        assertEquals(AutomationTargetApp.GEMINI, viewModel.uiState.value.selectedTargetApp)
    }


    @Test
    fun runAutomation_savesLastRunSnapshotWhenRunStarts() {
        val snapshotStorage = FakeLastRunSnapshotStorage()
        val viewModel = viewModel(
            lastRunSnapshotStore = LastRunSnapshotStore(snapshotStorage)
        )

        viewModel.promptEditor.onPromptTemplateChange("prompt to resume")
        viewModel.onRepeatCountChange("7")
        viewModel.onTargetAppSelected(AutomationTargetApp.CHATGPT)
        viewModel.runAutomation()

        assertEquals("prompt to resume", snapshotStorage.promptTemplate)
        assertEquals("7", snapshotStorage.repeatCountText)
        assertEquals(AutomationTargetApp.CHATGPT.storageValue, snapshotStorage.targetApp)
    }

    @Test
    fun onRepeatCountChange_whileRunning_updatesEngineBadgeAndLastRunDefault() {
        val snapshotStorage = FakeLastRunSnapshotStorage()
        val holdingService = HoldingPromptAutomationGateway(
            progressState = AutomationRunState.Running("전송 중", currentIndex = 1, totalCount = 5)
        )
        val snapshotStore = LastRunSnapshotStore(snapshotStorage)
        val viewModel = viewModel(
            lastRunSnapshotStore = snapshotStore,
            automationRunner = automation(
                service = holdingService
            )
        )

        viewModel.promptEditor.onPromptTemplateChange("live prompt")
        viewModel.onRepeatCountChange("5")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.isRunning }
        waitUntil { holdingService.sentPrompts.isNotEmpty() }

        viewModel.onRepeatCountChange("7")

        assertEquals("7", viewModel.uiState.value.repeatCountText)
        assertEquals("7", viewModel.automationBarUiState.value.repeatCountText)
        val barState = viewModel.automationBarUiState.value.automationState
        assertTrue(barState is AutomationRunState.Running)
        assertEquals(7, (barState as AutomationRunState.Running).totalCount)
        assertEquals("7", snapshotStorage.repeatCountText)
        assertEquals("live prompt", snapshotStorage.promptTemplate)
    }

    @Test
    fun runAutomation_doesNotOverwriteClipboardWhenRunStarts() {
        val clipboardGateway = FakeClipboardGateway("user personal clipboard")
        val viewModel = viewModel(
            clipboardGateway = clipboardGateway
        )

        viewModel.promptEditor.onPromptTemplateChange("base __hair__ prompt")
        viewModel.runAutomation()

        assertEquals("", clipboardGateway.writtenText)
        assertEquals("user personal clipboard", clipboardGateway.readText())
    }

    @Test
    fun runAutomation_showsPreparingStateUntilWildcardPreparationFinishes() {
        val prepareStarted = CountDownLatch(1)
        val allowPrepareToFinish = CountDownLatch(1)
        val service = FakePromptAutomationGateway()
        val viewModel = viewModel(
            lastRunSnapshotStore = LastRunSnapshotStore(
                FakeLastRunSnapshotStorage(
                    promptTemplate = "base __hair__",
                    repeatCountText = "1"
                )
            ),
            automationRunner = automation(
                service = service,
                loadWildcards = {
                    prepareStarted.countDown()
                    assertTrue(allowPrepareToFinish.await(2, TimeUnit.SECONDS))
                    emptyList()
                },
                dispatchers = AppDispatchers(io = Dispatchers.Default)
            ),
            dispatchers = AppDispatchers(io = Dispatchers.Default),
            coroutineScope = CoroutineScope(Dispatchers.Unconfined)
        )
        waitUntil {
            viewModel.uiState.value.environmentStatus.isReadyFor(AutomationTargetApp.GEMINI) &&
                viewModel.uiState.value.promptTemplate == "base __hair__"
        }

        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())

        assertEquals(
            AutomationRunState.Running("자동화 준비 중"),
            viewModel.uiState.value.automationState
        )
        assertTrue(prepareStarted.await(2, TimeUnit.SECONDS))
        assertEquals(emptyList<String>(), service.sentPrompts)

        allowPrepareToFinish.countDown()

        waitUntil { service.sentPrompts.isNotEmpty() }
        assertEquals(ExecuteAutomationLoopUseCase.MARKER_PROMPT, service.sentPrompts.first())
    }

    @Test
    fun runAutomation_keepsDetailedProgressInAutomationBarState() {
        val service = HoldingPromptAutomationGateway(
            AutomationRunState.Running(
                step = "typing prompt",
                currentIndex = 1,
                totalCount = 2
            )
        )
        val viewModel = viewModel(
            automationRunner = automation(service = service)
        )

        viewModel.promptEditor.onPromptTemplateChange("base prompt")

        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())

        assertTrue(viewModel.uiState.value.automationState is AutomationRunState.Running)
        assertEquals(
            AutomationRunState.Running("자동화 준비 중"),
            viewModel.uiState.value.automationState
        )
        val automationBarState = viewModel.automationBarUiState.value.automationState
        assertTrue(automationBarState is AutomationRunState.Running)
        assertEquals("typing prompt", (automationBarState as AutomationRunState.Running).step)
        assertTrue(viewModel.uiState.value.automationState != automationBarState)
        assertTrue(!viewModel.uiState.value.canRun)
    }

    @Test
    fun runAutomation_updatesMainAndBarStateWhenFinished() {
        val viewModel = viewModel()

        viewModel.promptEditor.onPromptTemplateChange("base prompt")

        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())

        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }
        assertEquals(AutomationRunState.Success, viewModel.uiState.value.automationState)
        assertEquals(
            AutomationRunState.Success,
            viewModel.automationBarUiState.value.automationState
        )
    }

    @Test
    fun cleanDeviceMemory_updatesSuccessResult() {
        val gateway = FakeMemoryCleanupGateway(MemoryCleanupResult.Success)
        val viewModel = viewModel(
            cleanMemoryGateway = gateway
        )

        viewModel.cleanDeviceMemory()

        assertEquals(1, gateway.cleanCount)
        assertTrue(!viewModel.uiState.value.isMaintenanceBusy)
        assertTrue(viewModel.uiState.value.maintenanceMessage.contains("메모리 정리"))
    }

    @Test
    fun cleanDeviceMemory_inSenderMode_delegatesToRemoteGateway() {
        val remoteGateway = object : com.example.gemgemgen.remote.usecase.RemoteAutomationGateway {
            var cleanCount = 0
            private val currentStatus = kotlinx.coroutines.flow.MutableStateFlow(
                com.example.gemgemgen.remote.domain.RemoteAutomationStatus(
                    mode = AutomationMode.SENDER,
                    discoveredDeviceName = "S24 FE",
                    isPaired = true
                )
            )
            override val status: kotlinx.coroutines.flow.StateFlow<com.example.gemgemgen.remote.domain.RemoteAutomationStatus> = currentStatus

            override fun selectMode(mode: AutomationMode) {
                currentStatus.value = currentStatus.value.copy(mode = mode)
            }
                override suspend fun disconnect(): RemoteActionResult = RemoteActionResult.Success
            override suspend fun send(
                request: com.example.gemgemgen.remote.domain.RemoteAutomationRequest
            ) = Unit
            override fun updateRepeatCount(requestId: String, repeatCount: Int) = Unit
            override fun forceStop(requestId: String?) = Unit
            override suspend fun cleanMemory(): RemoteActionResult {
                cleanCount += 1
                return RemoteActionResult.Success
            }
        }
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val viewModel = viewModel(
            manageRemoteAutomation = manageRemote
        )

        viewModel.cleanDeviceMemory()

        assertEquals(1, remoteGateway.cleanCount)
        assertTrue(viewModel.uiState.value.maintenanceMessage.contains("수신 기기 메모리를 정리했습니다"))
    }

    @Test
    fun cleanDeviceMemory_updatesFailureAndAccessibilityResults() {
        val failureGateway = FakeMemoryCleanupGateway(
            MemoryCleanupResult.Failure("clean button missing")
        )
        val failureViewModel = viewModel(
            cleanMemoryGateway = failureGateway
        )

        failureViewModel.cleanDeviceMemory()

        assertTrue(
            failureViewModel.uiState.value.maintenanceMessage.contains("clean button missing")
        )

        val unavailableGateway = FakeMemoryCleanupGateway(
            MemoryCleanupResult.AccessibilityUnavailable
        )
        val unavailableViewModel = viewModel(
            cleanMemoryGateway = unavailableGateway
        )

        unavailableViewModel.cleanDeviceMemory()

        assertTrue(
            unavailableViewModel.uiState.value.maintenanceMessage.contains("접근성")
        )
    }

    @Test
    fun cleanDeviceMemory_schedulesAndTogglesWhileAutomationRuns() {
        val gateway = FakeMemoryCleanupGateway(MemoryCleanupResult.Success)
        val runner = HoldingPromptAutomationGateway(
            AutomationRunState.Running("running")
        )
        val viewModel = viewModel(
            automationRunner = automation(service = runner),
            cleanMemoryGateway = gateway
        )
        viewModel.promptEditor.onPromptTemplateChange("base")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())

        // 1회 클릭: 예약 등록
        viewModel.cleanDeviceMemory()
        assertEquals(0, gateway.cleanCount)
        assertTrue(viewModel.uiState.value.isMemoryCleanupScheduled)
        assertTrue(viewModel.uiState.value.maintenanceMessage.contains("예약"))

        // 2회 클릭: 예약 취소 토글
        viewModel.cleanDeviceMemory()
        assertEquals(0, gateway.cleanCount)
        assertFalse(viewModel.uiState.value.isMemoryCleanupScheduled)
        assertTrue(viewModel.uiState.value.maintenanceMessage.contains("취소"))
    }

    @Test
    fun cleanDeviceMemory_scheduled_executesOnAutomationSuccess() {
        val gateway = FakeMemoryCleanupGateway(MemoryCleanupResult.Success)
        val runner = HoldingPromptAutomationGateway(
            AutomationRunState.Running("running")
        )
        val viewModel = viewModel(
            automationRunner = automation(service = runner),
            cleanMemoryGateway = gateway
        )
        viewModel.promptEditor.onPromptTemplateChange("base")
        viewModel.onRepeatCountChange("1")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())

        viewModel.cleanDeviceMemory()
        assertTrue(viewModel.uiState.value.isMemoryCleanupScheduled)

        // 마커 완료 후 본문 프롬프트 완료 -> 자동화 성공 전이
        runner.doneCallback?.invoke()
        runner.doneCallback?.invoke()

        // 300ms 지연 후 실행 완료 검증
        waitUntil(timeoutMillis = 2000) { gateway.cleanCount == 1 }
        assertFalse(viewModel.uiState.value.isMemoryCleanupScheduled)
    }

    @Test
    fun cleanDeviceMemory_scheduled_executesOnAutomationFailure() {
        val gateway = FakeMemoryCleanupGateway(MemoryCleanupResult.Success)
        val runner = HoldingPromptAutomationGateway(
            AutomationRunState.Running("running")
        )
        val viewModel = viewModel(
            automationRunner = automation(service = runner),
            cleanMemoryGateway = gateway
        )
        viewModel.promptEditor.onPromptTemplateChange("base")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())

        viewModel.cleanDeviceMemory()
        assertTrue(viewModel.uiState.value.isMemoryCleanupScheduled)

        // 자동화 실패로 전이
        runner.stateCallback?.invoke(AutomationRunState.Failure("오류 발생"))

        // 300ms 지연 후 실행 완료 검증
        waitUntil(timeoutMillis = 2000) { gateway.cleanCount == 1 }
        assertFalse(viewModel.uiState.value.isMemoryCleanupScheduled)
    }

    @Test
    fun cleanDeviceMemory_scheduled_canceledOnAutomationStopped() {
        val gateway = FakeMemoryCleanupGateway(MemoryCleanupResult.Success)
        val runner = HoldingPromptAutomationGateway(
            AutomationRunState.Running("running")
        )
        val viewModel = viewModel(
            automationRunner = automation(service = runner),
            cleanMemoryGateway = gateway
        )
        viewModel.promptEditor.onPromptTemplateChange("base")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())

        viewModel.cleanDeviceMemory()
        assertTrue(viewModel.uiState.value.isMemoryCleanupScheduled)

        // 수동 취소 실행 -> 예약 해제
        viewModel.cancelAutomation()

        assertFalse(viewModel.uiState.value.isMemoryCleanupScheduled)
        Thread.sleep(400)
        assertEquals(0, gateway.cleanCount)
    }

    @Test
    fun toggleStartSchedule_ignoredWhenIdleAndTogglesWhenRunning() {
        val runner = HoldingPromptAutomationGateway(AutomationRunState.Running("running"))
        val viewModel = viewModel(automationRunner = automation(service = runner))
        viewModel.promptEditor.onPromptTemplateChange("first")

        // 대기 중에는 예약 토글 무시
        viewModel.toggleStartSchedule()
        assertFalse(viewModel.uiState.value.isStartScheduled)

        // 실행 중에는 토글 ON/OFF 가능
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        viewModel.toggleStartSchedule()
        assertTrue(viewModel.uiState.value.isStartScheduled)

        viewModel.toggleStartSchedule()
        assertFalse(viewModel.uiState.value.isStartScheduled)
    }

    @Test
    fun toggleStartSchedule_onSuccess_startsOnceWithLatestPromptAndResetsFlag() {
        val runner = HoldingPromptAutomationGateway(AutomationRunState.Running("running"))
        val viewModel = viewModel(automationRunner = automation(service = runner))
        viewModel.promptEditor.onPromptTemplateChange("first prompt")
        viewModel.onRepeatCountChange("1")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())

        // 실행 중 예약 ON + 다음 프롬프트로 수정
        viewModel.toggleStartSchedule()
        assertTrue(viewModel.uiState.value.isStartScheduled)
        viewModel.promptEditor.onPromptTemplateChange("second prompt")

        // 1차 자동화 완료 (마커 + 본문)
        runner.doneCallback?.invoke()
        runner.doneCallback?.invoke()

        // 300ms 지연 후 최신 프롬프트로 2차 자동화가 시작되고(마커 먼저 전송) 예약은 1회성으로 OFF 복귀
        waitUntil(timeoutMillis = 2000) {
            runner.sentPrompts.size == 3 &&
                runner.sentPrompts.last() == ExecuteAutomationLoopUseCase.MARKER_PROMPT
        }
        runner.doneCallback?.invoke()
        waitUntil(timeoutMillis = 2000) { runner.sentPrompts.any { it.contains("second prompt") } }
        assertFalse(viewModel.uiState.value.isStartScheduled)
        assertTrue(viewModel.uiState.value.isRunning)
    }

    @Test
    fun toggleStartSchedule_onFailureOrStop_cancelsWithoutRestart() {
        val runner = HoldingPromptAutomationGateway(AutomationRunState.Running("running"))
        val viewModel = viewModel(automationRunner = automation(service = runner))
        viewModel.promptEditor.onPromptTemplateChange("first prompt")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())

        viewModel.toggleStartSchedule()
        assertTrue(viewModel.uiState.value.isStartScheduled)
        val countBeforeFailure = runner.sentPrompts.size

        // 실패 시 예약 취소 및 재시작 안 함
        runner.stateCallback?.invoke(AutomationRunState.Failure("오류 발생"))
        assertFalse(viewModel.uiState.value.isStartScheduled)
        Thread.sleep(400)
        assertEquals(countBeforeFailure, runner.sentPrompts.size)

        // 수동 중지 시에도 예약 취소 및 재시작 안 함
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        viewModel.toggleStartSchedule()
        assertTrue(viewModel.uiState.value.isStartScheduled)
        val countBeforeStop = runner.sentPrompts.size
        viewModel.cancelAutomation()
        assertFalse(viewModel.uiState.value.isStartScheduled)
        Thread.sleep(400)
        assertEquals(countBeforeStop, runner.sentPrompts.size)
    }

    @Test
    fun toggleStartSchedule_whenPromptEmptyAtFinish_cancelsWithSnackbar() {
        val runner = HoldingPromptAutomationGateway(AutomationRunState.Running("running"))
        val viewModel = viewModel(automationRunner = automation(service = runner))
        viewModel.promptEditor.onPromptTemplateChange("first prompt")
        viewModel.onRepeatCountChange("1")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())

        viewModel.toggleStartSchedule()
        viewModel.promptEditor.onPromptTemplateChange("")

        runner.doneCallback?.invoke()
        runner.doneCallback?.invoke()

        waitUntil(timeoutMillis = 2000) {
            viewModel.uiState.value.snackbarMessage?.text == AutomationUiText.START_SCHEDULE_EMPTY_PROMPT_TEXT
        }
        assertFalse(viewModel.uiState.value.isRunning)
        assertFalse(viewModel.uiState.value.isStartScheduled)
    }

    @Test
    fun toggleStartSchedule_withMemoryCleanupScheduled_runsCleanupBeforeNextStart() {
        val gateway = FakeMemoryCleanupGateway(MemoryCleanupResult.Success)
        val runner = HoldingPromptAutomationGateway(AutomationRunState.Running("running"))
        val viewModel = viewModel(
            automationRunner = automation(service = runner),
            cleanMemoryGateway = gateway
        )
        viewModel.promptEditor.onPromptTemplateChange("first prompt")
        viewModel.onRepeatCountChange("1")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())

        viewModel.toggleStartSchedule()
        viewModel.cleanDeviceMemory()
        assertTrue(viewModel.uiState.value.isStartScheduled)
        assertTrue(viewModel.uiState.value.isMemoryCleanupScheduled)
        assertTrue(viewModel.uiState.value.hasMemoryCleanupOnScheduledStart)

        viewModel.promptEditor.onPromptTemplateChange("after cleanup prompt")
        runner.doneCallback?.invoke()
        runner.doneCallback?.invoke()

        waitUntil(timeoutMillis = 2000) {
            gateway.cleanCount == 1 &&
                runner.sentPrompts.size == 3 &&
                runner.sentPrompts.last() == ExecuteAutomationLoopUseCase.MARKER_PROMPT
        }
        runner.doneCallback?.invoke()
        waitUntil(timeoutMillis = 2000) {
            runner.sentPrompts.any { it.contains("after cleanup prompt") }
        }
        assertEquals(1, gateway.cleanCount)
        assertFalse(viewModel.uiState.value.isStartScheduled)
        assertFalse(viewModel.uiState.value.isMemoryCleanupScheduled)
    }

    @Test
    fun toggleStartSchedule_doesNotShowCleanupIconDuringPreStartCleanup() {
        val stateDuringPreStartCleanup = AutomationUiState(
            automationState = AutomationRunState.Running("메모리 정리 중..."),
            selectedTargetApp = AutomationTargetApp.GEMINI,
            autoMemoryCleanupEnabled = true,
            autoMemoryCleanupThresholdText = "20",
            cumulativeGeminiGenerationCount = 20,
            repeatCountText = "5",
            isPreStartCleanupInProgress = true
        )
        assertTrue(stateDuringPreStartCleanup.shouldAutoCleanMemoryBeforeStart)
        assertFalse(stateDuringPreStartCleanup.hasMemoryCleanupOnScheduledStart)

        val stateWithManualSchedule = stateDuringPreStartCleanup.copy(
            isMemoryCleanupScheduled = true
        )
        assertTrue(stateWithManualSchedule.hasMemoryCleanupOnScheduledStart)
    }

    @Test
    fun cleanDeviceMemory_blocksDuplicateCallsUntilFirstCompletes() {
        val gateway = ControlledMemoryCleanupGateway()
        val viewModel = viewModel(
            cleanMemoryGateway = gateway
        )

        viewModel.cleanDeviceMemory()
        assertTrue(gateway.started.await(2, TimeUnit.SECONDS))
        viewModel.cleanDeviceMemory()

        assertEquals(1, gateway.cleanCount)
        assertTrue(viewModel.uiState.value.maintenanceMessage.contains("이미"))

        gateway.result.complete(MemoryCleanupResult.Success)
        waitUntil { !viewModel.uiState.value.isMaintenanceBusy }
    }

    @Test
    fun cleanDeviceMemory_restoresStateWhenCanceled() {
        val gateway = ControlledMemoryCleanupGateway()
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val viewModel = viewModel(
            cleanMemoryGateway = gateway,
            coroutineScope = scope
        )

        viewModel.cleanDeviceMemory()
        assertTrue(gateway.started.await(2, TimeUnit.SECONDS))

        scope.cancel()

        waitUntil { !viewModel.uiState.value.isMaintenanceBusy }
        assertTrue(viewModel.uiState.value.maintenanceMessage.contains("취소"))
    }

    @Test
    fun arrangeDexWindow_updatesResultMessage() {
        val arranger = FakeDexWindowArranger(DexWindowArrangeResult.Success(alreadyAligned = false))
        val viewModel = viewModel(
            dexWindowArranger = arranger
        )

        viewModel.arrangeDexWindow()

        assertEquals(1, arranger.arrangeCount)
        assertTrue(!viewModel.uiState.value.isMaintenanceBusy)
        assertEquals(
            "DeX 창을 지정된 위치로 정렬했습니다.",
            viewModel.uiState.value.maintenanceMessage
        )
    }

    @Test
    fun arrangeDexWindow_requiresAccessibilityService() {
        val arranger = FakeDexWindowArranger(DexWindowArrangeResult.Success(alreadyAligned = false))
        val viewModel = viewModel(
            environmentStatusReader = FakeEnvironmentStatusReader(
                readyEnvironment().copy(isAccessibilityServiceEnabled = false)
            ),
            dexWindowArranger = arranger
        )

        viewModel.arrangeDexWindow()

        assertEquals(0, arranger.arrangeCount)
        assertEquals("접근성 서비스를 먼저 켜주세요.", viewModel.uiState.value.maintenanceMessage)
    }

    @Test
    fun arrangeDexWindow_blockedWhileLocalAutomationRunning() {
        val arranger = FakeDexWindowArranger(DexWindowArrangeResult.Success(alreadyAligned = false))
        val runner = HoldingPromptAutomationGateway(
            AutomationRunState.Running("진행 중")
        )
        val viewModel = viewModel(
            automationRunner = automation(service = runner),
            dexWindowArranger = arranger
        )
        viewModel.promptEditor.onPromptTemplateChange("base")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        assertTrue(viewModel.uiState.value.isRunning)

        viewModel.arrangeDexWindow()

        assertEquals(0, arranger.arrangeCount)
        assertTrue(
            viewModel.uiState.value.maintenanceMessage.contains("자동화 중에는 창을 정렬")
        )
    }

    @Test
    fun requestShowSettings_whenAccessibilityOff_requestsDirectAccessibilityNavigation() {
        val viewModel = viewModel(
            environmentStatusReader = FakeEnvironmentStatusReader(
                readyEnvironment().copy(isAccessibilityServiceEnabled = false)
            )
        )

        val openedSettings = viewModel.requestShowSettings()

        assertTrue(!openedSettings)
        assertTrue(!viewModel.uiState.value.showSettings)

        viewModel.showSettings()
        assertTrue(!viewModel.uiState.value.showSettings)
    }

    @Test
    fun requestShowSettings_whenAccessibilityOn_opensSettingsDialog() {
        val viewModel = viewModel()

        val openedSettings = viewModel.requestShowSettings()

        assertTrue(openedSettings)
        assertTrue(viewModel.uiState.value.showSettings)
    }

    @Test
    fun toggleSearch_and_setSearchQuery_updatesUiState_and_findsMatches() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("Hello World, hello Compose!")

        viewModel.promptEditor.toggleSearch(true)
        assertTrue(viewModel.uiState.value.editor.isSearchActive)

        viewModel.promptEditor.setSearchQuery("hello")
        assertEquals(2, viewModel.uiState.value.editor.searchMatches.size)
        assertEquals(0, viewModel.uiState.value.editor.activeSearchMatchIndex)

        viewModel.promptEditor.navigateSearchNext()
        assertEquals(1, viewModel.uiState.value.editor.activeSearchMatchIndex)

        viewModel.promptEditor.navigateSearchPrevious()
        assertEquals(0, viewModel.uiState.value.editor.activeSearchMatchIndex)

        viewModel.promptEditor.closeSearch()
        assertTrue(!viewModel.uiState.value.editor.isSearchActive)
        assertEquals("", viewModel.uiState.value.editor.searchQuery)
        assertTrue(viewModel.uiState.value.editor.searchMatches.isEmpty())
        assertEquals(-1, viewModel.uiState.value.editor.activeSearchMatchIndex)
    }

    @Test
    fun toggleSearch_whenParagraphSelectionActive_cancelsParagraphSelection() {
        val viewModel = viewModel()
        viewModel.promptEditor.onPromptTemplateChange("Paragraph 1\n\nParagraph 2")
        viewModel.promptEditor.toggleParagraphSelectionMode()
        assertTrue(viewModel.uiState.value.editor.isParagraphSelectionMode)

        viewModel.promptEditor.toggleSearch(true)
        assertTrue(viewModel.uiState.value.editor.isSearchActive)
        assertTrue(!viewModel.uiState.value.editor.isParagraphSelectionMode)
    }

    @Test
    fun runAutomation_inSenderMode_whenFailsDuringRun_playsShortAlertOnce() {
        val soundAlert = FakeSoundAlertGateway()
        val remoteGateway = FakeRemoteGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true
            )
        )
        remoteGateway.sendAction = { _, onStateChange ->
            onStateChange(AutomationRunState.Running("작업 진행 중"))
            onStateChange(AutomationRunState.Failure("S25 FE 연결 끊김"))
            onStateChange(AutomationRunState.Failure("추가 에러"))
        }
        val remoteUseCase = ManageRemoteAutomationUseCase(remoteGateway)
        val viewModel = viewModel(
            soundAlertGateway = soundAlert,
            manageRemoteAutomation = remoteUseCase
        )
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("테스트 프롬프트")

        viewModel.runAutomation()

        // 시작 후 실패가 발생했으므로 알림음이 정확히 1회 울려야 함
        assertEquals(1, soundAlert.playCount)
    }

    @Test
    fun runAutomation_inSenderMode_whenSucceeds_doesNotPlayAlert() {
        val soundAlert = FakeSoundAlertGateway()
        val remoteGateway = FakeRemoteGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true
            )
        )
        remoteGateway.sendAction = { _, onStateChange ->
            onStateChange(AutomationRunState.Running("작업 진행 중"))
            onStateChange(AutomationRunState.Success)
        }
        val remoteUseCase = ManageRemoteAutomationUseCase(remoteGateway)
        val viewModel = viewModel(
            soundAlertGateway = soundAlert,
            manageRemoteAutomation = remoteUseCase
        )
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("테스트 프롬프트")

        viewModel.runAutomation()

        // 정상 성공 시에는 알림음이 울리지 않아야 함
        assertEquals(0, soundAlert.playCount)
    }

    @Test
    fun runAutomation_inSenderMode_whenCancelledByUser_doesNotPlayAlert() {
        val soundAlert = FakeSoundAlertGateway()
        val remoteGateway = FakeRemoteGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true
            )
        )
        val remoteUseCase = ManageRemoteAutomationUseCase(remoteGateway)
        val viewModel = viewModel(
            soundAlertGateway = soundAlert,
            manageRemoteAutomation = remoteUseCase
        )
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("테스트 프롬프트")

        viewModel.runAutomation()
        viewModel.cancelAutomation()

        // 사용자가 직접 중지한 경우 알림음 미재생
        assertEquals(0, soundAlert.playCount)
    }

    @Test
    fun failure_withoutStartingSenderRun_doesNotPlayAlert() {
        val soundAlert = FakeSoundAlertGateway()
        val remoteGateway = FakeRemoteGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true
            )
        )
        val remoteUseCase = ManageRemoteAutomationUseCase(remoteGateway)
        val viewModel = viewModel(
            soundAlertGateway = soundAlert,
            manageRemoteAutomation = remoteUseCase
        )
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)

        // 시작 버튼을 누르지 않은 상태에서 외부 실패 상태 수신
        remoteGateway.status.value = remoteGateway.status.value.copy(
            automationState = AutomationRunState.Failure("일시적 연결 오류")
        )

        assertEquals(0, soundAlert.playCount)
    }

    @Test
    fun retryRemoteConnection_resetsStuckRunningStateAndShowsRefreshFeedback() {
        val remoteGateway = FakeRemoteGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true,
                automationState = AutomationRunState.Running("응답 대기 중 멈춤")
            )
        )
        val remoteUseCase = ManageRemoteAutomationUseCase(remoteGateway)
        val viewModel = viewModel(manageRemoteAutomation = remoteUseCase)
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)

        viewModel.retryRemoteConnection()

        assertEquals(false, viewModel.uiState.value.isRunning)
        assertEquals(AutomationRunState.Idle, viewModel.uiState.value.automationState)
        assertEquals("S25 FE 연결됨", viewModel.uiState.value.remoteDisconnectMessage)
        assertEquals(false, viewModel.uiState.value.remoteFeedbackIsError)
        assertEquals("S25 FE 연결됨", viewModel.uiState.value.snackbarMessage?.text)
    }

    @Test
    fun retryRemoteConnection_whenSettingsOpen_doesNotEmitSnackbar() {
        val remoteGateway = FakeRemoteGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "GemGemGen Galaxy S25 FE",
                isPaired = true
            )
        )
        val viewModel = viewModel(manageRemoteAutomation = ManageRemoteAutomationUseCase(remoteGateway))
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.showSettings()

        viewModel.retryRemoteConnection()

        assertEquals("S25 FE 연결됨", viewModel.uiState.value.remoteDisconnectMessage)
        assertEquals(false, viewModel.uiState.value.remoteFeedbackIsError)
        assertEquals(null, viewModel.uiState.value.snackbarMessage)
    }

    @Test
    fun retryRemoteConnection_whenFails_setsErrorFlagAndEmitsFailureSnackbar() {
        val remoteGateway = FakeRemoteGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "",
                isPaired = false
            )
        ).apply {
            retryResult = RemoteActionResult.Failure("Wi-Fi에 연결되어 있지 않습니다.")
        }
        val viewModel = viewModel(manageRemoteAutomation = ManageRemoteAutomationUseCase(remoteGateway))
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)

        viewModel.retryRemoteConnection()

        assertEquals("Wi-Fi에 연결되어 있지 않습니다.", viewModel.uiState.value.remoteDisconnectMessage)
        assertEquals(true, viewModel.uiState.value.remoteFeedbackIsError)
        assertEquals("Wi-Fi에 연결되어 있지 않습니다.", viewModel.uiState.value.snackbarMessage?.text)
    }

    @Test
    fun disconnectRemoteDevice_whenSuccess_updatesMessageAndDisconnectedStatus() {
        val remoteGateway = FakeRemoteGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true
            )
        )
        val remoteUseCase = ManageRemoteAutomationUseCase(remoteGateway)
        val viewModel = viewModel(manageRemoteAutomation = remoteUseCase)
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)

        viewModel.disconnectRemoteDevice()

        assertEquals("원격 연결을 끊었습니다.", viewModel.uiState.value.remoteDisconnectMessage)
        assertEquals(false, viewModel.uiState.value.isDisconnectingRemote)
        assertEquals(1, remoteGateway.disconnectCallCount)
        assertEquals(false, viewModel.uiState.value.remoteAutomationStatus.isPaired)
    }

    @Test
    fun disconnectRemoteDevice_whenAutomationRunning_showsWarningAndBlocksDisconnect() {
        val remoteGateway = FakeRemoteGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true,
                automationState = AutomationRunState.Running("원격 실행 중")
            )
        )
        val remoteUseCase = ManageRemoteAutomationUseCase(remoteGateway)
        val viewModel = viewModel(manageRemoteAutomation = remoteUseCase)
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)

        viewModel.disconnectRemoteDevice()

        assertEquals("원격 자동화를 중지한 뒤 연결을 끊어주세요.", viewModel.uiState.value.remoteDisconnectMessage)
        assertEquals(false, viewModel.uiState.value.isDisconnectingRemote)
        assertEquals(0, remoteGateway.disconnectCallCount)
    }

    @Test
    fun disconnectRemoteDevice_whenGatewayFails_updatesErrorMessage() {
        val remoteGateway = FakeRemoteGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true
            )
        )
        remoteGateway.disconnectResult = RemoteActionResult.Failure("네트워크 연결이 불안정합니다.")
        val remoteUseCase = ManageRemoteAutomationUseCase(remoteGateway)
        val viewModel = viewModel(manageRemoteAutomation = remoteUseCase)
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)

        viewModel.disconnectRemoteDevice()

        assertEquals("네트워크 연결이 불안정합니다.", viewModel.uiState.value.remoteDisconnectMessage)
        assertEquals(false, viewModel.uiState.value.isDisconnectingRemote)
        assertEquals(1, remoteGateway.disconnectCallCount)
    }

    @Test
    fun runAutomation_inNormalMode_whenFails_doesNotPlayAlert() {
        val soundAlert = FakeSoundAlertGateway()
        val viewModel = viewModel(
            soundAlertGateway = soundAlert,
            automationRunner = automation(
                service = object : PromptAutomationGateway {
                    override fun sendPrompt(
                        prompt: String,
                        newChatMode: NewChatMode,
                        onStateChange: (AutomationRunState) -> Unit,
                        onDone: () -> Unit
                    ) {
                        onStateChange(AutomationRunState.Failure("일반 모드 오류"))
                    }

                    override fun cancelCurrentRun() = Unit
                }
            )
        )
        viewModel.promptEditor.onPromptTemplateChange("일반 모드 프롬프트")

        viewModel.runAutomation()

        // 일반 모드에서는 송신 모드 알림음이 울리지 않아야 함
        assertEquals(0, soundAlert.playCount)
    }

    @Test
    fun runVariation_inParagraphSelectionMode_includesSelectedParagraphInPrompt() {
        var pastedPrompt: String? = null
        val gateway = object : PromptAutomationGateway {
            override fun sendPrompt(
                prompt: String,
                newChatMode: NewChatMode,
                onStateChange: (AutomationRunState) -> Unit,
                onDone: () -> Unit
            ) = Unit
            override fun pastePromptOnly(
                prompt: String,
                onStateChange: (AutomationRunState) -> Unit,
                onDone: () -> Unit
            ) {
                pastedPrompt = prompt
                onDone()
            }
            override fun cancelCurrentRun() = Unit
        }
        val launcher = object : TargetAppLauncher {
            override fun launch(targetApp: AutomationTargetApp): Boolean = true
        }
        val runVariationPrompt = RunVariationPromptUseCase(
            gatewayProvider = { gateway },
            targetAppLauncher = launcher
        )

        val viewModel = viewModel(runVariationPrompt = runVariationPrompt)
        viewModel.promptEditor.onPromptTemplateChange("첫 번째 문단\n\n두 번째 문단\n\n세 번째 문단")
        viewModel.promptEditor.toggleParagraphSelectionMode()

        val fullText = "첫 번째 문단\n\n두 번째 문단\n\n세 번째 문단"
        val offset = fullText.indexOf("두 번째 문단") + 1
        viewModel.promptEditor.selectPromptParagraphAt(offset)

        val decision = viewModel.runVariation()

        assertEquals(VariationStartDecision.Started, decision)
        assertTrue(pastedPrompt?.endsWith("두 번째 문단") == true)
    }

    @Test
    fun runVariation_withExplicitDragSelection_includesDragTextInPrompt() {
        var pastedPrompt: String? = null
        val gateway = object : PromptAutomationGateway {
            override fun sendPrompt(
                prompt: String,
                newChatMode: NewChatMode,
                onStateChange: (AutomationRunState) -> Unit,
                onDone: () -> Unit
            ) = Unit
            override fun pastePromptOnly(
                prompt: String,
                onStateChange: (AutomationRunState) -> Unit,
                onDone: () -> Unit
            ) {
                pastedPrompt = prompt
                onDone()
            }
            override fun cancelCurrentRun() = Unit
        }
        val launcher = object : TargetAppLauncher {
            override fun launch(targetApp: AutomationTargetApp): Boolean = true
        }
        val runVariationPrompt = RunVariationPromptUseCase(
            gatewayProvider = { gateway },
            targetAppLauncher = launcher
        )

        val viewModel = viewModel(runVariationPrompt = runVariationPrompt)
        viewModel.promptEditor.onPromptTemplateChange("전체 프롬프트 원문입니다.")

        val decision = viewModel.runVariation(selectedText = "프롬프트 원문")

        assertEquals(VariationStartDecision.Started, decision)
        assertTrue(pastedPrompt?.endsWith("프롬프트 원문") == true)
    }

    @Test
    fun applySuggestion_and_editingActions_workWhileAutomationRunning_inNormalMode() {
        val clipboardGateway = FakeClipboardGateway()
        val historyStore = PromptHistoryStore(FakePromptHistoryRepository()).apply {
            record("이전 기록 프롬프트")
        }
        val holdingService = HoldingPromptAutomationGateway(
            AutomationRunState.Running("일반 모드 실행 중", currentIndex = 1, totalCount = 3)
        )
        val snippetCandidate = WildcardTokenAutocomplete.Candidate(
            name = "고화질",
            token = "8k masterpiece",
            displayText = "고화질",
            type = WildcardTokenAutocomplete.Candidate.Type.SNIPPET
        )
        val wildcardRepository = object : WildcardFileRepository {
            override fun listFiles(): List<WildcardTextFile> = listOf(
                WildcardTextFile(id = "장소.txt", fileName = "장소.txt")
            )
            override fun readFile(file: WildcardTextFile): String = ""
            override fun createFile(fileName: String): WildcardTextFile = WildcardTextFile(id = fileName, fileName = fileName)
            override fun renameFile(file: WildcardTextFile, newName: String): WildcardTextFile = file.copy(fileName = newName)
            override fun writeFile(file: WildcardTextFile, text: String) = Unit
            override fun deleteFile(file: WildcardTextFile) = Unit
        }
        val snippetRepository = object : PromptSnippetRepository {
            private var items = listOf(PromptSnippet(shortcut = "고화질", content = "8k masterpiece"))
            override fun load(): List<PromptSnippet> = items
            override fun save(snippets: List<PromptSnippet>) { items = snippets }
        }
        val viewModel = viewModel(
            clipboardGateway = clipboardGateway,
            promptHistoryStore = historyStore,
            automationRunner = automation(service = holdingService),
            wildcardFileRepository = wildcardRepository,
            promptSnippetRepository = snippetRepository
        )

        viewModel.promptEditor.onPromptTemplateChange("초기 실행 프롬프트")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        assertTrue(viewModel.uiState.value.isRunning)

        // 1. 일반 모드 실행 중 프롬프트 상용구(스니펫) 칩 클릭 반영 검증
        viewModel.promptEditor.onPromptTemplateChange("배경 고화")
        viewModel.promptEditor.applySuggestion(snippetCandidate)
        assertEquals("배경 8k masterpiece", viewModel.uiState.value.promptTemplate)
        assertEquals("배경 8k masterpiece", viewModel.promptTemplateTextFieldState.text.toString())

        // 2. 일반 모드 실행 중 와일드카드 칩 클릭 반영 검증
        viewModel.promptEditor.onPromptTemplateChange("배경 8k masterpiece 장")
        viewModel.promptEditor.applySuggestion(WildcardTokenAutocomplete.Candidate(name = "장소", token = "__장소__"))
        assertEquals("배경 8k masterpiece __장소__", viewModel.uiState.value.promptTemplate)
        assertEquals("배경 8k masterpiece __장소__", viewModel.promptTemplateTextFieldState.text.toString())

        // 3. 일반 모드 실행 중 상단/하단 삽입, 복사, 히스토리 탐색 검증
        viewModel.saveInstructionConfig(
            PromptInstructionConfig(topInstruction = "TOP", bottomInstruction = "BOTTOM")
        )
        viewModel.insertTopInstruction()
        viewModel.insertBottomInstruction()
        assertEquals("TOP\n\n배경 8k masterpiece __장소__\n\nBOTTOM", viewModel.uiState.value.promptTemplate)

        viewModel.promptEditor.copyPromptToClipboard()
        assertEquals("TOP\n\n배경 8k masterpiece __장소__\n\nBOTTOM", clipboardGateway.writtenText)

        viewModel.promptEditor.navigatePromptHistoryBack()
        assertEquals("초기 실행 프롬프트", viewModel.uiState.value.promptTemplate)
        viewModel.promptEditor.navigatePromptHistoryBack()
        assertEquals("이전 기록 프롬프트", viewModel.uiState.value.promptTemplate)
        viewModel.promptEditor.navigatePromptHistoryForward()
        assertEquals("초기 실행 프롬프트", viewModel.uiState.value.promptTemplate)
        viewModel.promptEditor.navigatePromptHistoryForward()
        assertEquals("TOP\n\n배경 8k masterpiece __장소__\n\nBOTTOM", viewModel.uiState.value.promptTemplate)
    }

    @Test
    fun applySuggestion_and_wildcardToken_workWhileAutomationRunning_inSenderMode() {
        val remoteGateway = FakeRemoteGateway(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true
            )
        )
        remoteGateway.sendAction = { _, onStateChange ->
            onStateChange(AutomationRunState.Running("원격 실행 중", currentIndex = 1, totalCount = 2))
        }
        val snippetCandidate = WildcardTokenAutocomplete.Candidate(
            name = "고화질",
            token = "8k masterpiece",
            displayText = "고화질",
            type = WildcardTokenAutocomplete.Candidate.Type.SNIPPET
        )
        val wildcardRepository = object : WildcardFileRepository {
            override fun listFiles(): List<WildcardTextFile> = listOf(
                WildcardTextFile(id = "장소.txt", fileName = "장소.txt")
            )
            override fun readFile(file: WildcardTextFile): String = ""
            override fun createFile(fileName: String): WildcardTextFile = WildcardTextFile(id = fileName, fileName = fileName)
            override fun renameFile(file: WildcardTextFile, newName: String): WildcardTextFile = file.copy(fileName = newName)
            override fun writeFile(file: WildcardTextFile, text: String) = Unit
            override fun deleteFile(file: WildcardTextFile) = Unit
        }
        val snippetRepository = object : PromptSnippetRepository {
            private var items = listOf(PromptSnippet(shortcut = "고화질", content = "8k masterpiece"))
            override fun load(): List<PromptSnippet> = items
            override fun save(snippets: List<PromptSnippet>) { items = snippets }
        }
        val viewModel = viewModel(
            manageRemoteAutomation = ManageRemoteAutomationUseCase(remoteGateway),
            wildcardFileRepository = wildcardRepository,
            promptSnippetRepository = snippetRepository
        )
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("원격 프롬프트")

        assertEquals(AutomationStartDecision.RemoteStarted, viewModel.runAutomation())
        assertTrue(viewModel.uiState.value.isRunning)
        assertEquals(AutomationMode.SENDER, viewModel.uiState.value.automationMode)

        // 1. 송신 모드 실행 중 프롬프트 상용구(스니펫) 칩 클릭 반영 검증
        viewModel.promptEditor.onPromptTemplateChange("인물 고화")
        viewModel.promptEditor.applySuggestion(snippetCandidate)
        assertEquals("인물 8k masterpiece", viewModel.uiState.value.promptTemplate)
        assertEquals("인물 8k masterpiece", viewModel.promptTemplateTextFieldState.text.toString())

        // 2. 송신 모드 실행 중 와일드카드 칩 클릭 반영 검증
        viewModel.promptEditor.onPromptTemplateChange("인물 8k masterpiece 장")
        viewModel.promptEditor.applySuggestion(WildcardTokenAutocomplete.Candidate(name = "장소", token = "__장소__"))
        assertEquals("인물 8k masterpiece __장소__", viewModel.uiState.value.promptTemplate)
        assertEquals("인물 8k masterpiece __장소__", viewModel.promptTemplateTextFieldState.text.toString())
    }

    @Test
    fun openMultiGeminiUsageDialog_withCachedRepresentative_doesNotTriggerAnyRefresh() {
        val fetched = java.util.Collections.synchronizedList(mutableListOf<String>())
        val repository = multiUsageRepository(
            fetched = fetched,
            withCache = true,
            updatedAt = System.currentTimeMillis()
        )
        val viewModel = viewModel(multiGeminiUsageRepository = repository)

        viewModel.openMultiGeminiUsageDialog()

        assertTrue(viewModel.uiState.value.showMultiGeminiUsageDialog)
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun openMultiGeminiUsageDialog_withStaleCachedRepresentative_triggersSmartRefresh() {
        val fetched = java.util.Collections.synchronizedList(mutableListOf<String>())
        val repository = multiUsageRepository(
            fetched = fetched,
            withCache = true,
            updatedAt = 1L
        )
        val viewModel = viewModel(multiGeminiUsageRepository = repository)

        viewModel.openMultiGeminiUsageDialog()

        assertTrue(viewModel.uiState.value.showMultiGeminiUsageDialog)
        assertEquals(listOf("acc_1", "acc_2", "acc_3"), fetched.toList())
    }

    @Test
    fun openMultiGeminiUsageDialog_withoutCachedRepresentative_refreshesOnlyRepresentative() {
        val fetched = java.util.Collections.synchronizedList(mutableListOf<String>())
        val repository = multiUsageRepository(fetched, withCache = false)
        val viewModel = viewModel(multiGeminiUsageRepository = repository)

        viewModel.openMultiGeminiUsageDialog()

        assertEquals(listOf("acc_1", "acc_2", "acc_3"), fetched.toList())
    }

    private fun multiUsageRepository(
        fetched: MutableList<String>,
        withCache: Boolean,
        updatedAt: Long = System.currentTimeMillis(),
        nowProvider: () -> Long = System::currentTimeMillis,
        onFetch: ((com.example.gemgemgen.usage.domain.GeminiAccountProfile) -> com.example.gemgemgen.usage.domain.GeminiUsageState)? = null
    ): com.example.gemgemgen.usage.usecase.MultiGeminiUsageRepository {
        val profiles = (1..3).map { idx ->
            com.example.gemgemgen.usage.domain.GeminiAccountProfile(
                id = "acc_$idx",
                alias = "계정 $idx",
                email = "account$idx@gmail.com",
                sortOrder = idx - 1,
                createdAt = 1000L * idx
            )
        }
        val success = com.example.gemgemgen.usage.domain.GeminiUsageState.Success(
            fiveHourPercent = 10,
            fiveHourResetText = "1시간 후",
            weeklyPercent = 20,
            weeklyResetText = "10/19 오전 9시",
            updatedAt = updatedAt
        )
        val snapshot = com.example.gemgemgen.usage.usecase.PersistedMultiGeminiUsageSnapshot(
            profiles = profiles,
            cachedUsageByAccountId = if (withCache) profiles.associate { it.id to success } else emptyMap(),
            selectedAccountId = "acc_1"
        )
        val local = object : com.example.gemgemgen.usage.usecase.MultiGeminiUsageLocalDataSource {
            override suspend fun loadSnapshot() = snapshot
            override suspend fun saveProfiles(
                profiles: List<com.example.gemgemgen.usage.domain.GeminiAccountProfile>,
                selectedAccountId: String?
            ) {}
            override suspend fun saveAccountSuccess(
                accountId: String,
                state: com.example.gemgemgen.usage.domain.GeminiUsageState.Success
            ) {}
            override suspend fun removeAccountData(accountId: String) {}
            override suspend fun saveSelectedAccountId(accountId: String?) {}
        }
        return com.example.gemgemgen.usage.usecase.MultiGeminiUsageRepository(
            remoteDataSource = { profile ->
                fetched.add(profile.id)
                val usageState = onFetch?.invoke(profile) ?: success.copy(updatedAt = nowProvider())
                com.example.gemgemgen.usage.usecase.GeminiUsageFetchResult(usageState)
            },
            localDataSource = local,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
            nowProvider = nowProvider,
            autoRefreshOnInit = false
        )
    }

    private fun viewModel(
        environmentStatusReader: FakeEnvironmentStatusReader = FakeEnvironmentStatusReader(readyEnvironment()),
        clipboardText: String = "",
        clipboardGateway: FakeClipboardGateway = FakeClipboardGateway(clipboardText),
        wildcardFolderSaver: FakeWildcardFolderSaver = FakeWildcardFolderSaver(),
        lastRunSnapshotStore: LastRunSnapshotStore = LastRunSnapshotStore(FakeLastRunSnapshotStorage()),
        automationRunner: ExecuteAutomationLoopUseCase? = null,
        appMaintenance: AppMaintenanceUseCase? = null,
        dexWindowArranger: DexWindowArranger? = null,
        cleanMemoryGateway: MemoryCleanupGateway? = null,
        promptHistoryStore: PromptHistoryStore? = null,
        manageRemoteAutomation: ManageRemoteAutomationUseCase? = null,
        soundAlertGateway: SoundAlertGateway = SoundAlertGateway {},
        runVariationPrompt: RunVariationPromptUseCase? = null,
        wildcardFileRepository: WildcardFileRepository? = null,
        promptSnippetRepository: PromptSnippetRepository? = null,
        themePaletteStore: com.example.gemgemgen.ui.theme.ThemePaletteStore? = null,
        multiGeminiUsageRepository: com.example.gemgemgen.usage.usecase.MultiGeminiUsageRepository? = null,
        dispatchers: AppDispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined),
        coroutineScope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined),
        postAutomationUsageRefreshDelayMillis: Long = 10_000L,
        postAutomationFollowUpDelaysMillis: List<Long> = com.example.gemgemgen.usage.domain.GeminiUsagePostRunRefreshPolicy.DEFAULT_FOLLOW_UP_DELAYS_MS,
        nowProvider: () -> Long = System::currentTimeMillis,
        storageSafetyNotifier: com.example.gemgemgen.core.StorageSafetyNotifier? = null,
        draftAutoSaveDelayMillis: Long = 0L,
        overlayPermissionGranted: Boolean = true
    ): AutomationViewModel {
        val resolvedRemote = manageRemoteAutomation ?: ManageRemoteAutomationUseCase(
            FakeRemoteGateway()
        )
        val resolvedAutomation = automationRunner ?: automation(
            dispatchers = dispatchers
        )
        val resolvedMaintenance = appMaintenance ?: AppMaintenanceUseCase(
            dexWindowArranger = dexWindowArranger ?: FakeDexWindowArranger(),
            memoryCleanupGateway = cleanMemoryGateway ?: FakeMemoryCleanupGateway(),
            remoteSenderGateway = resolvedRemote
        )
        val resolvedExecute = CoordinateAutomationExecutionUseCase(
            overlayPermissionGateway = com.example.gemgemgen.automation.usecase.OverlayPermissionGateway {
                overlayPermissionGranted
            },
            automationHistoryRecorder = RecordAutomationHistoryUseCase(
                lastRunSnapshotStore = lastRunSnapshotStore,
                promptHistoryStore = promptHistoryStore,
                dispatchers = dispatchers
            ),
            automation = resolvedAutomation,
            remoteAutomationSenderGateway = resolvedRemote
        )
        return AutomationViewModel(
            checkEnvironmentStatus = environmentStatusReader,
            clipboardGateway = clipboardGateway,
            lastRunSnapshotStore = lastRunSnapshotStore,
            automation = resolvedAutomation,
            executeAutomation = resolvedExecute,
            appMaintenance = resolvedMaintenance,
            wildcardFileRepository = wildcardFileRepository,
            promptSnippetRepository = promptSnippetRepository,
            manageRemoteAutomation = resolvedRemote,
            soundAlertGateway = soundAlertGateway,
            promptHistoryStore = promptHistoryStore,
            themePaletteStore = themePaletteStore,
            multiGeminiUsageRepository = multiGeminiUsageRepository,
            runVariationPrompt = runVariationPrompt,
            dispatchers = dispatchers,
            coroutineScope = coroutineScope,
            postAutomationUsageRefreshDelayMillis = postAutomationUsageRefreshDelayMillis,
            postAutomationFollowUpDelaysMillis = postAutomationFollowUpDelaysMillis,
            nowProvider = nowProvider,
            storageSafetyNotifier = storageSafetyNotifier,
            draftAutoSaveDelayMillis = draftAutoSaveDelayMillis
        )
    }

    private fun automation(
        service: PromptAutomationGateway = FakePromptAutomationGateway(),
        loadWildcards: () -> List<WildcardSet> = { emptyList() },
        dispatchers: AppDispatchers = AppDispatchers(io = Dispatchers.Unconfined, main = Dispatchers.Unconfined)
    ): ExecuteAutomationLoopUseCase {
        var defaultImeId = ORIGINAL_IME_ID
        return ExecuteAutomationLoopUseCase(
            manageImeUseCase = ManageImeUseCase(
                settings = object : ImeSettings {
                    override fun getDefaultInputMethod(): String? = defaultImeId

                    override fun setDefaultInputMethod(imeId: String): Boolean {
                        defaultImeId = imeId
                        return true
                    }
                },
                nullKeyboardCandidates = listOf(NULL_IME_ID)
            ),
            wildcardSetRepository = FakeWildcardSetRepository(loadWildcards),
            promptGatewayProvider = PromptAutomationGatewayProvider { service },
            targetAppLauncher = TargetAppLauncher { true },
            dispatchers = dispatchers
        )
    }

    private class FakeEnvironmentStatusReader(
        var status: EnvironmentStatus,
        var setupInfo: EnvironmentSetupInfo = EnvironmentSetupInfo()
    ) : EnvironmentGateway {
        var checkCount = 0

        override fun check(): EnvironmentReport {
            checkCount += 1
            return EnvironmentReport(status = status, setupInfo = setupInfo)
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

    private class FakeWildcardSetRepository(
        private val loadWildcards: () -> List<WildcardSet>
    ) : WildcardSetRepository {
        override fun load(): List<WildcardSet> = loadWildcards()
    }

    private class FakeWildcardFolderSaver(
        private val result: FolderSelectionResult = FolderSelectionResult.Success
    ) : WildcardFolderRepository {
        var savedFolderUri: String = ""

        override fun save(folderUri: String): FolderSelectionResult {
            savedFolderUri = folderUri
            return result
        }

        override fun getFolderUri(): String? {
            return savedFolderUri.ifEmpty { null }
        }
    }


    private class FakeDexWindowArranger(
        private val result: DexWindowArrangeResult = DexWindowArrangeResult.Success(alreadyAligned = false)
    ) : DexWindowArranger {
        var arrangeCount = 0

        override suspend fun arrangeWindow(): DexWindowArrangeResult {
            arrangeCount += 1
            return result
        }
    }

    private class FakeMemoryCleanupGateway(
        private val result: MemoryCleanupResult = MemoryCleanupResult.Success
    ) : MemoryCleanupGateway {
        var cleanCount = 0

        override suspend fun cleanMemory(): MemoryCleanupResult {
            cleanCount += 1
            return result
        }
    }

    private class ControlledMemoryCleanupGateway : MemoryCleanupGateway {
        val started = CountDownLatch(1)
        val result = CompletableDeferred<MemoryCleanupResult>()
        var cleanCount = 0

        override suspend fun cleanMemory(): MemoryCleanupResult {
            cleanCount += 1
            started.countDown()
            return result.await()
        }
    }

    private class FakePromptAutomationGateway : PromptAutomationGateway {
        val sentPrompts = mutableListOf<String>()

        override fun sendPrompt(
            prompt: String,
            newChatMode: NewChatMode,
            onStateChange: (AutomationRunState) -> Unit,
            onDone: () -> Unit
        ) {
            sentPrompts += prompt
            onDone()
        }

        override fun cancelCurrentRun() = Unit
    }

    private class HoldingPromptAutomationGateway(
        private val progressState: AutomationRunState
    ) : PromptAutomationGateway {
        val sentPrompts = java.util.concurrent.CopyOnWriteArrayList<String>()
        @Volatile
        var stateCallback: ((AutomationRunState) -> Unit)? = null
        @Volatile
        var doneCallback: (() -> Unit)? = null

        override fun sendPrompt(
            prompt: String,
            newChatMode: NewChatMode,
            onStateChange: (AutomationRunState) -> Unit,
            onDone: () -> Unit
        ) {
            sentPrompts += prompt
            stateCallback = onStateChange
            doneCallback = onDone
            onStateChange(progressState)
        }

        override fun cancelCurrentRun() = Unit
    }

    private fun waitUntil(
        timeoutMillis: Long = 2000,
        condition: () -> Boolean
    ) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue("Condition was not met within $timeoutMillis ms", condition())
    }



    private class FakeLastRunSnapshotStorage(
        var promptTemplate: String = "",
        var repeatCountText: String = "",
        var targetApp: String = "",
        var draftPrompt: String? = null
    ) : LastRunSnapshotRepository {
        override fun load(): LastRunSnapshot? {
            if (promptTemplate.isBlank() && repeatCountText.isBlank()) return null
            return LastRunSnapshot(
                promptTemplate = promptTemplate,
                repeatCountText = repeatCountText,
                targetApp = AutomationTargetApp.fromStorageValue(targetApp)
            )
        }

        override fun save(snapshot: LastRunSnapshot) {
            promptTemplate = snapshot.promptTemplate
            repeatCountText = snapshot.repeatCountText
            targetApp = snapshot.targetApp.storageValue
        }

        override fun loadDraft(): String? = draftPrompt

        override fun saveDraft(draft: String) {
            draftPrompt = draft
        }

        override fun clearDraft() {
            draftPrompt = null
        }
    }

    private class FakeSoundAlertGateway : SoundAlertGateway {
        var playCount = 0
        override fun playShortAlert() {
            playCount += 1
        }
    }

    private class FakeRemoteGateway(
        initialStatus: RemoteAutomationStatus = RemoteAutomationStatus()
    ) : RemoteAutomationGateway {
        override val status = MutableStateFlow(initialStatus)
        var lastStateCallback: ((AutomationRunState) -> Unit)? = null
        var sendAction: (suspend (RemoteAutomationRequest, (AutomationRunState) -> Unit) -> Unit)? = null

        override fun selectMode(mode: AutomationMode) {
            status.value = status.value.copy(mode = mode)
        }

        var disconnectResult: RemoteActionResult = RemoteActionResult.Success
        var disconnectCallCount = 0
        var retryResult: RemoteActionResult = RemoteActionResult.Success

        override suspend fun disconnect(): RemoteActionResult {
            disconnectCallCount++
            if (disconnectResult is RemoteActionResult.Success) {
                status.value = status.value.copy(
                    isPaired = false,
                    connectionMessage = "원격 연결을 끊었습니다."
                )
            }
            return disconnectResult
        }

        override suspend fun retryConnection(): RemoteActionResult = retryResult

        override suspend fun send(request: RemoteAutomationRequest) {
            val emitState: (AutomationRunState) -> Unit = { state ->
                status.value = status.value.copy(automationState = state)
            }
            lastStateCallback = emitState
            sendAction?.invoke(request, emitState)
        }

        override fun updateRepeatCount(requestId: String, repeatCount: Int) = Unit

        override fun forceStop(requestId: String?) {
            status.value = status.value.copy(automationState = AutomationRunState.Stopped)
            lastStateCallback?.invoke(AutomationRunState.Stopped)
        }

        override suspend fun cleanMemory(): RemoteActionResult = RemoteActionResult.Success
    }

    @Test
    fun refreshStatus_doesNotRescanWildcardFiles_whileRefreshAutocompleteCandidatesDoes() {
        var listFilesCount = 0
        val wildcardRepository = object : WildcardFileRepository {
            override fun listFiles(): List<WildcardTextFile> {
                listFilesCount += 1
                return listOf(WildcardTextFile(id = "장소.txt", fileName = "장소.txt"))
            }
            override fun readFile(file: WildcardTextFile): String = ""
            override fun createFile(fileName: String): WildcardTextFile = WildcardTextFile(id = fileName, fileName = fileName)
            override fun renameFile(file: WildcardTextFile, newName: String): WildcardTextFile = file.copy(fileName = newName)
            override fun writeFile(file: WildcardTextFile, text: String) = Unit
            override fun deleteFile(file: WildcardTextFile) = Unit
        }
        val viewModel = viewModel(wildcardFileRepository = wildcardRepository)
        assertEquals(1, listFilesCount)

        viewModel.refreshStatus()
        assertEquals(1, listFilesCount)

        viewModel.refreshAutocompleteCandidates()
        assertEquals(2, listFilesCount)
    }

    @Test
    fun actions_targetAppSelected_updatesSelectedTargetApp() {
        val viewModel = viewModel()
        val actions: AutomationScreenActions = viewModel
        assertEquals(AutomationTargetApp.GEMINI, viewModel.uiState.value.selectedTargetApp)

        actions.onTargetAppSelected(AutomationTargetApp.CHATGPT)

        assertEquals(AutomationTargetApp.CHATGPT, viewModel.uiState.value.selectedTargetApp)
    }

    @Test
    fun actions_repeatCountChanged_normalizesAndUpdatesRepeatCount() {
        val viewModel = viewModel()
        val actions: AutomationScreenActions = viewModel

        actions.onRepeatCountChange("5")

        assertEquals("5", viewModel.uiState.value.repeatCountText)
    }

    @Test
    fun actions_flowImageCountSelected_updatesFlowImageCount() {
        val viewModel = viewModel()
        val actions: AutomationScreenActions = viewModel

        actions.onFlowImageCountSelected(3)

        assertEquals(3, viewModel.uiState.value.flowImageCount)
    }

    @Test
    fun actions_promptTemplateChanged_updatesPromptTemplate() {
        val viewModel = viewModel()
        val actions: AutomationScreenActions = viewModel

        actions.promptEditor.onPromptTemplateChange("action prompt")

        assertEquals("action prompt", viewModel.uiState.value.promptTemplate)
    }

    @Test
    fun actions_themeModeAndPaletteSelected_updatesThemePaletteStore() {
        val tempFile = java.io.File.createTempFile("test_theme", ".preferences_pb").apply { deleteOnExit() }
        val testScope = CoroutineScope(Dispatchers.Unconfined)
        val dataStore = androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(
            scope = testScope,
            produceFile = { tempFile }
        )
        val themeStore = com.example.gemgemgen.ui.theme.ThemePaletteStore(
            dataStore = dataStore,
            coroutineScope = testScope,
            sharingStarted = kotlinx.coroutines.flow.SharingStarted.Eagerly
        )
        val viewModel = viewModel(themePaletteStore = themeStore)
        val actions: AutomationScreenActions = viewModel

        actions.onSelectThemePalette(
            com.example.gemgemgen.ui.theme.AppThemePalette.CORAL_CREAM
        )
        actions.onSelectThemeMode(
            com.example.gemgemgen.ui.theme.AppThemeMode.DARK
        )

        assertEquals(
            com.example.gemgemgen.ui.theme.AppThemePalette.CORAL_CREAM,
            themeStore.currentPalette.value
        )
        assertEquals(
            com.example.gemgemgen.ui.theme.AppThemeMode.DARK,
            themeStore.currentMode.value
        )
        assertEquals(
            com.example.gemgemgen.ui.theme.AppThemePalette.CORAL_CREAM,
            viewModel.currentThemePalette
        )
        assertEquals(
            com.example.gemgemgen.ui.theme.AppThemeMode.DARK,
            viewModel.currentThemeMode
        )
    }


    @Test
    fun runAutomation_geminiCumulativeCountReachesThreshold_cleansMemoryBeforeNextSessionInNormalMode() {
        val callOrder = mutableListOf<String>()
        val memoryGateway = object : MemoryCleanupGateway {
            var cleanCount = 0
            override suspend fun cleanMemory(): MemoryCleanupResult {
                cleanCount += 1
                callOrder += "cleanMemory"
                return MemoryCleanupResult.Success
            }
        }
        val promptService = object : PromptAutomationGateway {
            override fun sendPrompt(
                prompt: String,
                newChatMode: NewChatMode,
                onStateChange: (AutomationRunState) -> Unit,
                onDone: () -> Unit
            ) {
                if (prompt != ExecuteAutomationLoopUseCase.MARKER_PROMPT) {
                    callOrder += "sendPrompt"
                }
                onDone()
            }
            override fun cancelCurrentRun() = Unit
        }
        val viewModel = viewModel(
            automationRunner = automation(service = promptService),
            cleanMemoryGateway = memoryGateway
        )
        viewModel.promptEditor.onPromptTemplateChange("gemini prompt")
        viewModel.onAutoMemoryCleanupThresholdChange("25")

        // 1세션: 15회 생성 -> 완료 직후에는 메모리 정리를 수행하지 않음 (누적 15회)
        viewModel.onRepeatCountChange("15")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }
        assertEquals(15, viewModel.uiState.value.cumulativeGeminiGenerationCount)
        assertEquals(0, memoryGateway.cleanCount)

        // 2세션: 15회 생성 -> 시작 전 누적 15회(<25)이므로 정리 안 함, 완료 직후에도 정리 안 함 (누적 30회)
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }
        assertEquals(30, viewModel.uiState.value.cumulativeGeminiGenerationCount)
        assertEquals(0, memoryGateway.cleanCount)

        // 3세션: 시작 시점 누적 30회(>=25)이므로 시작 직전에 메모리 정리 1회 수행 후(누적 0 초기화) 10회 생성 진행 -> 완료 후 누적 10회
        callOrder.clear()
        viewModel.onRepeatCountChange("10")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }

        assertEquals(1, memoryGateway.cleanCount)
        assertEquals("cleanMemory", callOrder.first())
        assertEquals(10, viewModel.uiState.value.cumulativeGeminiGenerationCount)
    }

    @Test
    fun runAutomation_geminiCumulativeCountReachesThreshold_cleansRemoteMemoryBeforeNextSessionInSenderMode() {
        val callOrder = mutableListOf<String>()
        val remoteGateway = object : RemoteAutomationGateway {
            var cleanCount = 0
            override val status = MutableStateFlow(
                RemoteAutomationStatus(
                    mode = AutomationMode.SENDER,
                    discoveredDeviceName = "S25 FE",
                    isPaired = true
                )
            )
            override fun selectMode(mode: AutomationMode) {
                status.value = status.value.copy(mode = mode)
            }
                override suspend fun disconnect(): RemoteActionResult = RemoteActionResult.Success
            override suspend fun send(request: RemoteAutomationRequest) {
                callOrder += "remoteSend"
                val count = RepeatCountParser.parse(request.repeatCountText)
                status.value = status.value.copy(
                    automationState = AutomationRunState.Running("원격 실행 중", currentIndex = count, totalCount = count)
                )
                status.value = status.value.copy(automationState = AutomationRunState.Success)
            }
            override fun updateRepeatCount(requestId: String, repeatCount: Int) = Unit
            override fun forceStop(requestId: String?) = Unit
            override suspend fun cleanMemory(): RemoteActionResult {
                cleanCount += 1
                callOrder += "remoteCleanMemory"
                return RemoteActionResult.Success
            }
        }
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val viewModel = viewModel(manageRemoteAutomation = manageRemote)
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("remote gemini prompt")
        viewModel.onRepeatCountChange("60")

        // 1세션(60회): 완료 직후에는 원격 메모리 정리를 수행하지 않음 (누적 60회)
        assertEquals(AutomationStartDecision.RemoteStarted, viewModel.runAutomation())
        assertEquals(60, viewModel.uiState.value.cumulativeGeminiGenerationCount)
        assertEquals(0, remoteGateway.cleanCount)

        // 2세션(10회): 누적 60회(>=60) 상태에서 시작 시 수신 기기에 메모리 정리 명령을 먼저 보낸 뒤 원격 실행 시작
        callOrder.clear()
        remoteGateway.status.value = remoteGateway.status.value.copy(automationState = AutomationRunState.Idle)
        viewModel.onRepeatCountChange("10")
        assertEquals(AutomationStartDecision.RemoteStarted, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.cumulativeGeminiGenerationCount == 10 }
        assertEquals(1, remoteGateway.cleanCount)
        assertEquals(listOf("remoteCleanMemory", "remoteSend"), callOrder)
        assertEquals(10, viewModel.uiState.value.cumulativeGeminiGenerationCount)
    }

    @Test
    fun runAutomation_nonGeminiOrDisabledToggle_doesNotAutoCleanMemory() {
        val memoryGateway = FakeMemoryCleanupGateway(MemoryCleanupResult.Success)
        val viewModel = viewModel(cleanMemoryGateway = memoryGateway)
        viewModel.promptEditor.onPromptTemplateChange("prompt")
        viewModel.onRepeatCountChange("65")

        // CHATGPT 대상일 때는 누적 카운트 증가 및 자동 메모리 정리 미수행
        viewModel.onTargetAppSelected(AutomationTargetApp.CHATGPT)
        viewModel.runAutomation()
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }
        assertEquals(0, viewModel.uiState.value.cumulativeGeminiGenerationCount)

        // GEMINI로 65회 실행해 누적 65회(기본 임계치 60 초과) 도달 후, 자동 메모리 정리 토글 OFF 상태에서 다음 세션 실행 시 미수행
        viewModel.onTargetAppSelected(AutomationTargetApp.GEMINI)
        viewModel.runAutomation()
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }
        assertEquals(65, viewModel.uiState.value.cumulativeGeminiGenerationCount)

        viewModel.onToggleAutoMemoryCleanup(false)
        viewModel.runAutomation()
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }
        assertEquals(0, memoryGateway.cleanCount)
    }

    @Test
    fun runAutomation_lookaheadSafetyCeiling_cleansMemoryBeforeStartEvenBelowThreshold() {
        val callOrder = mutableListOf<String>()
        val memoryGateway = object : MemoryCleanupGateway {
            var cleanCount = 0
            override suspend fun cleanMemory(): MemoryCleanupResult {
                cleanCount += 1
                callOrder += "cleanMemory"
                return MemoryCleanupResult.Success
            }
        }
        val promptService = object : PromptAutomationGateway {
            override fun sendPrompt(
                prompt: String,
                newChatMode: NewChatMode,
                onStateChange: (AutomationRunState) -> Unit,
                onDone: () -> Unit
            ) {
                if (prompt != ExecuteAutomationLoopUseCase.MARKER_PROMPT) {
                    callOrder += "sendPrompt"
                }
                onDone()
            }
            override fun cancelCurrentRun() = Unit
        }
        val viewModel = viewModel(
            automationRunner = automation(service = promptService),
            cleanMemoryGateway = memoryGateway
        )
        viewModel.promptEditor.onPromptTemplateChange("gemini prompt")
        viewModel.onRepeatCountChange("50")

        // 1세션: 50회 생성 (누적 50 < 기본 임계치 60)
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }
        assertEquals(50, viewModel.uiState.value.cumulativeGeminiGenerationCount)
        assertEquals(0, memoryGateway.cleanCount)

        // 2세션: 60회 실행 -> 누적 50 + 60 = 110 (>= 안전 상한 110)이므로 임계치(60) 미만이어도 시작 전 정리 수행
        callOrder.clear()
        viewModel.onRepeatCountChange("60")
        assertTrue(viewModel.uiState.value.shouldAutoCleanMemoryBeforeStart)
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }

        assertEquals(1, memoryGateway.cleanCount)
        assertEquals("cleanMemory", callOrder.first())
        assertEquals(60, viewModel.uiState.value.cumulativeGeminiGenerationCount)
    }

    @Test
    fun runAutomation_geminiFailure_marksCleanupRequiredAfterFailureAndClearsAfterCleanup() {
        val callOrder = mutableListOf<String>()
        var shouldFailNext = true
        val memoryGateway = object : MemoryCleanupGateway {
            var cleanCount = 0
            override suspend fun cleanMemory(): MemoryCleanupResult {
                cleanCount += 1
                callOrder += "cleanMemory"
                return MemoryCleanupResult.Success
            }
        }
        val promptService = object : PromptAutomationGateway {
            override fun sendPrompt(
                prompt: String,
                newChatMode: NewChatMode,
                onStateChange: (AutomationRunState) -> Unit,
                onDone: () -> Unit
            ) {
                if (prompt == ExecuteAutomationLoopUseCase.MARKER_PROMPT) {
                    onDone()
                    return
                }
                callOrder += "sendPrompt"
                if (shouldFailNext) {
                    onStateChange(AutomationRunState.Failure("Gemini 보내기 클릭 후 전송 완료를 확인하지 못함"))
                } else {
                    onDone()
                }
            }
            override fun cancelCurrentRun() = Unit
        }
        val viewModel = viewModel(
            automationRunner = automation(service = promptService),
            cleanMemoryGateway = memoryGateway
        )
        viewModel.promptEditor.onPromptTemplateChange("gemini prompt")
        viewModel.onRepeatCountChange("5")

        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.automationState is AutomationRunState.Failure }
        assertTrue(viewModel.uiState.value.requiresGeminiMemoryCleanupAfterFailure)
        assertTrue(viewModel.uiState.value.shouldAutoCleanMemoryBeforeStart)
        assertEquals(0, memoryGateway.cleanCount)

        shouldFailNext = false
        callOrder.clear()
        viewModel.onRepeatCountChange("1")
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }

        assertEquals(1, memoryGateway.cleanCount)
        assertEquals("cleanMemory", callOrder.first())
        assertFalse(viewModel.uiState.value.requiresGeminiMemoryCleanupAfterFailure)
        assertEquals(1, viewModel.uiState.value.cumulativeGeminiGenerationCount)
    }

    @Test
    fun runAutomation_manualStop_doesNotMarkCleanupRequiredAfterFailure_andManualCleanClearsFlag() {
        var shouldFailNext = false
        val memoryGateway = FakeMemoryCleanupGateway(MemoryCleanupResult.Success)
        val runner = object : PromptAutomationGateway {
            var onState: ((AutomationRunState) -> Unit)? = null
            override fun sendPrompt(
                prompt: String,
                newChatMode: NewChatMode,
                onStateChange: (AutomationRunState) -> Unit,
                onDone: () -> Unit
            ) {
                onState = onStateChange
                if (prompt == ExecuteAutomationLoopUseCase.MARKER_PROMPT) {
                    onDone()
                } else if (shouldFailNext) {
                    onStateChange(AutomationRunState.Failure("Gemini 앱이 비정상 종료(또는 이탈)되어 자동화를 중단했습니다."))
                }
            }
            override fun cancelCurrentRun() = Unit
        }
        val viewModel = viewModel(
            automationRunner = automation(service = runner),
            cleanMemoryGateway = memoryGateway
        )
        viewModel.promptEditor.onPromptTemplateChange("gemini prompt")
        viewModel.onRepeatCountChange("3")

        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.isRunning }
        viewModel.cancelAutomation()
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Stopped }
        assertFalse(viewModel.uiState.value.requiresGeminiMemoryCleanupAfterFailure)

        shouldFailNext = true
        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.automationState is AutomationRunState.Failure }
        assertTrue(viewModel.uiState.value.requiresGeminiMemoryCleanupAfterFailure)

        viewModel.cleanDeviceMemory()
        waitUntil { !viewModel.uiState.value.isMaintenanceBusy }
        assertEquals(1, memoryGateway.cleanCount)
        assertFalse(viewModel.uiState.value.requiresGeminiMemoryCleanupAfterFailure)
    }

    @Test
    fun runAutomation_remotePreDispatchFailure_doesNotMarkCleanupRequiredAfterFailure() {
        val remoteGateway = object : RemoteAutomationGateway {
            override val status = MutableStateFlow(
                RemoteAutomationStatus(
                    mode = AutomationMode.SENDER,
                    discoveredDeviceName = "S25 FE",
                    isPaired = true
                )
            )
            override fun selectMode(mode: AutomationMode) {
                status.value = status.value.copy(mode = mode)
            }
            override suspend fun disconnect(): RemoteActionResult = RemoteActionResult.Success
            override suspend fun send(request: RemoteAutomationRequest) = Unit
            override fun updateRepeatCount(requestId: String, repeatCount: Int) = Unit
            override fun forceStop(requestId: String?) = Unit
            override suspend fun cleanMemory(): RemoteActionResult = RemoteActionResult.Success
        }
        val manageRemote = ManageRemoteAutomationUseCase(
            gateway = remoteGateway,
            automationHistoryRecorder = { throw IllegalStateException("저장 실패") }
        )
        val viewModel = viewModel(manageRemoteAutomation = manageRemote)
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("remote gemini prompt")
        viewModel.onRepeatCountChange("5")

        assertEquals(AutomationStartDecision.RemoteStarted, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.automationState is AutomationRunState.Failure }
        assertFalse(viewModel.uiState.value.requiresGeminiMemoryCleanupAfterFailure)
    }

    @Test
    fun reserveGeminiAccount_whenBlocked_emitsSnackbarAndKeepsDialogOpenWithoutRemoteCalls() {
        val fetched = mutableListOf<String>()
        val repository = multiUsageRepository(fetched = fetched, withCache = true)
        val remoteGateway = RecordingReserveRemoteGateway()
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val maintenance = AppMaintenanceUseCase(remoteSenderGateway = manageRemote)
        val viewModel = viewModel(
            appMaintenance = maintenance,
            manageRemoteAutomation = manageRemote,
            multiGeminiUsageRepository = repository
        )

        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("reserve prompt")
        viewModel.onTargetAppSelected(AutomationTargetApp.FLOW)
        viewModel.openMultiGeminiUsageDialog()

        viewModel.reserveGeminiAccount("acc_2")

        assertTrue(viewModel.uiState.value.showMultiGeminiUsageDialog)
        assertNull(viewModel.uiState.value.pendingSenderAccountSwitch)
        val snackbar = viewModel.uiState.value.snackbarMessage
        assertNotNull(snackbar)
        assertTrue(snackbar!!.text.contains("Gemini"))
        assertTrue(remoteGateway.callOrder.isEmpty())

        viewModel.consumeSnackbarMessage(snackbar.id)
        assertNull(viewModel.uiState.value.snackbarMessage)
    }

    @Test
    fun reserveGeminiAccount_inSenderGeminiMode_runsCleanupSwitchesReceiverStartsRemoteAndRefreshesReservedAccount() {
        val fetched = mutableListOf<String>()
        val repository = multiUsageRepository(fetched = fetched, withCache = true)
        val remoteGateway = RecordingReserveRemoteGateway(completeImmediately = true)
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val maintenance = AppMaintenanceUseCase(remoteSenderGateway = manageRemote)
        val viewModel = viewModel(
            appMaintenance = maintenance,
            manageRemoteAutomation = manageRemote,
            multiGeminiUsageRepository = repository,
            postAutomationUsageRefreshDelayMillis = 10L
        )

        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("reserve prompt")
        viewModel.onAutoMemoryCleanupThresholdChange("2")
        viewModel.onRepeatCountChange("2")

        // 먼저 대표 계정(acc_1)으로 2회 생성해 누적 카운트가 정리 임계치(2)에 도달하도록 함
        assertEquals(AutomationStartDecision.RemoteStarted, viewModel.runAutomation())
        waitUntil { fetched == listOf("acc_1") }
        fetched.clear()
        remoteGateway.callOrder.clear()
        remoteGateway.sendRequests.clear()
        remoteGateway.resetToIdle()

        viewModel.onRepeatCountChange("3")
        viewModel.openMultiGeminiUsageDialog()
        viewModel.reserveGeminiAccount("acc_2")

        assertFalse(viewModel.uiState.value.showMultiGeminiUsageDialog)
        assertEquals("acc_1", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)
        assertEquals(
            PendingSenderAccountSwitch(
                accountId = "acc_2",
                email = "account2@gmail.com",
                alias = "계정 2"
            ),
            viewModel.uiState.value.pendingSenderAccountSwitch
        )

        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }
        assertEquals(
            listOf(
                "remoteCleanMemory",
                "remoteSwitch:account2@gmail.com:계정 2",
                "remoteSend:GEMINI:3"
            ),
            remoteGateway.callOrder
        )

        // 완료 후 자동 사용량 새로고침은 송신 기기(acc_1)가 아니라 실제 생성한 계정(acc_2)만 대상으로 실행
        waitUntil { fetched.isNotEmpty() }
        assertEquals(listOf("acc_2"), fetched)
    }

    @Test
    fun reserveGeminiAccount_receiverSwitchFails_abortsBeforeRemoteSendClearsPendingAndShowsSnackbar() {
        val fetched = mutableListOf<String>()
        val repository = multiUsageRepository(fetched = fetched, withCache = true)
        val remoteGateway = RecordingReserveRemoteGateway(
            switchResult = RemoteActionResult.Failure("수신 기기 전환 실패"),
            completeImmediately = true
        )
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val maintenance = AppMaintenanceUseCase(remoteSenderGateway = manageRemote)
        var shortAlertCount = 0
        val viewModel = viewModel(
            appMaintenance = maintenance,
            manageRemoteAutomation = manageRemote,
            soundAlertGateway = SoundAlertGateway { shortAlertCount += 1 },
            multiGeminiUsageRepository = repository,
            postAutomationUsageRefreshDelayMillis = 10L
        )

        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("reserve prompt")
        viewModel.openMultiGeminiUsageDialog()

        viewModel.reserveGeminiAccount("acc_2")

        waitUntil { viewModel.uiState.value.automationState is AutomationRunState.Failure }
        assertTrue(remoteGateway.sendRequests.isEmpty())
        assertEquals(listOf("remoteSwitch:account2@gmail.com:계정 2"), remoteGateway.callOrder)
        assertNull(viewModel.uiState.value.pendingSenderAccountSwitch)
        assertTrue(viewModel.uiState.value.snackbarMessage?.text?.contains("수신 기기 전환 실패") == true)
        assertEquals(1, shortAlertCount)

        Thread.sleep(30)
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun switchSenderToPendingAccount_whileReceiverGenerating_switchesOnlyLocalWithoutReturnUpdatesRepresentativeAndClearsPending() {
        val fetched = mutableListOf<String>()
        val repository = multiUsageRepository(fetched = fetched, withCache = true)
        val remoteGateway = RecordingReserveRemoteGateway(completeImmediately = false)
        val localSwitchCalls = mutableListOf<Triple<String, String, Boolean>>()
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val maintenance = AppMaintenanceUseCase(
            geminiAccountSwitchGateway = GeminiAccountSwitchGateway { email, alias, returnToHostApp ->
                localSwitchCalls += Triple(email, alias, returnToHostApp)
                SwitchGeminiAccountResult.Success
            },
            remoteSenderGateway = manageRemote
        )
        val viewModel = viewModel(
            appMaintenance = maintenance,
            manageRemoteAutomation = manageRemote,
            multiGeminiUsageRepository = repository
        )

        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("reserve prompt")
        viewModel.openMultiGeminiUsageDialog()
        viewModel.reserveGeminiAccount("acc_2")

        assertTrue(viewModel.uiState.value.isRunning)
        assertNotNull(viewModel.uiState.value.pendingSenderAccountSwitch)

        // 수신 기기가 아직 이미지 생성 중인 상태에서 송신 기기 단독 전환 클릭
        viewModel.switchSenderToPendingAccount()

        assertEquals(
            listOf(Triple("account2@gmail.com", "계정 2", false)),
            localSwitchCalls
        )
        assertEquals("acc_2", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)
        assertNull(viewModel.uiState.value.pendingSenderAccountSwitch)
        assertFalse(viewModel.uiState.value.isMaintenanceBusy)
        assertEquals(0, remoteGateway.forceStopCount)
        assertEquals(1, remoteGateway.switchCount)
        assertTrue(viewModel.uiState.value.isRunning)
    }

    @Test
    fun switchSenderToPendingAccount_whenLocalFails_keepsPendingSwitchAndShowsSnackbar() {
        val fetched = mutableListOf<String>()
        val repository = multiUsageRepository(fetched = fetched, withCache = true)
        val remoteGateway = RecordingReserveRemoteGateway(completeImmediately = false)
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val maintenance = AppMaintenanceUseCase(
            geminiAccountSwitchGateway = GeminiAccountSwitchGateway { _, _, _ ->
                SwitchGeminiAccountResult.Failure("로컬 계정 전환 실패")
            },
            remoteSenderGateway = manageRemote
        )
        val viewModel = viewModel(
            appMaintenance = maintenance,
            manageRemoteAutomation = manageRemote,
            multiGeminiUsageRepository = repository
        )

        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("reserve prompt")
        viewModel.reserveGeminiAccount("acc_2")

        viewModel.switchSenderToPendingAccount()

        assertEquals("acc_1", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)
        assertNotNull(viewModel.uiState.value.pendingSenderAccountSwitch)
        assertTrue(viewModel.uiState.value.snackbarMessage?.text?.contains("로컬 계정 전환 실패") == true)
    }

    @Test
    fun dismissPendingSenderAccountSwitch_clearsPendingWithoutStoppingRemoteAutomation_andStillRefreshesReservedAccount() {
        val fetched = mutableListOf<String>()
        val repository = multiUsageRepository(fetched = fetched, withCache = true)
        val remoteGateway = RecordingReserveRemoteGateway(completeImmediately = false)
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val maintenance = AppMaintenanceUseCase(remoteSenderGateway = manageRemote)
        val viewModel = viewModel(
            appMaintenance = maintenance,
            manageRemoteAutomation = manageRemote,
            multiGeminiUsageRepository = repository,
            postAutomationUsageRefreshDelayMillis = 10L
        )

        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("reserve prompt")
        viewModel.reserveGeminiAccount("acc_2")

        assertTrue(viewModel.uiState.value.isRunning)
        assertNotNull(viewModel.uiState.value.pendingSenderAccountSwitch)

        viewModel.dismissPendingSenderAccountSwitch()

        assertNull(viewModel.uiState.value.pendingSenderAccountSwitch)
        assertEquals(0, remoteGateway.forceStopCount)
        assertTrue(viewModel.uiState.value.isRunning)

        // X로 닫았더라도 수신 기기 작업이 끝나면 실제 생성한 계정(acc_2) 사용량만 새로고침
        remoteGateway.completeSuccess()
        waitUntil { fetched.isNotEmpty() }
        assertEquals(listOf("acc_2"), fetched)
    }

    @Test
    fun switchGeminiAccountAndStartAutomation_inSenderMode_switchesBothSenderAndReceiverUpdatesRepClearsPendingAndStartsRemote() {
        val fetched = mutableListOf<String>()
        val repository = multiUsageRepository(fetched = fetched, withCache = true)
        val remoteGateway = RecordingReserveRemoteGateway(completeImmediately = true)
        val localSwitchCalls = mutableListOf<Triple<String, String, Boolean>>()
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val maintenance = AppMaintenanceUseCase(
            geminiAccountSwitchGateway = GeminiAccountSwitchGateway { email, alias, returnToHostApp ->
                localSwitchCalls += Triple(email, alias, returnToHostApp)
                SwitchGeminiAccountResult.Success
            },
            remoteSenderGateway = manageRemote
        )
        val viewModel = viewModel(
            appMaintenance = maintenance,
            manageRemoteAutomation = manageRemote,
            multiGeminiUsageRepository = repository,
            postAutomationUsageRefreshDelayMillis = 10L
        )

        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("switch and start prompt")
        viewModel.onAutoMemoryCleanupThresholdChange("2")
        viewModel.onRepeatCountChange("2")

        // 누적 카운트를 정리 임계치(2)에 도달시켜 전환 전 자동 메모리 정리 흐름까지 함께 검증
        assertEquals(AutomationStartDecision.RemoteStarted, viewModel.runAutomation())
        waitUntil { fetched == listOf("acc_1") }
        fetched.clear()
        remoteGateway.callOrder.clear()
        remoteGateway.sendRequests.clear()
        remoteGateway.resetToIdle()

        viewModel.onRepeatCountChange("3")
        viewModel.openMultiGeminiUsageDialog()
        val decision = viewModel.runSwitchGeminiAccountAndStartAutomation("acc_2")

        assertEquals(AutomationStartDecision.RemoteStarted, decision)
        assertFalse(viewModel.uiState.value.showMultiGeminiUsageDialog)
        assertNull(viewModel.uiState.value.pendingSenderAccountSwitch)

        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }
        assertEquals(
            listOf(Triple("account2@gmail.com", "계정 2", true)),
            localSwitchCalls
        )
        assertEquals(
            listOf(
                "remoteCleanMemory",
                "remoteSwitch:account2@gmail.com:계정 2",
                "remoteSend:GEMINI:3"
            ),
            remoteGateway.callOrder
        )
        assertEquals("acc_2", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)

        waitUntil { fetched.isNotEmpty() }
        assertEquals(listOf("acc_2"), fetched)
    }

    @Test
    fun switchGeminiAccountAndStartAutomation_inSenderMode_whenSenderSwitchFails_abortsBeforeRemoteSendAndKeepsRepresentative() {
        val fetched = mutableListOf<String>()
        val repository = multiUsageRepository(fetched = fetched, withCache = true)
        val remoteGateway = RecordingReserveRemoteGateway(completeImmediately = true)
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val maintenance = AppMaintenanceUseCase(
            geminiAccountSwitchGateway = GeminiAccountSwitchGateway { _, _, _ ->
                SwitchGeminiAccountResult.Failure("송신 기기 전환 실패")
            },
            remoteSenderGateway = manageRemote
        )
        val viewModel = viewModel(
            appMaintenance = maintenance,
            manageRemoteAutomation = manageRemote,
            multiGeminiUsageRepository = repository,
            postAutomationUsageRefreshDelayMillis = 10L
        )

        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("switch and start prompt")
        viewModel.openMultiGeminiUsageDialog()

        val decision = viewModel.runSwitchGeminiAccountAndStartAutomation("acc_2")

        assertEquals(AutomationStartDecision.RemoteStarted, decision)
        waitUntil { viewModel.uiState.value.automationState is AutomationRunState.Failure }
        assertTrue(remoteGateway.sendRequests.isEmpty())
        assertEquals("acc_1", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)
        assertTrue(viewModel.uiState.value.snackbarMessage?.text?.contains("송신 기기 전환 실패") == true)
    }

    @Test
    fun switchGeminiAccountAndStartAutomation_inNormalMode_switchesLocalWithoutReturnUpdatesRepStartsLocalAndRefreshesTargetAccount() {
        val fetched = mutableListOf<String>()
        val repository = multiUsageRepository(fetched = fetched, withCache = true)
        val localSwitchCalls = mutableListOf<Triple<String, String, Boolean>>()
        val maintenance = AppMaintenanceUseCase(
            geminiAccountSwitchGateway = GeminiAccountSwitchGateway { email, alias, returnToHostApp ->
                localSwitchCalls += Triple(email, alias, returnToHostApp)
                SwitchGeminiAccountResult.Success
            }
        )
        val viewModel = viewModel(
            appMaintenance = maintenance,
            multiGeminiUsageRepository = repository,
            postAutomationUsageRefreshDelayMillis = 10L
        )

        viewModel.promptEditor.onPromptTemplateChange("normal switch prompt")
        viewModel.openMultiGeminiUsageDialog()

        val decision = viewModel.runSwitchGeminiAccountAndStartAutomation("acc_2")

        assertEquals(AutomationStartDecision.Started, decision)
        assertFalse(viewModel.uiState.value.showMultiGeminiUsageDialog)
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }
        assertEquals(
            listOf(Triple("account2@gmail.com", "계정 2", false)),
            localSwitchCalls
        )
        assertEquals("acc_2", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)
        waitUntil { fetched.isNotEmpty() }
        assertEquals(listOf("acc_2"), fetched)
    }

    @Test
    fun switchGeminiAccountAndStartAutomation_inNormalMode_withoutOverlayPermission_returnsPermissionRequiredWithoutSwitching() {
        val repository = multiUsageRepository(fetched = mutableListOf(), withCache = true)
        var switchCount = 0
        val maintenance = AppMaintenanceUseCase(
            geminiAccountSwitchGateway = GeminiAccountSwitchGateway { _, _, _ ->
                switchCount += 1
                SwitchGeminiAccountResult.Success
            }
        )
        val viewModel = viewModel(
            appMaintenance = maintenance,
            multiGeminiUsageRepository = repository,
            overlayPermissionGranted = false
        )

        viewModel.promptEditor.onPromptTemplateChange("normal switch prompt")
        viewModel.openMultiGeminiUsageDialog()

        val decision = viewModel.runSwitchGeminiAccountAndStartAutomation("acc_2")

        assertEquals(AutomationStartDecision.PermissionRequired, decision)
        assertEquals(0, switchCount)
        assertTrue(viewModel.uiState.value.showMultiGeminiUsageDialog)
    }

    @Test
    fun switchGeminiAccount_whenUnavailable_doesNotChangeRepresentativeOrCloseModalAndShowsReason() {
        val repository = multiUsageRepository(fetched = mutableListOf(), withCache = true)
        var switchCount = 0
        val maintenance = AppMaintenanceUseCase(
            geminiAccountSwitchGateway = GeminiAccountSwitchGateway { _, _, _ ->
                switchCount += 1
                SwitchGeminiAccountResult.Success
            }
        )
        val viewModel = viewModel(
            environmentStatusReader = FakeEnvironmentStatusReader(
                readyEnvironment().copy(isAccessibilityServiceEnabled = false)
            ),
            appMaintenance = maintenance,
            multiGeminiUsageRepository = repository
        )

        viewModel.openMultiGeminiUsageDialog()
        viewModel.switchGeminiAccount("acc_2")

        assertEquals(0, switchCount)
        assertEquals("acc_1", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)
        assertTrue(viewModel.uiState.value.showMultiGeminiUsageDialog)
        assertEquals(
            "접근성 서비스를 먼저 켜주세요.",
            viewModel.uiState.value.snackbarMessage?.text
        )

        // 추천 확인 팝업 경로도 동일하게 대표 계정 미변경·차단
        viewModel.closeMultiGeminiUsageDialog()
        viewModel.openRecommendedSwitchConfirmDialog("acc_2")
        assertEquals("acc_2", viewModel.uiState.value.confirmingRecommendedSwitchAccountId)
        viewModel.confirmRecommendedGeminiAccountSwitch("acc_2")

        assertEquals(0, switchCount)
        assertEquals("acc_1", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)
        assertEquals("acc_2", viewModel.uiState.value.confirmingRecommendedSwitchAccountId)
        assertEquals(
            "접근성 서비스를 먼저 켜주세요.",
            viewModel.uiState.value.snackbarMessage?.text
        )
    }

    @Test
    fun recommendedSwitch_keepsCapsuleWhileSwitchingCommitsAtomicallyOnSuccessAndDoesNotStartAutomation() {
        val switchDeferred = kotlinx.coroutines.CompletableDeferred<SwitchGeminiAccountResult>()
        val repository = multiUsageRepository(fetched = mutableListOf(), withCache = true)
        val promptGateway = FakePromptAutomationGateway()
        val maintenance = AppMaintenanceUseCase(
            geminiAccountSwitchGateway = GeminiAccountSwitchGateway { _, _, _ ->
                switchDeferred.await()
            }
        )
        val viewModel = viewModel(
            appMaintenance = maintenance,
            multiGeminiUsageRepository = repository,
            automationRunner = automation(service = promptGateway)
        )

        // 확인 팝업 열기 -> 취소 시 무변경
        viewModel.openRecommendedSwitchConfirmDialog("acc_2")
        assertEquals("acc_2", viewModel.uiState.value.confirmingRecommendedSwitchAccountId)
        viewModel.closeRecommendedSwitchConfirmDialog()
        assertNull(viewModel.uiState.value.confirmingRecommendedSwitchAccountId)
        assertEquals("acc_1", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)

        // 확인 팝업 열기 -> 전환 시작 -> 완료 전에는 진행 중 유지 & 대표 미변경 & 중복 탭/닫기 차단
        viewModel.openRecommendedSwitchConfirmDialog("acc_2")
        viewModel.confirmRecommendedGeminiAccountSwitch("acc_2")
        waitUntil { viewModel.uiState.value.isMaintenanceBusy }

        assertNull(viewModel.uiState.value.confirmingRecommendedSwitchAccountId)
        assertEquals("acc_2", viewModel.uiState.value.switchingRecommendedAccountId)
        assertEquals("acc_1", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)

        viewModel.openRecommendedSwitchConfirmDialog("acc_3")
        assertNull(viewModel.uiState.value.confirmingRecommendedSwitchAccountId)
        viewModel.dismissRecommendedGeminiAccountSwitch()
        assertEquals(
            0L,
            viewModel.uiState.value.multiGeminiUsageState.accounts.first { it.profile.id == "acc_1" }.profile.switchRecommendationDismissedUntilMillis
        )

        // 성공 완료 -> 대표 원자적 변경 + 진행 상태 해제 + 자동화 미시작
        switchDeferred.complete(SwitchGeminiAccountResult.Success)
        waitUntil { !viewModel.uiState.value.isMaintenanceBusy && viewModel.uiState.value.switchingGeminiAccountId == null }

        assertEquals("acc_2", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)
        assertEquals(null, viewModel.uiState.value.switchingRecommendedAccountId)
        assertEquals(false, viewModel.uiState.value.isSwitchingFromRecommendation)
        assertTrue(promptGateway.sentPrompts.isEmpty())
    }

    @Test
    fun recommendedSwitch_onFailure_keepsOriginalRepresentativeAndShowsSnackbar() {
        val repository = multiUsageRepository(fetched = mutableListOf(), withCache = true)
        val maintenance = AppMaintenanceUseCase(
            geminiAccountSwitchGateway = GeminiAccountSwitchGateway { _, _, _ ->
                SwitchGeminiAccountResult.Failure("계정 전환 실패 테스트")
            }
        )
        val viewModel = viewModel(
            appMaintenance = maintenance,
            multiGeminiUsageRepository = repository
        )

        viewModel.openRecommendedSwitchConfirmDialog("acc_2")
        viewModel.confirmRecommendedGeminiAccountSwitch("acc_2")
        waitUntil { !viewModel.uiState.value.isMaintenanceBusy && viewModel.uiState.value.switchingGeminiAccountId == null }

        assertEquals("acc_1", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)
        assertEquals("Gemini 계정 전환 실패: 계정 전환 실패 테스트", viewModel.uiState.value.snackbarMessage?.text)
        assertEquals(null, viewModel.uiState.value.switchingRecommendedAccountId)
    }

    @Test
    fun recommendedSwitch_dismissAndReceiverModeTransition() {
        val nowMillis = 1_760_500_000_000L
        val repository = multiUsageRepository(
            fetched = mutableListOf(),
            withCache = true,
            updatedAt = nowMillis,
            nowProvider = { nowMillis }
        )
        val viewModel = viewModel(
            multiGeminiUsageRepository = repository,
            nowProvider = { nowMillis }
        )

        // 임시 닫기(✕)는 현재 대표 계정의 5시간 초기화 시점까지 억제
        viewModel.dismissRecommendedGeminiAccountSwitch()
        waitUntil {
            viewModel.uiState.value.multiGeminiUsageState.accounts
                .first { it.profile.id == "acc_1" }.profile.switchRecommendationDismissedUntilMillis > nowMillis
        }

        // 확인 팝업을 연 상태에서 수신 모드로 전환하면 확인 팝업 자동 닫힘
        viewModel.openRecommendedSwitchConfirmDialog("acc_2")
        assertEquals("acc_2", viewModel.uiState.value.confirmingRecommendedSwitchAccountId)
        viewModel.onAutomationModeSelected(AutomationMode.RECEIVER)
        assertNull(viewModel.uiState.value.confirmingRecommendedSwitchAccountId)
    }

    @Test
    fun recommendedSwitch_reserveFromConfirmDialog_closesDialogAndSetsPendingSenderSwitch() {
        val repository = multiUsageRepository(fetched = mutableListOf(), withCache = true)
        val remoteGateway = RecordingReserveRemoteGateway(completeImmediately = true)
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val maintenance = AppMaintenanceUseCase(remoteSenderGateway = manageRemote)
        val viewModel = viewModel(
            appMaintenance = maintenance,
            manageRemoteAutomation = manageRemote,
            multiGeminiUsageRepository = repository,
            postAutomationUsageRefreshDelayMillis = 10L
        )

        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("recommended reserve prompt")

        viewModel.openRecommendedSwitchConfirmDialog("acc_2")
        assertEquals("acc_2", viewModel.uiState.value.confirmingRecommendedSwitchAccountId)

        viewModel.reserveGeminiAccount("acc_2")
        assertNull(viewModel.uiState.value.confirmingRecommendedSwitchAccountId)
        assertEquals("acc_1", viewModel.uiState.value.multiGeminiUsageState.selectedAccountId)
        assertEquals(
            PendingSenderAccountSwitch(
                accountId = "acc_2",
                email = "account2@gmail.com",
                alias = "계정 2"
            ),
            viewModel.uiState.value.pendingSenderAccountSwitch
        )
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }
    }

    @Test
    fun postAutomationUsageRefresh_tracksMultiStepConvergenceUntilLimit100() {
        val fetched = java.util.Collections.synchronizedList(mutableListOf<String>())
        val responses = java.util.concurrent.ConcurrentLinkedQueue(
            listOf(70, 90, 100)
        )
        val baseNow = System.currentTimeMillis()
        val repository = multiUsageRepository(
            fetched = fetched,
            withCache = true,
            updatedAt = baseNow,
            onFetch = {
                val pct = responses.poll() ?: 100
                com.example.gemgemgen.usage.domain.GeminiUsageState.Success(
                    fiveHourPercent = pct,
                    fiveHourResetText = "2시간 후",
                    weeklyPercent = 30,
                    weeklyResetText = "3일 후",
                    updatedAt = System.currentTimeMillis()
                )
            }
        )
        val viewModel = viewModel(
            multiGeminiUsageRepository = repository,
            postAutomationUsageRefreshDelayMillis = 10L,
            postAutomationFollowUpDelaysMillis = listOf(10L, 10L)
        )
        viewModel.promptEditor.onPromptTemplateChange("test prompt")

        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }

        waitUntil {
            fetched.size == 3 && viewModel.uiState.value.pendingPostRunSyncAccountIds.isEmpty()
        }
        assertEquals(listOf("acc_1", "acc_1", "acc_1"), fetched.toList())
        assertEquals("100%", viewModel.uiState.value.multiGeminiUsageState.summaryBadgeText())
    }

    @Test
    fun postAutomationUsageRefresh_stopsEarlyWhenIncreasedAndStabilized() {
        val fetched = java.util.Collections.synchronizedList(mutableListOf<String>())
        val responses = java.util.concurrent.ConcurrentLinkedQueue(
            listOf(80, 80, 95)
        )
        val baseNow = System.currentTimeMillis()
        val repository = multiUsageRepository(
            fetched = fetched,
            withCache = true,
            updatedAt = baseNow,
            onFetch = {
                val pct = responses.poll() ?: 95
                com.example.gemgemgen.usage.domain.GeminiUsageState.Success(
                    fiveHourPercent = pct,
                    fiveHourResetText = "2시간 후",
                    weeklyPercent = 20,
                    weeklyResetText = "3일 후",
                    updatedAt = System.currentTimeMillis()
                )
            }
        )
        val viewModel = viewModel(
            multiGeminiUsageRepository = repository,
            postAutomationUsageRefreshDelayMillis = 10L,
            postAutomationFollowUpDelaysMillis = listOf(10L, 10L)
        )
        viewModel.promptEditor.onPromptTemplateChange("test prompt")

        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.pendingPostRunSyncAccountIds.isEmpty() && fetched.size == 2 }
        Thread.sleep(35)
        // baseline(10%) 대비 1차(80%) 상승 후 2차(80%) 동일 -> 3차(95%)는 생략하고 조기 종료
        assertEquals(listOf("acc_1", "acc_1"), fetched.toList())
    }

    @Test
    fun postAutomationUsageRefresh_stopsImmediatelyWhen100PercentOnFirstAttempt() {
        val fetched = java.util.Collections.synchronizedList(mutableListOf<String>())
        val repository = multiUsageRepository(
            fetched = fetched,
            withCache = true,
            updatedAt = System.currentTimeMillis(),
            onFetch = {
                com.example.gemgemgen.usage.domain.GeminiUsageState.Success(
                    fiveHourPercent = 100,
                    fiveHourResetText = "2시간 후",
                    weeklyPercent = 40,
                    weeklyResetText = "3일 후",
                    updatedAt = System.currentTimeMillis()
                )
            }
        )
        val viewModel = viewModel(
            multiGeminiUsageRepository = repository,
            postAutomationUsageRefreshDelayMillis = 10L,
            postAutomationFollowUpDelaysMillis = listOf(10L, 10L)
        )
        viewModel.promptEditor.onPromptTemplateChange("test prompt")

        assertEquals(AutomationStartDecision.Started, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.pendingPostRunSyncAccountIds.isEmpty() && fetched.isNotEmpty() }
        Thread.sleep(35)
        assertEquals(listOf("acc_1"), fetched.toList())
    }

    @Test
    fun postAutomationUsageRefresh_perAccountTrackingDoesNotCancelPreviousAccountOnReserve() {
        val fetched = java.util.Collections.synchronizedList(mutableListOf<String>())
        val repository = multiUsageRepository(
            fetched = fetched,
            withCache = true,
            updatedAt = System.currentTimeMillis(),
            onFetch = { profile ->
                val pct = if (profile.id == "acc_1") 60 else 45
                com.example.gemgemgen.usage.domain.GeminiUsageState.Success(
                    fiveHourPercent = pct,
                    fiveHourResetText = "2시간 후",
                    weeklyPercent = 25,
                    weeklyResetText = "3일 후",
                    updatedAt = System.currentTimeMillis()
                )
            }
        )
        val remoteGateway = RecordingReserveRemoteGateway(completeImmediately = true)
        val manageRemote = ManageRemoteAutomationUseCase(remoteGateway)
        val maintenance = AppMaintenanceUseCase(remoteSenderGateway = manageRemote)
        val viewModel = viewModel(
            appMaintenance = maintenance,
            manageRemoteAutomation = manageRemote,
            multiGeminiUsageRepository = repository,
            postAutomationUsageRefreshDelayMillis = 40L,
            postAutomationFollowUpDelaysMillis = listOf(60L)
        )
        viewModel.onAutomationModeSelected(AutomationMode.SENDER)
        viewModel.promptEditor.onPromptTemplateChange("multi account prompt")

        // acc_1 원격 실행 완료 -> 40ms/60ms 추적 시작
        assertEquals(AutomationStartDecision.RemoteStarted, viewModel.runAutomation())
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }
        remoteGateway.resetToIdle()

        // acc_1 추적이 완료되기 전에 곧바로 acc_2 예약 실행
        viewModel.reserveGeminiAccount("acc_2")
        waitUntil { viewModel.uiState.value.automationState == AutomationRunState.Success }

        waitUntil {
            fetched.count { it == "acc_1" } >= 1 &&
                fetched.count { it == "acc_2" } >= 1 &&
                viewModel.uiState.value.pendingPostRunSyncAccountIds.isEmpty()
        }
        assertTrue(fetched.contains("acc_1"))
        assertTrue(fetched.contains("acc_2"))
    }

    @Test
    fun onForegroundResumed_andManualRefreshActions_behaveAsExpected() {
        val fetched = java.util.Collections.synchronizedList(mutableListOf<String>())
        var nowMillis = 1_760_500_000_000L
        val repository = multiUsageRepository(
            fetched = fetched,
            withCache = true,
            updatedAt = nowMillis - 120_000L, // 2분 전 갱신(stale)
            nowProvider = { nowMillis }
        )
        val viewModel = viewModel(
            multiGeminiUsageRepository = repository,
            nowProvider = { nowMillis }
        )

        // 포그라운드 복귀 시 오래된 대표 계정(acc_1)만 자동 갱신
        viewModel.onForegroundResumed()
        assertEquals(listOf("acc_1"), fetched.toList())

        // 방금 갱신된 직후 다시 포그라운드 복귀 시 스킵
        fetched.clear()
        viewModel.onForegroundResumed()
        assertTrue(fetched.isEmpty())

        // 대표 계정 수동 강제 새로고침은 신선도와 무관하게 대표(acc_1)만 즉시 갱신
        viewModel.refreshRepresentativeGeminiUsage()
        assertEquals(listOf("acc_1"), fetched.toList())

        // 전체 새로고침은 방금 갱신된 대표(acc_1)를 포함해 모든 계정을 스킵 없이 강제 갱신
        fetched.clear()
        viewModel.refreshAllGeminiUsage(null)
        assertEquals(listOf("acc_1", "acc_2", "acc_3"), fetched.toList())
    }

    @Test
    fun onEditSuggestionCandidate_forSnippet_opensDialogInDirectEditMode_andPreservesPromptAndCursor() {
        val targetSnippet = PromptSnippet(
            id = "snip_1",
            shortcut = "고화질",
            additionalShortcuts = listOf("HQ"),
            content = "8k masterpiece",
            category = "스타일"
        )
        val snippetRepository = object : PromptSnippetRepository {
            private var items = listOf(targetSnippet)
            override fun load(): List<PromptSnippet> = items
            override fun save(snippets: List<PromptSnippet>) { items = snippets }
        }
        val viewModel = viewModel(promptSnippetRepository = snippetRepository)
        viewModel.promptEditor.onPromptTemplateChange("배경 고화")
        viewModel.promptTemplateTextFieldState.edit {
            selection = TextRange(5)
        }

        val candidate = WildcardTokenAutocomplete.Candidate(
            name = "고화질",
            token = "8k masterpiece",
            displayText = "고화질",
            category = "스타일",
            aliases = listOf("HQ"),
            type = WildcardTokenAutocomplete.Candidate.Type.SNIPPET
        )

        viewModel.onEditSuggestionCandidate(candidate)

        assertTrue(viewModel.uiState.value.showPromptSnippetDialog)
        assertEquals("snip_1", viewModel.uiState.value.initialEditingSnippetId)
        assertEquals(targetSnippet, viewModel.uiState.value.initialEditingSnippet)
        // 메인 프롬프트 텍스트 및 커서 위치 보존 확인
        assertEquals("배경 고화", viewModel.uiState.value.promptTemplate)
        assertEquals("배경 고화", viewModel.promptTemplateTextFieldState.text.toString())
        assertEquals(TextRange(5), viewModel.promptTemplateTextFieldState.selection)

        // 상용구 수정 후 프롬프트 입력창은 그대로 유지되고 추천 후보만 갱신되는지 확인
        viewModel.updatePromptSnippet(
            id = "snip_1",
            shortcut = "고화질업",
            additionalShortcuts = listOf("HQ"),
            content = "16k ultra detailed",
            category = "스타일"
        )
        viewModel.dismissPromptSnippetDialog()

        assertFalse(viewModel.uiState.value.showPromptSnippetDialog)
        assertNull(viewModel.uiState.value.initialEditingSnippetId)
        assertEquals("배경 고화", viewModel.uiState.value.promptTemplate)
        assertEquals(TextRange(5), viewModel.promptTemplateTextFieldState.selection)
        val updatedSuggestions = viewModel.promptEditor.activeSuggestions.value
        assertEquals(1, updatedSuggestions.size)
        assertEquals("고화질업", updatedSuggestions[0].name)
        assertEquals("16k ultra detailed", updatedSuggestions[0].token)
    }

    @Test
    fun showPromptSnippetDialog_resetsInitialEditingSnippetId() {
        val targetSnippet = PromptSnippet(
            id = "snip_1",
            shortcut = "고화질",
            content = "8k masterpiece"
        )
        val snippetRepository = object : PromptSnippetRepository {
            override fun load(): List<PromptSnippet> = listOf(targetSnippet)
            override fun save(snippets: List<PromptSnippet>) = Unit
        }
        val viewModel = viewModel(promptSnippetRepository = snippetRepository)
        val candidate = WildcardTokenAutocomplete.Candidate(
            name = "고화질",
            token = "8k masterpiece",
            displayText = "고화질",
            type = WildcardTokenAutocomplete.Candidate.Type.SNIPPET
        )

        viewModel.onEditSuggestionCandidate(candidate)
        assertEquals("snip_1", viewModel.uiState.value.initialEditingSnippetId)

        viewModel.showPromptSnippetDialog()
        assertTrue(viewModel.uiState.value.showPromptSnippetDialog)
        assertNull(viewModel.uiState.value.initialEditingSnippetId)
    }

    @Test
    fun draftAutoSave_persistsUnsavedPromptAndRestoresWithSnackbarOnColdStart() {
        val storage = FakeLastRunSnapshotStorage(
            promptTemplate = "last executed prompt",
            repeatCountText = "2"
        )
        val store = LastRunSnapshotStore(storage)
        val viewModel1 = viewModel(lastRunSnapshotStore = store, draftAutoSaveDelayMillis = 0L)

        assertEquals("last executed prompt", viewModel1.uiState.value.promptTemplate)
        assertNull(storage.draftPrompt)

        viewModel1.promptEditor.onPromptTemplateChange("editing new unsaved prompt")
        assertEquals("editing new unsaved prompt", storage.draftPrompt)

        // 앱 재시작 시뮬레이션: 작성 중이던 Draft 복원 및 스낵바 안내 확인
        val viewModel2 = viewModel(lastRunSnapshotStore = store, draftAutoSaveDelayMillis = 0L)
        assertEquals("editing new unsaved prompt", viewModel2.uiState.value.promptTemplate)
        assertEquals(AutomationViewModel.DRAFT_RESTORED_MESSAGE, viewModel2.uiState.value.snackbarMessage?.text)
    }

    @Test
    fun storageSafetyNotifier_surfacesEventAsSnackbar() {
        val notifier = com.example.gemgemgen.core.StorageSafetyNotifier()
        val viewModel = viewModel(storageSafetyNotifier = notifier)

        notifier.notify(storeName = "prompt_snippets", message = "상용구 저장에 실패했습니다.")

        assertEquals("상용구 저장에 실패했습니다.", viewModel.uiState.value.snackbarMessage?.text)
    }

    private class RecordingReserveRemoteGateway(
        private val switchResult: RemoteActionResult = RemoteActionResult.Success,
        private val completeImmediately: Boolean = true
    ) : RemoteAutomationGateway {
        val callOrder = mutableListOf<String>()
        val sendRequests = mutableListOf<RemoteAutomationRequest>()
        var forceStopCount = 0
        var switchCount = 0

        override val status = MutableStateFlow(
            RemoteAutomationStatus(
                mode = AutomationMode.SENDER,
                discoveredDeviceName = "S25 FE",
                isPaired = true
            )
        )

        override fun selectMode(mode: AutomationMode) {
            status.value = status.value.copy(mode = mode)
        }

        override suspend fun disconnect(): RemoteActionResult = RemoteActionResult.Success

        override suspend fun send(request: RemoteAutomationRequest) {
            sendRequests += request
            val count = RepeatCountParser.parse(request.repeatCountText)
            callOrder += "remoteSend:${request.targetApp.name}:$count"
            status.value = status.value.copy(
                automationState = AutomationRunState.Running(
                    step = "원격 실행 중",
                    currentIndex = count,
                    totalCount = count
                )
            )
            if (completeImmediately) {
                status.value = status.value.copy(automationState = AutomationRunState.Success)
            }
        }

        fun completeSuccess() {
            status.value = status.value.copy(automationState = AutomationRunState.Success)
        }

        fun resetToIdle() {
            status.value = status.value.copy(automationState = AutomationRunState.Idle)
        }

        override fun updateRepeatCount(requestId: String, repeatCount: Int) = Unit

        override fun forceStop(requestId: String?) {
            forceStopCount += 1
        }

        override suspend fun cleanMemory(): RemoteActionResult {
            callOrder += "remoteCleanMemory"
            return RemoteActionResult.Success
        }

        override suspend fun switchGeminiAccount(email: String, alias: String): RemoteActionResult {
            switchCount += 1
            callOrder += "remoteSwitch:$email:$alias"
            return switchResult
        }
    }

    private companion object {
        const val ORIGINAL_IME_ID = "example.keyboard/.Ime"
        const val NULL_IME_ID = "example.nullkeyboard/.NullIme"

        fun readyEnvironment(): EnvironmentStatus {
            return EnvironmentStatus(
                isGeminiInstalled = true,
                isChatGptInstalled = true,
                isAccessibilityServiceEnabled = true,
                hasWriteSecureSettingsPermission = true,
                isWildcardDirectoryAccessible = true
            )
        }
    }
}
