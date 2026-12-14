package io.github.davidsakbulut.lighthouse.service

import android.content.Context
import io.github.davidsakbulut.lighthouse.network.ServerPort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The port the server listens on, chosen on the Server tab so it does not clash with other apps. */
class PortSettings(context: Context) {
    private val prefs = context.getSharedPreferences("server", Context.MODE_PRIVATE)
    private val _port = MutableStateFlow(prefs.getInt(KEY, ServerPort.DEFAULT).takeIf { it in ServerPort.MIN..ServerPort.MAX } ?: ServerPort.DEFAULT)
    val port: StateFlow<Int> = _port.asStateFlow()

    fun current(): Int = _port.value

    /** Stores [value] when it is a valid port; returns whether it changed. */
    fun set(value: Int): Boolean {
        if (value !in ServerPort.MIN..ServerPort.MAX || value == _port.value) return false
        prefs.edit().putInt(KEY, value).apply()
        _port.value = value
        return true
    }

    private companion object {
        const val KEY = "port"
    }
}
