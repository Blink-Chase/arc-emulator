package com.blinkchase.arc

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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
    var detailEvent by remember { mutableStateOf<JSONObject?>(null) }
    var logs by remember { mutableStateOf<String?>(null) }
    var clear by remember { mutableStateOf(false) }
    var export by remember { mutableStateOf(false) }
    var frames by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var advancedRecovery by remember {
        mutableStateOf(context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE).getBoolean(RECOVERY_ADVANCED, false))
    }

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
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Arc diagnostic report", report))
                Toast.makeText(context, "Sanitized report copied. Review before sharing.", Toast.LENGTH_LONG).show()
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

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenHeader("Diagnostics", Icons.AutoMirrored.Filled.ArrowBack, onBack)

        LazyColumn(
            Modifier.weight(1f).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { Spacer(Modifier.height(4.dp)) }

            item {
                DiagnosticCard(title = "Recent Session", icon = Icons.Default.History) {
                    if (recent == null) {
                        Text("No diagnostic sessions recorded yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        if (recent.optString("game").isNotBlank()) {
                            Text(recent.optString("game"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        Text("${recent.optString("console")} • ${recent.optString("core")}", style = MaterialTheme.typography.bodyMedium)
                        Text(DateFormat.getDateTimeInstance().format(Date(recent.optLong("start"))), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                        Spacer(Modifier.height(4.dp))
                        SessionStatusBadge(recent.optString("status"))
                        Spacer(Modifier.height(4.dp))

                        Text("Last successful checkpoint: ${recent.optString("lastSuccessfulCheckpoint", "session_created")}", style = MaterialTheme.typography.bodySmall)
                        Text("Last operation: ${recent.optString("nativeCheckpoint", recent.optString("checkpoint"))}", style = MaterialTheme.typography.bodySmall)

                        Text(
                            "Game titles stay local and are omitted from exports. Checkpoints locate an operation; they do not prove a crash cause.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )

                        Spacer(Modifier.height(4.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = {
                                detailEvent = recent
                                detail = Diagnostics.safeDetails(recent)
                            }) {
                                Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Inspect details")
                            }
                        }
                    }
                }
            }

            item {
                DiagnosticCard(title = "Audio Performance", icon = Icons.Default.GraphicEq) {
                    Text(
                        "Optional sampled counters, recorded every five seconds during playback. Callback gaps and blocking writes alone do not prove an underrun.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Switch(
                            checked = audioEnabled,
                            onCheckedChange = { enabled -> (context as? MainActivity)?.setAudioDiagnostics(enabled) }
                        )
                        Text("Enable audio diagnostics", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                    if (audioSummary.isNotBlank()) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                        ) {
                            Text(audioSummary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                        }
                    }
                }
            }

            val history = sessions.filter {
                it !== recent && it.optString("console") != "Application" && it.optString("status") in setOf("Completed", "Cancelled", "Failed to start")
            }
            if (history.isNotEmpty()) {
                item {
                    Text("Previous Game Sessions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
                }
                items(history) { event ->
                    DiagnosticCard(title = event.optString("game").ifBlank { event.optString("console") }) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("${event.optString("console")} • ${event.optString("core")}", style = MaterialTheme.typography.bodyMedium)
                            SessionStatusBadge(event.optString("status"))
                        }
                        Text(DateFormat.getDateTimeInstance().format(Date(event.optLong("start"))), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = {
                                detailEvent = event
                                detail = Diagnostics.safeDetails(event)
                            }) {
                                Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Inspect details")
                            }
                        }
                    }
                }
            }

            item {
                Text("Crash History", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
            }
            val events = sessions.filter {
                val state = it.optString("status")
                state.isNotBlank() && state != "Active" && state != "Completed" && state != "Cancelled" && state != "Failed to start"
            }
            if (events.isEmpty()) {
                item {
                    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))) {
                        Box(Modifier.padding(16.dp)) {
                            Text("No recorded crashes or unexpected exits.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                items(events) { event ->
                    DiagnosticCard(title = event.optString("status"), icon = Icons.Default.Warning) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("${event.optString("console")} • ${event.optString("core")}", style = MaterialTheme.typography.bodyMedium)
                            SessionStatusBadge(event.optString("status"))
                        }
                        Text(DateFormat.getDateTimeInstance().format(Date(event.optLong("start"))), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "Exit reason: ${event.optString("exitReason", "unavailable")} • status/signal: ${event.optString("exitStatus", "unknown")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = {
                                detailEvent = event
                                detail = Diagnostics.safeDetails(event)
                            }) {
                                Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Inspect details")
                            }
                        }
                    }
                }
            }

            item {
                DiagnosticCard(title = "Device Information", icon = Icons.Default.Smartphone) {
                    Text(Diagnostics.deviceInfo(), style = MaterialTheme.typography.bodySmall)
                }
            }

            item {
                DiagnosticCard(title = "Core Information", icon = Icons.Default.Extension) {
                    Text(
                        sessions.firstOrNull { it.optString("nativeInfo").isNotBlank() }?.optString("nativeInfo")
                            ?: "Reported core identity and effective options appear after a core is launched. Catalogue labels are not native version verification.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(inventory, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            item {
                DiagnosticCard(title = "Diagnostic Actions", icon = Icons.Default.Build) {
                    Text(
                        "Arc keeps up to 12 sessions locally. Copy a report or save the ZIP through the share sheet. Review it, then paste the text or attach the ZIP to a GitHub issue with steps to reproduce. Nothing is uploaded automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(enabled = !busy, onClick = ::copyReport, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Copy Report")
                            }
                            Button(enabled = !busy, onClick = { frames = false; export = true }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Export Report")
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { scope.launch { logs = withContext(Dispatchers.IO) { Diagnostics.detailedLogs() } } },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("View Logs")
                            }
                            OutlinedButton(onClick = onLibraryChecks, modifier = Modifier.weight(1f)) {
                                Text("Library Checks")
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Blink-Chase/arc-emulator/issues")))
                                }.onFailure { Toast.makeText(context, "Could not open GitHub", Toast.LENGTH_SHORT).show() }
                            }) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("GitHub Issues")
                            }
                            TextButton(onClick = { clear = true }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Clear History")
                            }
                        }
                    }
                }
            }

            item {
                DiagnosticCard(title = "Advanced", icon = Icons.Default.Tune) {
                    TextButton(onClick = { advanced = !advanced }) {
                        Text(if (advanced) "Hide advanced options" else "Show advanced options")
                    }
                    if (advanced) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(
                                checked = advancedRecovery,
                                onCheckedChange = {
                                    advancedRecovery = it
                                    context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(RECOVERY_ADVANCED, it).apply()
                                }
                            )
                            Text("Advanced recovery popup", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                        Spacer(Modifier.height(8.dp))
                        DeveloperTesting()
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (export) {
        AlertDialog(
            onDismissRequest = { export = false },
            title = { Text("Export Diagnostic Report") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Reports include device model, session times, core information and checkpoints. Review before sharing. Advanced frames add native library names and code offsets where available. Raw traces and memory stay local.")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = frames, onCheckedChange = { frames = it })
                        Text("Include advanced native frames", Modifier.padding(start = 8.dp))
                    }
                }
            },
            confirmButton = { Button(onClick = ::exportReport) { Text("Open Share Sheet") } },
            dismissButton = { TextButton(onClick = { export = false }) { Text("Cancel") } }
        )
    }

    if (clear) {
        AlertDialog(
            onDismissRequest = { clear = false },
            title = { Text("Clear Diagnostic History?") },
            text = { Text("Deletes diagnostic reports, logs and retained raw traces. ROMs, saves, save states, cores and settings are preserved. Current process identification remains for future crash recovery.") },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch { withContext(Dispatchers.IO) { Diagnostics.clear() }; refresh++; clear = false }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Clear History") }
            },
            dismissButton = { TextButton(onClick = { clear = false }) { Text("Cancel") } }
        )
    }

    // Inspect Details Dialog (Session Details or Local Logs)
    val textToDisplay = detail ?: logs
    if (textToDisplay != null) {
        val isSessionDetail = detail != null
        AlertDialog(
            onDismissRequest = { detail = null; detailEvent = null; logs = null },
            modifier = Modifier.widthIn(max = 680.dp),
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (isSessionDetail) Icons.Default.Info else Icons.Default.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = if (isSessionDetail) "Session Details" else "Local Logs",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { detail = null; detailEvent = null; logs = null }) {
                        Icon(Icons.Default.Close, contentDescription = "Close dialog")
                    }
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!isSessionDetail) {
                        Text(
                            "Local logs may contain private directory paths. Review before sharing outside the app.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }

                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth().weight(1f)
                    ) {
                        SelectionContainer {
                            Column(
                                modifier = Modifier
                                    .padding(12.dp)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                Text(
                                    text = textToDisplay,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isSessionDetail) {
                        Button(
                            enabled = !busy,
                            onClick = { copyReport() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copy Report")
                        }
                        OutlinedButton(
                            enabled = !busy,
                            onClick = {
                                detail = null
                                detailEvent = null
                                export = true
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Export Report")
                        }
                    } else {
                        Button(
                            enabled = !busy,
                            onClick = {
                                context.getSystemService(ClipboardManager::class.java)
                                    ?.setPrimaryClip(ClipData.newPlainText("Arc local logs", textToDisplay))
                                Toast.makeText(context, "Local logs copied to clipboard", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copy Logs")
                        }
                        OutlinedButton(
                            onClick = { detail = null; detailEvent = null; logs = null },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Close")
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun SessionStatusBadge(status: String) {
    val statusColor = when (status) {
        "Completed" -> Color(0xFF2E7D32)
        "Active" -> MaterialTheme.colorScheme.primary
        "Cancelled" -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.error
    }
    Surface(
        color = statusColor.copy(alpha = 0.15f),
        shape = MaterialTheme.shapes.extraSmall
    ) {
        Box(Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) {
            Text(status, style = MaterialTheme.typography.labelSmall, color = statusColor, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun DiagnosticCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) {
                    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            content()
        }
    }
}
