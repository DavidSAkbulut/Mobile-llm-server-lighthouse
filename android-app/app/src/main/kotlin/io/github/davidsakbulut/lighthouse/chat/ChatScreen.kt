package io.github.davidsakbulut.lighthouse.chat

import android.view.ViewGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.davidsakbulut.lighthouse.design.LighthouseColors
import io.github.davidsakbulut.lighthouse.feature.server.ServerUiState

/** The app's home page: the WebGUI chat while the server runs, a start button while it does not. */
@Composable
fun ChatScreen(
    server: ServerUiState,
    chat: ChatWebView,
    onStart: () -> Unit,
    onOpenServer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (server.status) {
        ServerUiState.Status.Running -> AndroidView(
            factory = {
                // The same WebView comes back after a tab switch; take it from its old parent first.
                (chat.view.parent as? ViewGroup)?.removeView(chat.view)
                chat.view
            },
            update = { chat.show(ChatWebView.urlFor(server.port)) },
            modifier = modifier.fillMaxSize(),
        )
        ServerUiState.Status.Starting -> Centered(modifier) {
            CircularProgressIndicator(color = LighthouseColors.Accent)
            Text("Starting the server…", color = LighthouseColors.Muted)
        }
        ServerUiState.Status.Stopped -> Centered(modifier) {
            Text("The chat needs the server", style = MaterialTheme.typography.titleMedium)
            Text(
                server.error ?: "The chat runs on this phone's own server. Start it to chat here and from other devices.",
                color = LighthouseColors.Muted,
                textAlign = TextAlign.Center,
            )
            Button(onClick = if (server.error != null) onOpenServer else onStart) {
                Text(if (server.error != null) "Open server settings" else "Start server")
            }
        }
    }
}

@Composable
private fun Centered(modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}
