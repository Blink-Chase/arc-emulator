package com.blinkchase.arc

import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

@Composable
fun DiagnosticsScreen(onBack: () -> Unit, onLibraryChecks: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val audioEnabled by AudioDiagnostics.enabled.collectAsState()
    val audioSummary by AudioDiagnostics.summary.collectAsState()
    var sessions by remember { mutableStateOf(emptyList<JSONObject>()) }
    var inventory by remember { mutableStateOf("Reading installed library metadata…") }
    var refresh by remember { mutableIntStateOf(0) }
    var detail by remember { mutableStateOf<String?>(null) }
    var logs by remember { mutableStateOf<String?>(null) }
    var clear by remember { mutableStateOf(false) }
    var export by remember { mutableStateOf(false) }
    var frames by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var advancedRecovery by remember { mutableStateOf(context.getSharedPreferences(MainActivity.PREFS_NAME, android.content.Context.MODE_PRIVATE).getBoolean(RECOVERY_ADVANCED, false)) }
    BackHandler(onBack = onBack)
    LaunchedEffect(refresh) {
        withContext(Dispatchers.IO) {
            sessions = Diagnostics.sessions(includeLocalGameLabel = true)
            inventory = Diagnostics.coreInventory()
        }
    }
    fun copyReport() {
        busy = true
        scope.launch {
            try {
                val report = withContext(Dispatchers.IO) { Diagnostics.copyableReport() }
                context.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Arc diagnostic report", report))
                Toast.makeText(context, "Report copied. Review before sharing.", Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                Toast.makeText(context, "Could not copy diagnostic report", Toast.LENGTH_LONG).show()
            } finally { busy = false }
        }
    }
    fun exportReport() {
        export = false
        busy = true
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) { Diagnostics.export(frames) }
                Diagnostics.share(context, file)
            } catch (_: Exception) {
                Toast.makeText(context, "Could not export diagnostic report", Toast.LENGTH_LONG).show()
            } finally { busy = false }
        }
    }
    val recent = sessions.firstOrNull { it.optString("console") != "Application" } ?: sessions.firstOrNull()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Diagnostics", Icons.AutoMirrored.Filled.ArrowBack, onBack)
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                DiagnosticCard("Recent Session") {
                    if (recent == null) Text("No diagnostic sessions yet.") else {
                        if (recent.optString("game").isNotBlank()) Text(recent.optString("game"))
                        Text("${recent.optString("console")} • ${recent.optString("core")}")
                        Text(DateFormat.getDateTimeInstance().format(Date(recent.optLong("start"))))
                        Text(recent.optString("status"), style = MaterialTheme.typography.titleMedium)
                        Text("Last successful checkpoint: ${recent.optString("lastSuccessfulCheckpoint", "session_created")}")
                        Text("Last operation: ${recent.optString("nativeCheckpoint", recent.optString("checkpoint"))}")
                        Text("Game titles stay local and are omitted from exports. Checkpoints locate an operation; they do not prove a crash cause.", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { detail = Diagnostics.safeDetails(recent) }) { Text("Inspect details") }
                    }
                }
            }
            item {
                DiagnosticCard("Audio Performance") {
                    Text("Optional sampled counters, recorded every five seconds during playback. Callback gaps and blocking writes alone do not prove an underrun.")
                    Row {
                        Switch(checked = audioEnabled, onCheckedChange = { enabled ->
                            (context as? MainActivity)?.setAudioDiagnostics(enabled)
                        })
                        Text("Enable audio diagnostics", Modifier.padding(start = 12.dp, top = 12.dp))
                    }
                    Text(audioSummary, style = MaterialTheme.typography.bodySmall)
                }
            }
            val history = sessions.filter { it !== recent && it.optString("console") != "Application" && it.optString("status") in
                setOf("Completed", "Cancelled", "Failed to start") }
            if (history.isNotEmpty()) item { Text("Previous Game Sessions", style = MaterialTheme.typography.titleLarge) }
            items(history) { event ->
                DiagnosticCard(event.optString("game").ifBlank { event.optString("console") }) {
                    Text("${event.optString("status")} • ${event.optString("core")}")
                    Text(DateFormat.getDateTimeInstance().format(Date(event.optLong("start"))))
                    TextButton(onClick = { detail = Diagnostics.safeDetails(event) }) { Text("Inspect details") }
                }
            }
            item { Text("Crash History", style = MaterialTheme.typography.titleLarge) }
            val events = sessions.filter {
                val state = it.optString("status")
                state.isNotBlank() && state != "Active" && state != "Completed" && state != "Cancelled" && state != "Failed to start"
            }
            if (events.isEmpty()) item { Text("No recorded crashes or unexpected exits.") }
            items(events) { event ->
                DiagnosticCard(event.optString("status")) {
                    Text("${event.optString("console")} • ${event.optString("core")}")
                    Text(DateFormat.getDateTimeInstance().format(Date(event.optLong("start"))))
                    Text("Exit reason: ${event.optString("exitReason", "unavailable")} • status/signal: ${event.optString("exitStatus", "unknown")}")
                    TextButton(onClick = { detail = Diagnostics.safeDetails(event) }) { Text("Inspect details") }
                }
            }
            item { DiagnosticCard("Device Information") { Text(Diagnostics.deviceInfo()) } }
            item {
                DiagnosticCard("Core Information") {
                    Text(sessions.firstOrNull { it.optString("nativeInfo").isNotBlank() }?.optString("nativeInfo")
                        ?: "Reported core identity and effective options appear after a core is launched. Catalogue labels are not native version verification.")
                    Text(inventory, style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                DiagnosticCard("Diagnostic Actions") {
                    Text("Arc keeps up to 12 sessions locally. Copy a report or save the ZIP through the share sheet. Review it, then paste the text or attach the ZIP to a GitHub issue with steps to reproduce. Nothing is uploaded automatically.")
                    OutlinedButton(enabled = !busy, onClick = ::copyReport) { Text("Copy Diagnostic Report") }
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse("https://github.com/Blink-Chase/arc-emulator/issues")))
                        }.onFailure { Toast.makeText(context, "Could not open GitHub", Toast.LENGTH_SHORT).show() }
                    }) { Text("Open GitHub Issues") }
                    Button(enabled = !busy, onClick = { frames = false; export = true }) { Text("Export Diagnostic Report") }
                    OutlinedButton(onClick = {
                        scope.launch { logs = withContext(Dispatchers.IO) { Diagnostics.detailedLogs() } }
                    }) { Text("View Detailed Logs") }
                    OutlinedButton(onClick = onLibraryChecks) { Text("Run Library Checks") }
                    TextButton(onClick = { clear = true }) { Text("Clear Diagnostic History") }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
            item {
                DiagnosticCard("Advanced") {
                    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide advanced options" else "Show advanced options") }
                    if (advanced) {
                        Row {
                            Switch(checked = advancedRecovery, onCheckedChange = {
                                advancedRecovery = it
                                context.getSharedPreferences(MainActivity.PREFS_NAME, android.content.Context.MODE_PRIVATE).edit().putBoolean(RECOVERY_ADVANCED, it).apply()
                            })
                            Text("Advanced recovery popup", Modifier.padding(start = 8.dp, top = 12.dp))
                        }
                        DeveloperTesting()
                    }
                }
            }
        }
    }
    if (export) AlertDialog(onDismissRequest = { export = false }, title = { Text("Export diagnostic report") },
        text = { Column {
            Text("Reports include device model, session times, core information and checkpoints. Review before sharing. Advanced frames add native library names and code offsets where available. Raw traces and memory stay local.")
            Row { Checkbox(checked = frames, onCheckedChange = { frames = it }); Text("Include advanced native frames", Modifier.padding(top = 12.dp)) }
        } }, confirmButton = { TextButton(onClick = ::exportReport) { Text("Open share sheet") } },
        dismissButton = { TextButton(onClick = { export = false }) { Text("Cancel") } })
    if (clear) AlertDialog(onDismissRequest = { clear = false }, title = { Text("Clear diagnostic history?") },
        text = { Text("Deletes diagnostic reports, logs and retained raw traces. ROMs, saves, save states, cores and settings are preserved. Current process identification remains for future crash recovery.") },
        confirmButton = { TextButton(onClick = {
            scope.launch { withContext(Dispatchers.IO) { Diagnostics.clear() }; refresh++; clear = false }
        }) { Text("Clear history") } }, dismissButton = { TextButton(onClick = { clear = false }) { Text("Cancel") } })
    val text = detail ?: logs
    if (text != null) AlertDialog(onDismissRequest = { detail = null; logs = null }, title = { Text(if (detail != null) "Session details" else "Local logs (may contain private paths)") },
        text = { SelectionContainer { LazyColumn(Modifier.heightIn(max = 500.dp)) {
            items(text.lineSequence().toList()) { Text(it, style = MaterialTheme.typography.bodySmall) }
        } } }, confirmButton = { TextButton(onClick = { detail = null; logs = null }) { Text("Close") } })
}

@Composable
private fun DiagnosticCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
