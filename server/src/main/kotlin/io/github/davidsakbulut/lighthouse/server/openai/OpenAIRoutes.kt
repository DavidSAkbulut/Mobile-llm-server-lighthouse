package io.github.davidsakbulut.lighthouse.server.openai

import io.github.davidsakbulut.lighthouse.inference.ChatMessage
import io.github.davidsakbulut.lighthouse.inference.GenerationEvent
import io.github.davidsakbulut.lighthouse.inference.GenerationRequest
import io.github.davidsakbulut.lighthouse.inference.TokenUsage
import io.github.davidsakbulut.lighthouse.model.ModelDescriptor
import io.github.davidsakbulut.lighthouse.server.ServerDependencies
import io.github.davidsakbulut.lighthouse.server.ServerJson
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Writer
import java.util.UUID

fun Route.openAIRoutes(deps: ServerDependencies) {
    route("/v1") {
        get("models") {
            call.respond(ModelList(data = deps.models.listModels().filter { it.isServed() }.map { it.toModelObject() }))
        }

        get("models/{id}") {
            val model = deps.models.getModel(call.parameters["id"]!!)?.takeIf { it.isServed() }
                ?: return@get call.respondModelNotFound(call.parameters["id"]!!)
            call.respond(model.toModelObject())
        }

        post("chat/completions") {
            val body = call.receive<ChatCompletionRequest>()
            deps.models.getModel(body.model)?.takeIf { it.isServed() }
                ?: return@post call.respondModelNotFound(body.model)
            val stops = body.stop.stopSequences() ?: return@post call.respondInvalid(STOP_ERROR, "stop")

            val request = body.toGenerationRequest(newId("chatcmpl-"))
            val events = deps.scheduler.schedule(request).stopAt(stops) { deps.scheduler.cancel(request.requestId) }
            if (body.stream) {
                call.streamChat(events, body, request)
            } else {
                call.completeChat(events, body, request)
            }
        }

        post("completions") { call.handleCompletion(deps) }
        post("embeddings") { call.handleEmbeddings(deps) }
        post("tokenize") { call.respondNotImplemented() }
    }
}

internal const val STOP_ERROR = "stop must be a string or an array of up to 4 strings"

/** OpenAI's `stop`: a string or up to 4 strings; null when malformed. */
internal fun kotlinx.serialization.json.JsonElement?.stopSequences(): List<String>? =
    stringOrStrings()?.takeIf { it.size <= 4 }

internal suspend fun RoutingCall.requireServedModel(deps: ServerDependencies, model: String): Boolean {
    if (deps.models.getModel(model)?.isServed() == true) return true
    respondModelNotFound(model)
    return false
}

private fun ModelDescriptor.isServed() = loaded && apiEnabled

private fun ModelDescriptor.toModelObject() = ModelObject(id = id)

internal fun newId(prefix: String) = prefix + UUID.randomUUID().toString().replace("-", "").take(24)

private fun ChatCompletionRequest.toGenerationRequest(requestId: String) = GenerationRequest(
    requestId = requestId,
    modelId = model,
    messages = messages.map { ChatMessage(role = if (it.role == "developer") "system" else it.role, content = it.text()) },
    temperature = temperature ?: 0.7f,
    topP = topP ?: 0.9f,
    maxTokens = maxCompletionTokens ?: maxTokens ?: 2048,
)

internal fun finishReason(usage: Usage?, maxTokens: Int, forced: String? = null) =
    forced ?: if ((usage?.completionTokens ?: 0) >= maxTokens) "length" else "stop"

internal fun TokenUsage.toUsage() = Usage(promptTokens, completionTokens, totalTokens)

private suspend fun RoutingCall.streamChat(events: Flow<GenerationEvent>, body: ChatCompletionRequest, request: GenerationRequest) {
    val created = System.currentTimeMillis() / 1000
    fun chunk(delta: ChatCompletionChunk.Delta, finish: String? = null, usage: Usage? = null) =
        ServerJson.encodeToString(
            ChatCompletionChunk.serializer(),
            ChatCompletionChunk(request.requestId, created = created, model = body.model,
                choices = listOf(ChatCompletionChunk.ChunkChoice(delta = delta, finishReason = finish)), usage = usage),
        )
    streamEvents(
        events,
        opening = chunk(ChatCompletionChunk.Delta(role = "assistant", content = "")),
        token = { chunk(ChatCompletionChunk.Delta(content = it)) },
        finish = { usage, forced ->
            chunk(ChatCompletionChunk.Delta(), finishReason(usage, request.maxTokens, forced), usage.takeIf { body.streamOptions?.includeUsage == true })
        },
    )
}

/**
 * Sends [events] as server-sent events, ending with `data: [DONE]`.
 *
 * Errors found before any output (prompt too long, queue full) get a real HTTP status, so clients
 * report them instead of retrying a 200 stream that only carries an error. Long prompts can take a
 * while to process, so stop waiting after a moment and start the stream.
 */
