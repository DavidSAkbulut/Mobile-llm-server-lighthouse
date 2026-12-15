package io.github.davidsakbulut.lighthouse.service

import android.content.Context
import io.github.davidsakbulut.lighthouse.feature.server.normalizeMeshKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

/**
 * Whether this phone is in a Wi-Fi mesh, and with which key. The node id is made once per
 * install so peers recognise the phone across restarts and address changes.
 */
class MeshSettings(context: Context) {
    data class State(
        val enabled: Boolean,
        val key: String,
        /** Lends this phone's CPU and RAM to other phones' split models. */
        val lend: Boolean = false,
        /** Splits a model too large for this phone across phones that lend layers. */
        val split: Boolean = false,
    )

    private val prefs = context.getSharedPreferences("mesh", Context.MODE_PRIVATE)

    val nodeId: String = prefs.getString(NODE_ID, null) ?: generate(12, LOWER).also {
        prefs.edit().putString(NODE_ID, it).apply()
    }

    private val _state = MutableStateFlow(
        State(
            enabled = prefs.getBoolean(ENABLED, false),
            key = prefs.getString(KEY, null)?.let(::normalizeMeshKey) ?: newKey(),
            lend = prefs.getBoolean(LEND, false),
            split = prefs.getBoolean(SPLIT, false),
        )
    )
    val state: StateFlow<State> = _state.asStateFlow()

    fun current(): State = _state.value

    fun setEnabled(enabled: Boolean) = save(_state.value.copy(enabled = enabled))

    fun setLend(lend: Boolean) = save(_state.value.copy(lend = lend))

    fun setSplit(split: Boolean) = save(_state.value.copy(split = split))

    /** For measuring only: split even models that fit (set with run-as, no switch in the app). */
    val splitAlways: Boolean get() = prefs.getBoolean(SPLIT_ALWAYS, false)

    /** Joins another phone's mesh; false when [typed] is not a key. */
    fun join(typed: String): Boolean {
        val key = normalizeMeshKey(typed) ?: return false
        save(_state.value.copy(enabled = true, key = key))
        return true
    }

    /** Leaves the current mesh for a new one with a fresh key. */
    fun renew() = save(_state.value.copy(key = newKey()))

    private fun save(state: State) {
        if (state == _state.value) return
        prefs.edit().putBoolean(ENABLED, state.enabled).putString(KEY, state.key)
            .putBoolean(LEND, state.lend).putBoolean(SPLIT, state.split).apply()
        _state.value = state
    }

    private companion object {
        const val NODE_ID = "node_id"
        const val ENABLED = "enabled"
        const val KEY = "key"
        const val LEND = "lend"
        const val SPLIT = "split"
        const val SPLIT_ALWAYS = "split_always"
        const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        const val LOWER = "abcdefghijkmnpqrstuvwxyz23456789"
        val random = SecureRandom()

        /** 16 characters from 32 without look-alikes: 80 bits, in groups of four to type easily. */
        fun newKey(): String = generate(16, UPPER).chunked(4).joinToString("-")

        fun generate(length: Int, alphabet: String) = (1..length).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
    }
}
