package io.github.davidsakbulut.lighthouse.server.mesh

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class MeshRouterTest {

    private fun node(id: String, vararg models: String, queue: Int = 0, active: Int = 0) =
        NodeStatus(id = id, name = id, models = models.toList(), queue = queue, active = active)

    private fun peer(status: NodeStatus, inflight: Int = 0) =
        Peer(baseUrl = "http://${status.id}:8080", status = status, seenAtMillis = 0, inflight = inflight)

    @Test
    fun an_idle_local_node_with_the_model_serves_it_itself() {
        val route = MeshRouter.choose("m", node("me", "m"), listOf(peer(node("p", "m"))))
        assertEquals(MeshRoute.Local("m"), route)
    }

    @Test
    fun a_busy_local_node_hands_the_request_to_an_idle_peer() {
        val route = MeshRouter.choose("m", node("me", "m", active = 1), listOf(peer(node("p", "m"))))
        assertIs<MeshRoute.Remote>(route)
        assertEquals("p", route.peer.status.id)
        assertEquals("m", route.model)
    }

    @Test
    fun equal_load_stays_local() {
        val route = MeshRouter.choose("m", node("me", "m", active = 1), listOf(peer(node("p", "m", active = 1))))
        assertEquals(MeshRoute.Local("m"), route)
    }

    @Test
    fun requests_already_sent_to_a_peer_count_as_its_load() {
        val busyByUs = peer(node("p", "m"), inflight = 2)
        val route = MeshRouter.choose("m", node("me", "m", active = 1), listOf(busyByUs))
        assertEquals(MeshRoute.Local("m"), route)
    }

    @Test
    fun a_model_only_a_peer_has_goes_to_that_peer() {
        val route = MeshRouter.choose("big", node("me", "small"), listOf(peer(node("p", "small")), peer(node("q", "big", queue = 3))))
        assertIs<MeshRoute.Remote>(route)
        assertEquals("q", route.peer.status.id)
    }

    @Test
    fun a_model_nobody_has_is_not_found() {
        assertEquals(MeshRoute.NotFound, MeshRouter.choose("x", node("me", "m"), listOf(peer(node("p", "n")))))
    }

    @Test
    fun the_least_loaded_peer_wins() {
        val peers = listOf(peer(node("a", "m", queue = 2)), peer(node("b", "m", active = 1)), peer(node("c", "m", queue = 1, active = 1)))
        val route = MeshRouter.choose("m", node("me", "m", queue = 4, active = 1), peers)
        assertIs<MeshRoute.Remote>(route)
        assertEquals("b", route.peer.status.id)
    }

    @Test
    fun the_mesh_model_picks_any_node_and_names_its_model() {
        val route = MeshRouter.choose(MeshRouter.ANY_MODEL, node("me", "m", active = 1), listOf(peer(node("p", "n"))))
        assertIs<MeshRoute.Remote>(route)
        assertEquals("n", route.model)
        assertEquals(MeshRoute.Local("m"), MeshRouter.choose("auto", node("me", "m"), emptyList()))
    }

    @Test
    fun the_mesh_model_with_no_model_anywhere_is_not_found() {
        assertEquals(MeshRoute.NotFound, MeshRouter.choose(MeshRouter.ANY_MODEL, node("me"), listOf(peer(node("p")))))
    }
}
