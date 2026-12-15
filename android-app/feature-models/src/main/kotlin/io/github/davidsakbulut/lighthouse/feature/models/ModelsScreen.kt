package io.github.davidsakbulut.lighthouse.feature.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.davidsakbulut.lighthouse.design.LighthouseColors
import io.github.davidsakbulut.lighthouse.design.LighthouseTheme

@Composable
fun ModelsScreen(
    state: ModelsUiState,
    actions: ModelsActions,
    onImportFile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmDelete by remember { mutableStateOf<ModelItem?>(null) }
    var showLinkDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column {
                Text("Models", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Muted("${formatBytes(state.freeBytes)} free on this phone · one model is loaded at a time")
            }
        }

        item { GpuCard(state.gpu, actions) }
        item { DraftCard(state.draft, actions) }
        item { ContextCard(state.context, actions) }

        state.message?.let { msg ->
            item {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(LighthouseColors.Danger.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
                        .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(msg, Modifier.weight(1f), color = LighthouseColors.Text, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = actions::dismissMessage) { Text("OK") }
                }
            }
        }

        item { SectionTitle("On this phone") }
        if (state.onDevice.isEmpty()) {
            item { Muted("No models yet. Download one below — Qwen2.5 0.5B is a good first pick.") }
        }
        items(state.onDevice, key = { "d-" + it.id }) { model ->
            InstalledCard(model, actions, onDelete = { confirmDelete = model })
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onImportFile, modifier = Modifier.weight(1f)) { Text("Import .gguf file") }
                OutlinedButton(onClick = { showLinkDialog = true }, modifier = Modifier.weight(1f)) { Text("Download from link") }
            }
        }

        hubSearch(state.hub, actions)

        if (state.catalog.isNotEmpty()) {
            item { SectionTitle("Download") }
            items(state.catalog, key = { "c-" + it.id }) { model -> CatalogCard(model, actions) }
            item { Muted("Downloads come straight from Hugging Face. Larger models answer better but need more RAM and are slower.") }
        }
    }

    confirmDelete?.let { model ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete ${model.name}?") },
            text = { Text("This removes the ${formatBytes(model.sizeBytes)} file from the phone. You can download it again later.") },
            confirmButton = {
                TextButton(onClick = { actions.requestDelete(model.id); confirmDelete = null }) {
                    Text("Delete", color = LighthouseColors.Danger)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }

    if (showLinkDialog) {
        var link by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showLinkDialog = false },
            title = { Text("Download from link") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Paste a Hugging Face link to a .gguf file.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = link,
                        onValueChange = { link = it },
                        singleLine = true,
                        placeholder = { Text("https://huggingface.co/…/model.gguf") },
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = link.isNotBlank(), onClick = { actions.requestDownloadUrl(link); showLinkDialog = false }) {
                    Text("Download")
                }
            },
            dismissButton = { TextButton(onClick = { showLinkDialog = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun GpuCard(gpu: GpuUi, actions: ModelsActions) {
    val available = gpu.devices.isNotEmpty()
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("GPU acceleration", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Muted(
                    when {
                        !gpu.checked -> "Checking for a GPU…"
                        !available -> "No usable GPU found. Models run on the CPU."
                        else -> gpu.devices.joinToString()
                    }
                )
            }
            Switch(
                checked = gpu.enabled && available,
                onCheckedChange = actions::setGpuEnabled,
                enabled = available,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.Black,
                    checkedTrackColor = LighthouseColors.Accent,
                ),
            )
        }
        gpu.loadedOn?.let { Text("Loaded model runs on: $it", style = MaterialTheme.typography.bodyMedium) }
        if (available && gpu.experimental) {
            Muted(
                "Experimental on this phone (OpenCL): replies can be slower than on the CPU, and while a long " +
                    "prompt or file is read the screen can freeze until it finishes. Off unless you turn it on."
            )
        } else if (available) {
            Muted("Uses Vulkan. If replies get slower or garbled on this phone, turn it off: some phone GPU drivers do better on the CPU.")
        }
    }
}

@Composable
private fun DraftCard(draft: DraftUi, actions: ModelsActions) {
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Faster answers with a draft model", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Muted(
                    "A much smaller installed model of the same family (at most a quarter of the size, for example " +
                        "Qwen2.5 0.5B for Qwen2.5 3B) guesses a few words ahead and the loaded model checks them at " +
                        "once. Same answers, often faster; uses the smaller model's memory too. CPU only."
                )
            }
            Switch(
                checked = draft.enabled,
                onCheckedChange = actions::setDraftEnabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.Black,
                    checkedTrackColor = LighthouseColors.Accent,
                ),
            )
        }
    }
}

