package io.github.davidsakbulut.lighthouse.feature.server

data class ServerUiState(
    val status: Status = Status.Stopped,
    /** e.g. "http://lighthouse.local:8080" — null until mDNS has published the name. */
    val hostnameUrl: String? = null,
    /** e.g. "http://192.168.1.23:8080", best candidate first. Empty when not on a network. */
    val ipUrls: List<String> = emptyList(),
    /** The port the server listens on (or will, after the next start). */
    val port: Int = 8080,
    val installedModels: Int = 0,
    val loadedModel: String? = null,
    val error: String? = null,
    /** Required by /v1 and /admin when set; null means the API is open to the network. */
    val apiKey: String? = null,
    /** Lets the WebGUI search the web through DuckDuckGo (no key needed). */
    val webSearch: Boolean = true,
) {
    enum class Status { Stopped, Starting, Running }

    val localUrl: String get() = "http://127.0.0.1:$port"

    /** What another device should open: the IP works in every browser, Android included. */
    val shareUrl: String? get() = ipUrls.firstOrNull() ?: hostnameUrl
}
