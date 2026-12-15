package io.github.davidsakbulut.lighthouse.server.dev

import io.github.davidsakbulut.lighthouse.inference.EmbeddingRequest
import io.github.davidsakbulut.lighthouse.inference.EmbeddingResult
import io.github.davidsakbulut.lighthouse.inference.EngineResult
import io.github.davidsakbulut.lighthouse.inference.EngineStatus
import io.github.davidsakbulut.lighthouse.inference.GenerationEvent
import io.github.davidsakbulut.lighthouse.inference.GenerationRequest
import io.github.davidsakbulut.lighthouse.inference.InferenceEngine
import io.github.davidsakbulut.lighthouse.inference.ModelLoadConfig
import io.github.davidsakbulut.lighthouse.inference.ModelLoadResult
import io.github.davidsakbulut.lighthouse.inference.TokenUsage
import io.github.davidsakbulut.lighthouse.inference.l2Normalize
import io.github.davidsakbulut.lighthouse.model.ModelDescriptor
import io.github.davidsakbulut.lighthouse.model.ModelFormat
import io.github.davidsakbulut.lighthouse.model.ModelRepository
import io.github.davidsakbulut.lighthouse.scheduler.DefaultInferenceScheduler
import io.github.davidsakbulut.lighthouse.server.LighthouseServer
import io.github.davidsakbulut.lighthouse.server.ServerConfig
import io.github.davidsakbulut.lighthouse.server.ServerDependencies
import io.github.davidsakbulut.lighthouse.server.search.DuckDuckGoSearch
import io.github.davidsakbulut.lighthouse.server.search.FallbackSearch
import io.github.davidsakbulut.lighthouse.server.search.WikipediaSearch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

private const val DEMO_MODEL = "demo-echo"

/** Streams a canned markdown reply word by word so the API and WebGUI can be exercised without a phone. */
private class DemoEngine : InferenceEngine {
    override val engineId = "demo"

    override suspend fun initialize() = EngineResult.Success
    override suspend fun loadModel(config: ModelLoadConfig) = ModelLoadResult.Success
    override suspend fun unloadModel(modelId: String) = EngineResult.Success
    override suspend fun cancel(requestId: String) = Unit
    override suspend fun release() = Unit
    override suspend fun getStatus() = EngineStatus(engineId, isReady = true, loadedModelId = DEMO_MODEL, memoryUsageBytes = 0)

    /** Not a real embedding: 16 values from the text's hash, so clients can be wired up and tested. */
    override suspend fun embed(request: EmbeddingRequest) = EmbeddingResult.Success(
        vectors = request.inputs.map { text ->
            val rnd = java.util.Random(text.hashCode().toLong())
            l2Normalize(FloatArray(16) { rnd.nextFloat() - 0.5f })
        },
        promptTokens = request.inputs.sumOf { it.length / 4 + 1 },
    )

    override fun generate(request: GenerationRequest): Flow<GenerationEvent> = flow {
        emit(GenerationEvent.Started(request.requestId))
        val question = request.prompt ?: request.messages.lastOrNull { it.role == "user" }?.content.orEmpty()
        val reply = """
            |**Demo engine** — the Ktor server and WebGUI are wired up end to end.
            |
            |You said: _${question.take(200)}_
            |
            |```kotlin
            |scheduler.schedule(request).collect { event -> /* SSE chunk */ }
            |```
            |
            |Load a GGUF model on the phone to get real answers from llama.cpp.
        """.trimMargin()
        val pieces = Regex("""\S+\s*|\s+""").findAll(reply).map { it.value }.toList()
        val count = pieces.size.coerceAtMost(request.maxTokens)
        pieces.take(count).forEach {
            delay(25)
            emit(GenerationEvent.Token(it))
        }
        val prompt = (request.prompt?.length ?: request.messages.sumOf { it.content.length }) / 4
        emit(GenerationEvent.Completed(TokenUsage(prompt, count, prompt + count)))
    }
}

private class InMemoryModelRepository(private val models: List<ModelDescriptor>) : ModelRepository {
    override suspend fun listModels() = models
    override suspend fun getModel(id: String) = models.firstOrNull { it.id == id }
}

fun main() {
    val engine = DemoEngine()
    val models = InMemoryModelRepository(
        listOf(
            ModelDescriptor(
                id = DEMO_MODEL, name = "Demo Echo", repository = "local/demo", filename = "demo.gguf",
                format = ModelFormat.GGUF, engineId = engine.engineId, contextLength = 4096,
                downloaded = true, loaded = true, apiEnabled = true,
            ),
            ModelDescriptor(
                id = "qwen2.5-1.5b-instruct-q4_k_m", name = "Qwen2.5 1.5B Instruct",
                repository = "Qwen/Qwen2.5-1.5B-Instruct-GGUF", filename = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
                format = ModelFormat.GGUF, engineId = "llama_cpp", quantization = "Q4_K_M",
                fileSizeBytes = 1_117_000_000, contextLength = 32768,
            ),
        )
    )
    val apiKey = System.getenv("LIGHTHOUSE_API_KEY")
    val deps = ServerDependencies(
        scheduler = DefaultInferenceScheduler(resolveEngine = { id -> engine.takeIf { id == DEMO_MODEL } }),
        models = models,
        engineStatus = { listOf(engine.getStatus()) },
        // LIGHTHOUSE_SEARCH_ENDPOINT points web search at a mock instead of DuckDuckGo.
        webSearch = FallbackSearch(
            DuckDuckGoSearch(endpoint = System.getenv("LIGHTHOUSE_SEARCH_ENDPOINT") ?: "https://html.duckduckgo.com/html/"),
            WikipediaSearch(),
        ),
    )
    // A different mDNS name than the phone: the same name would answer lighthouse.local with this
    // computer's address, and other machines cache that answer after the dev server stops.
    // LIGHTHOUSE_MESH_KEY joins this computer to the phones' Wi-Fi mesh, with the demo model.
    val mesh = System.getenv("LIGHTHOUSE_MESH_KEY")?.let {
        io.github.davidsakbulut.lighthouse.server.mesh.MeshConfig(
            nodeId = "devserver", nodeName = "dev server", secret = it,
            identity = io.github.davidsakbulut.lighthouse.server.mesh.MeshIdentity.generate("devserver"), tlsPort = 8081,
        )
    }
    val server = LighthouseServer(ServerConfig(port = 8080, apiKey = { apiKey }, mdnsName = "lighthouse-dev", mesh = mesh), deps)
    server.start()
    println("LLM-Mobile-Lighthouse dev server" + if (apiKey != null) " (API key required)" else "")
    println("  Local:   http://localhost:8080")
    server.addresses().ipUrls.forEach { println("  Network: $it") }
    Thread.sleep(3_000) // mDNS probing
    server.addresses().hostnameUrl?.let { println("  Name:    $it") }
    if (mesh != null) {
        while (true) {
            Thread.sleep(5_000)
            println("  Mesh:    " + server.meshPeers().joinToString { "${it.status.name} ${it.baseUrl} ${it.status.models}" }.ifEmpty { "no peers yet" })
        }
    }
    Thread.currentThread().join()
}