@Composable
private fun ContextCard(context: ContextUi, actions: ModelsActions) {
    var custom by remember(context.setting) { mutableStateOf(if (context.setting > 0) context.setting.toString() else "") }
    var showHelp by remember { mutableStateOf(false) }
    val presets = listOf(4_096, 8_192, 16_384, 32_768)
    Card {
        Text("Context window", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "${tokens(context.effective)} tokens per request" + if (context.setting == 0) " (automatic)" else "",
            style = MaterialTheme.typography.bodyLarge,
        )
        context.modelMax?.let { max ->
            Muted(
                if (context.chosen > max) "Capped by the loaded model, which accepts up to ${tokens(max)}."
                else "The loaded model accepts up to ${tokens(max)}."
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ContextChip("Auto", context.setting == 0) { actions.setContextLength(0) }
            presets.forEach { p -> ContextChip("${p / 1024}K", context.setting == p) { actions.setContextLength(p) } }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = custom,
                onValueChange = { v -> custom = v.filter { it.isDigit() }.take(6) },
                label = { Text("Custom (tokens)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { custom.toIntOrNull()?.let(actions::setContextLength) }, enabled = custom.isNotEmpty()) { Text("Set") }
        }
        Muted(
            "How much text the model sees at once: the system prompt, the whole conversation and the reply, " +
                "counted in tokens (roughly 3/4 of a word each). Applies to the next request, no reload needed."
        )
        TextButton(onClick = { showHelp = !showHelp }, contentPadding = PaddingValues(0.dp)) {
            Text(if (showHelp) "Hide details" else "Which size do I need?")
        }
        if (showHelp) {
            Muted("• Chat in the WebGUI or a simple app: 4K–8K is plenty.")
            Muted("• Coding agents (OpenCode, Cline, Continue) add long instructions and tool lists to every message, often 10,000+ tokens even when you only type \"test\". Use 16K or 32K, or they fail with \"context window\" errors.")
            Muted("• Bigger windows need more memory, but only while a request runs and only as much as that request uses.")
            Muted("• Long prompts are slow on a phone: the CPU reads roughly 30–100 tokens per second, so a 10,000-token prompt can wait a few minutes before the first word. Small models (0.5B–1.5B) are fastest.")
            Muted("• Auto picks the largest size this phone's RAM handles (${tokens(context.autoTokens)} here). The model's own limit always applies.")
        }
    }
}

@Composable
private fun ContextChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = LighthouseColors.Accent.copy(alpha = 0.2f),
            selectedLabelColor = LighthouseColors.Accent,
        ),
    )
}

private fun tokens(n: Int): String = "%,d".format(n)

@Composable
private fun InstalledCard(model: ModelItem, actions: ModelsActions, onDelete: () -> Unit) {
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(model.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Muted("${model.subtitle} · ${formatBytes(model.sizeBytes)}")
            }
            StatusChip(model.status)
        }
        when (model.status) {
            ModelItem.Status.Downloading -> TransferProgress(model) { actions.cancelDownload(model.id) }
            ModelItem.Status.Loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.padding(end = 10.dp).width(18.dp).height(18.dp), strokeWidth = 2.dp)
                Muted("Loading into memory…")
            }
            ModelItem.Status.Loaded -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { actions.requestUnload(model.id) }, modifier = Modifier.weight(1f)) { Text("Unload") }
                TextButton(onClick = onDelete) { Text("Delete", color = LighthouseColors.Danger) }
            }
            else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { actions.requestLoad(model.id) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = LighthouseColors.Accent),
                ) { Text("Load") }
                TextButton(onClick = onDelete) { Text("Delete", color = LighthouseColors.Danger) }
            }
        }
    }
}

