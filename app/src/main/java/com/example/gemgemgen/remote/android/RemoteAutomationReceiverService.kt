// 역할: 포그라운드 서비스(START_STICKY)로 상주하며 Wi-Fi·멀티캐스트 락, 실행 중 한정 PARTIAL_WAKE_LOCK, Wi-Fi 유실 디바운스, 알림, 실행 환경 점검을 관리하고 원격 수신을 조율합니다.
package com.example.gemgemgen.remote.android

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.example.gemgemgen.R
import com.example.gemgemgen.automation.android.AndroidAutomationRuntimeProvider
import com.example.gemgemgen.automation.android.AndroidGeminiAccountSwitcher
import com.example.gemgemgen.automation.android.AndroidMemoryCleanupGateway
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.AutomationTargetApp
import com.example.gemgemgen.environment.android.AndroidEnvironmentGateway
import com.example.gemgemgen.remote.domain.DEFAULT_RECEIVER_LABEL
import com.example.gemgemgen.remote.domain.RemoteExecutionConditions
import com.example.gemgemgen.remote.domain.formatCompactRemoteDeviceName
import com.example.gemgemgen.remote.usecase.ExecuteRemoteAutomationUseCase
import com.example.gemgemgen.ui.MainActivity
import com.example.gemgemgen.usage.android.DataStoreMultiGeminiUsageDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class RemoteAutomationReceiverService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var store: RemoteAutomationStore
    private lateinit var environmentGateway: AndroidEnvironmentGateway
    private lateinit var wifiMonitor: RemoteWifiMonitor
    private lateinit var advertiser: RemoteServiceAdvertiser
    private lateinit var server: RemoteReceiverServer
    private val memoryCleanupGateway by lazy { AndroidMemoryCleanupGateway(this) }
    private val accountSwitcher by lazy { AndroidGeminiAccountSwitcher(this) }
    private val usageLocalDataSource by lazy { DataStoreMultiGeminiUsageDataSource(this) }
    private val networkLockGuard = Any()
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var executionWakeLock: PowerManager.WakeLock? = null
    private var wifiLostDebounceJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        store = RemoteAutomationStore.getInstance(this)
        environmentGateway = AndroidEnvironmentGateway(this)

        wifiMonitor = RemoteWifiMonitor(
            context = this,
            onWifiChanged = { handleWifiChanged() },
            onWifiLost = ::handleWifiLost
        )
        advertiser = RemoteServiceAdvertiser(
            context = this,
            scope = serviceScope,
            serviceNameProvider = { "GemGemGen ${deviceName()}" },
            receiverIdProvider = { store.installationId() },
            isReadyProvider = { !store.isUserDisconnected() },
            isWifiConnected = { wifiMonitor.isWifiConnected() },
            activePortProvider = { server.activePort() },
            onRegistered = { serviceName ->
                val isPairedNow = !store.isUserDisconnected()
                RemoteAutomationStateHub.update {
                    it.copy(
                        isReceiverRunning = true,
                        isPaired = isPairedNow,
                        message = receiverReadyMessage(serviceName)
                    )
                }
            },
            onRegistrationFailed = { message ->
                RemoteAutomationStateHub.update {
                    it.copy(isPaired = false, message = message)
                }
            }
        )
        server = RemoteReceiverServer(
            scope = serviceScope,
            executeRemoteAutomation = ExecuteRemoteAutomationUseCase(
                automation = AndroidAutomationRuntimeProvider.get(this)
            ),
            receiverIdProvider = { store.installationId() },
            registeredServiceNameProvider = {
                advertiser.lastRegisteredServiceName.ifBlank { "GemGemGen ${deviceName()}" }
            },
            compactDeviceNameProvider = ::compactDeviceName,
            isReceiverModeActive = { store.mode() == AutomationMode.RECEIVER },
            executionConditionsProvider = ::executionConditions,
            onServerListening = { port ->
                if (!store.isUserDisconnected() && wifiMonitor.isWifiConnected()) {
                    acquireNetworkLocks()
                }
                advertiser.registerIfNeeded(port, resetFailureCount = true)
                publishEndpointAddress(port)
            },
            onSenderConnected = ::markConnectedFromSender,
            onSenderDisconnected = ::handleSenderDisconnected,
            onCleanMemory = { memoryCleanupGateway.cleanMemory() },
            onSwitchAccount = { email, alias ->
                runCatching {
                    usageLocalDataSource.selectAccountByEmailOrAlias(email = email, alias = alias)
                }
                accountSwitcher.switchAccount(
                    email = email,
                    alias = alias,
                    // 수신 기기에서는 계정 전환 후 Gemini 앱에 그대로 머물러 전환 결과를 육안으로 확인할 수 있게 합니다.
                    returnToHostApp = false
                )
            },
            stateMessageFormatter = ::stateMessage,
            onActiveSessionChanged = ::handleActiveSessionChanged
        )

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        val isReady = !store.isUserDisconnected()
        if (isReady && wifiMonitor.isWifiConnected()) {
            acquireNetworkLocks()
        }
        RemoteAutomationStateHub.update {
            it.copy(
                mode = AutomationMode.RECEIVER,
                isReceiverRunning = true,
                isPaired = isReady,
                message = receiverReadyMessage()
            )
        }
        wifiMonitor.start()
        server.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                wifiLostDebounceJob?.cancel()
                wifiLostDebounceJob = null
                store.saveMode(AutomationMode.NORMAL)
                stopSelf()
            }
            ACTION_DISCONNECT -> {
                wifiLostDebounceJob?.cancel()
                wifiLostDebounceJob = null
                store.saveUserDisconnected(true)
                releaseNetworkLocks()
                RemoteAutomationStateHub.update {
                    it.copy(isPaired = false, message = "원격 연결을 끊었습니다.")
                }
                server.activePort()?.let { advertiser.register(it) }
            }
            ACTION_REREGISTER -> {
                wifiLostDebounceJob?.cancel()
                wifiLostDebounceJob = null
                store.saveUserDisconnected(false)
                if (wifiMonitor.isWifiConnected()) {
                    acquireNetworkLocks()
                }
                RemoteAutomationStateHub.update {
                    it.copy(
                        isReceiverRunning = true,
                        isPaired = false,
                        automationState = AutomationRunState.Idle,
                        message = "Wi-Fi 수신 연결을 새로고침하는 중..."
                    )
                }
                serviceScope.launch {
                    server.terminateActiveSession()
                    val port = server.activePort()
                    if (port != null && port > 0) {
                        advertiser.register(port, resetFailureCount = true)
                    } else {
                        server.start()
                    }
                }
            }
            else -> {
                val port = server.activePort()
                if (port != null && port > 0) {
                    val isReady = !store.isUserDisconnected()
                    RemoteAutomationStateHub.update {
                        it.copy(
                            mode = AutomationMode.RECEIVER,
                            isReceiverRunning = true,
                            isPaired = isReady,
                            message = receiverReadyMessage()
                        )
                    }
                }
            }
        }
        return if (intent?.action != ACTION_STOP && store.mode() == AutomationMode.RECEIVER) {
            START_STICKY
        } else {
            START_NOT_STICKY
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        wifiLostDebounceJob?.cancel()
        wifiLostDebounceJob = null
        wifiMonitor.stop()
        releaseExecutionWakeLock()
        releaseNetworkLocks()
        advertiser.unregister()
        server.stop()
        serviceScope.cancel()
        RemoteAutomationStateHub.update {
            it.copy(
                mode = store.mode(),
                isReceiverRunning = false,
                isPaired = false,
                automationState = AutomationRunState.Idle,
                receiverEndpointAddress = "",
                message = if (store.mode() == AutomationMode.RECEIVER) {
                    "수신 대기가 중단되었습니다."
                } else {
                    ""
                }
            )
        }
        super.onDestroy()
    }

    private fun markConnectedFromSender() {
        val wasDisconnected = store.isUserDisconnected()
        if (wasDisconnected) {
            store.saveUserDisconnected(false)
            server.activePort()?.let { advertiser.register(it, resetFailureCount = true) }
        }
        if (wifiMonitor.isWifiConnected()) {
            acquireNetworkLocks()
        }
        if (!RemoteAutomationStateHub.status.value.isPaired) {
            RemoteAutomationStateHub.update {
                it.copy(isPaired = true, message = receiverReadyMessage())
            }
        }
    }

    private fun handleSenderDisconnected() {
        store.saveUserDisconnected(true)
        releaseNetworkLocks()
        RemoteAutomationStateHub.update {
            it.copy(isPaired = false, message = "송신 기기와의 연결이 끊어졌습니다.")
        }
        server.activePort()?.let { advertiser.register(it) }
    }

    private fun handleWifiChanged() {
        wifiLostDebounceJob?.cancel()
        wifiLostDebounceJob = null
        if (!store.isUserDisconnected() && wifiMonitor.isWifiConnected()) {
            acquireNetworkLocks()
        }
        val port = server.activePort()
        publishEndpointAddress(port)
        if (port != null && port > 0) {
            advertiser.registerIfNeeded(port, resetFailureCount = true)
        } else {
            server.start()
        }
    }

    private fun handleWifiLost() {
        wifiLostDebounceJob?.cancel()
        wifiLostDebounceJob = serviceScope.launch {
            delay(WIFI_LOST_DEBOUNCE_MS)
            if (wifiMonitor.isWifiConnected()) return@launch
            releaseNetworkLocks()
            RemoteAutomationStateHub.update {
                it.copy(
                    isPaired = false,
                    receiverEndpointAddress = "",
                    message = "Wi-Fi 연결이 끊어졌습니다."
                )
            }
        }
    }

    private fun handleActiveSessionChanged(isActive: Boolean) {
        if (isActive) {
            acquireExecutionWakeLock()
        } else {
            releaseExecutionWakeLock()
        }
    }

    private fun executionConditions(targetApp: AutomationTargetApp): RemoteExecutionConditions {
        val report = environmentGateway.check()
        val powerManager = getSystemService(PowerManager::class.java)
        val keyguardManager = getSystemService(KeyguardManager::class.java)
        val runState = AndroidAutomationRuntimeProvider.get(this).runState.value
        return RemoteExecutionConditions(
            isWifiConnected = wifiMonitor.isWifiConnected(),
            isScreenInteractive = powerManager.isInteractive,
            isDeviceLocked = keyguardManager.isDeviceLocked,
            isTargetAppInstalled = report.status.isTargetAppInstalled(targetApp),
            isAccessibilityServiceEnabled = report.status.isAccessibilityServiceEnabled,
            hasWriteSecureSettingsPermission = report.status.hasWriteSecureSettingsPermission,
            isWildcardDirectoryAccessible = report.status.isWildcardDirectoryAccessible,
            hasOverlayPermission = report.status.hasOverlayPermission,
            isAutomationBusy = runState is AutomationRunState.Running
        )
    }

    private fun publishEndpointAddress(port: Int?) {
        val address = if (port != null && port > 0) {
            val ipv4 = wifiMonitor.currentWifiIpv4()
            if (!ipv4.isNullOrBlank()) "$ipv4:$port" else ""
        } else {
            ""
        }
        RemoteAutomationStateHub.update { it.copy(receiverEndpointAddress = address) }
    }

    /** 수신 대기 활성 중에는 Wi-Fi 저지연 락과 멀티캐스트 락을 함께 유지해 대기 중 mDNS 응답 누락을 방지합니다. */
    private fun acquireNetworkLocks() {
        val wifiManager = getSystemService(WifiManager::class.java) ?: return
        synchronized(networkLockGuard) {
            if (wifiLock?.isHeld != true) {
                runCatching {
                    val lock = wifiLock ?: wifiManager.createWifiLock(
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                        WIFI_LOCK_TAG
                    ).apply { setReferenceCounted(false) }
                    lock.acquire()
                    wifiLock = lock
                }
            }
            if (multicastLock?.isHeld != true) {
                runCatching {
                    val lock = multicastLock ?: wifiManager.createMulticastLock(MULTICAST_LOCK_TAG).apply {
                        setReferenceCounted(false)
                    }
                    lock.acquire()
                    multicastLock = lock
                }
            }
        }
    }

    private fun acquireExecutionWakeLock() {
        val powerManager = getSystemService(PowerManager::class.java) ?: return
        synchronized(networkLockGuard) {
            if (executionWakeLock?.isHeld == true) return
            runCatching {
                val lock = executionWakeLock ?: powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    EXECUTION_WAKE_LOCK_TAG
                ).apply { setReferenceCounted(false) }
                lock.acquire(EXECUTION_WAKE_LOCK_TIMEOUT_MS)
                executionWakeLock = lock
            }
        }
    }

    private fun releaseExecutionWakeLock() {
        synchronized(networkLockGuard) {
            runCatching {
                if (executionWakeLock?.isHeld == true) executionWakeLock?.release()
            }
            executionWakeLock = null
        }
    }

    private fun releaseNetworkLocks() {
        synchronized(networkLockGuard) {
            runCatching {
                if (wifiLock?.isHeld == true) wifiLock?.release()
            }
            wifiLock = null
            runCatching {
                if (multicastLock?.isHeld == true) multicastLock?.release()
            }
            multicastLock = null
        }
    }

    private fun compactDeviceName(): String {
        return formatCompactRemoteDeviceName(deviceName(), fallback = DEFAULT_RECEIVER_LABEL)
    }

    private fun receiverReadyMessage(registeredName: String = deviceName()): String {
        return if (store.isUserDisconnected()) {
            "$registeredName 연결 해제됨 · 새로고침을 눌러 다시 연결하세요."
        } else {
            "$registeredName 수신 대기 중 · 자동 연결 활성화됨"
        }
    }

    private fun stateMessage(state: AutomationRunState): String {
        return when (state) {
            AutomationRunState.Idle -> receiverReadyMessage()
            is AutomationRunState.Running -> state.step
            AutomationRunState.Success -> "자동화가 완료되었습니다."
            AutomationRunState.Stopped -> "자동화를 중지했습니다."
            is AutomationRunState.Failure -> state.message
        }
    }

    private fun deviceName(): String {
        val configured = Settings.Global.getString(contentResolver, "device_name")
        return configured?.takeIf(String::isNotBlank) ?: Build.MODEL
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "원격 자동화 수신",
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    private fun buildNotification(): android.app.Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            intent(this).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("원격 자동화 수신 대기 중")
            .setContentText("같은 Wi-Fi의 요청을 기다리고 있습니다.")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, "수신 중지", stopIntent)
            .build()
    }

    companion object {
        private const val NOTIFICATION_CHANNEL_ID = "remote_automation_receiver"
        private const val NOTIFICATION_ID = 4102
        private const val WIFI_LOCK_TAG = "gemgemgen:receiver_wifi"
        private const val MULTICAST_LOCK_TAG = "gemgemgen:receiver_multicast"
        private const val EXECUTION_WAKE_LOCK_TAG = "gemgemgen:receiver_execution"
        private const val EXECUTION_WAKE_LOCK_TIMEOUT_MS = 30 * 60_000L
        private const val WIFI_LOST_DEBOUNCE_MS = 3_000L
        private const val ACTION_STOP = "com.example.gemgemgen.remote.STOP_RECEIVER"
        const val ACTION_DISCONNECT = "com.example.gemgemgen.remote.DISCONNECT_RECEIVER"
        const val ACTION_REREGISTER = "com.example.gemgemgen.remote.REREGISTER_RECEIVER"

        fun intent(context: Context): Intent {
            return Intent(context, RemoteAutomationReceiverService::class.java)
        }
    }
}
