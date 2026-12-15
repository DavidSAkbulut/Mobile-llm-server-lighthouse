package io.github.davidsakbulut.lighthouse.server.mesh

import io.github.davidsakbulut.lighthouse.server.ServerDependencies
import io.github.davidsakbulut.lighthouse.server.ServerJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import java.io.IOException
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * This server's part in the mesh: it reports its own status, keeps the peers' status fresh by
 * polling them, and chooses where each request runs. Forwarding itself is in [PeerForwarder].
 */
class MeshNode(
    val config: MeshConfig,
    private val deps: ServerDependencies,
    /** Diagnostics, e.g. Android's logcat; never given the key. */
    val log: (String) -> Unit = {},
    /** RAM this phone has free, in MiB. */
    private val freeMemoryMb: () -> Long = { 0 },
) {

    val auth = MeshAuth(config.secret)

    val directory = PeerDirectory(ttlMillis = maxOf(config.pollMillis * 4, 2_000), ownId = config.nodeId)

    /** Peers mDNS found: node id → base URL. */
    private val discovered = ConcurrentHashMap<String, String>()

    @Volatile private var scope: CoroutineScope? = null

    @Synchronized
    fun start() {
        if (scope != null) return
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        s.launch { pollForever(this) }
    }

    @Synchronized
    fun stop() {
        scope?.cancel()
        scope = null
    }

    fun peerFound(nodeId: String, baseUrl: String) {
        if (nodeId == config.nodeId) return
        if (!MeshAddresses.isAllowed(baseUrl)) return log("ignored $baseUrl: not a private LAN address")
        discovered[nodeId] = baseUrl.trimEnd('/')
    }

    fun peerLost(nodeId: String) {
        discovered.remove(nodeId)
        directory.markDown(nodeId)
    }

    suspend fun localStatus(): NodeStatus = NodeStatus(
        id = config.nodeId,
        name = config.nodeName,
        models = deps.models.listModels().filter { it.loaded && it.apiEnabled }.map { it.id },
        queue = deps.scheduler.getQueueSize(),
        active = deps.scheduler.getActiveRequests().size,
        layerPort = config.layers?.doorPort ?: 0,
        freeMb = freeMemoryMb(),
    )

    suspend fun route(model: String, exclude: Set<String> = emptySet()): MeshRoute =
        MeshRouter.choose(model, localStatus(), directory.alive(), exclude)

    /** Every model served somewhere in the mesh, this node's first. */
    suspend fun meshModels(): List<String> =
        (localStatus().models + directory.alive().flatMap { it.status.models }).distinct()

    fun info(): MeshInfoDto = MeshInfoDto(
        id = config.nodeId,
        name = config.nodeName,
        peers = directory.alive().map { 
            MeshPeerDto(it.status.id, it.status.name, it.baseUrl, it.status.models, it.load, it.status.layerPort > 0, it.status.freeMb)
        },
    )

    private suspend fun pollForever(scope: CoroutineScope) {
        while (scope.isActive) {
            // Static peers have no known id; a discovered one must answer with the id it announced.
            val targets = config.staticPeers.filter(MeshAddresses::isAllowed).map { it.trimEnd('/') to null } +
                discovered.entries.map { (id, url) -> url to id }
            val jobs: List<Job> = targets.distinctBy { it.first }.map { (url, id) -> scope.launch { poll(url, id) } }
            jobs.forEach { it.join() }
            delay(config.pollMillis)
        }
    }

    private fun poll(baseUrl: String, expectedId: String?) {
        val (status, fingerprint) = fetchStatus(baseUrl) ?: return
        if (expectedId != null && status.id != expectedId) return log("$baseUrl answered as ${status.id}, announced as $expectedId")
        if (directory.alive().none { it.status.id == status.id }) log("peer ${status.name} (${status.id}) joined at $baseUrl")
        directory.report(baseUrl, status.sanitized(), fingerprint)
    }

    /**
     * The peer's status and the certificate it answered with, or null when it does not answer or
     * cannot prove, for this very certificate, that it holds the key.
     */
    private fun fetchStatus(baseUrl: String): Pair<NodeStatus, String>? {
        val pin = MeshTls.Pin(expected = null)
        val conn = try {
            (URI("$baseUrl$STATUS_PATH").toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = MeshTls.clientContext(pin).socketFactory
                hostnameVerifier = HostnameVerifier { _, _ -> true } // the proof below pins the certificate
            }
        } catch (e: IllegalArgumentException) {
            return null // a malformed static peer address
        } catch (e: IOException) {
            return null
        }
        return try {
            conn.connectTimeout = 1_500
            conn.readTimeout = 1_500
            val headers = auth.sign("GET", STATUS_PATH, config.nodeId)
            headers.forEach(conn::setRequestProperty)
            if (conn.responseCode != 200) {
                log("$baseUrl status answered ${conn.responseCode}")
                return null
            }
            val body = conn.inputStream.bufferedReader().readText()
            val fingerprint = pin.observed ?: return null
            if (!auth.checkProof(headers.getValue(MeshHeaders.NONCE), fingerprint, body, conn.getHeaderField(MeshHeaders.PROOF))) {
                log("$baseUrl could not prove the mesh key")
                return null
            }
            ServerJson.decodeFromString(NodeStatus.serializer(), body) to fingerprint
        } catch (e: IOException) {
            log("$baseUrl unreachable: ${e.javaClass.simpleName} ${e.message}")
            null
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val STATUS_PATH = "/mesh/v1/status"
    }
}
