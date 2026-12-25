// 역할: 자동화 화면에서 발생하는 사용자 입력 인터랙션, 프롬프트 에디터 액션 그룹, 자동완성 칩 롱프레스 직행 편집 액션, 실험(연금술) 액션, 다중 계정 제미나이 추천 전환 확인/닫기·예약 생성·송신 단독 전환·일반 모드 피어 원격 전환 액션 및 상용구·카테고리 관리 액션을 제공하는 안정적인(Stable) UI 액션 인터페이스입니다.
package com.example.gemgemgen.automation.ui

import androidx.compose.runtime.Stable
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.domain.CotDebugPromptConfig
import com.example.gemgemgen.automation.domain.InstructionTab
import com.example.gemgemgen.automation.domain.PromptInstructionConfig
import com.example.gemgemgen.automation.domain.VariationPromptConfig
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.WildcardTokenAutocomplete
import com.example.gemgemgen.ui.theme.AppThemeMode
import com.example.gemgemgen.ui.theme.AppThemePalette
import com.example.gemgemgen.usage.domain.GeminiAccountGroup

@Stable
interface AutomationScreenActions {
    // 프롬프트 에디터 전용 액션 그룹
    val promptEditor: PromptEditorUiActions
        get() = object : PromptEditorUiActions {}

    // 기본 실행 및 제어
    fun onTargetAppSelected(targetApp: AutomationTargetApp) {}
    fun onFlowImageCountSelected(count: Int) {}
    fun onRepeatCountChange(value: String) {}
    fun onRunAutomation() {}
    fun cancelAutomation() {}
    fun toggleStartSchedule() {}
    fun onAutomationModeSelected(mode: AutomationMode) {}
    fun disconnectRemoteDevice() {}
    fun retryRemoteConnection() {}

    // 인스트럭션 설정
    fun insertTopInstruction() {}
    fun insertBottomInstruction() {}
    fun openInstructionConfigDialog(initialTab: InstructionTab = InstructionTab.TOP) {}
    fun closeInstructionConfigDialog() {}
    fun saveInstructionConfig(config: PromptInstructionConfig) {}

    // AI 도구 (변주 / CoT 디버깅)
    fun onRunGeminiCotDebug() {}
    fun onCopyGeminiCotOnly() {}
    fun onRunVariation(selectedText: String? = null) {}
    fun openAiToolPromptConfigDialog(initialTab: AiToolPromptTab = AiToolPromptTab.VARIATION) {}
    fun closeAiToolPromptConfigDialog() {}
    fun saveAiToolPromptConfigs(
        variationConfig: VariationPromptConfig,
        cotConfig: CotDebugPromptConfig
    ) {}

    // 프롬프트 실험 (연금술)
    fun toggleExperimentMode() {}
    fun showExperimentDialog() {}
    fun dismissExperimentDialog() {}
    fun selectExperimentPreset(presetId: String) {}
    fun selectExperimentItem(itemId: String?) {}
    fun insertExperimentTag() {}
    fun addExperimentPreset(name: String) {}
    fun updateExperimentPreset(presetId: String, name: String) {}
    fun deleteExperimentPreset(presetId: String) {}
    fun moveExperimentPreset(presetId: String, delta: Int) {}
    fun reorderExperimentPresets(fromIndex: Int, toIndex: Int) {}
    fun resetExperimentPresetItems(presetId: String) {}
    fun addExperimentItem(presetId: String, content: String) {}
    fun addExperimentItemsBatch(presetId: String, contents: List<String>) {}
    fun updateExperimentItem(presetId: String, itemId: String, content: String) {}
    fun deleteExperimentItem(presetId: String, itemId: String) {}
    fun moveExperimentItem(presetId: String, itemId: String, delta: Int) {}
    fun reorderExperimentItems(presetId: String, fromIndex: Int, toIndex: Int) {}

