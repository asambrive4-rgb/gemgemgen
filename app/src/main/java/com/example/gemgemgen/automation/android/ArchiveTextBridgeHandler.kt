// 역할: PromptArchive와의 상용구·인스트럭션 찾아 바꾸기 연동 요청을 검증·실행하고 JSON 응답으로 직렬화하는 브릿지 핸들러입니다.
package com.example.gemgemgen.automation.android

import com.example.gemgemgen.automation.domain.PromptInstructionConfig
import com.example.gemgemgen.automation.domain.PromptSnippet
import com.example.gemgemgen.automation.domain.findMatches
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object ArchiveTextBridgeContract {
    const val AUTHORITY = "com.example.gemgemgen.archivebridge"
    const val PERMISSION = "com.example.gemgemgen.permission.ARCHIVE_TEXT_BRIDGE"
    const val METHOD_FIND = "find_text"
    const val METHOD_REPLACE = "replace_text"

    const val EXTRA_SEARCH_TEXT = "search_text"
    const val EXTRA_REPLACEMENT_TEXT = "replacement_text"
    const val EXTRA_OK = "ok"
    const val EXTRA_ERROR_MESSAGE = "error_message"
    const val EXTRA_SNIPPET_MATCH_COUNT = "snippet_match_count"
    const val EXTRA_INSTRUCTION_MATCH_COUNT = "instruction_match_count"
    const val EXTRA_MATCHES_JSON = "matches_json"
    const val EXTRA_SNIPPET_CHANGED_COUNT = "snippet_changed_count"
    const val EXTRA_INSTRUCTION_CHANGED_COUNT = "instruction_changed_count"

    const val KIND_SNIPPET = "SNIPPET"
    const val KIND_INSTRUCTION = "INSTRUCTION"
}

@Serializable
internal data class BridgeTextMatchDto(
    val kind: String,
    val id: String,
    val title: String,
    val category: String = "",
    val occurrenceCount: Int,
    val preview: String
)

private val bridgeJson = Json {
    encodeDefaults = true
}

internal class ArchiveTextBridgeHandler(
    private val loadSnippets: suspend () -> List<PromptSnippet>,
    private val replaceSnippets: suspend (searchText: String, replacementText: String) -> Int,
    private val loadInstructionConfig: suspend () -> PromptInstructionConfig,
    private val replaceInstructionConfig: suspend (searchText: String, replacementText: String) -> Int
) {
    sealed interface FindOutcome {
        data class Success(
            val snippetMatchCount: Int,
            val instructionMatchCount: Int,
            val matchesJson: String
        ) : FindOutcome

        data class Failure(val message: String) : FindOutcome
    }

    sealed interface ReplaceOutcome {
        data class Success(
            val snippetChangedCount: Int,
            val instructionChangedCount: Int
        ) : ReplaceOutcome

        data class Failure(
            val message: String,
            val partialSnippetChangedCount: Int = 0,
            val partialInstructionChangedCount: Int = 0
        ) : ReplaceOutcome
    }

    suspend fun find(searchText: String): FindOutcome {
        if (searchText.isEmpty()) {
            return FindOutcome.Failure("찾을 내용을 입력하세요.")
        }
        return try {
            val snippetMatches = loadSnippets().findMatches(searchText, ignoreCase = false)
            val instructionMatches = loadInstructionConfig().findMatches(searchText, ignoreCase = false)

            val payload = buildList {
                snippetMatches.forEach { match ->
                    add(
                        BridgeTextMatchDto(
                            kind = ArchiveTextBridgeContract.KIND_SNIPPET,
                            id = match.snippet.id,
                            title = match.snippet.shortcut,
                            category = match.snippet.category,
                            occurrenceCount = match.occurrenceCount,
                            preview = match.preview
                        )
                    )
                }
                instructionMatches.forEach { match ->
                    add(
                        BridgeTextMatchDto(
                            kind = ArchiveTextBridgeContract.KIND_INSTRUCTION,
                            id = match.target.id,
                            title = match.target.label,
                            category = "인스트럭션",
                            occurrenceCount = match.occurrenceCount,
                            preview = match.preview
                        )
                    )
                }
            }

            FindOutcome.Success(
                snippetMatchCount = snippetMatches.size,
                instructionMatchCount = instructionMatches.size,
                matchesJson = bridgeJson.encodeToString(payload)
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            FindOutcome.Failure(error.message ?: "gemgemgen 상용구·인스트럭션 조회에 실패했습니다.")
        }
    }

    suspend fun replace(searchText: String, replacementText: String): ReplaceOutcome {
        if (searchText.isEmpty()) {
            return ReplaceOutcome.Failure("찾을 내용을 입력하세요.")
        }
        if (searchText == replacementText) {
            return ReplaceOutcome.Failure("찾을 내용과 바꿀 내용이 같습니다.")
        }

        val snippetChangedCount = try {
            replaceSnippets(searchText, replacementText)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return ReplaceOutcome.Failure(
                message = error.message ?: "gemgemgen 상용구 변경에 실패했습니다."
            )
        }

        val instructionChangedCount = try {
            replaceInstructionConfig(searchText, replacementText)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return ReplaceOutcome.Failure(
                message = error.message ?: "gemgemgen 인스트럭션 변경에 실패했습니다.",
                partialSnippetChangedCount = snippetChangedCount
            )
        }

        return ReplaceOutcome.Success(
            snippetChangedCount = snippetChangedCount,
            instructionChangedCount = instructionChangedCount
        )
    }
}
