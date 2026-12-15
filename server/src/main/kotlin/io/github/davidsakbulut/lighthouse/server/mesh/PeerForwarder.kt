package io.github.davidsakbulut.lighthouse.server.mesh

import io.github.davidsakbulut.lighthouse.server.ServerJson
import io.github.davidsakbulut.lighthouse.server.openai.ErrorResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import java.net.URI

/**
 * Sends one OpenAI request on to a peer and streams the peer's answer back unchanged, so
 * streaming (SSE) and plain answers both pass through as they arrive.
 */
class PeerForwarder(private val node: MeshNode) {

    enum class Result {
        /** The peer's answer, or an error about it, went to the client. */
        ANSWERED,
        /** The request never reached the peer: nothing ran there, so it may run elsewhere. */
        UNREACHABLE,
        /** The peer no longer serves the model (it changed since its last report): try elsewhere. */
        NO_MODEL,
    }

    suspend fun forward(call: ApplicationCall, path: String, rawBody: String, route: MeshRoute.Remote): Result {
        val peerId = route.peer.status.id
        val body = withModel(rawBody, route.model)
        node.directory.begin(peerId)
        try {
            val conn = withContext(Dispatchers.IO) { send(route.peer.baseUrl + path, path, body, route.peer.fingerprint) }
            if (conn == null) {
                node.directory.markDown(peerId)
                return Result.UNREACHABLE
            }
            try {
                return relay(call, conn, peerId, route.peer.status.name)
            } finally {
                conn.disconnect()
            }
        } finally {
            node.directory.end(peerId)
        }
    }

    /**
     * The body has been sent, so the peer may already be working on it: from here on a failure is
     * reported to the client, never retried elsewhere, so a prompt never runs twice.
     */
    private suspend fun relay(call: ApplicationCall, conn: HttpURLConnection, peerId: String, peerName: String): Result =
        coroutineScope {
            // A phone that leaves the Wi-Fi sends nothing more; stop waiting once its status polls fail.
            val watchdog = launch {
                while (true) {
                    delay(1_000)
                    if (node.directory.alive().none { it.status.id == peerId }) {
                        conn.disconnect()
                        break
                    }
                }
            }
            try {
                val code = try {
                    withContext(Dispatchers.IO) { conn.responseCode }
                } catch (e: IOException) {
                    call.respond(HttpStatusCode.BadGateway, ErrorResponse.of("The phone $peerName stopped answering.", "server_error"))
                    return@coroutineScope Result.ANSWERED
                }
                val input: InputStream = if (code < 400) conn.inputStream else (conn.errorStream ?: ByteArrayInputStream(ByteArray(0)))
                if (code == HttpStatusCode.NotFound.value) {
                    input.close()
                    return@coroutineScope Result.NO_MODEL
                }
                val type = conn.contentType?.let { runCatching { ContentType.parse(it) }.getOrNull() } ?: ContentType.Application.Json
                call.response.header("X-Lighthouse-Mesh-Node", peerName)
                call.respondBytesWriter(type, HttpStatusCode.fromValue(code)) {
                    val buffer = ByteArray(8 * 1024)
                    input.use {
                        while (true) {
                            val n = try {
                                withContext(Dispatchers.IO) { it.read(buffer) }
                            } catch (e: IOException) {
                                -1 // the peer vanished mid-answer: end it, as a lost phone would
                            }
                            if (n < 0) break
                            writeFully(buffer, 0, n)
                            flush()
                        }
                    }
                }
                Result.ANSWERED
            } finally {
                watchdog.cancel()
            }
        }

    /** Connects and sends the body; null when that fails, so nothing reached the peer. */
    private fun send(url: String, path: String, body: String, fingerprint: String): HttpURLConnection? {
        if (!MeshAddresses.isAllowed(url.removeSuffix(path)) || fingerprint.isEmpty()) return null
        val conn = try {
            (URI(url).toURL().openConnection() as HttpsURLConnection).apply {
                // Only the certificate the peer proved with the mesh key; the address is not checked.
                sslSocketFactory = MeshTls.clientContext(MeshTls.Pin(expected = fingerprint)).socketFactory
                hostnameVerifier = HostnameVerifier { _, _ -> true }
            }
        } catch (e: IllegalArgumentException) {
            return null
        } catch (e: IOException) {
            return null
        }
        return try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 3_000
            conn.readTimeout = 15 * 60_000 // a backstop; the watchdog notices a lost phone much sooner
            conn.setRequestProperty("Content-Type", "application/json")
            node.auth.sign("POST", path, node.config.nodeId).forEach(conn::setRequestProperty)
            conn.setRequestProperty(MeshHeaders.HOP, "1")
            conn.outputStream.use { it.write(body.toByteArray()) }
            conn
        } catch (e: IOException) {
            conn.disconnect()
            null
        }
    }

    private fun withModel(rawBody: String, model: String): String {
        val json = ServerJson.parseToJsonElement(rawBody).jsonObject
        if ((json["model"] as? JsonPrimitive)?.content == model) return rawBody
        return JsonObject(json + ("model" to JsonPrimitive(model))).toString()
    }
}
