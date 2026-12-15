package io.github.davidsakbulut.lighthouse

import android.content.Context
import android.os.Build
import io.github.davidsakbulut.lighthouse.inference.engines.llamacpp.LlamaCppEngine
import io.github.davidsakbulut.lighthouse.models.ModelManager
import io.github.davidsakbulut.lighthouse.scheduler.DefaultInferenceScheduler
import io.github.davidsakbulut.lighthouse.server.LighthouseServer
import io.github.davidsakbulut.lighthouse.server.ServerConfig
import io.github.davidsakbulut.lighthouse.server.ServerDependencies
import io.github.davidsakbulut.lighthouse.server.search.DuckDuckGoSearch
import io.github.davidsakbulut.lighthouse.server.search.FallbackSearch
import io.github.davidsakbulut.lighthouse.server.search.WikipediaSearch
import io.github.davidsakbulut.lighthouse.service.ApiKeyStore
import io.github.davidsakbulut.lighthouse.service.MeshSettings
import io.github.davidsakbulut.lighthouse.server.mesh.MeshConfig
import io.github.davidsakbulut.lighthouse.server.mesh.LayerOffer
import io.github.davidsakbulut.lighthouse.inference.LayerPlanner
import io.github.davidsakbulut.lighthouse.inference.LayerSplit
import io.github.davidsakbulut.lighthouse.inference.Lender
import kotlinx.coroutines.launch
import io.github.davidsakbulut.lighthouse.service.LayerService
import io.github.davidsakbulut.lighthouse.server.mesh.MeshIdentity
import io.github.davidsakbulut.lighthouse.service.PortSettings
import io.github.davidsakbulut.lighthouse.service.WebSearchSettings
import io.github.davidsakbulut.lighthouse.service.ServerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/**
 * Manual DI: one instance of each layer for the whole process. Every inference call still goes
 * Ktor → scheduler → InferenceEngine; nothing here talks to llama.cpp directly.
 */
class AppContainer(context: Context) {
    /** Lives as long as the process: downloads and model loads must outlive any one screen. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val modelsDir: File = File(context.filesDir, "models").apply { mkdirs() }

    val engine = LlamaCppEngine()

    val models = ModelManager(context.applicationContext, modelsDir, engine, appScope)

    val scheduler = DefaultInferenceScheduler(
        resolveEngine = { modelId -> engine.takeIf { it.getStatus().loadedModelId == modelId } },
    )

    val apiKeys = ApiKeyStore(context.applicationContext)

    val webSearch = WebSearchSettings(context.applicationContext)

    val ports = PortSettings(context.applicationContext)

    val mesh = MeshSettings(context.applicationContext)

    private val appContext = context.applicationContext

    /** The layer server process while this phone lends layers; null otherwise. */
    private var layerService: LayerService.Connection? = null

    /** This phone's TLS key for the mesh, made once and kept in private storage. */
    private val meshIdentity: MeshIdentity by lazy {
        val file = File(context.filesDir, "mesh-identity.p12")
        runCatching { MeshIdentity.load(file.readBytes()) }.getOrElse {
            MeshIdentity.generate("lighthouse-${mesh.nodeId}").also { id ->
                val tmp = File(file.path + ".tmp")
                tmp.writeBytes(id.save())
                tmp.renameTo(file)
            }
        }
    }

    private val serverDeps = ServerDependencies(
        scheduler = scheduler,
        models = models,
        engineStatus = { listOf(engine.getStatus()) },
        modelControl = models,
        webSearch = FallbackSearch(DuckDuckGoSearch(enabled = webSearch::current), WikipediaSearch()),
    )

    /** Rebuilt by [serverForCurrentPort] when the port or mesh changes; the service starts and stops it. */
    @Volatile
    var server: LighthouseServer = buildServer(ports.current(), meshConfig())
        private set

    @Volatile
    private var builtMesh: MeshConfig? = meshConfig()

    init {
        syncLayerService(builtMesh)
        models.splitPlanner = { bytes, fits -> planSplit(bytes, fits) }
    }

    val controller = ServerController(ports.current())

    /** The server for the port and mesh chosen now. Call only while the server is stopped. */
    fun serverForCurrentPort(): LighthouseServer {
        val port = ports.current()
        val meshNow = meshConfig()
        if (server.port != port || builtMesh != meshNow) {
            server.close()
            server = buildServer(port, meshNow)
            builtMesh = meshNow
            syncLayerService(meshNow)
        }
        controller.update { it.copy(port = port) }
        return server
    }

    private fun buildServer(port: Int, mesh: MeshConfig?) = LighthouseServer(
        ServerConfig(port = port, mdnsName = mdnsName(), apiKey = apiKeys::current, mesh = mesh),
        serverDeps,
        log = { android.util.Log.i("LighthouseMesh", it) },
        freeMemoryMb = ::freeMemoryMb,
        tuneLayerSocket = ::fastKeepAlive,
        onLayerLink = ::onLayerLink,
    )

