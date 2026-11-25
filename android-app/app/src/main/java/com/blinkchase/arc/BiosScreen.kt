package com.blinkchase.arc

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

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
    val system = remember(storageDir) { File(storageDir, "system") }
    fun message(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    // Initial cached values draw immediately; cheap named-file metadata checks invalidate hashes.
    // Poll only while this page exists. No recursive scan, frame logging or background service.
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
                // Complete staging ownership transfer even if navigation cancels this coroutine.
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
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenHeader("BIOS Manager", Icons.AutoMirrored.Filled.ArrowBack, { if (!busy) onBack() }, actions = {
            TextButton(onClick = { selectedPath = null; picker.launch(arrayOf("*/*")) }, enabled = !busy) { Text("Import file") }
        })
        if (checking || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text("Core system directory: ${system.absolutePath}", style = MaterialTheme.typography.bodySmall)
                Text("Nintendo DS: all three files are optional in standard DS mode for legacy melonDS, melonDS DS and DeSmuME. Missing files may use core replacements. External files in DeSmuME require its Use External BIOS/Firmware option; Arc preserves the registered option. Restart the game after changes.", style = MaterialTheme.typography.bodySmall)
                Text("DSi mode is different: external DSi BIOS, firmware and NAND are required. These DS entries do not configure DSi mode.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { force = true; refresh++ }, enabled = !busy && !checking) { Text("Refresh & validate all") }
            }
            item { Text("Nintendo DS and console firmware", style = MaterialTheme.typography.titleMedium) }
            items(results, key = { it.requirement.relativePath }) { result ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${result.requirement.platform} · ${result.requirement.description}", style = MaterialTheme.typography.titleSmall)
                        Text(result.requirement.relativePath)
                        Text(if (!result.checked) "Checking…" else "${result.status}: ${result.detail}",
                            color = if (result.status == BiosManager.BiosStatus.INVALID) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodySmall)
                        if (result.requirement.isOptional) Text("Optional for supported standard modes", style = MaterialTheme.typography.labelSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { selectedPath = result.requirement.relativePath; picker.launch(arrayOf("*/*")) }, enabled = !busy) { Text("Import") }
                            TextButton(onClick = { inspected = result }, enabled = !busy) { Text("Inspect") }
                            TextButton(onClick = {
                                scope.launch {
                                    busy = true
                                    try { inspected = withContext(Dispatchers.IO) { BiosManager.inspect(result.requirement, File(system, result.requirement.relativePath), true) }; refresh++ }
                                    finally { busy = false }
                                }
                            }, enabled = !busy) { Text("Validate") }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }
    inspected?.let { result ->
        AlertDialog(onDismissRequest = { inspected = null }, title = { Text(result.requirement.fileName) }, text = {
            Column {
                Text("${result.status}: ${result.detail}")
                Text("Core lookup: ${File(system, result.requirement.relativePath).absolutePath}")
                Text("Bytes: ${result.bytes}\nMD5: ${result.md5.ifEmpty { "Unavailable" }}\nReference: ${result.requirement.expectedMd5.ifEmpty { "Varies / not universal" }}")
                if (result.actualPath != null) {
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
                    }, enabled = !busy) { Text("Backup & remove from core directory") }
                }
            }
        }, confirmButton = { TextButton(onClick = { inspected = null }) { Text("Close") } })
    }
    remove?.let { result ->
        AlertDialog(onDismissRequest = { if (!busy) remove = null }, title = { Text("Back up and remove ${result.requirement.fileName}?") },
            text = { Text("A verified copy is retained in ${File(storageDir, "bios-backups").absolutePath}. Only this selected BIOS file is removed from its core lookup path. Saves and cores are unchanged.") },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                scope.launch { busy = true
                    try { withContext(Dispatchers.IO) { ensureStopped(); BiosManager.backup(storageDir, File(result.actualPath!!), true, removeIdentity) }; remove = null; refresh++; message("Backup saved; optional file removed") }
                    catch (e: Exception) { message(e.message ?: "Removal failed") }
                    finally { busy = false }
                }
            }) { Text("Backup & remove") } }, dismissButton = { TextButton(enabled = !busy, onClick = { remove = null }) { Text("Cancel") } })
    }
    pending?.let { staged ->
        AlertDialog(onDismissRequest = { if (!busy) { staged.file.delete(); pending = null } }, title = { Text(if (replaceExisting) "Replace installed BIOS?" else "Install BIOS?") },
            text = { Text("${staged.requirement.relativePath}\n${staged.result.status}: ${staged.result.detail}\n${staged.result.bytes} bytes\nMD5: ${staged.result.md5}\nExisting files are backed up before replacement. Unverified files are not certified as genuine.") },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                scope.launch { busy = true
                    try { withContext(Dispatchers.IO) { ensureStopped(); BiosManager.publish(storageDir, staged, targetIdentity) }; pending = null; refresh++; message("BIOS installed") }
                    catch (e: Exception) { message("Install failed: ${e.message}") }
                    finally { busy = false }
                }
            }) { Text(if (replaceExisting) "Back up & replace" else "Install") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { staged.file.delete(); pending = null }) { Text("Cancel") } })
    }
}
