// 역할: 일반 모드에서 무음 포그라운드 서비스로 상주하며 전용 mDNS 광고와 NormalPeerServer를 운영해 백그라운드에서도 상대 기기의 계정 전환 명령을 수신합니다.
package com.example.gemgemgen.remote.android

import android.app.KeyguardManager
import android.app.Notification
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
import com.example.gemgemgen.automation.android.AndroidGeminiAccountSwitcher
import com.example.gemgemgen.automation.android.GeminiAccessibilityService
import com.example.gemgemgen.automation.android.ProcessAutomationHolder
import com.example.gemgemgen.automation.domain.AutomationMode
import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.usecase.SwitchGeminiAccountResult
import com.example.gemgemgen.environment.android.AndroidEnvironmentGateway
import com.example.gemgemgen.remote.domain.NormalPeerReceiverConditions
import com.example.gemgemgen.remote.protocol.RemoteAutomationProtocol
import com.example.gemgemgen.ui.MainActivity
import com.example.gemgemgen.usage.android.DataStoreMultiGeminiUsageDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class NormalPeerAccountService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var store: RemoteAutomationStore
    private lateinit var environmentGateway: AndroidEnvironmentGateway
    private lateinit var wifiMonitor: RemoteWifiMonitor
    private lateinit var advertiser: RemoteServiceAdvertiser
    private lateinit var server: NormalPeerServer
    private val accountSwitcher by lazy { AndroidGeminiAccountSwitcher(this) }
    private val usageLocalDataSource by lazy { DataStoreMultiGeminiUsageDataSource(this) }
    private val networkLockGuard = Any()
    private var multicastLock: WifiManager.MulticastLock? = null
    private var multicastReleaseJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        store = RemoteAutomationStore.getInstance(this)
        environmentGateway = AndroidEnvironmentGateway(this)

        wifiMonitor = RemoteWifiMonitor(
            context = this,
            onWifiChanged = { handleWifiChanged() },
            onWifiLost = { releaseMulticastLock() }
        )
        advertiser = RemoteServiceAdvertiser(
            context = this,
            scope = serviceScope,
            serviceNameProvider = { "GemGemGen ${deviceName()}" },
            receiverIdProvider = { store.installationId() },
            isReadyProvider = { store.mode() == AutomationMode.NORMAL },
            isWifiConnected = { wifiMonitor.isWifiConnected() },
            activePortProvider = { server.activePort() },
            onRegistered = {},
            onRegistrationFailed = {},
            serviceType = RemoteAutomationProtocol.NORMAL_PEER_SERVICE_TYPE
        )
        server = NormalPeerServer(
            scope = serviceScope,
            receiverIdProvider = { store.installationId() },
            registeredServiceNameProvider = {
                advertiser.lastRegisteredServiceName.ifBlank { "GemGemGen ${deviceName()}" }
            },
            isNormalModeActive = { store.mode() == AutomationMode.NORMAL },
            conditionsProvider = ::receiverConditions,
            onServerListening = { port ->
                if (store.mode() == AutomationMode.NORMAL && wifiMonitor.isWifiConnected()) {
                    acquireTemporaryMulticastLock()
                }
                advertiser.register(port, resetFailureCount = true)
            },
            onSwitchAccount = ::performPeerAccountSwitch
        )

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        isRunning = true

        if (store.mode() != AutomationMode.NORMAL) {
            stopSelf()
            return
        }
        wifiMonitor.start()
        server.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (store.mode() != AutomationMode.NORMAL) {
            stopSelf()
            return START_NOT_STICKY
        }
        val port = server.activePort()
        if (port == null || port <= 0) {
            server.start()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        if (::wifiMonitor.isInitialized) {
            wifiMonitor.stop()
        }
        releaseMulticastLock()
        if (::advertiser.isInitialized) {
            advertiser.unregister()
        }
        if (::server.isInitialized) {
            server.stop()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private suspend fun performPeerAccountSwitch(
        email: String,
        alias: String
    ): SwitchGeminiAccountResult {
        val result = accountSwitcher.switchAccount(
            email = email,
            alias = alias,
            // 일반 모드 상대 기기에서는 전환 완료 후 GemGemGen 앱으로 자동 복귀합니다.
            returnToHostApp = true
        )
        if (result is SwitchGeminiAccountResult.Success) {
            runCatching {
                usageLocalDataSource.selectAccountByEmailOrAlias(email = email, alias = alias)
            }
        }
        return result
    }

    private fun handleWifiChanged() {
        if (store.mode() != AutomationMode.NORMAL) return
        if (wifiMonitor.isWifiConnected()) {
            acquireTemporaryMulticastLock()
        }
        val port = server.activePort()
        if (port != null && port > 0) {
            advertiser.registerIfNeeded(port, resetFailureCount = true)
        } else {
            server.start()
        }
    }

    private fun receiverConditions(): NormalPeerReceiverConditions {
        val report = environmentGateway.check()
        val powerManager = getSystemService(PowerManager::class.java)
        val keyguardManager = getSystemService(KeyguardManager::class.java)
        val isLocalAutomationRunning =
            ProcessAutomationHolder.current()?.runState?.value is AutomationRunState.Running
        val isAccessibilityBusy =
            GeminiAccessibilityService.activeService?.isBusyForPeerAccountSwitch() == true
        return NormalPeerReceiverConditions(
            isNormalMode = store.mode() == AutomationMode.NORMAL,
            isLocalAutomationRunning = isLocalAutomationRunning,
            isAccessibilityBusy = isAccessibilityBusy,
            isScreenInteractive = powerManager.isInteractive,
            isDeviceLocked = keyguardManager.isDeviceLocked,
            isGeminiInstalled = report.status.isGeminiInstalled,
            isAccessibilityServiceEnabled = report.status.isAccessibilityServiceEnabled
        )
    }

    /** mDNS 광고 등록/재탐색 직후 짧은 창(15초) 동안만 멀티캐스트 락을 유지한 뒤 자동 해제해 대기 배터리를 절약합니다. */
    private fun acquireTemporaryMulticastLock() {
        val wifiManager = getSystemService(WifiManager::class.java) ?: return
        synchronized(networkLockGuard) {
            if (multicastLock?.isHeld != true) {
                runCatching {
                    val lock = multicastLock ?: wifiManager.createMulticastLock(MULTICAST_LOCK_TAG).apply {
                        setReferenceCounted(false)
                    }
                    lock.acquire()
                    multicastLock = lock
                }
            }
            multicastReleaseJob?.cancel()
            multicastReleaseJob = serviceScope.launch {
                delay(MULTICAST_LOCK_HOLD_MS)
                releaseMulticastLock()
            }
        }
    }

    private fun releaseMulticastLock() {
        synchronized(networkLockGuard) {
            multicastReleaseJob?.cancel()
            multicastReleaseJob = null
            runCatching {
                if (multicastLock?.isHeld == true) multicastLock?.release()
            }
            multicastLock = null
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
                "일반 모드 기기 연동",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
        )
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("일반 모드 기기 연동 대기 중")
            .setContentText("같은 Wi-Fi의 계정 전환 명령을 받을 준비가 되어 있습니다.")
            .setContentIntent(openIntent)
            .setSilent(true)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val NOTIFICATION_CHANNEL_ID = "normal_peer_account"
        private const val NOTIFICATION_ID = 4103
        private const val MULTICAST_LOCK_TAG = "gemgemgen:normal_peer_multicast"
        private const val MULTICAST_LOCK_HOLD_MS = 15_000L

        @Volatile
        var isRunning: Boolean = false
            private set

        fun intent(context: Context): Intent {
            return Intent(context, NormalPeerAccountService::class.java)
        }
    }
}
