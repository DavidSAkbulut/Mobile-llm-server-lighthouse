package com.januam.localllm.server.admin

import com.januam.localllm.server.ServerAddresses
import com.januam.localllm.server.ServerDependencies
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

@Serializable
data class EngineStatusDto(
    val engineId: String,
    val isReady: Boolean,
    val loadedModelId: String?,
    val memoryUsageBytes: Long,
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
                        EngineStatusDto(it.engineId, it.isReady, it.loadedModelId, it.memoryUsageBytes)
                    },
                )
            )
        }

        get("models") {
            call.respond(deps.models.listModels())
        }
    }
}
