// 역할: PC 송신기의 Gemini 계정 목록, 기기별 활성 계정 매핑, CRUD 및 JSON 백업 복원 상태 전이를 전담 관리하는 내부 헬퍼입니다.
package com.example.gemgemgen.pcsender.usecase

import com.example.gemgemgen.automation.domain.RemoteActionResult
import com.example.gemgemgen.pcsender.domain.AccountImportMode
import com.example.gemgemgen.pcsender.domain.AccountImportOutcome
import com.example.gemgemgen.pcsender.domain.PcGeminiAccount
import com.example.gemgemgen.pcsender.domain.PcGeminiAccountGroup
import com.example.gemgemgen.pcsender.domain.PcGeminiAccountPolicy

/** `PcSenderCoordinator`의 `stateMutex` 보호 하에 호출되는 PC Gemini 계정 상태 컨테이너입니다. */
internal class PcGeminiAccountBook {
    private val accounts = mutableListOf<PcGeminiAccount>()
    private val activeAccountIdByDevice = LinkedHashMap<String, String>()
    private var lastActiveAccountId: String? = null

    fun restore(
        savedAccounts: List<PcGeminiAccount>,
        savedActiveByDevice: Map<String, String>,
        savedLastActiveId: String?
    ) {
        accounts.clear()
        accounts.addAll(
            savedAccounts
                .sortedBy { it.sortOrder }
                .mapIndexed { index, account -> account.copy(sortOrder = index) }
        )
        activeAccountIdByDevice.clear()
        activeAccountIdByDevice.putAll(savedActiveByDevice)
        lastActiveAccountId = savedLastActiveId
        pruneStaleActiveIds()
    }

    fun allAccounts(): List<PcGeminiAccount> = accounts.toList()

    fun activeByDeviceMap(): Map<String, String> = activeAccountIdByDevice.toMap()

    fun lastActiveId(): String? = lastActiveAccountId

    fun findById(accountId: String): PcGeminiAccount? = accounts.firstOrNull { it.id == accountId }

    fun resolveActiveAccountId(selectedDeviceId: String?): String? {
        val candidate = if (selectedDeviceId != null) {
            activeAccountIdByDevice[selectedDeviceId]
        } else {
            lastActiveAccountId
        } ?: return null
        return candidate.takeIf { id -> accounts.any { it.id == id } }
    }

    fun recordActiveForDevice(deviceId: String, accountId: String): Boolean {
        if (accounts.none { it.id == accountId }) return false
        activeAccountIdByDevice[deviceId] = accountId
        lastActiveAccountId = accountId
        return true
    }

    fun removeDeviceMapping(deviceId: String) {
        activeAccountIdByDevice.remove(deviceId)
    }

    fun add(
        alias: String,
        email: String,
        group: PcGeminiAccountGroup,
        nowMs: Long,
        idGenerator: () -> String
    ): RemoteActionResult {
        val error = PcGeminiAccountPolicy.validateInput(alias, email, accounts)
        if (error != null) return RemoteActionResult.Failure(error)

        accounts.add(
            PcGeminiAccount(
                id = "acc_${idGenerator()}",
                alias = alias.trim(),
                email = email.trim(),
                group = group,
                isExhausted = false,
                sortOrder = accounts.size,
                createdAtMs = nowMs
            )
        )
        return RemoteActionResult.Success
    }

    fun update(
        accountId: String,
        alias: String,
        email: String,
        group: PcGeminiAccountGroup
    ): RemoteActionResult {
        val idx = accounts.indexOfFirst { it.id == accountId }
        if (idx < 0) return RemoteActionResult.Failure("수정할 계정을 찾을 수 없습니다.")
        val error = PcGeminiAccountPolicy.validateInput(
            alias = alias,
            email = email,
            existingAccounts = accounts,
            editingAccountId = accountId
        )
        if (error != null) return RemoteActionResult.Failure(error)

        accounts[idx] = accounts[idx].copy(
            alias = alias.trim(),
            email = email.trim(),
            group = group
        )
        return RemoteActionResult.Success
    }

    fun remove(accountId: String): RemoteActionResult {
        val removed = accounts.removeIf { it.id == accountId }
        if (!removed) return RemoteActionResult.Failure("삭제할 계정을 찾을 수 없습니다.")
        accounts.indices.forEach { i ->
            accounts[i] = accounts[i].copy(sortOrder = i)
        }
        pruneStaleActiveIds()
        return RemoteActionResult.Success
    }

    fun toggleExhausted(accountId: String, isExhausted: Boolean): RemoteActionResult =
        mutateAccount(accountId) { it.copy(isExhausted = isExhausted) }

    fun moveGroup(accountId: String, group: PcGeminiAccountGroup): RemoteActionResult =
        mutateAccount(accountId) { it.copy(group = group) }

    fun exportJson(nowMs: Long): String =
        PcGeminiAccountPolicy.encodeBackupJson(accounts, nowMs)

    fun applyImport(
        imported: List<PcGeminiAccount>,
        mode: AccountImportMode,
        nowMs: Long,
        idGenerator: () -> String
    ): AccountImportOutcome {
        val outcome = PcGeminiAccountPolicy.applyImport(
            existing = accounts,
            imported = imported,
            mode = mode,
            nowMs = nowMs,
            idGenerator = idGenerator
        )
        accounts.clear()
        accounts.addAll(outcome.accounts)
        pruneStaleActiveIds()
        return outcome
    }

    private fun mutateAccount(
        accountId: String,
        transform: (PcGeminiAccount) -> PcGeminiAccount
    ): RemoteActionResult {
        val idx = accounts.indexOfFirst { it.id == accountId }
        if (idx < 0) return RemoteActionResult.Failure("계정을 찾을 수 없습니다.")
        accounts[idx] = transform(accounts[idx])
        return RemoteActionResult.Success
    }

    private fun pruneStaleActiveIds() {
        val validIds = accounts.mapTo(HashSet()) { it.id }
        activeAccountIdByDevice.entries.removeAll { it.value !in validIds }
        if (lastActiveAccountId !in validIds) {
            lastActiveAccountId = null
        }
    }
}
