package io.github.davidsakbulut.lighthouse.server.mesh

import java.io.ByteArrayInputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLHandshakeException
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MeshTlsTest {

    @Test
    fun a_new_identity_has_a_valid_self_signed_certificate() {
        val id = MeshIdentity.generate("lighthouse-test")
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(id.certificate.encoded)) as X509Certificate
        cert.verify(cert.publicKey)
        cert.checkValidity()
        assertTrue(cert.subjectX500Principal.name.contains("lighthouse-test"))
        assertEquals(64, id.fingerprint.length)
    }

    @Test
    fun an_identity_survives_saving_and_loading() {
        val id = MeshIdentity.generate("node")
        val again = MeshIdentity.load(id.save())
        assertEquals(id.fingerprint, again.fingerprint)
        assertNotEquals(id.fingerprint, MeshIdentity.generate("node").fingerprint)
    }

    @Test
    fun a_client_reaches_the_pinned_server_and_records_its_fingerprint() {
        val id = MeshIdentity.generate("server")
        echoServer(id).use { server ->
            val seen = MeshTls.Pin(expected = null)
            MeshTls.clientContext(seen).socketFactory.createSocket("127.0.0.1", server.localPort).use { socket ->
                socket.getOutputStream().write("hi\n".toByteArray())
                assertEquals("hi", socket.getInputStream().bufferedReader().readLine())
            }
            assertEquals(id.fingerprint, seen.observed)

            val pinned = MeshTls.Pin(expected = id.fingerprint)
            MeshTls.clientContext(pinned).socketFactory.createSocket("127.0.0.1", server.localPort).use { socket ->
                socket.getOutputStream().write("again\n".toByteArray())
                assertEquals("again", socket.getInputStream().bufferedReader().readLine())
            }
        }
    }

    @Test
    fun a_server_with_another_certificate_is_refused() {
        val id = MeshIdentity.generate("server")
        echoServer(id).use { server ->
            val wrongPin = MeshTls.Pin(expected = MeshIdentity.generate("someone else").fingerprint)
            assertFailsWith<SSLHandshakeException> {
                MeshTls.clientContext(wrongPin).socketFactory.createSocket("127.0.0.1", server.localPort).use { socket ->
                    socket.getOutputStream().write("hi\n".toByteArray())
                    socket.getInputStream().read()
                }
            }
        }
    }

    /** Echoes one line per connection over TLS with [id]. */
    private fun echoServer(id: MeshIdentity): ServerSocket {
        val server = MeshTls.serverContext(id).serverSocketFactory.createServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket: Socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        socket.use {
                            val line = it.getInputStream().bufferedReader().readLine()
                            it.getOutputStream().write("$line\n".toByteArray())
                        }
                    }
                }
            }
        }
        return server
    }
}
