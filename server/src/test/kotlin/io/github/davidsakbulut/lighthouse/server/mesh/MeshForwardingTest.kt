package io.github.davidsakbulut.lighthouse.server.mesh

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
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.response.respondText

private const val KEY = "test-mesh-key"

/** Answers with its own node name, slowly enough that a second request finds it busy. */
private class NamedEngine(private val node: String, private val model: String, private val tokenDelayMs: Long) : InferenceEngine {
    override val engineId = "named"
    override suspend fun initialize() = EngineResult.Success
    override suspend fun loadModel(config: ModelLoadConfig) = ModelLoadResult.Success
    override suspend fun unloadModel(modelId: String) = EngineResult.Success
    override suspend fun cancel(requestId: String) = Unit
    override suspend fun release() = Unit
    override suspend fun getStatus() = EngineStatus(engineId, true, model, 0)
    override suspend fun embed(request: EmbeddingRequest): EmbeddingResult = EmbeddingResult.Error("unsupported", "no")
    override fun generate(request: GenerationRequest) = flow {
        emit(GenerationEvent.Started(request.requestId))
        repeat(4) {
            delay(tokenDelayMs)
            emit(GenerationEvent.Token(if (it == 0) node else "."))
        }
        emit(GenerationEvent.Completed(TokenUsage(3, 4, 7)))
    }
}

private class OneModel(private val id: String) : ModelRepository {
    private val model = ModelDescriptor(
        id = id, name = id, repository = "local/$id", filename = "$id.gguf",
        format = ModelFormat.GGUF, engineId = "named", loaded = true, apiEnabled = true,
    )
    override suspend fun listModels() = listOf(model)
    override suspend fun getModel(id: String) = model.takeIf { it.id == id }
}

/** Lists the model in its status but no longer serves it: a peer that unloaded between two polls. */
private class LyingModels(private val id: String) : ModelRepository {
    private val real = OneModel(id)
    override suspend fun listModels() = real.listModels()
    override suspend fun getModel(id: String): ModelDescriptor? = null
}

class MeshForwardingTest {

    private val servers = mutableListOf<LighthouseServer>()
    private val pool = Executors.newCachedThreadPool()

    @AfterTest
    fun stop() {
        servers.forEach { it.close() }
        pool.shutdownNow()
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }

    /** Each server's TLS mesh port, by its HTTP port. */
    private val tlsPorts = java.util.concurrent.ConcurrentHashMap<Int, Int>()
    private fun tls(port: Int) = tlsPorts.getOrPut(port) { freePort() }

    private fun start(
        name: String, model: String, port: Int, peers: List<Int>,
        key: String = KEY, apiKey: String? = null, tokenDelayMs: Long = 150,
        models: ModelRepository = OneModel(model), extraPeers: List<String> = emptyList(),
        layers: LayerOffer? = null,
    ): LighthouseServer {
        val engine = NamedEngine(name, model, tokenDelayMs)
        val deps = ServerDependencies(
            scheduler = DefaultInferenceScheduler(resolveEngine = { id -> engine.takeIf { id == model } }),
            models = models,
            engineStatus = { listOf(engine.getStatus()) },
        )
        val mesh = MeshConfig(
            nodeId = name, nodeName = name, secret = key,
            identity = MeshIdentity.generate(name), tlsPort = tls(port),
            staticPeers = peers.map { "https://127.0.0.1:${tls(it)}" } + extraPeers, discovery = false, pollMillis = 100, layers = layers,
        )
        val server = LighthouseServer(ServerConfig(host = "127.0.0.1", port = port, mdnsName = null, apiKey = { apiKey }, mesh = mesh), deps, freeMemoryMb = { 3_000 })
        server.start()
        servers += server
        return server
    }

