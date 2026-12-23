// 역할: Gemini 모바일 앱 사고 단계(CoT) 스크롤 스냅샷 병합, 잡음 제거 및 단계별 포맷팅 규칙을 검증하는 단위 테스트입니다.
package com.example.gemgemgen.automation.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiCotTextFormatterTest {

    @Test
    fun mergeAndFormat_refusalTurnTwoSnapshots_removesDuplicatesAndModelFooter() {
        val snapshot1 = listOf(
            "Styling Avant-Garde Press Photography",
            "Targeting the raw, unfiltered aesthetic of direct flash digital snapshots requires a stark, cold white balance.",
            "Amplifying Surreal Anime Proportions",
            "Pushing the avant-garde aesthetic further requires exaggerating the scale disparity.",
            "Validating Dispatch Watermark Placement",
            "Inspecting visual references of news agency press shots confirms the signature logo placement in the bottom corner.",
            "Determine camera flash aesthetics",
            "The 3:4 bust shot requires a harsh, direct on-camera flash to mimic authentic news press photography."
        )
        val snapshot2 = listOf(
            "Inspecting visual references of news agency press shots confirms the signature logo placement in the bottom corner.",
            "Determine camera flash aesthetics",
            "The 3:4 bust shot requires a harsh, direct on-camera flash to mimic authentic news press photography.",
            "Construct avant-garde proportional scaling",
            "Framing requires a tight vertical crop focusing strictly from the slender collarbones down to the lower bust.",
            "Incorporate subtle editorial graphic details",
            "Small yellow warning accents and subtle Korean typography on the lapel anchor the surreal scale.",
            "Validate final visual synthesis",
            "The surreal sculptural scaling integrates seamlessly with the candid press photowall backdrop.",
            "헬륨 모델 사용됨"
        )

        val result = GeminiCotTextFormatter.formatFromScrollSnapshots(listOf(snapshot1, snapshot2))

        assertEquals(7, result.stepCount)
        assertTrue(result.formattedText.startsWith("**Styling Avant-Garde Press Photography**\nTargeting the raw"))
        assertTrue(result.formattedText.contains("**Validate final visual synthesis**\nThe surreal sculptural scaling"))
        assertTrue(!result.formattedText.contains("헬륨 모델 사용됨"))
        assertEquals(
            1,
            Regex("Determine camera flash aesthetics").findAll(result.formattedText).count()
        )
    }

    @Test
    fun formatFromScrollSnapshots_imageTurn_stripsGenerationStatusAndModelFooter() {
        val snapshot = listOf(
            "baseball_stadium_generation",
            "수직 비율의 야구장 시각 자료 생성을 위해 관중석과 조명탑이 어우러진 웅장한 경기장의 구도를 설정한다.",
            "야간 조명과 관중 연출",
            "황혼 무렵에서 야간으로 넘어가는 시간대의 대형 조명탑과 전광판 조명을 활용해 극적인 대비를 강화한다.",
            "시점과 구도 정교화",
            "홈플레이트 후면 상단 관중석에서 3루 방향으로 시선을 기울여 수직적 파노라마 구도를 확정한다.",
            "관중석과 전광판 디테일 강화",
            "수만 명의 관중이 응원 도구를 흔드는 관중석의 생생한 밀도감을 구현한다.",
            "최종 시각 자료 검토",
            "완성된 야구장 이미지가 의도한 웅장한 분위기를 정확히 구현했는지 확인한다.",
            "Nano Banana 3 모델로 이미지 생성 중",
            "Nano Banana 3 모델 사용됨"
        )

        val result = GeminiCotTextFormatter.formatFromScrollSnapshots(listOf(snapshot))

        assertEquals(5, result.stepCount)
        assertTrue(result.formattedText.contains("**baseball_stadium_generation**\n수직 비율의 야구장"))
        assertTrue(!result.formattedText.contains("Nano Banana 3 모델로 이미지 생성 중"))
        assertTrue(!result.formattedText.contains("Nano Banana 3 모델 사용됨"))
    }

    @Test
    fun formatFromScrollSnapshots_singleParagraphAndNoiseOnly_handlesEdgeCases() {
        val single = GeminiCotTextFormatter.formatFromScrollSnapshots(
            listOf(listOf("사고 단계", "단일 사고 과정 설명입니다.", "헬륨 모델 사용됨"))
        )
        assertEquals(1, single.stepCount)
        assertEquals("단일 사고 과정 설명입니다.", single.formattedText)

        val noiseOnly = GeminiCotTextFormatter.formatFromScrollSnapshots(
            listOf(listOf("사고 단계", "Used Gemini model", "헬륨 모델 사용됨", "   "))
        )
        assertEquals(0, noiseOnly.stepCount)
        assertEquals("", noiseOnly.formattedText)
    }

    @Test
    fun mergeScrollSnapshots_unchangedOrContainedDuplicate_skipsDuplicateAppend() {
        val first = listOf("Step A", "Body A.", "Step B", "Body B.")
        val duplicate = listOf("Step B", "Body B.")
        val merged = GeminiCotTextFormatter.mergeScrollSnapshots(listOf(first, first, duplicate))
        assertEquals(first, merged)
    }

    @Test
    fun isTerminalFooterLine_matchesModelFootersOnly() {
        assertTrue(GeminiCotTextFormatter.isTerminalFooterLine("헬륨 모델 사용됨"))
        assertTrue(GeminiCotTextFormatter.isTerminalFooterLine("Nano Banana 3 모델 사용됨"))
        assertTrue(GeminiCotTextFormatter.isTerminalFooterLine("Gemini 2.5 Pro 사용함"))
        assertTrue(GeminiCotTextFormatter.isTerminalFooterLine("Used Gemini model"))
        assertTrue(GeminiCotTextFormatter.isTerminalFooterLine("Flash model used."))

        // 진행 중 상태 문구는 잡음이지만 종료 푸터는 아니다.
        assertTrue(GeminiCotTextFormatter.isNoiseLine("Nano Banana 3 모델로 이미지 생성 중"))
        assertTrue(!GeminiCotTextFormatter.isTerminalFooterLine("Nano Banana 3 모델로 이미지 생성 중"))

        // 일반 CoT 본문은 종료 푸터가 아니다.
        assertTrue(!GeminiCotTextFormatter.isTerminalFooterLine("모델의 구도와 조명을 유지한다."))
        assertTrue(!GeminiCotTextFormatter.isTerminalFooterLine(""))
    }
}
