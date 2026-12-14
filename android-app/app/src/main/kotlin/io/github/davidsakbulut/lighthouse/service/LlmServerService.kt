package io.github.davidsakbulut.lighthouse.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import io.github.davidsakbulut.lighthouse.MainActivity
import io.github.davidsakbulut.lighthouse.R
import io.github.davidsakbulut.lighthouse.appContainer
import io.github.davidsakbulut.lighthouse.feature.server.ServerUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the Ktor server alive while the app is in the background, announces it as
 * lighthouse.local, and publishes the addresses to [ServerController] for the UI.
 */
class LlmServerService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var running = false
    private var notifiedUrl: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_STICKY
        running = true

        val container = appContainer
        container.controller.update { it.copy(status = ServerUiState.Status.Starting, error = null) }
        startInForeground(buildNotification(null))
        acquireLocks()

        scope.launch {
            try {
                container.server.start()
            } catch (e: Throwable) {
                Log.e(TAG, "Server failed to start", e)
                container.controller.update {
                    it.copy(status = ServerUiState.Status.Stopped, error = "Could not open port ${io.github.davidsakbulut.lighthouse.AppContainer.PORT}: ${e.message}")
                }
                running = false
                stopSelf()
                return@launch
            }
            watchNetwork()
            launch { container.models.restoreLastLoaded() }
            while (isActive) {
                publishState()
                delay(3_000)
            }
        }
        return START_STICKY
    }

    private suspend fun publishState() {
        val container = appContainer
        val addresses = container.server.addresses()
        val models = runCatching { container.models.listModels() }.getOrDefault(emptyList())
        container.controller.update {
            it.copy(
                status = ServerUiState.Status.Running,
                hostnameUrl = addresses.hostnameUrl,
                ipUrls = addresses.ipUrls,
                installedModels = models.size,
                loadedModel = models.firstOrNull { m -> m.loaded }?.name,
            )
        }
        val url = addresses.ipUrls.firstOrNull()
        if (url != notifiedUrl) {
            notifiedUrl = url
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(url))
        }
    }

    /** Wi-Fi changes (new network, DHCP renew, hotspot on/off) → re-announce on the new IP. */
    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh()
            override fun onLost(network: Network) = refresh()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = refresh()
            private fun refresh() {
                appContainer.server.refreshNetwork()
                scope.launch { publishState() }
            }
        }
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        runCatching { cm.registerNetworkCallback(request, callback) }.onSuccess { networkCallback = callback }
    }

    private fun acquireLocks() {
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
        // Android drops incoming multicast without this lock, so mDNS queries would go unanswered.
        multicastLock = wifi.createMulticastLock("lighthouse:mdns").apply { setReferenceCounted(false); acquire() }
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wifi.createWifiLock(mode, "lighthouse:wifi").apply { setReferenceCounted(false); acquire() }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lighthouse:server").apply { setReferenceCounted(false); acquire() }
    }

    override fun onDestroy() {
        scope.cancel()
        networkCallback?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        val container = appContainer
        runCatching { container.server.stop() }
        multicastLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
        wakeLock?.takeIf { it.isHeld }?.release()
        running = false
        container.controller.update {
            it.copy(status = ServerUiState.Status.Stopped, hostnameUrl = null, ipUrls = emptyList())
        }
        super.onDestroy()
    }

    private fun startInForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(url: String?): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_server), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LlmServerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_lighthouse)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(url?.let { getString(R.string.notification_open, it) } ?: getString(R.string.notification_starting))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.action_stop), stop).build())
            .build()
    }

    companion object {
        private const val TAG = "LlmServerService"
        private const val CHANNEL_ID = "server"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "io.github.davidsakbulut.lighthouse.STOP_SERVER"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, LlmServerService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LlmServerService::class.java))
        }
    }
}
