package io.github.davidsakbulut.lighthouse.feature.server

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import io.github.davidsakbulut.lighthouse.network.ServerPort
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.davidsakbulut.lighthouse.design.LighthouseColors
import io.github.davidsakbulut.lighthouse.design.LighthouseTheme
import io.github.davidsakbulut.lighthouse.design.R as DesignR
import kotlinx.coroutines.delay

@Composable
fun ServerScreen(
    state: ServerUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpen: (url: String) -> Unit,
    onShare: (url: String) -> Unit,
    onManageModels: () -> Unit,
    onApiKeyEnabled: (Boolean) -> Unit,
    onNewApiKey: () -> Unit,
    onWebSearchEnabled: (Boolean) -> Unit,
    onPort: (Int) -> Unit,
    modifier: Modifier = Modifier,
    meshActions: MeshActions = MeshActions(),
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(copied) {
        if (copied != null) {
            delay(1500)
            copied = null
        }
    }
    val copy: (String) -> Unit = {
        clipboard.setText(AnnotatedString(it))
        copied = it
    }

    run {
        Column(
            modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Header(state.status)

            when (state.status) {
                ServerUiState.Status.Running -> {
                    AddressCard(state, copied, copy, onShare, onOpen)
                    state.shareUrl?.let { url ->
                        SectionCard("For apps") {
                            Muted("OpenCode, Continue, Cline and other OpenAI-compatible tools use this base URL.")
                            UrlLine("$url/v1", caption = "Tap to copy", copied = copied, onCopy = copy)
                        }
                    }
                }
                ServerUiState.Status.Starting -> SectionCard("Starting…") { Muted("Opening port ${state.port} and announcing the server on the network.") }
                ServerUiState.Status.Stopped -> SectionCard("Server is stopped") {
                    Muted("Start it to let other devices on this Wi-Fi use the models on this phone.")
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                }
            }

            PortCard(state.port, running = state.status != ServerUiState.Status.Stopped, onPort)

            ApiKeyCard(state.apiKey, copied, copy, onApiKeyEnabled, onNewApiKey)

            MeshCard(state.mesh, running = state.status != ServerUiState.Status.Stopped, copied, copy, meshActions)

            WebSearchCard(state.webSearch, onWebSearchEnabled)

            AboutCard()

            SectionCard("Models") {
                Text(
                    "${state.installedModels} installed · Loaded: ${state.loadedModel ?: "none"}",
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (state.loadedModel == null) {
                    Muted("Chat and the API answer once a model is loaded.")
                }
                OutlinedButton(onClick = onManageModels, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.installedModels == 0) "Download a model" else "Manage models")
                }
            }

            if (state.status == ServerUiState.Status.Running) {
                OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                    Text("Stop server", color = MaterialTheme.colorScheme.error)
                }
            } else {
                Button(
                    onClick = onStart,
                    enabled = state.status == ServerUiState.Status.Stopped,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = LighthouseColors.Accent),
                ) { Text("Start server") }
            }
        }
    }
}

@Composable
private fun Header(status: ServerUiState.Status) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Image(
            painterResource(DesignR.drawable.lighthouse_emblem),
            contentDescription = null,
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("LLM-Mobile-Lighthouse", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Muted("Local AI for your network")
        }
        val (label, color) = when (status) {
            ServerUiState.Status.Running -> "Running" to LighthouseColors.Accent
            ServerUiState.Status.Starting -> "Starting" to LighthouseColors.Purple
            ServerUiState.Status.Stopped -> "Stopped" to LighthouseColors.Muted
        }
        Row(
            Modifier
                .background(color.copy(alpha = 0.15f), CircleShape)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).background(color, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(label, color = color, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun AddressCard(
    state: ServerUiState,
    copied: String?,
    copy: (String) -> Unit,
    onShare: (String) -> Unit,
    onOpen: (String) -> Unit,
) {
    SectionCard("Open on any device on this Wi-Fi") {
        if (state.ipUrls.isEmpty()) {
            Text(
                "No Wi-Fi network found. Connect to Wi-Fi or turn on the hotspot; devices on that network can then open the server.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
            return@SectionCard
        }
        state.hostnameUrl?.let { UrlLine(it, "Computers, Macs and iPhones", copied, copy) }
        state.ipUrls.forEachIndexed { i, url ->
            UrlLine(url, if (i == 0) "Any browser, including Android phones" else "Other network", copied, copy)
        }

        state.shareUrl?.let { url ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(4.dp))
                QrCode(url, Modifier.size(200.dp))
                Spacer(Modifier.height(6.dp))
                Muted("Scan with another phone's camera")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onShare(url) }, modifier = Modifier.weight(1f)) { Text("Share") }
                OutlinedButton(onClick = { onOpen(state.localUrl) }, modifier = Modifier.weight(1f)) { Text("Open here") }
            }
        }
    }
}

