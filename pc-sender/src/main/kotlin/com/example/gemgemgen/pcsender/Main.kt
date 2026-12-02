// 역할: PC 송신기 로컬 서버의 진입점으로 인자 파싱, 로그 파일 설정, 의존성 조립 및 안전한 종료 훅을 구성합니다.
package com.example.gemgemgen.pcsender

import com.example.gemgemgen.core.SharedDefaults
import com.example.gemgemgen.pcsender.infra.JmdnsReceiverDiscoveryGateway
import com.example.gemgemgen.pcsender.infra.JsonFilePcSenderConfigStore
import com.example.gemgemgen.pcsender.infra.TcpReceiverTransportGateway
import com.example.gemgemgen.pcsender.usecase.PcSenderCoordinator
import com.example.gemgemgen.pcsender.web.LocalWebServer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking

private data class LaunchArgs(
    val port: Int,
    val dataDir: Path
)

private fun parseArgs(args: Array<String>): LaunchArgs {
    var port = SharedDefaults.DEFAULT_PC_WEB_PORT
    var dataDir = Paths.get("pc-sender", "data")
    var i = 0
    while (i < args.size) {
        when (args[i]) {
            "--port" -> {
                val next = args.getOrNull(i + 1)?.toIntOrNull()
                if (next != null && next in 1..65535) {
                    port = next
                    i += 2
                    continue
                }
            }
            "--data-dir" -> {
                val next = args.getOrNull(i + 1)
                if (!next.isNullOrBlank()) {
                    dataDir = Paths.get(next)
                    i += 2
                    continue
                }
            }
        }
        i += 1
    }
    return LaunchArgs(port = port, dataDir = dataDir.toAbsolutePath().normalize())
}

fun main(args: Array<String>) {
    val parsed = parseArgs(args)
    Files.createDirectories(parsed.dataDir)
    val logFile = parsed.dataDir.resolve("pc-sender.log")
    val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    val logLock = Any()

    val log: (String) -> Unit = { message ->
        val line = "[${LocalDateTime.now().format(formatter)}] $message\n"
        synchronized(logLock) {
            runCatching {
                Files.writeString(
                    logFile,
                    line,
                    Charsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
                )
            }
        }
        println(line.trimEnd())
    }

    val shutdownLatch = CountDownLatch(1)
    val shuttingDown = AtomicBoolean(false)

    val configStore = JsonFilePcSenderConfigStore(parsed.dataDir)
    val discovery = JmdnsReceiverDiscoveryGateway(logger = log)
    val transport = TcpReceiverTransportGateway()
    val coordinator = PcSenderCoordinator(
        discovery = discovery,
        transport = transport,
        configStore = configStore
    )

    val triggerShutdown: () -> Unit = {
        if (shuttingDown.compareAndSet(false, true)) {
            log("PC 송신기 종료 요청 처리 중...")
            shutdownLatch.countDown()
        }
    }

    val webServer = LocalWebServer(
        port = parsed.port,
        coordinator = coordinator,
        onShutdownRequested = triggerShutdown,
        logger = log
    )

    Runtime.getRuntime().addShutdownHook(
        Thread {
            if (shuttingDown.compareAndSet(false, true)) {
                runCatching { webServer.close() }
                runCatching { coordinator.close() }
                shutdownLatch.countDown()
            }
        }
    )

    try {
        runBlocking { coordinator.start() }
        webServer.start()
        log("GemGemGen PC 송신기가 준비되었습니다. http://127.0.0.1:${webServer.actualPort}")
        shutdownLatch.await()
    } catch (error: Exception) {
        log("PC 송신기 시작 실패: ${error.message}")
        throw error
    } finally {
        runCatching { webServer.close() }
        runCatching { coordinator.close() }
        log("GemGemGen PC 송신기가 종료되었습니다.")
    }
}
