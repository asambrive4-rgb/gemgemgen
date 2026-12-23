// 역할: 분석·생성 API 전송 전 원문 상단의 System Instruction 헤더를 자동 분리하고, 응답의 텍스트 오프셋을 원문 기준으로 안전하게 복원합니다.
package com.example.gemgemgen.analysis.domain

import com.example.gemgemgen.automation.domain.SystemInstructionPrompt

data class StrippedSourcePrompt(
    /** AI API에 전송할 실제 이미지 프롬프트 본문 (분리 대상이 없으면 원문 그대로) */
    val body: String,
    /** 원문(source)에서 body가 시작하는 문자 인덱스 (분리 대상이 없으면 0) */
    val bodyStartOffset: Int,
    /** 분리된 System Instruction 헤더 구간 (없으면 null) */
    val strippedHeader: AnalysisSourceRange?
) {
    val hasStrippedHeader: Boolean
        get() = bodyStartOffset > 0 && strippedHeader != null
}

/**
 * 원문 프롬프트 앞부분에 붙는 고정 System Instruction 블록을 AI 전송 직전에 분리하고,
 * AI가 본문 기준으로 반환한 세그먼트/범위 인덱스를 원문 좌표로 무손실 복원한다.
 *
 * 도입 이유:
 * - 기본 상단 `SystemInstructionPrompt`는 약 2,700자 분량의 영문 메타 지시
 *   (`[System Instruction for Thought Process Strategy]` 등)로 구성되어 있다.
 * - 이를 분석·생성 API의 userPrompt에 그대로 실어 보내면 입력 토큰이 낭비될 뿐 아니라,
 *   추론 모델이 원문 속 메타 지시와 JSON 출력 지시 사이를 충돌 해석하느라 과도한 thought 토큰을 소모한다.
 * - 어차피 수정 대상이 아닌 고정 헤더이므로, 전송 시 본문만 분리해 보내고
 *   응답으로 돌아온 인덱스(`startIndex`, `endIndex`)에 `bodyStartOffset`만 더해 원문과 100% 일치하게 복원한다.
 *
 * 안전 장치:
 * - 원문 문자열 자체는 한 글자도 수정하지 않는다.
 * - 사용자가 명시적으로 System Instruction 수정을 요청한 경우나,
 *   헤더를 떼어내면 본문이 비어 버리는 경우에는 분리하지 않고 원문 그대로 유지한다.
 */
object AnalysisSystemInstructionStripper {
    private val insertBelowDelimiterRegex = Regex(
        pattern = """(?im)^[-=\s]*\[\s*Insert Your Image Prompt Below\s*][-=\s]*\r?$"""
    )
    private val customSiOpeningRegex = Regex(
        pattern = """(?is)^\s*\[\s*System\s+Instruction[^\]]*]"""
    )
    private val separatorLineRegex = Regex(
        pattern = """(?m)^-{3,}(?:\s*\[[^\r\n]*])?\s*\r?$"""
    )
    private val explicitSiEditKeywords = listOf(
        "system instruction",
        "시스템 인스트럭션",
        "시스템 지침"
    )

    fun strip(
        sourcePrompt: String,
        selectedDirection: AnalysisDirection? = null,
        customHint: String? = null
    ): StrippedSourcePrompt {
        if (sourcePrompt.isBlank() || requestsExplicitSiEdit(selectedDirection, customHint)) {
            return unstripped(sourcePrompt)
        }

        val splitIndex = findHeaderEndOffset(sourcePrompt) ?: return unstripped(sourcePrompt)
        if (splitIndex <= 0 || splitIndex >= sourcePrompt.length) {
            return unstripped(sourcePrompt)
        }

        val body = sourcePrompt.substring(splitIndex)
        if (body.isBlank()) {
            return unstripped(sourcePrompt)
        }

        val headerText = sourcePrompt.substring(0, splitIndex)
        return StrippedSourcePrompt(
            body = body,
            bodyStartOffset = splitIndex,
            strippedHeader = AnalysisSourceRange(
                startIndex = 0,
                endIndex = splitIndex,
                exactText = headerText
            )
        )
    }

    /**
     * 2단계(생성)에서 기존 타겟 구간이 이미 원문 좌표로 확정된 상태일 때,
     * 타겟 구간이 헤더 바깥(본문 내부)에 완전히 포함되는 경우에만 안전하게 분리한다.
     */
    fun stripForTarget(
        sourcePrompt: String,
        targetSegment: AnalysisTargetSegment,
        selectedDirection: AnalysisDirection? = null,
        customHint: String? = null
    ): StrippedSourcePrompt {
        val stripped = strip(sourcePrompt, selectedDirection, customHint)
        if (!stripped.hasStrippedHeader) return stripped
        val offset = stripped.bodyStartOffset
        val targetInsideBody = targetSegment.startIndex >= offset &&
            targetSegment.endIndex <= sourcePrompt.length &&
            targetSegment.editableRanges.all { it.startIndex >= offset && it.endIndex <= sourcePrompt.length }
        return if (targetInsideBody) stripped else unstripped(sourcePrompt)
    }

