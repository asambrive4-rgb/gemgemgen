// 역할: AI 분석 및 인증 게이트웨이의 OkHttp 기반 취소 가능(코루틴 연동)·HTTP/2 커넥션 풀 공용 HTTP 입출력과 오류 메시지 변환을 지원합니다.
package com.example.gemgemgen.analysis.android

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal val analysisJson = Json { ignoreUnknownKeys = true }

internal val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
internal val FORM_MEDIA_TYPE = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()

private val sharedAnalysisHttpClientLazy: Lazy<OkHttpClient> = lazy {
    OkHttpClient.Builder()
        .retryOnConnectionFailure(true)
        .build()
}

internal val sharedAnalysisHttpClient: OkHttpClient
    get() = sharedAnalysisHttpClientLazy.value

/** 이미 생성된 공용 HTTP 클라이언트가 있을 때만 유휴 커넥션 풀을 정리합니다. */
internal fun evictIdleAnalysisHttpConnections() {
    if (sharedAnalysisHttpClientLazy.isInitialized()) {
        runCatching { sharedAnalysisHttpClientLazy.value.connectionPool.evictAll() }
    }
}

internal data class AnalysisHttpResponse(
    val code: Int,
    val body: String
)

/**
 * 코루틴 취소 시 진행 중인 네트워크 소켓을 즉시 중단(call.cancel())하는 OkHttp 비동기 요청 실행기.
 * 커넥션 풀과 스레드 풀은 [sharedAnalysisHttpClient]를 공유하고 요청별 타임아웃만 경량 복제(newBuilder)합니다.
 */
internal suspend fun executeOkHttpRequest(
    request: Request,
    connectTimeoutMillis: Int,
    readTimeoutMillis: Int,
    client: OkHttpClient = sharedAnalysisHttpClient
): AnalysisHttpResponse {
    val callClient = client.newBuilder()
        .connectTimeout(connectTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(readTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        .build()
    val call = callClient.newCall(request)
    return suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation {
            call.cancel()
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    val bodyText = runCatching { res.body?.string().orEmpty() }.getOrDefault("")
                    if (continuation.isActive) {
                        continuation.resume(AnalysisHttpResponse(res.code, bodyText))
                    }
                }
            }
        })
    }
}

internal fun extractJsonErrorMessage(responseText: String, json: Json = analysisJson): String {
    return runCatching {
        val root = json.parseToJsonElement(responseText).jsonObject
        val errorDescription = (root["error_description"] as? JsonPrimitive)?.contentOrNull
        if (!errorDescription.isNullOrBlank()) return@runCatching errorDescription

        val errorElement = root["error"]
        when (errorElement) {
            is JsonPrimitive -> errorElement.contentOrNull.orEmpty()
            is JsonObject -> {
                (errorElement["message"] as? JsonPrimitive)?.contentOrNull
                    ?: (errorElement["error"] as? JsonPrimitive)?.contentOrNull
                    ?: ""
            }
            else -> (root["message"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        }
    }.getOrDefault("")
}

internal fun formatAnalysisNetworkError(
    error: Exception,
    serviceName: String,
    serverLabel: String,
    timeoutMillis: Int,
    timeoutGuidance: String = "잠시 후 다시 시도해 주세요."
): String {
    val timeoutSec = timeoutMillis / 1000
    return when (error) {
        is SocketTimeoutException ->
            "$serviceName 응답 시간 초과(타임아웃): 모델이 제한 시간(${timeoutSec}초) 내에 응답을 마치지 못했습니다. $timeoutGuidance"
        is UnknownHostException ->
            "네트워크 연결 실패: 인터넷 연결이 끊겼거나 $serverLabel 주소를 찾을 수 없습니다. Wi-Fi 또는 모바일 데이터 상태를 확인해 주세요."
        is ConnectException ->
            "$serviceName 서버 연결 실패: ${serverLabel}에 접속하지 못했습니다. 인터넷 상태나 방화벽/VPN 설정을 확인해 주세요."
        is SSLException ->
            "보안 연결(SSL/TLS) 오류: ${serverLabel}와의 안전한 통신 연결에 실패했습니다. 네트워크 환경 또는 시스템 날짜/시간을 확인해 주세요."
        else -> {
            val msg = error.message?.trim().orEmpty()
            if (msg.contains("timeout", ignoreCase = true) || msg.contains("timed out", ignoreCase = true)) {
                "$serviceName 응답 시간 초과(타임아웃): 모델 응답이 지연되고 있습니다 (${timeoutSec}초 초과). $timeoutGuidance"
            } else if (msg.isNotBlank()) {
                "$serviceName 통신 오류 (${error.javaClass.simpleName}): $msg"
            } else {
                "$serviceName 통신 중 알 수 없는 오류가 발생했습니다 (${error.javaClass.simpleName})."
            }
        }
    }
}
