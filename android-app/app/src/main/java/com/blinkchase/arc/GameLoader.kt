package com.blinkchase.arc

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import org.json.JSONObject

object GameLoader {
    private const val TAG = "GameLoader"
    
    data class LoadResult(
        val success: Boolean,
        val errorMessage: String? = null,
        val coreUsed: String? = null,
        val dsPlaceholders: List<DsPlaceholderRecovery.Candidate> = emptyList()
    )
    
    /**
     * Safely loads a game with comprehensive error handling
     */
    suspend fun loadGame(
        context: Context, mainActivity: MainActivity?, platform: Platform,
        gamePath: String, preferredCorePath: String, storageDir: File
    ): LoadResult = withContext(Dispatchers.IO) {
        if (mainActivity == null) return@withContext LoadResult(false, "Emulator activity unavailable")
        mainActivity.quitGame()
        if (!mainActivity.nativeSessionStopped() || !mainActivity.audioSessionStopped()) return@withContext LoadResult(false,
            "Previous core or audio worker is unresponsive. Close and reopen Arc before trying again.")
        mainActivity.nativeConfigureDiagnostics(Diagnostics.begin(platform.name, File(preferredCorePath).name, mainActivity.activeGameName))
        val started = android.os.SystemClock.elapsedRealtime()
        Diagnostics.launchLog("GameScreen", "requested game=${artworkLogName(mainActivity.activeGameName.orEmpty())} platform=$platform")
        Diagnostics.gameSelected(mainActivity.activeGameName, gamePath)
        Diagnostics.checkpoint("content_access_begin")
        try {
            val result = loadGameInternal(context, mainActivity, platform, gamePath, preferredCorePath, storageDir)
            if (!result.success) {
                Diagnostics.checkpoint("startup_failed", result.errorMessage.orEmpty())
                mainActivity.nativeQuitGame()
                Diagnostics.finish(if (mainActivity.nativeSessionStopped()) "Failed to start" else "Unresponsive (reopen Arc)")
            } else Diagnostics.launchLog("GameScreen", "status=ROM_LOADED elapsedMs=${android.os.SystemClock.elapsedRealtime() - started}")
            result
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            mainActivity.nativeQuitGame()
            Diagnostics.finish("Cancelled")
            throw cancelled
        } catch (failure: Exception) {
            Diagnostics.checkpoint("startup_failed", failure.javaClass.simpleName)
            mainActivity.nativeQuitGame()
            Diagnostics.record("Error", TAG, failure.javaClass.simpleName + ": " + failure.message)
            Diagnostics.finish(if (mainActivity.nativeSessionStopped()) "Failed to start" else "Unresponsive (reopen Arc)")
            LoadResult(false, "Unable to start game: ${failure.message}")
        }
    }

