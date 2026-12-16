// 역할: 앱 복원 시 사용할 마지막 자동화 실행 설정 스냅샷 및 작성 중 프롬프트 임시 저장(Draft) 모델과 저장소를 정의합니다.
package com.example.gemgemgen.automation.usecase

import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.automation.domain.RepeatCountParser
import com.example.gemgemgen.core.AppDefaults

data class LastRunSnapshot(
    val promptTemplate: String,
    val repeatCountText: String,
    val targetApp: AutomationTargetApp,
    val flowImageCount: Int = AppDefaults.DEFAULT_FLOW_IMAGE_COUNT
) {
    fun hasRestorablePrompt(): Boolean =
        promptTemplate.isNotBlank() || repeatCountText.isNotBlank()
}

interface LastRunSnapshotRepository {
    fun load(): LastRunSnapshot?
    fun save(snapshot: LastRunSnapshot)
    fun loadDraft(): String? = null
    fun saveDraft(draft: String) {}
    fun clearDraft() {}
}

class LastRunSnapshotStore(
    private val repository: LastRunSnapshotRepository
) {
    fun load(): LastRunSnapshot? {
        val snapshot = repository.load() ?: return null
        if (!snapshot.hasRestorablePrompt()) return null

        return snapshot.copy(
            repeatCountText = RepeatCountParser.normalizeInput(snapshot.repeatCountText)
        )
    }

    fun save(snapshot: LastRunSnapshot) {
        repository.save(
            snapshot.copy(
                repeatCountText = RepeatCountParser.normalizeInput(snapshot.repeatCountText)
            )
        )
    }

    fun loadDraft(): String? =
        repository.loadDraft()?.takeIf { it.isNotBlank() }

    fun saveDraft(draft: String) {
        if (draft.isBlank()) {
            repository.clearDraft()
        } else {
            repository.saveDraft(draft)
        }
    }

    fun clearDraft() {
        repository.clearDraft()
    }
}
