// 역할: 동일 서명 앱(PromptArchive)의 상용구·인스트럭션 찾아 바꾸기 요청만 제한적으로 처리하는 Android ContentProvider입니다.
package com.example.gemgemgen.automation.android

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.example.gemgemgen.GemgemgenApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

class ArchiveTextBridgeProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = context?.applicationContext as? GemgemgenApplication
            ?: return errorBundle("gemgemgen 앱 저장소를 초기화하지 못했습니다.")

        val container = app.appContainer
        val handler = ArchiveTextBridgeHandler(
            loadSnippets = { container.promptSnippetRepository.loadAsyncOrThrow() },
            replaceSnippets = { searchText, replacementText ->
                container.promptSnippetRepository.replaceContentAtomically(
                    searchText = searchText,
                    replacementText = replacementText,
                    ignoreCase = false
                )
            },
            loadInstructionConfig = { container.automationSettingsStore.readPromptInstructionConfigOrThrow() },
            replaceInstructionConfig = { searchText, replacementText ->
                container.automationSettingsStore.replaceInstructionText(
                    searchText = searchText,
                    replacementText = replacementText,
                    ignoreCase = false
                )
            }
        )

        val searchText = extras?.getString(ArchiveTextBridgeContract.EXTRA_SEARCH_TEXT).orEmpty()
        val replacementText = extras?.getString(ArchiveTextBridgeContract.EXTRA_REPLACEMENT_TEXT).orEmpty()

        return when (method) {
            ArchiveTextBridgeContract.METHOD_FIND -> {
                val outcome = runBlocking(Dispatchers.IO) { handler.find(searchText) }
                when (outcome) {
                    is ArchiveTextBridgeHandler.FindOutcome.Success -> Bundle().apply {
                        putBoolean(ArchiveTextBridgeContract.EXTRA_OK, true)
                        putInt(ArchiveTextBridgeContract.EXTRA_SNIPPET_MATCH_COUNT, outcome.snippetMatchCount)
                        putInt(ArchiveTextBridgeContract.EXTRA_INSTRUCTION_MATCH_COUNT, outcome.instructionMatchCount)
                        putString(ArchiveTextBridgeContract.EXTRA_MATCHES_JSON, outcome.matchesJson)
                    }
                    is ArchiveTextBridgeHandler.FindOutcome.Failure -> errorBundle(outcome.message)
                }
            }
            ArchiveTextBridgeContract.METHOD_REPLACE -> {
                val outcome = runBlocking(Dispatchers.IO) { handler.replace(searchText, replacementText) }
                when (outcome) {
                    is ArchiveTextBridgeHandler.ReplaceOutcome.Success -> Bundle().apply {
                        putBoolean(ArchiveTextBridgeContract.EXTRA_OK, true)
                        putInt(ArchiveTextBridgeContract.EXTRA_SNIPPET_CHANGED_COUNT, outcome.snippetChangedCount)
                        putInt(ArchiveTextBridgeContract.EXTRA_INSTRUCTION_CHANGED_COUNT, outcome.instructionChangedCount)
                    }
                    is ArchiveTextBridgeHandler.ReplaceOutcome.Failure -> Bundle().apply {
                        putBoolean(ArchiveTextBridgeContract.EXTRA_OK, false)
                        putString(ArchiveTextBridgeContract.EXTRA_ERROR_MESSAGE, outcome.message)
                        putInt(ArchiveTextBridgeContract.EXTRA_SNIPPET_CHANGED_COUNT, outcome.partialSnippetChangedCount)
                        putInt(ArchiveTextBridgeContract.EXTRA_INSTRUCTION_CHANGED_COUNT, outcome.partialInstructionChangedCount)
                    }
                }
            }
            else -> errorBundle("지원하지 않는 요청입니다.")
        }
    }

    private fun errorBundle(message: String): Bundle = Bundle().apply {
        putBoolean(ArchiveTextBridgeContract.EXTRA_OK, false)
        putString(ArchiveTextBridgeContract.EXTRA_ERROR_MESSAGE, message)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("지원하지 않는 작업입니다.")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("지원하지 않는 작업입니다.")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = throw UnsupportedOperationException("지원하지 않는 작업입니다.")
}
