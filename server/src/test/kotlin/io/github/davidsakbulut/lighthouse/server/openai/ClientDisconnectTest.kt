package io.github.davidsakbulut.lighthouse.server.openai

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
import io.github.davidsakbulut.lighthouse.model.ModelDescriptor
import io.github.davidsakbulut.lighthouse.model.ModelFormat
import io.github.davidsakbulut.lighthouse.model.ModelRepository
import io.github.davidsakbulut.lighthouse.scheduler.DefaultInferenceScheduler
import io.github.davidsakbulut.lighthouse.server.LighthouseServer
import io.github.davidsakbulut.lighthouse.server.ServerConfig
import io.github.davidsakbulut.lighthouse.server.ServerDependencies
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val SLOW_MODEL = "slow-model"

/** Works for [workMillis] before answering, like a long prompt being read; records how it ended. */
private class SlowEngine(private val workMillis: Long) : InferenceEngine {
    val started = CountDownLatch(1)
    val stopped = CountDownLatch(1)
    @Volatile var finished = false

    override val engineId = "slow"
    override suspend fun initialize() = EngineResult.Success
    override suspend fun loadModel(config: ModelLoadConfig) = ModelLoadResult.Success
    override suspend fun unloadModel(modelId: String) = EngineResult.Success
    override suspend fun cancel(requestId: String) {
        stopped.countDown()
    }
    override suspend fun release() = Unit
    override suspend fun getStatus() = EngineStatus(engineId, true, SLOW_MODEL, 0)
    override suspend fun embed(request: EmbeddingRequest) = EmbeddingResult.Error("unsupported", "no")

    override fun generate(request: GenerationRequest): Flow<GenerationEvent> = flow {
        started.countDown()
        try {
            emit(GenerationEvent.Started(request.requestId))
            delay(workMillis)
            emit(GenerationEvent.Token("done"))
            emit(GenerationEvent.Completed(TokenUsage(1, 1, 2)))
            finished = true
        } finally {
            if (!finished) stopped.countDown()
        }
    }
}

private class SlowRepo : ModelRepository {
    private val model = ModelDescriptor(
        id = SLOW_MODEL, name = "Slow", repository = "local/slow", filename = "s.gguf",
        format = ModelFormat.GGUF, engineId = "slow", loaded = true, apiEnabled = true,
    )
    override suspend fun listModels() = listOf(model)
    override suspend fun getModel(id: String) = model.takeIf { it.id == id }
}

class ClientDisconnectTest {
    private var server: LighthouseServer? = null

    @AfterTest
    fun stop() {
        server?.stop()
    }

    private fun start(engine: SlowEngine): Int {
        val port = ServerSocket(0).use { it.localPort }
        server = LighthouseServer(
            ServerConfig(host = "127.0.0.1", port = port, mdnsName = null),
            ServerDependencies(
                scheduler = DefaultInferenceScheduler(resolveEngine = { id -> engine.takeIf { id == SLOW_MODEL } }),
                models = SlowRepo(),
                engineStatus = { listOf(engine.getStatus()) },
            ),
        ).also { it.start() }
        return port
    }

    private fun request(path: String, body: String) =
        "POST $path HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n" +
            "Content-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"

    @Test
    fun `non-streaming chat stops when the client goes away`() {
        val engine = SlowEngine(workMillis = 30_000)
        val port = start(engine)
        Socket("127.0.0.1", port).use { socket ->
            socket.getOutputStream().write(
                request("/v1/chat/completions", """{"model":"$SLOW_MODEL","messages":[{"role":"user","content":"hi"}]}""").toByteArray()
            )
            socket.getOutputStream().flush()
            assertTrue(engine.started.await(5, TimeUnit.SECONDS), "the request never reached the engine")
        } // the client hangs up here
        assertTrue(engine.stopped.await(10, TimeUnit.SECONDS), "the engine kept working for a client that left")
    }

    @Test
    fun `non-streaming completion stops when the client goes away`() {
        val engine = SlowEngine(workMillis = 30_000)
        val port = start(engine)
        Socket("127.0.0.1", port).use { socket ->
            socket.getOutputStream().write(request("/v1/completions", """{"model":"$SLOW_MODEL","prompt":"hi"}""").toByteArray())
            socket.getOutputStream().flush()
            assertTrue(engine.started.await(5, TimeUnit.SECONDS), "the request never reached the engine")
        }
        assertTrue(engine.stopped.await(10, TimeUnit.SECONDS), "the engine kept working for a client that left")
    }

    @Test
    fun `a client that waits still gets the whole answer`() {
        val engine = SlowEngine(workMillis = 4_000)
        val port = start(engine)
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 15_000
            socket.getOutputStream().write(
                request("/v1/chat/completions", """{"model":"$SLOW_MODEL","messages":[{"role":"user","content":"hi"}]}""").toByteArray()
            )
            val response = socket.getInputStream().readBytes().decodeToString()
            assertTrue(response.startsWith("HTTP/1.1 200"), response.take(200))
            assertTrue(response.contains("\"content\":\"done\""), response)
            assertTrue(engine.finished)
        }
        assertEquals(1L, engine.stopped.count, "a finished request must not count as stopped")
    }
}
