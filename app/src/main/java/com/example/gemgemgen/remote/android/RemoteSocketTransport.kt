// 역할: 원격 송수신 TCP 소켓 생성, 줄 단위 JSON 요청·응답, 고속 핑 프로브 및 고정 기본 포트 폴백 탐색을 캡슐화합니다.
package com.example.gemgemgen.remote.android

import com.example.gemgemgen.core.SharedDefaults
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

internal object RemoteSocketTransport {
    fun openSocket(
        target: RemoteEndpoint,
        connectTimeoutMillis: Int = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
        readTimeoutMillis: Int = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS
    ): Socket = openSocket(
        host = target.address,
        port = target.port,
        connectTimeoutMillis = connectTimeoutMillis,
        readTimeoutMillis = readTimeoutMillis
    )

    fun openSocket(
        host: InetAddress,
        port: Int,
        connectTimeoutMillis: Int,
        readTimeoutMillis: Int
    ): Socket {
        return Socket().apply {
            keepAlive = true
            tcpNoDelay = true
            connect(InetSocketAddress(host, port), connectTimeoutMillis)
            soTimeout = readTimeoutMillis
        }
    }

    fun requestOnce(
        target: RemoteEndpoint,
        request: RemoteProtocolMessage,
        timeoutMillis: Int = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
        readResponse: Boolean = true
    ): Result<String?> = runCatching {
        openSocket(target, readTimeoutMillis = timeoutMillis).use { socket ->
            sendMessage(socket, request)
            if (readResponse) {
                readLine(socket)
            } else {
                null
            }
        }
    }

    inline fun <reified T : RemoteProtocolMessage> decodeOnce(
        target: RemoteEndpoint,
        request: RemoteProtocolMessage,
        timeoutMillis: Int = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS
    ): T? = requestOnce(target, request, timeoutMillis = timeoutMillis)
        .getOrNull()
        ?.let { RemoteAutomationProtocol.decode(it) as? T }

    fun ping(
        host: InetAddress,
        port: Int,
        senderId: String,
        reconnect: Boolean,
        timeoutMillis: Int = RemoteAutomationProtocol.FAST_PROBE_TIMEOUT_MS
    ): RemoteProtocolMessage.PingResult? {
        val line = runCatching {
            openSocket(
                host = host,
                port = port,
                connectTimeoutMillis = timeoutMillis,
                readTimeoutMillis = timeoutMillis
            ).use { socket ->
                sendMessage(
                    socket,
                    RemoteProtocolMessage.PingRequest(
                        senderId = senderId,
                        reconnect = reconnect
                    )
                )
                readLine(socket)
            }
        }.getOrNull() ?: return null
        return RemoteAutomationProtocol.decode(line) as? RemoteProtocolMessage.PingResult
    }

    /** 지정 포트로 먼저 핑을 시도하고 실패 시 고정 기본 포트(DEFAULT_RECEIVER_PORT)로 1회 폴백 프로브합니다. */
    fun pingOrDefaultPort(
        host: InetAddress,
        port: Int,
        senderId: String,
        reconnect: Boolean,
        timeoutMillis: Int = RemoteAutomationProtocol.FAST_PROBE_TIMEOUT_MS
    ): Pair<Int, RemoteProtocolMessage.PingResult>? {
        ping(host, port, senderId, reconnect, timeoutMillis)?.let { return port to it }
        if (port != SharedDefaults.DEFAULT_RECEIVER_PORT) {
            ping(host, SharedDefaults.DEFAULT_RECEIVER_PORT, senderId, reconnect, timeoutMillis)?.let {
                return SharedDefaults.DEFAULT_RECEIVER_PORT to it
            }
        }
        return null
    }

    fun sendMessage(socket: Socket, message: RemoteProtocolMessage) {
        PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true)
            .println(RemoteAutomationProtocol.encode(message))
    }

    fun readLine(socket: Socket): String? {
        return BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8)).readLine()
    }

    fun newWriter(socket: Socket): PrintWriter {
        return PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true)
    }

    fun newReader(socket: Socket): BufferedReader {
        return BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
    }
}
