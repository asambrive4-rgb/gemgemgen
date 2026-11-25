// 역할: Grok 분석 및 OAuth 게이트웨이의 IO 디스패처 전환(Main-Safety)과 코루틴 취소 전파를 검증합니다.
package com.example.gemgemgen.analysis.android

import com.example.gemgemgen.analysis.usecase.GrokAuthSession
import com.example.gemgemgen.analysis.usecase.GrokDeviceLoginChallenge
import com.example.gemgemgen.core.credential.domain.AnalysisException
import com.example.gemgemgen.core.credential.domain.AnalysisPromptPayload
import com.example.gemgemgen.core.credential.domain.AnalysisProvider
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidGrokGatewaysTest {

    private class CancellingRecordingDispatcher(
        private val reason: String
    ) : CoroutineDispatcher() {
        var dispatchCount: Int = 0
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatchCount++
            context.cancel(CancellationException(reason))
            block.run()
        }
    }

    @Test
    fun `Grok 분석 게이트웨이 analyze는 ioDispatcher로 전환하고 CancellationException을 전파한다`() {
        val dispatcher = CancellingRecordingDispatcher("cancelled-grok-analyze")
        val gateway = AndroidGrokAnalysisGateway(ioDispatcher = dispatcher)
        val payload = AnalysisPromptPayload(
            systemInstruction = "system",
            userPrompt = "user",
            responseSchema = buildJsonObject {}
        )

        val ex = assertThrows(CancellationException::class.java) {
            runBlocking {
                gateway.analyze(
                    apiKey = "token",
                    modelId = "grok-4.5",
                    payload = payload,
                    provider = AnalysisProvider.GROK
                )
            }
        }

        assertEquals(1, dispatcher.dispatchCount)
        assertEquals("cancelled-grok-analyze", ex.message)
    }

    @Test
    fun `Grok OAuth startDeviceLogin은 ioDispatcher로 전환하고 CancellationException을 전파한다`() {
        val dispatcher = CancellingRecordingDispatcher("cancelled-start-login")
        val gateway = AndroidGrokOAuthGateway(ioDispatcher = dispatcher)

        val ex = assertThrows(CancellationException::class.java) {
            runBlocking {
                gateway.startDeviceLogin()
            }
        }

        assertEquals(1, dispatcher.dispatchCount)
        assertEquals("cancelled-start-login", ex.message)
    }

    @Test
    fun `Grok OAuth pollDeviceLogin은 ioDispatcher로 전환하고 CancellationException을 전파한다`() {
        val dispatcher = CancellingRecordingDispatcher("cancelled-poll-login")
        val gateway = AndroidGrokOAuthGateway(ioDispatcher = dispatcher)
        val challenge = GrokDeviceLoginChallenge(
            deviceCode = "dev-code",
            userCode = "USR-123",
            verificationUri = "https://auth.x.ai/device",
            verificationUriComplete = null,
            expiresInSeconds = 600,
            intervalSeconds = 5,
            tokenEndpoint = "https://auth.x.ai/oauth2/token"
        )

        val ex = assertThrows(CancellationException::class.java) {
            runBlocking {
                gateway.pollDeviceLogin(challenge)
            }
        }

        assertEquals(1, dispatcher.dispatchCount)
        assertEquals("cancelled-poll-login", ex.message)
    }

    @Test
    fun `Grok OAuth refreshSession은 주입된 IO 스레드에서 실행되고 검증 예외를 유지한다`() {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "grok-oauth-test-io")
        }
        try {
            val ioDispatcher = executor.asCoroutineDispatcher()
            val gateway = AndroidGrokOAuthGateway(ioDispatcher = ioDispatcher)
            val invalidSession = GrokAuthSession(
                accessToken = "access",
                refreshToken = null,
                expiresAtMillis = null,
                tokenEndpoint = null,
                accountPreview = "user@x.ai"
            )

            val ex = assertThrows(AnalysisException::class.java) {
                runBlocking {
                    gateway.refreshSession(invalidSession)
                }
            }
            assertEquals("Grok 세션 갱신 정보가 없습니다.", ex.message)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `Grok OAuth fetchQuota는 ioDispatcher로 전환하고 CancellationException을 전파한다`() {
        val dispatcher = CancellingRecordingDispatcher("cancelled-fetch-quota")
        val gateway = AndroidGrokOAuthGateway(ioDispatcher = dispatcher)

        val ex = assertThrows(CancellationException::class.java) {
            runBlocking {
                gateway.fetchQuota("access-token")
            }
        }

        assertEquals(1, dispatcher.dispatchCount)
        assertEquals("cancelled-fetch-quota", ex.message)
    }

    @Test
    fun `executeWithNetworkErrorHandling은 주입된 IO 스레드에서 실행하고 CancellationException을 삼키지 않는다`() {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "grok-oauth-worker-io")
        }
        try {
            val ioDispatcher = executor.asCoroutineDispatcher()
            val gateway = AndroidGrokOAuthGateway(ioDispatcher = ioDispatcher)

            var executedThreadName: String? = null
            val result = runBlocking {
                gateway.executeWithNetworkErrorHandling("Grok 테스트") {
                    executedThreadName = Thread.currentThread().name
                    "ok"
                }
            }
            assertEquals("ok", result)
            assertTrue(
                "주입된 IO 스레드에서 실행되어야 합니다: $executedThreadName",
                executedThreadName.orEmpty().startsWith("grok-oauth-worker-io")
            )

            val cancelEx = assertThrows(CancellationException::class.java) {
                runBlocking {
                    gateway.executeWithNetworkErrorHandling<Unit>("Grok 테스트") {
                        throw CancellationException("inner-cancel")
                    }
                }
            }
            assertEquals("inner-cancel", cancelEx.message)

            val timeoutEx = assertThrows(AnalysisException::class.java) {
                runBlocking {
                    gateway.executeWithNetworkErrorHandling<Unit>(
                        serviceName = "Grok 크레딧 조회",
                        serverLabel = "Grok 서버",
                        timeoutMillis = 10_000
                    ) {
                        throw SocketTimeoutException("Read timed out")
                    }
                }
            }
            assertTrue(timeoutEx.message.orEmpty().contains("10초"))
        } finally {
            executor.shutdownNow()
        }
    }
}
