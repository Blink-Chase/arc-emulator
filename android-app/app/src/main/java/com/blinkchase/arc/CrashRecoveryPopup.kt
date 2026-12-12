package com.blinkchase.arc

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

const val RECOVERY_ADVANCED = "diagnostics_recovery_advanced"

/** Presented after Compose mounts, never during native/core initialization. */
@Composable
fun CrashRecoveryHost() {
    val owner = LocalLifecycleOwner.current
    var resume by remember { mutableIntStateOf(0) }
    var incident by remember { mutableStateOf<JSONObject?>(null) }
    var handled by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resume++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(resume) {
        // Android exit records may arrive after the first reopen. Refresh only prior
        // processes, preserving acknowledgement even if a late record upgrades certainty.
        for (wait in listOf(0L, 1000L, 3000L, 8000L, 15000L)) {
            if (handled) break
            delay(wait)
            val pending = withContext(Dispatchers.IO) {
                Diagnostics.refreshRecovery()
                Diagnostics.pendingRecovery()
            }
            if (!handled) incident = pending
        }
    }
    incident?.let { event ->
        CrashRecoveryDialog(event, onDismiss = {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { Diagnostics.acknowledgeRecovery(event.getString("id")) }
                    handled = true
                    incident = null
                } catch (_: Exception) {
                    Toast.makeText(context, "Could not save dismissal. Please try again.", Toast.LENGTH_LONG).show()
                }
            }
        })
    }
}

@Composable
fun CrashRecoveryDialog(event: JSONObject, preview: Boolean = false, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE) }
    val advanced = rememberSaveable(event.optString("id")) { prefs.getBoolean(RECOVERY_ADVANCED, false) }
    var details by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun report(copy: Boolean) {
        busy = true
        scope.launch {
            try {
                if (copy) {
                    val text = withContext(Dispatchers.IO) { Diagnostics.copyableReport() }
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Arc diagnostic report", text))
                    Toast.makeText(context, "Sanitized report copied", Toast.LENGTH_SHORT).show()
                } else {
                    val file = withContext(Dispatchers.IO) { Diagnostics.export(false) }
                    Diagnostics.share(context, file)
                }
            } catch (_: Exception) {
                Toast.makeText(context, "Could not prepare diagnostic report", Toast.LENGTH_LONG).show()
            } finally { busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        modifier = Modifier.widthIn(max = 680.dp),
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.BugReport,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
                Text(
                    text = RecoveryPolicy.heading(event.optString("diagnosticTestId"), preview),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                IconButton(enabled = !busy, onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Dismiss recovery popup")
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Description card
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (preview) {
                            Text("Preview only. No crash occurred and no incident has been added. Report actions export existing diagnostic history.", style = MaterialTheme.typography.bodyMedium)
                        } else if (event.optString("diagnosticTestId").isNotBlank()) {
                            Text("A developer crash test was requested in the previous process. This is a diagnostic test, not a game compatibility result.", style = MaterialTheme.typography.bodyMedium)
                        } else {
                            Text("The previous Arc session ended unexpectedly. You can copy or share a diagnostic report. Your game will not restart automatically.", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }

                // Metadata Card
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MetadataRow(label = "Classification", value = event.optString("status", "Unexpected Exit (unverified)"))
                        MetadataRow(label = "Recovery", value = event.optString("recovery", "No matching Android exit record; cause unverified"))
                        if (event.optString("game").isNotBlank()) {
                            MetadataRow(label = "Game", value = event.optString("game"))
                        }
                        MetadataRow(label = "Core", value = event.optString("core", "unavailable"))
                        MetadataRow(label = "Last checkpoint", value = event.optString("nativeCheckpoint", event.optString("checkpoint", "unavailable")))

                        if (advanced) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
                            MetadataRow(label = "Session", value = event.optString("id"), isSmall = true)
                            if (event.optString("diagnosticTestId").isNotBlank()) {
                                MetadataRow(label = "Test ID", value = event.optString("diagnosticTestId"), isSmall = true)
                            }
                            MetadataRow(label = "Android reason", value = "${event.optString("exitReason", "unavailable")}; status/signal: ${event.optString("exitStatus", "unknown")}", isSmall = true)
                            MetadataRow(label = "Last success", value = event.optString("lastSuccessfulCheckpoint", "unavailable"), isSmall = true)
                            Text(
                                text = event.optString("traceSummary", "No Android trace available. A missing tombstone does not exclude a crash."),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Text(
                    text = "Review the report before posting to GitHub. It includes device and core details. Game labels, private paths and raw traces stay local.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (busy) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(32.dp))
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            enabled = !busy,
                            onClick = { report(true) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy Report")
                        }
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { report(false) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share Report")
                        }
                    }
                    if (advanced) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                enabled = !busy,
                                onClick = {
                                    scope.launch { details = withContext(Dispatchers.IO) { Diagnostics.safeDetails(event) } }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("View Details")
                            }
                            OutlinedButton(
                                enabled = !busy,
                                onClick = onDismiss,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Dismiss")
                            }
                        }
                    }
                }
            }
        }
    )
    details?.let { text ->
        AlertDialog(
            onDismissRequest = { details = null },
            modifier = Modifier.widthIn(max = 680.dp),
            title = { Text("Recovery details") },
            text = { SelectionContainer { Text(text, Modifier.verticalScroll(rememberScrollState())) } },
            confirmButton = { TextButton(onClick = { details = null }) { Text("Close") } }
        )
    }
}

@Composable
private fun MetadataRow(label: String, value: String, isSmall: Boolean = false) {
    val style = if (isSmall) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = style,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.4f)
        )
        Text(
            text = value,
            style = style,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.6f)
        )
    }
}
