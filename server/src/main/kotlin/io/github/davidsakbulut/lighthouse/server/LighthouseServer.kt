package io.github.davidsakbulut.lighthouse.server

import io.github.davidsakbulut.lighthouse.inference.EngineStatus
import io.github.davidsakbulut.lighthouse.model.ModelControl
import io.github.davidsakbulut.lighthouse.model.ModelRepository
import io.github.davidsakbulut.lighthouse.network.LanAddresses
import io.github.davidsakbulut.lighthouse.network.MdnsAdvertiser
import io.github.davidsakbulut.lighthouse.network.MeshService
import io.github.davidsakbulut.lighthouse.server.mesh.MeshConfig
import io.github.davidsakbulut.lighthouse.server.mesh.MeshGateway
import io.github.davidsakbulut.lighthouse.server.mesh.LayerTunnel
import io.github.davidsakbulut.lighthouse.server.mesh.MeshLayers
import io.github.davidsakbulut.lighthouse.server.mesh.MeshHeaders
import io.github.davidsakbulut.lighthouse.server.mesh.MeshInfoDto
import io.github.davidsakbulut.lighthouse.server.mesh.MeshNode
import io.github.davidsakbulut.lighthouse.server.mesh.meshRoutes
import io.github.davidsakbulut.lighthouse.server.mesh.MeshCheck
import io.github.davidsakbulut.lighthouse.server.mesh.isMeshVerified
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
    /** Joins a Wi-Fi mesh of Lighthouse phones; null keeps this phone on its own. */
    val mesh: MeshConfig? = null,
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
    /** Diagnostics for the mesh, e.g. Android's logcat. */
    private val log: (String) -> Unit = {},
    /** RAM free on this phone, in MiB: tells split models how many layers fit here. */
    freeMemoryMb: () -> Long = { 0 },
    /** Sets TCP keep-alive timing on layer links; the platform's way differs (see [LayerTunnel]). */
    private val tuneLayerSocket: (java.net.Socket) -> Unit = { it.keepAlive = true },
    /** Another phone was let in to this phone's layer server. */
    private val onLayerLink: () -> Unit = {},
) {
    @Volatile private var server: EmbeddedServer<*, *>? = null

    val port: Int get() = config.port

    /** True from a successful [start] until [stop]. */
    val isStarted: Boolean get() = server != null
    private val mesh = config.mesh?.let { MeshNode(it, deps, log, freeMemoryMb) }
    private val mdns = config.mdnsName?.let { name ->
        val announce = config.mesh?.takeIf { it.discovery }?.let { m ->
            MeshService(nodeId = m.nodeId, tag = m.tag, port = m.tlsPort, onFound = { id, url -> mesh?.peerFound(id, url) }, onLost = { mesh?.peerLost(it) }, log = log)
        }
        MdnsAdvertiser(name, config.port, "LLM-Mobile-Lighthouse", announce)
    }
    private val gateway = config.mesh?.let { MeshGateway(it.identity, config.host, it.tlsPort, config.port, log) }
    private val layerDoor = mesh?.let { node ->
        node.config.layers?.let { MeshLayers.door(node.config.identity, node.auth, config.host, it, log, tuneLayerSocket, onLayerLink) }
    }
    /** Open tunnels to peers' layer doors, by peer id, certificate and address. */
    private val tunnels = java.util.concurrent.ConcurrentHashMap<String, LayerTunnel>()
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
        gateway?.start() // throws BindException before anything else runs
        layerDoor?.start()
        if (mesh != null) startTunnelWatch()
        server = embeddedServer(CIO, port = config.port, host = config.host) {
            lighthouseModule(config, deps, mesh, ::addresses)
        }.start(wait = false)
        mesh?.start()
        refreshNetwork()
    }

    /** Stops the server for good and ends its mDNS thread; a rebuilt server takes over the name. */
    fun close() {
        stop()
        tunnels.values.forEach { it.close() }
        tunnels.clear()
        mdnsExecutor.shutdown()
        mdnsExecutor.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS)
    }

    fun stop() {
        mesh?.stop()
        gateway?.stop()
        layerDoor?.stop()
        server?.stop(gracePeriodMillis = 500, timeoutMillis = 2_000)
        server = null
        advertisedIp = null
        // After close() the executor is gone and mDNS already stopped: stopping twice is fine.
        if (!mdnsExecutor.isShutdown) mdnsExecutor.execute { mdns?.stop() }
    }

    /** Re-binds mDNS to the current Wi-Fi address. Call when the network changes. */
    fun refreshNetwork() {
        val advertiser = mdns ?: return
        val ip = LanAddresses.find().firstOrNull()?.ip
        if (ip == advertisedIp) return
        advertisedIp = ip
        mdnsExecutor.execute {
            advertiser.stop()
            if (ip != null) {
                runCatching { advertiser.start(InetAddress.getByName(ip)) }
                    .onSuccess { if (mesh != null) log("mDNS up on $ip") }
                    .onFailure { log("mDNS failed on $ip: ${it.message}") }
            }
        }
    }

    /** The mesh this phone sees now; null when mesh is off. */
    fun meshInfo(): MeshInfoDto? = mesh?.info()

    @Volatile private var tunnelWatch: Thread? = null

    /**
     * ggml waits for a layer phone's answer without a time limit, so a phone that switched off
     * would hang the split model for good. When a lending phone drops out of the mesh, its tunnel
     * closes; ggml then sees the link end and aborts, which closes the app: an error, not a hang.
     */
    private fun startTunnelWatch() {
        if (tunnelWatch != null) return
        tunnelWatch = kotlin.concurrent.thread(name = "lighthouse-tunnel-watch", isDaemon = true) {
            while (server != null) {
                runCatching { Thread.sleep(TUNNEL_WATCH_MILLIS) }.onFailure { return@thread }
                val alive = mesh?.directory?.alive().orEmpty().map { it.status.id }.toSet()
                tunnels.entries.filter { it.key.substringBefore('@') !in alive }.forEach { (key, tunnel) ->
                    log("layer phone ${key.substringBefore('@')} left the mesh; closing its link")
                    tunnel.close()
                    tunnels.remove(key)
                }
            }
            tunnelWatch = null
        }
    }

    /**
     * Encrypted links to every peer that lends layers now, for a split model. A tunnel stays open
     * until [close]: a split model keeps using it, and ggml aborts when a link it uses breaks.
     */
    fun layerPeers(): List<LayerPeer> {
        val node = mesh ?: return emptyList()
        return node.directory.alive().filter { it.status.layerPort > 0 && it.fingerprint.isNotEmpty() }.mapNotNull { peer ->
            val host = runCatching { java.net.URI(peer.baseUrl).host }.getOrNull() ?: return@mapNotNull null
            val key = "${peer.status.id}@$host:${peer.status.layerPort}/${peer.fingerprint}"
            val tunnel = tunnels[key]?.takeIf { it.isOpen } ?: runCatching {
                LayerTunnel(host, peer.status.layerPort, peer.fingerprint, node.auth, node.config.nodeId, log, tuneLayerSocket)
            }.getOrNull()?.also { tunnels[key] = it } ?: return@mapNotNull null
            LayerPeer(peer.status.id, peer.status.name, tunnel.endpoint, peer.status.freeMb)
        }
    }

    /** Peers that answered recently. */
    fun meshPeers() = mesh?.directory?.alive().orEmpty()

    fun addresses(): ServerAddresses = ServerAddresses(
        hostnameUrl = mdns?.currentHostName()?.let { "http://$it:${config.port}" },
        ipUrls = LanAddresses.find().map { it.url(config.port) },
    )
}

