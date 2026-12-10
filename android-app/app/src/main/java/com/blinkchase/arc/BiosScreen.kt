package com.blinkchase.arc

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BiosScreen(storageDir: File, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val active = remember { AtomicBoolean(true) }
    fun ensureStopped() { check((context as? MainActivity)?.isEngineReady != true) { "Stop the game before changing system files" } }

    var results by remember(storageDir) { mutableStateOf(BiosManager.known(storageDir)) }
    var refresh by remember { mutableIntStateOf(0) }
    var force by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var selectedPath by rememberSaveable { mutableStateOf<String?>(null) }
    var inspected by remember { mutableStateOf<BiosManager.BiosCheckResult?>(null) }
    var remove by remember { mutableStateOf<BiosManager.BiosCheckResult?>(null) }
    var pending by remember { mutableStateOf<BiosManager.Staged?>(null) }
    var targetIdentity by remember { mutableStateOf("") }
    var replaceExisting by remember { mutableStateOf(false) }
    var removeIdentity by remember { mutableStateOf("") }
    var selectedFilterType by rememberSaveable { mutableStateOf("All") }

    val system = remember(storageDir) { File(storageDir, "system") }
    fun message(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    LaunchedEffect(storageDir, refresh) {
        do {
            checking = true
            val doForce = force; force = false
            try { results = withContext(Dispatchers.IO) { BiosManager.scanBiosFiles(storageDir, doForce) } }
            catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; message("Validation failed: ${e.message}") }
            finally { checking = false }
            delay(3000)
        } while (true)
    }

    DisposableEffect(Unit) { active.set(true); onDispose { active.set(false); pending?.file?.delete() } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val requested = results.firstOrNull { it.requirement.relativePath == selectedPath }?.requirement
        if (uri != null) scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO + NonCancellable) {
                    ensureStopped()
                    val req = requested ?: run {
                        val name = Utils.getFileName(context, uri) ?: error("Document has no filename")
                        require(name.isNotBlank() && name != "." && name != ".." && !name.contains('/') && !name.contains('\\')) { "Unsafe document filename" }
                        BiosManager.BIOS_REGISTRY.firstOrNull { it.fileName.equals(name, true) }
                            ?: BiosManager.BiosRequirement(Platform.UNKNOWN, name, "", "User system file; core compatibility unverified", true)
                    }
                    val stageDir = File(context.noBackupFilesDir, "bios-imports")
                    stageDir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86400000 }?.forEach { it.delete() }
                    val stream = context.contentResolver.openInputStream(uri) ?: error("Selected document cannot be opened")
                    val stage = BiosManager.stage(stageDir, req, stream)
                    try {
                        val target = File(system, req.relativePath)
                        targetIdentity = BiosManager.fingerprint(target)
                        replaceExisting = target.exists()
                        if (active.get()) pending = stage else stage.file.delete()
                    } catch (e: Exception) { stage.file.delete(); throw e }
                }
            } catch (e: Exception) { message("Import failed: ${e.message}") }
            finally { busy = false }
        }
        selectedPath = null
    }

    val filterOptions = remember(results) {
        listOf("All", "Required", "Optional") + results.map { it.requirement.platform.name }.distinct()
    }

    val filteredResults = remember(results, selectedFilterType) {
        when (selectedFilterType) {
            "All" -> results
            "Required" -> results.filter { !it.requirement.isOptional }
            "Optional" -> results.filter { it.requirement.isOptional }
            else -> results.filter { it.requirement.platform.name == selectedFilterType }
        }
    }

    val validCount = results.count { it.status == BiosManager.BiosStatus.VALID }
    val totalCount = results.size

    Scaffold(
        topBar = {
            ScreenHeader("BIOS Manager", Icons.AutoMirrored.Filled.ArrowBack, { if (!busy) onBack() }, actions = {
                FilledTonalButton(
                    onClick = { selectedPath = null; picker.launch(arrayOf("*/*")) },
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Import")
                }
            })
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).background(MaterialTheme.colorScheme.background)) {
            if (checking || busy) LinearProgressIndicator(Modifier.fillMaxWidth())

            LazyColumn(
                Modifier.weight(1f).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Spacer(Modifier.height(4.dp))
                    // Overview Summary Card
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text("System Directory", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    Text(system.absolutePath, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("Verified: $validCount / $totalCount files", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                OutlinedButton(
                                    onClick = { force = true; refresh++ },
                                    enabled = !busy && !checking,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Validate All", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }

                // Horizontally Scrollable Filter Chips (All, Required, Optional, Platforms)
                item {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        filterOptions.forEach { option ->
                            FilterChip(
                                selected = selectedFilterType == option,
                                onClick = { selectedFilterType = option },
                                label = { Text(option, style = MaterialTheme.typography.labelMedium) },
                                modifier = Modifier.height(34.dp)
                            )
                        }
                    }
                }

                items(filteredResults, key = { it.requirement.relativePath }) { result ->
                    val statusColor = when (result.status) {
                        BiosManager.BiosStatus.VALID -> Color(0xFF2E7D32)
                        BiosManager.BiosStatus.INVALID -> MaterialTheme.colorScheme.error
                        BiosManager.BiosStatus.MISSING -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.outline
                    }

                    ElevatedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Surface(
                                        color = statusColor.copy(alpha = 0.15f),
                                        shape = MaterialTheme.shapes.small
                                    ) {
                                        Box(Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) {
                                            Text(result.status.name, style = MaterialTheme.typography.labelSmall, color = statusColor, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Text(result.requirement.platform.name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.SemiBold)
                                }
                                Text(result.requirement.fileName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(result.requirement.description, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(result.requirement.relativePath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(4.dp))
                            Text(if (!result.checked) "Checking…" else result.detail,
                                color = if (result.status == BiosManager.BiosStatus.INVALID) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.bodySmall)

                            if (result.requirement.isOptional) {
                                Spacer(Modifier.height(2.dp))
                                Text("Optional for standard playback modes", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                            }

                            Spacer(Modifier.height(8.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                            Spacer(Modifier.height(6.dp))

                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { inspected = result }, enabled = !busy, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Inspect") }
                                TextButton(onClick = {
                                    scope.launch {
                                        busy = true
                                        try { inspected = withContext(Dispatchers.IO) { BiosManager.inspect(result.requirement, File(system, result.requirement.relativePath), true) }; refresh++ }
                                        finally { busy = false }
                                    }
                                }, enabled = !busy, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Verify") }
                                FilledTonalButton(onClick = { selectedPath = result.requirement.relativePath; picker.launch(arrayOf("*/*")) }, enabled = !busy, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp)) {
                                    Text("Import", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }

    // Inspect Dialog
    inspected?.let { result ->
        AlertDialog(
            onDismissRequest = { inspected = null },
            title = { Text(result.requirement.fileName) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Status: ${result.status} (${result.detail})", fontWeight = FontWeight.Bold)
                    Text("Path: ${File(system, result.requirement.relativePath).absolutePath}")
                    Text("Size: ${result.bytes} bytes")
                    Text("MD5 Hash: ${result.md5.ifEmpty { "Unavailable / Unhashed" }}")
                    Text("Expected: ${result.requirement.expectedMd5.ifEmpty { "Varies by version / optional" }}")
                }
            },
            confirmButton = {
                TextButton(onClick = { inspected = null }) { Text("Close") }
            },
            dismissButton = {
                if (result.actualPath != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            scope.launch { busy = true
                                try { val backup = withContext(Dispatchers.IO) { BiosManager.backup(storageDir, File(result.actualPath), false) }; message("Backup saved: ${backup.absolutePath}") }
                                catch (e: Exception) { message(e.message ?: "Backup failed") }
                                finally { busy = false }
                            }
                        }, enabled = !busy) { Text("Backup") }
                        TextButton(onClick = {
                            scope.launch { busy = true
                                try { removeIdentity = withContext(Dispatchers.IO) { BiosManager.fingerprint(File(result.actualPath)) }; remove = result; inspected = null }
                                catch (e: Exception) { message(e.message ?: "Unable to inspect file") }
                                finally { busy = false }
                            }
                        }, enabled = !busy, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Remove") }
                    }
                }
            }
        )
    }

    // Remove Confirmation Dialog
    remove?.let { result ->
        AlertDialog(
            onDismissRequest = { if (!busy) remove = null },
            title = { Text("Back up and remove ${result.requirement.fileName}?") },
            text = { Text("A verified copy will be saved to ${File(storageDir, "bios-backups").absolutePath} before removal. Only this file is removed from the core path.") },
            confirmButton = {
                Button(enabled = !busy, onClick = {
                    scope.launch { busy = true
                        try { withContext(Dispatchers.IO) { ensureStopped(); BiosManager.backup(storageDir, File(result.actualPath!!), true, removeIdentity) }; remove = null; refresh++; message("Backed up & removed successfully") }
                        catch (e: Exception) { message(e.message ?: "Removal failed") }
                        finally { busy = false }
                    }
                }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Remove") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { remove = null }) { Text("Cancel") } }
        )
    }

    // Pending Staged Import Dialog
    pending?.let { staged ->
        AlertDialog(
            onDismissRequest = { if (!busy) { staged.file.delete(); pending = null } },
            title = { Text(if (replaceExisting) "Replace Installed BIOS?" else "Install BIOS File?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Target: ${staged.requirement.relativePath}")
                    Text("Validation: ${staged.result.status} - ${staged.result.detail}")
                    Text("Size: ${staged.result.bytes} bytes")
                    Text("MD5: ${staged.result.md5}")
                    if (replaceExisting) {
                        Text("Existing file will be automatically backed up prior to replacement.", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            confirmButton = {
                Button(enabled = !busy, onClick = {
                    scope.launch { busy = true
                        try { withContext(Dispatchers.IO) { ensureStopped(); BiosManager.publish(storageDir, staged, targetIdentity) }; pending = null; refresh++; message("BIOS successfully installed") }
                        catch (e: Exception) { message("Install failed: ${e.message}") }
                        finally { busy = false }
                    }
                }) { Text(if (replaceExisting) "Back Up & Replace" else "Install") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { staged.file.delete(); pending = null }) { Text("Cancel") } }
        )
    }
}
