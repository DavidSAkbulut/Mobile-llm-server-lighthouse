package io.github.davidsakbulut.lighthouse.server.mesh

/**
 * Picks the node for one request. A request stays here unless a peer that holds the model is
 * strictly less busy: sending it over Wi-Fi costs time, so a tie is not worth it.
 */
object MeshRouter {
    /** Asks for any model in the mesh: `model: "mesh"`. */
    const val ANY_MODEL = "mesh"
    private val anyModelNames = setOf(ANY_MODEL, "auto")

    fun isAnyModel(model: String) = model in anyModelNames

    /** [exclude] holds peers that already failed this request. */
    fun choose(model: String, local: NodeStatus, peers: List<Peer>, exclude: Set<String> = emptySet()): MeshRoute {
        val any = isAnyModel(model)
        fun pick(models: List<String>): String? = if (any) models.firstOrNull() else model.takeIf { it in models }

        val localModel = pick(local.models)
        val best = peers
            .filter { it.status.id !in exclude }
            .mapNotNull { peer -> pick(peer.status.models)?.let { peer to it } }
            .minWithOrNull(compareBy<Pair<Peer, String>> { it.first.load }.thenBy { it.first.status.id })

        return when {
            localModel != null && (best == null || local.load <= best.first.load) -> MeshRoute.Local(localModel)
            best != null -> MeshRoute.Remote(best.first, best.second)
            else -> MeshRoute.NotFound
        }
    }
}
