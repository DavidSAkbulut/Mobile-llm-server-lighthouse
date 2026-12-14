package io.github.davidsakbulut.lighthouse.service

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the WebGUI's "Web" option may search the internet (DuckDuckGo, no key). On by default;
 * read on every search, so turning it off applies at once.
 */
class WebSearchSettings(context: Context) {
    private val prefs = context.getSharedPreferences("server", Context.MODE_PRIVATE).also {
        // v1.3.0 stored a Brave Search key; it is no longer used, so it does not stay on the phone.
        if (it.contains(OLD_BRAVE_KEY)) it.edit().remove(OLD_BRAVE_KEY).apply()
    }
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun current(): Boolean = _enabled.value

    fun set(value: Boolean) {
        prefs.edit().putBoolean(KEY, value).apply()
        _enabled.value = value
    }

    private companion object {
        const val KEY = "web_search_enabled"
        const val OLD_BRAVE_KEY = "brave_search_key"
    }
}
