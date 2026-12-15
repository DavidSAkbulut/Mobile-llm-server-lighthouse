package io.github.davidsakbulut.lighthouse.server.mesh

import io.github.davidsakbulut.lighthouse.server.ServerJson
import io.github.davidsakbulut.lighthouse.server.openai.ErrorResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.util.AttributeKey

/** Set on a call whose mesh signature was checked and found valid. */
val MeshVerified = AttributeKey<Boolean>("MeshVerified")

/** The only calls a mesh signature opens; never /admin. */
private val meshPaths = setOf(
    HttpMethod.Post to "/v1/chat/completions",
    HttpMethod.Post to "/v1/completions",
    HttpMethod.Post to "/v1/embeddings",
    HttpMethod.Get to MeshNode.STATUS_PATH,
)

class MeshCheckConfig {
    var node: MeshNode? = null
}

/** Checks a mesh signature once per call, before the API key check, and marks the call. */
val MeshCheck = createApplicationPlugin("MeshCheck", ::MeshCheckConfig) {
    val node = pluginConfig.node
    onCall { call ->
        if (node == null || call.request.headers[MeshHeaders.SIG] == null) return@onCall
        // Signed calls count only through the TLS door, which connects from this phone itself.
        if (!isLoopback(call.request.local.remoteAddress)) return@onCall
        val method = call.request.local.method
        val path = call.request.local.uri.substringBefore('?')
        if ((method to path) !in meshPaths) return@onCall
        if (node.auth.verify(method.value, path) { call.request.headers[it] }) call.attributes.put(MeshVerified, true)
    }
}

internal fun isLoopback(address: String): Boolean =
    runCatching { java.net.InetAddress.getByName(address).isLoopbackAddress }.getOrDefault(false)

fun ApplicationCall.isMeshVerified() = attributes.getOrNull(MeshVerified) == true

/** What peers poll. Answers only signed calls, and proves in return that it holds the key too. */
fun Route.meshRoutes(node: MeshNode?) {
    get(MeshNode.STATUS_PATH) {
        when {
            node == null -> call.respond(HttpStatusCode.NotFound, ErrorResponse.of("Mesh is off on this phone.", "invalid_request_error"))
            !call.isMeshVerified() ->
                call.respond(HttpStatusCode.Unauthorized, ErrorResponse.of("Not signed for this mesh.", "invalid_request_error"))
            else -> {
                val body = ServerJson.encodeToString(NodeStatus.serializer(), node.localStatus())
                val proof = node.auth.proof(call.request.headers[MeshHeaders.NONCE]!!, node.config.identity.fingerprint, body)
                call.response.header(MeshHeaders.PROOF, proof)
                call.respondText(body, ContentType.Application.Json)
            }
        }
    }
}
