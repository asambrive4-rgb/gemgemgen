// 역할: PC 로컬 루프백(127.0.0.1) HTTP·SSE 서버를 열어 정적 웹 UI 제공 및 브라우저의 송신 제어·원격 유지보수·Gemini 계정 관리 요청을 코디네이터로 전달합니다.
package com.example.gemgemgen.pcsender.web

import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.pcsender.domain.AccountImportMode
import com.example.gemgemgen.pcsender.domain.PcGeminiAccountGroup
import com.example.gemgemgen.pcsender.domain.PcSenderSnapshot
import com.example.gemgemgen.pcsender.usecase.PcSenderCoordinator
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class ActionResponseDto(
    val ok: Boolean,
    val message: String = ""
)

@Serializable
private data class HealthResponseDto(
    val ok: Boolean,
    val port: Int
)

@Serializable
private data class SelectDeviceReq(val deviceId: String = "")

@Serializable
private data class AddManualDeviceReq(val address: String = "")

@Serializable
private data class RemoveManualDeviceReq(val deviceId: String = "")

@Serializable
private data class StartAutomationReq(
    val prompt: String = "",
    val repeatCountText: String = "",
    val targetApp: String = "gemini",
    val flowImageCount: Int = 4
)

@Serializable
private data class UpdateRepeatCountReq(val repeatCount: Int = 10)

@Serializable
private data class UpdatePreferencesReq(
    val themeMode: String? = null,
    val targetApp: String? = null,
    val repeatCountText: String? = null,
    val flowImageCount: Int? = null
)

@Serializable
private data class SwitchAccountReq(val accountId: String = "")

@Serializable
private data class AddGeminiAccountReq(
    val alias: String = "",
    val email: String = "",
    val group: String = "MAIN"
)

@Serializable
private data class UpdateGeminiAccountReq(
    val accountId: String = "",
    val alias: String = "",
    val email: String = "",
    val group: String = "MAIN"
)

@Serializable
private data class DeleteGeminiAccountReq(val accountId: String = "")

@Serializable
private data class ToggleExhaustedReq(
    val accountId: String = "",
    val isExhausted: Boolean = false
)

@Serializable
private data class MoveAccountGroupReq(
    val accountId: String = "",
    val group: String = "MAIN"
)

@Serializable
private data class ImportAccountsReq(
    val rawJson: String = "",
    val mode: String = "MERGE"
)