    private suspend fun loadGameInternal(
        context: Context,
        mainActivity: MainActivity?,
        platform: Platform,
        gamePath: String,
        preferredCorePath: String,
        storageDir: File
    ): LoadResult = withContext(Dispatchers.IO) {
        
        if (mainActivity == null) {
            return@withContext LoadResult(false, "MainActivity is null")
        }
        
        Log.d(TAG, "=== Starting Game Load ===")
        Log.d(TAG, "Platform: $platform")
        Log.d(TAG, "Preferred core: ${File(preferredCorePath).name}")
        
        // Step 1: Verify device architecture
        val deviceArch = LibraryDiagnostics.getPrimaryAbi()
        Log.d(TAG, "Device Architecture: $deviceArch")
        
        // Step 2: Check if game file exists
        val gameUri = if (gamePath.startsWith("content://")) Uri.parse(gamePath) else null
        val rawGameFile = try {
            gameUri?.let { SafRomStorage.stageUri(context, it) } ?: File(gamePath)
        } catch (e: IOException) {
            Log.e(TAG, "Unable to stage game from SAF", e)
            return@withContext LoadResult(false, "ARCHIVE_OPEN_FAILED: Unable to open game from external storage: ${e.message}")
        }
        val isWhdLoadDir = platform == Platform.AMIGA && rawGameFile.isDirectory && rawGameFile.listFiles()?.any { it.isFile && it.extension.equals("slave", true) } == true
        if (!rawGameFile.isFile && !isWhdLoadDir) {
            return@withContext LoadResult(false, "ROM_SOURCE_UNAVAILABLE: Game file not found: $gamePath")
        }
        if (!isWhdLoadDir && (rawGameFile.length() == 0L || !rawGameFile.canRead())) return@withContext LoadResult(false, "ROM_SOURCE_UNAVAILABLE: Game file is empty or unreadable")

        val isZip = !isWhdLoadDir && (rawGameFile.extension.equals("zip", true) || isZipArchive(rawGameFile))
        val gameFile = if (isZip) {
            try {
                val stagingDir = File(context.cacheDir, "staged-roms")
                val preferredExt = if (platform == Platform.DS) "nds" else ""
                extractZipMember(rawGameFile, stagingDir, preferredExt)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to extract ZIP archive", e)
                return@withContext LoadResult(false, "ARCHIVE_EXTRACTION_FAILED: The ZIP archive couldn't be opened or contains no supported game: ${e.message}")
            }
        } else {
            rawGameFile
        }

        if (!gameFile.isFile && !isWhdLoadDir) {
            return@withContext LoadResult(false, "ROM_VALIDATION_FAILED: The extracted game file is missing, empty, or unreadable")
        }
        if (platform == Platform.DS) {
            DsContentValidation.inspect(gameFile)?.let { return@withContext LoadResult(false, it) }
        }
        Diagnostics.checkpoint("game_data_accessible_ok", "bytes=${if (isWhdLoadDir) rawGameFile.listFiles()?.sumOf { it.length() } ?: 0L else gameFile.length()}")
        Log.d(TAG, "Game data accessible")
        val contentPath = if (platform == Platform.C64 || platform == Platform.AMIGA) {
            if (isWhdLoadDir) {
                val slaveFile = rawGameFile.listFiles()?.firstOrNull { it.isFile && it.extension.equals("slave", true) }
                slaveFile?.absolutePath ?: rawGameFile.absolutePath
            } else {
                try {
                    val playlist = if (platform == Platform.C64) {
                        C64DiskPlaylist.create(context.cacheDir, gameFile)
                    } else {
                        AmigaDiskPlaylist.create(context.cacheDir, gameFile)
                    }
                    playlist?.absolutePath ?: gameFile.absolutePath
                } catch (e: IOException) {
                    Log.e(TAG, "Unable to prepare $platform disk playlist", e)
                    return@withContext LoadResult(false, "Unable to prepare $platform disk playlist: ${e.message}")
                }
            }
        } else {
            gameFile.absolutePath
        }
        if (contentPath != gameFile.absolutePath) {
            Diagnostics.launchLog("GameScreen", "content=multi_disk_playlist platform=$platform")
        }

        // Step 3: Clean up previous state
        Log.d(TAG, "Cleaning up previous state...")
        try {
            // No delay here, MainActivity.loadGame handles native cleanup
            mainActivity.resetAudio()
        } catch (e: Exception) {
            Log.w(TAG, "Error during cleanup: ${e.message}")
        }
        
        // Step 4: Set optimal sample rate for platform
        mainActivity.targetSampleRate = when (platform) {
            Platform.SNES -> 32000
            Platform.PS1, Platform.N64, Platform.DS -> 44100
            Platform.GAMECUBE, Platform.WII, Platform.PS2 -> 48000
            else -> 48000
        }
        Log.d(TAG, "Sample rate set to: ${mainActivity.targetSampleRate}")

        // Step 4.5: Specialized System Directory Setup for high-end cores
        setupSystemDirectories(context, platform, storageDir)

        if (platform == Platform.AMIGA && gameFile.extension.equals("ipf", ignoreCase = true)) {
            val capsImgLibrary = File(storageDir, "system/capsimg.so")
            if (!capsImgLibrary.isFile || capsImgLibrary.length() == 0L ||
                LibraryDiagnostics.checkLibraryArchitecture(capsImgLibrary).status != "MATCH"
            ) {
                return@withContext LoadResult(
                    false,
                    "This IPF Amiga disk needs CAPSIMG (capsimg.so), which is not installed. " +
                        "Install PUAE from Core Downloader while online, then try again."
                )
            }
        }

        if (platform == Platform.PS2) {
            val missingBios = checkForMissingBios(platform, storageDir)
            if (missingBios.isNotEmpty()) {
                return@withContext LoadResult(
                    false,
                    "Missing BIOS files: ${missingBios.joinToString(", ")}. Import a PS2 BIOS in BIOS Manager first."
                )
            }
            val ps2Bios = File(storageDir, "system/pcsx2/bios/scph39001.bin")
            if (!ps2Bios.isFile || ps2Bios.length() != 4L * 1024L * 1024L) {
                return@withContext LoadResult(
                    false,
                    "Invalid PS2 BIOS: expected a 4 MiB SCPH-39001 dump at ${ps2Bios.absolutePath}."
                )
            }
            Diagnostics.launchLog("ArcBIOS", "validation=PASSED system=PS2 bytes=${ps2Bios.length()}")
        }

        if (platform == Platform.PS1) {
            // PS1 got no preflight at all, so a missing or misnamed BIOS used to
            // fail silently: the core would return true from retro_load_game, the
            // frontend would report a successful load, and the emulated system
            // would never actually run (no video frames, no input polling, black
            // screen). Surface the problem at load time instead.
            val ps1BiosDir = File(storageDir, "system")
            val found = listOf("scph5501.bin", "scph5500.bin", "scph5502.bin")
                .map { File(ps1BiosDir, it) }
                .filter { it.isFile && it.length() > 0L }
            if (found.isEmpty()) {
                return@withContext LoadResult(
                    false,
                    "No PlayStation 1 BIOS found in ${ps1BiosDir.absolutePath}. " +
                        "Import scph5501.bin (or scph5500/scph5502) in BIOS Manager first."
                )
            }
            Diagnostics.launchLog("ArcBIOS", "validation=PASSED system=PS1 found=${found.size}")
        }


        
        // Step 5: Prepare cores list
        val internalCoresDir = File(context.filesDir, "cores")
        val prefs = context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val lastCrashedCore = prefs.getString(MainActivity.KEY_LAST_CRASHED_CORE, null)
        
        Log.d(TAG, "Last crashed core: $lastCrashedCore")
        
        // Step 6: Load libc++_shared if needed
        val libCppFile = File(internalCoresDir, "libc++_shared.so")
        // CRITICAL FIX: Default to true. The app loads the correct bundled libc++_shared.so 
        // in MainActivity.companion. We don't need the user to provide it in the cores folder.
        var libCppLoaded = true
        
        if (libCppFile.exists()) {
            if (lastCrashedCore == "libc++_shared.so") {
                Log.w(TAG, "Skipping libc++_shared.so (previously crashed)")
            } else {
                val archCheck = LibraryDiagnostics.checkLibraryArchitecture(libCppFile)
                Log.d(TAG, "libc++_shared.so arch check: ${archCheck.status} - ${archCheck.message}")
                
                if (archCheck.status == "MATCH") {
                    try {
                        // Write crash marker
                        File(context.filesDir, "native_crash_marker").writeText("libc++_shared.so")
                        
                        System.load(libCppFile.absolutePath)
                        libCppLoaded = true
                        
                        // Clear crash marker on success
                        File(context.filesDir, "native_crash_marker").delete()
                        Log.d(TAG, "Successfully loaded libc++_shared.so")
                    } catch (e: Throwable) {
                        Log.e(TAG, "Failed to load libc++_shared.so: ${e.message}")
                        e.printStackTrace()
                    }
                } else {
                    Log.w(TAG, "libc++_shared.so architecture mismatch - skipping")
                }
            }
        } else {
            val bundled = File(context.applicationInfo.nativeLibraryDir, "libc++_shared.so")
            if (bundled.isFile) Log.d(TAG, "Using packaged C++ runtime; no optional cores-folder runtime installed")
            else Log.d(TAG, "No separate C++ runtime file; dlopen reports any actual missing dependency")
        }
        
        // Step 7: Build cores list
        val coresToTry = buildCoresList(
            context,
            platform,
            preferredCorePath,
            internalCoresDir,
            libCppLoaded
        )
        
        Log.d(TAG, "Cores to try: ${coresToTry.size}")
        coresToTry.forEachIndexed { index, core ->
            Log.d(TAG, "  $index: ${core.name}")
        }
        
        // Step 8: Try loading cores
        var loadSuccess = false
        var lastError: String? = null
        var successfulCore: String? = null
        
        for ((index, coreInfo) in coresToTry.withIndex()) {
            // Skip if this core crashed previously
            if (coreInfo.path == lastCrashedCore) {
                Log.w(TAG, "Skipping ${coreInfo.name} (previously crashed)")
                lastError = "Skipped: Previously caused crash"
                continue
            }
            
            // Check architecture
            val archCheck = coreInfo.archCheck
            if (archCheck.status != "MATCH") {
                Log.w(TAG, "Skipping ${coreInfo.name}: ${archCheck.message}")
                lastError = "Architecture mismatch: ${archCheck.message}"
                continue
            }
            
            // Skip complex cores if libc++ is not loaded
            if (!libCppLoaded && coreInfo.requiresLibCpp) {
                Log.w(TAG, "Skipping ${coreInfo.name}: requires libc++_shared.so")
                lastError = "Missing dependency: libc++_shared.so"
                continue
            }
            
            Log.d(TAG, "Attempting to load ${coreInfo.name}...")
            
            // Write crash marker
            try {
                File(context.filesDir, "native_crash_marker").writeText(coreInfo.path)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to write crash marker: ${e.message}")
            }
            
            // Try loading the core
            try {
                Diagnostics.coreSelected(File(coreInfo.path))
                val reason = if (coreInfo.path == preferredCorePath) "requested" else "compatible_fallback"
                Diagnostics.launchLog("ArcCore", "selected=${coreInfo.name} reason=$reason attempt=${index + 1}/${coresToTry.size}")
                if (platform == Platform.DS) {
                    val dsSystem = File(storageDir, "system")
                    val dsStatusJson = JSONObject()
                    BiosManager.BIOS_REGISTRY.filter { it.platform == Platform.DS }.forEach { req ->
                        val result = BiosManager.inspect(req, File(dsSystem, req.relativePath))
                        Diagnostics.record("Info", TAG, "DS ${req.fileName}: ${result.status}; ${result.detail}")
                        dsStatusJson.put(req.fileName, JSONObject().put("status", result.status.name).put("detail", result.detail).put("zeroFilled", result.zeroFilled))
                    }
                    Diagnostics.recordDsMetadata(dsSystem.absolutePath, dsStatusJson)
                    // Confirmed on the S23 FE: this legacy core crashes with
                    // the old zero placeholders, but boots with them absent.
                    // Missing optional files and unknown legitimate dumps pass.
                    val coreName = coreInfo.name.lowercase()
                    if (coreName.contains("melonds") && !coreName.contains("melondsds") && !coreName.contains("melonds_ds")) {
                        val placeholders = DsPlaceholderRecovery.find(storageDir)
                        if (placeholders.isNotEmpty()) return@withContext LoadResult(false,
                            "BIOS_INVALID_PLACEHOLDERS: Zero-filled DS placeholders are installed: ${placeholders.joinToString { it.relativePath }}. " +
                            "Legacy melonDS can crash when reading these files. Real external DS BIOS is optional; " +
                            "back up these placeholders and retry with the core's built-in replacements, or import genuine dumps in BIOS Manager.",
                            dsPlaceholders = placeholders)
                    }
                    val invalid = DsFirmwareValidation.inspect(dsSystem)
                    if (invalid != null) Diagnostics.record("Warning", TAG, invalid)
                }
                Diagnostics.checkpoint("system_directory_ready_ok")
                Diagnostics.checkpoint("core_file_found_ok", coreInfo.name)
                val saveDirectory = DsCoreStorage.gameSaveDirectory(File(storageDir, "saves"), coreInfo.path, gamePath).also { it.mkdirs() }
                mainActivity.setSystemDirectories(File(storageDir, "system").absolutePath, saveDirectory.absolutePath)
                val errorMsg = mainActivity.loadCore(coreInfo.path)
                Diagnostics.launchLog("ArcCore", "libraryLoaded=${errorMsg == null} core=${coreInfo.name}", failed = errorMsg != null)
                if (errorMsg == null) CoreManager.recordRuntimeIdentity(context, File(coreInfo.path))
                
                if (errorMsg == null) {
                    Log.d(TAG, "Core loaded successfully, attempting to load game...")
                    
                    // Try loading the game
                    if (mainActivity.loadGame(contentPath)) {
                        // Success!
                        loadSuccess = true
                        successfulCore = coreInfo.name
                        
                        // Clear crash marker
                        try {
                            File(context.filesDir, "native_crash_marker").delete()
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to delete crash marker: ${e.message}")
                        }
                        
                        Log.d(TAG, "=== Game loaded successfully with ${coreInfo.name} ===")
                        break
                    } else {
                        lastError = "Core loaded but game failed to start"
                        
                        // Check for missing BIOS files
                        val missingBios = checkForMissingBios(platform, storageDir)
                        if (missingBios.isNotEmpty()) {
                            lastError = "Missing BIOS files: ${missingBios.joinToString(", ")}. Please visit BIOS Manager in Settings."
                        }
                        
                        Log.e(TAG, lastError)
                        // Don't break, try next core
                    }
                } else {
                    lastError = errorMsg
                    Log.e(TAG, "Core load failed: $errorMsg")
                    
                    // Parse specific errors
                    when {
                        errorMsg.contains("EM_AARCH64") || errorMsg.contains("EM_X86_64") -> {
                            lastError = "Architecture mismatch detected"
                        }
                        errorMsg.contains("dlopen failed") -> {
                            lastError = "Native library error: $errorMsg"
                        }
                    }
                    // Try next core
                }
            } catch (e: Exception) {
                lastError = "Exception while loading: ${e.message}"
                Log.e(TAG, lastError, e)
            }
            
            // Small delay between attempts
            delay(100)
        }
        
        if (!loadSuccess) {
            Log.e(TAG, "=== All cores failed ===")
            Log.e(TAG, "Last error: $lastError")
            return@withContext LoadResult(false, lastError ?: "Unknown error")
        }
        
        return@withContext LoadResult(true, null, successfulCore)
    }
    
