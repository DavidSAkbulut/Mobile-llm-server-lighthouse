package io.github.davidsakbulut.lighthouse.server.openai

import io.github.davidsakbulut.lighthouse.inference.GenerationEvent
import io.github.davidsakbulut.lighthouse.inference.TokenUsage
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StopSequencesTest {

    private fun run(stops: List<String>, vararg pieces: String): Pair<String, Boolean> {
        val f = StopSequenceFilter(stops)
        val out = StringBuilder()
        for (p in pieces) {
            out.append(f.feed(p))
            if (f.stopped) break
        }
        if (!f.stopped) out.append(f.flush())
        return out.toString() to f.stopped
    }

    @Test
    fun `cuts at a stop inside one piece`() {
        assertEquals("Hello" to true, run(listOf("\n\n"), "Hello\n\nWorld"))
    }

    @Test
    fun `cuts at a stop split across pieces`() {
        assertEquals("a = 1" to true, run(listOf("###"), "a = 1#", "#", "# next"))
    }

    @Test
    fun `releases held text that turned out not to be a stop`() {
        assertEquals("x ## y" to false, run(listOf("###"), "x #", "# y"))
    }

    @Test
    fun `earliest of several stops wins`() {
        assertEquals("one " to true, run(listOf("END", "two"), "one two END"))
    }

    @Test
    fun `no stops passes everything`() {
        assertEquals("abc" to false, run(emptyList(), "a", "b", "c"))
    }

    @Test
    fun `holds back nothing that cannot start a stop`() {
        val f = StopSequenceFilter(listOf("STOP"))
        assertEquals("hello ", f.feed("hello "))
        assertEquals("", f.feed("ST"))
        assertEquals("STAR", f.feed("AR"))
    }

    @Test
    fun `stopAt cancels once, drops the rest and keeps the engine's usage`() = runBlocking {
        var stops = 0
        val upstream = flow {
            for (t in listOf("Hi", " there", "\nUser:", " more", " text")) emit(GenerationEvent.Token(t))
            emit(GenerationEvent.Completed(TokenUsage(1, 5, 6)))
        }
        val events = upstream.stopAt(listOf("\nUser:")) { stops++ }.toList()
        val text = events.filterIsInstance<GenerationEvent.Token>().joinToString("") { it.text }
        assertEquals("Hi there", text)
        assertEquals(GenerationEvent.Completed(TokenUsage(1, 5, 6), finishReason = "stop"), events.last())
        assertEquals(1, stops)
    }

    @Test
    fun `an engine error after the stop still ends as stop`() = runBlocking {
        val upstream = flow {
            emit(GenerationEvent.Token("done.END"))
            emit(GenerationEvent.Failed("engine_error", "cancelled"))
        }
        val events = upstream.stopAt(listOf("END")).toList()
        assertEquals(listOf(GenerationEvent.Token("done."), GenerationEvent.Completed(null, "stop")), events)
    }

    @Test
    fun `stopAt flushes held text when generation ends`() = runBlocking {
        val upstream = flow {
            emit(GenerationEvent.Token("value #"))
            emit(GenerationEvent.Completed(TokenUsage(1, 1, 2)))
        }
        val events = upstream.stopAt(listOf("###")).toList()
        assertEquals(listOf(GenerationEvent.Token("value "), GenerationEvent.Token("#"), GenerationEvent.Completed(TokenUsage(1, 1, 2))), events)
        assertTrue(events.last() is GenerationEvent.Completed)
        assertFalse(events.any { it is GenerationEvent.Failed })
    }
}
