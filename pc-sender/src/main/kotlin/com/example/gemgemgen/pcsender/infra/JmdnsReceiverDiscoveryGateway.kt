// 역할: JmDNS를 이용해 Windows의 활성 LAN IPv4 인터페이스에서 동일 네트워크 내 GemGemGen 안드로이드 수신 기기를 자동 탐색합니다.
package com.example.gemgemgen.pcsender.infra

import com.example.gemgemgen.pcsender.usecase.DiscoveredReceiverEndpoint
import com.example.gemgemgen.pcsender.usecase.ReceiverDiscoveryGateway
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.CopyOnWriteArrayList
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class JmdnsReceiverDiscoveryGateway(
    private val logger: (String) -> Unit = {}
) : ReceiverDiscoveryGateway {
    private val lock = Any()
    private val activeInstances = CopyOnWriteArrayList<JmDNS>()
    @Volatile private var onResolvedCallback: ((DiscoveredReceiverEndpoint) -> Unit)? = null
    @Volatile private var onLostCallback: ((String) -> Unit)? = null
    @Volatile private var started = false

    override fun start(
        onResolved: (DiscoveredReceiverEndpoint) -> Unit,
        onLost: (String) -> Unit
    ) {
        synchronized(lock) {
            onResolvedCallback = onResolved
            onLostCallback = onLost
            if (started) return
            started = true
        }
        startInstances()
    }

    override suspend fun refresh() {
        withContext(Dispatchers.IO) {
            stopInstances()
            if (started) {
                startInstances()
            }
        }
    }

    override fun stop() {
        synchronized(lock) {
            started = false
        }
        stopInstances()
    }

    private fun startInstances() {
        val addresses = findCandidateIpv4Addresses()
        val targets = if (addresses.isEmpty()) listOf<InetAddress?>(null) else addresses
        val serviceType = jmdnsServiceType()

        for (addr in targets) {
            runCatching {
                val jmdns = if (addr != null) {
                    JmDNS.create(addr, addr.hostAddress)
                } else {
                    JmDNS.create()
                }
                val listener = object : ServiceListener {
                    override fun serviceAdded(event: ServiceEvent) {
                        runCatching {
                            jmdns.requestServiceInfo(event.type, event.name, true, 1500L)
                        }
                    }

                    override fun serviceRemoved(event: ServiceEvent) {
                        onLostCallback?.invoke(event.name)
                    }

                    override fun serviceResolved(event: ServiceEvent) {
                        val info = event.info ?: return
                        val receiverId = info.getPropertyString("receiverId").orEmpty().trim()
                        if (receiverId.isBlank() || info.port <= 0) return
                        val host = info.inet4Addresses.firstOrNull()?.hostAddress
                            ?: info.inetAddresses.firstOrNull { it is Inet4Address }?.hostAddress
                            ?: info.inetAddresses.firstOrNull()?.hostAddress
                            ?: return
                        val isReady = info.getPropertyString("isPaired")
                            ?.toBooleanStrictOrNull()
                            ?: true
                        onResolvedCallback?.invoke(
                            DiscoveredReceiverEndpoint(
                                receiverId = receiverId,
                                rawName = info.name,
                                host = host,
                                port = info.port,
                                isReady = isReady
                            )
                        )
                    }
                }
                jmdns.addServiceListener(serviceType, listener)
                activeInstances.add(jmdns)
            }.onFailure { error ->
                logger("mDNS 바인딩 건너뜀 (${addr?.hostAddress ?: "default"}): ${error.message}")
            }
        }
    }

    private fun stopInstances() {
        val snapshot = activeInstances.toList()
        activeInstances.clear()
        snapshot.forEach { instance ->
            runCatching { instance.close() }
        }
    }

    private fun findCandidateIpv4Addresses(): List<InetAddress> {
        val result = ArrayList<InetAddress>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return result
        while (interfaces.hasMoreElements()) {
            val nic = interfaces.nextElement()
            val usable = runCatching {
                nic.isUp && !nic.isLoopback && !nic.isPointToPoint
            }.getOrDefault(false)
            if (!usable) continue

            val addresses = nic.inetAddresses
            while (addresses.hasMoreElements()) {
                val addr = addresses.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    result.add(addr)
                }
            }
        }
        return result
    }

    companion object {
        internal fun jmdnsServiceType(): String {
            val base = RemoteAutomationProtocol.SERVICE_TYPE
            return if (base.endsWith(".local.")) base else "${base}local."
        }
    }
}