    private data class CoreInfo(
        val name: String,
        val path: String,
        val requiresLibCpp: Boolean,
        val archCheck: ArchitectureCheckResult
    )
    
    private fun buildCoresList(
        context: Context,
        platform: Platform,
        preferredCorePath: String,
        internalCoresDir: File,
        libCppLoaded: Boolean
    ): List<CoreInfo> {
        val coresList = mutableListOf<CoreInfo>()
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        
        fun getCoreFile(coreName: String): File {
            val searchNames = mutableListOf<String>()
            searchNames.add(coreName)
            if (!coreName.endsWith(".so")) searchNames.add("$coreName.so")
            
            if (!coreName.startsWith("lib")) {
                val withLib = "lib$coreName"
                searchNames.add(withLib)
                if (!withLib.endsWith(".so")) searchNames.add("$withLib.so")
            } else {
                val noLib = coreName.removePrefix("lib")
                searchNames.add(noLib)
                if (!noLib.endsWith(".so")) searchNames.add("$noLib.so")
            }

            for (name in searchNames) {
                val internalFile = File(internalCoresDir, name)
                if (internalFile.exists()) return internalFile
                val nativeFile = File(nativeDir, name)
                if (nativeFile.exists()) return nativeFile
            }
            
            val defaultName = if (coreName.startsWith("lib")) coreName else "lib$coreName"
            val defaultFileName = if (defaultName.endsWith(".so")) defaultName else "$defaultName.so"
            return File(internalCoresDir, defaultFileName)
        }
        
        // Add preferred core first
        if (preferredCorePath.isNotEmpty()) {
            val preferredFile = File(preferredCorePath)
            if (preferredFile.exists()) {
                coresList.add(
                    CoreInfo(
                        name = preferredFile.name,
                        path = preferredFile.absolutePath,
                        requiresLibCpp = preferredFile.name.contains("mupen") || 
                                       preferredFile.name.contains("parallel") ||
                                       preferredFile.name.contains("swanstation") ||
                                       preferredFile.name.contains("dolphin") ||
                                       preferredFile.name.contains("pcsx2") ||
                                       preferredFile.name.contains("puae") ||
                                       preferredFile.name.contains("melonds") ||
                                       preferredFile.name.contains("beetle"),
                        archCheck = LibraryDiagnostics.checkLibraryArchitecture(preferredFile)
                    )
                )
            }
        }
        
        if (preferredCorePath.isNotEmpty()) return coresList

        // Add platform-specific cores
        MainActivity.AVAILABLE_CORES[platform]?.forEach { coreName ->
            val coreFile = getCoreFile(coreName)
            if (coreFile.exists()) {
                // Skip if already added as preferred
                if (coresList.none { it.path == coreFile.absolutePath }) {
                    coresList.add(
                        CoreInfo(
                            name = coreFile.name,
                            path = coreFile.absolutePath,
                            requiresLibCpp = coreName.contains("mupen") ||
                                           coreName.contains("parallel") ||
                                           coreName.contains("swanstation") ||
                                           coreName.contains("duckstation") ||
                                           coreName.contains("dolphin") ||
                                           coreName.contains("pcsx2") ||
                                           coreName.contains("puae") ||
                                           coreName.contains("melonds") ||
                                           coreName.contains("beetle"),
                            archCheck = LibraryDiagnostics.checkLibraryArchitecture(coreFile)
                        )
                    )
                }
            }
        }
        
        return coresList
    }

