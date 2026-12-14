package io.github.davidsakbulut.lighthouse.feature.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.davidsakbulut.lighthouse.design.LighthouseColors

/** "Search Hugging Face": a search box, matching repositories, and the files of the one opened. */
internal fun LazyListScope.hubSearch(hub: HubUi, actions: ModelsActions) {
    item(key = "hub-title") {
        Text(
            "Search Hugging Face",
            style = MaterialTheme.typography.titleSmall,
            color = LighthouseColors.Muted,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
    item(key = "hub-box") { SearchBox(hub, actions) }
    hub.error?.let { error ->
        item(key = "hub-error") { Text(error, color = LighthouseColors.Danger, style = MaterialTheme.typography.bodySmall) }
    }
    val results = hub.results ?: return
    if (results.isEmpty() && !hub.searching) {
        item(key = "hub-empty") { HubMuted("No GGUF models found for \"${hub.query}\".") }
    }
    items(results, key = { "hub-" + it.id }) { repo ->
        RepoCard(repo, open = repo.id == hub.openRepo, hub = hub, actions = actions)
    }
}

@Composable
private fun SearchBox(hub: HubUi, actions: ModelsActions) {
    var text by rememberSaveable { mutableStateOf(hub.query) }
    val focus = LocalFocusManager.current
    val search = {
        focus.clearFocus()
        actions.searchHub(text)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            placeholder = { Text("e.g. qwen 1.5b, gemma, phi") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
            modifier = Modifier.weight(1f),
        )
        Button(onClick = search, enabled = !hub.searching && text.isNotBlank()) {
            if (hub.searching) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LighthouseColors.Text)
            } else {
                Text("Search")
            }
        }
    }
}

@Composable
private fun RepoCard(repo: HubRepo, open: Boolean, hub: HubUi, actions: ModelsActions) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(LighthouseColors.Surface, RoundedCornerShape(16.dp))
            .border(1.dp, if (open) LighthouseColors.Accent else LighthouseColors.Border, RoundedCornerShape(16.dp))
            .clickable { actions.openHubRepo(if (open) null else repo.id) }
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            repo.id.substringAfter('/'),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        HubMuted(
            listOfNotNull(
                repo.id.substringBefore('/'),
                "${compact(repo.downloads)} downloads",
                "${compact(repo.likes)} likes",
                repo.license,
            ).joinToString(" · "),
        )
        if (open) {
            when {
                hub.loadingFiles -> LinearProgressIndicator(
                    Modifier.fillMaxWidth(),
                    color = LighthouseColors.Accent,
                    trackColor = LighthouseColors.Elevated,
                )
                else -> hub.files.forEach { file -> FileRow(file) { actions.downloadHubFile(repo.id, file) } }
            }
        } else {
            HubMuted("Tap to see its files")
        }
    }
}

@Composable
private fun FileRow(file: HubFile, onDownload: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(LighthouseColors.Elevated, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(file.quant ?: file.name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                if (file.quant != null) {
                    HubMuted(file.name, maxLines = 1)
                }
            }
            Text(bytes(file.sizeBytes), style = MaterialTheme.typography.labelLarge, color = LighthouseColors.Muted)
        }
        if (file.tooBig) {
            Text(
                "Probably too big for this phone's memory.",
                color = LighthouseColors.Danger,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        when (file.status) {
            ModelItem.Status.Downloading -> {
                val progress = file.progress
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = LighthouseColors.Accent,
                        trackColor = LighthouseColors.Surface,
                    )
                }
                HubMuted(if (progress != null) "Downloading… ${(progress * 100).toInt()}%" else "Downloading…")
            }
            ModelItem.Status.Available -> OutlinedButton(onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
                Text("Download")
            }
            else -> TextButton(onClick = {}, enabled = false) { Text("On this phone") }
        }
    }
}

@Composable
private fun HubMuted(text: String, maxLines: Int = Int.MAX_VALUE) {
    Text(
        text,
        color = LighthouseColors.Muted,
        style = MaterialTheme.typography.bodySmall,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

private fun compact(n: Long): String = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1_000_000.0)
    n >= 1_000 -> "%.1fk".format(n / 1_000.0)
    else -> n.toString()
}

private fun bytes(n: Long): String = when {
    n <= 0 -> "—"
    n >= 1L shl 30 -> "%.1f GB".format(n / (1L shl 30).toDouble())
    else -> "${n shr 20} MB"
}
