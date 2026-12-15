package io.github.davidsakbulut.lighthouse.server.mesh

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PeerDirectoryTest {

    private var now = 1_000L
    private val directory = PeerDirectory(ttlMillis = 5_000, clock = { now })

    private fun status(id: String, vararg models: String) = NodeStatus(id, id, models.toList(), 0, 0)

    @Test
    fun a_reported_peer_is_alive_until_it_goes_quiet() {
        directory.report("http://a:8080", status("a", "m"))
        assertEquals(listOf("a"), directory.alive().map { it.status.id })
        now += 5_001
        assertTrue(directory.alive().isEmpty())
    }

    @Test
    fun a_new_report_replaces_the_old_one_and_moves_the_address() {
        directory.report("http://a:8080", status("a", "m"))
        directory.report("http://10.0.0.9:8080", status("a", "n"))
        val peer = directory.alive().single()
        assertEquals("http://10.0.0.9:8080", peer.baseUrl)
        assertEquals(listOf("n"), peer.status.models)
    }

    @Test
    fun a_peer_marked_down_is_dropped_at_once() {
        directory.report("http://a:8080", status("a", "m"))
        directory.markDown("a")
        assertTrue(directory.alive().isEmpty())
    }

    @Test
    fun in_flight_requests_are_counted_and_released() {
        directory.report("http://a:8080", status("a", "m"))
        directory.begin("a")
        directory.begin("a")
        assertEquals(2, directory.alive().single().inflight)
        directory.end("a")
        assertEquals(1, directory.alive().single().inflight)
    }

    @Test
    fun a_fresh_report_keeps_the_in_flight_count() {
        directory.report("http://a:8080", status("a", "m"))
        directory.begin("a")
        directory.report("http://a:8080", status("a", "m"))
        assertEquals(1, directory.alive().single().inflight)
    }

    @Test
    fun the_node_itself_is_never_listed() {
        val own = PeerDirectory(ttlMillis = 5_000, ownId = "me", clock = { now })
        own.report("http://me:8080", status("me", "m"))
        assertTrue(own.alive().isEmpty())
    }
}