class LocalWebServer(
    private val port: Int,
    private val coordinator: PcSenderCoordinator,
    private val onShutdownRequested: () -> Unit,
    private val logger: (String) -> Unit = {}
) : Closeable {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sseClients = CopyOnWriteArrayList<LinkedBlockingQueue<String>>()
    private var sseCollectorJob: Job? = null
    private var executor: ExecutorService? = null
    private var server: HttpServer? = null
    @Volatile private var closed = false

    val actualPort: Int
        get() = server?.address?.port ?: port

    fun start() {
        val pool = Executors.newCachedThreadPool()
        executor = pool
        val httpServer = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)
        httpServer.executor = pool
        registerRoutes(httpServer)
        sseCollectorJob = scope.launch {
            coordinator.snapshot.collect { snap ->
                broadcastSnapshot(snap)
            }
        }
        httpServer.start()
        server = httpServer
        logger("로컬 웹 서버 시작: http://127.0.0.1:${actualPort}")
    }

    private fun registerRoutes(httpServer: HttpServer) {
        httpServer.createContext("/") { ex ->
            when (ex.requestURI.path) {
                "/", "/index.html" -> serveStatic(ex, "/web/index.html", "text/html; charset=utf-8")
                "/styles.css" -> serveStatic(ex, "/web/styles.css", "text/css; charset=utf-8")
                "/app.js" -> serveStatic(ex, "/web/app.js", "application/javascript; charset=utf-8")
                "/favicon.svg" -> serveStatic(ex, "/web/favicon.svg", "image/svg+xml; charset=utf-8")
                else -> sendText(ex, 404, "Not Found", "text/plain; charset=utf-8")
            }
        }
        httpServer.createContext("/api/health") { ex ->
            if (!requireMethod(ex, "GET")) return@createContext
            sendJson(ex, 200, HealthResponseDto(ok = true, port = actualPort))
        }
        httpServer.createContext("/api/state") { ex ->
            if (!requireMethod(ex, "GET")) return@createContext
            sendJson(ex, 200, coordinator.snapshot.value)
        }
        httpServer.createContext("/api/events") { ex ->
            if (!requireMethod(ex, "GET")) return@createContext
            handleSse(ex)
        }
        httpServer.createContext("/api/devices/refresh") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            runBlocking { coordinator.refreshDevices() }
            sendJson(ex, 200, ActionResponseDto(ok = true))
        }
        httpServer.createContext("/api/devices/select") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            val req = readJson<SelectDeviceReq>(ex)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("잘못된 요청 형식입니다."))
            sendActionResult(ex, runBlocking { coordinator.selectDevice(req.deviceId) })
        }
        httpServer.createContext("/api/devices/manual") { ex ->
            when (ex.requestMethod.uppercase()) {
                "POST" -> {
                    val req = readJson<AddManualDeviceReq>(ex)
                        ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("잘못된 요청 형식입니다."))
                    sendActionResult(ex, runBlocking { coordinator.addManualDevice(req.address) })
                }
                "DELETE" -> {
                    val queryId = queryParam(ex.requestURI.rawQuery, "deviceId")
                    val bodyId = readJson<RemoveManualDeviceReq>(ex)?.deviceId
                    val targetId = queryId?.takeIf(String::isNotBlank) ?: bodyId.orEmpty()
                    sendActionResult(ex, runBlocking { coordinator.removeManualDevice(targetId) })
                }
                else -> sendJson(ex, 405, ActionResponseDto(ok = false, message = "지원하지 않는 메서드입니다."))
            }
        }
        httpServer.createContext("/api/automation/start") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            val req = readJson<StartAutomationReq>(ex)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("잘못된 요청 형식입니다."))
            val result = runBlocking {
                coordinator.startAutomation(
                    promptTemplate = req.prompt,
                    repeatCountText = req.repeatCountText,
                    targetAppStorageValue = req.targetApp,
                    flowImageCount = req.flowImageCount
                )
            }
            sendActionResult(ex, result)
        }
        httpServer.createContext("/api/automation/stop") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            sendActionResult(ex, runBlocking { coordinator.stopAutomation() })
        }
        httpServer.createContext("/api/automation/repeat-count") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            val req = readJson<UpdateRepeatCountReq>(ex)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("잘못된 요청 형식입니다."))
            sendActionResult(ex, runBlocking { coordinator.updateRepeatCount(req.repeatCount) })
        }
        httpServer.createContext("/api/preferences") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            val req = readJson<UpdatePreferencesReq>(ex)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("잘못된 요청 형식입니다."))
            runBlocking {
                coordinator.updatePreferences(
                    themeMode = req.themeMode,
                    targetApp = req.targetApp,
                    repeatCountText = req.repeatCountText,
                    flowImageCount = req.flowImageCount
                )
            }
            sendJson(ex, 200, ActionResponseDto(ok = true))
        }
        httpServer.createContext("/api/notice/dismiss") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            runBlocking { coordinator.dismissNotice() }
            sendJson(ex, 200, ActionResponseDto(ok = true))
        }
        httpServer.createContext("/api/maintenance/clean-memory") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            sendActionResult(ex, runBlocking { coordinator.requestCleanMemory() })
        }
        httpServer.createContext("/api/maintenance/switch-account") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            val req = readJson<SwitchAccountReq>(ex)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("잘못된 요청 형식입니다."))
            sendActionResult(ex, runBlocking { coordinator.requestSwitchGeminiAccount(req.accountId) })
        }
        httpServer.createContext("/api/accounts/add") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            val req = readJson<AddGeminiAccountReq>(ex)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("잘못된 요청 형식입니다."))
            val group = parseAccountGroup(req.group)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("올바른 계정 그룹을 선택해주세요."))
            sendActionResult(ex, runBlocking { coordinator.addGeminiAccount(req.alias, req.email, group) })
        }
        httpServer.createContext("/api/accounts/update") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            val req = readJson<UpdateGeminiAccountReq>(ex)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("잘못된 요청 형식입니다."))
            val group = parseAccountGroup(req.group)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("올바른 계정 그룹을 선택해주세요."))
            sendActionResult(ex, runBlocking {
                coordinator.updateGeminiAccount(req.accountId, req.alias, req.email, group)
            })
        }
        httpServer.createContext("/api/accounts/delete") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            val req = readJson<DeleteGeminiAccountReq>(ex)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("잘못된 요청 형식입니다."))
            sendActionResult(ex, runBlocking { coordinator.removeGeminiAccount(req.accountId) })
        }
        httpServer.createContext("/api/accounts/exhausted") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            val req = readJson<ToggleExhaustedReq>(ex)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("잘못된 요청 형식입니다."))
            sendActionResult(ex, runBlocking {
                coordinator.toggleGeminiAccountExhausted(req.accountId, req.isExhausted)
            })
        }
        httpServer.createContext("/api/accounts/group") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            val req = readJson<MoveAccountGroupReq>(ex)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("잘못된 요청 형식입니다."))
            val group = parseAccountGroup(req.group)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("올바른 계정 그룹을 선택해주세요."))
            sendActionResult(ex, runBlocking { coordinator.moveGeminiAccountGroup(req.accountId, group) })
        }
        httpServer.createContext("/api/accounts/export") { ex ->
            if (!requireMethod(ex, "GET")) return@createContext
            val exported = runBlocking { coordinator.exportGeminiAccountsJson() }
            ex.responseHeaders.set("Content-Disposition", "attachment; filename=\"gemgemgen-gemini-accounts.json\"")
            ex.responseHeaders.set("Cache-Control", "no-store")
            sendText(ex, 200, exported, "application/json; charset=utf-8")
        }
        httpServer.createContext("/api/accounts/import") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            val req = readJson<ImportAccountsReq>(ex, maxBytes = MAX_IMPORT_REQUEST_BYTES)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("가져오기 요청이 너무 크거나 형식이 올바르지 않습니다."))
            val mode = parseImportMode(req.mode)
                ?: return@createContext sendActionResult(ex, RemoteActionResult.Failure("올바른 가져오기 방식을 선택해주세요."))
            val (ok, message) = runBlocking { coordinator.importGeminiAccountsJson(req.rawJson, mode) }
            sendJson(ex, if (ok) 200 else 400, ActionResponseDto(ok = ok, message = message))
        }
        httpServer.createContext("/api/server/shutdown") { ex ->
            if (!requireMethod(ex, "POST")) return@createContext
            sendJson(ex, 200, ActionResponseDto(ok = true, message = "서버를 종료합니다."))
            Thread {
                runCatching { Thread.sleep(150L) }
                onShutdownRequested()
            }.apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handleSse(ex: HttpExchange) {
        val queue = LinkedBlockingQueue<String>(64)
        sseClients.add(queue)
        try {
            val headers = ex.responseHeaders
            headers.set("Content-Type", "text/event-stream; charset=utf-8")
            headers.set("Cache-Control", "no-cache, no-store")
            headers.set("Connection", "keep-alive")
            ex.sendResponseHeaders(200, 0L)

            val output = ex.responseBody
            val initialPayload = formatSseEvent(coordinator.snapshot.value)
            output.write(initialPayload.toByteArray(Charsets.UTF_8))
            output.flush()

            while (!closed) {
                val msg = queue.poll(15, TimeUnit.SECONDS) ?: ": ping\n\n"
                output.write(msg.toByteArray(Charsets.UTF_8))
                output.flush()
            }
        } catch (_: IOException) {
            // 브라우저 탭이 닫히거나 새로고침됨
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            sseClients.remove(queue)
            runCatching { ex.close() }
        }
    }

    private fun broadcastSnapshot(snapshot: PcSenderSnapshot) {
        val payload = formatSseEvent(snapshot)
        sseClients.forEach { queue ->
            if (!queue.offer(payload)) {
                queue.poll()
                queue.offer(payload)
            }
        }
    }

    private fun formatSseEvent(snapshot: PcSenderSnapshot): String {
        val encoded = json.encodeToString(snapshot)
        return "event: state\ndata: $encoded\n\n"
    }

    private fun serveStatic(ex: HttpExchange, resourcePath: String, contentType: String) {
        if (!requireMethod(ex, "GET")) return
        val bytes = javaClass.getResourceAsStream(resourcePath)?.use { it.readBytes() }
        if (bytes == null) {
            sendText(ex, 404, "Resource not found", "text/plain; charset=utf-8")
            return
        }
        val headers = ex.responseHeaders
        headers.set("Content-Type", contentType)
        headers.set("Cache-Control", "no-store")
        ex.sendResponseHeaders(200, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun requireMethod(ex: HttpExchange, expected: String): Boolean {
        if (ex.requestMethod.equals(expected, ignoreCase = true)) return true
        sendJson(ex, 405, ActionResponseDto(ok = false, message = "지원하지 않는 메서드입니다."))
        return false
    }

    private inline fun <reified T> readJson(ex: HttpExchange, maxBytes: Int = 262_144): T? {
        return runCatching {
            val rawBytes = ex.requestBody.use { input ->
                val buffer = ByteArray(8192)
                val out = java.io.ByteArrayOutputStream()
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) return null
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
            val body = rawBytes.toString(Charsets.UTF_8)
            if (body.isBlank()) return null
            json.decodeFromString<T>(body)
        }.getOrNull()
    }

    private fun parseAccountGroup(raw: String): PcGeminiAccountGroup? = when (raw.trim().uppercase()) {
        "MAIN" -> PcGeminiAccountGroup.MAIN
        "SUB" -> PcGeminiAccountGroup.SUB
        else -> null
    }

    private fun parseImportMode(raw: String): AccountImportMode? = when (raw.trim().uppercase()) {
        "MERGE" -> AccountImportMode.MERGE
        "REPLACE" -> AccountImportMode.REPLACE
        else -> null
    }

    private fun queryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        return rawQuery.split('&')
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                val k = URLDecoder.decode(pair.substring(0, idx), Charsets.UTF_8)
                val v = URLDecoder.decode(pair.substring(idx + 1), Charsets.UTF_8)
                k to v
            }
            .firstOrNull { it.first == key }
            ?.second
    }

    private fun sendActionResult(ex: HttpExchange, result: RemoteActionResult) {
        when (result) {
            RemoteActionResult.Success -> sendJson(ex, 200, ActionResponseDto(ok = true))
            is RemoteActionResult.Failure -> sendJson(ex, 400, ActionResponseDto(ok = false, message = result.message))
        }
    }

    private inline fun <reified T> sendJson(ex: HttpExchange, status: Int, payload: T) {
        val bytes = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        ex.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        ex.responseHeaders.set("Cache-Control", "no-store")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun sendText(ex: HttpExchange, status: Int, text: String, contentType: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.set("Content-Type", contentType)
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    override fun close() {
        closed = true
        sseCollectorJob?.cancel()
        sseClients.clear()
        runCatching { server?.stop(0) }
        server = null
        scope.cancel()
        executor?.shutdownNow()
        executor = null
    }

    companion object {
        private const val MAX_IMPORT_REQUEST_BYTES = 1_500_000
    }
}
