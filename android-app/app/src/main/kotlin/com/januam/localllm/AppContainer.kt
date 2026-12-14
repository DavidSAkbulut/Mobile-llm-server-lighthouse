package com.januam.localllm

import android.content.Context
import com.januam.localllm.inference.engines.llamacpp.LlamaCppEngine
import com.januam.localllm.models.ModelManager
import com.januam.localllm.scheduler.DefaultInferenceScheduler
import com.januam.localllm.server.LighthouseServer
import com.januam.localllm.server.ServerConfig
import com.januam.localllm.server.ServerDependencies
import com.januam.localllm.service.ServerController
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

    val server = LighthouseServer(
        ServerConfig(port = PORT, mdnsName = "lighthouse"),
        ServerDependencies(
            scheduler = scheduler,
            models = models,
            engineStatus = { listOf(engine.getStatus()) },
            modelControl = models,
        ),
    )

    val controller = ServerController(PORT)

    companion object {
        const val PORT = 8080
    }
}
