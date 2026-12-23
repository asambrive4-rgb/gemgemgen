// 역할: AI 프롬프트 분석 화면과 다이얼로그에서 발생하는 모든 사용자 인터랙션(다이나믹 프롬프트 복사, Grok 승인 코드 복사 포함)을 캡슐화한 인터페이스입니다.
package com.example.gemgemgen.analysis.ui

import com.example.gemgemgen.analysis.domain.AnalysisCategory
import com.example.gemgemgen.analysis.domain.AnalysisDirection
import com.example.gemgemgen.core.credential.domain.AnalysisModelRole
import com.example.gemgemgen.core.credential.domain.AnalysisProvider
import com.example.gemgemgen.core.credential.domain.GeminiApiKeySummary

interface AnalysisScreenActions {
    fun onSourcePromptChange(value: String) {}
    fun importSourcePromptFromAutomation() {}
    fun onCategorySelected(category: AnalysisCategory) {}
    fun clearTargetSegment() {}
    fun generate() {}
    fun generateTxt() {}
    fun cancelActiveWork() {}
    fun requestResetSession() {}
    fun confirmResetSession() {}
    fun dismissResetSession() {}
    fun onTxtCountChange(value: Int) {}
    fun toggleDirection(id: String) {}
    fun onCustomHintChange(value: String) {}
    fun showAddDirectionDialog() {}
    fun submitClarification(answer: String) {}
    fun dismissClarification() {}
    fun dismissAddDirectionDialog() {}
    fun addUserDirection(title: String, instruction: String) {}
    fun requestDeleteUserDirection(direction: AnalysisDirection) {}
    fun dismissDeleteUserDirection() {}
    fun confirmDeleteUserDirection() {}
    fun onResultFileNameChange(value: String) {}
    fun applyCandidate(index: Int) {}
    fun copyCandidate(index: Int) {}
    fun restoreOriginalPrompt() {}
    fun onNavigateToAutomation() {}
    fun copyGeneratedResults() {}
    fun copyDynamicPrompt() {}
    fun onSaveResults() {}
    fun onConfirmOverwrite() {}
    fun dismissOverwrite() {}
    fun navigateResultHistory(delta: Int) {}
    fun dismissStatusBanner() {}
    fun onRoleEngineSelected(role: AnalysisModelRole, provider: AnalysisProvider, modelId: String) {}
    fun startGrokLogin() {}
    fun cancelGrokLogin() {}
    fun requestLogoutGrok() {}
    fun dismissLogoutGrok() {}
    fun confirmLogoutGrok() {}
    fun onOpenGrokLoginUrl(url: String) {}
    fun copyGrokUserCode() {}
    fun showKeyDialog() {}
    fun dismissKeyDialog() {}
    fun onKeyLabelChange(value: String) {}
    fun onKeyValueChange(value: String) {}
    fun addApiKey() {}
    fun requestDeleteApiKey(key: GeminiApiKeySummary) {}
    fun dismissDeleteApiKey() {}
    fun confirmDeleteApiKey() {}
    fun activateApiKey(id: String) {}
    fun startEditingApiKey(key: GeminiApiKeySummary) {}
    fun onEditingKeyLabelChange(value: String) {}
    fun cancelEditingApiKey() {}
    fun updateApiKeyLabel() {}
    fun onClearFocus() {}
}
