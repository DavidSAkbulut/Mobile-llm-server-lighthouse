package io.github.davidsakbulut.lighthouse.server.openai

import io.github.davidsakbulut.lighthouse.inference.EmbeddingRequest
import io.github.davidsakbulut.lighthouse.inference.EmbeddingResult
import io.github.davidsakbulut.lighthouse.inference.GenerationRequest
import io.github.davidsakbulut.lighthouse.inference.l2Normalize
import io.github.davidsakbulut.lighthouse.server.ServerDependencies
import io.github.davidsakbulut.lighthouse.server.ServerJson
import io.ktor.server.request.receive
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingCall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** Most inputs one /v1/embeddings call may send; a phone embeds them one after another. */
internal const val MAX_EMBEDDING_INPUTS = 256

/** POST /v1/completions: the prompt goes to the model as is, without the chat template. */
internal suspend fun RoutingCall.handleCompletion(deps: ServerDependencies) {
    val body = receive<CompletionRequest>()
    if (!requireServedModel(deps, body.model)) return
    val prompts = body.prompt.stringOrStrings()
        ?: return respondInvalid("prompt must be a string or an array with one string; token arrays are not supported", "prompt")
    val prompt = when (prompts.size) {
        1 -> prompts[0]
        0 -> return respondInvalid("prompt is required", "prompt")
        else -> return respondInvalid("Send one prompt per request; this server answers one at a time", "prompt")
    }
    if (body.n != 1) return respondInvalid("Only n = 1 is supported", "n")
    val stops = body.stop.stopSequences() ?: return respondInvalid(STOP_ERROR, "stop")
    if (body.maxTokens != null && body.maxTokens < 0) return respondInvalid("max_tokens must not be negative", "max_tokens")

    val request = GenerationRequest(
        requestId = newId("cmpl-"),
        modelId = body.model,
        messages = emptyList(),
        prompt = prompt,
        temperature = body.temperature ?: 0.7f,
        topP = body.topP ?: 0.9f,
        maxTokens = body.maxTokens ?: 2048,
    )
    val created = System.currentTimeMillis() / 1000
    val echoed = if (body.echo) prompt else ""

    // max_tokens 0 generates nothing (clients use it with echo); no need to wake the model.
    if (request.maxTokens == 0) {
        return respond(
            CompletionResponse(request.requestId, created = created, model = body.model,
                choices = listOf(CompletionChoice(text = echoed, finishReason = "length")))
        )
    }
    val events = deps.scheduler.schedule(request).stopAt(stops) { deps.scheduler.cancel(request.requestId) }

    if (body.stream) {
        fun chunk(text: String, finish: String? = null, usage: Usage? = null) = ServerJson.encodeToString(
            CompletionResponse.serializer(),
            CompletionResponse(request.requestId, created = created, model = body.model,
                choices = listOf(CompletionChoice(text = text, finishReason = finish)), usage = usage),
        )
        streamEvents(
            events,
            opening = echoed.takeIf { it.isNotEmpty() }?.let { chunk(it) },
            token = { chunk(it) },
            finish = { usage, forced -> chunk("", finishReason(usage, request.maxTokens, forced), usage.takeIf { body.streamOptions?.includeUsage == true }) },
        )
        return
    }

    respondWhenReady {
        val result = events.collectAll()
        result.failure?.let { return@respondWhenReady failureReply(it.code, it.message) }
        val response = CompletionResponse(
            id = request.requestId,
            created = created,
            model = body.model,
            choices = listOf(CompletionChoice(text = echoed + result.text, finishReason = finishReason(result.usage, request.maxTokens, result.finishReason))),
            usage = result.usage,
        )
        JsonReply(HttpStatusCode.OK, ServerJson.encodeToString(CompletionResponse.serializer(), response))
    }
}

/** POST /v1/embeddings: one normalized vector per input string, from the loaded model. */
internal suspend fun RoutingCall.handleEmbeddings(deps: ServerDependencies) {
    val body = receive<EmbeddingsRequest>()
    if (!requireServedModel(deps, body.model)) return
    val inputs = body.input.stringOrStrings()
        ?: return respondInvalid("input must be a string or an array of strings; token arrays are not supported", "input")
    when {
        inputs.isEmpty() -> return respondInvalid("input is required", "input")
        inputs.size > MAX_EMBEDDING_INPUTS -> return respondInvalid("At most $MAX_EMBEDDING_INPUTS inputs per request", "input")
        inputs.any { it.isEmpty() } -> return respondInvalid("input strings must not be empty", "input")
    }
    val format = body.encodingFormat ?: "float"
    if (format != "float" && format != "base64") return respondInvalid("encoding_format must be \"float\" or \"base64\"", "encoding_format")
    if (body.dimensions != null && body.dimensions < 1) return respondInvalid("dimensions must be at least 1", "dimensions")

    when (val result = deps.scheduler.embed(EmbeddingRequest(newId("embd-"), body.model, inputs))) {
        is EmbeddingResult.Error -> respondFailure(result.code, result.message)
        is EmbeddingResult.Success -> respond(
            EmbeddingsResponse(
                data = result.vectors.mapIndexed { i, v ->
                    EmbeddingObject(index = i, embedding = encodeEmbedding(truncate(v, body.dimensions), format))
                },
                model = body.model,
                usage = EmbeddingUsage(result.promptTokens, result.promptTokens),
            )
        )
    }
}

/** Matryoshka truncation: keep the first [dimensions] values and scale back to length 1. */
internal fun truncate(v: FloatArray, dimensions: Int?): FloatArray =
    if (dimensions == null || dimensions >= v.size) v else l2Normalize(v.copyOf(dimensions))

internal fun encodeEmbedding(v: FloatArray, format: String): JsonElement =
    if (format == "base64") {
        val bytes = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { bytes.putFloat(it) }
        JsonPrimitive(Base64.getEncoder().encodeToString(bytes.array()))
    } else {
        JsonArray(v.map { JsonPrimitive(it) })
    }
