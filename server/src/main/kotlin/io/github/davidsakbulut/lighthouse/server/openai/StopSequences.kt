package io.github.davidsakbulut.lighthouse.server.openai

import io.github.davidsakbulut.lighthouse.inference.GenerationEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile

/**
 * Cuts streamed text at the first stop sequence. Text that could be the start of a stop sequence
 * is held back until the next piece shows whether it is one, so a stop split across tokens never
 * leaks to the client.
 */
class StopSequenceFilter(stops: List<String>) {
    private val stops = stops.filter { it.isNotEmpty() }
    private val buffer = StringBuilder()

    var stopped: Boolean = false
        private set

    /** Text that is safe to send now. Empty once stopped. */
    fun feed(text: String): String {
        if (stopped) return ""
        buffer.append(text)
        val hit = stops.mapNotNull { s -> buffer.indexOf(s).takeIf { it >= 0 } }.minOrNull()
        if (hit != null) {
            stopped = true
            val out = buffer.substring(0, hit)
            buffer.clear()
            return out
        }
        val keep = heldBack()
        val out = buffer.substring(0, buffer.length - keep)
        buffer.delete(0, buffer.length - keep)
        return out
    }

    /** What is still held back when generation ends without a stop. */
    fun flush(): String = buffer.toString().also { buffer.clear() }

    /** Length of the longest buffer suffix that is a proper prefix of a stop sequence. */
    private fun heldBack(): Int {
        val longest = (stops.maxOfOrNull { it.length } ?: 1) - 1
        for (k in minOf(longest, buffer.length) downTo 1) {
            val tail = buffer.substring(buffer.length - k)
            if (stops.any { it.startsWith(tail) }) return k
        }
        return 0
    }
}

/**
 * Applies OpenAI `stop` to an engine stream. On a stop, [onStop] asks the engine to end early and
 * the rest of its output is dropped; its Completed event still arrives with the real token counts
 * and is passed on with finish_reason "stop".
 */
fun Flow<GenerationEvent>.stopAt(stops: List<String>, onStop: suspend () -> Unit = {}): Flow<GenerationEvent> {
    if (stops.none { it.isNotEmpty() }) return this
    val upstream = this
    return flow { emitAll(upstream.cutAt(StopSequenceFilter(stops), onStop)) }
}

private fun Flow<GenerationEvent>.cutAt(filter: StopSequenceFilter, onStop: suspend () -> Unit): Flow<GenerationEvent> =
    transformWhile { event ->
        when {
            filter.stopped -> when (event) {
                // After the stop only the end matters; an error from the cancelled engine is not one.
                is GenerationEvent.Completed -> { emit(event.copy(finishReason = "stop")); false }
                is GenerationEvent.Failed -> { emit(GenerationEvent.Completed(usage = null, finishReason = "stop")); false }
                else -> true
            }
            event is GenerationEvent.Token -> {
                val text = filter.feed(event.text)
                if (text.isNotEmpty()) emit(GenerationEvent.Token(text))
                if (filter.stopped) onStop()
                true
            }
            event is GenerationEvent.Completed || event is GenerationEvent.Failed -> {
                val rest = filter.flush()
                if (rest.isNotEmpty()) emit(GenerationEvent.Token(rest))
                emit(event)
                true
            }
            else -> {
                emit(event)
                true
            }
        }
    }
