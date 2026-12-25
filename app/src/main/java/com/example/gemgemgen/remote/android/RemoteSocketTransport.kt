// 역할: 원격 송수신 TCP 소켓 생성(Wi-Fi 네트워크 바인딩 지원), 엄격한 UTF-8 줄 단위 쓰기·읽기, 고속 핑 프로브, 기본 포트 폴백 및 로컬 IPv4/IPv6 주소 검증을 캡슐화합니다.
package com.example.gemgemgen.remote.android

import android.net.Network
import com.example.gemgemgen.core.SharedDefaults
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

internal object RemoteSocketTransport {
    fun openSocket(
        target: RemoteEndpoint,
        connectTimeoutMillis: Int = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
        readTimeoutMillis: Int = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
        wifiNetwork: Network? = null
    ): Socket = openSocket(
        host = target.address,
        port = target.port,
        connectTimeoutMillis = connectTimeoutMillis,
        readTimeoutMillis = readTimeoutMillis,
        wifiNetwork = wifiNetwork
    )

    fun openSocket(
        host: InetAddress,
        port: Int,
        connectTimeoutMillis: Int,
        readTimeoutMillis: Int,
        wifiNetwork: Network? = null
    ): Socket {
        val socket = if (wifiNetwork != null) {
            runCatching { wifiNetwork.socketFactory.createSocket() }.getOrElse { Socket() }
        } else {
            Socket()
        }
        return socket.apply {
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
        readResponse: Boolean = true,
        wifiNetwork: Network? = null
    ): Result<String?> = runCatching {
        openSocket(
            target = target,
            readTimeoutMillis = timeoutMillis,
            wifiNetwork = wifiNetwork
        ).use { socket ->
            writeLineStrict(socket, request)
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
        timeoutMillis: Int = RemoteAutomationProtocol.SOCKET_TIMEOUT_MS,
        wifiNetwork: Network? = null
    ): T? = requestOnce(
        target = target,
        request = request,
        timeoutMillis = timeoutMillis,
        wifiNetwork = wifiNetwork
    )
        .getOrNull()
        ?.let { RemoteAutomationProtocol.decode(it) as? T }

    fun ping(
        host: InetAddress,
        port: Int,
        senderId: String,
        reconnect: Boolean,
        timeoutMillis: Int = RemoteAutomationProtocol.FAST_PROBE_TIMEOUT_MS,
        wifiNetwork: Network? = null
    ): RemoteProtocolMessage.PingResult? {
        val line = runCatching {
            openSocket(
                host = host,
                port = port,
                connectTimeoutMillis = timeoutMillis,
                readTimeoutMillis = timeoutMillis,
                wifiNetwork = wifiNetwork
            ).use { socket ->
                writeLineStrict(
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

    /** 지정 포트로 먼저 핑을 시도하고 실패 시 지정한 기본 포트(defaultPort)로 1회 폴백 프로브합니다. */
    fun pingOrDefaultPort(
        host: InetAddress,
        port: Int,
        senderId: String,
        reconnect: Boolean,
        timeoutMillis: Int = RemoteAutomationProtocol.FAST_PROBE_TIMEOUT_MS,
        defaultPort: Int = SharedDefaults.DEFAULT_RECEIVER_PORT,
        wifiNetwork: Network? = null
    ): Pair<Int, RemoteProtocolMessage.PingResult>? {
        ping(host, port, senderId, reconnect, timeoutMillis, wifiNetwork)?.let { return port to it }
        if (port != defaultPort) {
            ping(host, defaultPort, senderId, reconnect, timeoutMillis, wifiNetwork)?.let {
                return defaultPort to it
            }
        }
        return null
    }

    /** IOException을 삼키지 않고 UTF-8 줄 단위 JSON을 소켓 출력 스트림에 직접 쓰고 flush합니다. */
    fun writeLineStrict(socket: Socket, message: RemoteProtocolMessage) {
        val payload = (RemoteAutomationProtocol.encode(message) + "\n").toByteArray(Charsets.UTF_8)
        val out = socket.getOutputStream()
        out.write(payload)
        out.flush()
    }

    fun sendMessage(socket: Socket, message: RemoteProtocolMessage) {
        writeLineStrict(socket, message)
    }

    fun isLocalAddress(socket: Socket): Boolean {
        val address = socket.inetAddress ?: return false
        return address.isSiteLocalAddress ||
            address.isLinkLocalAddress ||
            address.isLoopbackAddress ||
            isIpv6UniqueLocal(address)
    }

    private fun isIpv6UniqueLocal(address: InetAddress): Boolean {
        if (address !is Inet6Address) return false
        val bytes = address.address
        return bytes.isNotEmpty() && (bytes[0].toInt() and 0xfe) == 0xfc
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