private const val TUNNEL_WATCH_MILLIS = 1_000L

/** A peer that lends layers, reached through the local tunnel end [endpoint]. */
data class LayerPeer(val id: String, val name: String, val endpoint: String, val freeMb: Long)

val ServerJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
    // `"n": null`, `"echo": null` and the like mean "use the default", as OpenAI treats them.
    coerceInputValues = true
}

fun Application.lighthouseModule(
    config: ServerConfig,
    deps: ServerDependencies,
    mesh: MeshNode? = null,
    addresses: () -> ServerAddresses,
) {
    install(ContentNegotiation) { json(ServerJson) }

    // LAN clients (OpenCode, other browsers) call the API cross-origin; the API key is the guard.
    install(CORS) {
        anyHost()
        allowMethod(HttpMethod.Get)
        allowMethod(HttpMethod.Post)
        allowMethod(HttpMethod.Options)
        allowHeader(HttpHeaders.Authorization)
        allowHeader(HttpHeaders.ContentType)
        MeshHeaders.all.forEach(::allowHeader)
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
    // A peer's signed request passes the API key check, on the API calls a mesh needs only.
    install(MeshCheck) { node = mesh }
    install(RequireApiKey) { apiKey = config.apiKey }

    routing {
        openAIRoutes(deps, mesh)
        adminRoutes(deps, addresses) { mesh?.info() }
        meshRoutes(mesh)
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
        if (call.isMeshVerified()) return@onCall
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
