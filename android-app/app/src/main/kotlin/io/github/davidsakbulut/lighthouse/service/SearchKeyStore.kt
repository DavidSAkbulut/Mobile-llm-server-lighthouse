package io.github.davidsakbulut.lighthouse.service

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The Brave Search API key for the WebGUI's "Web" option. It stays on the phone: browsers never
 * see it, they ask the phone to search. Read on every search, so a change applies at once.
 */
class SearchKeyStore(context: Context) {
    private val prefs = context.getSharedPreferences("server", Context.MODE_PRIVATE)
    private val _key = MutableStateFlow(prefs.getString(KEY, null)?.takeIf { it.isNotBlank() })
    val key: StateFlow<String?> = _key.asStateFlow()

    fun current(): String? = _key.value

    /** Blank removes the key and turns web search off. */
    fun set(value: String) {
        val v = value.trim().takeIf { it.isNotEmpty() }
        prefs.edit().apply { if (v == null) remove(KEY) else putString(KEY, v) }.apply()
        _key.value = v
    }

    private companion object {
        const val KEY = "brave_search_key"
    }
}