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
import io.github.davidsakbulut.lighthouse.server.ServerAddresses
import io.github.davidsakbulut.lighthouse.server.ServerConfig
import io.github.davidsakbulut.lighthouse.server.ServerDependencies
import io.github.davidsakbulut.lighthouse.server.lighthouseModule
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val MODEL = "test-model"

/** Replies with fixed tokens and records what it was asked. */
private class FakeEngine : InferenceEngine {
    val requests = mutableListOf<GenerationRequest>()
    var reply = listOf("Hello", " world", "\n\n", "Next")
    var embedResult: EmbeddingResult? = null

    override val engineId = "fake"
    override suspend fun initialize() = EngineResult.Success
    override suspend fun loadModel(config: ModelLoadConfig) = ModelLoadResult.Success
    override suspend fun unloadModel(modelId: String) = EngineResult.Success
    override suspend fun cancel(requestId: String) = Unit
    override suspend fun release() = Unit
    override suspend fun getStatus() = EngineStatus(engineId, true, MODEL, 0)

    override fun generate(request: GenerationRequest): Flow<GenerationEvent> = flow {
        requests += request
        emit(GenerationEvent.Started(request.requestId))
        reply.forEach { emit(GenerationEvent.Token(it)) }
        emit(GenerationEvent.Completed(TokenUsage(3, reply.size, 3 + reply.size)))
    }

    override suspend fun embed(request: EmbeddingRequest): EmbeddingResult = embedResult
        ?: EmbeddingResult.Success(request.inputs.map { floatArrayOf(0.6f, 0f, 0.8f, 0f) }, promptTokens = 7)
}

private class Repo : ModelRepository {
    private val model = ModelDescriptor(
        id = MODEL, name = "Test", repository = "local/test", filename = "t.gguf",
        format = ModelFormat.GGUF, engineId = "fake", loaded = true, apiEnabled = true,
    )
    override suspend fun listModels() = listOf(model)
    override suspend fun getModel(id: String) = model.takeIf { it.id == id }
}

class CompletionRoutesTest {

    private val engine = FakeEngine()

    private fun withServer(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val deps = ServerDependencies(
            scheduler = DefaultInferenceScheduler(resolveEngine = { id -> engine.takeIf { id == MODEL } }),
            models = Repo(),
            engineStatus = { listOf(engine.getStatus()) },
        )
        application { lighthouseModule(ServerConfig(mdnsName = null), deps) { ServerAddresses(null, emptyList()) } }
        block()
    }

