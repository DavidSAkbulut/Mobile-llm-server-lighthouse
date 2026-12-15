package io.github.davidsakbulut.lighthouse.server.mesh

import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class MeshLayersTest {
    private val key = "LHMS-TEST-KEY1-ABCD"
    private val closers = mutableListOf<AutoCloseable>()

    @AfterTest
    fun tearDown() = closers.reversed().forEach { runCatching { it.close() } }

    /** Stands in for llama.cpp's RPC server: echoes each line and counts connections. */
    private class Echo : AutoCloseable {
        val server = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0)) }
        val connections = AtomicInteger()

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val s = runCatching { server.accept() }.getOrNull() ?: break
                    connections.incrementAndGet()
                    thread(isDaemon = true) {
                        runCatching {
                            s.use {
                                val reader = it.getInputStream().bufferedReader()
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    it.getOutputStream().write("$line\n".toByteArray())
                                }
                            }
                        }
                    }
                }
            }
        }

        override fun close() = server.close()
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private fun door(echo: Echo, identity: MeshIdentity): Int {
        val port = freePort()
        val door = MeshLayers.door(identity, MeshAuth(key), "127.0.0.1", LayerOffer(port, echo.server.localPort))
        door.start()
        closers += AutoCloseable { door.stop() }
        return port
    }

    private fun roundTrip(endpointPort: Int, text: String): String? =
        Socket("127.0.0.1", endpointPort).use { s ->
            s.soTimeout = 3_000
            s.getOutputStream().write("$text\n".toByteArray())
            runCatching { s.getInputStream().bufferedReader().readLine() }.getOrNull()
        }

    @Test
    fun a_tunnel_with_the_key_reaches_the_layer_server() {
        val echo = Echo().also(closers::add)
        val id = MeshIdentity.generate("worker")
        val port = door(echo, id)
        val tunnel = LayerTunnel("127.0.0.1", port, id.fingerprint, MeshAuth(key), "main").also(closers::add)
        assertEquals("tensor bytes", roundTrip(tunnel.port, "tensor bytes"))
        assertEquals("again", roundTrip(tunnel.port, "again"))
        assertEquals(2, echo.connections.get())
    }

    @Test
    fun a_tunnel_with_another_key_never_reaches_it() {
        val echo = Echo().also(closers::add)
        val id = MeshIdentity.generate("worker")
        val port = door(echo, id)
        val tunnel = LayerTunnel("127.0.0.1", port, id.fingerprint, MeshAuth("ANOTHER-MESH-KEY"), "intruder").also(closers::add)
        assertNull(roundTrip(tunnel.port, "steal"))
        assertEquals(0, echo.connections.get())
    }

    @Test
    fun a_door_with_another_certificate_is_not_trusted() {
        val echo = Echo().also(closers::add)
        val port = door(echo, MeshIdentity.generate("impostor"))
        val pinned = MeshIdentity.generate("the real worker").fingerprint
        val tunnel = LayerTunnel("127.0.0.1", port, pinned, MeshAuth(key), "main").also(closers::add)
        assertNull(roundTrip(tunnel.port, "prompt state"))
        assertEquals(0, echo.connections.get())
    }

    @Test
    fun an_unsigned_tls_client_is_refused_and_a_replayed_hello_too() {
        val echo = Echo().also(closers::add)
        val id = MeshIdentity.generate("worker")
        val port = door(echo, id)
        val hello = MeshLayers.hello(MeshAuth(key), "main")
        fun connect(first: ByteArray): String? {
            val socket = MeshTls.clientContext(MeshTls.Pin(id.fingerprint)).socketFactory.createSocket("127.0.0.1", port) as SSLSocket
            return socket.use {
                it.soTimeout = 3_000
                it.outputStream.write(first + "ping\n".toByteArray())
                runCatching { it.inputStream.bufferedReader().readLine() }.getOrNull()
            }
        }
        assertNull(connect("no hello at all\n".toByteArray()))
        assertEquals("ping", connect(hello))
        assertNull(connect(hello)) // the same nonce again
        assertEquals(1, echo.connections.get())
    }

    @Test
    fun a_tunnel_only_goes_to_private_addresses() {
        assertFailsWith<IllegalArgumentException> {
            LayerTunnel("8.8.8.8", 8082, "ab", MeshAuth(key), "main")
        }
    }

    @Test
    fun an_offer_needs_two_ports() {
        assertFailsWith<IllegalArgumentException> { LayerOffer(8082, 8082) }
        assertFailsWith<IllegalArgumentException> { LayerOffer(0, 8083) }
    }
}
