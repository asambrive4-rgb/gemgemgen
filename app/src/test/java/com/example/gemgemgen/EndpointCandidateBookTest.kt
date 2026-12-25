// 역할: EndpointCandidateBook의 우선순위 정렬, 중복 제거, IPv4 보호 및 mDNS 유실 시 확정/저장 주소 격리를 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.remote.domain.EndpointCandidate
import com.example.gemgemgen.remote.domain.EndpointCandidateBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointCandidateBookTest {
    @Test
    fun orderedCandidates_prioritizesConfirmedThenDiscoveredIpv4ThenSaved_andDeduplicates() {
        val book = EndpointCandidateBook()
        val saved = EndpointCandidate("r1", "S25 FE", "192.168.0.10", 18423, isIpv4 = true)
        val discoveredV6 = EndpointCandidate("r2", "S25 FE 2", "fe80::1", 18423, isIpv4 = false)
        val discoveredV4 = EndpointCandidate("r3", "S25 FE 3", "192.168.0.20", 18423, isIpv4 = true)
        val confirmed = EndpointCandidate("r1", "S25 FE", "192.168.0.30", 18423, isIpv4 = true)

        book.seedSaved(saved)
        assertTrue(book.recordDiscovered(discoveredV6))
        assertTrue(book.recordDiscovered(discoveredV4))
        book.recordConfirmed(confirmed)
        // 동일 host:port를 mDNS로 다시 받아도 중복 제거되어야 함
        book.recordDiscovered(confirmed.copy(receiverId = "r-dup"))

        val ordered = book.orderedCandidates().map { "${it.host}:${it.port}" }
        assertEquals(
            listOf(
                "192.168.0.30:18423", // confirmed
                "192.168.0.20:18423", // discovered IPv4
                "fe80::1:18423"       // discovered IPv6
            ),
            ordered
        )
    }

    @Test
    fun recordDiscovered_keepsExistingIpv4WhenIpv6ArrivesForSameReceiver() {
        val book = EndpointCandidateBook()
        val ipv4 = EndpointCandidate("r1", "S25 FE", "192.168.0.40", 18423, isIpv4 = true)
        val ipv6 = EndpointCandidate("r1", "S25 FE", "fe80::99", 18423, isIpv4 = false)

        assertTrue(book.recordDiscovered(ipv4))
        assertFalse(book.recordDiscovered(ipv6))

        val ordered = book.orderedCandidates()
        assertEquals(1, ordered.size)
        assertEquals("192.168.0.40", ordered.first().host)
        assertTrue(ordered.first().isIpv4)
    }

    @Test
    fun markDiscoveryLost_removesOnlyDiscovered_andPreservesConfirmedAndSaved() {
        val book = EndpointCandidateBook()
        val confirmed = EndpointCandidate("r1", "GemGemGen S25 FE", "192.168.0.50", 18423, isIpv4 = true)
        val otherDiscovered = EndpointCandidate("r2", "GemGemGen Temp", "192.168.0.60", 18423, isIpv4 = true)

        book.recordConfirmed(confirmed)
        book.recordDiscovered(confirmed)
        book.recordDiscovered(otherDiscovered)

        book.markDiscoveryLost("GemGemGen S25 FE")

        assertEquals(confirmed, book.confirmedEndpoint())
        assertEquals(confirmed, book.savedEndpoint())
        val orderedHosts = book.orderedCandidates().map { it.host }
        assertEquals(listOf("192.168.0.50", "192.168.0.60"), orderedHosts)

        book.clearConfirmed()
        assertNull(book.confirmedEndpoint())
        assertEquals(confirmed, book.savedEndpoint())
    }
}