    internal suspend fun setupSystemDirectories(context: Context, platform: Platform, storageDir: File) {
        val systemDir = File(storageDir, "system")
        if (!systemDir.exists()) systemDir.mkdirs()

        when (platform) {
            Platform.GAMECUBE, Platform.WII -> {
                // Dolphin needs a specific data directory
                val dolphinDir = File(systemDir, "dolphin-emu")
                if (!dolphinDir.exists()) dolphinDir.mkdirs()
                
                val configDir = File(dolphinDir, "Config").also { it.mkdirs() }
                installDolphinShader(context, dolphinDir)

                // The core needs dolphin-emu/Sys (per-game compatibility
                // database, codehandler, per-title settings) or GameCube and Wii
                // titles run with broken fixes. Fetch it here rather than only
                // on core install, so anyone who installed the core before this
                // existed gets it on their next launch instead of needing an
                // uninstall/reinstall cycle. Non-fatal: launching offline must
                // still let the game start.
                if (!CoreManager.systemFilesPresent(context, CoreManager.DOLPHIN_CORE_ID)) {
                    val fetched = CoreManager.ensureSystemFiles(context, CoreManager.DOLPHIN_CORE_ID)
                    Log.w(
                        TAG,
                        if (fetched) "Downloaded Dolphin system files on launch"
                        else "Dolphin system files still missing; launching without them"
                    )
                }

                val wiimoteContent = """
                    [Wiimote1]
                    Source = 1
                    WiimoteType = 1
                    Extension = Nunchuk
                    ContinuousScanning = True
                    
                    [Wiimote2]
                    Source = 0
                    
                    [Wiimote3]
                    Source = 0
                    
                    [Wiimote4]
                    Source = 0
                """.trimIndent()

                listOf(
                    File(configDir, "WiimoteNew.ini"),
                    File(configDir, "Wiimote.ini"),
                    File(storageDir, "saves/User/Config/WiimoteNew.ini").also { it.parentFile?.mkdirs() },
                    File(storageDir, "saves/User/Config/Wiimote.ini").also { it.parentFile?.mkdirs() }
                ).forEach { file ->
                    try {
                        if (!file.exists() || (platform == Platform.WII && !file.readText().contains("Nunchuk"))) {
                            file.writeText(wiimoteContent)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to write Dolphin Wiimote config: ${file.absolutePath}", e)
                    }
                }

                val dolphinIniContent = """
                    [Core]
                    Wii = True
                """.trimIndent()

                listOf(
                    File(configDir, "Dolphin.ini"),
                    File(storageDir, "saves/User/Config/Dolphin.ini").also { it.parentFile?.mkdirs() }
                ).forEach { file ->
                    try {
                        if (!file.exists() || !file.readText().contains("Wii = True")) {
                            file.writeText(dolphinIniContent)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to write Dolphin.ini: ${file.absolutePath}", e)
                    }
                }
            }
            Platform.PS2 -> {
                // PCSX2 needs a specific config/bios folder structure
                val pcsx2Dir = File(systemDir, "pcsx2")
                if (!pcsx2Dir.exists()) pcsx2Dir.mkdirs()
                
                val biosDir = File(pcsx2Dir, "bios").also { it.mkdirs() }
                val target = File(biosDir, "scph39001.bin")
                val source = systemDir.walkTopDown().maxByOrNull { it.lastModified() }?.takeIf {
                    it.isFile &&
                        it.extension.equals("bin", true) &&
                        it.name.lowercase().replace("-", "").contains("scph39001") &&
                        it.absolutePath != target.absolutePath
                }
                if (source != null && !target.isFile) {
                    try {
                        source.inputStream().use { input ->
                            target.outputStream().use { output -> input.copyTo(output) }
                        }
                        val rootTarget = File(systemDir, "scph39001.bin")
                        if (rootTarget.absolutePath != target.absolutePath) {
                            target.inputStream().use { input ->
                                rootTarget.outputStream().use { output -> input.copyTo(output) }
                            }
                        }
                    } catch (e: java.io.IOException) {
                        Log.e(TAG, "Unable to install PS2 BIOS: ${source.absolutePath}", e)
                    }
                    Log.d(TAG, "Installed PS2 BIOS for PCSX2: ${source.name} -> ${target.absolutePath} (${target.length()} bytes)")
                } else if (target.exists()) {
                    Log.d(TAG, "PS2 BIOS already installed for PCSX2: ${target.absolutePath} (${target.length()} bytes)")
                    val rootTarget = File(systemDir, "scph39001.bin")
                    if (!rootTarget.exists() || rootTarget.length() != target.length())
                        target.copyTo(rootTarget, overwrite = true)
                } else {
                    Log.w(TAG, "No SCPH-39001 BIOS found below ${systemDir.absolutePath}")
                }
                if (!target.isFile || target.length() == 0L) {
                    Log.e(TAG, "PCSX2 BIOS path is missing or empty: ${target.absolutePath}")
                }
                File(pcsx2Dir, "inis").mkdirs()
            }
            Platform.DS -> {
                // Missing optional DS BIOS is valid: let the core use its built-in
                // replacements. Never manufacture zero-filled firmware/BIOS files.
                Diagnostics.record("Info", TAG, "DS system directory ready; optional files checked before core startup")
            }
            else -> {}
        }
    }

    private fun installDolphinShader(context: Context, dolphinDir: File) {
        val shader = File(dolphinDir, "Sys/Shaders/default_pre_post_process.glsl")
        if (shader.exists()) return

        shader.parentFile?.mkdirs()
        context.assets.open("dolphin/Sys/Shaders/default_pre_post_process.glsl").use { input ->
            shader.outputStream().use { output -> input.copyTo(output) }
        }
        Log.d(TAG, "Installed Dolphin default post-processing shader")
    }

    private fun checkForMissingBios(platform: Platform, storageDir: File): List<String> {
        val systemDir = File(storageDir, "system")
        if (!systemDir.exists()) {
            return if (platform == Platform.PS2) {
                listOf("scph39001.bin (PS2 BIOS)")
            } else {
                emptyList()
            }
        }

        val detectedFiles = systemDir.listFiles()?.map { it.name.lowercase() } ?: emptyList()
        val missing = mutableListOf<String>()

        when (platform) {
            Platform.PS1 -> {
                val ps1Bios = listOf("scph5501.bin", "scph5500.bin", "scph5502.bin", "scph1001.bin")
                if (ps1Bios.none { detectedFiles.contains(it.lowercase()) }) {
                    missing.add("scph5501.bin (PS1 BIOS)")
                }
            }
            Platform.GBA -> {
                if (!detectedFiles.contains("gba_bios.bin")) {
                    missing.add("gba_bios.bin (GBA BIOS)")
                }
            }
            Platform.PS2 -> {
                val pcsx2BiosDir = File(File(systemDir, "pcsx2"), "bios")
                val ps2Bios = sequenceOf(systemDir, pcsx2BiosDir)
                    .flatMap { it.walkTopDown() }
                    .firstOrNull {
                        it.isFile &&
                            it.extension.equals("bin", true) &&
                            it.name.lowercase().replace("-", "").contains("scph39001")
                    }
                if (ps2Bios == null) {
                    missing.add("scph39001.bin (PS2 BIOS)")
                }
            }
            Platform.SATURN -> {
                if (!detectedFiles.contains("saturn_bios.bin")) {
                    missing.add("saturn_bios.bin (Saturn BIOS)")
                }
            }
            else -> {}
        }
        return missing
    }

    private fun isZipArchive(file: File): Boolean {
        if (!file.isFile || file.length() < 4) return false
        return try {
            file.inputStream().use { input ->
                val header = ByteArray(4)
                val read = input.read(header)
                read == 4 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() && header[2] == 0x03.toByte() && header[3] == 0x04.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    internal fun extractZipMember(zipFile: File, targetDir: File, preferredExt: String = ""): File {
        targetDir.mkdirs()
        java.util.zip.ZipFile(zipFile).use { zip ->
            val entries = zip.entries().asSequence().filter { !it.isDirectory && !it.name.startsWith("__MACOSX") && !it.name.startsWith(".") }.toList()
            val entry = entries.firstOrNull {
                val ext = it.name.substringAfterLast('.', "").lowercase()
                if (preferredExt.isNotEmpty()) {
                    ext == preferredExt.lowercase() && it.name.substringAfterLast('/').let { name ->
                        !name.startsWith('.') && '\\' !in name
                    }
                } else RomScanner.isScannableName(it.name)
            } ?: throw IOException("No supported ROM found inside ZIP archive")

            if (entry.size > 512L * 1024 * 1024) {
                throw IOException("Extracted file size exceeds 512 MiB decompression safety limit")
            }

            val canonicalDestinationDir = targetDir.canonicalFile
            // DeSmuME derives its .dsv from the ROM basename. Isolate temporary
            // copies by directory without changing the cartridge name each launch.
            val id = UUID.randomUUID().toString()
            val member = File(entry.name).name
            val destinationFile = (if (preferredExt.equals("nds", true)) {
                val dir = File(canonicalDestinationDir, id)
                if (!dir.mkdir()) throw IOException("Unable to prepare DS staging directory")
                File(dir, member)
            } else File(canonicalDestinationDir, "$id-$member")).canonicalFile
            require(destinationFile.path.startsWith(canonicalDestinationDir.path + File.separator)) { "Zip Slip vulnerability detected" }

            zip.getInputStream(entry).use { input ->
                destinationFile.outputStream().buffered().use { output ->
                    val buffer = ByteArray(32768)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= 512L * 1024 * 1024) { "Decompression limit exceeded (512 MiB)" }
                        output.write(buffer, 0, n)
                    }
                    output.flush()
                }
            }
            check(destinationFile.isFile && destinationFile.length() > 0L) { "Extracted ROM file is empty or missing" }
            return destinationFile
        }
    }
}
