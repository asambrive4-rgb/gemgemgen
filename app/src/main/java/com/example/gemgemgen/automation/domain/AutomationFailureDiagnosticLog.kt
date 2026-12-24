// 역할: 자동화 실패 진단 로그의 직렬화 모델, 민감 텍스트(프롬프트·이메일) 마스킹 규칙 및 최대 건수 제한 JSONL 순환 파일 저장소를 제공합니다.
package com.example.gemgemgen.automation.domain

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class AutomationFailureNodeSummary(
    val cls: String,
    val id: String? = null,
    val text: String? = null,
    val desc: String? = null,
    val flags: String = "",
    val bounds: String? = null
)

@Serializable
data class AutomationFailureWindowSummary(
    val pkg: String? = null,
    val nodeCount: Int = 0,
    val nodes: List<AutomationFailureNodeSummary> = emptyList()
)

@Serializable
data class AutomationFailureLogEntry(
    val timestampIso: String,
    val category: String,
    val step: String? = null,
    val message: String,
    val deviceModel: String? = null,
    val androidRelease: String? = null,
    val appVersions: Map<String, String> = emptyMap(),
    val activePackage: String? = null,
    val windows: List<AutomationFailureWindowSummary> = emptyList()
)

object AutomationFailureLogSanitizer {
    const val DEFAULT_MAX_TEXT_LENGTH = 80
    const val DEFAULT_MAX_MESSAGE_LENGTH = 240

    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val EMAIL_REGEX = Regex("""([A-Za-z0-9._%+-]+)@([A-Za-z0-9.-]+\.[A-Za-z]{2,})""")

    fun sanitizeEditableText(text: CharSequence?, hint: CharSequence?): String {
        if (text == null || text.isBlank()) {
            return "<empty>"
        }
        if (hint != null && text.toString() == hint.toString()) {
            return "<equals_hint>"
        }
        return "<editable len=${text.length}>"
    }

    fun sanitizeText(
        raw: CharSequence?,
        maxLength: Int = DEFAULT_MAX_TEXT_LENGTH
    ): String? {
        if (raw == null || raw.isBlank()) {
            return null
        }
        val normalized = raw.toString()
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        if (normalized.isEmpty()) {
            return null
        }
        val masked = EMAIL_REGEX.replace(normalized) { match ->
            val local = match.groupValues[1]
            val domain = match.groupValues[2]
            val prefixLength = if (local.length <= 2) 1 else 2
            "${local.take(prefixLength)}***@$domain"
        }
        val safeMax = maxLength.coerceAtLeast(1)
        return if (masked.length > safeMax) {
            masked.take(safeMax) + "…"
        } else {
            masked
        }
    }

    fun formatFlags(
        clickable: Boolean,
        editable: Boolean,
        focused: Boolean,
        enabled: Boolean,
        scrollable: Boolean,
        checkable: Boolean
    ): String {
        val flags = ArrayList<String>(6)
        if (clickable) flags.add("CLK")
        if (editable) flags.add("EDT")
        if (focused) flags.add("FOC")
        if (!enabled) flags.add("DIS")
        if (scrollable) flags.add("SCR")
        if (checkable) flags.add("CHK")
        return flags.joinToString(",")
    }
}

class AutomationFailureLogFileStore(
    private val file: File,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private val json = Json {
        encodeDefaults = false
        ignoreUnknownKeys = true
    }
    private val lock = Any()

    fun append(entry: AutomationFailureLogEntry) {
        val limit = maxEntries.coerceAtLeast(1)
        synchronized(lock) {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val existingLines = if (file.exists()) {
                file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
            } else {
                emptyList()
            }
            val encoded = json.encodeToString(entry)
            val retainedLines = (existingLines + encoded).takeLast(limit)
            val content = retainedLines.joinToString(separator = "\n", postfix = "\n")
            val tmpFile = File(parent, "${file.name}.tmp")
            tmpFile.writeText(content, Charsets.UTF_8)
            val renamed = tmpFile.renameTo(file)
            if (!renamed) {
                file.writeText(content, Charsets.UTF_8)
                tmpFile.delete()
            }
        }
    }

    fun readAll(): List<AutomationFailureLogEntry> {
        synchronized(lock) {
            if (!file.exists()) {
                return emptyList()
            }
            return file.readLines(Charsets.UTF_8)
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    runCatching {
                        json.decodeFromString<AutomationFailureLogEntry>(line)
                    }.getOrNull()
                }
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 30
        const val LOG_FILE_NAME = "automation_failure_logs.jsonl"
    }
}
