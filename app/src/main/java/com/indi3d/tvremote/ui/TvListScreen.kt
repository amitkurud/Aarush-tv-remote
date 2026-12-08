package com.indi3d.tvremote.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val IP_REGEX = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

internal fun isValidIpv4(s: String): Boolean =
    IP_REGEX.matchEntire(s.trim())?.groupValues?.drop(1)?.all { it.toInt() in 0..255 } == true

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TvListScreen(vm: AppViewModel) {
    val saved by vm.savedTvs.collectAsStateWithLifecycle()
    val discovered by vm.discoveredTvs.collectAsStateWithLifecycle()
    val discoveryFailed by vm.discoveryFailed.collectAsStateWithLifecycle()
    var showAdd by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        vm.setDiscovering(true)
        onDispose { vm.setDiscovering(false) }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Choose a TV") }) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showAdd = true },
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text("Add by IP") },
            )
        },
    ) { pad ->
        val newOnes = discovered.filter { d -> saved.none { it.host == d.host } }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (saved.isNotEmpty()) {
                item { SectionTitle("Saved") }
                items(saved, key = { "s-" + it.host }) { tv ->
                    TvRow(tv.name, tv.host + if (tv.paired) "" else " · not paired",
                        onClick = { vm.select(tv.name, tv.host) },
                        onDelete = { vm.forget(tv) })
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("On this network")
                    if (!discoveryFailed) {
                        CircularProgressIndicator(Modifier.padding(start = 12.dp).size(14.dp), strokeWidth = 2.dp)
                    }
                }
            }
            if (discoveryFailed) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Couldn't search the network. You can still add your TV by IP.",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TextButton(onClick = vm::retryDiscovery) { Text("Retry") }
                    }
                }
            } else if (newOnes.isEmpty()) {
                item {
                    Text(
                        "Searching… Make sure your phone and TV are on the same Wi‑Fi.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(newOnes, key = { "d-" + it.host }) { tv ->
                TvRow(tv.name, tv.host, onClick = { vm.select(tv.name, tv.host) }, onDelete = null)
            }
        }
    }

    if (showAdd) AddByIpDialog(onDismiss = { showAdd = false }) { name, host ->
        showAdd = false
        vm.select(name, host)
    }
}

@Composable
private fun SectionTitle(text: String) =
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun TvRow(name: String, subtitle: String, onClick: () -> Unit, onDelete: (() -> Unit)?) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Tv, null)
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (onDelete != null) IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, "Forget") }
        }
    }
}

@Composable
private fun AddByIpDialog(onDismiss: () -> Unit, onAdd: (String, String) -> Unit) {
    var ip by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    val valid = isValidIpv4(ip)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add TV by IP") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(ip, { ip = it }, label = { Text("IP address") }, singleLine = true,
                    isError = ip.isNotBlank() && !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(name, { name = it }, label = { Text("Name (optional)") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { onAdd(name.ifBlank { ip.trim() }, ip.trim()) }) { Text("Connect") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
