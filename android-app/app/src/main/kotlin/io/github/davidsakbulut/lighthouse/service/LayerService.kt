package io.github.davidsakbulut.lighthouse.service

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.util.Log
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
        }
        return Binder()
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
    }
}
