// 역할: 프롬프트 실험(연금술) 모드 토글 및 실험 프리셋·항목 CRUD와 저장을 전담하는 코디네이터입니다.
package com.example.gemgemgen.automation.ui

import com.example.gemgemgen.automation.domain.PromptExperimentItem
import com.example.gemgemgen.automation.domain.PromptExperimentPolicy
import com.example.gemgemgen.automation.domain.PromptExperimentPreset
import com.example.gemgemgen.automation.usecase.PromptExperimentRepository
import com.example.gemgemgen.core.AppDispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PromptExperimentCoordinator(
    private val scope: CoroutineScope,
    private val dispatchers: AppDispatchers,
    private val uiState: MutableStateFlow<AutomationUiState>,
    private val promptEditor: PromptEditorCoordinator,
    private val promptExperimentRepository: PromptExperimentRepository?
) {
    fun toggleExperimentMode() {
        uiState.update { state ->
            val nextMode = !state.isExperimentMode
            state.copy(isExperimentMode = nextMode)
        }
    }

    fun showExperimentDialog() {
        uiState.update { it.copy(showExperimentDialog = true) }
    }

    fun dismissExperimentDialog() {
        uiState.update { it.copy(showExperimentDialog = false) }
    }

    fun selectExperimentPreset(presetId: String) {
        val presets = uiState.value.experimentPresets
        val target = presets.firstOrNull { it.id == presetId } ?: return
        uiState.update { state ->
            val keepItem = target.items.any { it.id == state.selectedExperimentItemId }
            state.copy(
                activeExperimentPresetId = target.id,
                selectedExperimentItemId = if (keepItem) state.selectedExperimentItemId else null
            )
        }
        scope.launch {
            withContext(dispatchers.io) {
                promptExperimentRepository?.saveActivePresetId(target.id)
            }
        }
    }

    fun selectExperimentItem(itemId: String?) {
        uiState.update { state ->
            val nextId = if (state.selectedExperimentItemId == itemId) null else itemId
            state.copy(selectedExperimentItemId = nextId)
        }
    }

    fun insertExperimentTag() {
        promptEditor.insertTextAtCursor(PromptExperimentPolicy.EXPERIMENT_TAG)
    }

    fun addExperimentPreset(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val newPreset = PromptExperimentPreset(name = trimmed)
        val updated = uiState.value.experimentPresets + newPreset
        uiState.update {
            it.copy(
                experimentPresets = updated,
                activeExperimentPresetId = newPreset.id,
                selectedExperimentItemId = null
            )
        }
        persistExperimentPresets(updated, activePresetId = newPreset.id)
    }

    fun updateExperimentPreset(presetId: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val updated = uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) preset.copy(name = trimmed) else preset
        }
        uiState.update { it.copy(experimentPresets = updated) }
        persistExperimentPresets(updated)
    }

    fun deleteExperimentPreset(presetId: String) {
        val current = uiState.value.experimentPresets
        val remaining = current.filterNot { it.id == presetId }
            .ifEmpty { listOf(PromptExperimentPolicy.defaultPreset()) }
        val nextActiveId = if (uiState.value.activeExperimentPresetId == presetId) {
            remaining.first().id
        } else {
            uiState.value.activeExperimentPresetId
        }
        val nextActivePreset = remaining.firstOrNull { it.id == nextActiveId } ?: remaining.first()
        val keepSelected = nextActivePreset.items.any { it.id == uiState.value.selectedExperimentItemId }
        uiState.update {
            it.copy(
                experimentPresets = remaining,
                activeExperimentPresetId = nextActivePreset.id,
                selectedExperimentItemId = if (keepSelected) it.selectedExperimentItemId else null
            )
        }
        persistExperimentPresets(remaining, activePresetId = nextActivePreset.id)
    }

    fun moveExperimentPreset(presetId: String, delta: Int) {
        val current = uiState.value.experimentPresets
        val fromIndex = current.indexOfFirst { it.id == presetId }
        val updated = PromptExperimentPolicy.moveElement(current, fromIndex, delta)
        if (updated == current) return
        uiState.update { it.copy(experimentPresets = updated) }
        persistExperimentPresets(updated)
    }

    fun reorderExperimentPresets(fromIndex: Int, toIndex: Int) {
        val current = uiState.value.experimentPresets
        val updated = PromptExperimentPolicy.moveElementTo(current, fromIndex, toIndex)
        if (updated == current) return
        uiState.update { it.copy(experimentPresets = updated) }
        persistExperimentPresets(updated)
    }

    fun resetExperimentPresetItems(presetId: String) {
        val updated = uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                if (preset.id == PromptExperimentPolicy.DEFAULT_PRESET_ID) {
                    PromptExperimentPolicy.defaultPreset()
                } else {
                    preset.copy(items = emptyList())
                }
            } else preset
        }
        uiState.update { state ->
            val clearSelected = state.activeExperimentPresetId == presetId
            state.copy(
                experimentPresets = updated,
                selectedExperimentItemId = if (clearSelected) null else state.selectedExperimentItemId
            )
        }
        persistExperimentPresets(updated)
    }

    fun addExperimentItem(presetId: String, content: String) {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return
        val newItem = PromptExperimentItem(content = trimmed)
        val updated = uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                preset.copy(items = preset.items + newItem)
            } else {
                preset
            }
        }
        uiState.update { state ->
            val nextSelected = state.selectedExperimentItemId ?: newItem.id.takeIf { state.activeExperimentPresetId == presetId }
            state.copy(
                experimentPresets = updated,
                selectedExperimentItemId = nextSelected
            )
        }
        persistExperimentPresets(updated)
    }

    fun addExperimentItemsBatch(presetId: String, contents: List<String>) {
        val validContents = contents.map { it.trim() }.filter { it.isNotEmpty() }
        if (validContents.isEmpty()) return
        val newItems = validContents.map { PromptExperimentItem(content = it) }
        val updated = uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                preset.copy(items = preset.items + newItems)
            } else {
                preset
            }
        }
        uiState.update { state ->
            val nextSelected = state.selectedExperimentItemId ?: newItems.first().id.takeIf { state.activeExperimentPresetId == presetId }
            state.copy(
                experimentPresets = updated,
                selectedExperimentItemId = nextSelected
            )
        }
        persistExperimentPresets(updated)
    }

    fun updateExperimentItem(presetId: String, itemId: String, content: String) {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return
        val updated = uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                preset.copy(
                    items = preset.items.map { item ->
                        if (item.id == itemId) item.copy(content = trimmed) else item
                    }
                )
            } else {
                preset
            }
        }
        uiState.update { it.copy(experimentPresets = updated) }
        persistExperimentPresets(updated)
    }

    fun deleteExperimentItem(presetId: String, itemId: String) {
        val updated = uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                preset.copy(items = preset.items.filterNot { it.id == itemId })
            } else {
                preset
            }
        }
        uiState.update { state ->
            state.copy(
                experimentPresets = updated,
                selectedExperimentItemId = if (state.selectedExperimentItemId == itemId) null else state.selectedExperimentItemId
            )
        }
        persistExperimentPresets(updated)
    }

    fun moveExperimentItem(presetId: String, itemId: String, delta: Int) {
        val updated = uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                val fromIndex = preset.items.indexOfFirst { it.id == itemId }
                val reordered = PromptExperimentPolicy.moveElement(preset.items, fromIndex, delta)
                preset.copy(items = reordered)
            } else {
                preset
            }
        }
        if (updated == uiState.value.experimentPresets) return
        uiState.update { it.copy(experimentPresets = updated) }
        persistExperimentPresets(updated)
    }

    fun reorderExperimentItems(presetId: String, fromIndex: Int, toIndex: Int) {
        val updated = uiState.value.experimentPresets.map { preset ->
            if (preset.id == presetId) {
                val reordered = PromptExperimentPolicy.moveElementTo(preset.items, fromIndex, toIndex)
                preset.copy(items = reordered)
            } else {
                preset
            }
        }
        if (updated == uiState.value.experimentPresets) return
        uiState.update { it.copy(experimentPresets = updated) }
        persistExperimentPresets(updated)
    }

    private fun persistExperimentPresets(
        presets: List<PromptExperimentPreset>,
        activePresetId: String? = null
    ) {
        scope.launch {
            withContext(dispatchers.io) {
                promptExperimentRepository?.savePresets(presets)
                if (activePresetId != null) {
                    promptExperimentRepository?.saveActivePresetId(activePresetId)
                }
            }
        }
    }
}
