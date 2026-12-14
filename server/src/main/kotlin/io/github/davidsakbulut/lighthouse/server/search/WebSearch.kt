package io.github.davidsakbulut.lighthouse.server.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

@Serializable
data class SearchResult(val title: String, val url: String, val snippet: String)

/** Thrown with a message the user can act on (no network, search blocked). */
class SearchException(message: String) : Exception(message)

/** Web search for the WebGUI's "Web" option. Implementations run on the phone, never in the browser. */
interface WebSearch {
    /** False when the user turned web search off in the app. */
    fun isEnabled(): Boolean
    suspend fun search(query: String, count: Int = 5): List<SearchResult>
}

/**
 * DuckDuckGo's HTML results page: free, no account and no key. The phone sends the query and
 * reads the result links; browsers cannot do this themselves (CORS). When the main page turns the
 * phone away (HTTP 202 after quick searches), the lighter "lite" page is tried. Uses
 * HttpURLConnection because java.net.http is not on Android.
 */
class DuckDuckGoSearch(
    private val enabled: () -> Boolean = { true },
    private val endpoint: String = "https://html.duckduckgo.com/html/",
    private val liteEndpoint: String = "https://lite.duckduckgo.com/lite/",
) : WebSearch {

    override fun isEnabled(): Boolean = enabled()

    override suspend fun search(query: String, count: Int): List<SearchResult> = withContext(Dispatchers.IO) {
        if (!enabled()) throw SearchException("Web search is turned off in the app (Server tab).")
        val first = runCatching { fetch(endpoint, query)?.let { parseDuckDuckGoHtml(it, count) } }
        first.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
        val lite = runCatching { fetch(liteEndpoint, query)?.let { parseDuckDuckGoLite(it, count) } }
        lite.getOrNull()?.let { return@withContext it }
        // Both refused or failed: report the first reason (no network beats "busy").
        val reason = listOf(first.exceptionOrNull(), lite.exceptionOrNull()).firstOrNull { it is SearchException }
        throw reason ?: SearchException("DuckDuckGo is not answering searches from this phone right now. Try again in a minute.")
    }

    /** The page's HTML, or null when DuckDuckGo turned the request away. */
    private fun fetch(url: String, query: String): String? {
        val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "text/html")
        }
        try {
            val code = try {
                conn.outputStream.use { it.write("q=${URLEncoder.encode(query, "UTF-8")}&kl=wt-wt".toByteArray()) }
                conn.responseCode
            } catch (e: java.io.IOException) {
                throw SearchException("Could not reach DuckDuckGo: ${e.message ?: "no network"}.")
            }
            if (code != 200) return null
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            return html.takeUnless { it.contains("anomaly-modal", ignoreCase = true) }
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
    }
}

private val RESULT_LINK = Regex("""<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
private val RESULT_SNIPPET = Regex("""<a[^>]*class="result__snippet"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
private val RESULT_START = Regex("""<div class="result results_links""")

/** Reads title, link and snippet of each organic result; ads and redirect wrappers are handled. */
fun parseDuckDuckGoHtml(html: String, count: Int): List<SearchResult> {
    val starts = RESULT_START.findAll(html).map { it.range.first }.toList()
    val blocks = starts.mapIndexed { i, start -> html.substring(start, starts.getOrElse(i + 1) { html.length }) }
    return blocks.asSequence()
        .filterNot { it.contains("result--ad") }
        .mapNotNull { block ->
            val link = RESULT_LINK.find(block) ?: return@mapNotNull null
            val url = resolveLink(decodeEntities(link.groupValues[1])) ?: return@mapNotNull null
            val snippet = RESULT_SNIPPET.find(block)?.groupValues?.get(1).orEmpty()
            SearchResult(cleanHtml(link.groupValues[2]), url, cleanHtml(snippet).take(700))
        }
        .distinctBy { it.url }
        .take(count)
        .toList()
}

private val LITE_LINK = Regex("""<a[^>]*href="([^"]+)"[^>]*class='result-link'[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
private val LITE_SNIPPET = Regex("""<td class='result-snippet'>(.*?)</td>""", RegexOption.DOT_MATCHES_ALL)

/** The same for lite.duckduckgo.com, where each result is a table row with a link and a snippet row. */
fun parseDuckDuckGoLite(html: String, count: Int): List<SearchResult> {
    val links = LITE_LINK.findAll(html).toList()
    return links.mapIndexedNotNull { i, link ->
        val url = resolveLink(decodeEntities(link.groupValues[1])) ?: return@mapIndexedNotNull null
        val blockEnd = links.getOrNull(i + 1)?.range?.first ?: html.length
        val snippet = LITE_SNIPPET.find(html.substring(link.range.last, blockEnd))?.groupValues?.get(1).orEmpty()
        SearchResult(cleanHtml(link.groupValues[2]), url, cleanHtml(snippet).take(700))
    }.distinctBy { it.url }.take(count)
}

/** Unwraps DuckDuckGo's "//duckduckgo.com/l/?uddg=<url>" redirects; drops ad links. */
private fun resolveLink(href: String): String? {
    val absolute = if (href.startsWith("//")) "https:$href" else href
    if (absolute.contains("duckduckgo.com/y.js")) return null
    val wrapped = Regex("""[?&]uddg=([^&]+)""").find(absolute)?.groupValues?.get(1)
    val target = if (wrapped == null) absolute else runCatching { URLDecoder.decode(wrapped, "UTF-8") }.getOrNull() ?: return null
    return target.takeIf { it.startsWith("http://") || it.startsWith("https://") }
}

private fun cleanHtml(s: String) = decodeEntities(s.replace(Regex("<[^>]+>"), "")).replace(Regex("\\s+"), " ").trim()

private fun decodeEntities(s: String) = s
    .replace(Regex("&#x([0-9a-fA-F]+);")) { m -> m.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value }
    .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
    .replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
    .replace("&amp;", "&")
