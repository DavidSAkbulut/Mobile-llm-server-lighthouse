package io.github.davidsakbulut.lighthouse.server.search

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private class Fixed(val results: List<SearchResult>? = null, val error: String? = null, val on: Boolean = true) : WebSearch {
    var calls = 0
    override fun isEnabled() = on
    override suspend fun search(query: String, count: Int): List<SearchResult> {
        calls++
        error?.let { throw SearchException(it) }
        return results.orEmpty()
    }
}

class FallbackSearchTest {
    private val hit = SearchResult("t", "https://x", "s")
    private val other = SearchResult("w", "https://w", "wiki")

    @Test
    fun `uses the primary when it has results`() = runBlocking {
        val fallback = Fixed(listOf(other))
        assertEquals(listOf(hit), FallbackSearch(Fixed(listOf(hit)), fallback).search("q", 5))
        assertEquals(0, fallback.calls)
    }

    @Test
    fun `falls back when the primary fails or finds nothing`() = runBlocking {
        assertEquals(listOf(other), FallbackSearch(Fixed(error = "busy"), Fixed(listOf(other))).search("q", 5))
        assertEquals(listOf(other), FallbackSearch(Fixed(emptyList()), Fixed(listOf(other))).search("q", 5))
    }

    @Test
    fun `reports the primary's error when both fail`() = runBlocking {
        val e = assertFailsWith<SearchException> { FallbackSearch(Fixed(error = "busy"), Fixed(error = "down")).search("q", 5) }
        assertEquals("busy", e.message)
    }

    @Test
    fun `turned off means no search at all`() = runBlocking {
        val fallback = Fixed(listOf(other))
        assertFailsWith<SearchException> { FallbackSearch(Fixed(listOf(hit), on = false), fallback).search("q", 5) }
        assertEquals(0, fallback.calls)
    }

    @Test
    fun `parses wikipedia results into links and plain snippets`() {
        val body = """{"pages":[{"id":1,"key":"Darmstadt","title":"Darmstadt","excerpt":"<span class=\"searchmatch\">Darmstadt</span> &amp; Hessen","description":"Stadt in Hessen"},
            {"id":2,"key":"TU_Darmstadt","title":"TU Darmstadt","excerpt":"Uni"}]}"""
        assertEquals(
            listOf(
                SearchResult("Darmstadt - Wikipedia", "https://tr.wikipedia.org/wiki/Darmstadt", "Stadt in Hessen · Darmstadt & Hessen"),
                SearchResult("TU Darmstadt - Wikipedia", "https://tr.wikipedia.org/wiki/TU_Darmstadt", "Uni"),
            ),
            parseWikipedia(body, "https://tr.wikipedia.org", 5),
        )
    }
}
