package io.github.davidsakbulut.lighthouse.server.mesh

import java.util.concurrent.atomic.AtomicReference

/**
 * The peers this node has heard from, keyed by node id. A peer that has not reported for
 * [ttlMillis] counts as gone. The map is replaced, never changed in place, so readers always see
 * one consistent snapshot.
 */
class PeerDirectory(
    private val ttlMillis: Long = 8_000,
    private val ownId: String? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val peers = AtomicReference<Map<String, Peer>>(emptyMap())

    fun report(baseUrl: String, status: NodeStatus, fingerprint: String = "") {
        if (status.id == ownId) return
        peers.updateAndGet { map ->
            val inflight = map[status.id]?.inflight ?: 0
            map + (status.id to Peer(baseUrl, status, clock(), inflight, fingerprint))
        }
    }

    fun markDown(id: String) {
        peers.updateAndGet { it - id }
    }

    /** A request was sent to the peer. */
    fun begin(id: String) = adjust(id, +1)

    /** That request finished, however it ended. */
    fun end(id: String) = adjust(id, -1)

    fun alive(): List<Peer> {
        val now = clock()
        return peers.get().values.filter { now - it.seenAtMillis <= ttlMillis }.sortedBy { it.status.id }
    }

    private fun adjust(id: String, by: Int) {
        peers.updateAndGet { map ->
            val peer = map[id] ?: return@updateAndGet map
            map + (id to peer.copy(inflight = (peer.inflight + by).coerceAtLeast(0)))
        }
    }
}
