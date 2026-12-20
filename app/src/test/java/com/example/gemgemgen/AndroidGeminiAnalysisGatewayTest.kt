// 역할: Gemini 분석 통신 게이트웨이 및 공통 HTTP/오류 변환 헬퍼의 처리를 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.analysis.android.AndroidGeminiAnalysisGateway
import com.example.gemgemgen.analysis.android.extractJsonErrorMessage
import com.example.gemgemgen.core.credential.domain.AnalysisException
import com.example.gemgemgen.core.credential.domain.AnalysisPromptPayload
import com.example.gemgemgen.core.credential.domain.AnalysisProvider
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AndroidGeminiAnalysisGatewayTest {
    private val gateway = AndroidGeminiAnalysisGateway()
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `일반 응답에서 텍스트를 정상 추출한다`() {
        val json = """
            {
                "candidates": [
                    {
                        "content": {
                            "parts": [
                                { "text": "{\"key\": \"value\"}" }
                            ]
                        }
                    }
                ]
            }
        """.trimIndent()

        val text = gateway.extractCandidateText(json)
        assertEquals("{\"key\": \"value\"}", text)
    }

    @Test
    fun `thought 파트가 포함된 경우 thought 파트를 제외하고 실제 결과만 추출한다`() {
        val json = """
            {
                "candidates": [
                    {
                        "content": {
                            "parts": [
                                {
                                    "thought": true,
                                    "text": "Here is my reasoning about the image prompt..."
                                },
                                {
                                    "text": "{\"targetSegment\": {\"exactText\": \"beach\"}}"
                                }
                            ]
                        }
                    }
                ]
            }
        """.trimIndent()

        val text = gateway.extractCandidateText(json)
        assertEquals("{\"targetSegment\": {\"exactText\": \"beach\"}}", text)
    }

    @Test
    fun `후보가 없는 경우 예외를 발생시킨다`() {
        val json = """{ "candidates": [] }"""
        val ex = assertThrows(AnalysisException::class.java) {
            gateway.extractCandidateText(json)
        }
        assertEquals("Gemini 응답에 결과 후보(Candidate)가 없습니다. 서버에서 답변을 생성하지 못했습니다.", ex.message)
    }

    @Test
    fun `프롬프트 단계에서 SAFETY로 차단된 경우 명확한 안내를 제공한다`() {
        val json = """
            {
                "promptFeedback": {
                    "blockReason": "SAFETY"
                }
            }
        """.trimIndent()

        val ex = assertThrows(AnalysisException::class.java) {
            gateway.extractCandidateText(json)
        }
        assertEquals("프롬프트 차단: 안전 정책(Safety)에 의해 프롬프트가 차단되었습니다. 민감하거나 부적절한 표현을 완화해 주세요.", ex.message)
    }

    @Test
    fun `답변 단계에서 SAFETY로 차단되어 비어 있는 경우 명확한 안내를 제공한다`() {
        val json = """
            {
                "candidates": [
                    {
                        "finishReason": "SAFETY",
                        "content": {
                            "parts": []
                        }
                    }
                ]
            }
        """.trimIndent()

        val ex = assertThrows(AnalysisException::class.java) {
            gateway.extractCandidateText(json)
        }
        assertEquals("답변 내용이 Gemini 안전 정책(Safety) 필터에 걸려 차단되었습니다. 프롬프트 내용을 완화해 주세요.", ex.message)
    }

    @Test
    fun `HTTP 400 API 키 오류 시 친절한 한글 안내를 제공한다`() {
        val responseText = """{"error": {"code": 400, "message": "API key not valid. Please pass a valid API key."}}"""
        val msg = gateway.formatHttpError(400, responseText, "gemini-4-hydrogen")
        assertEquals("Gemini API 키 오류: 등록된 API 키가 유효하지 않습니다. 올바른 API 키를 등록했는지 확인해 주세요.", msg)
    }

    @Test
    fun `HTTP 404 모델 없음 오류 시 안내를 제공한다`() {
        val msg = gateway.formatHttpError(404, "{}", "gemini-unknown")
        assertEquals("Gemini 모델을 찾을 수 없습니다 (gemini-unknown): 지원되지 않거나 이름이 변경된 모델입니다. 다른 모델을 선택해 주세요.", msg)
    }

    @Test
    fun `HTTP 429 Quota 초과 시 대기 및 Flash-Lite 권장 안내를 제공한다`() {
        val responseText = """{"error": {"code": 429, "message": "Resource has been exhausted (e.g. check quota)."}}"""
        val msg = gateway.formatHttpError(429, responseText, "gemini-4-hydrogen")
        assertEquals("Gemini 요청 한도 초과 (429): 분당 요청 수(RPM) 또는 일일 사용량이 소진되었습니다. 잠시 후 다시 시도하거나 Flash-Lite 모델을 사용해 보세요.", msg)
    }

    @Test
    fun `HTTP 503 과부하 시 잠시 후 재시도 안내를 제공한다`() {
        val responseText = """{"error": {"code": 503, "message": "The model is overloaded. Please try again later."}}"""
        val msg = gateway.formatHttpError(503, responseText, "gemini-4-hydrogen")
        assertEquals("Gemini 서버 과부하/점검 중 (503): Google 서버가 일시적으로 지연되고 있습니다. 잠시 후 다시 시도하거나 다른 모델을 선택해 주세요.", msg)
    }

    @Test
    fun `SocketTimeoutException 발생 시 180초 초과 및 Flash-Lite 권장 안내를 제공한다`() {
        val msg = gateway.formatNetworkError(java.net.SocketTimeoutException("Read timed out"))
        assertEquals("Gemini 응답 시간 초과(타임아웃): 모델이 제한 시간(180초) 내에 응답을 마치지 못했습니다. 복잡한 추론 모델 대신 빠른 Flash-Lite 모델을 사용하거나 잠시 후 다시 시도해 주세요.", msg)
    }

    @Test
    fun `UnknownHostException 발생 시 네트워크 연결 점검 안내를 제공한다`() {
        val msg = gateway.formatNetworkError(java.net.UnknownHostException("generativelanguage.googleapis.com"))
        assertEquals("네트워크 연결 실패: 인터넷 연결이 끊겼거나 Google 서버 주소를 찾을 수 없습니다. Wi-Fi 또는 모바일 데이터 상태를 확인해 주세요.", msg)
    }

    @Test
    fun `공통 JSON 오류 추출 헬퍼가 객체 및 문자열 형태의 오류를 모두 처리한다`() {
        assertEquals(
            "Invalid token",
            extractJsonErrorMessage("""{"error_description": "Invalid token", "error": "invalid_grant"}""", json)
        )
        assertEquals(
            "Rate limit exceeded",
            extractJsonErrorMessage("""{"error": {"message": "Rate limit exceeded"}}""", json)
        )
        assertEquals(
            "Bad request",
            extractJsonErrorMessage("""{"error": "Bad request"}""", json)
        )
    }

    @Test
    fun `analyze는 주입된 ioDispatcher로 디스패치하고 CancellationException을 그대로 전파한다`() {
        val dispatcher = object : CoroutineDispatcher() {
            var dispatchCount = 0
                private set

            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatchCount++
                context.cancel(CancellationException("cancelled-on-gemini-io"))
                block.run()
            }
        }
        val customGateway = AndroidGeminiAnalysisGateway(ioDispatcher = dispatcher)
        val payload = AnalysisPromptPayload(
            systemInstruction = "system",
            userPrompt = "user",
            responseSchema = buildJsonObject {}
        )

        val ex = assertThrows(CancellationException::class.java) {
            runBlocking {
                customGateway.analyze(
                    apiKey = "test-key",
                    modelId = "gemini-4-hydrogen",
                    payload = payload,
                    provider = AnalysisProvider.GEMINI
                )
            }
        }

        assertEquals(1, dispatcher.dispatchCount)
        assertEquals("cancelled-on-gemini-io", ex.message)
    }

    @Test
    fun `Gemini Helium 및 4 요청 본문은 temperature를 생략하고 Gemini 3 요청 본문은 temperature를 포함한다`() {
        val heliumBody = gateway.buildRequestBody(
            modelId = "gemini-helium",
            systemInstruction = "sys",
            userPrompt = "usr",
            responseSchema = buildJsonObject {},
            temperature = 0.65
        )
        val hydrogenBody = gateway.buildRequestBody(
            modelId = "gemini-4-hydrogen",
            systemInstruction = "sys",
            userPrompt = "usr",
            responseSchema = buildJsonObject {},
            temperature = 0.65
        )
        val flash38Body = gateway.buildRequestBody(
            modelId = "gemini-3.8-flash",
            systemInstruction = "sys",
            userPrompt = "usr",
            responseSchema = buildJsonObject {},
            temperature = 0.65
        )

        val heliumConfig = heliumBody["generationConfig"] as kotlinx.serialization.json.JsonObject
        val hydrogenConfig = hydrogenBody["generationConfig"] as kotlinx.serialization.json.JsonObject
        val flash38Config = flash38Body["generationConfig"] as kotlinx.serialization.json.JsonObject
        org.junit.Assert.assertFalse(heliumConfig.containsKey("temperature"))
        org.junit.Assert.assertFalse(hydrogenConfig.containsKey("temperature"))
        assertEquals("0.65", flash38Config["temperature"].toString())
    }

    @Test
    fun `Gemini Helium 및 3·4 요청 본문은 모델별 허용 thinkingLevel로 thinkingConfig를 설정한다`() {
        val heliumMasking = gateway.buildRequestBody(
            modelId = "gemini-helium",
            systemInstruction = "sys",
            userPrompt = "usr",
            responseSchema = buildJsonObject {},
            temperature = 0.2,
            thinkingLevel = "MINIMAL"
        )["generationConfig"] as kotlinx.serialization.json.JsonObject
        val heliumGeneration = gateway.buildRequestBody(
            modelId = "gemini-helium",
            systemInstruction = "sys",
            userPrompt = "usr",
            responseSchema = buildJsonObject {},
            temperature = 0.65,
            thinkingLevel = "LOW"
        )["generationConfig"] as kotlinx.serialization.json.JsonObject
        val hydrogenMasking = gateway.buildRequestBody(
            modelId = "gemini-4-hydrogen",
            systemInstruction = "sys",
            userPrompt = "usr",
            responseSchema = buildJsonObject {},
            temperature = 0.2,
            thinkingLevel = "MINIMAL"
        )["generationConfig"] as kotlinx.serialization.json.JsonObject
        val flash38Masking = gateway.buildRequestBody(
            modelId = "gemini-3.8-flash",
            systemInstruction = "sys",
            userPrompt = "usr",
            responseSchema = buildJsonObject {},
            temperature = 0.2,
            thinkingLevel = "MINIMAL"
        )["generationConfig"] as kotlinx.serialization.json.JsonObject
        val liteMasking = gateway.buildRequestBody(
            modelId = "gemini-3.5-flash-lite",
            systemInstruction = "sys",
            userPrompt = "usr",
            responseSchema = buildJsonObject {},
            temperature = 0.2,
            thinkingLevel = "MINIMAL"
        )["generationConfig"] as kotlinx.serialization.json.JsonObject
        val legacyBody = gateway.buildRequestBody(
            modelId = "gemini-2.5-flash",
            systemInstruction = "sys",
            userPrompt = "usr",
            responseSchema = buildJsonObject {},
            temperature = 0.2,
            thinkingLevel = "LOW"
        )["generationConfig"] as kotlinx.serialization.json.JsonObject

        assertEquals(
            "\"MINIMAL\"",
            (heliumMasking["thinkingConfig"] as kotlinx.serialization.json.JsonObject)["thinkingLevel"].toString()
        )
        assertEquals(
            "\"LOW\"",
            (heliumGeneration["thinkingConfig"] as kotlinx.serialization.json.JsonObject)["thinkingLevel"].toString()
        )
        assertEquals(
            "\"LOW\"",
            (hydrogenMasking["thinkingConfig"] as kotlinx.serialization.json.JsonObject)["thinkingLevel"].toString()
        )
        assertEquals(
            "\"LOW\"",
            (flash38Masking["thinkingConfig"] as kotlinx.serialization.json.JsonObject)["thinkingLevel"].toString()
        )
        assertEquals(
            "\"MINIMAL\"",
            (liteMasking["thinkingConfig"] as kotlinx.serialization.json.JsonObject)["thinkingLevel"].toString()
        )
        org.junit.Assert.assertFalse(legacyBody.containsKey("thinkingConfig"))
        // Helium / 4 Hydrogen / 3.8 Flash는 responseSchema 제약 디코딩을 우회하고, 3.5 Lite는 유지한다.
        org.junit.Assert.assertFalse(heliumMasking.containsKey("responseSchema"))
        org.junit.Assert.assertFalse(hydrogenMasking.containsKey("responseSchema"))
        org.junit.Assert.assertFalse(flash38Masking.containsKey("responseSchema"))
        org.junit.Assert.assertTrue(liteMasking.containsKey("responseSchema"))
    }
}