internal suspend fun RoutingCall.streamEvents(
    events: Flow<GenerationEvent>,
    opening: String?,
    token: (String) -> String,
    finish: (usage: Usage?, finishReason: String?) -> String,
) = coroutineScope {
    val channel: ReceiveChannel<GenerationEvent> = produce { events.collect { send(it) } }

    var first: GenerationEvent? = null
    withTimeoutOrNull(FIRST_EVENT_WAIT_MS) {
        for (event in channel) {
            if (event is GenerationEvent.Started) continue
            first = event
            break
        }
    }
    (first as? GenerationEvent.Failed)?.let { f ->
        channel.cancel()
        return@coroutineScope respondFailure(f)
    }

    response.header(HttpHeaders.CacheControl, "no-cache")
    response.header("X-Accel-Buffering", "no")
    respondTextWriter(ContentType.Text.EventStream) {
        opening?.let(::sendEvent)

        // If the client disconnects, the next write throws, which cancels the producer and
        // propagates down through the scheduler to the engine's cancel hook.
        val handle: (GenerationEvent) -> Unit = { event ->
            when (event) {
                is GenerationEvent.Token -> sendEvent(token(event.text))
                is GenerationEvent.Completed -> sendEvent(finish(event.usage?.toUsage(), event.finishReason))
                is GenerationEvent.Failed ->
                    sendEvent(ServerJson.encodeToString(ErrorResponse.serializer(), ErrorResponse.of(event.message, "server_error", event.code)))
                is GenerationEvent.Started, is GenerationEvent.ToolCall -> Unit
            }
        }
        first?.let(handle)
        for (event in channel) handle(event)
        sendEvent("[DONE]")
    }
}

private const val FIRST_EVENT_WAIT_MS = 3_000L

internal suspend fun RoutingCall.respondFailure(code: String, message: String) {
    val reply = failureReply(code, message)
    respondText(reply.json, ContentType.Application.Json, reply.status)
}

/** The OpenAI-style error for an engine failure [code], with its HTTP status. */
internal fun failureReply(code: String, message: String): JsonReply {
    val (status, type) = when (code) {
        "context_length_exceeded", "invalid_input", "unsupported_model" -> HttpStatusCode.BadRequest to "invalid_request_error"
        "queue_full" -> HttpStatusCode.ServiceUnavailable to "server_error"
        "model_not_loaded" -> HttpStatusCode.NotFound to "invalid_request_error"
        else -> HttpStatusCode.InternalServerError to "server_error"
    }
    return JsonReply(status, ServerJson.encodeToString(ErrorResponse.serializer(), ErrorResponse.of(message, type, code)))
}

private suspend fun RoutingCall.respondFailure(f: GenerationEvent.Failed) = respondFailure(f.code, f.message)

/** Text, usage and failure of a whole generation, for non-streaming replies. */
internal class Collected(val text: String, val usage: Usage?, val failure: GenerationEvent.Failed?, val finishReason: String?)

internal suspend fun Flow<GenerationEvent>.collectAll(): Collected {
    val text = StringBuilder()
    var usage: Usage? = null
    var failure: GenerationEvent.Failed? = null
    var finish: String? = null
    collect { event ->
        when (event) {
            is GenerationEvent.Token -> text.append(event.text)
            is GenerationEvent.Completed -> {
                usage = event.usage?.toUsage()
                finish = event.finishReason
            }
            is GenerationEvent.Failed -> failure = event
            is GenerationEvent.Started, is GenerationEvent.ToolCall -> Unit
        }
    }
    return Collected(text.toString(), usage, failure, finish)
}

private suspend fun RoutingCall.completeChat(events: Flow<GenerationEvent>, body: ChatCompletionRequest, request: GenerationRequest) =
    respondWhenReady {
        val result = events.collectAll()
        result.failure?.let { return@respondWhenReady failureReply(it.code, it.message) }
        JsonReply(HttpStatusCode.OK, ServerJson.encodeToString(ChatCompletionResponse.serializer(), ChatCompletionResponse(
            id = request.requestId,
            created = System.currentTimeMillis() / 1000,
            model = body.model,
            choices = listOf(
                ChatCompletionResponse.Choice(
                    message = AssistantMessage(content = result.text),
                    finishReason = finishReason(result.usage, request.maxTokens, result.finishReason),
                )
            ),
            usage = result.usage,
        )))
    }

private fun Writer.sendEvent(data: String) {
    write("data: ")
    write(data)
    write("\n\n")
    flush()
}

internal suspend fun RoutingCall.respondModelNotFound(model: String) =
    respond(HttpStatusCode.NotFound, ErrorResponse.of("The model '$model' does not exist or is not loaded", "invalid_request_error", "model_not_found"))

internal suspend fun RoutingCall.respondInvalid(message: String, param: String) =
    respond(HttpStatusCode.BadRequest, ErrorResponse.of(message, "invalid_request_error", "invalid_$param"))

private suspend fun RoutingCall.respondNotImplemented() =
    respond(HttpStatusCode.NotImplemented, ErrorResponse.of("This endpoint is not implemented yet", "invalid_request_error", "not_implemented"))
