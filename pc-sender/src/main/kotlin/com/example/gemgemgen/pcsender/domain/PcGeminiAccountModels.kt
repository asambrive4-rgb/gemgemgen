// 역할: PC 송신기의 Gemini 계정 모델, 메인/서브 그룹, 수동 소진 상태, 입력 검증 및 JSON 내보내기·가져오기 병합 규칙을 정의합니다.
package com.example.gemgemgen.pcsender.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

@Serializable
enum class PcGeminiAccountGroup(val label: String) {
    MAIN("메인"),
    SUB("서브")
}

@Serializable
data class PcGeminiAccount(
    val id: String,
    val alias: String,
    val email: String = "",
    val group: PcGeminiAccountGroup = PcGeminiAccountGroup.MAIN,
    val isExhausted: Boolean = false,
    val sortOrder: Int = 0,
    val createdAtMs: Long = 0L
) {
    val normalizedEmail: String
        get() = email.trim().lowercase()

    val displayLabel: String
        get() {
            val trimmedAlias = alias.trim()
            if (trimmedAlias.isNotEmpty()) return trimmedAlias
            val localPart = email.trim().substringBefore("@").trim()
            if (localPart.isNotEmpty()) return localPart
            return "계정 ${sortOrder + 1}"
        }
}

@Serializable
enum class AccountImportMode {
    MERGE,
    REPLACE
}

@Serializable
data class PcGeminiAccountsBackupPayload(
    val schemaVersion: Int = 1,
    val exportedAtMs: Long = 0L,
    val accounts: List<PcGeminiAccount> = emptyList()
)

sealed interface AccountImportParseResult {
    data class Success(val accounts: List<PcGeminiAccount>) : AccountImportParseResult
    data class Failure(val message: String) : AccountImportParseResult
}

data class AccountImportOutcome(
    val accounts: List<PcGeminiAccount>,
    val addedCount: Int,
    val updatedCount: Int,
    val totalCount: Int
)

object PcGeminiAccountPolicy {
    const val MAX_ALIAS_LENGTH = 60
    const val MAX_EMAIL_LENGTH = 120
    const val MAX_IMPORT_JSON_BYTES = 1_000_000

