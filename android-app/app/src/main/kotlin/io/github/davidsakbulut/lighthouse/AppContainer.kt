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

    private val serverDeps = ServerDependencies(
        scheduler = scheduler,
        models = models,
        engineStatus = { listOf(engine.getStatus()) },
        modelControl = models,
        webSearch = FallbackSearch(DuckDuckGoSearch(enabled = webSearch::current), WikipediaSearch()),
    )

    /** Rebuilt by [serverForCurrentPort] when the port changes; the service starts and stops it. */
    @Volatile
    var server: LighthouseServer = buildServer(ports.current())
        private set

    val controller = ServerController(ports.current())

    /** The server for the port chosen now. Call only while the server is stopped. */
    fun serverForCurrentPort(): LighthouseServer {
        val port = ports.current()
        if (server.port != port) server = buildServer(port)
        controller.update { it.copy(port = port) }
        return server
    }

    private fun buildServer(port: Int) = LighthouseServer(
        ServerConfig(port = port, mdnsName = mdnsName(), apiKey = apiKeys::current),
        serverDeps,
    )

    companion object {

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
