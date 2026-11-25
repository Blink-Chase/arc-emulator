package com.blinkchase.arc

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** No counterpart to this JNI declaration or crash code is compiled into Release. */
internal object DebugCrashTrigger {
    init { System.loadLibrary("arc_native") }
    fun ensureLoaded() = Unit
    external fun abortForDiagnosticTest()
}

@Composable
fun DeveloperTesting(inGame: Boolean = false) {
    val context = LocalContext.current
    var confirmation by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column {
        Text("Developer Testing", style = MaterialTheme.typography.titleMedium)
        Text(if (inGame) "Tests retain this game's diagnostic session. Unsaved progress can be lost." else
            "Debug build only. A confirmed test closes Arc; manually reopen it to verify recovery.")
        OutlinedButton(enabled = !busy, onClick = { confirmation = "native_abort" }, modifier = Modifier.fillMaxWidth()) { Text("Simulate Native Crash") }
        OutlinedButton(enabled = !busy, onClick = { confirmation = "java_main" }, modifier = Modifier.fillMaxWidth()) { Text("Simulate Java Crash") }
        TextButton(enabled = !busy, onClick = { preview = true }) { Text("Preview Recovery Popup") }
        failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    confirmation?.let { kind ->
        AlertDialog(onDismissRequest = { if (!busy) confirmation = null },
            title = { Text(if (kind == "native_abort") "Simulate native SIGABRT?" else "Simulate uncaught Java exception?") },
            text = { Text("Arc will intentionally crash after persisting a unique test marker. Manually reopen Arc to check recovery. No BIOS, core, cartridge save or save-state files will be written by this test. Unsaved game progress can be lost.") },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        // Load JNI first so a loading error cannot leave an armed test.
                        if (kind == "native_abort") DebugCrashTrigger.ensureLoaded()
                        if (inGame) (context as? MainActivity)?.pauseGame()
                        val id = withContext(Dispatchers.IO) { Diagnostics.markDiagnosticTest(kind) }
                        // Posting outside this coroutine is essential: this must be an
                        // uncaught exception on the Android main Looper, not a caught job.
                        Handler(Looper.getMainLooper()).post {
                            if (kind == "native_abort") DebugCrashTrigger.abortForDiagnosticTest()
                            else throw IllegalStateException("Arc diagnostic test crash id=$id")
                        }
                    } catch (e: Exception) {
                        failure = "Crash test cancelled: ${DiagnosticPolicy.redact(e.message.orEmpty())}"
                        busy = false
                        confirmation = null
                    } catch (_: UnsatisfiedLinkError) {
                        failure = "Crash test unavailable: debug native entry point could not load."
                        busy = false
                        confirmation = null
                    }
                }
            }) { Text("Crash Arc") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { confirmation = null }) { Text("Cancel") } })
    }
    if (preview) {
        val event = remember { JSONObject().put("id", "preview-only").put("status", "Preview — no crash recorded")
            .put("core", "Preview").put("checkpoint", "preview_only") }
        CrashRecoveryDialog(event, preview = true, onDismiss = { preview = false })
    }
}
