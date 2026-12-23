// 역할: 지정한 서비스 타입의 NSD(mDNS) 서비스 등록·재등록·해제 및 등록 실패 시 지수 백오프 자동 재시도를 전담합니다.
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
    private var pendingRegisterPort: Int? = null
    private var retryJob: Job? = null
    private var failureCount = 0

    @Volatile
    var lastRegisteredServiceName: String = ""
        private set

    fun register(port: Int, resetFailureCount: Boolean = false) {
        synchronized(nsdLock) {
            if (resetFailureCount) {
                failureCount = 0
            }
            registerLocked(port)
        }
    }

    fun unregister() {
        synchronized(nsdLock) {
            retryJob?.cancel()
            retryJob = null
            pendingRegisterPort = null
            unregisterLocked()
        }
    }

    private fun registerLocked(port: Int) {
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
            serviceName = serviceNameProvider().take(55)
            serviceType = this@RemoteServiceAdvertiser.serviceType
            this.port = port
            setAttribute(RemoteServiceDiscovery.ATTRIBUTE_RECEIVER_ID, receiverIdProvider())
            setAttribute(RemoteServiceDiscovery.ATTRIBUTE_IS_PAIRED, isReadyProvider().toString())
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
                    val pending = pendingRegisterPort
                    if (pending != null) {
                        pendingRegisterPort = null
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
                val nextPort = synchronized(nsdLock) {
                    isRegistering = false
                    registrationListener = null
                    val pending = pendingRegisterPort
                    pendingRegisterPort = null
                    failureCount += 1
                    retryAttempt = failureCount
                    pending
                }
                if (nextPort != null) {
                    register(nextPort)
                } else if (retryAttempt <= MAX_REGISTER_RETRIES) {
                    scheduleRetry(port = port, attempt = retryAttempt)
                } else {
                    onRegistrationFailed("Wi-Fi 수신 서비스를 알리지 못했습니다. ($errorCode)")
                }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                val nextPort = synchronized(nsdLock) {
                    registrationListener = null
                    isRegistering = false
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
            val retryAttempt = synchronized(nsdLock) {
                isRegistering = false
                registrationListener = null
                failureCount += 1
                failureCount
            }
            if (retryAttempt <= MAX_REGISTER_RETRIES) {
                scheduleRetry(port = port, attempt = retryAttempt)
            } else {
                onRegistrationFailed("Wi-Fi 수신 서비스 등록 실패: ${error.message ?: "알 수 없는 오류"}")
            }
        }
    }

    private fun scheduleRetry(port: Int, attempt: Int) {
        val delayMs = RETRY_BASE_DELAY_MS * (1L shl (attempt - 1).coerceAtMost(3))
        synchronized(nsdLock) {
            retryJob?.cancel()
            retryJob = scope.launch {
                delay(delayMs)
                val activePort = activePortProvider() ?: port
                if (activePort > 0 && isWifiConnected()) {
                    register(activePort)
                }
            }
        }
    }

    private fun unregisterLocked() {
        val listener = registrationListener ?: return
        runCatching { nsdManager.unregisterService(listener) }
    }

    companion object {
        private const val RETRY_BASE_DELAY_MS = 1_000L
        private const val MAX_REGISTER_RETRIES = 3
    }
}