    /** 1단계 AI 응답(본문 기준 좌표)을 원문(sourcePrompt) 기준 좌표로 복원한다. */
    fun restoreReport(
        bodyReport: AnalysisReport,
        stripped: StrippedSourcePrompt,
        includeHeaderInPreserved: Boolean
    ): AnalysisReport {
        if (!stripped.hasStrippedHeader) return bodyReport
        val offset = stripped.bodyStartOffset
        val restoredTarget = bodyReport.targetSegment?.let { seg ->
            if (seg.isValid) {
                seg.copy(
                    startIndex = seg.startIndex + offset,
                    endIndex = seg.endIndex + offset
                )
            } else {
                seg
            }
        }
        val restoredConflicts = bodyReport.cascadingTrace.conflictingSegments.map { it.shift(offset) }
        val restoredPreserved = buildList {
            if (includeHeaderInPreserved) {
                stripped.strippedHeader?.let { add(it) }
            }
            addAll(bodyReport.preservedSegments.map { it.shift(offset) })
        }
        return bodyReport.copy(
            targetSegment = restoredTarget,
            cascadingTrace = bodyReport.cascadingTrace.copy(conflictingSegments = restoredConflicts),
            preservedSegments = restoredPreserved
        )
    }

    /** 2단계 AI 전송용으로 원문 기준 타겟 구간을 본문 기준 좌표로 변환한다. */
    fun toBodyTarget(
        targetSegment: AnalysisTargetSegment,
        stripped: StrippedSourcePrompt
    ): AnalysisTargetSegment {
        if (!stripped.hasStrippedHeader) return targetSegment
        val offset = stripped.bodyStartOffset
        return targetSegment.copy(
            startIndex = targetSegment.startIndex - offset,
            endIndex = targetSegment.endIndex - offset,
            editableRanges = targetSegment.editableRanges.map { it.shift(-offset) }
        )
    }

    /** 2단계 AI 전송용으로 원문 기준 분석 리포트를 본문 기준 좌표로 변환하고 분리된 헤더 참조를 제거한다. */
    fun toBodyReport(
        report: AnalysisReport,
        stripped: StrippedSourcePrompt
    ): AnalysisReport {
        if (!stripped.hasStrippedHeader) return report
        val offset = stripped.bodyStartOffset
        val bodyTarget = report.targetSegment?.let { seg ->
            if (seg.isValid && seg.startIndex >= offset) {
                seg.copy(startIndex = seg.startIndex - offset, endIndex = seg.endIndex - offset)
            } else {
                null
            }
        }
        val bodyConflicts = report.cascadingTrace.conflictingSegments
            .filter { it.startIndex >= offset }
            .map { it.shift(-offset) }
        val bodyPreserved = report.preservedSegments
            .filter { it.startIndex >= offset }
            .map { it.shift(-offset) }
        return report.copy(
            targetSegment = bodyTarget,
            cascadingTrace = report.cascadingTrace.copy(conflictingSegments = bodyConflicts),
            preservedSegments = bodyPreserved
        )
    }

    private fun unstripped(sourcePrompt: String) = StrippedSourcePrompt(
        body = sourcePrompt,
        bodyStartOffset = 0,
        strippedHeader = null
    )

    internal fun requestsExplicitSiEdit(
        selectedDirection: AnalysisDirection?,
        customHint: String?
    ): Boolean {
        val combined = listOfNotNull(selectedDirection?.title, selectedDirection?.hint, customHint)
            .joinToString(" ")
            .lowercase()
        if (combined.isBlank()) return false
        return explicitSiEditKeywords.any { combined.contains(it) }
    }

    private fun findHeaderEndOffset(source: String): Int? {
        // 1. 기본 SystemInstructionPrompt.text 프리픽스 일치 (LF / CRLF 모두 허용)
        matchDefaultPrefixEnd(source)?.let { end ->
            return advancePastBlankLines(source, end)
        }

        // 2. 표준 구분자 라인 ("--- [Insert Your Image Prompt Below]") 탐색
        insertBelowDelimiterRegex.find(source)?.let { match ->
            return advancePastBlankLines(source, match.range.last + 1)
        }

        // 3. 사용자 커스텀 "[System Instruction ...]" 블록 + "---" 구분선 탐색
        val opening = customSiOpeningRegex.find(source)
        if (opening != null) {
            separatorLineRegex.find(source, startIndex = opening.range.last + 1)?.let { sep ->
                return advancePastBlankLines(source, sep.range.last + 1)
            }
        }

        return null
    }

    /** SystemInstructionPrompt.text를 줄바꿈(\n vs \r\n) 차이에 관대하게 매칭한다. */
    private fun matchDefaultPrefixEnd(source: String): Int? {
        val expected = SystemInstructionPrompt.text
        var sIdx = 0
        // 선행 공백/줄바꿈 허용
        while (sIdx < source.length && (source[sIdx] == ' ' || source[sIdx] == '\t' || source[sIdx] == '\r' || source[sIdx] == '\n')) {
            sIdx++
        }
        var eIdx = 0
        while (eIdx < expected.length) {
            if (sIdx >= source.length) return null
            val ec = expected[eIdx]
            val sc = source[sIdx]
            if (ec == '\n') {
                if (sc == '\r' && sIdx + 1 < source.length && source[sIdx + 1] == '\n') {
                    sIdx += 2
                    eIdx++
                } else if (sc == '\n') {
                    sIdx++
                    eIdx++
                } else {
                    return null
                }
            } else if (sc == ec) {
                sIdx++
                eIdx++
            } else {
                return null
            }
        }
        return sIdx
    }

    /** 구분자 뒤 이어지는 줄바꿈(\r\n, \n)을 헤더에 포함해 본문이 깔끔하게 시작되도록 한다. */
    private fun advancePastBlankLines(source: String, start: Int): Int {
        var idx = start
        while (idx < source.length && (source[idx] == '\r' || source[idx] == '\n')) {
            idx++
        }
        return idx
    }

    private fun AnalysisSourceRange.shift(delta: Int): AnalysisSourceRange {
        if (startIndex < 0 || endIndex < 0) return this
        return copy(startIndex = startIndex + delta, endIndex = endIndex + delta)
    }
}
