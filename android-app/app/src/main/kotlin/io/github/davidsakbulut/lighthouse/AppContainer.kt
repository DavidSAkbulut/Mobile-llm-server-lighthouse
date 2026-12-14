package io.github.davidsakbulut.lighthouse

import android.content.Context
import android.os.Build
import io.github.davidsakbulut.lighthouse.inference.engines.llamacpp.LlamaCppEngine
import io.github.davidsakbulut.lighthouse.models.ModelManager
import io.github.davidsakbulut.lighthouse.scheduler.DefaultInferenceScheduler
import io.github.davidsakbulut.lighthouse.server.LighthouseServer
import io.github.davidsakbulut.lighthouse.server.ServerConfig
import io.github.davidsakbulut.lighthouse.server.ServerDependencies
import io.github.davidsakbulut.lighthouse.server.search.BraveSearch
import io.github.davidsakbulut.lighthouse.service.ApiKeyStore
import io.github.davidsakbulut.lighthouse.service.SearchKeyStore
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

    val searchKeys = SearchKeyStore(context.applicationContext)

    val server = LighthouseServer(
        ServerConfig(port = PORT, mdnsName = mdnsName(), apiKey = apiKeys::current),
        ServerDependencies(
            scheduler = scheduler,
            models = models,
            engineStatus = { listOf(engine.getStatus()) },
            modelControl = models,
            webSearch = BraveSearch(searchKeys::current),
        ),
    )

    val controller = ServerController(PORT)

    companion object {
        const val PORT = 8080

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
