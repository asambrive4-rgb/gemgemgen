// 역할: 수동 연결 주소 입력(IP 단독, IP:포트, 공백·프로토콜 제거 및 오류 메시지)의 파싱 규칙을 검증합니다.
package com.example.gemgemgen.pcsender

import com.example.gemgemgen.core.SharedDefaults
import com.example.gemgemgen.pcsender.domain.ManualAddressParseResult
import com.example.gemgemgen.pcsender.domain.ManualAddressParser
import com.example.gemgemgen.pcsender.domain.ParsedManualAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualAddressParserTest {
    @Test
    fun parse_ipOnly_usesDefaultReceiverPort() {
        val result = ManualAddressParser.parse(" 192.168.0.15 ")
        assertEquals(
            ManualAddressParseResult.Valid(
                ParsedManualAddress("192.168.0.15", SharedDefaults.DEFAULT_RECEIVER_PORT)
            ),
            result
        )
    }

    @Test
    fun parse_ipWithPort_andHttpPrefix_extractsHostAndPort() {
        val result = ManualAddressParser.parse("http://192.168.1.44:54321/")
        assertEquals(
            ManualAddressParseResult.Valid(ParsedManualAddress("192.168.1.44", 54321)),
            result
        )
    }

    @Test
    fun parse_invalidInputs_returnFailureMessages() {
        assertTrue(ManualAddressParser.parse("") is ManualAddressParseResult.Invalid)
        assertTrue(ManualAddressParser.parse("192.168.0.999") is ManualAddressParseResult.Invalid)
        assertTrue(ManualAddressParser.parse("192.168.0.15:0") is ManualAddressParseResult.Invalid)
        assertTrue(ManualAddressParser.parse("192.168.0.15:70000") is ManualAddressParseResult.Invalid)
        assertTrue(ManualAddressParser.parse("192.168.0.15:abc") is ManualAddressParseResult.Invalid)
    }
}
