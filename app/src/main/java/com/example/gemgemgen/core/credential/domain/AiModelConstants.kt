// 역할: 앱 전반에서 사용되는 AI 모델 식별자 상수, 프롬프트 페이로드 및 분석 예외를 정의합니다.
package com.example.gemgemgen.core.credential.domain

import kotlinx.serialization.json.JsonObject

const val MODEL_GEMINI_HELIUM = "gemini-helium"
const val MODEL_GEMINI_4_HYDROGEN = "gemini-4-hydrogen"
const val MODEL_GEMINI_3_8_FLASH = "gemini-3.8-flash"
const val MODEL_GEMINI_3_6_FLASH = "gemini-3.6-flash"
const val MODEL_GEMINI_3_5_FLASH_LITE = "gemini-3.5-flash-lite"
const val MODEL_GEMINI_3_1_FLASH_LITE = "gemini-3.1-flash-lite"
const val DEFAULT_ANALYSIS_MODEL = MODEL_GEMINI_HELIUM
const val MODEL_GROK_4_5 = "grok-4.5"

private const val LEGACY_MODEL_GEMINI_3_7_FLASH = "gemini-3.7-flash"

data class AiModelOption(
    val modelId: String,
    val label: String,
    val subtitle: String = "",
    val badge: String? = null
)

val SUPPORTED_GEMINI_MODELS: List<AiModelOption> = listOf(
    AiModelOption(
        modelId = MODEL_GEMINI_HELIUM,
        label = "Helium",
        subtitle = "최신 모델 · 빠르고 효율적인 고성능",
        badge = "기본"
    ),
    AiModelOption(
        modelId = MODEL_GEMINI_4_HYDROGEN,
        label = "4 Hydrogen",
        subtitle = "4세대 · 높은 정확도"
    ),
    AiModelOption(
        modelId = MODEL_GEMINI_3_8_FLASH,
        label = "3.8 Flash",
        subtitle = "고품질 · 균형 잡힌 속도"
    ),
    AiModelOption(
        modelId = MODEL_GEMINI_3_6_FLASH,
        label = "3.6 Flash",
        subtitle = "안정적 · 범용 Flash"
    ),
    AiModelOption(
        modelId = MODEL_GEMINI_3_5_FLASH_LITE,
        label = "3.5 Lite",
        subtitle = "초고속 · 자동 마스킹 추천",
        badge = "빠름"
    ),
    AiModelOption(
        modelId = MODEL_GEMINI_3_1_FLASH_LITE,
        label = "3.1 Lite",
        subtitle = "경량 · 무료 한도 분산",
        badge = "경량"
    )
)

val SUPPORTED_GROK_MODELS: List<AiModelOption> = listOf(
    AiModelOption(
        modelId = MODEL_GROK_4_5,
        label = "Grok 4.5",
        subtitle = "창의적 표현 · 변주 생성 특화",
        badge = "추천"
    )
)

/**
 * 지원 중단된 구 모델 ID가 저장소에 남아 있는 경우 현재 대체 모델로 자동 마이그레이션합니다.
 */
fun normalizeLegacyModelId(modelId: String): String {
    return when (modelId.trim()) {
        LEGACY_MODEL_GEMINI_3_7_FLASH -> DEFAULT_ANALYSIS_MODEL
        else -> modelId
    }
}

const val THINKING_LEVEL_MINIMAL = "MINIMAL"
const val THINKING_LEVEL_LOW = "LOW"
const val THINKING_LEVEL_MEDIUM = "MEDIUM"
const val THINKING_LEVEL_HIGH = "HIGH"
const val THINKING_LEVEL_XHIGH = "XHIGH"

/**
 * Gemini Helium 및 Gemini 4 계열은 temperature/top_p/top_k 샘플링 파라미터가 고정(deprecated/무시)되어 요청 본문에서 생략합니다.
 */
fun supportsSamplingTemperature(modelId: String): Boolean {
    val id = modelId.trim().lowercase()
    return !id.startsWith("gemini-helium") && !id.startsWith("gemini-4")
}

/**
 * Gemini Helium 및 3/4 계열 모델별 허용 `thinkingLevel` enum으로 정규화합니다.
 *
 * 배경:
 * - `thinkingLevel`을 생략하면 모델 기본 추론 강도가 적용되어 응답 지연/타임아웃의 원인이 됩니다.
 *   (예: `gemini-helium`·`gemini-4-hydrogen` 기본값 `HIGH`, `gemini-3.8-flash` 기본값 `MEDIUM`, `gemini-3.5-flash-lite` 기본값 `MINIMAL`)
 * - `gemini-helium`은 `MINIMAL`~`XHIGH` 5단계를 모두 지원하므로 요청 값을 그대로 전달합니다.
 * - 단, `gemini-4-*`와 `gemini-3.8-*`는 `MINIMAL` 값을 허용하지 않으며(전달 시 HTTP 400 발생),
 *   최저 단계가 `LOW`이므로 `MINIMAL` 요청이 들어오면 `LOW`로 자동 보정합니다.
 * - `thinkingBudget`(Gemini 2.5 전용 정수)은 `thinkingLevel`과 함께 보내거나 Helium/Gemini 4에 보내면 400 오류가 나므로 사용하지 않습니다.
 * - 지원 여부가 불명확한 구버전/기타 모델은 `null`을 반환해 `thinkingConfig`를 생략합니다.
 */
fun resolveThinkingLevel(modelId: String, requestedLevel: String?): String? {
    val normalized = requestedLevel?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return null
    val id = modelId.trim().lowercase()
    return when {
        id.startsWith("gemini-helium") -> normalized
        id.startsWith("gemini-4") || id.startsWith("gemini-3.8") -> {
            if (normalized == THINKING_LEVEL_MINIMAL) THINKING_LEVEL_LOW else normalized
        }
        id.startsWith("gemini-3") -> normalized
        else -> null
    }
}

/**
 * `responseSchema`(서버 측 제약 디코딩, Constrained Decoding)를 우회하고
 * JSON 모드(`responseMimeType = "application/json"`) + `systemInstruction` 내 스키마 안내 방식을 사용할지 결정합니다.
 *
 * 배경:
 * - `responseSchema`는 Google 서버 디코더가 스키마 문법을 컴파일해 매 토큰 생성 시 키/타입을 물리적으로 강제하는 기능입니다.
 * - 그러나 `gemini-helium`, `gemini-4-hydrogen`, `gemini-3.8-flash`에서는 `responseSchema` 활성화 시
 *   첫 바이트 대기 시간(TTFB)이 수십 초~타임아웃까지 급증하는 서버 측 지연 이슈가 발생할 수 있습니다.
 * - 따라서 해당 모델에서는 `responseSchema`만 제외하고 JSON 모드(`responseMimeType`)는 유지한 채
 *   스키마 구조를 시스템 프롬프트에 직접 전달해 응답 속도와 JSON 안정성을 함께 확보합니다.
 * - 지연 영향이 없는 `3.5-flash-lite`, `3.6-flash`, `3.1-flash-lite`는 기존처럼 `responseSchema`를 그대로 사용합니다.
 */
fun prefersJsonModeWithoutConstrainedSchema(modelId: String): Boolean {
    val id = modelId.trim().lowercase()
    return id.startsWith("gemini-helium") || id.startsWith("gemini-4") || id.startsWith("gemini-3.8")
}

data class AnalysisPromptPayload(
    val systemInstruction: String,
    val userPrompt: String,
    val responseSchema: JsonObject,
    val temperature: Double? = null,
    val thinkingLevel: String? = null
)

class AnalysisException(message: String) : RuntimeException(message)
