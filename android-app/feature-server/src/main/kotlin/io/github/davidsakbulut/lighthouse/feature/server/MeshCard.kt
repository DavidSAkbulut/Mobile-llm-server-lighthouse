package io.github.davidsakbulut.lighthouse.feature.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import io.github.davidsakbulut.lighthouse.design.LighthouseColors

/** What the mesh card can ask the app to do. */
data class MeshActions(
    val onEnabled: (Boolean) -> Unit = {},
    /** Joins the mesh of another phone; returns false when the key is not valid. */
    val onJoin: (key: String) -> Boolean = { false },
    val onNewKey: () -> Unit = {},
    val onLend: (Boolean) -> Unit = {},
    val onSplit: (Boolean) -> Unit = {},
)

/** Normalizes a typed key: upper case, groups of four letters or digits. Null when too short. */
fun normalizeMeshKey(text: String): String? {
    val chars = text.uppercase().filter { it.isLetterOrDigit() }
    if (chars.length < 12 || chars.length > 32) return null
    return chars.chunked(4).joinToString("-")
}

@Composable
internal fun MeshCard(
    mesh: MeshUiState,
    running: Boolean,
    copied: String?,
    copy: (String) -> Unit,
    actions: MeshActions,
) {
    var joining by remember { mutableStateOf(false) }
    var confirmNewKey by remember { mutableStateOf(false) }
    SectionCard("Mesh (Wi-Fi)") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Work together with other phones", style = MaterialTheme.typography.bodyLarge)
                Muted(
                    if (mesh.enabled) "On: phones with the same mesh key on this Wi-Fi share their requests."
                    else "Off: this phone answers only its own requests."
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = mesh.enabled,
                onCheckedChange = actions.onEnabled,
                colors = SwitchDefaults.colors(checkedTrackColor = LighthouseColors.Accent),
            )
        }
        if (mesh.enabled) {
            Muted("Mesh key: type it on the other phones under \"Join a mesh\".")
            UrlLine(mesh.key, caption = "Tap to copy", copied = copied, onCopy = copy, size = 16)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { joining = true }, modifier = Modifier.weight(1f)) { Text("Join a mesh") }
                OutlinedButton(onClick = { confirmNewKey = true }, modifier = Modifier.weight(1f)) { Text("New mesh") }
            }
            SwitchRow(
                "Lend this phone to split models",
                if (mesh.lend) "Other phones of the mesh may run part of a large model here. This phone's own model is " +
                    "unloaded when their layers arrive."
                else "Off: other phones cannot use this phone's RAM.",
                mesh.lend, actions.onLend,
            )
            SwitchRow(
                "Split models too large for this phone",
                if (mesh.split) "A model that does not fit runs partly on phones that lend. Slower than one phone, " +
                    "and if a lending phone leaves, the app closes and the model must be loaded again."
                else "Off: a model must fit on this phone.",
                mesh.split, actions.onSplit,
            )
            PeerList(mesh, running)
        }
    }
    if (joining) JoinDialog(onDismiss = { joining = false }, onJoin = actions.onJoin)
    if (confirmNewKey) {
        AlertDialog(
            onDismissRequest = { confirmNewKey = false },
            title = { Text("Start a new mesh?") },
            text = { Text("This phone leaves its mesh. Other phones join the new one with the new key.") },
            confirmButton = { TextButton(onClick = { confirmNewKey = false; actions.onNewKey() }) { Text("New mesh") } },
            dismissButton = { TextButton(onClick = { confirmNewKey = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PeerList(mesh: MeshUiState, running: Boolean) {
    when {
        !running -> Muted("Start the server to find the other phones.")
        mesh.peers.isEmpty() -> Muted("Looking for phones with this key on the Wi-Fi…")
        else -> {
            Text(
                "${mesh.peers.size + 1} phones in the mesh",
                style = MaterialTheme.typography.bodyLarge,
            )
            mesh.peers.forEach { peer ->
                val busy = if (peer.load == 0) "idle" else "${peer.load} busy"
                val models = peer.models.joinToString().ifEmpty { "no model loaded" }
                val lends = if (peer.layers) " · lends, ${"%.1f".format(peer.freeMb / 1024.0)} GB free" else ""
                Muted("${peer.name} · $busy · $models$lends")
            }
            Muted("Requests go to the least busy phone that has the model. The model \"mesh\" picks any.")
        }
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Muted(detail)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = LighthouseColors.Accent),
        )
    }
}

@Composable
private fun JoinDialog(onDismiss: () -> Unit, onJoin: (String) -> Boolean) {
    var draft by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Join a mesh") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Type the mesh key shown on a phone of that mesh.")
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(40); error = false },
                    label = { Text("Mesh key") },
                    singleLine = true,
                    isError = error,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error) Text("That is not a mesh key.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(
                onClick = { if (onJoin(draft)) onDismiss() else error = true },
                colors = ButtonDefaults.buttonColors(containerColor = LighthouseColors.Accent),
            ) { Text("Join") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
