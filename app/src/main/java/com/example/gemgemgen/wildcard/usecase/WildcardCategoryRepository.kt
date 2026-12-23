// 역할: 와일드카드 카테고리 목록과 파일별 카테고리 매핑을 영구 저장하고 실시간 변경 Flow를 제공하는 저장소 인터페이스입니다.
package com.example.gemgemgen.wildcard.usecase

import com.example.gemgemgen.wildcard.domain.WildcardCategoryState
import kotlinx.coroutines.flow.Flow

interface WildcardCategoryRepository {
    fun observeCategoryState(): Flow<WildcardCategoryState>
    suspend fun saveCategoryState(state: WildcardCategoryState)
}