    /**
     * Probes an idle layer link every few seconds, so a lending phone that vanished ends the link
     * in about 15 s (ggml then stops with an error) instead of leaving the model waiting forever.
     * A phone busy computing still answers the probes. Linux option numbers; Android has no names.
     */
    private fun fastKeepAlive(socket: java.net.Socket) {
        socket.keepAlive = true
        android.os.ParcelFileDescriptor.fromSocket(socket).use { pfd ->
            val fd = pfd.fileDescriptor
            val tcp = android.system.OsConstants.IPPROTO_TCP
            android.system.Os.setsockoptInt(fd, tcp, TCP_KEEPIDLE, 5)
            android.system.Os.setsockoptInt(fd, tcp, TCP_KEEPINTVL, 3)
            android.system.Os.setsockoptInt(fd, tcp, TCP_KEEPCNT, 3)
            // Data sent but never acknowledged (the peer is gone while we talk) also ends the link.
            android.system.Os.setsockoptInt(fd, tcp, TCP_USER_TIMEOUT, 20_000)
        }
    }

    /**
     * RAM a split could use here: what is free plus what this phone's own model holds, since
     * a lending phone frees its model when layers arrive and a splitting one replaces it.
     */
    private fun freeMemoryMb(): Long {
        val info = android.app.ActivityManager.MemoryInfo()
        appContext.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(info)
        val ownModel = engine.loadedMemoryBytes.coerceAtLeast(0)
        return (info.availMem + ownModel) / (1024 * 1024)
    }

    /** Another phone opened a layer link: free this phone's own model to make room for its layers. */
    private fun onLayerLink() {
        val own = engine.loadedModelId ?: return
        appScope.launch {
            android.util.Log.i("LighthouseMesh", "lending layers: unloading $own to make room")
            models.unload(own)
        }
    }

    /** Runs the layer server process exactly while the mesh config lends layers, on its port. */
    @Synchronized
    private fun syncLayerService(config: MeshConfig?) {
        val port = config?.layers?.serverPort
        if (layerService?.port == port) return
        layerService?.unbind()
        layerService = port?.let { LayerService.Connection(appContext, it).apply { bind() } }
    }

    /**
     * Splits a model across the phones that lend layers when it does not fit here (or always, when
     * measuring); [LayerPlanner] decides which phones and how much each takes. Null keeps it here.
     */
    private fun planSplit(fileBytes: Long, fitsHere: Boolean): LayerSplit? {
        val state = mesh.current()
        if (!state.enabled || !state.split || (fitsHere && !mesh.splitAlways)) return null
        val lenders = server.layerPeers().map { Lender(it.name, it.endpoint, it.freeMb) }
        val modelMb = fileBytes / (1024 * 1024)
        val split = LayerPlanner.plan(modelMb, freeMemoryMb(), lenders, force = fitsHere) ?: return null
        val names = split.endpoints.map { e -> lenders.first { it.endpoint == e }.name }
        android.util.Log.i(
            "LighthouseMesh",
            "split $modelMb MiB: " + names.zip(split.shares).joinToString { (n, s) -> "$n ${"%.0f".format(s * 100)}%" },
        )
        return split
    }

    /** Null while mesh is off. */
    private fun meshConfig(): MeshConfig? {
        val state = mesh.current()
        if (!state.enabled) return null
        return MeshConfig(
            nodeId = mesh.nodeId, nodeName = Build.MODEL ?: "phone", secret = state.key,
            identity = meshIdentity, tlsPort = meshTlsPort(ports.current()),
            layers = if (state.lend) meshLayerOffer(ports.current()) else null,
        )
    }

    companion object {

        /** The encrypted mesh door sits next to the HTTP port: 8080 → 8081. */
        fun meshTlsPort(httpPort: Int): Int = if (httpPort < 65535) httpPort + 1 else httpPort - 1

        /** Then the layer door and, on 127.0.0.1 only, the layer server: 8080 → 8082 and 8083. */
        fun meshLayerOffer(httpPort: Int): LayerOffer =
            if (httpPort <= 65532) LayerOffer(httpPort + 2, httpPort + 3) else LayerOffer(httpPort - 2, httpPort - 3)

        private const val TCP_KEEPIDLE = 4
        private const val TCP_KEEPINTVL = 5
        private const val TCP_KEEPCNT = 6
        private const val TCP_USER_TIMEOUT = 18

        /**
         * An emulator's mDNS answers reach the host computer with an address only the emulator can
         * use, and would hide a real phone's lighthouse.local on the same machine; give it its own name.
         */
        private fun mdnsName(): String {
            val emulator = Build.FINGERPRINT.contains("generic") || Build.HARDWARE in setOf("ranchu", "goldfish") ||
                Build.PRODUCT.startsWith("sdk_gphone")
            return if (emulator) "lighthouse-emulator" else "lighthouse"
        }
    }
}
