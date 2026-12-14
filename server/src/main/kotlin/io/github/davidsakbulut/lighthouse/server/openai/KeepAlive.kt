package io.github.davidsakbulut.lighthouse.server.openai

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.routing.RoutingCall
import io.ktor.utils.io.writeByte
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** A finished non-streaming reply: its status and JSON body. */
internal class JsonReply(val status: HttpStatusCode, val json: String)

/**
 * Answers a non-streaming request once [compute] is done, and stops [compute] if the client leaves.
 *
 * Nothing is written while the model works, so a client that hangs up would go unnoticed until
 * the end: the server cannot see a closed connection without writing to it. Quick replies go out
 * as usual. After [FIRST_WAIT_MS] the 200 status is sent and a space follows every [KEEPALIVE_MS]
 * (JSON allows whitespace before the value); once the client is gone a write fails, which cancels
 * [compute] and with it the generation. An error found after that point keeps the 200 status and
 * carries the error in the body.
 */
internal suspend fun RoutingCall.respondWhenReady(
    firstWaitMillis: Long = FIRST_WAIT_MS,
    keepAliveMillis: Long = KEEPALIVE_MS,
    compute: suspend () -> JsonReply,
) = coroutineScope {
    val work = async { compute() }
    val early = withTimeoutOrNull(firstWaitMillis) { work.await() }
    if (early != null) {
        respondText(early.json, ContentType.Application.Json, early.status)
        return@coroutineScope
    }
    try {
        respondBytesWriter(ContentType.Application.Json, HttpStatusCode.OK) {
            while (true) {
                val reply = withTimeoutOrNull(keepAliveMillis) { work.await() }
                if (reply != null) {
                    writeFully(reply.json.encodeToByteArray())
                    flush()
                    break
                }
                writeByte(' '.code.toByte())
                flush()
            }
        }
    } finally {
        // The client left (Ktor cancels the call a write or two after the connection is gone):
        // stop generating for nobody.
        if (!work.isCompleted) work.cancel()
    }
}

internal const val FIRST_WAIT_MS = 2_000L
internal const val KEEPALIVE_MS = 1_000L
