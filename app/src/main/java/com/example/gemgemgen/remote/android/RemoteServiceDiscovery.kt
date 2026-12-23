// 역할: Android 14+ NsdManager ServiceInfoCallback과 Wi-Fi MulticastLock을 통해 동일 와이파이 내 지정 서비스 타입 기기를 자동 탐색하고 IPv4 주소를 우선 해소하며 세대 토큰·다중 백오프 재시도로 재탐색 경합을 차단합니다.
package com.example.gemgemgen.remote.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import java.net.Inet4Address
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class RemoteServiceDiscovery(
    context: Context,
    private val onResolved: (RemoteEndpoint) -> Unit,
    private val onLost: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val serviceType: String = RemoteAutomationProtocol.SERVICE_TYPE
) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(NsdManager::class.java)
    private val wifiManager = appContext.getSystemService(WifiManager::class.java)
    private val discoveryLock = Any()
    private val generation = AtomicLong(0L)
    private val retryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var listener: NsdManager.DiscoveryListener? = null
    private var stopDeferred: CompletableDeferred<Unit>? = null
    private var retryJob: Job? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val callbackLock = Any()
    private val activeCallbacks = LinkedHashMap<String, NsdManager.ServiceInfoCallback>()
    // NsdManager는 unregisterServiceInfoCallback 이후에도 ConnectivityThread에서 비동기로
    // onServiceInfoCallbackUnregistered 등을 이 Executor에 제출하므로, stop 시 shutdown하지 않는다.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val callbackExecutor: Executor = Dispatchers.IO.limitedParallelism(1).asExecutor()

    fun start() {
        synchronized(discoveryLock) {
            if (listener != null) return
            val myGen = generation.incrementAndGet()
            retryJob?.cancel()
            retryJob = null
            acquireMulticastLockLocked()
            startDiscoveryLocked(myGen = myGen, remainingRetries = MAX_START_RETRIES)
        }
    }

    suspend fun restart() {
        val deferred = stopInternal()
        if (deferred != null) {
            withTimeoutOrNull(STOP_WAIT_TIMEOUT_MS) {
                deferred.await()
            }
        }
        start()
    }

    fun stop() {
        stopInternal()
    }

    fun close() {
        stopInternal()
        retryScope.cancel()
    }

    private fun stopInternal(): CompletableDeferred<Unit>? {
        val current: NsdManager.DiscoveryListener?
        val deferred: CompletableDeferred<Unit>?
        synchronized(discoveryLock) {
            generation.incrementAndGet()
            retryJob?.cancel()
            retryJob = null
            current = listener
            listener = null
            releaseMulticastLockLocked()
            if (current != null) {
                deferred = CompletableDeferred<Unit>().also { stopDeferred = it }
            } else {
                deferred = stopDeferred
            }
        }
        if (current != null) {
            runCatching { nsdManager.stopServiceDiscovery(current) }
                .onFailure {
                    completeStopDeferred(deferred)
                }
        }
        val callbacksToUnregister = synchronized(callbackLock) {
            val copy = activeCallbacks.values.toList()
            activeCallbacks.clear()
            copy
        }
        callbacksToUnregister.forEach { callback ->
            runCatching { nsdManager.unregisterServiceInfoCallback(callback) }
        }
        return deferred
    }

    private fun startDiscoveryLocked(myGen: Long, remainingRetries: Int) {
        val created = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (generation.get() != myGen) return
                if (serviceInfo.serviceType.trimEnd('.') != serviceType.trimEnd('.')) return
                val serviceName = serviceInfo.serviceName
                val infoCallback = object : NsdManager.ServiceInfoCallback {
                    override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                        if (generation.get() != myGen) return
                        removeCallback(serviceName, this)
                    }

                    override fun onServiceUpdated(updatedInfo: NsdServiceInfo) {
                        if (generation.get() != myGen) return
                        val receiverId = updatedInfo.attributes[ATTRIBUTE_RECEIVER_ID]
                            ?.toString(Charsets.UTF_8)
                            .orEmpty()
                        val isPairedAttr = updatedInfo.attributes[ATTRIBUTE_IS_PAIRED]
                            ?.toString(Charsets.UTF_8)
                        val isReceiverPaired = isPairedAttr?.toBooleanStrictOrNull() ?: true
                        val addresses = updatedInfo.hostAddresses
                        val address = addresses.firstOrNull { it is Inet4Address }
                            ?: addresses.firstOrNull()
                            ?: return
                        if (receiverId.isBlank() || updatedInfo.port <= 0) return
                        onResolved(
                            RemoteEndpoint(
                                receiverId = receiverId,
                                name = updatedInfo.serviceName,
                                address = address,
                                port = updatedInfo.port,
                                isPaired = isReceiverPaired
                            )
                        )
                    }

                    override fun onServiceLost() {
                        if (generation.get() != myGen) return
                        unregisterAndRemoveCallback(serviceName, this)
                        onLost(serviceName)
                    }

                    override fun onServiceInfoCallbackUnregistered() {
                        removeCallback(serviceName, this)
                    }
                }

                val previousCallback = synchronized(callbackLock) {
                    if (generation.get() != myGen) return
                    activeCallbacks.put(serviceName, infoCallback)
                }
                if (previousCallback != null) {
                    runCatching { nsdManager.unregisterServiceInfoCallback(previousCallback) }
                }
                runCatching {
                    nsdManager.registerServiceInfoCallback(serviceInfo, callbackExecutor, infoCallback)
                }.onSuccess {
                    if (generation.get() != myGen) {
                        removeCallback(serviceName, infoCallback)
                        runCatching { nsdManager.unregisterServiceInfoCallback(infoCallback) }
                    }
                }.onFailure {
                    removeCallback(serviceName, infoCallback)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                if (generation.get() != myGen) return
                unregisterCallbackByName(serviceInfo.serviceName)
                onLost(serviceInfo.serviceName)
            }

            override fun onDiscoveryStopped(serviceType: String) {
                completeMatchingStopDeferred(this)
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                synchronized(discoveryLock) {
                    if (listener === this) {
                        listener = null
                    }
                }
                if (generation.get() != myGen) {
                    completeMatchingStopDeferred(this)
                    return
                }
                if (remainingRetries > 0) {
                    val attempt = (MAX_START_RETRIES - remainingRetries) + 1
                    synchronized(discoveryLock) {
                        if (generation.get() != myGen) return
                        retryJob?.cancel()
                        retryJob = retryScope.launch {
                            delay(START_RETRY_DELAY_MS * attempt)
                            synchronized(discoveryLock) {
                                if (generation.get() != myGen || listener != null) return@launch
                                startDiscoveryLocked(myGen = myGen, remainingRetries = remainingRetries - 1)
                            }
                        }
                    }
                } else {
                    onError("같은 Wi-Fi의 수신 기기를 검색하지 못했습니다. ($errorCode)")
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                synchronized(discoveryLock) {
                    if (listener === this) {
                        listener = null
                    }
                }
                completeMatchingStopDeferred(this)
            }
        }
        listener = created
        runCatching {
            nsdManager.discoverServices(
                serviceType,
                NsdManager.PROTOCOL_DNS_SD,
                created
            )
        }.onFailure {
            if (listener === created) {
                listener = null
            }
            if (generation.get() != myGen) return
            if (remainingRetries > 0) {
                val attempt = (MAX_START_RETRIES - remainingRetries) + 1
                retryJob?.cancel()
                retryJob = retryScope.launch {
                    delay(START_RETRY_DELAY_MS * attempt)
                    synchronized(discoveryLock) {
                        if (generation.get() != myGen || listener != null) return@launch
                        startDiscoveryLocked(myGen = myGen, remainingRetries = remainingRetries - 1)
                    }
                }
            } else {
                onError("같은 Wi-Fi의 수신 기기를 검색하지 못했습니다.")
            }
        }
    }

    private fun acquireMulticastLockLocked() {
        if (multicastLock?.isHeld == true) return
        runCatching {
            val lock = multicastLock ?: wifiManager?.createMulticastLock(MULTICAST_LOCK_TAG)?.apply {
                setReferenceCounted(false)
                multicastLock = this
            }
            lock?.acquire()
        }
    }

    private fun releaseMulticastLockLocked() {
        runCatching {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
    }

    private fun completeMatchingStopDeferred(stoppedListener: NsdManager.DiscoveryListener) {
        val deferred = synchronized(discoveryLock) {
            if (listener === stoppedListener) {
                listener = null
            }
            stopDeferred?.also { stopDeferred = null }
        }
        deferred?.complete(Unit)
    }

    private fun completeStopDeferred(deferred: CompletableDeferred<Unit>?) {
        if (deferred == null) return
        synchronized(discoveryLock) {
            if (stopDeferred === deferred) {
                stopDeferred = null
            }
        }
        deferred.complete(Unit)
    }

    private fun removeCallback(serviceName: String, callback: NsdManager.ServiceInfoCallback) {
        synchronized(callbackLock) {
            if (activeCallbacks[serviceName] === callback) {
                activeCallbacks.remove(serviceName)
            }
        }
    }

    private fun unregisterAndRemoveCallback(serviceName: String, callback: NsdManager.ServiceInfoCallback) {
        val shouldUnregister = synchronized(callbackLock) {
            if (activeCallbacks[serviceName] === callback) {
                activeCallbacks.remove(serviceName)
                true
            } else {
                false
            }
        }
        if (shouldUnregister) {
            runCatching { nsdManager.unregisterServiceInfoCallback(callback) }
        }
    }

    private fun unregisterCallbackByName(serviceName: String) {
        val callback = synchronized(callbackLock) {
            activeCallbacks.remove(serviceName)
        } ?: return
        runCatching { nsdManager.unregisterServiceInfoCallback(callback) }
    }

    companion object {
        const val ATTRIBUTE_RECEIVER_ID = "receiverId"
        const val ATTRIBUTE_IS_PAIRED = "isPaired"
        private const val MULTICAST_LOCK_TAG = "gemgemgen:nsd_discovery"
        private const val STOP_WAIT_TIMEOUT_MS = 300L
        private const val START_RETRY_DELAY_MS = 300L
        private const val MAX_START_RETRIES = 3
    }
}