    private suspend fun ApplicationTestBuilder.postJson(path: String, body: String): HttpResponse =
        client.post(path) {
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    // ── completions ────────────────────────────────────────────────────────────────

    @Test
    fun `completion returns text_completion with the raw prompt`() = withServer {
        val res = postJson("/v1/completions", """{"model":"$MODEL","prompt":"def add(a, b):","max_tokens":50}""")
        assertEquals(HttpStatusCode.OK, res.status)
        val body = json(res.bodyAsText())
        assertEquals("text_completion", body["object"]!!.jsonPrimitive.content)
        assertTrue(body["id"]!!.jsonPrimitive.content.startsWith("cmpl-"))
        val choice = body["choices"]!!.jsonArray[0].jsonObject
        assertEquals("Hello world\n\nNext", choice["text"]!!.jsonPrimitive.content)
        assertEquals("stop", choice["finish_reason"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, choice["logprobs"])
        assertEquals(7, body["usage"]!!.jsonObject["total_tokens"]!!.jsonPrimitive.int)

        val sent = engine.requests.single()
        assertEquals("def add(a, b):", sent.prompt)
        assertTrue(sent.messages.isEmpty())
        assertEquals(50, sent.maxTokens)
    }

    @Test
    fun `completion accepts a one-element prompt array, stop and echo`() = withServer {
        val res = postJson("/v1/completions", """{"model":"$MODEL","prompt":["Q: hi\nA:"],"stop":["\n\n"],"echo":true}""")
        val choice = json(res.bodyAsText())["choices"]!!.jsonArray[0].jsonObject
        assertEquals("Q: hi\nA:Hello world", choice["text"]!!.jsonPrimitive.content)
        assertEquals("stop", choice["finish_reason"]!!.jsonPrimitive.content)
        assertEquals(4, json(res.bodyAsText())["usage"]!!.jsonObject["completion_tokens"]!!.jsonPrimitive.int)
    }

    @Test
    fun `max_tokens 0 with echo returns the prompt without generating`() = withServer {
        val res = postJson("/v1/completions", """{"model":"$MODEL","prompt":"score me","max_tokens":0,"echo":true}""")
        val choice = json(res.bodyAsText())["choices"]!!.jsonArray[0].jsonObject
        assertEquals("score me", choice["text"]!!.jsonPrimitive.content)
        assertTrue(engine.requests.isEmpty())
    }

    @Test
    fun `null optional fields fall back to defaults`() = withServer {
        val res = postJson("/v1/completions", """{"model":"$MODEL","prompt":"x","n":null,"echo":null,"stop":null,"max_tokens":null}""")
        assertEquals(HttpStatusCode.OK, res.status)
        assertEquals(2048, engine.requests.single().maxTokens)
    }

    @Test
    fun `completion reports length when max_tokens is reached`() = withServer {
        val res = postJson("/v1/completions", """{"model":"$MODEL","prompt":"x","max_tokens":4}""")
        assertEquals("length", json(res.bodyAsText())["choices"]!!.jsonArray[0].jsonObject["finish_reason"]!!.jsonPrimitive.content)
    }

    @Test
    fun `completion streams chunks and ends with DONE`() = withServer {
        val res = postJson("/v1/completions", """{"model":"$MODEL","prompt":"x","stream":true,"stop":"\n\n","stream_options":{"include_usage":true}}""")
        assertEquals(HttpStatusCode.OK, res.status)
        val events = res.bodyAsText().split("\n\n").filter { it.startsWith("data: ") }.map { it.removePrefix("data: ") }
        assertEquals("[DONE]", events.last())
        val chunks = events.dropLast(1).map { json(it) }
        assertTrue(chunks.all { it["object"]!!.jsonPrimitive.content == "text_completion" })
        val text = chunks.joinToString("") { it["choices"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content }
        assertEquals("Hello world", text)
        val last = chunks.last()["choices"]!!.jsonArray[0].jsonObject
        assertEquals("stop", last["finish_reason"]!!.jsonPrimitive.content)
    }

    @Test
    fun `completion rejects bad input`() = withServer {
        assertEquals(HttpStatusCode.BadRequest, postJson("/v1/completions", """{"model":"$MODEL","prompt":["a","b"]}""").status)
        assertEquals(HttpStatusCode.BadRequest, postJson("/v1/completions", """{"model":"$MODEL","prompt":[1,2,3]}""").status)
        assertEquals(HttpStatusCode.BadRequest, postJson("/v1/completions", """{"model":"$MODEL"}""").status)
        assertEquals(HttpStatusCode.BadRequest, postJson("/v1/completions", """{"model":"$MODEL","prompt":"a","n":2}""").status)
        assertEquals(HttpStatusCode.BadRequest, postJson("/v1/completions", """{"model":"$MODEL","prompt":"a","stop":["1","2","3","4","5"]}""").status)
        assertEquals(HttpStatusCode.BadRequest, postJson("/v1/completions", """{"model":"$MODEL","prompt":"a","max_tokens":-1}""").status)
        assertEquals(HttpStatusCode.NotFound, postJson("/v1/completions", """{"model":"nope","prompt":"a"}""").status)
        assertTrue(engine.requests.isEmpty())
    }

    @Test
    fun `chat completion honours stop too`() = withServer {
        val res = postJson("/v1/chat/completions", """{"model":"$MODEL","messages":[{"role":"user","content":"hi"}],"stop":"\n\n"}""")
        val body = json(res.bodyAsText())
        val msg = body["choices"]!!.jsonArray[0].jsonObject["message"]!!.jsonObject
        assertEquals("Hello world", msg["content"]!!.jsonPrimitive.content)
        assertEquals("stop", body["choices"]!!.jsonArray[0].jsonObject["finish_reason"]!!.jsonPrimitive.content)
        assertEquals(7, body["usage"]!!.jsonObject["total_tokens"]!!.jsonPrimitive.int)
        assertNull(engine.requests.single().prompt)
    }

    // ── embeddings ─────────────────────────────────────────────────────────────────

    @Test
    fun `embeddings return one float vector per input`() = withServer {
        val res = postJson("/v1/embeddings", """{"model":"$MODEL","input":["a","b"]}""")
        assertEquals(HttpStatusCode.OK, res.status)
        val body = json(res.bodyAsText())
        assertEquals("list", body["object"]!!.jsonPrimitive.content)
        val data = body["data"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf(0, 1), data.map { it["index"]!!.jsonPrimitive.int })
        assertEquals("embedding", data[0]["object"]!!.jsonPrimitive.content)
        assertEquals(listOf(0.6f, 0f, 0.8f, 0f), data[0]["embedding"]!!.jsonArray.map { it.jsonPrimitive.float })
        assertEquals(7, body["usage"]!!.jsonObject["prompt_tokens"]!!.jsonPrimitive.int)
    }

    @Test
    fun `embeddings in base64 decode to the same floats`() = withServer {
        val res = postJson("/v1/embeddings", """{"model":"$MODEL","input":"a","encoding_format":"base64"}""")
        val b64 = json(res.bodyAsText())["data"]!!.jsonArray[0].jsonObject["embedding"]!!.jsonPrimitive.content
        val buf = ByteBuffer.wrap(Base64.getDecoder().decode(b64)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(listOf(0.6f, 0f, 0.8f, 0f), List(4) { buf.getFloat() })
    }

    @Test
    fun `dimensions truncates and renormalizes`() = withServer {
        val res = postJson("/v1/embeddings", """{"model":"$MODEL","input":"a","dimensions":2}""")
        val v = json(res.bodyAsText())["data"]!!.jsonArray[0].jsonObject["embedding"]!!.jsonArray.map { it.jsonPrimitive.float }
        assertEquals(2, v.size)
        assertEquals(1f, sqrt(v.sumOf { (it * it).toDouble() }).toFloat(), 1e-5f)
    }

    @Test
    fun `embeddings reject bad input and pass engine errors through`() = withServer {
        assertEquals(HttpStatusCode.BadRequest, postJson("/v1/embeddings", """{"model":"$MODEL","input":[]}""").status)
        assertEquals(HttpStatusCode.BadRequest, postJson("/v1/embeddings", """{"model":"$MODEL","input":[[1,2]]}""").status)
        assertEquals(HttpStatusCode.BadRequest, postJson("/v1/embeddings", """{"model":"$MODEL","input":"a","encoding_format":"int8"}""").status)
        assertEquals(HttpStatusCode.BadRequest, postJson("/v1/embeddings", """{"model":"$MODEL","input":""}""").status)
        assertEquals(HttpStatusCode.NotFound, postJson("/v1/embeddings", """{"model":"nope","input":"a"}""").status)

        engine.embedResult = EmbeddingResult.Error("context_length_exceeded", "Input 0 is too long")
        val res = postJson("/v1/embeddings", """{"model":"$MODEL","input":"a"}""")
        assertEquals(HttpStatusCode.BadRequest, res.status)
        val err = json(res.bodyAsText())["error"] as JsonObject
        assertEquals("context_length_exceeded", err["code"]!!.jsonPrimitive.content)

        // The scheduler slot is free again after an error: a chat request still goes through.
        engine.embedResult = null
        val chat = postJson("/v1/chat/completions", """{"model":"$MODEL","messages":[{"role":"user","content":"hi"}]}""")
        assertEquals(HttpStatusCode.OK, chat.status)
    }
}
