// 역할: 자동화 실패 시점의 접근성 창·핵심 노드 스냅샷을 즉시 추출하고, 앱 버전 정보와 함께 JSONL 파일 및 logcat에 비동기 기록하는 안드로이드 진단 로거입니다.
package com.example.gemgemgen.automation.android

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.example.gemgemgen.automation.domain.AutomationFailureLogEntry
import com.example.gemgemgen.automation.domain.AutomationFailureLogFileStore
import com.example.gemgemgen.automation.domain.AutomationFailureLogSanitizer
import com.example.gemgemgen.automation.domain.AutomationFailureNodeSummary
import com.example.gemgemgen.automation.domain.AutomationFailureWindowSummary
import com.example.gemgemgen.core.AppDefaults
import java.io.File
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal class AndroidAutomationFailureLogger(
    private val context: Context,
    private val scope: CoroutineScope,
    private val store: AutomationFailureLogFileStore = AutomationFailureLogFileStore(
        file = File(context.filesDir, AutomationFailureLogFileStore.LOG_FILE_NAME)
    )
) {
    fun recordFailure(
        category: String,
        step: String?,
        message: String,
        activePackage: String?,
        roots: List<AccessibilityNodeInfo>
    ) {
        val entry = runCatching {
            val windows = captureWindowSummaries(roots)
            val sanitizedMessage = AutomationFailureLogSanitizer.sanitizeText(
                raw = message,
                maxLength = AutomationFailureLogSanitizer.DEFAULT_MAX_MESSAGE_LENGTH
            ) ?: message.take(AutomationFailureLogSanitizer.DEFAULT_MAX_MESSAGE_LENGTH)
            val sanitizedStep = AutomationFailureLogSanitizer.sanitizeText(
                raw = step,
                maxLength = MAX_STEP_LENGTH
            )
            Log.w(
                LOG_TAG,
                "[$category] step=${sanitizedStep ?: "-"} pkg=${activePackage ?: "-"} msg=$sanitizedMessage (windows=${windows.size})"
            )
            AutomationFailureLogEntry(
                timestampIso = OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString(),
                category = category,
                step = sanitizedStep,
                message = sanitizedMessage,
                deviceModel = Build.MODEL,
                androidRelease = Build.VERSION.RELEASE,
                appVersions = resolveAppVersions(),
                activePackage = activePackage,
                windows = windows
            )
        }.getOrNull() ?: return

        scope.launch(Dispatchers.IO) {
            runCatching {
                store.append(entry)
            }
        }
    }

    private fun captureWindowSummaries(
        roots: List<AccessibilityNodeInfo>
    ): List<AutomationFailureWindowSummary> {
        return roots.take(MAX_WINDOWS).map { root ->
            val pkg = root.packageName?.toString()
            var nodeCount = 0
            val capturedNodes = mutableListOf<AutomationFailureNodeSummary>()

            val iterator = AccessibilityNodeTraversal.lazyTraverse(
                root = root,
                packageFilter = null
            ).iterator()

            while (iterator.hasNext() && nodeCount < MAX_TRAVERSE_PER_WINDOW) {
                val node = iterator.next()
                nodeCount += 1

                if (capturedNodes.size >= MAX_NODES_PER_WINDOW) {
                    continue
                }

                val id = node.viewIdResourceName?.takeIf { it.isNotBlank() }
                val isEditable = node.isEditable
                val text = if (isEditable) {
                    AutomationFailureLogSanitizer.sanitizeEditableText(node.text, node.hintText)
                } else {
                    AutomationFailureLogSanitizer.sanitizeText(node.text)
                }
                val desc = AutomationFailureLogSanitizer.sanitizeText(node.contentDescription)
                val clickable = node.isClickable
                val scrollable = node.isScrollable

                val isMeaningful = id != null || text != null || desc != null ||
                    clickable || isEditable || scrollable
                if (!isMeaningful) {
                    continue
                }

                val cls = node.className?.toString()
                    ?.substringAfterLast('.')
                    ?.ifBlank { "Node" }
                    ?: "Node"
                val flags = AutomationFailureLogSanitizer.formatFlags(
                    clickable = clickable,
                    editable = isEditable,
                    focused = node.isFocused,
                    enabled = node.isEnabled,
                    scrollable = scrollable,
                    checkable = node.isCheckable
                )
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val bounds = if (rect.isEmpty) {
                    null
                } else {
                    "[${rect.left},${rect.top}][${rect.right},${rect.bottom}]"
                }

                capturedNodes.add(
                    AutomationFailureNodeSummary(
                        cls = cls,
                        id = id,
                        text = text,
                        desc = desc,
                        flags = flags,
                        bounds = bounds
                    )
                )
            }

            AutomationFailureWindowSummary(
                pkg = pkg,
                nodeCount = nodeCount,
                nodes = capturedNodes
            )
        }
    }

    private fun resolveAppVersions(): Map<String, String> {
        val packages = mapOf(
            "bard" to AppDefaults.GEMINI_PACKAGE_NAME,
            "gsa" to AppDefaults.GOOGLE_QUICK_SEARCH_BOX_PACKAGE_NAME,
            "gemgemgen" to context.packageName
        )
        val result = linkedMapOf<String, String>()
        val pm = context.packageManager
        for ((key, pkg) in packages) {
            val versionName = runCatching {
                pm.getPackageInfo(pkg, 0).versionName
            }.getOrNull()
            if (!versionName.isNullOrBlank()) {
                result[key] = versionName
            }
        }
        return result
    }

    companion object {
        const val LOG_TAG = "GemGemGenFailureLog"
        private const val MAX_WINDOWS = 4
        private const val MAX_TRAVERSE_PER_WINDOW = 300
        private const val MAX_NODES_PER_WINDOW = 60
        private const val MAX_STEP_LENGTH = 120
    }
}
