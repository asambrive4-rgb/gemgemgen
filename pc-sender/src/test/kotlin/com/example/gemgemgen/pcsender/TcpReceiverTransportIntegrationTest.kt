// 역할: 실제 로컬 TCP 루프백 소켓을 통해 핑 스냅샷, 관찰 구독, detachOnDisconnect 실행, 실시간 반복 횟수 변경 및 중지 통신을 검증합니다.
package com.example.gemgemgen.pcsender

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.pcsender.infra.TcpReceiverTransportGateway
import com.example.gemgemgen.remote.domain.RemoteAutomationRequest
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TcpReceiverTransportIntegrationTest {
    @Test
    fun loopbackSocket_roundTripsPingObserveDetachRunRepeatAndCancel() = runBlocking {
        val receivedMessages = CopyOnWriteArrayList<RemoteProtocolMessage>()
        val observeReady = CompletableDeferred<Unit>()
        val server = ServerSocket(0)
        val port = server.localPort
        val gateway = TcpReceiverTransportGateway()

        val serverThread = Thread {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    client.use { socket ->
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                        val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true)
                        val line = reader.readLine() ?: return@use
                        val msg = RemoteAutomationProtocol.decode(line) ?: return@use
                        receivedMessages.add(msg)
                        when (msg) {
                            is RemoteProtocolMessage.PingRequest -> {
                                writer.println(
                                    RemoteAutomationProtocol.encode(
                                        RemoteProtocolMessage.PingResult(
                                            receiverId = "phone-1",
                                            deviceName = "GemGemGen Galaxy S25 FE",
                                            ready = true,
                                            activeRequestId = "prev-1",
                                            activeState = AutomationRunState.Running("진행 중", 2, 5),
                                            activeTargetApp = AutomationTargetApp.GEMINI,
                                            activeRepeatCount = 5
                                        )
                                    )
                                )
                            }
                            is RemoteProtocolMessage.ObserveRequest -> {
                                writer.println(
                                    RemoteAutomationProtocol.encode(
                                        RemoteProtocolMessage.StateUpdate(
                                            requestId = "prev-1",
                                            state = AutomationRunState.Running("관찰 스냅샷", 2, 5)
                                        )
                                    )
                                )
                                observeReady.complete(Unit)
                                runCatching { while (socket.getInputStream().read() != -1) {} }
                            }
                            is RemoteProtocolMessage.RunRequest -> {
                                writer.println(
                                    RemoteAutomationProtocol.encode(
                                        RemoteProtocolMessage.StateUpdate(
                                            requestId = msg.request.requestId,
                                            state = AutomationRunState.Running("수락됨", 1, 3)
                                        )
                                    )
                                )
                                writer.println(
                                    RemoteAutomationProtocol.encode(
                                        RemoteProtocolMessage.StateUpdate(
                                            requestId = msg.request.requestId,
                                            state = AutomationRunState.Success
                                        )
                                    )
                                )
                            }
                            else -> Unit
                        }
                    }
                }.start()
            }
        }.apply { isDaemon = true; start() }

        try {
            val ping = gateway.ping("127.0.0.1", port, "pc-1", reconnect = true)
            assertNotNull(ping)
            assertEquals("phone-1", ping?.receiverId)
            assertEquals("prev-1", ping?.activeRequestId)

            val observed = CopyOnWriteArrayList<RemoteProtocolMessage>()
            val obsJob = launch {
                gateway.observe("127.0.0.1", port, "pc-1") { observed.add(it) }
            }
            withTimeout(3_000) { observeReady.await() }
            withTimeout(3_000) {
                while (observed.isEmpty()) kotlinx.coroutines.delay(20)
            }
            obsJob.cancelAndJoin()

            val runUpdates = CopyOnWriteArrayList<RemoteProtocolMessage.StateUpdate>()
            val runRes = gateway.sendRun(
                host = "127.0.0.1",
                port = port,
                senderId = "pc-1",
                request = RemoteAutomationRequest(
                    requestId = "run-korean",
                    promptTemplate = "한글 프롬프트 테스트",
                    repeatCountText = "3",
                    targetApp = AutomationTargetApp.GEMINI
                ),
                detachOnDisconnect = true
            ) { runUpdates.add(it) }
            assertTrue(runRes.isSuccess)
            assertEquals(2, runUpdates.size)
            assertTrue(receivedMessages.any { it is RemoteProtocolMessage.RunRequest && it.detachOnDisconnect && it.request.promptTemplate == "한글 프롬프트 테스트" })

            assertTrue(gateway.updateRepeatCount("127.0.0.1", port, "pc-1", "run-korean", 7).isSuccess)
            assertTrue(gateway.cancel("127.0.0.1", port, "pc-1", "run-korean").isSuccess)
            withTimeout(2_000) {
                while (!receivedMessages.any { it is RemoteProtocolMessage.CancelRequest }) {
                    kotlinx.coroutines.delay(20)
                }
            }
            assertTrue(receivedMessages.any { it is RemoteProtocolMessage.UpdateRepeatCountRequest && it.repeatCount == 7 })
        } finally {
            server.close()
            serverThread.join(1000)
        }
    }
}