@Composable
private fun ApiKeyCard(
    apiKey: String?,
    copied: String?,
    copy: (String) -> Unit,
    onEnabled: (Boolean) -> Unit,
    onNewKey: () -> Unit,
) {
    var confirmNewKey by remember { mutableStateOf(false) }
    SectionCard("API key") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Require an API key", style = MaterialTheme.typography.bodyLarge)
                Muted(
                    if (apiKey == null) "Off: anyone on this Wi-Fi can use the API and the WebGUI."
                    else "On: apps and the WebGUI must send this key."
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = apiKey != null,
                onCheckedChange = onEnabled,
                colors = SwitchDefaults.colors(checkedTrackColor = LighthouseColors.Accent),
            )
        }
        if (apiKey != null) {
            UrlLine(apiKey, caption = "Tap to copy", copied = copied, onCopy = copy, size = 14)
            Muted("Apps: Authorization: Bearer <key>, or the API key field in OpenCode / Continue. The WebGUI asks for it once per browser.")
            OutlinedButton(onClick = { confirmNewKey = true }, modifier = Modifier.fillMaxWidth()) { Text("Make a new key") }
        }
    }
    if (confirmNewKey) {
        AlertDialog(
            onDismissRequest = { confirmNewKey = false },
            title = { Text("Make a new key?") },
            text = { Text("Apps and browsers using the current key stop working until you give them the new one.") },
            confirmButton = { TextButton(onClick = { confirmNewKey = false; onNewKey() }) { Text("New key") } },
            dismissButton = { TextButton(onClick = { confirmNewKey = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PortCard(port: Int, running: Boolean, onPort: (Int) -> Unit) {
    var draft by remember(port) { mutableStateOf(port.toString()) }
    val parsed = ServerPort.parse(draft)
    SectionCard("Port") {
        Muted(
            "The server listens on port $port. Change it if another app already uses this port, " +
                "or to run two servers on one phone."
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = { text -> draft = text.filter(Char::isDigit).take(5) },
                label = { Text("Port") },
                singleLine = true,
                isError = parsed == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { parsed?.let(onPort) },
                enabled = parsed != null && parsed != port,
                colors = ButtonDefaults.buttonColors(containerColor = LighthouseColors.Accent),
            ) { Text(if (running) "Apply" else "Save") }
        }
        Muted(
            if (parsed == null) "Enter a number from ${ServerPort.MIN} to ${ServerPort.MAX}."
            else if (running) "Applying restarts the server on the new port. Apps and bookmarks need the new address."
            else "Used the next time the server starts."
        )
    }
}

@Composable
private fun WebSearchCard(enabled: Boolean, onEnabled: (Boolean) -> Unit) {
    SectionCard("Web search") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Allow web search", style = MaterialTheme.typography.bodyLarge)
                Muted(if (enabled) "On: DuckDuckGo, or Wikipedia when DuckDuckGo is busy. Free, no key." else "Off: the WebGUI cannot search the web.")
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = enabled,
                onCheckedChange = onEnabled,
                colors = SwitchDefaults.colors(checkedTrackColor = LighthouseColors.Accent),
            )
        }
        Muted(
            "Turn on \"Web\" next to the WebGUI message box: the phone searches, and the model answers from " +
                "the results with links to the sources. Search words go from this phone to DuckDuckGo and Wikipedia."
        )
    }
}

@Composable
internal fun UrlLine(url: String, caption: String, copied: String?, onCopy: (String) -> Unit, size: Int = 17) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(LighthouseColors.Background, RoundedCornerShape(10.dp))
            .border(1.dp, LighthouseColors.Border, RoundedCornerShape(10.dp))
            .clickable { onCopy(url) }
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            url,
            color = LighthouseColors.Accent,
            fontFamily = FontFamily.Monospace,
            fontSize = size.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
        Muted(if (copied == url) "Copied" else caption)
    }
}

@Composable
internal fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(LighthouseColors.Surface, RoundedCornerShape(16.dp))
            .border(1.dp, LighthouseColors.Border, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        content()
    }
}

@Composable
internal fun Muted(text: String) {
    Text(text, color = LighthouseColors.Muted, style = MaterialTheme.typography.bodySmall)
}

@Preview(showBackground = true, backgroundColor = 0xFF050505, heightDp = 1100)
@Composable
private fun ServerScreenPreview() {
    LighthouseTheme {
        ServerScreen(
            ServerUiState(
                status = ServerUiState.Status.Running,
                hostnameUrl = "http://lighthouse.local:8080",
                ipUrls = listOf("http://192.168.1.23:8080"),
                installedModels = 2,
                apiKey = "lh-7Kq2mXa9Rt4bWn3ZpL8cVf6HyD5sJe2u",
            ),
            onStart = {}, onStop = {}, onOpen = {}, onShare = {}, onManageModels = {},
            onApiKeyEnabled = {}, onNewApiKey = {}, onWebSearchEnabled = {}, onPort = {},
        )
    }
}

/** The project's website, opened in the phone's browser. */
const val WEBSITE_URL = "https://davidsakbulut.github.io/Mobile-llm-server-lighthouse/"

@Composable
private fun AboutCard() {
    val uri = LocalUriHandler.current
    SectionCard("About") {
        Muted("Guides, measurements and the newest version are on the website.")
        OutlinedButton(onClick = { runCatching { uri.openUri(WEBSITE_URL) } }, modifier = Modifier.fillMaxWidth()) {
            Text("Open the website")
        }
        Muted(WEBSITE_URL)
    }
}
