package io.github.davidsakbulut.lighthouse.server.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DuckDuckGoParseTest {

    private fun result(href: String, title: String, snippet: String, extraClass: String = "") = """
        <div class="result results_links results_links_deep web-result $extraClass">
          <div class="links_main links_deep result__body">
            <h2 class="result__title">
              <a rel="nofollow" class="result__a" href="$href">$title</a>
            </h2>
            <a class="result__snippet" href="$href">$snippet</a>
          </div>
        </div>
    """.trimIndent()

    @Test
    fun `reads title link and snippet and strips markup`() {
        val html = "<html><body>" +
            result("https://example.org/a", "Example &amp; Co", "The <b>first</b> result&#x27;s text") +
            result("https://example.org/b", "Second", "More text") +
            "</body></html>"
        val results = parseDuckDuckGoHtml(html, 5)
        assertEquals(
            listOf(
                SearchResult("Example & Co", "https://example.org/a", "The first result's text"),
                SearchResult("Second", "https://example.org/b", "More text"),
            ),
            results,
        )
    }

    @Test
    fun `unwraps redirect links and skips ads`() {
        val html = result("//duckduckgo.com/y.js?ad_provider=x", "Ad", "Buy", extraClass = "result--ad") +
            result("//duckduckgo.com/l/?uddg=https%3A%2F%2Fkotlinlang.org%2Fdocs%2F&amp;rut=abc", "Kotlin", "Docs")
        val results = parseDuckDuckGoHtml(html, 5)
        assertEquals(listOf(SearchResult("Kotlin", "https://kotlinlang.org/docs/", "Docs")), results)
    }

    @Test
    fun `respects count and drops duplicates`() {
        val html = (1..4).joinToString("") { result("https://e.org/$it", "T$it", "S$it") } +
            result("https://e.org/1", "Again", "dup")
        assertEquals(listOf("https://e.org/1", "https://e.org/2"), parseDuckDuckGoHtml(html, 2).map { it.url })
        assertEquals(4, parseDuckDuckGoHtml(html, 10).size)
    }

    @Test
    fun `page without results gives an empty list`() {
        assertTrue(parseDuckDuckGoHtml("<html><body>No results.</body></html>", 5).isEmpty())
    }

    @Test
    fun `reads the lite page`() {
        fun row(href: String, title: String, snippet: String) = """
            <tr><td>1.&nbsp;</td><td>
              <a rel="nofollow" href="$href" class='result-link'>$title</a>
            </td></tr>
            <tr><td>&nbsp;</td>
              <td class='result-snippet'>
                <b>Darmstadt</b> weather &amp; more
              </td>
            </tr>
            <tr><td></td><td><span class='link-text'>x</span></td></tr>
        """.trimIndent().replace("<b>Darmstadt</b> weather &amp; more", snippet)
        val html = row("https://a.example/1", "First", "<b>Darmstadt</b> weather &amp; more") +
            row("//duckduckgo.com/y.js?ad=1", "Ad", "buy") +
            row("https://a.example/2", "Second", "two")
        assertEquals(
            listOf(
                SearchResult("First", "https://a.example/1", "Darmstadt weather & more"),
                SearchResult("Second", "https://a.example/2", "two"),
            ),
            parseDuckDuckGoLite(html, 5),
        )
    }
}
