// 역할: 지정한 서비스 타입의 NSD(mDNS) 서비스 등록·조건부 재등록·해제 및 등록 실패 시 상한 백오프 지속 재시도를 전담합니다.
package com.example.gemgemgen.remote.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class RemoteServiceAdvertiser(
    context: Context,
    private val scope: CoroutineScope,
    private val serviceNameProvider: () -> String,
    private val receiverIdProvider: () -> String,
    private val isReadyProvider: () -> Boolean,
    private val isWifiConnected: () -> Boolean,
    private val activePortProvider: () -> Int?,
    private val onRegistered: (serviceName: String) -> Unit,
    private val onRegistrationFailed: (message: String) -> Unit,
    private val serviceType: String = RemoteAutomationProtocol.SERVICE_TYPE
) {
    private val nsdManager = context.applicationContext.getSystemService(NsdManager::class.java)
    private val nsdLock = Any()
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var isRegistering = false
    private var isUnregistered = true
    private var pendingRegisterPort: Int? = null
    private var retryJob: Job? = null
    private var failureCount = 0
    private var registeredPort: Int? = null
    private var registeredServiceName: String? = null
    private var registeredReady: Boolean? = null

    @Volatile
    var lastRegisteredServiceName: String = ""
        private set

    fun register(port: Int, resetFailureCount: Boolean = false) {
        registerIfNeeded(port = port, force = true, resetFailureCount = resetFailureCount)
    }

    /**
     * 포트·서비스 이름·준비 상태가 이미 등록된 내용과 동일하면 불필요한 해제·재등록을 생략해
     * 송신 기기의 mDNS onServiceLost 오탐을 방지합니다.
     */
    fun registerIfNeeded(
        port: Int,
        force: Boolean = false,
        resetFailureCount: Boolean = false
    ) {
        synchronized(nsdLock) {
            isUnregistered = false
            val expectedName = serviceNameProvider().take(55)
            val expectedReady = isReadyProvider()
            if (!force &&
                registrationListener != null &&
                !isRegistering &&
                registeredPort == port &&
                registeredServiceName == expectedName &&
                registeredReady == expectedReady
            ) {
                return
            }
            if (resetFailureCount) {
                failureCount = 0
            }
            registerLocked(port, expectedName, expectedReady)
        }
    }

    fun unregister() {
        synchronized(nsdLock) {
            isUnregistered = true
            retryJob?.cancel()
            retryJob = null
            pendingRegisterPort = null
            clearRegisteredSnapshotLocked()
            unregisterLocked()
        }
    }

    private fun registerLocked(
        port: Int,
        expectedName: String = serviceNameProvider().take(55),
        expectedReady: Boolean = isReadyProvider()
    ) {
        if (isRegistering) {
            pendingRegisterPort = port
            return
        }
        if (registrationListener != null) {
            pendingRegisterPort = port
            unregisterLocked()
            return
        }
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = expectedName
            serviceType = this@RemoteServiceAdvertiser.serviceType
            this.port = port
            setAttribute(RemoteServiceDiscovery.ATTRIBUTE_RECEIVER_ID, receiverIdProvider())
            setAttribute(RemoteServiceDiscovery.ATTRIBUTE_IS_PAIRED, expectedReady.toString())
        }
        retryJob?.cancel()
        retryJob = null
        isRegistering = true
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                lastRegisteredServiceName = serviceInfo.serviceName
                val nextPort = synchronized(nsdLock) {
                    isRegistering = false
                    failureCount = 0
                    registeredPort = port
                    registeredServiceName = expectedName
                    registeredReady = expectedReady
                    val pending = pendingRegisterPort
                    if (pending != null) {
                        pendingRegisterPort = null
                        clearRegisteredSnapshotLocked()
                        unregisterLocked()
                    }
                    pending
                }
                if (nextPort == null) {
                    onRegistered(serviceInfo.serviceName)
                }
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                val retryAttempt: Int
                val shouldRetry: Boolean
                val nextPort = synchronized(nsdLock) {
                    isRegistering = false
                    registrationListener = null
                    clearRegisteredSnapshotLocked()
                    val pending = pendingRegisterPort
                    pendingRegisterPort = null
                    failureCount += 1
                    retryAttempt = failureCount
                    shouldRetry = !isUnregistered
                    pending
                }
                if (nextPort != null) {
                    register(nextPort)
                } else if (shouldRetry) {
                    if (retryAttempt == NOTIFY_FAILURE_THRESHOLD) {
                        onRegistrationFailed("Wi-Fi 수신 서비스를 알리지 못했습니다. ($errorCode)")
                    }
                    scheduleRetry(port = port, attempt = retryAttempt)
                }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                val nextPort = synchronized(nsdLock) {
                    registrationListener = null
                    isRegistering = false
                    clearRegisteredSnapshotLocked()
                    val pending = pendingRegisterPort
                    pendingRegisterPort = null
                    pending
                }
                if (nextPort != null) {
                    register(nextPort)
                }
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                val nextPort = synchronized(nsdLock) {
                    registrationListener = null
                    isRegistering = false
                    clearRegisteredSnapshotLocked()
                    val pending = pendingRegisterPort
                    pendingRegisterPort = null
                    pending
                }
                if (nextPort != null) {
                    register(nextPort)
                }
            }
        }
        registrationListener = listener
        runCatching {
            nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { error ->
            val retryAttempt: Int
            val shouldRetry: Boolean
            synchronized(nsdLock) {
                isRegistering = false
                registrationListener = null
                clearRegisteredSnapshotLocked()
                failureCount += 1
                retryAttempt = failureCount
                shouldRetry = !isUnregistered
            }
            if (shouldRetry) {
                if (retryAttempt == NOTIFY_FAILURE_THRESHOLD) {
                    onRegistrationFailed("Wi-Fi 수신 서비스 등록 실패: ${error.message ?: "알 수 없는 오류"}")
                }
                scheduleRetry(port = port, attempt = retryAttempt)
            }
        }
    }

    private fun scheduleRetry(port: Int, attempt: Int) {
        val delayMs = (RETRY_BASE_DELAY_MS * (1L shl (attempt - 1).coerceAtMost(4)))
            .coerceAtMost(MAX_RETRY_DELAY_MS)
        synchronized(nsdLock) {
            if (isUnregistered) return
            retryJob?.cancel()
            retryJob = scope.launch {
                delay(delayMs)
                val shouldRun = synchronized(nsdLock) { !isUnregistered }
                if (!shouldRun) return@launch
                val activePort = activePortProvider() ?: port
                if (activePort > 0 && isWifiConnected()) {
                    registerIfNeeded(activePort, force = true)
                } else if (activePort > 0) {
                    scheduleRetry(port = activePort, attempt = attempt + 1)
                }
            }
        }
    }

    private fun clearRegisteredSnapshotLocked() {
        registeredPort = null
        registeredServiceName = null
        registeredReady = null
    }

    private fun unregisterLocked() {
        val listener = registrationListener ?: return
        runCatching { nsdManager.unregisterService(listener) }
    }

    companion object {
        private const val RETRY_BASE_DELAY_MS = 1_000L
        private const val MAX_RETRY_DELAY_MS = 15_000L
        private const val NOTIFY_FAILURE_THRESHOLD = 3
    }
}
