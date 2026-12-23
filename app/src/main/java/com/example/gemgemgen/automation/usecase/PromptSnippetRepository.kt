// 역할: 프롬프트 상용구(스니펫) 목록과 독립된 카테고리 목록을 영구 저장소에 보관하고 불러오며 변경 관찰을 지원하는 저장소 인터페이스입니다.
package com.example.gemgemgen.automation.usecase

import com.example.gemgemgen.automation.domain.PromptSnippet
import kotlinx.coroutines.flow.Flow

interface PromptSnippetRepository {
    fun load(): List<PromptSnippet>
    fun save(snippets: List<PromptSnippet>)
    fun loadCategories(): List<String> = emptyList()
    fun saveCategories(categories: List<String>) {}
    fun observeSnippets(): Flow<List<PromptSnippet>>? = null
}

