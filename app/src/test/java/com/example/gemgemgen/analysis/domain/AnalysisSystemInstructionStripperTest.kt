// 역할: API 전송 전 System Instruction 자동 분리 및 원문 오프셋 무손실 복원 동작을 검증합니다.
package com.example.gemgemgen.analysis.domain

import com.example.gemgemgen.automation.domain.SystemInstructionPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisSystemInstructionStripperTest {

    @Test
    fun defaultSystemInstruction_lfAndCrlf_stripsAndRestoresExactOffsets() {
        val body = "A woman wearing a red silk dress in a sunlit cafe."
        val lfSource = "${SystemInstructionPrompt.text}\n\n$body"
        val crlfSource = "${SystemInstructionPrompt.text.replace("\n", "\r\n")}\r\n\r\n$body"

        listOf(lfSource, crlfSource).forEach { source ->
            val stripped = AnalysisSystemInstructionStripper.strip(source)
            assertTrue(stripped.hasStrippedHeader)
            assertEquals(body, stripped.body)
            assertEquals(source.indexOf(body), stripped.bodyStartOffset)
            assertEquals(source.substring(0, stripped.bodyStartOffset), stripped.strippedHeader?.exactText)

            // 1단계 본문 기준 파싱 -> 원문 좌표 복원 검증
            val bodyReport = AnalysisResponseParser.parseReport(
                jsonText = """{"targetSegment":{"exactText":"red silk dress"}}""",
                sourcePrompt = stripped.body
            )
            val restored = AnalysisSystemInstructionStripper.restoreReport(
                bodyReport = bodyReport,
                stripped = stripped,
                includeHeaderInPreserved = true
            )
            val seg = restored.targetSegment!!
            assertEquals("red silk dress", source.substring(seg.startIndex, seg.endIndex))
            assertEquals(source.substring(0, stripped.bodyStartOffset), restored.preservedSegments.first().exactText)
        }
    }

    @Test
    fun customDelimiterOrCustomSiBlock_stripsSafely() {
        val customDelimiterSource = "Custom Header\n--- [Insert Your Image Prompt Below]\n\n파란 원피스를 입은 인물."
        val s1 = AnalysisSystemInstructionStripper.strip(customDelimiterSource)
        assertTrue(s1.hasStrippedHeader)
        assertEquals("파란 원피스를 입은 인물.", s1.body)

        val customBlockSource = "[System Instruction: Custom]\nRule 1\n---\n흰 셔츠와 청바지."
        val s2 = AnalysisSystemInstructionStripper.strip(customBlockSource)
        assertTrue(s2.hasStrippedHeader)
        assertEquals("흰 셔츠와 청바지.", s2.body)
    }

    @Test
    fun guards_doNotStripWhenNoSiOrEmptyBodyOrExplicitSiEditRequested() {
        val normalPrompt = "상반신 촬영.\n파란 원피스."
        assertFalse(AnalysisSystemInstructionStripper.strip(normalPrompt).hasStrippedHeader)

        val shortPlainHeader = "System Instruction\r\nKeep identity.\r\n\r\n상반신 촬영."
        assertFalse(AnalysisSystemInstructionStripper.strip(shortPlainHeader).hasStrippedHeader)

        val onlySi = "${SystemInstructionPrompt.text}\n\n   "
        assertFalse(AnalysisSystemInstructionStripper.strip(onlySi).hasStrippedHeader)

        val withSi = "${SystemInstructionPrompt.text}\n\n파란 원피스."
        val explicitEdit = AnalysisSystemInstructionStripper.strip(
            sourcePrompt = withSi,
            customHint = "시스템 인스트럭션 문구를 수정해줘"
        )
        assertFalse(explicitEdit.hasStrippedHeader)
        assertNull(explicitEdit.strippedHeader)
    }

    @Test
    fun freeEditRoundTrip_stripsHeaderFromAiAndPreservesOriginalPromptVerbatim() {
        val body = "상반신 촬영.\r\n파란 옷 유지.\r\n발은 보이지 않는다."
        val source = "${SystemInstructionPrompt.text}\r\n\r\n$body"

        val stripped = AnalysisSystemInstructionStripper.strip(source)
        val parsedBodyReport = AnalysisResponseParser.parseReport(
            jsonText = """{
                "targetSegment":{"exactText":"상반신 촬영."},
                "cascadingTrace":{"conflictingSegments":[{"exactText":"발은 보이지 않는다."}]}
            }""",
            sourcePrompt = stripped.body
        )
        val restoredReport = AnalysisSystemInstructionStripper.restoreReport(
            bodyReport = parsedBodyReport,
            stripped = stripped,
            includeHeaderInPreserved = true
        )
        val detected = AnalysisTargetSegmentPolicy.fromAutoReport(restoredReport, AnalysisCategory.FREE_EDIT)!!
        val envelope = AnalysisEditPolicy.envelope(source, detected, restoredReport)

        // 2단계 전송용 본문 좌표 변환 검증
        val stage2Stripped = AnalysisSystemInstructionStripper.stripForTarget(source, envelope)
        assertTrue(stage2Stripped.hasStrippedHeader)
        val bodyTarget = AnalysisSystemInstructionStripper.toBodyTarget(envelope, stage2Stripped)
        val bodyReport = AnalysisSystemInstructionStripper.toBodyReport(restoredReport, stage2Stripped)
        assertTrue(bodyReport.preservedSegments.isEmpty())

        // 본문 기준 편집 조립 -> 원문 치환 시 SI 헤더가 1글자도 손상되지 않아야 함
        val edits = AnalysisResponseParser.parseEditCandidates(
            """[{"edits":[
                {"exactText":"상반신 촬영.","replacement":"전신 촬영."},
                {"exactText":"발은 보이지 않는다.","replacement":"발과 바닥이 보인다."}
            ]}]"""
        ).single()
        val assembled = AnalysisEditPolicy.assemble(stage2Stripped.body, bodyTarget, edits, bodyReport)
        val finalPrompt = source.replaceRange(envelope.startIndex, envelope.endIndex, assembled)

        assertTrue(finalPrompt.startsWith("${SystemInstructionPrompt.text}\r\n\r\n"))
        assertEquals("${SystemInstructionPrompt.text}\r\n\r\n전신 촬영.\r\n파란 옷 유지.\r\n발과 바닥이 보인다.", finalPrompt)
    }
}