    private val EMAIL_REGEX = Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$""")
    private val exportJson = Json {
        encodeDefaults = true
        prettyPrint = true
    }

    fun validateInput(
        alias: String,
        email: String,
        existingAccounts: List<PcGeminiAccount>,
        editingAccountId: String? = null
    ): String? {
        val trimmedAlias = alias.trim()
        val trimmedEmail = email.trim()
        if (trimmedAlias.isEmpty() && trimmedEmail.isEmpty()) {
            return "별칭 또는 Google 이메일을 입력해주세요."
        }
        if (trimmedAlias.length > MAX_ALIAS_LENGTH) {
            return "계정 별칭은 ${MAX_ALIAS_LENGTH}자 이하로 입력해주세요."
        }
        if (trimmedEmail.length > MAX_EMAIL_LENGTH) {
            return "이메일 주소는 ${MAX_EMAIL_LENGTH}자 이하로 입력해주세요."
        }
        if (trimmedEmail.isNotEmpty() && !EMAIL_REGEX.matches(trimmedEmail)) {
            return "올바른 이메일 형식을 입력해주세요. (예: name@gmail.com)"
        }
        if (trimmedEmail.isNotEmpty()) {
            val duplicated = existingAccounts.any { other ->
                other.id != editingAccountId &&
                    other.normalizedEmail.isNotEmpty() &&
                    other.normalizedEmail == trimmedEmail.lowercase()
            }
            if (duplicated) {
                return "이미 등록된 Google 이메일입니다."
            }
        }
        return null
    }

    fun encodeBackupJson(
        accounts: List<PcGeminiAccount>,
        exportedAtMs: Long
    ): String {
        val normalized = accounts.mapIndexed { index, account ->
            account.copy(
                alias = account.alias.trim(),
                email = account.email.trim(),
                sortOrder = index
            )
        }
        val payload = PcGeminiAccountsBackupPayload(
            schemaVersion = 1,
            exportedAtMs = exportedAtMs,
            accounts = normalized
        )
        return exportJson.encodeToString(payload)
    }

    fun parseImportJson(rawJson: String): AccountImportParseResult {
        val cleaned = rawJson.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) {
            return AccountImportParseResult.Failure("가져올 JSON 파일이 비어 있습니다.")
        }
        if (cleaned.toByteArray(Charsets.UTF_8).size > MAX_IMPORT_JSON_BYTES) {
            return AccountImportParseResult.Failure("가져오기 파일 크기가 1MB를 초과합니다.")
        }

        val root = runCatching { Json.parseToJsonElement(cleaned) }
            .getOrElse {
                return AccountImportParseResult.Failure("손상되었거나 올바르지 않은 JSON 형식입니다.")
            }

        val accountsElement: JsonElement = when (root) {
            is JsonObject -> root["accounts"]
                ?: return AccountImportParseResult.Failure("JSON 파일에 'accounts' 목록 항목이 없습니다.")
            is JsonArray -> root
            else -> return AccountImportParseResult.Failure("올바른 계정 백업 JSON 객체가 아닙니다.")
        }

        val array = accountsElement as? JsonArray
            ?: return AccountImportParseResult.Failure("'accounts' 항목이 배열 형식이 아닙니다.")

        if (array.isEmpty()) {
            return AccountImportParseResult.Failure("가져올 계정이 파일에 없습니다.")
        }

        val parsed = ArrayList<PcGeminiAccount>(array.size)
        val seenEmails = HashSet<String>()
        for ((index, element) in array.withIndex()) {
            val rowNum = index + 1
            val obj = element as? JsonObject
                ?: return AccountImportParseResult.Failure("${rowNum}번째 계정 항목 형식이 올바르지 않습니다.")

            val id = readOptionalString(obj["id"], rowNum, "id")
                ?: return AccountImportParseResult.Failure("${rowNum}번째 계정의 'id' 값이 올바르지 않습니다.")
            val alias = readOptionalString(obj["alias"], rowNum, "alias")
                ?: return AccountImportParseResult.Failure("${rowNum}번째 계정의 'alias' 값이 올바르지 않습니다.")
            val email = readOptionalString(obj["email"], rowNum, "email")
                ?: return AccountImportParseResult.Failure("${rowNum}번째 계정의 'email' 값이 올바르지 않습니다.")
            val group = parseGroup(obj["group"])
                ?: return AccountImportParseResult.Failure("${rowNum}번째 계정의 그룹 값('MAIN' 또는 'SUB')이 올바르지 않습니다.")
            val isExhausted = parseOptionalBoolean(obj["isExhausted"])
                ?: return AccountImportParseResult.Failure("${rowNum}번째 계정의 'isExhausted' 값이 올바르지 않습니다.")
            val sortOrder = parseOptionalInt(obj["sortOrder"]) ?: index
            val createdAtMs = parseOptionalLong(obj["createdAtMs"]) ?: 0L

            val trimmedAlias = alias.trim()
            val trimmedEmail = email.trim()
            if (trimmedAlias.isEmpty() && trimmedEmail.isEmpty()) {
                return AccountImportParseResult.Failure("${rowNum}번째 계정에 별칭과 이메일이 모두 비어 있습니다.")
            }
            if (trimmedAlias.length > MAX_ALIAS_LENGTH) {
                return AccountImportParseResult.Failure("${rowNum}번째 계정 별칭이 ${MAX_ALIAS_LENGTH}자를 초과합니다.")
            }
            if (trimmedEmail.length > MAX_EMAIL_LENGTH) {
                return AccountImportParseResult.Failure("${rowNum}번째 계정 이메일이 ${MAX_EMAIL_LENGTH}자를 초과합니다.")
            }
            if (trimmedEmail.isNotEmpty() && !EMAIL_REGEX.matches(trimmedEmail)) {
                return AccountImportParseResult.Failure("${rowNum}번째 계정의 이메일 형식이 올바르지 않습니다: $trimmedEmail")
            }
            val normEmail = trimmedEmail.lowercase()
            if (normEmail.isNotEmpty() && !seenEmails.add(normEmail)) {
                return AccountImportParseResult.Failure("가져올 파일 안에 중복된 이메일이 있습니다: $trimmedEmail")
            }

            parsed.add(
                PcGeminiAccount(
                    id = id.trim(),
                    alias = trimmedAlias,
                    email = trimmedEmail,
                    group = group,
                    isExhausted = isExhausted,
                    sortOrder = sortOrder,
                    createdAtMs = createdAtMs
                )
            )
        }

        val sorted = parsed.sortedBy { it.sortOrder }.mapIndexed { index, account ->
            account.copy(sortOrder = index)
        }
        return AccountImportParseResult.Success(sorted)
    }

    fun applyImport(
        existing: List<PcGeminiAccount>,
        imported: List<PcGeminiAccount>,
        mode: AccountImportMode,
        nowMs: Long,
        idGenerator: () -> String
    ): AccountImportOutcome {
        val usedIds = HashSet<String>()
        fun allocateUniqueId(preferred: String): String {
            val trimmed = preferred.trim()
            if (trimmed.isNotEmpty() && usedIds.add(trimmed)) return trimmed
            var candidate: String
            do {
                candidate = "acc_${idGenerator()}"
            } while (!usedIds.add(candidate))
            return candidate
        }

        return when (mode) {
            AccountImportMode.REPLACE -> {
                val next = imported.mapIndexed { index, item ->
                    item.copy(
                        id = allocateUniqueId(item.id),
                        alias = item.alias.trim(),
                        email = item.email.trim(),
                        sortOrder = index,
                        createdAtMs = if (item.createdAtMs > 0L) item.createdAtMs else nowMs
                    )
                }
                AccountImportOutcome(
                    accounts = next,
                    addedCount = next.size,
                    updatedCount = 0,
                    totalCount = next.size
                )
            }
            AccountImportMode.MERGE -> {
                val working = existing.map {
                    usedIds.add(it.id)
                    it
                }.toMutableList()
                var addedCount = 0
                var updatedCount = 0

                for (item in imported) {
                    val matchIndex = findMergeMatchIndex(working, item)
                    if (matchIndex >= 0) {
                        val prev = working[matchIndex]
                        working[matchIndex] = prev.copy(
                            alias = item.alias.trim().ifBlank { prev.alias },
                            email = item.email.trim().ifBlank { prev.email },
                            group = item.group,
                            isExhausted = item.isExhausted
                        )
                        updatedCount++
                    } else {
                        working.add(
                            item.copy(
                                id = allocateUniqueId(item.id),
                                alias = item.alias.trim(),
                                email = item.email.trim(),
                                createdAtMs = if (item.createdAtMs > 0L) item.createdAtMs else nowMs
                            )
                        )
                        addedCount++
                    }
                }

                val normalized = working.mapIndexed { index, account ->
                    account.copy(sortOrder = index)
                }
                AccountImportOutcome(
                    accounts = normalized,
                    addedCount = addedCount,
                    updatedCount = updatedCount,
                    totalCount = normalized.size
                )
            }
        }
    }

    private fun findMergeMatchIndex(
        working: List<PcGeminiAccount>,
        incoming: PcGeminiAccount
    ): Int {
        val normEmail = incoming.normalizedEmail
        if (normEmail.isNotEmpty()) {
            val byEmail = working.indexOfFirst { it.normalizedEmail == normEmail }
            if (byEmail >= 0) return byEmail
        }
        val incomingId = incoming.id.trim()
        if (incomingId.isNotEmpty()) {
            val byId = working.indexOfFirst { it.id == incomingId }
            if (byId >= 0) return byId
        }
        return -1
    }

    private fun readOptionalString(element: JsonElement?, rowNum: Int, fieldName: String): String? {
        if (element == null || element == kotlinx.serialization.json.JsonNull) return ""
        val primitive = element as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        return primitive.contentOrNull ?: ""
    }

    private fun parseGroup(element: JsonElement?): PcGeminiAccountGroup? {
        if (element == null || element == kotlinx.serialization.json.JsonNull) return PcGeminiAccountGroup.MAIN
        val primitive = element as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        return when (primitive.content.trim().uppercase()) {
            "", "MAIN" -> PcGeminiAccountGroup.MAIN
            "SUB" -> PcGeminiAccountGroup.SUB
            else -> null
        }
    }

    private fun parseOptionalBoolean(element: JsonElement?): Boolean? {
        if (element == null || element == kotlinx.serialization.json.JsonNull) return false
        return runCatching { element.jsonPrimitive.booleanOrNull }.getOrNull()
    }

    private fun parseOptionalInt(element: JsonElement?): Int? {
        if (element == null || element == kotlinx.serialization.json.JsonNull) return null
        return runCatching { element.jsonPrimitive.intOrNull }.getOrNull()
    }

    private fun parseOptionalLong(element: JsonElement?): Long? {
        if (element == null || element == kotlinx.serialization.json.JsonNull) return null
        return runCatching { element.jsonPrimitive.longOrNull }.getOrNull()
    }
}
