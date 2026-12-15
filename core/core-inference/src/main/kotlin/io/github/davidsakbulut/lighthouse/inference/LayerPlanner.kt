package io.github.davidsakbulut.lighthouse.inference

/** A phone that lends layers: the local end of its tunnel and the RAM it has free. */
data class Lender(val name: String, val endpoint: String, val freeMb: Long)

/**
 * Shares a model's layers between this phone and phones that lend theirs. Each phone gets at
 * most what it can really use: its free RAM less the compute buffer and a margin, since Android
 * ends a process well before the RAM is gone. Big phones are used first; a small one only when
 * the model does not fit without it, as the slowest phone sets the pace for all.
 */
object LayerPlanner {
    /** The compute buffer and KV cache a phone keeps for its layers (micro-batch of 128). */
    const val RESERVE_MB = 250L

    /** What Android must still have free so it does not end the process. */
    const val MARGIN_MB = 450L

    /** A smaller share is not worth the extra network hop. */
    const val MIN_SHARE_MB = 150L

    /** Room for the output layer and rounding to whole layers. */
    private const val SLACK = 1.05

    fun budgetMb(freeMb: Long): Long = (freeMb - RESERVE_MB - MARGIN_MB).coerceAtLeast(0)

    /**
     * The split for a model of [modelMb], or null: when it fits here and [force] is off, or when
     * all phones together cannot hold it. [force] (measuring) splits even a model that fits.
     */
    fun plan(modelMb: Long, localFreeMb: Long, lenders: List<Lender>, force: Boolean = false): LayerSplit? {
        val need = modelMb * SLACK
        val local = budgetMb(localFreeMb)
        val usable = lenders.map { it to budgetMb(it.freeMb) }
            .filter { it.second >= MIN_SHARE_MB }
            .sortedByDescending { it.second }
        val chosen = mutableListOf<Pair<Lender, Long>>()
        var total = local.toDouble()
        for (candidate in usable) {
            if (total >= need && (chosen.isNotEmpty() || !force)) break
            chosen += candidate
            total += candidate.second
        }
        if (chosen.isEmpty() || total < need) return null
        // Every phone fills the same fraction of its room; the roomiest one goes last.
        val ordered = chosen.sortedBy { it.second }
        return LayerSplit(
            endpoints = ordered.map { it.first.endpoint },
            shares = ordered.map { (it.second / total).toFloat() },
        )
    }
}
