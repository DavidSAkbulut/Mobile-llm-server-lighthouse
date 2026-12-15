package io.github.davidsakbulut.lighthouse.server.mesh

import kotlinx.serialization.Serializable
import java.security.MessageDigest

/**
 * Joins this server to a Wi-Fi mesh of Lighthouse phones: every node serves the same OpenAI API, and a request
 * goes to a node that holds its model, here the least busy one. Each phone holds whole models;
 * splitting one model across phones is a later stage.
 */
data class MeshConfig(
    /** Stable per install; peers know each other by it. */
    val nodeId: String,
    /** Shown to people, e.g. the phone's model name. */
    val nodeName: String,
    /** The shared mesh key: only phones with the same key see and serve each other. */
    val secret: String,
    /** This phone's TLS key and certificate; all mesh traffic is encrypted with it. */
    val identity: MeshIdentity,
    /** The port of the encrypted mesh door; the plain HTTP port serves people and apps. */
    val tlsPort: Int,
    /** TLS base URLs ("https://ip:tlsPort") to poll besides the ones mDNS finds, for networks that block multicast. */
    val staticPeers: List<String> = emptyList(),
    /** Finds peers with mDNS on the Wi-Fi; needs the server's mDNS name to be set. */
    val discovery: Boolean = true,
    /** How often each peer's status is asked for. */
    val pollMillis: Long = 2_000,
    /** Lends this phone's CPU and RAM to other phones' split models; null does not. */
    val layers: LayerOffer? = null,
) {
    init {
        require(nodeId.isNotBlank()) { "nodeId must not be blank" }
        require(secret.length >= 8) { "the mesh key must have at least 8 characters" }
        require(pollMillis >= 50) { "pollMillis must be at least 50" }
        require(tlsPort in 1..65535) { "tlsPort must be a port" }
    }

    /** Never prints the key, so logs and crash reports cannot leak it. */
    override fun toString() =
        "MeshConfig(nodeId=$nodeId, nodeName=$nodeName, tlsPort=$tlsPort, certificate=${identity.fingerprint.take(16)}, " +
            "staticPeers=$staticPeers, discovery=$discovery, pollMillis=$pollMillis, layers=$layers)"

    /**
     * Published over mDNS so phones of other meshes are ignored. Anyone can copy it, so it only
     * sorts phones into meshes; membership is proven by [MeshAuth].
     */
    val tag: String
        get() = MessageDigest.getInstance("SHA-256").digest(secret.toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
}

/** What a node reports about itself at /mesh/v1/status. */
@Serializable
data class NodeStatus(
    val id: String,
    val name: String,
    /** Models it serves now: loaded and open to the API. */
    val models: List<String>,
    /** Requests waiting in its queue. */
    val queue: Int,
    /** Requests it is generating now. */
    val active: Int,
    /** Its encrypted layer door when it lends layers to split models; 0 when it does not. */
    val layerPort: Int = 0,
    /** RAM it has free, in MiB; how split layers are shared out. */
    val freeMb: Long = 0,
) {
    val load: Int get() = queue + active

    /** A peer's report as this node trusts it: no negative counts that would win every choice. */
    fun sanitized() = copy(
        queue = queue.coerceAtLeast(0),
        active = active.coerceAtLeast(0),
        layerPort = layerPort.takeIf { it in 1..65535 } ?: 0,
        freeMb = freeMb.coerceIn(0, 1L shl 24),
    )
}

/**
 * Where this phone serves layers: [doorPort] is the TLS door other phones connect to, which passes
 * admitted connections to the llama.cpp RPC server on 127.0.0.1:[serverPort].
 */
data class LayerOffer(val doorPort: Int, val serverPort: Int) {
    init {
        require(doorPort in 1..65535 && serverPort in 1..65535) { "ports must be ports" }
        require(doorPort != serverPort) { "the door and the server need different ports" }
    }
}

/** A peer as this node sees it. */
data class Peer(
    val baseUrl: String,
    val status: NodeStatus,
    val seenAtMillis: Long,
    /** Requests this node has sent there that have not finished: newer than the peer's last report. */
    val inflight: Int = 0,
    /** The certificate the peer proved with the mesh key; forwarding trusts only this one. */
    val fingerprint: String = "",
) {
    val load: Int get() = status.load + inflight
}

sealed interface MeshRoute {
    /** Serve here, with this model (differs from the request's for the "mesh" model). */
    data class Local(val model: String) : MeshRoute
    data class Remote(val peer: Peer, val model: String) : MeshRoute
    data object NotFound : MeshRoute
}

/** Headers of mesh traffic; see [MeshAuth]. The mesh key itself is never sent. */
object MeshHeaders {
    const val NODE = "X-Lighthouse-Mesh-Node"
    const val TIME = "X-Lighthouse-Mesh-Time"
    const val NONCE = "X-Lighthouse-Mesh-Nonce"
    const val SIG = "X-Lighthouse-Mesh-Signature"
    /** On a status answer: proves the peer holds the key. */
    const val PROOF = "X-Lighthouse-Mesh-Proof"
    /** Set on forwarded requests: with a valid signature they are served here, never sent on. */
    const val HOP = "X-Lighthouse-Mesh-Hop"

    val all = listOf(NODE, TIME, NONCE, SIG, HOP)
}

/** One peer in /admin/v1/status, for the app and the WebGUI. */
@Serializable
data class MeshPeerDto(
    val id: String,
    val name: String,
    val url: String,
    val models: List<String>,
    val load: Int,
    /** It lends layers to split models. */
    val layers: Boolean = false,
    val freeMb: Long = 0,
)

@Serializable
data class MeshInfoDto(val id: String, val name: String, val peers: List<MeshPeerDto>)
