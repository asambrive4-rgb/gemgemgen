// 역할: 프롬프트 상용구·카테고리 CRUD, 일괄 치환 및 와일드카드·상용구 자동완성 후보 갱신을 전담하는 코디네이터입니다.
package com.example.gemgemgen.automation.ui

import com.example.gemgemgen.automation.domain.PromptExperimentPolicy
import com.example.gemgemgen.automation.domain.PromptSnippet
import com.example.gemgemgen.automation.domain.WildcardTokenAutocomplete
import com.example.gemgemgen.automation.domain.replaceContent
import com.example.gemgemgen.automation.usecase.PromptSnippetRepository
import com.example.gemgemgen.core.AppDispatchers
import com.example.gemgemgen.wildcard.usecase.WildcardFileRepository
import com.example.gemgemgen.wildcard.usecase.WildcardLinkedFilesRepository
import com.example.gemgemgen.wildcard.usecase.loadWildcardSets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class PromptSnippetCoordinator(
    private val scope: CoroutineScope,
    private val dispatchers: AppDispatchers,
    private val uiState: MutableStateFlow<AutomationUiState>,
    private val promptEditor: PromptEditorCoordinator,
    private val wildcardFileRepository: WildcardFileRepository?,
    private val promptSnippetRepository: PromptSnippetRepository?,
    private val wildcardLinkedFilesRepository: WildcardLinkedFilesRepository?
) {
    private val snippetMutex = Mutex()

    internal data class SnippetCatalogSnapshot(
        val candidates: List<WildcardTokenAutocomplete.Candidate>,
        val snippets: List<PromptSnippet>,
        val categories: List<String>
    )

    /** 와일드카드 폴더, 상용구 및 카테고리 목록으로 추천 후보를 다시 읽는다. */
    fun refreshAutocompleteCandidates() {
        scope.launch {
            val catalog = withContext(dispatchers.io) {
                loadSortedCandidatesAndSnippets()
            }
            promptEditor.updateAutocompleteCandidates(catalog.candidates)
            uiState.update { state ->
                state.copy(
                    promptSnippets = catalog.snippets,
                    promptSnippetCategories = catalog.categories
                )
            }
        }
    }

    fun showPromptSnippetDialog() {
        uiState.update {
            it.copy(
                showPromptSnippetDialog = true,
                initialEditingSnippetId = null
            )
        }
    }

    fun dismissPromptSnippetDialog() {
        uiState.update {
            it.copy(
                showPromptSnippetDialog = false,
                initialEditingSnippetId = null
            )
        }
    }

    fun onEditSuggestionCandidate(candidate: WildcardTokenAutocomplete.Candidate) {
        if (candidate.type != WildcardTokenAutocomplete.Candidate.Type.SNIPPET) return
        val matchedSnippet = uiState.value.promptSnippets.firstOrNull {
            it.shortcut.trim().equals(candidate.name.trim(), ignoreCase = true)
        } ?: return
        uiState.update {
            it.copy(
                showPromptSnippetDialog = true,
                initialEditingSnippetId = matchedSnippet.id
            )
        }
    }

    fun addPromptSnippet(
        shortcut: String,
        additionalShortcuts: List<String>,
        content: String,
        category: String
    ) {
        mutateSnippets {
            val trimmedCategory = category.trim()
            val cleanedShortcut = shortcut.trim()
            val cleanedAdditional = additionalShortcuts
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(cleanedShortcut, ignoreCase = true) }
                .distinctBy { it.lowercase() }
            val current = promptSnippetRepository?.load().orEmpty().toMutableList()
            current.removeAll { it.shortcut.equals(cleanedShortcut, ignoreCase = true) }
            current.add(
                PromptSnippet(
                    shortcut = cleanedShortcut,
                    additionalShortcuts = cleanedAdditional,
                    content = content.trim(),
                    category = trimmedCategory
                )
            )
            promptSnippetRepository?.save(current)
            if (trimmedCategory.isNotEmpty()) {
                val categories = promptSnippetRepository?.loadCategories().orEmpty().toMutableList()
                if (categories.none { it.equals(trimmedCategory, ignoreCase = true) }) {
                    categories.add(trimmedCategory)
                    promptSnippetRepository?.saveCategories(categories)
                }
            }
        }
    }

    fun deletePromptSnippet(id: String) {
        mutateSnippets {
            val current = promptSnippetRepository?.load().orEmpty().toMutableList()
            current.removeAll { it.id == id }
            promptSnippetRepository?.save(current)
        }
    }

    fun updatePromptSnippet(
        id: String,
        shortcut: String,
        additionalShortcuts: List<String>,
        content: String,
        category: String
    ) {
        mutateSnippets {
            val trimmedCategory = category.trim()
            val cleanedShortcut = shortcut.trim()
            val cleanedAdditional = additionalShortcuts
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(cleanedShortcut, ignoreCase = true) }
                .distinctBy { it.lowercase() }
            val current = promptSnippetRepository?.load().orEmpty().toMutableList()
            val index = current.indexOfFirst { it.id == id }
            if (index != -1) {
                current[index] = current[index].copy(
                    shortcut = cleanedShortcut,
                    additionalShortcuts = cleanedAdditional,
                    content = content.trim(),
                    category = trimmedCategory
                )
                promptSnippetRepository?.save(current)
            }
            if (trimmedCategory.isNotEmpty()) {
                val categories = promptSnippetRepository?.loadCategories().orEmpty().toMutableList()
                if (categories.none { it.equals(trimmedCategory, ignoreCase = true) }) {
                    categories.add(trimmedCategory)
                    promptSnippetRepository?.saveCategories(categories)
                }
            }
        }
    }

    fun batchReplacePromptSnippets(searchText: String, replacementText: String) {
        mutateSnippets {
            val current = promptSnippetRepository?.load().orEmpty()
            val (updated, changedCount) = current.replaceContent(searchText, replacementText)
            if (changedCount > 0) {
                promptSnippetRepository?.save(updated)
            }
        }
    }

    fun addPromptSnippetCategory(category: String) {
        val trimmed = category.trim()
        if (trimmed.isEmpty()) return
        mutateSnippets {
            val current = promptSnippetRepository?.loadCategories().orEmpty().toMutableList()
            if (current.none { it.equals(trimmed, ignoreCase = true) }) {
                current.add(trimmed)
                promptSnippetRepository?.saveCategories(current)
            }
        }
    }

    fun renamePromptSnippetCategory(oldCategory: String, newCategory: String) {
        val oldTrimmed = oldCategory.trim()
        val newTrimmed = newCategory.trim()
        if (oldTrimmed.isEmpty() || newTrimmed.isEmpty()) return
        mutateSnippets {
            val currentCategories = promptSnippetRepository?.loadCategories().orEmpty().toMutableList()
            val index = currentCategories.indexOfFirst { it.equals(oldTrimmed, ignoreCase = true) }
            if (index != -1) {
                val duplicateIndex = currentCategories.indexOfFirst {
                    it.equals(newTrimmed, ignoreCase = true)
                }
                if (duplicateIndex != -1 && duplicateIndex != index) {
                    currentCategories.removeAt(index)
                } else {
                    currentCategories[index] = newTrimmed
                }
                promptSnippetRepository?.saveCategories(currentCategories)
            }

            val currentSnippets = promptSnippetRepository?.load().orEmpty()
            var changed = false
            val updatedSnippets = currentSnippets.map { snippet ->
                if (snippet.category.trim().equals(oldTrimmed, ignoreCase = true)) {
                    changed = true
                    snippet.copy(category = newTrimmed)
                } else {
                    snippet
                }
            }
            if (changed) {
                promptSnippetRepository?.save(updatedSnippets)
            }
        }
    }

    fun deletePromptSnippetCategory(category: String) {
        val trimmed = category.trim()
        if (trimmed.isEmpty()) return
        mutateSnippets {
            val currentCategories = promptSnippetRepository?.loadCategories().orEmpty()
                .filterNot { it.equals(trimmed, ignoreCase = true) }
            promptSnippetRepository?.saveCategories(currentCategories)

            // 소속 상용구들은 삭제하지 않고 안전하게 '미분류("")' 상태로 전환
            val currentSnippets = promptSnippetRepository?.load().orEmpty()
            var changed = false
            val updatedSnippets = currentSnippets.map { snippet ->
                if (snippet.category.trim().equals(trimmed, ignoreCase = true)) {
                    changed = true
                    snippet.copy(category = "")
                } else {
                    snippet
                }
            }
            if (changed) {
                promptSnippetRepository?.save(updatedSnippets)
            }
        }
    }

    fun movePromptSnippetCategory(category: String, delta: Int) {
        val trimmed = category.trim()
        if (trimmed.isEmpty()) return
        mutateSnippets {
            val current = promptSnippetRepository?.loadCategories().orEmpty()
            val fromIndex = current.indexOfFirst { it.equals(trimmed, ignoreCase = true) }
            val updated = PromptExperimentPolicy.moveElement(current, fromIndex, delta)
            if (updated != current) {
                promptSnippetRepository?.saveCategories(updated)
            }
        }
    }

    fun reorderPromptSnippetCategories(fromIndex: Int, toIndex: Int) {
        mutateSnippets {
            val current = promptSnippetRepository?.loadCategories().orEmpty()
            val updated = PromptExperimentPolicy.moveElementTo(current, fromIndex, toIndex)
            if (updated != current) {
                promptSnippetRepository?.saveCategories(updated)
            }
        }
    }

    fun loadSortedCandidatesAndSnippets(): SnippetCatalogSnapshot {
        val wildcardCandidates = runCatching {
            WildcardTokenAutocomplete.candidatesFromFileNames(
                wildcardFileRepository?.listFiles().orEmpty().map { it.fileName }
            )
        }.getOrDefault(emptyList())
        val snippets = runCatching { promptSnippetRepository?.load().orEmpty() }.getOrDefault(emptyList())
        val storedCategories = runCatching { promptSnippetRepository?.loadCategories().orEmpty() }.getOrDefault(emptyList())
        val mergedCategories = mergeSnippetCategories(storedCategories, snippets)
        val snippetCandidates = WildcardTokenAutocomplete.candidatesFromSnippets(snippets)
        val linkedFileNames = runCatching { wildcardLinkedFilesRepository?.getLinkedFileNames().orEmpty() }.getOrDefault(emptySet())
        val linkedSets = if (linkedFileNames.isNotEmpty()) {
            runCatching { wildcardFileRepository?.loadWildcardSets(linkedFileNames).orEmpty() }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val wildcardItemCandidates = WildcardTokenAutocomplete.candidatesFromWildcardSets(linkedSets)
        val combined = (wildcardCandidates + snippetCandidates + wildcardItemCandidates).sortedWith(
            WildcardTokenAutocomplete.CANDIDATE_COMPARATOR
        )
        return SnippetCatalogSnapshot(
            candidates = combined,
            snippets = snippets,
            categories = mergedCategories
        )
    }

    private fun mergeSnippetCategories(
        storedCategories: List<String>,
        snippets: List<PromptSnippet>
    ): List<String> {
        val result = mutableListOf<String>()
        storedCategories.forEach { cat ->
            val trimmed = cat.trim()
            if (trimmed.isNotEmpty() && result.none { it.equals(trimmed, ignoreCase = true) }) {
                result.add(trimmed)
            }
        }
        snippets.forEach { snippet ->
            val trimmed = snippet.category.trim()
            if (trimmed.isNotEmpty() && result.none { it.equals(trimmed, ignoreCase = true) }) {
                result.add(trimmed)
            }
        }
        return result
    }

    private fun mutateSnippets(block: () -> Unit) {
        scope.launch {
            snippetMutex.withLock {
                withContext(dispatchers.io) {
                    block()
                }
            }
            refreshAutocompleteCandidates()
        }
    }
}