@Composable
private fun CatalogCard(model: ModelItem, actions: ModelsActions) {
    Card {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(model.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    if (model.recommended) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Start here",
                            color = LighthouseColors.Accent,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier
                                .background(LighthouseColors.Accent.copy(alpha = 0.15f), CircleShape)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                Muted(model.subtitle)
            }
            Text(formatBytes(model.sizeBytes), style = MaterialTheme.typography.labelLarge, color = LighthouseColors.Muted)
        }
        model.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (model.status == ModelItem.Status.Downloading) {
            TransferProgress(model) { actions.cancelDownload(model.id) }
        } else {
            OutlinedButton(onClick = { actions.requestDownload(model.id) }, modifier = Modifier.fillMaxWidth()) { Text("Download") }
        }
    }
}

@Composable
private fun TransferProgress(model: ModelItem, onCancel: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val progress = model.progress
        if (progress != null) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
                color = LighthouseColors.Accent,
                trackColor = LighthouseColors.Elevated,
            )
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = LighthouseColors.Accent, trackColor = LighthouseColors.Elevated)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Muted(
                if (progress != null) "${(progress * 100).toInt()}% of ${formatBytes(model.sizeBytes)}" else "Downloading…",
                Modifier.weight(1f),
            )
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

@Composable
private fun StatusChip(status: ModelItem.Status) {
    val (label, color) = when (status) {
        ModelItem.Status.Loaded -> "Loaded · API on" to LighthouseColors.Accent
        ModelItem.Status.Loading -> "Loading" to LighthouseColors.Purple
        ModelItem.Status.Downloading -> "Adding" to LighthouseColors.Purple
        else -> "Installed" to LighthouseColors.Muted
    }
    Text(
        label,
        color = color,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier
            .background(color.copy(alpha = 0.15f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(LighthouseColors.Surface, RoundedCornerShape(16.dp))
            .border(1.dp, LighthouseColors.Border, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = LighthouseColors.Muted, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = LighthouseColors.Muted, style = MaterialTheme.typography.bodySmall)
}

private fun formatBytes(bytes: Long): String = when {
    bytes <= 0 -> "—"
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    else -> "${bytes shr 20} MB"
}

@Preview(showBackground = true, backgroundColor = 0xFF050505, heightDp = 1200)
@Composable
private fun ModelsScreenPreview() {
    LighthouseTheme {
        ModelsScreen(
            state = ModelsUiState(
                onDevice = listOf(
                    ModelItem("qwen", "Qwen2.5 0.5B Instruct", "Qwen · Q4_K_M", 491_400_032, status = ModelItem.Status.Loaded),
                ),
                catalog = listOf(
                    ModelItem("llama", "Llama 3.2 1B Instruct", "Meta · Llama 3.2 Community", 807_694_464, "Small general assistant.", status = ModelItem.Status.Downloading, progress = 0.42f),
                    ModelItem("gemma", "Gemma 3 1B", "Google · Gemma Terms", 806_058_496, "Compact multilingual chat model.", recommended = true, status = ModelItem.Status.Available),
                ),
                freeBytes = 12L shl 30,
                gpu = GpuUi(checked = true, devices = listOf("Adreno (TM) 740 · 7.4 GB"), loadedOn = "GPU (Adreno (TM) 740, 24 layers)"),
                context = ContextUi(setting = 16_384, autoTokens = 32_768, modelMax = 32_768),
            ),
            actions = object : ModelsActions {
                override fun requestDownload(id: String) {}
                override fun requestDownloadUrl(url: String) {}
                override fun cancelDownload(id: String) {}
                override fun requestLoad(id: String) {}
                override fun requestUnload(id: String) {}
                override fun requestDelete(id: String) {}
                override fun setGpuEnabled(enabled: Boolean) {}
                override fun setDraftEnabled(enabled: Boolean) {}
                override fun setContextLength(tokens: Int) {}
                override fun dismissMessage() {}
                override fun searchHub(query: String) {}
                override fun openHubRepo(repo: String?) {}
                override fun downloadHubFile(repo: String, file: HubFile) {}
            },
            onImportFile = {},
            modifier = Modifier.background(Color(0xFF050505)),
        )
    }
}
