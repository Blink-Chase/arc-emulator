package com.blinkchase.arc

import android.content.SharedPreferences
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RomScanSettings(prefs: SharedPreferences, onScan: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    var remove by remember { mutableStateOf<String?>(null) }
    var entries by remember { mutableStateOf(emptyList<Pair<String, RomDirectories.Inspection>>()) }
    val paths = remember(revision) { RomDirectories.configured(prefs) }

    val pickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                SafRomStorage.persistTreeReadPermission(context, uri)
                RomDirectories.replace(prefs, null, uri.toString())
                revision++
            }.onFailure { android.widget.Toast.makeText(context, "Could not add folder: ${it.message}", android.widget.Toast.LENGTH_LONG).show() }
        }
    }

    LaunchedEffect(revision) {
        entries = withContext(Dispatchers.IO) { paths.map { it to RomDirectories.inspect(context, it) } }
    }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key?.startsWith("scan_result:") == true) revision++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    BackHandler { onBack() }
    remove?.let { path ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("Remove scan directory?") },
            text = { Text("Stops scanning this folder. Existing games, files, saves and storage grants are preserved.") },
            confirmButton = { TextButton(onClick = { RomDirectories.replace(prefs, path, null); revision++; remove = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("Cancel") } })
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("ROM Scan Settings", Icons.AutoMirrored.Filled.ArrowBack, onBack)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text("Configured ROM Folders", style = MaterialTheme.typography.titleLarge) }
            if (paths.isEmpty()) item { Text("No folders selected. Add a ROM folder to scan.") }
            items(entries, key = { it.first }) { (path, info) ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(info.name, style = MaterialTheme.typography.titleMedium)
                        SelectionContainer { Text(info.location, style = MaterialTheme.typography.bodySmall) }
                        Text(if (info.status == "Ready") prefs.getString("scan_result:$path", "Ready • not scanned yet") ?: "Ready" else info.status,
                            style = MaterialTheme.typography.labelMedium)
                        Row {
                            TextButton(onClick = { remove = path }) { Text("Remove Folder") }
                        }
                    }
                }
            }
            item {
                Row {
                    Button(onClick = { pickerLauncher.launch(null) }) { Text("Add ROM Folder") }
                    Spacer(Modifier.width(12.dp))
                    OutlinedButton(onClick = onScan) { Text("Rescan Library") }
                }
            }
            item {
                var recursive by remember { mutableStateOf(prefs.getBoolean(RomDirectories.RECURSIVE, true)) }
                SettingsItem(title = "Recursive scanning", subtitle = "Include nested ROM folders") {
                    Switch(recursive, { recursive = it; prefs.edit { putBoolean(RomDirectories.RECURSIVE, it) } })
                }
            }
        }
    }
}

@Composable
fun RomFolderPicker(prefs: SharedPreferences, initial: String? = null, onDismiss: () -> Unit, onSelected: (String) -> Unit) {
    val context = LocalContext.current
    val pickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                SafRomStorage.persistTreeReadPermission(context, uri)
                onSelected(uri.toString())
            }.onFailure {
                android.widget.Toast.makeText(context, "Could not select folder: ${it.message}", android.widget.Toast.LENGTH_LONG).show()
                onDismiss()
            }
        } else {
            onDismiss()
        }
    }
    LaunchedEffect(Unit) {
        pickerLauncher.launch(null)
    }
}