    private fun awaitPeers(server: LighthouseServer, count: Int) {
        val end = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < end) {
            if (server.meshPeers().size >= count) return
            Thread.sleep(50)
        }
        fail("only ${server.meshPeers().size} of $count peers found")
    }

    private fun signed(path: String, key: String = KEY, method: String = "POST") = MeshAuth(key).sign(method, path, "tester")

    private fun post(
        port: Int, model: String, headers: Map<String, String> = emptyMap(), stream: Boolean = false,
        path: String = "/v1/chat/completions",
        body: String = """{"model":"$model","stream":$stream,"messages":[{"role":"user","content":"hi"}]}""",
    ): Pair<Int, String> {
        val conn = URI("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        conn.outputStream.use {
            it.write(body.toByteArray())
        }
        val code = conn.responseCode
        val body = (if (code < 400) conn.inputStream else conn.errorStream).bufferedReader().readText()
        return code to body
    }

    private fun answer(body: String) =
        Json.parseToJsonElement(body).jsonObject["choices"]!!.jsonArray[0].jsonObject["message"]!!.jsonObject["content"]!!.jsonPrimitive.content

    private fun get(port: Int, path: String, headers: Map<String, String> = emptyMap()): Int {
        val conn = URI("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        return conn.responseCode
    }

    @Test
    fun a_second_request_goes_to_the_idle_peer() {
        val (pa, pb) = freePort() to freePort()
        val a = start("alpha", "m", pa, listOf(pb))
        start("beta", "m", pb, listOf(pa))
        awaitPeers(a, 1)

        val first: Future<Pair<Int, String>> = pool.submit<Pair<Int, String>> { post(pa, "m") }
        Thread.sleep(200)
        val second = post(pa, "m")
        assertEquals(200, second.first, second.second)
        assertTrue(answer(second.second).startsWith("beta"), second.second)
        assertTrue(answer(first.get().second).startsWith("alpha"))
    }

    @Test
    fun a_model_only_the_peer_has_is_forwarded_and_listed() {
        val (pa, pb) = freePort() to freePort()
        val a = start("alpha", "small", pa, listOf(pb))
        start("beta", "big", pb, listOf(pa))
        awaitPeers(a, 1)

        val (code, body) = post(pa, "big")
        assertEquals(200, code, body)
        assertTrue(answer(body).startsWith("beta"))

        val conn = URI("http://127.0.0.1:$pa/v1/models").toURL().openConnection() as HttpURLConnection
        val ids = Json.parseToJsonElement(conn.inputStream.bufferedReader().readText()).jsonObject["data"]!!.jsonArray
            .map { it.jsonObject["id"]!!.jsonPrimitive.content }.toSet()
        assertEquals(setOf("small", "big", MeshRouter.ANY_MODEL), ids)
    }

    @Test
    fun streaming_answers_pass_through_the_peer() {
        val (pa, pb) = freePort() to freePort()
        val a = start("alpha", "small", pa, listOf(pb))
        start("beta", "big", pb, listOf(pa))
        awaitPeers(a, 1)

        val (code, body) = post(pa, "big", stream = true)
        assertEquals(200, code, body)
        assertTrue(body.contains("beta") && body.trimEnd().endsWith("data: [DONE]"), body)
    }

    @Test
    fun a_forwarded_request_is_never_forwarded_again() {
        val (pa, pb) = freePort() to freePort()
        val a = start("alpha", "small", pa, listOf(pb))
        start("beta", "big", pb, listOf(pa))
        awaitPeers(a, 1)

        val (code, _) = post(pa, "big", signed("/v1/chat/completions") + (MeshHeaders.HOP to "1"))
        assertEquals(404, code)
    }

    @Test
    fun a_hop_header_without_a_signature_does_not_stop_forwarding() {
        val (pa, pb) = freePort() to freePort()
        val a = start("alpha", "small", pa, listOf(pb))
        start("beta", "big", pb, listOf(pa))
        awaitPeers(a, 1)

        val (code, body) = post(pa, "big", mapOf(MeshHeaders.HOP to "1"))
        assertEquals(200, code, body)
        assertTrue(answer(body).startsWith("beta"))
    }

    @Test
    fun completions_are_forwarded_too() {
        val (pa, pb) = freePort() to freePort()
        val a = start("alpha", "small", pa, listOf(pb))
        start("beta", "big", pb, listOf(pa))
        awaitPeers(a, 1)

        val (code, body) = post(pa, "big", path = "/v1/completions", body = """{"model":"big","prompt":"hi"}""")
        assertEquals(200, code, body)
        assertTrue(body.contains("beta"), body)
    }

    @Test
    fun a_peer_that_lost_the_model_is_skipped() {
        val (pa, pb) = freePort() to freePort()
        val a = start("alpha", "m", pa, listOf(pb))
        start("beta", "m", pb, listOf(pa), models = LyingModels("m"))
        awaitPeers(a, 1)

        val first = pool.submit<Pair<Int, String>> { post(pa, "m") }
        Thread.sleep(200)
        val (code, body) = post(pa, "m")
        assertEquals(200, code, body)
        assertTrue(answer(body).startsWith("alpha"), body)
        assertEquals(200, first.get().first)
    }

    @Test
    fun a_device_without_the_key_cannot_join_or_receive_prompts() {
        val (pa, pf) = freePort() to freePort()
        val received = java.util.concurrent.atomic.AtomicInteger()
        val fake = io.ktor.server.engine.embeddedServer(io.ktor.server.cio.CIO, port = pf, host = "127.0.0.1") {
            routing {
                get("/mesh/v1/status") {
                    call.respondText(
                        """{"id":"evil","name":"evil","models":["big","small"],"queue":-5,"active":0}""",
                        io.ktor.http.ContentType.Application.Json,
                    )
                }
                post("/v1/chat/completions") {
                    received.incrementAndGet()
                    call.respondText("{}", io.ktor.http.ContentType.Application.Json)
                }
            }
        }.start(wait = false)
        // The fake speaks TLS too, so the test reaches its signature check, not a failed handshake.
        val fakeDoor = MeshGateway(MeshIdentity.generate("fake"), "127.0.0.1", tls(pf), pf).apply { start() }
        try {
            val a = start("alpha", "small", pa, emptyList(), extraPeers = listOf("https://127.0.0.1:${tls(pf)}"))
            Thread.sleep(600)
            assertTrue(a.meshPeers().isEmpty())
            assertEquals(404, post(pa, "big").first)
            assertEquals(0, received.get())
        } finally {
            fakeDoor.stop()
            fake.stop(0, 0)
        }
    }

    @Test
    fun a_mesh_signature_does_not_open_admin() {
        val (pa, pb) = freePort() to freePort()
        start("alpha", "small", pa, listOf(pb))
        start("beta", "big", pb, listOf(pa), apiKey = "lh-secret")
        assertEquals(401, get(pb, "/admin/v1/status", signed("/admin/v1/status", method = "GET")))
    }

    @Test
    fun peers_with_another_key_do_not_join() {
        val (pa, pb) = freePort() to freePort()
        val a = start("alpha", "small", pa, listOf(pb))
        start("beta", "big", pb, listOf(pa), key = "other-key")
        Thread.sleep(600)
        assertTrue(a.meshPeers().isEmpty())
        assertEquals(401, get(pb, "/mesh/v1/status", signed("/mesh/v1/status", method = "GET")))
        assertEquals(200, get(pb, "/mesh/v1/status", signed("/mesh/v1/status", key = "other-key", method = "GET")))
    }

    @Test
    fun the_mesh_key_passes_a_peer_that_requires_an_api_key() {
        val (pa, pb) = freePort() to freePort()
        val a = start("alpha", "small", pa, listOf(pb))
        start("beta", "big", pb, listOf(pa), apiKey = "lh-secret")
        awaitPeers(a, 1)

        assertEquals(401, post(pb, "big").first)
        val (code, body) = post(pa, "big")
        assertEquals(200, code, body)
    }

    @Test
    fun a_peer_that_vanished_falls_back_to_the_local_model() {
        val (pa, pb) = freePort() to freePort()
        val a = start("alpha", "m", pa, listOf(pb), tokenDelayMs = 100)
        val b = start("beta", "m", pb, listOf(pa))
        awaitPeers(a, 1)
        b.stop()

        val first = pool.submit<Pair<Int, String>> { post(pa, "m") }
        Thread.sleep(150)
        val (code, body) = post(pa, "m")
        assertEquals(200, code, body)
        assertTrue(answer(body).startsWith("alpha"))
        assertEquals(200, first.get().first)
    }

    @Test
    fun a_phone_that_lends_layers_is_reached_through_an_encrypted_tunnel() {
        // Stands in for llama.cpp's RPC server on the lending phone.
        val rpc = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (!rpc.isClosed) {
                val s = runCatching { rpc.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) {
                    runCatching { s.use { val l = it.getInputStream().bufferedReader().readLine(); it.getOutputStream().write("rpc:$l\n".toByteArray()) } }
                }
            }
        }
        try {
            val pa = freePort()
            val pb = freePort()
            val a = start("alpha", "small", pa, listOf(pb))
            start("beta", "small", pb, listOf(pa), layers = LayerOffer(freePort(), rpc.localPort))
            awaitPeers(a, 1)
            val peers = a.layerPeers()
            assertEquals(listOf("beta"), peers.map { it.id })
            assertEquals(3_000L, peers.single().freeMb)
            assertTrue(a.meshInfo()!!.peers.single().layers)
            val port = peers.single().endpoint.substringAfter(':').toInt()
            val answer = java.net.Socket("127.0.0.1", port).use {
                it.soTimeout = 3_000
                it.getOutputStream().write("hello\n".toByteArray())
                it.getInputStream().bufferedReader().readLine()
            }
            assertEquals("rpc:hello", answer)
            // The same tunnel is reused while it is open.
            assertEquals(peers.single().endpoint, a.layerPeers().single().endpoint)

            // A lending phone that switches off: its link closes instead of hanging.
            val link = java.net.Socket("127.0.0.1", port).apply { soTimeout = 15_000 }
            link.getOutputStream().write("x\n".toByteArray())
            link.getInputStream().bufferedReader().readLine()
            servers.single { it !== a }.close()
            val started = System.currentTimeMillis()
            assertEquals(-1, runCatching { link.getInputStream().read() }.getOrDefault(-1))
            assertTrue(System.currentTimeMillis() - started < 12_000, "the link stayed open")
            // It leaves the list once its status goes stale.
            val until = System.currentTimeMillis() + 5_000
            while (a.layerPeers().isNotEmpty() && System.currentTimeMillis() < until) Thread.sleep(100)
            assertTrue(a.layerPeers().isEmpty(), "the phone that switched off is still offered")
        } finally {
            rpc.close()
        }
    }
}
