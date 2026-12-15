package io.github.davidsakbulut.lighthouse.server.mesh

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * The mesh's encrypted door: a TLS listener that passes each connection on to this phone's own
 * HTTP server over 127.0.0.1. Ktor's CIO engine has no TLS, so the encryption ends here. Signed
 * mesh calls are accepted only when they arrive this way (see [MeshCheck]), never as plain HTTP
 * from the network.
 */
class MeshGateway(
    private val identity: MeshIdentity,
    private val host: String,
    private val tlsPort: Int,
    private val targetPort: Int,
    private val log: (String) -> Unit = {},
    /** Decides, after the TLS handshake, whether a connection may pass; may read from it. */
    private val admit: (SSLSocket) -> Boolean = { true },
    /** Adjusts each accepted connection, e.g. TCP keep-alive timing. */
    private val tuneSocket: (Socket) -> Unit = {},
) {
    @Volatile private var server: ServerSocket? = null
    private val open = Collections.synchronizedSet(mutableSetOf<Socket>())
    private val connections = AtomicInteger()

    /** Throws [java.net.BindException] when the port is taken. */
    @Synchronized
    fun start() {
        if (server != null) return
        val socket = MeshTls.serverContext(identity).serverSocketFactory.createServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(host, tlsPort))
        server = socket
        thread(name = "lighthouse-mesh-tls", isDaemon = true) { acceptLoop(socket) }
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
        synchronized(open) { open.toList() }.forEach { runCatching { it.close() } }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                break
            }
            if (connections.incrementAndGet() > MAX_CONNECTIONS) {
                connections.decrementAndGet()
                runCatching { client.close() }
                continue
            }
            thread(name = "lighthouse-mesh-conn", isDaemon = true) {
                try {
                    relay(client as SSLSocket)
                } finally {
                    connections.decrementAndGet()
                }
            }
        }
    }

    private fun relay(client: SSLSocket) {
        open += client
        runCatching { tuneSocket(client) }
        try {
            client.soTimeout = HANDSHAKE_MILLIS
            client.startHandshake()
            if (!admit(client)) {
                log("refused a connection from ${client.inetAddress?.hostAddress}")
                return
            }
            client.soTimeout = 0
            Socket("127.0.0.1", targetPort).use { local ->
                runCatching { tuneSocket(local) }
                open += local
                try {
                    relayBoth(client, local)
                } finally {
                    open -= local
                }
            }
        } catch (e: IOException) {
            log("TLS connection from ${client.inetAddress?.hostAddress} ended: ${e.javaClass.simpleName}")
        } finally {
            open -= client
            runCatching { client.close() }
        }
    }

    private companion object {
        const val MAX_CONNECTIONS = 32
        const val HANDSHAKE_MILLIS = 10_000
    }
}

/** Copies both ways between [a] and [b] until one side ends; closes [a] when [b] ends. */
internal fun relayBoth(a: Socket, b: Socket) {
    val up = thread(isDaemon = true) { pump(a.getInputStream(), b.getOutputStream()) { runCatching { b.shutdownOutput() } } }
    pump(b.getInputStream(), a.getOutputStream()) { runCatching { a.close() } }
    up.join(1_000)
}

/** Copies until either side ends, then tells the other side with [done]. */
internal fun pump(from: InputStream, to: OutputStream, done: () -> Unit) {
    val buffer = ByteArray(16 * 1024)
    try {
        while (true) {
            val n = from.read(buffer)
            if (n < 0) break
            to.write(buffer, 0, n)
            to.flush()
        }
    } catch (_: IOException) {
        // one side closed; the other is closed below
    } finally {
        runCatching(done)
    }
}
