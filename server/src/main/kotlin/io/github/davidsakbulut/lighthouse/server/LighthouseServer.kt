package io.github.davidsakbulut.lighthouse.server

import io.github.davidsakbulut.lighthouse.inference.EngineStatus
import io.github.davidsakbulut.lighthouse.model.ModelControl
import io.github.davidsakbulut.lighthouse.model.ModelRepository
import io.github.davidsakbulut.lighthouse.network.LanAddresses
import io.github.davidsakbulut.lighthouse.network.MdnsAdvertiser
import java.net.InetAddress
import java.util.concurrent.Executors
import io.github.davidsakbulut.lighthouse.scheduler.InferenceScheduler
import io.github.davidsakbulut.lighthouse.server.admin.adminRoutes
import io.github.davidsakbulut.lighthouse.server.openai.ErrorResponse
import io.github.davidsakbulut.lighthouse.server.openai.openAIRoutes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.bearer
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.staticResources
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json

data class ServerConfig(
    val host: String = "0.0.0.0",
    val port: Int = 8080,
    /** When set, /v1 and /admin require `Authorization: Bearer <apiKey>`. */
    val apiKey: String? = null,
    /** Published over mDNS as `<name>.local`; null disables it. Must be a DNS label. */
    val mdnsName: String? = "lighthouse",
)

/** What the user should open on another device. */
data class ServerAddresses(
    /** e.g. "http://lighthouse.local:8080" — computers, Macs, iPhones. Null until mDNS is up. */
    val hostnameUrl: String?,
    /** e.g. "http://192.168.1.23:8080" — works everywhere, including Android browsers. */
    val ipUrls: List<String>,
)

/** Everything the HTTP layer needs. It never talks to an engine directly, only to the scheduler. */
class ServerDependencies(
    val scheduler: InferenceScheduler,
    val models: ModelRepository,
    val engineStatus: suspend () -> List<EngineStatus>,
    /** Load/unload from the WebGUI; null where the platform cannot (the desktop dev server). */
    val modelControl: ModelControl? = null,
    val startedAtMillis: Long = System.currentTimeMillis(),
)

class LighthouseServer(
    private val config: ServerConfig,
    private val deps: ServerDependencies,
) {
    private var server: EmbeddedServer<*, *>? = null
    private val mdns = config.mdnsName?.let { MdnsAdvertiser(it, config.port, "LLM-Mobile-Lighthouse") }
    private val mdnsExecutor = Executors.newSingleThreadExecutor { Thread(it, "lighthouse-mdns").apply { isDaemon = true } }
    @Volatile private var advertisedIp: String? = null

    fun start() {
        if (server != null) return
        server = embeddedServer(CIO, port = config.port, host = config.host) {
            lighthouseModule(config, deps, ::addresses)
        }.start(wait = false)
        refreshNetwork()
    }

    fun stop() {
        server?.stop(gracePeriodMillis = 500, timeoutMillis = 2_000)
        server = null
        advertisedIp = null
        mdnsExecutor.execute { mdns?.stop() }
    }

    /** Re-binds mDNS to the current Wi-Fi address. Call when the network changes. */
    fun refreshNetwork() {
        val advertiser = mdns ?: return
        val ip = LanAddresses.find().firstOrNull()?.ip
        if (ip == advertisedIp) return
        advertisedIp = ip
        mdnsExecutor.execute {
            advertiser.stop()
            if (ip != null) runCatching { advertiser.start(InetAddress.getByName(ip)) }
        }
    }

    fun addresses(): ServerAddresses = ServerAddresses(
        hostnameUrl = mdns?.currentHostName()?.let { "http://$it:${config.port}" },
        ipUrls = LanAddresses.find().map { it.url(config.port) },
    )
}

val ServerJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

fun Application.lighthouseModule(config: ServerConfig, deps: ServerDependencies, addresses: () -> ServerAddresses) {
    install(ContentNegotiation) { json(ServerJson) }

    // LAN clients (OpenCode, other browsers) call the API cross-origin; the API key is the guard.
    install(CORS) {
        anyHost()
        allowMethod(HttpMethod.Get)
        allowMethod(HttpMethod.Post)
        allowMethod(HttpMethod.Options)
        allowHeader(HttpHeaders.Authorization)
        allowHeader(HttpHeaders.ContentType)
    }

    install(StatusPages) {
        exception<BadRequestException> { call, cause ->
            call.respond(HttpStatusCode.BadRequest, ErrorResponse.of(cause.message ?: "Bad request", "invalid_request_error"))
        }
        exception<Throwable> { call, cause ->
            call.respond(HttpStatusCode.InternalServerError, ErrorResponse.of(cause.message ?: "Internal error", "server_error"))
        }
    }

    install(Authentication) {
        bearer("api-key") {
            authenticate { credential ->
                if (config.apiKey == null || credential.token == config.apiKey) UserIdPrincipal("client") else null
            }
        }
    }

    routing {
        authenticate("api-key", optional = config.apiKey == null) {
            openAIRoutes(deps)
            adminRoutes(deps, addresses)
        }
        route("/v1/{...}") { notFound() }
        route("/admin/{...}") { notFound() }

        // React WebGUI (single-page app): unknown paths fall back to index.html.
        staticResources("/", "webgui") {
            default("index.html")
        }
    }
}

private fun io.ktor.server.routing.Route.notFound() {
    handle {
        call.respond(HttpStatusCode.NotFound, ErrorResponse.of("Unknown endpoint ${call.request.local.uri}", "invalid_request_error"))
    }
}
