// 역할: PC 송신기의 마지막 선택 기기, 수동 기기 목록, UI 설정 및 Gemini 계정 목록을 로컬 JSON 파일로 원자적으로 읽고 저장합니다.
package com.example.gemgemgen.pcsender.infra

import com.example.gemgemgen.pcsender.domain.PersistedPcState
import com.example.gemgemgen.pcsender.usecase.PcSenderConfigStore
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class JsonFilePcSenderConfigStore(
    private val dataDir: Path
) : PcSenderConfigStore {
    private val lock = Any()
    private val stateFile: Path = dataDir.resolve("pc-sender-state.json")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    override fun load(): PersistedPcState = synchronized(lock) {
        if (!Files.exists(stateFile)) return PersistedPcState()
        return runCatching {
            val content = Files.readString(stateFile, Charsets.UTF_8)
            json.decodeFromString<PersistedPcState>(content)
        }.getOrDefault(PersistedPcState())
    }

    override fun save(state: PersistedPcState) {
        synchronized(lock) {
            Files.createDirectories(dataDir)
            val tempFile = dataDir.resolve("pc-sender-state.json.tmp")
            val content = json.encodeToString(state)
            Files.writeString(tempFile, content, Charsets.UTF_8)
            try {
                Files.move(
                    tempFile,
                    stateFile,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Exception) {
                Files.move(tempFile, stateFile, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}
