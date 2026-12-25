// 역할: 송신·수신 모드에서 공통으로 사용하는 Wi-Fi 네트워크 집합 추적, 현재 Wi-Fi Network 객체 제공, 연결 상태 확인, IPv4 주소 추출 및 네트워크 변동 감지를 단일 컴포넌트로 제공합니다.
package com.example.gemgemgen.remote.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.Inet4Address

internal class RemoteWifiMonitor(
    context: Context,
    private val onWifiChanged: (ipv4: String?) -> Unit,
    private val onWifiLost: () -> Unit
) {
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val wifiNetworksLock = Any()
    private val trackedWifiNetworks = LinkedHashSet<Network>()
    @Volatile private var lastWifiIpv4: String? = null
    @Volatile private var wasWifiLost: Boolean = false

    fun isWifiConnected(): Boolean {
        val manager = connectivity ?: return false
        if (hasTrackedWifiNetwork(manager)) return true
        val active = manager.activeNetwork
        if (active != null && isWifiNetwork(manager, active)) return true
        @Suppress("DEPRECATION")
        return runCatching {
            manager.allNetworks.any { isWifiNetwork(manager, it) }
        }.getOrDefault(false)
    }

    fun currentWifiNetwork(): Network? {
        val manager = connectivity ?: return null
        val snapshot = synchronized(wifiNetworksLock) { trackedWifiNetworks.toList() }
        for (network in snapshot) {
            if (isWifiNetwork(manager, network)) {
                return network
            } else {
                synchronized(wifiNetworksLock) { trackedWifiNetworks.remove(network) }
            }
        }
        val active = manager.activeNetwork
        if (active != null && isWifiNetwork(manager, active)) return active
        @Suppress("DEPRECATION")
        return runCatching {
            manager.allNetworks.firstOrNull { isWifiNetwork(manager, it) }
        }.getOrNull()
    }

    fun currentWifiIpv4(): String? {
        val cached = lastWifiIpv4?.takeIf(String::isNotBlank)
        if (cached != null) return cached
        return extractCurrentWifiIpv4()
    }

    fun start() {
        if (networkCallback != null) return
        val manager = connectivity ?: return
        synchronized(wifiNetworksLock) {
            trackedWifiNetworks.clear()
            val active = manager.activeNetwork
            if (active != null && isWifiNetwork(manager, active)) {
                trackedWifiNetworks.add(active)
            }
        }
        lastWifiIpv4 = extractCurrentWifiIpv4()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                synchronized(wifiNetworksLock) {
                    trackedWifiNetworks.add(network)
                }
                val ipv4 = extractIpv4FromLinkProperties(manager.getLinkProperties(network))
                handleNetworkChanged(ipv4)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                synchronized(wifiNetworksLock) {
                    trackedWifiNetworks.add(network)
                }
                val ipv4 = extractIpv4FromLinkProperties(linkProperties)
                handleNetworkChanged(ipv4)
            }

            override fun onLost(network: Network) {
                synchronized(wifiNetworksLock) {
                    trackedWifiNetworks.remove(network)
                }
                if (!isWifiConnected()) {
                    wasWifiLost = true
                    lastWifiIpv4 = null
                    onWifiLost()
                }
            }
        }
        networkCallback = callback
        runCatching {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            manager.registerNetworkCallback(request, callback)
        }.onFailure {
            networkCallback = null
        }
    }

    fun stop() {
        val callback = networkCallback
        networkCallback = null
        synchronized(wifiNetworksLock) {
            trackedWifiNetworks.clear()
        }
        if (callback == null) return
        val manager = connectivity ?: return
        runCatching { manager.unregisterNetworkCallback(callback) }
    }

    private fun handleNetworkChanged(ipv4: String?) {
        val changed = wasWifiLost || (ipv4 != null && ipv4 != lastWifiIpv4)
        if (ipv4 != null) {
            lastWifiIpv4 = ipv4
        }
        if (changed) {
            wasWifiLost = false
            onWifiChanged(ipv4)
        }
    }

    private fun hasTrackedWifiNetwork(manager: ConnectivityManager): Boolean {
        val snapshot = synchronized(wifiNetworksLock) { trackedWifiNetworks.toList() }
        var foundValid = false
        for (network in snapshot) {
            if (isWifiNetwork(manager, network)) {
                foundValid = true
            } else {
                synchronized(wifiNetworksLock) { trackedWifiNetworks.remove(network) }
            }
        }
        return foundValid
    }

    private fun isWifiNetwork(manager: ConnectivityManager, network: Network): Boolean {
        val capabilities = runCatching { manager.getNetworkCapabilities(network) }.getOrNull() ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun extractCurrentWifiIpv4(): String? {
        val manager = connectivity ?: return null
        val trackedSnapshot = synchronized(wifiNetworksLock) { trackedWifiNetworks.toList() }
        for (network in trackedSnapshot) {
            if (isWifiNetwork(manager, network)) {
                extractIpv4FromLinkProperties(runCatching { manager.getLinkProperties(network) }.getOrNull())
                    ?.let { return it }
            }
        }
        val active = manager.activeNetwork
        if (active != null && isWifiNetwork(manager, active)) {
            extractIpv4FromLinkProperties(runCatching { manager.getLinkProperties(active) }.getOrNull())
                ?.let { return it }
        }
        @Suppress("DEPRECATION")
        return runCatching {
            manager.allNetworks
                .asSequence()
                .filter { isWifiNetwork(manager, it) }
                .mapNotNull { extractIpv4FromLinkProperties(manager.getLinkProperties(it)) }
                .firstOrNull()
        }.getOrNull()
    }

    private fun extractIpv4FromLinkProperties(linkProperties: LinkProperties?): String? {
        return linkProperties?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address }
            ?.address
            ?.hostAddress
    }
}
