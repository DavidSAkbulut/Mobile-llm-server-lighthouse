package io.github.davidsakbulut.lighthouse.models

import java.io.File

/**
 * Which installed models may serve as a draft for [main] (speculative decoding), best first.
 *
 * A draft pays off only when it is several times faster than the main model: measured on a
 * Snapdragon 7s Gen 2, Qwen2.5 0.5B made Qwen2.5 1.5B (2.5x its size) 9% slower and Qwen2.5 3B
 * (4.7x) 13% faster. On the CPU speed follows the bytes read per token, so the draft's file
 * must be at most a quarter of the main model's; the smallest comes first. Both must fit in memory together (llama.cpp maps the
 * weights; above ~60% of RAM the system kills the app). Whether a candidate is of the same
 * family is checked natively, from its vocabulary.
 */
internal fun draftCandidates(main: File, installed: List<File>, ramBytes: Long): List<File> =
    installed
        .filter { it != main && it.length() * MIN_SIZE_RATIO <= main.length() }
        .filter { main.length() + it.length() <= ramBytes * MAX_RAM_SHARE }
        .sortedBy { it.length() }

internal const val MAX_RAM_SHARE = 0.6
private const val MIN_SIZE_RATIO = 4
