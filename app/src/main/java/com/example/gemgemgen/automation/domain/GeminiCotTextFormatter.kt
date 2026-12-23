// 역할: Gemini 모바일 앱 '사고 단계' 바텀시트에서 스크롤하며 수집한 텍스트 스냅샷을 중복 없이 병합하고 모델 표기·상태 잡음을 제거해 단계별 CoT 텍스트로 정제합니다.
package com.example.gemgemgen.automation.domain

data class GeminiCotStep(
    val title: String,
    val body: String
)

data class FormattedGeminiCot(
    val formattedText: String,
    val stepCount: Int
)

object GeminiCotTextFormatter {
    private val HEADER_LABELS = setOf(
        "사고 단계",
        "생각 과정",
        "thinking",
        "thought process"
    )

    private val KOREAN_TERMINAL_REGEX = Regex("^.{1,40}(사용됨|사용함)$")

    private val KOREAN_STATUS_NOISE_REGEX = Regex(
        "^.{0,40}(모델로\\s*이미지\\s*생성\\s*중|이미지\\s*생성\\s*중).*$"
    )

    private val ENGLISH_TERMINAL_REGEX = Regex(
        "^(used\\s+.+|.+\\s+used)\\.?$",
        RegexOption.IGNORE_CASE
    )

    private val ENGLISH_STATUS_NOISE_REGEX = Regex(
        "^generating\\s+image.*$",
        RegexOption.IGNORE_CASE
    )

    private val MODEL_HINT_REGEX = Regex(
        "(모델|model|nano\\s*banana|gemini|헬륨|helium|hydrogen|flash|pro)",
        RegexOption.IGNORE_CASE
    )

    fun mergeScrollSnapshots(snapshots: List<List<String>>): List<String> {
        val merged = mutableListOf<String>()
        for (rawSnapshot in snapshots) {
            val next = rawSnapshot.map { it.trim() }.filter { it.isNotEmpty() }
            if (next.isEmpty()) continue
            if (merged.isEmpty()) {
                merged.addAll(next)
                continue
            }

            val overlap = findMaxOverlap(merged, next)
            if (overlap > 0) {
                merged.addAll(next.subList(overlap, next.size))
            } else if (!containsRecentSublist(merged, next)) {
                merged.addAll(next)
            }
        }
        return merged
    }

    fun isTerminalFooterLine(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.endsWith("모델 사용됨") || trimmed.endsWith("모델 사용함")) return true
        if (trimmed.length <= 45 &&
            KOREAN_TERMINAL_REGEX.matches(trimmed) &&
            MODEL_HINT_REGEX.containsMatchIn(trimmed)
        ) {
            return true
        }
        if (trimmed.length <= 60 &&
            ENGLISH_TERMINAL_REGEX.matches(trimmed) &&
            MODEL_HINT_REGEX.containsMatchIn(trimmed)
        ) {
            return true
        }
        return false
    }

    fun isNoiseLine(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.lowercase() in HEADER_LABELS) return true
        if (isTerminalFooterLine(trimmed)) return true
        if (KOREAN_STATUS_NOISE_REGEX.matches(trimmed)) return true
        if (ENGLISH_STATUS_NOISE_REGEX.matches(trimmed)) return true
        return false
    }

    fun parseSteps(rawItems: List<String>): List<GeminiCotStep> {
        val cleaned = rawItems.map { it.trim() }.filter { !isNoiseLine(it) }
        if (cleaned.isEmpty()) return emptyList()
        if (cleaned.size == 1) {
            return listOf(GeminiCotStep(title = "", body = cleaned[0]))
        }

        val steps = mutableListOf<GeminiCotStep>()
        var i = 0
        while (i < cleaned.size) {
            if (i + 1 < cleaned.size && looksLikeTitle(cleaned[i], cleaned[i + 1])) {
                val title = cleaned[i]
                val body = cleanStepBody(title, cleaned[i + 1])
                steps.add(GeminiCotStep(title = title, body = body))
                i += 2
            } else {
                steps.add(GeminiCotStep(title = "", body = cleaned[i]))
                i += 1
            }
        }
        return steps
    }

    fun formatSteps(steps: List<GeminiCotStep>): String {
        return steps.mapNotNull { step ->
            val title = step.title.trim()
            val body = cleanStepBody(title, step.body)
            when {
                title.isNotEmpty() && body.isNotEmpty() -> "**$title**\n$body"
                title.isNotEmpty() -> "**$title**"
                body.isNotEmpty() -> body
                else -> null
            }
        }.joinToString("\n\n")
    }

    fun formatFromScrollSnapshots(snapshots: List<List<String>>): FormattedGeminiCot {
        val merged = mergeScrollSnapshots(snapshots)
        val steps = parseSteps(merged)
        val formattedText = formatSteps(steps)
        return FormattedGeminiCot(
            formattedText = formattedText,
            stepCount = steps.size
        )
    }

    private fun looksLikeTitle(candidate: String, next: String): Boolean {
        return !candidate.contains('\n') &&
            candidate.length <= 120 &&
            !candidate.endsWith(".") &&
            !candidate.endsWith("다.") &&
            !candidate.endsWith("요.") &&
            (next.length >= candidate.length || next.contains('.') || next.contains('\n'))
    }

    private fun cleanStepBody(title: String, body: String): String {
        val cleanTitle = title.trim()
        val cleanBody = body.trim()
        if (cleanTitle.isEmpty()) return cleanBody
        if (cleanBody == cleanTitle) return ""
        if (cleanBody.startsWith("$cleanTitle\n")) {
            return cleanBody.removePrefix("$cleanTitle\n").trimStart()
        }
        return cleanBody
    }

    private fun findMaxOverlap(merged: List<String>, next: List<String>): Int {
        val maxPossible = minOf(merged.size, next.size)
        for (k in maxPossible downTo 1) {
            if (merged.subList(merged.size - k, merged.size) == next.subList(0, k)) {
                return k
            }
        }
        return 0
    }

    private fun containsRecentSublist(merged: List<String>, next: List<String>): Boolean {
        if (next.size > merged.size) return false
        val windowStart = (merged.size - (next.size + 4)).coerceAtLeast(0)
        val maxStart = merged.size - next.size
        for (start in windowStart..maxStart) {
            if (merged.subList(start, start + next.size) == next) {
                return true
            }
        }
        return false
    }
}
