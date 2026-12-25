// 역할: 확정 연결 주소, mDNS 발견 후보, 저장된 마지막 주소를 분리 관리하고 탐색 유실과 실제 연결 주소를 격리하는 후보 주소부입니다.
package com.example.gemgemgen.remote.domain

data class EndpointCandidate(
    val receiverId: String,
    val name: String,
    val host: String,
    val port: Int,
    val isIpv4: Boolean = true,
    val isReceiverPaired: Boolean = true
)

class EndpointCandidateBook {
    private val lock = Any()
    private var confirmed: EndpointCandidate? = null
    private val discoveredByReceiverId = LinkedHashMap<String, EndpointCandidate>()
    private var saved: EndpointCandidate? = null

    fun seedSaved(candidate: EndpointCandidate?) {
        synchronized(lock) {
            if (candidate != null && isUsable(candidate)) {
                saved = candidate
            }
        }
    }

    fun recordConfirmed(candidate: EndpointCandidate) {
        if (!isUsable(candidate)) return
        synchronized(lock) {
            confirmed = candidate
            saved = candidate
        }
    }

    /**
     * mDNS에서 발견한 후보 주소를 갱신합니다.
     * 동일 receiverId에 대해 기존 IPv4 주소가 있는데 IPv6만 새로 들어오면 IPv4를 유지합니다.
     * 반환값: 기존 후보 대비 host 또는 port가 실제로 변경되었는지 여부
     */
    fun recordDiscovered(candidate: EndpointCandidate): Boolean {
        if (!isUsable(candidate)) return false
        synchronized(lock) {
            val previous = discoveredByReceiverId[candidate.receiverId]
            if (previous != null && previous.isIpv4 && !candidate.isIpv4) {
                return false
            }
            discoveredByReceiverId[candidate.receiverId] = candidate
            return previous == null || previous.host != candidate.host || previous.port != candidate.port
        }
    }

    /**
     * mDNS onServiceLost 시 발견 목록에서만 제거하며 confirmed와 saved는 절대 지우지 않습니다.
     */
    fun markDiscoveryLost(serviceName: String) {
        synchronized(lock) {
            val iterator = discoveredByReceiverId.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().value.name == serviceName) {
                    iterator.remove()
                }
            }
        }
    }

    fun confirmedEndpoint(): EndpointCandidate? = synchronized(lock) { confirmed }

    fun savedEndpoint(): EndpointCandidate? = synchronized(lock) { saved }

    /**
     * 중복 (host, port)를 제거하고 우선순위대로 반환합니다:
     * 1) confirmed -> 2) discovered (IPv4 우선) -> 3) saved
     */
    fun orderedCandidates(): List<EndpointCandidate> = synchronized(lock) {
        val result = ArrayList<EndpointCandidate>()
        val seenKeys = HashSet<String>()

        fun addIfUnique(candidate: EndpointCandidate?) {
            if (candidate == null || !isUsable(candidate)) return
            val key = "${candidate.host}:${candidate.port}"
            if (seenKeys.add(key)) {
                result.add(candidate)
            }
        }

        addIfUnique(confirmed)
        val discoveredValues = discoveredByReceiverId.values
        discoveredValues.forEach { if (it.isIpv4) addIfUnique(it) }
        discoveredValues.forEach { if (!it.isIpv4) addIfUnique(it) }
        addIfUnique(saved)
        result
    }

    fun clearConfirmed() {
        synchronized(lock) {
            confirmed = null
        }
    }

    private fun isUsable(candidate: EndpointCandidate): Boolean {
        return candidate.receiverId.isNotBlank() &&
            candidate.host.isNotBlank() &&
            candidate.port > 0
    }
}
