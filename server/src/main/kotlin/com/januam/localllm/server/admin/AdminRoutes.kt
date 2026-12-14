package com.januam.localllm.server.admin

import com.januam.localllm.model.ModelControl
import com.januam.localllm.model.ModelNotFoundException
import com.januam.localllm.server.ServerAddresses
import com.januam.localllm.server.ServerDependencies
import com.januam.localllm.server.openai.ErrorResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

@Serializable
data class EngineStatusDto(
    val engineId: String,
    val isReady: Boolean,
    val loadedModelId: String?,
    val memoryUsageBytes: Long,
    val accelerator: String? = null,
)

@Serializable
data class AdminStatus(
    val name: String = "LLM-Mobile-Lighthouse",
    /** e.g. "http://lighthouse.local:8080"; null when mDNS is off or not up yet. */
    val hostnameUrl: String?,
    /** LAN URLs other devices can open, best candidate first. */
    val urls: List<String>,
    val uptimeSeconds: Long,
    val queueSize: Int,
    val activeRequests: List<String>,
    val engines: List<EngineStatusDto>,
)

fun Route.adminRoutes(deps: ServerDependencies, addresses: () -> ServerAddresses) {
    route("/admin/v1") {
        get("status") {
            val current = addresses()
            call.respond(
                AdminStatus(
                    hostnameUrl = current.hostnameUrl,
                    urls = current.ipUrls,
                    uptimeSeconds = (System.currentTimeMillis() - deps.startedAtMillis) / 1000,
                    queueSize = deps.scheduler.getQueueSize(),
                    activeRequests = deps.scheduler.getActiveRequests(),
                    engines = deps.engineStatus().map {
                        EngineStatusDto(it.engineId, it.isReady, it.loadedModelId, it.memoryUsageBytes, it.accelerator)
                    },
                )
            )
        }

        get("models") {
            call.respond(deps.models.listModels())
        }

        post("models/{id}/load") { modelAction(deps) { control, id -> control.load(id) } }
        post("models/{id}/unload") { modelAction(deps) { control, id -> control.unload(id) } }
    }
}

@Serializable
data class ModelActionResult(val id: String, val ok: Boolean = true)

private suspend fun RoutingContext.modelAction(
    deps: ServerDependencies,
    action: suspend (ModelControl, String) -> Result<Unit>,
) {
    val id = call.parameters["id"].orEmpty()
    val control = deps.modelControl
        ?: return call.respond(HttpStatusCode.NotImplemented, ErrorResponse.of("Model control is not available on this server", "not_supported"))
    action(control, id).fold(
        onSuccess = { call.respond(ModelActionResult(id)) },
        onFailure = { e ->
            val status = if (e is ModelNotFoundException) HttpStatusCode.NotFound else HttpStatusCode.Conflict
            call.respond(status, ErrorResponse.of(e.message ?: "Failed", "model_error"))
        },
    )
}
