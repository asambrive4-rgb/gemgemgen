// 역할: 프롬프트 상단·하단 인스트럭션 문구에서 특정 텍스트를 검색·미리보기 생성 및 일괄 치환하는 순수 도메인 함수를 제공합니다.
package com.example.gemgemgen.automation.domain

enum class PromptInstructionTarget(
    val id: String,
    val label: String
) {
    TOP("instruction_top", "상단 삽입 문구"),
    BOTTOM("instruction_bottom", "하단 삽입 문구")
}

data class PromptInstructionMatch(
    val target: PromptInstructionTarget,
    val occurrenceCount: Int,
    val preview: String
)

fun PromptInstructionConfig.findMatches(
    searchText: String,
    ignoreCase: Boolean = false
): List<PromptInstructionMatch> {
    if (searchText.isEmpty()) return emptyList()
    return buildList {
        val topCount = countTextOccurrences(topInstruction, searchText, ignoreCase = ignoreCase)
        if (topCount > 0) {
            add(
                PromptInstructionMatch(
                    target = PromptInstructionTarget.TOP,
                    occurrenceCount = topCount,
                    preview = generateTextPreview(topInstruction, searchText, ignoreCase = ignoreCase)
                )
            )
        }
        val bottom = bottomInstruction.orEmpty()
        val bottomCount = countTextOccurrences(bottom, searchText, ignoreCase = ignoreCase)
        if (bottomCount > 0) {
            add(
                PromptInstructionMatch(
                    target = PromptInstructionTarget.BOTTOM,
                    occurrenceCount = bottomCount,
                    preview = generateTextPreview(bottom, searchText, ignoreCase = ignoreCase)
                )
            )
        }
    }
}

fun PromptInstructionConfig.replaceContent(
    searchText: String,
    replacementText: String,
    ignoreCase: Boolean = false
): Pair<PromptInstructionConfig, Int> {
    if (searchText.isEmpty() || searchText == replacementText) {
        return Pair(this, 0)
    }

    var changedCount = 0
    val updatedTop = if (topInstruction.contains(searchText, ignoreCase = ignoreCase)) {
        val replaced = topInstruction.replace(searchText, replacementText, ignoreCase = ignoreCase)
        if (replaced != topInstruction) {
            changedCount++
            replaced
        } else {
            topInstruction
        }
    } else {
        topInstruction
    }

    val originalBottom = bottomInstruction
    val bottomSource = originalBottom.orEmpty()
    val updatedBottom = if (bottomSource.contains(searchText, ignoreCase = ignoreCase)) {
        val replaced = bottomSource
            .replace(searchText, replacementText, ignoreCase = ignoreCase)
            .ifBlank { null }
        if (replaced != originalBottom) {
            changedCount++
            replaced
        } else {
            originalBottom
        }
    } else {
        originalBottom
    }

    if (changedCount == 0) {
        return Pair(this, 0)
    }

    return Pair(
        PromptInstructionConfig(
            topInstruction = updatedTop,
            bottomInstruction = updatedBottom
        ),
        changedCount
    )
}
