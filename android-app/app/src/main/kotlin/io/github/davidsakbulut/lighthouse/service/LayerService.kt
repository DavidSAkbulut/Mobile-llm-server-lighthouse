package io.github.davidsakbulut.lighthouse.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.util.Log
import io.github.davidsakbulut.lighthouse.MainActivity
import io.github.davidsakbulut.lighthouse.R
import io.github.davidsakbulut.lighthouse.inference.engines.llamacpp.LayerServer

/**
 * Runs llama.cpp's layer server (RPC) for other phones' split models, in a process of its own
 * (":layers"): the server never returns and ggml aborts on a broken link, which must not take the
 * app with it. It listens on 127.0.0.1 only; other phones come in through the mesh's TLS door.
 */
class LayerService : Service() {
    @Volatile private var started = false

    override fun onBind(intent: Intent): IBinder {
        val port = intent.getIntExtra(EXTRA_PORT, 0)
        if (!started && port in 1..65535) {
            started = true
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            Thread({ runCatching { LayerServer.serve(port, threads) }.onFailure { Log.e(TAG, "layer server stopped", it) } }, "lighthouse-layers")
                .apply { isDaemon = true }.start()
            keepInForeground()
        }
        return Binder()
    }

    /**
     * A foreground service is the last thing Android's low-memory killer ends, which a phone with
     * little RAM needs while it holds another phone's layers. Android may refuse when the app is
     * in the background; the process then keeps running as a bound service, as before.
     */
    private fun keepInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_layers), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_lighthouse)
            .setContentTitle(getString(R.string.notification_layers))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure { Log.w(TAG, "could not run in the foreground: ${it.message}") }
    }

    override fun onUnbind(intent: Intent): Boolean {
        stopSelf()
        return false
    }

    // The layer server cannot be stopped from inside; ending the process frees its port and memory.
    override fun onDestroy() = Process.killProcess(Process.myPid())

    /** Keeps the layer process running while bound. */
    class Connection(private val context: Context, val port: Int) : ServiceConnection {
        fun bind() = context.bindService(
            Intent(context, LayerService::class.java).putExtra(EXTRA_PORT, port),
            this,
            Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT,
        )

        fun unbind() = runCatching { context.unbindService(this) }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }

    private companion object {
        const val TAG = "LighthouseLayers"
        const val EXTRA_PORT = "port"
        const val CHANNEL_ID = "layers"
        const val NOTIFICATION_ID = 2
    }
}