    // 상용구 (Prompt Snippet) 및 카테고리 관리 / 자동완성 칩 롱프레스 수정
    fun showPromptSnippetDialog() {}
    fun dismissPromptSnippetDialog() {}
    fun onEditSuggestionCandidate(candidate: WildcardTokenAutocomplete.Candidate) {}
    fun addPromptSnippet(shortcut: String, additionalShortcuts: List<String> = emptyList(), content: String, category: String = "") {}
    fun addPromptSnippet(shortcut: String, content: String, category: String = "") {
        addPromptSnippet(shortcut, emptyList(), content, category)
    }
    fun updatePromptSnippet(id: String, shortcut: String, additionalShortcuts: List<String> = emptyList(), content: String, category: String = "") {}
    fun updatePromptSnippet(id: String, shortcut: String, content: String, category: String = "") {
        updatePromptSnippet(id, shortcut, emptyList(), content, category)
    }
    fun deletePromptSnippet(id: String) {}
    fun batchReplacePromptSnippets(searchText: String, replacementText: String) {}
    fun addPromptSnippetCategory(category: String) {}
    fun renamePromptSnippetCategory(oldCategory: String, newCategory: String) {}
    fun deletePromptSnippetCategory(category: String) {}
    fun movePromptSnippetCategory(category: String, delta: Int) {}
    fun reorderPromptSnippetCategories(fromIndex: Int, toIndex: Int) {}

    // 유지보수 및 앱 제어
    fun terminateSelfApp() {}
    fun cleanDeviceMemory() {}

    // 다중 계정(5개+) 제미나이 사용량 모니터링 및 모달 액션
    fun openMultiGeminiUsageDialog() {}
    fun closeMultiGeminiUsageDialog() {}
    fun addGeminiAccount(
        alias: String,
        email: String = "",
        accountId: String? = null,
        group: GeminiAccountGroup = GeminiAccountGroup.MAIN
    ) {}
    fun updateGeminiAccount(accountId: String, alias: String, email: String = "") {}
    fun removeGeminiAccount(accountId: String) {}
    fun moveGeminiAccountGroup(accountId: String, targetGroup: GeminiAccountGroup) {}
    fun selectRepresentativeGeminiAccount(accountId: String) {}
    fun switchGeminiAccount(accountId: String) {}
    fun openRecommendedSwitchConfirmDialog(accountId: String) {}
    fun closeRecommendedSwitchConfirmDialog() {}
    fun confirmRecommendedGeminiAccountSwitch(accountId: String) {}
    fun dismissRecommendedGeminiAccountSwitch() {}
    fun switchNormalPeerGeminiAccount(accountId: String) {}
    fun switchGeminiAccountAndStartAutomation(accountId: String) {}
    fun reserveGeminiAccount(accountId: String) {}
    fun switchSenderToPendingAccount() {}
    fun dismissPendingSenderAccountSwitch() {}
    fun consumeSnackbarMessage(id: Long) {}
    fun toggleGeminiAccountManualExhaustion(accountId: String, isExhausted: Boolean) {}
    fun toggleGeminiAccountSuspension(accountId: String, isSuspended: Boolean, reason: String = "") {}
    fun refreshGeminiAccountUsage(accountId: String) {}
    fun refreshRepresentativeGeminiUsage() {}
    fun refreshAllGeminiUsage(prioritizedGroup: GeminiAccountGroup? = null) {}
    fun refreshStaleGeminiUsageForGroup(group: GeminiAccountGroup) {}
    fun setGeminiExclusiveAccountGroup(group: GeminiAccountGroup?) {}

    // 테마 및 환경 설정
    fun refreshStatus() {}
    fun showSettings() {}
    fun hideSettings() {}
    fun onSelectThemePalette(palette: AppThemePalette) {}
    fun onSelectThemeMode(mode: AppThemeMode) {}
    fun onSelectWildcardFolder() {}
    fun onOpenAccessibilitySettings() {}
    fun onClearFocus() {}
    fun onToggleCopyPromptOnStart(enabled: Boolean) {}
    fun onToggleGeminiSidebarOpenMode(enabled: Boolean) {}
    fun onToggleAutoMemoryCleanup(enabled: Boolean) {}
    fun onAutoMemoryCleanupThresholdChange(value: String) {}
}
