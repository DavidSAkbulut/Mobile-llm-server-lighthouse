package io.github.davidsakbulut.lighthouse.server.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

/**
 * Wikipedia's search API: free, no key, and meant for programs. Searches the phone's language
 * first, then English. Used when DuckDuckGo turns the phone away.
 */
class WikipediaSearch(
    private val language: () -> String = { Locale.getDefault().language },
    private val host: (lang: String) -> String = { "https://$it.wikipedia.org" },
) : WebSearch {

    override fun isEnabled(): Boolean = true

    override suspend fun search(query: String, count: Int): List<SearchResult> = withContext(Dispatchers.IO) {
        val langs = listOf(language().lowercase().takeIf { it.matches(Regex("[a-z]{2,3}")) } ?: "en", "en").distinct()
        for (lang in langs) {
            val results = fetch(lang, query, count)
            if (results.isNotEmpty()) return@withContext results
        }
        emptyList()
    }

    private fun fetch(lang: String, query: String, count: Int): List<SearchResult> {
        val base = host(lang)
        val url = "$base/w/rest.php/v1/search/page?q=${URLEncoder.encode(query, "UTF-8")}&limit=$count"
        val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            // Wikimedia asks programs to say who they are.
            setRequestProperty("User-Agent", "LLM-Mobile-Lighthouse/1.4 (local LLM server; https://github.com/DavidSAkbulut/Mobile-llm-server-lighthouse)")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = try {
                conn.responseCode
            } catch (e: java.io.IOException) {
                throw SearchException("Could not reach Wikipedia: ${e.message ?: "no network"}.")
            }
            if (code != 200) throw SearchException("Wikipedia search failed (HTTP $code).")
            return parseWikipedia(conn.inputStream.bufferedReader().use { it.readText() }, base, count)
        } finally {
            conn.disconnect()
        }
    }
}

/** Reads `{"pages":[{"key","title","excerpt","description"}]}` from the Wikipedia REST search. */
fun parseWikipedia(body: String, base: String, count: Int): List<SearchResult> {
    val pages = (Json.parseToJsonElement(body) as? JsonObject)?.get("pages") as? JsonArray ?: return emptyList()
    return pages.take(count).mapNotNull { item ->
        val o = item as? JsonObject ?: return@mapNotNull null
        val key = o["key"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        val title = o["title"]?.jsonPrimitive?.contentOrNull ?: key
        val parts = listOfNotNull(
            o["description"]?.jsonPrimitive?.contentOrNull,
            o["excerpt"]?.jsonPrimitive?.contentOrNull,
        )
        SearchResult(
            title = "$title - Wikipedia",
            url = "$base/wiki/${URLEncoder.encode(key, "UTF-8").replace("+", "_")}",
            snippet = cleanSnippet(parts.joinToString(" · ")),
        )
    }
}

private fun cleanSnippet(s: String) = s.replace(Regex("<[^>]+>"), "")
    .replace("&#039;", "'").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
    .replace(Regex("\\s+"), " ").trim().take(700)

/** Asks [primary]; when it fails or finds nothing, asks [fallback]. */
class FallbackSearch(private val primary: WebSearch, private val fallback: WebSearch) : WebSearch {
    override fun isEnabled(): Boolean = primary.isEnabled()

    override suspend fun search(query: String, count: Int): List<SearchResult> {
        if (!isEnabled()) throw SearchException("Web search is turned off in the app (Server tab).")
        var primaryError: SearchException? = null
        try {
            primary.search(query, count).takeIf { it.isNotEmpty() }?.let { return it }
        } catch (e: SearchException) {
            primaryError = e
        }
        return try {
            fallback.search(query, count)
        } catch (e: SearchException) {
            throw primaryError ?: e
        }
    }
}
