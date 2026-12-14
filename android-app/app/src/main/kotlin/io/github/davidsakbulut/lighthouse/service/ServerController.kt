package io.github.davidsakbulut.lighthouse.service

import io.github.davidsakbulut.lighthouse.feature.server.ServerUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The server's state as the UI sees it. The foreground service writes, the screen reads. */
class ServerController(port: Int) {
    private val _state = MutableStateFlow(ServerUiState(localUrl = "http://127.0.0.1:$port"))
    val state: StateFlow<ServerUiState> = _state.asStateFlow()

    internal fun update(transform: (ServerUiState) -> ServerUiState) = _state.update(transform)
}
