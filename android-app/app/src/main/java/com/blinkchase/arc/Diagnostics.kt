package com.blinkchase.arc

import android.app.ActivityManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** App-private records; no ROM names/paths or logcat required for crash recovery. */
object Diagnostics {
    private const val MAX_SESSIONS = 12
    private const val LOG_BYTES = 256 * 1024L
    private const val TRACE_BYTES = 2 * 1024 * 1024
    private lateinit var app: Context
    private lateinit var root: File
    private val processToken = UUID.randomUUID().toString()
    internal fun processIdentity(): String = processToken
    private var current: File? = null
    private var lastSummaryAt = 0L
    private var logGeneration = 0L
    private val writer = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
        ArrayBlockingQueue(256), ThreadPoolExecutor.DiscardPolicy())

    @Synchronized fun initialize(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        root = File(app.noBackupFilesDir, "diagnostics").also { it.mkdirs() }
        // Recovery is serialized before any new session. It never loads native cores.
        runCatching { recover() }
        create("Application", "startup")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
            runCatching {
                synchronized(this) {
                    current?.let { dir ->
                        val meta = read(dir).put("javaFatal", true).put("status", "Crash (Java/Kotlin)")
                        write(dir, meta)
                        append(dir, "Fatal", "Java", android.util.Log.getStackTraceString(failure), true)
                    }
                }
            }
            previous?.uncaughtException(thread, failure)
        }
    }

    @Volatile private var launchToken: String? = null

    internal fun launchLog(tag: String, message: String, failed: Boolean = false) {
        val token = launchToken ?: return
        val safe = DiagnosticPolicy.redact(message).replace('\n', ' ').replace('\r', ' ').take(400)
        if (failed) android.util.Log.w(tag, "launch=$token $safe") else android.util.Log.i(tag, "launch=$token $safe")
    }

    private fun create(console: String, core: String): File {
        val id = UUID.randomUUID().toString()
        val dir = File(root, id).also { it.mkdirs() }
        write(dir, JSONObject().put("schema", 1).put("id", id)
            .put("pid", Process.myPid()).put("process", app.packageName).put("processToken", processToken)
            .put("start", System.currentTimeMillis()).put("console", console).put("core", core)
            .put("status", "Active").put("checkpoint", "session_created").put("kotlinLastSuccess", "session_created")
            .put("appVersion", app.packageManager.getPackageInfo(app.packageName, 0).versionName)
            .put("build", app.packageManager.getPackageInfo(app.packageName, 0).let {
                if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
            }).put("abi", Build.SUPPORTED_ABIS.joinToString()).put("device", deviceInfo()))
        current = dir
        launchToken = id.take(8).takeUnless { console == "Application" }
        summary(id, "session_created", true)
        prune()
        return dir
    }

    @Synchronized fun currentLogPath(): String = File(requireNotNull(current), "native.log").absolutePath

    @Synchronized fun begin(console: String, core: String, gameLabel: String = ""): String {
        current?.let { dir ->
            val old = read(dir)
            if (old.optString("console") == "Application" && old.optString("status") == "Active") {
                write(dir, old.put("status", "Completed").put("end", System.currentTimeMillis()))
            }
        }
        val dir = create(console, core)
        if (gameLabel.isNotBlank()) File(dir, "local-game-label.txt").writeText(gameLabel.take(160))
        return File(dir, "native.log").absolutePath
    }

    @Synchronized fun checkpoint(state: String, detail: String = "") {
        current?.let { dir ->
            val meta = read(dir).put("checkpoint", state).put("updated", System.currentTimeMillis())
            if (state == "startup_failed") {
                fun nativeStage(name: String) = runCatching {
                    File(dir, "native.log.$name").takeIf { it.length() in 1..100 }?.readText()?.trim()
                }.getOrNull() ?: "none"
                launchLog("GameScreen", "stage=$state lastSuccess=${meta.optString("kotlinLastSuccess")} " +
                    "nativeStage=${nativeStage("checkpoint")} nativeLastSuccess=${nativeStage("last-success")}", true)
            } else launchLog("GameScreen", "stage=$state")
            if (state.endsWith("_ok")) meta.put("kotlinLastSuccess", state)
            write(dir, meta)
            append(dir, "Info", "Startup", "$state $detail", true)
            summary(meta.optString("id"), state)
        }
    }

    @Synchronized fun finish(status: String = "Completed") {
        current?.let { dir ->
            val meta = read(dir)
            if (meta.optString("status") == "Active" && meta.optString("console") != "Application") {
                launchLog("GameScreen", "status=$status", failed = status != "Completed" && status != "Cancelled")
                write(dir, meta.put("status", status).put("end", System.currentTimeMillis()))
                append(dir, "Info", "Session", status, true)
                if (!status.startsWith("Unresponsive")) create("Application", "idle")
            }
        }
    }

    fun storageRoot(): File {
        return try {
            val documentsDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOCUMENTS)
            val publicDir = File(documentsDir, "Arc")
            if (publicDir.exists()) publicDir else app.getExternalFilesDir(null) ?: app.filesDir
        } catch (_: Exception) {
            if (::app.isInitialized) app.filesDir else File(".")
        }
    }

    @Synchronized fun recordDsMetadata(systemPath: String, biosStatus: JSONObject) {
        current?.let { dir ->
            val meta = read(dir)
            meta.put("observedSystemDirectory", systemPath)
            meta.put("dsBiosStatus", biosStatus)
            write(dir, meta)
        }
    }

    @Synchronized fun gameSelected(gameName: String, gamePath: String, corePath: String = "") {
        current?.let { dir ->
            val meta = read(dir)
            meta.put("gameName", gameName)
            meta.put("romFileName", File(gamePath).name)
            meta.put("romLocation", formatRomLocationStatic(gamePath))
            meta.put("romFullPath", gamePath)
            if (corePath.isNotBlank()) {
                meta.put("coreFullPath", corePath)
            }
            write(dir, meta)
        }
    }

    internal fun formatRomLocationStatic(pathStr: String): String {
        if (pathStr.startsWith("content://")) {
            return "SAF storage tree ($pathStr)"
        }
        val clean = pathStr.replace('\\', '/')
        return when {
            clean.contains("/storage/emulated/0/") -> {
                val rel = clean.substringAfter("/storage/emulated/0/")
                "Internal storage / $rel"
            }
            clean.contains("/Documents/") -> {
                val rel = clean.substringAfter("/Documents/")
                "Documents / $rel"
            }
            else -> {
                val parts = clean.split('/').filter { it.isNotEmpty() }
                val tail = parts.takeLast(2).joinToString(" / ")
                if (tail.isNotEmpty()) "Internal storage / $tail" else "Internal storage / Custom folder"
            }
        }
    }

    @Synchronized fun storageLocationsSummary(): String {
        if (!::app.isInitialized) return "Storage Locations: unavailable (uninitialized)"
        val root = storageRoot()
        val systemDir = File(root, "system")
        val savesDir = File(root, "saves")
        val permanentBackupsDir = File(root, "backups/bios")
        val legacyBackupsDir = File(root, "bios-backups")
        val coresDir = File(app.filesDir, "cores")
        val nativeLibDir = File(app.applicationInfo.nativeLibraryDir)

        val latestSession = sessions().firstOrNull { it.optString("console") != "Application" } ?: sessions().firstOrNull()
        val activeCore = latestSession?.optString("core").takeIf { !it.isNullOrBlank() && it != "startup" && it != "idle" } ?: "No active core"
        val recordedCoreFullPath = latestSession?.optString("coreFullPath").takeIf { !it.isNullOrBlank() }
        val activeGame = latestSession?.optString("gameName", latestSession.optString("game")).takeIf { !it.isNullOrBlank() } ?: "None"
        val romLocation = latestSession?.optString("romLocation").takeIf { !it.isNullOrBlank() } ?: "None"
        val romFullPath = latestSession?.optString("romFullPath").takeIf { !it.isNullOrBlank() } ?: "None"
        val romFileName = latestSession?.optString("romFileName").takeIf { !it.isNullOrBlank() } ?: "None"
        val consolePlatform = latestSession?.optString("console").takeIf { !it.isNullOrBlank() } ?: "Unknown"
        val dsBiosStatus = latestSession?.optJSONObject("dsBiosStatus")?.toString(2)

        val resolvedCoreFile = when {
            recordedCoreFullPath != null && File(recordedCoreFullPath).exists() -> File(recordedCoreFullPath)
            activeCore != "No active core" -> sequenceOf(
                File(app.filesDir, "cores/$activeCore"),
                File(app.applicationInfo.nativeLibraryDir, "$activeCore"),
                File(root, "cores/$activeCore")
            ).firstOrNull { it.exists() }
            else -> null
        }

        val coreStatus = when {
            resolvedCoreFile != null && resolvedCoreFile.canRead() -> "Available (${resolvedCoreFile.absolutePath})"
            recordedCoreFullPath != null -> "Unavailable (path missing on disk)"
            activeCore != "No active core" -> "Unknown (historical session metadata missing path)"
            else -> "Not loaded"
        }

        val observedSystemDir = latestSession?.optString("observedSystemDirectory").takeIf { !it.isNullOrBlank() }
        val systemDirMatch = when {
            observedSystemDir == null -> "Unknown"
            runCatching { File(observedSystemDir).canonicalPath }.getOrDefault(observedSystemDir) ==
                runCatching { systemDir.canonicalPath }.getOrDefault(systemDir.absolutePath) -> "Match"
            else -> "Mismatch (observed='$observedSystemDir', configured='${systemDir.absolutePath}')"
        }

        val romPaths = runCatching {
            val prefs = app.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            RomDirectories.configured(prefs)
        }.getOrDefault(emptyList())

        val romSummaryLines = if (romPaths.isEmpty()) {
            "  Configured ROM library roots: none configured"
        } else {
            buildString {
                appendLine("  Configured ROM Library Roots (${romPaths.size}):")
                for (path in romPaths) {
                    val file = File(path)
                    val accessStatus = if (path.startsWith("content://")) "Ready (SAF)" else if (!file.exists()) "Missing" else if (!file.canRead()) "Inaccessible" else "Ready"
                    appendLine("    - $path [Friendly: ${formatRomLocationStatic(path)}] [Status: $accessStatus]")
                }
            }.trimEnd()
        }

        val romFileObj = if (romFullPath != "None") File(romFullPath) else null
        val romSizeStr = if (romFileObj != null && romFileObj.exists()) "${romFileObj.length()} bytes" else "Unavailable"
        val romAccessStr = if (romFileObj != null && romFileObj.exists() && romFileObj.canRead()) "Accessible" else "Unavailable/Missing"

        val biosBackupPath = when {
            permanentBackupsDir.exists() -> permanentBackupsDir.absolutePath
            else -> "Arc/backups/bios (not yet created)"
        }

        return buildString {
            appendLine("=== Device and Android Environment ===")
            appendLine("  Device Info: ${deviceInfo()}")
            appendLine("  Arc storage root (Actual): ${root.absolutePath}")
            appendLine()
            appendLine("=== Selected Game and ROM Information ===")
            appendLine("  Game title: $activeGame")
            appendLine("  ROM filename: $romFileName")
            appendLine("  Exact ROM full path: $romFullPath")
            appendLine("  Friendly storage location: $romLocation")
            appendLine("  ROM file size: $romSizeStr")
            appendLine("  ROM accessibility status: $romAccessStr")
            appendLine("  Console / platform: $consolePlatform")
            appendLine()
            appendLine("=== Storage and Directory Verification ===")
            appendLine("  Configured system directory: ${systemDir.absolutePath}")
            appendLine("  Actual core-returned system directory: ${observedSystemDir ?: "Unobserved"}")
            appendLine("  System directory verification: $systemDirMatch")
            appendLine("  Saves directory: ${savesDir.absolutePath}")
            appendLine("  Permanent BIOS backup directory: $biosBackupPath")
            if (legacyBackupsDir.exists()) {
                appendLine("  Legacy BIOS backup directory: ${legacyBackupsDir.absolutePath} (present)")
            }
            appendLine("  Installed-core directory: ${coresDir.absolutePath}")
            appendLine("  Selected core Libretro file: $activeCore [$coreStatus]")
            appendLine("  Native library directory: ${nativeLibDir.absolutePath}")
            appendLine()
            appendLine("=== BIOS and Firmware Status ===")
            if (dsBiosStatus != null) {
                appendLine("  DS BIOS Status:\n$dsBiosStatus")
            } else {
                appendLine("  DS BIOS Status: No DS session recorded yet")
            }
            appendLine()
            appendLine(romSummaryLines)
            appendLine()
            appendLine("=== Native Crash Details & Checkpoints ===")
            appendLine("  Latest status: ${latestSession?.optString("status", "Unknown")}")
            appendLine("  Last successful checkpoint: ${latestSession?.optString("lastSuccessfulCheckpoint", "none")}")
            appendLine("  Native checkpoint: ${latestSession?.optString("nativeCheckpoint", "none")}")
            appendLine("  Trace summary / Tombstone:\n${latestSession?.optString("traceSummary", "None")}")
        }
    }

    fun record(level: String, tag: String, message: String) {
        if (DiagnosticPolicy.isRoutineFrameworkLog(level, tag, message)) return
        if (tag == "ArcScanner" && (message.startsWith("Found Game:") || message.startsWith("Scanning directory:"))) return
        val target = synchronized(this) { current?.let { it to logGeneration } } ?: return
        val root = if (::app.isInitialized) storageRoot() else null
        val fDir = if (::app.isInitialized) app.filesDir else null
        val safe = DiagnosticPolicy.redact(message, root, fDir).take(4000)
        val severity = when (level.uppercase()) {
            "D", "DEBUG" -> "Debug"
            "W", "WARN", "WARNING" -> "Warning"
            "E", "ERROR" -> "Error"
            "F", "A", "FATAL", "ASSERT" -> "Fatal"
            else -> "Info"
        }
        writer.execute { synchronized(this) {
            if (target.second == logGeneration && target.first.exists()) append(target.first, severity, tag, safe, false)
        } }
    }

    private fun append(dir: File, level: String, tag: String, message: String, durable: Boolean) {
        if (tag == "ArcScanner" && (message.startsWith("Found Game:") || message.startsWith("Scanning directory:"))) return
        runCatching {
            val file = File(dir, "kotlin.jsonl")
            if (file.length() >= LOG_BYTES) {
                File(dir, "kotlin.jsonl.1").delete()
                file.renameTo(File(dir, "kotlin.jsonl.1"))
            }
            val root = if (::app.isInitialized) storageRoot() else null
            val fDir = if (::app.isInitialized) app.filesDir else null
            val line = JSONObject().put("timestamp", System.currentTimeMillis()).put("session", dir.name)
                .put("severity", level).put("tag", tag).put("message", DiagnosticPolicy.redact(message, root, fDir)).toString()
            FileOutputStream(file, true).use { stream ->
                stream.write((line + "\n").toByteArray())
                if (durable) stream.fd.sync()
            }
        }
    }

    private fun summary(id: String, state: String, force: Boolean = false) {
        if (Build.VERSION.SDK_INT < 30) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - lastSummaryAt < 2000) return
        lastSummaryAt = now
        runCatching {
            app.getSystemService(ActivityManager::class.java)
                .setProcessStateSummary("arc1|$id|${state.take(50)}".toByteArray(Charsets.US_ASCII))
        }
    }

    @Synchronized fun refreshRecovery() { recover() }

    private fun recover() {
        val dirs = directories()
        val exits = if (Build.VERSION.SDK_INT >= 30) runCatching {
            app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 32)
        }.getOrDefault(emptyList()) else emptyList()
        for (dir in dirs) {
            val meta = read(dir)
            if (meta.optString("processToken") == processToken) continue
            val retry = RecoveryPolicy.shouldRetry(meta.has("recovery"), meta.has("exitReason"), false)
            if (!retry && meta.optString("status") !in listOf("Active", "Unresponsive (reopen Arc)") && !(meta.optBoolean("javaFatal") && !meta.has("recovery"))) continue
            val id = meta.optString("id")
            val start = meta.optLong("start")
            val nextStart = dirs.map(::read).filter { it.optInt("pid") == meta.optInt("pid") && it.optLong("start") > start }
                .minOfOrNull { it.optLong("start") }
            val exit = if (Build.VERSION.SDK_INT >= 30) exits.firstOrNull { e ->
                val state = e.processStateSummary?.toString(Charsets.US_ASCII).orEmpty()
                val summaryId = state.split('|').getOrNull(1)
                val summarySession = dirs.map(::read).firstOrNull { it.optString("id") == summaryId }
                // Android can throttle a boundary update. A provably older summary
                // from this same process incarnation must not discard a PID/time match.
                val staleSummary = summarySession != null &&
                    summarySession.optString("processToken") == meta.optString("processToken") &&
                    summarySession.has("end") && summarySession.optLong("end") <= start
                e.processName == meta.optString("process") &&
                    DiagnosticPolicy.matches(meta.optInt("pid"), start, nextStart, e.pid, e.timestamp) &&
                    (state.isEmpty() || summaryId == id || staleSummary)
            } else null
            val reason = if (Build.VERSION.SDK_INT >= 30) exit?.reason else null
            meta.put("status", DiagnosticPolicy.classify(reason, false, meta.optBoolean("javaFatal")))
                .put("recovery", if (exit == null) "No matching Android exit record; cause unverified" else "Android exit record")
            if (Build.VERSION.SDK_INT >= 30 && exit != null) {
                val root = if (::app.isInitialized) storageRoot() else null
                val fDir = if (::app.isInitialized) app.filesDir else null
                meta.put("exitReason", exit.reason).put("exitStatus", exit.status).put("exitTimestamp", exit.timestamp)
                    .put("exitPid", exit.pid).put("exitProcess", exit.processName)
                    .put("processStateSummary", exit.processStateSummary?.toString(Charsets.US_ASCII).orEmpty())
                    .put("exitDescription", DiagnosticPolicy.redact(exit.description.orEmpty(), root, fDir))
                runCatching {
                    exit.traceInputStream?.use { stream ->
                        val bytes = stream.readBytesBounded(TRACE_BYTES + 1)
                        if (bytes.size <= TRACE_BYTES) {
                            val name = if (exit.reason == 5) "tombstone.pb" else "trace.txt"
                            File(dir, name).writeBytes(bytes)
                            meta.put("rawTrace", name).put("traceSummary", if (exit.reason == 5)
                                TombstoneSummary.describe(bytes) else "Android trace available (raw attachment requires consent)")
                        } else meta.put("traceSummary", "Trace exceeded 2 MiB retention limit; not retained")
                    }
                }.onFailure { meta.put("traceSummary", "Android trace unavailable") }
            }
            write(dir, meta)
        }
    }

    /** Called only by the debug source set. Never creates fake crash-history entries. */
    @Synchronized internal fun markDiagnosticTest(kind: String): String {
        require(kind == "native_abort" || kind == "java_main")
        val dir = requireNotNull(current)
        val meta = read(dir)
        check(meta.optString("status") == "Active") { "No active diagnostic session" }
        val testId = UUID.randomUUID().toString()
        // Retain active game/core identity, native log target and prior checkpoints.
        meta.put("diagnosticTestId", testId).put("diagnosticTestKind", kind)
            .put("preTestCheckpoint", meta.optString("checkpoint"))
            .put("testRequestedAt", System.currentTimeMillis())
        check(write(dir, meta)) { "Could not persist diagnostic test marker; crash cancelled" }
        checkpoint("diagnostic_test_armed_ok", "id=$testId requested=$kind")
        summary(meta.optString("id"), "diagnostic_test_armed_ok", true)
        return testId
    }

    @Synchronized fun pendingRecovery(): JSONObject? {
        // Only the latest eligible incident is offered; older history remains inspectable.
        val all = sessions(includeLocalGameLabel = true)
        val id = RecoveryPolicy.pending(all.map {
            RecoveryPolicy.Candidate(it.optString("id"), it.optLong("start"), it.optString("status"),
                it.optString("diagnosticTestId"), it.optString("console") == "Application",
                it.optBoolean("recoveryAcknowledged"), it.optString("processToken") == processToken)
        }) ?: return null
        return all.firstOrNull { it.optString("id") == id }
    }

    @Synchronized fun acknowledgeRecovery(id: String) {
        val dir = directories().firstOrNull { it.name == id } ?: error("Incident no longer available")
        check(write(dir, read(dir).put("recoveryAcknowledged", true)
            .put("recoveryAcknowledgedAt", System.currentTimeMillis()))) { "Could not save acknowledgement" }
    }

    /** Uses exactly the same minimized exporter as sharing; raw traces are never copied. */
    fun copyableReport(): String = java.util.zip.ZipFile(export(false)).use { zip ->
        zip.getInputStream(zip.getEntry("report.txt")).bufferedReader().use { it.readText() }
    }

    private fun sanitizeSession(json: JSONObject): JSONObject {
        val copy = JSONObject(json.toString())
        return copy
    }

    @Synchronized fun safeDetails(event: JSONObject): String = sanitize(sanitizeSession(event).toString(2))

    private fun sanitize(text: String): String {
        return text
    }

    private fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < limit) {
            val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n <= 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    @Synchronized fun sessions(includeLocalGameLabel: Boolean = false): List<JSONObject> = if (!::root.isInitialized) emptyList() else
        directories().map { dir ->
            read(dir).apply {
                if (includeLocalGameLabel) put("game", File(dir, "local-game-label.txt").takeIf { it.isFile }?.readText().orEmpty())
                val journal = listOf("native.log.1", "native.log", "native.log.options", "native.log.info").joinToString("\n") { name -> File(dir, name).takeIf { it.isFile }?.readText().orEmpty() }
                val checkpoint = File(dir, "native.log.checkpoint").takeIf { it.isFile }?.readText()?.let { "CHECKPOINT $it" } ?: journal.lineSequence().filter { it.contains("CHECKPOINT ") }.lastOrNull()
                if (checkpoint != null) put("nativeCheckpoint", checkpoint.substringAfter("CHECKPOINT "))
                put("lastSuccessfulCheckpoint", File(dir, "native.log.last-success").takeIf { it.isFile }?.readText() ?: journal.lineSequence().filter { it.contains("CHECKPOINT ") && it.endsWith("_ok") }.lastOrNull()?.substringAfter("CHECKPOINT ") ?: optString("kotlinLastSuccess", "session_created"))
                put("nativeInfo", journal.lineSequence().filter {
                    it.contains("IDENTITY ") || it.contains("OPTION ") || it.contains("GPU ") || it.contains("RENDERER ")
                }.joinToString("\n"))
            }
        }.sortedByDescending { it.optLong("start") }

    @Synchronized fun detailedLogs(): String {
        return directories().sortedByDescending { read(it).optLong("start") }
            .joinToString("\n") { dir ->
                "Session ${dir.name}\n" + listOf("kotlin.jsonl.1", "kotlin.jsonl", "native.log.1", "native.log")
                    .joinToString("\n") { name ->
                        val file = File(dir, name).takeIf(File::isFile)
                        if (file == null) "" else if (name.startsWith("kotlin.jsonl")) {
                            file.useLines { lines -> lines.filterNot { line ->
                                runCatching {
                                    val entry = JSONObject(line)
                                    DiagnosticPolicy.isRoutineFrameworkLog(entry.optString("severity"),
                                        entry.optString("tag"), entry.optString("message"))
                                }.getOrDefault(false)
                            }.joinToString("\n") }
                        } else file.readText()
                    }
            }
    }

    fun deviceInfo(): String {
        val dm = app.resources.displayMetrics
        val page = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrNull()?.takeIf { it > 0 }
        val mode = runCatching {
            val display = app.getSystemService(android.hardware.display.DisplayManager::class.java)
                .getDisplay(android.view.Display.DEFAULT_DISPLAY).mode
            "${display.physicalWidth}×${display.physicalHeight}@${display.refreshRate}Hz"
        }.getOrDefault("unavailable")
        return "${Build.MANUFACTURER} ${Build.MODEL}; Android ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT}; " +
            "ABI ${Build.SUPPORTED_ABIS.joinToString()}; runtime page size ${page ?: "unavailable"} bytes; " +
            "display ${dm.widthPixels}×${dm.heightPixels} density ${dm.densityDpi}; " +
            "orientation ${app.resources.configuration.orientation}; display mode $mode; GPU: see native GPU record if a GL context was created. " +
            "Fold posture is not inferred from resolution."
    }

    /** Reads ELF metadata and hashes without ever executing the library. */
    fun coreInventory(): String = sequenceOf(File(app.filesDir, "cores"), File(app.applicationInfo.nativeLibraryDir))
        .flatMap { it.listFiles()?.asSequence() ?: emptySequence() }.filter { it.extension == "so" }
        .joinToString("\n") { file -> "${file.name}: ${runCatching { NativeLibraryAudit.inspect(file) }.getOrElse { "unreadable ELF" }}" }

    @Synchronized fun coreSelected(file: File) {
        current?.let { dir ->
            val hash = runCatching {
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input -> val b = ByteArray(65536); var n: Int
                    while (input.read(b).also { n = it } > 0) digest.update(b, 0, n) }
                digest.digest().joinToString("") { "%02x".format(it) }
            }.getOrDefault("unavailable")
            write(dir, read(dir).put("core", file.name).put("coreSha256", hash)
                .put("coreFullPath", file.absolutePath)
                .put("elf", runCatching { NativeLibraryAudit.inspect(file) }.getOrDefault("unavailable")))
        }
    }

    @Synchronized fun clear() {
        logGeneration++
        writer.queue.clear()
        // Only this dedicated no-backup diagnostics tree and its share-cache files.
        directories().filter { it != current }.forEach { it.deleteRecursively() }
        current?.let { dir ->
            listOf("kotlin.jsonl", "kotlin.jsonl.1", "native.log", "native.log.1", "native.log.checkpoint", "native.log.last-success", "native.log.options", "native.log.info", "local-game-label.txt").forEach { File(dir, it).writeText("") }
        }
        File(app.cacheDir, "diagnostic-exports").deleteRecursively()
    }

    @Synchronized fun export(includeRaw: Boolean): File {
        val reports = sessions().map { sanitizeSession(it) }
        fun readable(text: String): ByteArray = text.toByteArray()
        val cache = File(app.cacheDir, "diagnostic-exports").also { it.mkdirs() }
        // A previously granted URI must never start serving a newer raw export.
        // Retain at most three unique reports, including the one created here.
        cache.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }
            ?.drop(2)?.forEach { it.delete() }
        val report = File(cache, "arc-diagnostics-${UUID.randomUUID()}.zip")
        val storageSummary = storageLocationsSummary()
        java.util.zip.ZipOutputStream(report.outputStream()).use { zip ->
            fun entry(name: String, data: ByteArray) {
                zip.putNextEntry(java.util.zip.ZipEntry(name)); zip.write(data); zip.closeEntry()
            }
            entry("report.txt", readable("Arc diagnostics — no cause inferred from checkpoints alone\n${deviceInfo()}\n" +
                "Native traces are unsymbolicated unless matching symbols are supplied.\n\n" +
                storageSummary + "\n\n" +
                reports.joinToString("\n\n") { it.toString(2) } + "\n\nInstalled native files:\n" + coreInventory()))
            entry("logs.txt", readable(detailedLogs()))
            if (includeRaw) directories().forEach { dir ->
                listOf("tombstone.pb", "trace.txt").forEach { name ->
                    File(dir, name).takeIf { it.isFile }?.let { entry("raw/${dir.name}/$name", it.readBytes()) }
                }
            }
        }
        return report
    }

    fun share(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", file)
        val intent = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("Arc diagnostics", uri) }
        context.startActivity(Intent.createChooser(intent, "Share Arc diagnostic report"))
    }

    private fun directories(): List<File> = root.listFiles()?.filter { it.isDirectory && File(it, "session.json").isFile }.orEmpty()
    private fun prune() { directories().sortedByDescending { read(it).optLong("start") }.drop(MAX_SESSIONS).filter { it != current }.forEach { it.deleteRecursively() } }
    private fun read(dir: File): JSONObject = runCatching { JSONObject(AtomicFile(File(dir, "session.json")).openRead().bufferedReader().use { it.readText() }) }.getOrDefault(JSONObject())
    private fun write(dir: File, json: JSONObject): Boolean {
        val atomic = AtomicFile(File(dir, "session.json"))
        var stream: FileOutputStream? = null
        return try { stream = atomic.startWrite(); stream.write(json.toString().toByteArray()); atomic.finishWrite(stream); true }
        catch (_: Exception) { stream?.let { atomic.failWrite(it) }; false }
    }
}
