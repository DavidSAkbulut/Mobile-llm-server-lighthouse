package io.github.davidsakbulut.lighthouse.service

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

/**
 * The optional API key for /v1 and /admin. The server reads [current] on every request, so a
 * change takes effect at once, without restarting it. Null means the API is open.
 */
class ApiKeyStore(context: Context) {
    private val prefs = context.getSharedPreferences("server", Context.MODE_PRIVATE)
    private val _key = MutableStateFlow(prefs.getString(KEY, null)?.takeIf { it.isNotBlank() })
    val key: StateFlow<String?> = _key.asStateFlow()

    fun current(): String? = _key.value

    /** Turning it on makes a new random key; turning it off forgets the key. */
    fun setEnabled(enabled: Boolean) {
        if (enabled == (_key.value != null)) return
        save(if (enabled) generate() else null)
    }

    /** Replaces the key; clients using the old one get 401 until they get the new one. */
    fun regenerate() = save(generate())

    private fun save(value: String?) {
        prefs.edit().apply { if (value == null) remove(KEY) else putString(KEY, value) }.apply()
        _key.value = value
    }

    private companion object {
        const val KEY = "api_key"
        const val ALPHABET = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val random = SecureRandom()

        /** "lh-" + 32 characters from a 57-letter alphabet without look-alikes: about 186 bits. */
        fun generate(): String = "lh-" + (1..32).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
    }
}
