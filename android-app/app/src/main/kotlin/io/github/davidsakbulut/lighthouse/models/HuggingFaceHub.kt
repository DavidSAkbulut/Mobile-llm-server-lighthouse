package io.github.davidsakbulut.lighthouse.models

import io.github.davidsakbulut.lighthouse.feature.models.HubFile
import io.github.davidsakbulut.lighthouse.feature.models.HubRepo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** A repository's GGUF files, or why they cannot be downloaded without an account. */
data class HubRepoFiles(val files: List<HubFile>, val gated: Boolean)

/**
 * Finds GGUF models on Hugging Face through its public API. No account or key: gated
 * repositories are reported as such, since the app downloads without signing in.
 */
class HuggingFaceHub(private val http: OkHttpClient, private val baseUrl: String = BASE_URL) {

    /** The most downloaded GGUF repositories matching [query]. Blocking; call off the main thread. */
    fun search(query: String): List<HubRepo> {
        val url = "$baseUrl/api/models".toHttpUrl().newBuilder()
            .addQueryParameter("search", query.trim())
            .addQueryParameter("filter", "gguf")
            .addQueryParameter("sort", "downloads")
            .addQueryParameter("direction", "-1")
            .addQueryParameter("limit", SEARCH_LIMIT.toString())
            .build()
        return parseSearch(get(url.toString()))
    }

    /** The single-file GGUF models in [repo], smallest first. [ramBytes] marks files too big to run. */
    fun files(repo: String, ramBytes: Long): HubRepoFiles {
        require(REPO.matches(repo)) { "Not a Hugging Face repository name: $repo" }
        return parseFiles(get("$baseUrl/api/models/$repo?blobs=true"), ramBytes)
    }

    private fun get(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", "LLM-Mobile-Lighthouse").build()
        http.newCall(request).execute().use { response ->
            if (response.code == 404) error("Not found on Hugging Face")
            if (!response.isSuccessful) error("Hugging Face answered HTTP ${response.code}")
            return response.body?.string() ?: error("Empty answer from Hugging Face")
        }
    }

    companion object {
        const val BASE_URL = "https://huggingface.co"
        const val SEARCH_LIMIT = 30

        /** "owner/name" with Hugging Face's allowed characters; never a path elsewhere. */
        val REPO = Regex("""[A-Za-z0-9][A-Za-z0-9_.-]{0,95}/[A-Za-z0-9][A-Za-z0-9_.-]{0,95}""")

        /** Quantization in a file name, e.g. Q4_K_M, IQ3_XS, Q8_0, F16, BF16. */
        private val QUANT = Regex("""(?i)(?<![A-Za-z0-9])(I?Q\d(?:_[A-Z0-9]+)*|BF16|F16|F32)(?![A-Za-z0-9])""")

        /** Parts of a split model ("-00001-of-00003.gguf") need all parts; the app loads one file. */
        private val SPLIT = Regex("""-\d{5}-of-\d{5}\.gguf$""", RegexOption.IGNORE_CASE)

        /** A model needs its file in RAM plus room for the context and Android itself. */
        private const val RAM_SHARE = 0.6

        private val json = Json { ignoreUnknownKeys = true }

        fun parseSearch(body: String): List<HubRepo> =
            json.parseToJsonElement(body).jsonArray.mapNotNull { element ->
                val o = element as? JsonObject ?: return@mapNotNull null
                val id = o.string("id") ?: o.string("modelId") ?: return@mapNotNull null
                if (o.bool("private") == true || o.bool("disabled") == true) return@mapNotNull null
                HubRepo(
                    id = id,
                    downloads = o.long("downloads") ?: 0,
                    likes = o.long("likes") ?: 0,
                    license = o.tags().firstOrNull { it.startsWith("license:") }?.removePrefix("license:"),
                )
            }

        fun parseFiles(body: String, ramBytes: Long): HubRepoFiles {
            val o = json.parseToJsonElement(body).jsonObject
            // "gated" is false, or "auto"/"manual" when the files need an accepted licence and a login.
            val gated = when (val g = o["gated"]) {
                null -> false
                is JsonPrimitive -> g.booleanOrNull ?: (g.contentOrNull != null)
                else -> true
            }
            val siblings = (o["siblings"] as? JsonArray).orEmpty()
            val files = siblings.mapNotNull { s ->
                val so = s as? JsonObject ?: return@mapNotNull null
                val path = so.string("rfilename") ?: return@mapNotNull null
                val name = path.substringAfterLast('/')
                if (!name.endsWith(".gguf", ignoreCase = true)) return@mapNotNull null
                // Vision projectors and split parts are not models this app can load on their own.
                if (name.contains("mmproj", ignoreCase = true) || SPLIT.containsMatchIn(name)) return@mapNotNull null
                val size = so.long("size") ?: (so["lfs"] as? JsonObject)?.long("size") ?: -1
                HubFile(
                    path = path,
                    sizeBytes = size,
                    quant = QUANT.find(name.removeSuffix(".gguf"))?.value?.uppercase(),
                    tooBig = ramBytes > 0 && size > ramBytes * RAM_SHARE,
                )
            }.sortedBy { if (it.sizeBytes > 0) it.sizeBytes else Long.MAX_VALUE }
            return HubRepoFiles(files, gated)
        }

        /** The download link of [path] in [repo], each path segment escaped. */
        fun fileUrl(repo: String, path: String, baseUrl: String = BASE_URL): String {
            val builder = "$baseUrl/$repo/resolve/main".toHttpUrl().newBuilder()
            path.split('/').forEach { builder.addPathSegment(it) }
            return builder.build().toString()
        }

        private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
        private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
        private fun JsonObject.tags(): List<String> =
            (this["tags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    }
}
