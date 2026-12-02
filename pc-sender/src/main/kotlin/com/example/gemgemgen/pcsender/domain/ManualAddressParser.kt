// 역할: 사용자가 입력한 수동 연결 주소(IP 또는 IP:포트)를 검증하고 기본 포트를 보완해 파싱합니다.
package com.example.gemgemgen.pcsender.domain

import com.example.gemgemgen.core.SharedDefaults

data class ParsedManualAddress(
    val host: String,
    val port: Int
)

sealed interface ManualAddressParseResult {
    data class Valid(val address: ParsedManualAddress) : ManualAddressParseResult
    data class Invalid(val message: String) : ManualAddressParseResult
}

object ManualAddressParser {
    private val validHostRegex = Regex("^[A-Za-z0-9._-]+$")

    fun parse(rawInput: String): ManualAddressParseResult {
        var trimmed = rawInput.trim()
        if (trimmed.isBlank()) {
            return ManualAddressParseResult.Invalid("수신 기기의 IP 주소를 입력해주세요.")
        }
        trimmed = trimmed
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore("/")
            .trim()
        if (trimmed.isBlank()) {
            return ManualAddressParseResult.Invalid("수신 기기의 IP 주소를 입력해주세요.")
        }

        val colonCount = trimmed.count { it == ':' }
        if (colonCount > 1) {
            return ManualAddressParseResult.Invalid("IPv4 주소 또는 IP:포트 형식으로 입력해주세요. (예: 192.168.0.15)")
        }

        val host: String
        val port: Int
        if (colonCount == 1) {
            val hostPart = trimmed.substringBefore(":").trim()
            val portPart = trimmed.substringAfter(":").trim()
            if (hostPart.isBlank()) {
                return ManualAddressParseResult.Invalid("IP 주소 부분이 비어 있습니다.")
            }
            val parsedPort = portPart.toIntOrNull()
                ?: return ManualAddressParseResult.Invalid("포트 번호는 숫자로 입력해주세요. (1~65535)")
            if (parsedPort !in 1..65535) {
                return ManualAddressParseResult.Invalid("포트 번호는 1~65535 사이여야 합니다.")
            }
            host = hostPart
            port = parsedPort
        } else {
            host = trimmed
            port = SharedDefaults.DEFAULT_RECEIVER_PORT
        }

        if (!validHostRegex.matches(host) || host.startsWith('.') || host.endsWith('.')) {
            return ManualAddressParseResult.Invalid("올바른 IP 주소 또는 호스트명을 입력해주세요.")
        }
        if (host.all { it.isDigit() || it == '.' } && !isValidIpv4(host)) {
            return ManualAddressParseResult.Invalid("IPv4 주소 형식이 올바르지 않습니다. (예: 192.168.0.15)")
        }

        return ManualAddressParseResult.Valid(ParsedManualAddress(host = host, port = port))
    }

    private fun isValidIpv4(value: String): Boolean {
        val parts = value.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            val number = part.toIntOrNull() ?: return@all false
            number in 0..255
        }
    }
}
