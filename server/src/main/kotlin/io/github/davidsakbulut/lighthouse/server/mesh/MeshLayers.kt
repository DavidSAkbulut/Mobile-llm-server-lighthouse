package io.github.davidsakbulut.lighthouse.server.mesh

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Layer split traffic between phones. llama.cpp's RPC protocol has no encryption and no login,
 * and whoever reaches an RPC server can read and write its memory. So the RPC server listens on
 * 127.0.0.1 only, and other phones reach it through a TLS door ([door]) that first asks for a
 * hello line signed with the mesh key. The phone that splits a model talks to its own local
 * [LayerTunnel], which opens TLS to the door, pins the certificate the peer proved with the mesh
 * key, and sends the hello.
 */
object MeshLayers {
    const val HELLO_METHOD = "LAYERS"
    const val HELLO_PATH = "/mesh/v1/layers"
    private const val MAX_HELLO = 2_048

    /** The TLS door in front of this phone's RPC server. */
    fun door(
        identity: MeshIdentity,
        auth: MeshAuth,
        host: String,
        offer: LayerOffer,
        log: (String) -> Unit = {},
        tuneSocket: (Socket) -> Unit = {},
        onAdmitted: () -> Unit = {},
    ) = MeshGateway(
        identity, host, offer.doorPort, offer.serverPort, log,
        admit = { socket -> admitted(socket, auth).also { if (it) runCatching(onAdmitted) } },
        tuneSocket = tuneSocket,
    )

    /** The signed hello a tunnel sends first: "name: value" pairs separated by tabs, one line. */
    internal fun hello(auth: MeshAuth, nodeId: String): ByteArray =
        (auth.sign(HELLO_METHOD, HELLO_PATH, nodeId).entries.joinToString("\t") { "${it.key}: ${it.value}" } + "\n").toByteArray()

    internal fun admitted(socket: SSLSocket, auth: MeshAuth): Boolean {
        val line = readLine(socket.inputStream) ?: return false
        val headers = line.split('\t').mapNotNull { part ->
            val colon = part.indexOf(": ")
            if (colon <= 0) null else part.substring(0, colon) to part.substring(colon + 2)
        }.toMap()
        return auth.verify(HELLO_METHOD, HELLO_PATH) { headers[it] }
    }

    /** One line, byte by byte so nothing after it is consumed; null when too long or cut off. */
    private fun readLine(input: InputStream): String? {
        val out = StringBuilder()
        while (out.length < MAX_HELLO) {
            val b = try {
                input.read()
            } catch (e: IOException) {
                return null
            }
            if (b < 0) return null
            if (b == '\n'.code) return out.toString()
            out.append(b.toChar())
        }
        return null
    }
}

/**
 * The local end of an encrypted link to one peer's layer door: llama.cpp connects to
 * 127.0.0.1:[port], and each connection goes on over TLS, pinned to [fingerprint].
 */
class LayerTunnel(
    private val peerHost: String,
    private val peerPort: Int,
    private val fingerprint: String,
    private val auth: MeshAuth,
    private val nodeId: String,
    private val log: (String) -> Unit = {},
    /**
     * Adjusts each connection to the peer. ggml waits for an answer without a time limit, so the
     * app sets short TCP keep-alive probes here: a phone that vanished is noticed in seconds,
     * while one that is only computing still answers the probes from its kernel.
     */
    private val tuneSocket: (Socket) -> Unit = {},
) : AutoCloseable {
    private val server = ServerSocket().apply { bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0)) }
    private val open = Collections.synchronizedSet(mutableSetOf<Socket>())

    val port: Int get() = server.localPort
    val endpoint: String get() = "127.0.0.1:$port"
    val isOpen: Boolean get() = !server.isClosed

    init {
        require(MeshAddresses.isAllowed("https://$peerHost:$peerPort")) { "not a private LAN address: $peerHost" }
        require(fingerprint.isNotEmpty()) { "the peer's certificate is unknown" }
        thread(name = "lighthouse-layer-tunnel", isDaemon = true) { acceptLoop() }
    }

    private fun acceptLoop() {
        while (!server.isClosed) {
            val local = try {
                server.accept()
            } catch (e: IOException) {
                break
            }
            thread(name = "lighthouse-layer-conn", isDaemon = true) { carry(local) }
        }
    }

    private fun carry(local: Socket) {
        open += local
        try {
            val factory = MeshTls.clientContext(MeshTls.Pin(expected = fingerprint)).socketFactory
            val plain = Socket()
            open += plain
            plain.connect(InetSocketAddress(peerHost, peerPort), CONNECT_MILLIS)
            runCatching { tuneSocket(plain) } // after connect: the socket has its descriptor then
            (factory.createSocket(plain, peerHost, peerPort, true) as SSLSocket).use { remote ->
                open += remote
                try {
                    remote.startHandshake()
                    remote.outputStream.apply { write(MeshLayers.hello(auth, nodeId)); flush() }
                    relayBoth(local, remote)
                } finally {
                    open -= remote
                    open -= plain
                }
            }
        } catch (e: IOException) {
            log("layer link to $peerHost:$peerPort failed: ${e.javaClass.simpleName} ${e.message}")
        } finally {
            open -= local
            runCatching { local.close() }
        }
    }

    override fun close() {
        runCatching { server.close() }
        synchronized(open) { open.toList() }.forEach { runCatching { it.close() } }
    }

    private companion object {
        const val CONNECT_MILLIS = 3_000
    }
}
