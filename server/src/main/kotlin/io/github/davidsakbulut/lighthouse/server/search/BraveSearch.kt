package io.github.davidsakbulut.lighthouse.server.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

@Serializable
data class SearchResult(val title: String, val url: String, val snippet: String)

/** Thrown with a message the user can act on (bad key, rate limit, no network). */
class SearchException(message: String) : Exception(message)

/** Web search for the WebGUI's "Web" option. Implementations run on the phone, never in the browser. */
interface WebSearch {
    /** False until a key is set; the WebGUI then explains where to add one. */
    fun isConfigured(): Boolean
    suspend fun search(query: String, count: Int = 5): List<SearchResult>
}

/**
 * Brave Search API (https://brave.com/search/api/). The key is read on every call, so it can be
 * changed in the app while the server runs. Uses HttpURLConnection: java.net.http is not on Android.
 */
class BraveSearch(
    private val apiKey: () -> String?,
    private val endpoint: String = "https://api.search.brave.com/res/v1/web/search",
) : WebSearch {

    override fun isConfigured(): Boolean = !apiKey().isNullOrBlank()

    override suspend fun search(query: String, count: Int): List<SearchResult> = withContext(Dispatchers.IO) {
        val key = apiKey()?.takeIf { it.isNotBlank() } ?: throw SearchException("No Brave Search API key is set on the phone.")
        val url = "$endpoint?q=${URLEncoder.encode(query, "UTF-8")}&count=$count&text_decorations=false&extra_snippets=true"
        val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("X-Subscription-Token", key)
        }
        try {
            val code = try {
                conn.responseCode
            } catch (e: java.io.IOException) {
                throw SearchException("Could not reach Brave Search: ${e.message ?: "no network"}.")
            }
            when (code) {
                200 -> parse(conn.inputStream.bufferedReader().use { it.readText() }, count)
                401, 403, 422 -> throw SearchException("Brave Search refused the API key (HTTP $code). Check the key in the app.")
                429 -> throw SearchException("Brave Search rate limit or monthly quota reached (HTTP 429). Try again later.")
                else -> throw SearchException("Brave Search failed (HTTP $code).")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(body: String, count: Int): List<SearchResult> {
        val results = (Json.parseToJsonElement(body).jsonObject["web"] as? JsonObject)?.get("results") as? JsonArray
            ?: return emptyList()
        return results.take(count).mapNotNull { item ->
            val o = item.jsonObject
            val title = o["title"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val link = o["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val parts = buildList {
                o["description"]?.jsonPrimitive?.contentOrNull?.let(::add)
                (o["extra_snippets"] as? JsonArray)?.take(2)?.forEach { s -> s.jsonPrimitive.contentOrNull?.let(::add) }
            }
            SearchResult(clean(title), link, parts.joinToString(" ") { clean(it) }.take(700))
        }
    }

    // Brave may still send <strong> and HTML entities in snippets.
    private fun clean(s: String) = s.replace(Regex("<[^>]+>"), "")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .trim()
}
