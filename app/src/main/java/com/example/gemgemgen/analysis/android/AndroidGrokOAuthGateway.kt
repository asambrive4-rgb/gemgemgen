// 역할: OkHttp 기반 취소 가능 HTTP 통신으로 Grok 계정 기기 인증, 토큰 발급 및 사용량 쿼터 조회를 처리합니다.
package com.example.gemgemgen.analysis.android

import com.example.gemgemgen.analysis.domain.GrokQuotaPolicy
import com.example.gemgemgen.core.credential.domain.AnalysisException
import com.example.gemgemgen.analysis.usecase.GrokAuthGateway
import com.example.gemgemgen.analysis.usecase.GrokAuthSession
import com.example.gemgemgen.analysis.usecase.GrokDeviceLoginChallenge
import com.example.gemgemgen.analysis.usecase.GrokQuotaInfo
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * xAI device-code OAuth (progrok / Hermes / OpenClaw 계열 public client).
 */
class AndroidGrokOAuthGateway(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : GrokAuthGateway {

    override suspend fun startDeviceLogin(): GrokDeviceLoginChallenge =
        executeWithNetworkErrorHandling("Grok 로그인") {
            val discovery = fetchDiscovery()
            val deviceEndpoint = discovery.deviceAuthorizationEndpoint
                ?: throw AnalysisException("xAI device code 로그인을 지원하지 않습니다.")

            val body = formBody(
                "client_id" to CLIENT_ID,
                "scope" to SCOPE
            )
            val response = postForm(deviceEndpoint, body)
            if (response.code !in 200..299) {
                throw AnalysisException("Grok 로그인 시작에 실패했습니다. (${response.code})")
            }
            val root = analysisJson.parseToJsonElement(response.body).jsonObject
            val deviceCode = root.string("device_code")
                ?: throw AnalysisException("Grok 로그인 응답이 올바르지 않습니다.")
            val userCode = root.string("user_code")
                ?: throw AnalysisException("Grok 로그인 응답이 올바르지 않습니다.")
            val verificationUri = root.string("verification_uri")
                ?: throw AnalysisException("Grok 로그인 URL을 받지 못했습니다.")
            GrokDeviceLoginChallenge(
                deviceCode = deviceCode,
                userCode = userCode,
                verificationUri = verificationUri,
                verificationUriComplete = root.string("verification_uri_complete"),
                expiresInSeconds = root.string("expires_in")?.toIntOrNull() ?: 900,
                intervalSeconds = root.string("interval")?.toIntOrNull() ?: 5,
                tokenEndpoint = discovery.tokenEndpoint
            )
        }

    override suspend fun pollDeviceLogin(challenge: GrokDeviceLoginChallenge): GrokAuthSession? =
        executeWithNetworkErrorHandling("Grok 로그인 확인") {
            val body = formBody(
                "grant_type" to DEVICE_GRANT,
                "client_id" to CLIENT_ID,
                "device_code" to challenge.deviceCode
            )
            val response = postForm(challenge.tokenEndpoint, body)
            if (response.code in 200..299) {
                return@executeWithNetworkErrorHandling parseTokenResponse(response.body, challenge.tokenEndpoint)
            }
            val error = parseOAuthError(response.body)
            when (error) {
                "authorization_pending" -> null
                "slow_down" -> throw AnalysisException("slow_down")
                "access_denied", "authorization_denied" ->
                    throw AnalysisException("로그인이 거부되었습니다.")
                "expired_token" ->
                    throw AnalysisException("로그인 코드가 만료되었습니다. 다시 시도해주세요.")
                else -> throw AnalysisException(
                    extractJsonErrorMessage(response.body)
                        .ifBlank { "Grok 로그인 확인에 실패했습니다. (${response.code})" }
                )
            }
        }

    override suspend fun refreshSession(session: GrokAuthSession): GrokAuthSession =
        executeWithNetworkErrorHandling("Grok 세션 갱신") {
            val endpoint = session.tokenEndpoint
                ?: throw AnalysisException("Grok 세션 갱신 정보가 없습니다.")
            val refreshToken = session.refreshToken
                ?: throw AnalysisException("Grok 세션 갱신 정보가 없습니다.")
            val body = formBody(
                "grant_type" to "refresh_token",
                "client_id" to CLIENT_ID,
                "refresh_token" to refreshToken
            )
            val response = postForm(endpoint, body)
            if (response.code == 403) {
                throw AnalysisException(
                    "Grok 구독 권한으로 API를 사용할 수 없습니다. (403) Gemini로 전환해 주세요."
                )
            }
            if (response.code !in 200..299) {
                throw AnalysisException(
                    extractJsonErrorMessage(response.body)
                        .ifBlank { "Grok 세션 갱신에 실패했습니다. (${response.code})" }
                )
            }
            val refreshed = parseTokenResponse(response.body, endpoint)
            refreshed.copy(
                refreshToken = refreshed.refreshToken ?: session.refreshToken,
                accountPreview = refreshed.accountPreview.ifBlank { session.accountPreview }
            )
        }

    internal suspend fun <T> executeWithNetworkErrorHandling(
        serviceName: String,
        serverLabel: String = "xAI 인증 서버",
        timeoutMillis: Int = READ_TIMEOUT_MS,
        block: suspend () -> T
    ): T = withContext(ioDispatcher) {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: AnalysisException) {
            throw error
        } catch (error: Exception) {
            throw AnalysisException(
                formatAnalysisNetworkError(
                    error = error,
                    serviceName = serviceName,
                    serverLabel = serverLabel,
                    timeoutMillis = timeoutMillis
                )
            )
        }
    }

    private fun parseTokenResponse(body: String, tokenEndpoint: String): GrokAuthSession {
        val root = analysisJson.parseToJsonElement(body).jsonObject
        val accessToken = root.string("access_token")
            ?: throw AnalysisException("Grok 토큰 응답이 올바르지 않습니다.")
        val refreshToken = root.string("refresh_token")
        val expiresIn = root.string("expires_in")?.toLongOrNull()
        val idToken = root.string("id_token")
        val preview = emailFromIdToken(idToken)
            ?: "****${accessToken.takeLast(4)}"
        return GrokAuthSession(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresAtMillis = expiresIn?.let { System.currentTimeMillis() + it * 1000L },
            tokenEndpoint = tokenEndpoint,
            accountPreview = preview
        )
    }

    private fun emailFromIdToken(idToken: String?): String? {
        if (idToken.isNullOrBlank()) return null
        return runCatching {
            val parts = idToken.split(".")
            if (parts.size < 2) return null
            val payload = String(
                android.util.Base64.decode(
                    parts[1],
                    android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
                ),
                Charsets.UTF_8
            )
            analysisJson.parseToJsonElement(payload).jsonObject.string("email")
        }.getOrNull()
    }

    private data class Discovery(
        val tokenEndpoint: String,
        val deviceAuthorizationEndpoint: String?
    )

    private suspend fun fetchDiscovery(): Discovery {
        val response = get(DISCOVERY_URL)
        if (response.code !in 200..299) {
            throw AnalysisException("Grok 로그인 서버 정보를 가져오지 못했습니다.")
        }
        val root = analysisJson.parseToJsonElement(response.body).jsonObject
        val tokenEndpoint = requireTrustedEndpoint(
            root.string("token_endpoint"),
            "token_endpoint"
        )
        val deviceEndpoint = root.string("device_authorization_endpoint")?.let {
            requireTrustedEndpoint(it, "device_authorization_endpoint")
        }
        return Discovery(
            tokenEndpoint = tokenEndpoint,
            deviceAuthorizationEndpoint = deviceEndpoint
        )
    }

    private fun requireTrustedEndpoint(url: String?, label: String): String {
        if (url.isNullOrBlank()) {
            throw AnalysisException("Grok OAuth $label 이(가) 없습니다.")
        }
        val parsed = runCatching { URL(url) }.getOrNull()
            ?: throw AnalysisException("Grok OAuth $label 이(가) 올바르지 않습니다.")
        if (parsed.protocol != "https") {
            throw AnalysisException("Grok OAuth $label 이(가) 안전하지 않습니다.")
        }
        val host = parsed.host.orEmpty()
        if (host != "x.ai" && !host.endsWith(".x.ai")) {
            throw AnalysisException("Grok OAuth $label 호스트가 허용되지 않습니다.")
        }
        return url
    }

    private suspend fun get(url: String): AnalysisHttpResponse {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
            .build()
        return executeOkHttpRequest(
            request = request,
            connectTimeoutMillis = CONNECT_TIMEOUT_MS,
            readTimeoutMillis = READ_TIMEOUT_MS
        )
    }

    private suspend fun postForm(url: String, body: String): AnalysisHttpResponse {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .post(body.toRequestBody(FORM_MEDIA_TYPE))
            .build()
        return executeOkHttpRequest(
            request = request,
            connectTimeoutMillis = CONNECT_TIMEOUT_MS,
            readTimeoutMillis = READ_TIMEOUT_MS
        )
    }

    private fun formBody(vararg pairs: Pair<String, String>): String {
        return pairs.joinToString("&") { (key, value) ->
            "${URLEncoder.encode(key, Charsets.UTF_8.name())}=" +
                URLEncoder.encode(value, Charsets.UTF_8.name())
        }
    }

    private fun parseOAuthError(body: String): String {
        return runCatching {
            analysisJson.parseToJsonElement(body).jsonObject.string("error").orEmpty()
        }.getOrDefault("")
    }

    private fun kotlinx.serialization.json.JsonObject.string(key: String): String? {
        return this[key]?.jsonPrimitive?.content
    }

    override suspend fun fetchQuota(accessToken: String): GrokQuotaInfo =
        executeWithNetworkErrorHandling(
            serviceName = "Grok 크레딧 조회",
            serverLabel = "Grok 서버",
            timeoutMillis = BILLING_TIMEOUT_MS
        ) {
            val request = Request.Builder()
                .url(BILLING_URL)
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "application/json")
                .get()
                .build()
            val (code, body) = executeOkHttpRequest(
                request = request,
                connectTimeoutMillis = BILLING_TIMEOUT_MS,
                readTimeoutMillis = BILLING_TIMEOUT_MS
            )

            if (code !in 200..299) {
                val detail = extractJsonErrorMessage(body)
                throw AnalysisException(
                    "Grok 크레딧 정보를 가져오지 못했습니다. ($code)${if (detail.isNotBlank()) ": $detail" else ""}"
                )
            }

            val root = analysisJson.parseToJsonElement(body).jsonObject
            val config = root["config"]?.jsonObject
                ?: throw AnalysisException("Grok 크레딧 응답 형식이 올바르지 않습니다.")
            val limit = config["monthlyLimit"]?.jsonObject?.valNumber()
                ?: throw AnalysisException("Grok 크레딧 한도 정보가 없습니다.")
            val used = config["used"]?.jsonObject?.valNumber()
                ?: throw AnalysisException("Grok 크레딧 사용량 정보가 없습니다.")

            GrokQuotaInfo(
                remainingPercent = GrokQuotaPolicy.remainingPercent(used = used, limit = limit)
            )
        }

    private fun kotlinx.serialization.json.JsonObject.valNumber(): Long? {
        val raw = this["val"]?.jsonPrimitive?.content ?: return null
        return raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
    }

    private companion object {
        // public Grok CLI client (progrok / Hermes / OpenClaw 계열, MIT)
        const val CLIENT_ID = "b1a00492-073a-47ea-816f-4c329264a828"
        const val SCOPE = "openid profile email offline_access grok-cli:access api:access"
        const val DISCOVERY_URL = "https://auth.x.ai/.well-known/openid-configuration"
        const val DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        const val BILLING_URL = "https://cli-chat-proxy.grok.com/v1/billing"
        const val BILLING_TIMEOUT_MS = 10_000
    }
}
