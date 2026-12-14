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
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.staticResources
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.response.header
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import java.security.MessageDigest

data class ServerConfig(
    val host: String = "0.0.0.0",
    val port: Int = 8080,
    /**
     * Read on every request, so the key can change while the server runs. When it returns a
     * key, /v1 and /admin require `Authorization: Bearer <key>`; null or blank leaves them open.
     */
    val apiKey: () -> String? = { null },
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
    /** Web search for the WebGUI; null where the platform has none. */
    val webSearch: io.github.davidsakbulut.lighthouse.server.search.WebSearch? = null,
    val startedAtMillis: Long = System.currentTimeMillis(),
)

class LighthouseServer(
    private val config: ServerConfig,
    private val deps: ServerDependencies,
) {
    @Volatile private var server: EmbeddedServer<*, *>? = null

    val port: Int get() = config.port

    /** True from a successful [start] until [stop]. */
    val isStarted: Boolean get() = server != null
    private val mdns = config.mdnsName?.let { MdnsAdvertiser(it, config.port, "LLM-Mobile-Lighthouse") }
    private val mdnsExecutor = Executors.newSingleThreadExecutor { Thread(it, "lighthouse-mdns").apply { isDaemon = true } }
    @Volatile private var advertisedIp: String? = null

    /** Throws [java.net.BindException] when another app already listens on the port. */
    fun start() {
        if (server != null) return
        // Ktor's CIO engine binds in a background coroutine, where a taken port would be an uncaught
        // exception that kills the app. Bind once here so the caller gets the error instead.
        java.net.ServerSocket().use { probe ->
            probe.reuseAddress = true
            probe.bind(java.net.InetSocketAddress(config.host, config.port))
        }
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
    // `"n": null`, `"echo": null` and the like mean "use the default", as OpenAI treats them.
    coerceInputValues = true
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

    // Guards the API only; the WebGUI page itself loads without a key and then asks for one.
    install(RequireApiKey) { apiKey = config.apiKey }

    routing {
        openAIRoutes(deps)
        adminRoutes(deps, addresses)
        route("/v1/{...}") { notFound() }
        route("/admin/{...}") { notFound() }

        // React WebGUI (single-page app): unknown paths fall back to index.html.
        staticResources("/", "webgui") {
            default("index.html")
        }
    }
}

class RequireApiKeyConfig {
    var apiKey: () -> String? = { null }
}

/**
 * Checks `Authorization: Bearer <key>` on /v1 and /admin against the current key.
 * CORS preflights and the static WebGUI pass.
 */
private val RequireApiKey = createApplicationPlugin("RequireApiKey", ::RequireApiKeyConfig) {
    val currentKey = pluginConfig.apiKey
    onCall { call ->
        val path = call.request.local.uri.substringBefore('?')
        val guarded = path == "/v1" || path.startsWith("/v1/") || path == "/admin" || path.startsWith("/admin/")
        if (!guarded || call.request.local.method == HttpMethod.Options) return@onCall
        val expected = currentKey()?.takeIf { it.isNotBlank() } ?: return@onCall
        val given = call.request.headers[HttpHeaders.Authorization]
            ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?.substring(7)?.trim()
        val ok = given != null && MessageDigest.isEqual(given.toByteArray(), expected.toByteArray())
        if (!ok) {
            call.response.header(HttpHeaders.WWWAuthenticate, "Bearer")
            call.respond(
                HttpStatusCode.Unauthorized,
                ErrorResponse.of(
                    if (given == null) "This server requires an API key: send Authorization: Bearer <key>." else "Invalid API key.",
                    "invalid_request_error",
                ),
            )
        }
    }
}

private fun io.ktor.server.routing.Route.notFound() {
    handle {
        call.respond(HttpStatusCode.NotFound, ErrorResponse.of("Unknown endpoint ${call.request.local.uri}", "invalid_request_error"))
    }
}
