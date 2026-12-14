package io.github.davidsakbulut.lighthouse.server.openai

import io.github.davidsakbulut.lighthouse.inference.ChatMessage
import io.github.davidsakbulut.lighthouse.inference.GenerationEvent
import io.github.davidsakbulut.lighthouse.inference.GenerationRequest
import io.github.davidsakbulut.lighthouse.model.ModelDescriptor
import io.github.davidsakbulut.lighthouse.server.ServerDependencies
import io.github.davidsakbulut.lighthouse.server.ServerJson
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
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

            val request = body.toGenerationRequest("chatcmpl-" + UUID.randomUUID().toString().replace("-", "").take(24))
            if (body.stream) {
                call.streamCompletion(deps, body, request)
            } else {
                call.completeOnce(deps, body, request)
            }
        }

        post("completions") { call.respondNotImplemented() }
        post("embeddings") { call.respondNotImplemented() }
        post("tokenize") { call.respondNotImplemented() }
    }
}

private fun ModelDescriptor.isServed() = loaded && apiEnabled

private fun ModelDescriptor.toModelObject() = ModelObject(id = id)

private fun ChatCompletionRequest.toGenerationRequest(requestId: String) = GenerationRequest(
    requestId = requestId,
    modelId = model,
    messages = messages.map { ChatMessage(role = if (it.role == "developer") "system" else it.role, content = it.text()) },
    temperature = temperature ?: 0.7f,
    topP = topP ?: 0.9f,
    maxTokens = maxCompletionTokens ?: maxTokens ?: 2048,
)

private fun finishReason(completionTokens: Int, maxTokens: Int) = if (completionTokens >= maxTokens) "length" else "stop"

private suspend fun RoutingCall.streamCompletion(deps: ServerDependencies, body: ChatCompletionRequest, request: GenerationRequest) {
    val created = System.currentTimeMillis() / 1000
    fun chunk(delta: ChatCompletionChunk.Delta, finish: String? = null, usage: Usage? = null) =
        ChatCompletionChunk(request.requestId, created = created, model = body.model,
            choices = listOf(ChatCompletionChunk.ChunkChoice(delta = delta, finishReason = finish)), usage = usage)

    response.header(HttpHeaders.CacheControl, "no-cache")
    response.header("X-Accel-Buffering", "no")
    respondTextWriter(ContentType.Text.EventStream) {
        sendEvent(ServerJson.encodeToString(ChatCompletionChunk.serializer(), chunk(ChatCompletionChunk.Delta(role = "assistant", content = ""))))

        // If the client disconnects, the next write throws, which cancels collection and
        // propagates down through the scheduler to the engine's cancel hook.
        deps.scheduler.schedule(request).collect { event ->
            when (event) {
                is GenerationEvent.Token ->
                    sendEvent(ServerJson.encodeToString(ChatCompletionChunk.serializer(), chunk(ChatCompletionChunk.Delta(content = event.text))))
                is GenerationEvent.Completed -> {
                    val usage = event.usage?.let { Usage(it.promptTokens, it.completionTokens, it.totalTokens) }
                    val finish = finishReason(usage?.completionTokens ?: 0, request.maxTokens)
                    val includeUsage = body.streamOptions?.includeUsage == true
                    sendEvent(ServerJson.encodeToString(ChatCompletionChunk.serializer(),
                        chunk(ChatCompletionChunk.Delta(), finish, usage.takeIf { includeUsage })))
                }
                is GenerationEvent.Failed ->
                    sendEvent(ServerJson.encodeToString(ErrorResponse.serializer(), ErrorResponse.of(event.message, "server_error", event.code)))
                is GenerationEvent.Started, is GenerationEvent.ToolCall -> Unit
            }
        }
        sendEvent("[DONE]")
    }
}

private suspend fun RoutingCall.completeOnce(deps: ServerDependencies, body: ChatCompletionRequest, request: GenerationRequest) {
    val text = StringBuilder()
    var usage: Usage? = null
    var failure: GenerationEvent.Failed? = null

    deps.scheduler.schedule(request).collect { event ->
        when (event) {
            is GenerationEvent.Token -> text.append(event.text)
            is GenerationEvent.Completed -> usage = event.usage?.let { Usage(it.promptTokens, it.completionTokens, it.totalTokens) }
            is GenerationEvent.Failed -> failure = event
            is GenerationEvent.Started, is GenerationEvent.ToolCall -> Unit
        }
    }

    failure?.let { f ->
        val status = when (f.code) {
            "queue_full" -> HttpStatusCode.ServiceUnavailable
            "model_not_loaded" -> HttpStatusCode.NotFound
            else -> HttpStatusCode.InternalServerError
        }
        return respond(status, ErrorResponse.of(f.message, "server_error", f.code))
    }

    respond(
        ChatCompletionResponse(
            id = request.requestId,
            created = System.currentTimeMillis() / 1000,
            model = body.model,
            choices = listOf(
                ChatCompletionResponse.Choice(
                    message = AssistantMessage(content = text.toString()),
                    finishReason = finishReason(usage?.completionTokens ?: 0, request.maxTokens),
                )
            ),
            usage = usage,
        )
    )
}

private fun Writer.sendEvent(data: String) {
    write("data: ")
    write(data)
    write("\n\n")
    flush()
}

private suspend fun RoutingCall.respondModelNotFound(model: String) =
    respond(HttpStatusCode.NotFound, ErrorResponse.of("The model '$model' does not exist or is not loaded", "invalid_request_error", "model_not_found"))

private suspend fun RoutingCall.respondNotImplemented() =
    respond(HttpStatusCode.NotImplemented, ErrorResponse.of("This endpoint is not implemented yet", "invalid_request_error", "not_implemented"))
