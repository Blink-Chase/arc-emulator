package com.blinkchase.arc

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import android.content.pm.PackageManager
import android.Manifest
import android.util.Log
import com.blinkchase.arc.ui.theme.ArcEmuTheme
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import android.content.res.Configuration
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.blinkchase.arc.db.GameDatabase
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController

class MainActivity : ComponentActivity() {

    companion object {
        init {
            // Load libc++_shared first (bundled in jniLibs)
            try { System.loadLibrary("c++_shared") } catch (e: Exception) {}
            // Then load our native library
            System.loadLibrary("arc_native")
        }
        private const val PERMISSION_REQUEST_CODE = 1001
        const val PREFS_NAME = "arc_prefs"
        const val KEY_FAVORITES = "favorite_games"
        const val KEY_RECENTS = "recent_games"
        const val KEY_SCAN_MODE = "scan_mode"
        const val KEY_CUSTOM_PATHS = "custom_paths"
        const val KEY_HIDDEN_GAME_PATHS = "hidden_game_paths"
        const val KEY_HIDE_SECONDARY_FILES = "hide_secondary_files"
        const val KEY_AUDIO_LATENCY = "audio_latency"
        const val KEY_SHOW_FF = "show_ff"
        const val KEY_AUTO_PAUSE_MENU = "auto_pause_menu"
        const val KEY_CONTROLLER_STYLE = "controller_style"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_SCREEN_SCALE = "screen_scale"
        const val KEY_SHOW_EXTENSIONS = "show_extensions"
        const val KEY_HIDE_TOUCH_ON_CONTROLLER = "hide_touch_on_controller"
        const val KEY_CONTROLLER_DEADZONE = "controller_deadzone"
        const val KEY_RECENT_GRID_SIZE = "recent_grid_size"
        const val KEY_DISCOVERY_GRID_SIZE = "discovery_grid_size"
        const val KEY_SETUP_COMPLETE = "setup_complete_v15"
        const val KEY_HOME_IDENTITY = "home_identity"
        const val KEY_SETUP_MODE = "setup_mode"
        const val KEY_TOUR_COMPLETE = "tour_complete"
        const val KEY_LIBRARY_VIEW_STYLE = "library_view_style"
        const val KEY_SEARCH_GROUPING = "search_grouping"
        const val KEY_SCREENSCRAPER_KEY = "screenscraper_key"
        const val KEY_SHOW_FPS = "show_fps"
        const val KEY_NUCLEAR_LOGGING = "nuclear_logging"
        const val KEY_PS2_VULKAN = "ps2_vulkan_renderer"
        const val KEY_GC_CONTROLLER_STYLE = "gc_controller_style"
        const val KEY_WII_CONTROLLER_STYLE = "wii_controller_style"
        const val KEY_TOUCH_DEBUG = "debug_touch_enabled"
        const val KEY_PERF_TESTS = "debug_perf_tests_enabled"
        const val KEY_DS_CURSOR_DEBUG = "debug_ds_cursor_enabled"
        const val BTN_B = 0; const val BTN_Y = 1; const val BTN_SELECT = 2; const val BTN_START = 3
        const val BTN_UP = 4; const val BTN_DOWN = 5; const val BTN_LEFT = 6; const val BTN_RIGHT = 7
        const val BTN_A = 8; const val BTN_X = 9; const val BTN_L = 10; const val BTN_R = 11
        const val BTN_L2 = 12; const val BTN_R2 = 13; const val BTN_L3 = 14; const val BTN_R3 = 15
        const val BTN_Z = 12 // Z usually maps to L2 in modern retro mapping
        const val BTN_SCREEN_SWAP = 16 // DS specialized button
        const val KEY_LAST_CRASHED_CORE = "last_crashed_core"
        const val KEY_LAST_CRASHED_LAYOUT = "last_crashed_layout"
        const val KEY_CRASH_PENDING = "crash_pending"
        const val KEY_LAST_CRASH_SNIPPET = "last_crash_snippet"

        val AVAILABLE_CORES = mapOf(
            Platform.SNES to listOf("snes9x_libretro_android", "snes9x2010_libretro_android", "snes9x"),
            Platform.TURBOGRAFX to listOf("mednafen_pce_fast_libretro_android", "mednafen_supergrafx_libretro_android"),
            Platform.WONDERSWAN to listOf("mednafen_wswan_libretro_android"),
            Platform.GBA to listOf("mgba_libretro_android", "vba_next_libretro_android", "mgba"),
            Platform.GB to listOf("mgba_libretro_android", "gambatte_libretro_android", "mgba", "gambatte"),
            Platform.GBC to listOf("mgba_libretro_android", "gambatte_libretro_android", "mgba", "gambatte"),
            Platform.GENESIS to listOf("genesis_plus_gx_libretro_android", "picodrive_libretro_android", "genesis_plus_gx"),
            Platform.N64 to listOf("parallel_n64_libretro_android", "mupen64plus_next_gles3", "mupen64plus_next_gles2", "mupen64plus_next_libretro", "mupen64plus_next_libretro_android", "mupen64plus_next"),
            // SwanStation first: it is the recommended PS1 core and needs a
            // DualShock, which Arc announces on port 0. PCSX ReARMed stays as
            // the fallback for devices where SwanStation will not run.
            Platform.PS1 to listOf("swanstation_libretro_android", "pcsx_rearmed_libretro_android", "pcsx_rearmed", "swanstation"),
            Platform.GAMECUBE to listOf("dolphin_libretro_android", "dolphin"),
            Platform.WII to listOf("dolphin_libretro_android", "dolphin"),
            Platform.DS to listOf("desmume_libretro_android", "melonds_libretro_android", "melondsds_libretro_android"),
            Platform.PS2 to listOf("pcsx2_libretro_android"),
            Platform.SATURN to listOf("yabause_libretro_android", "beetle_saturn_libretro_android"),
            Platform.AMIGA to listOf("puae_libretro_android"),
            Platform.ATARI to listOf("stella_libretro_android", "stella2014_libretro_android"),
            Platform.ATARI_7800 to listOf("prosystem_libretro_android"),
            Platform.LYNX to listOf("handy_libretro_android"),
            Platform.C64 to listOf("vice_x64_libretro_android", "vice_x64sc_libretro_android")
        )
    }

    @Volatile private var audioTrack: android.media.AudioTrack? = null
    private val audioLock = Any()
    private val audioLifecycleLock = Any()
    private var audioWorkerStop = java.util.concurrent.atomic.AtomicBoolean(true)
    private val audioEmptyPolls = AtomicLong(0)
    private val audioMaxWriteNs = AtomicLong(0)
    var targetSampleRate = 44100
    val samplesWritten = AtomicLong(0)

    // Advanced audio tracking for underrun detection
    @Volatile private var audioErrorCount = 0
    private var lastAudioLogTime = 0L
    private var audioSamplesTotal = 0L
    private var audioUnderruns = 0
    private var audioInitCount = 0
    private var audioCutouts = 0
    private var lastPositionFrames = 0L
    private var lastPositionTime = 0L
    private var wasPlaying = false

    private val database by lazy { GameDatabase.getDatabase(this) }
    internal val gameDao by lazy { database.gameDao() }
    internal val inputDao by lazy { database.inputDao() }
    val inputManager by lazy { InputManager(this) }
    var lastDeviceName: String? = null
    private var currentRetroType: Int = 1 // Default to Joypad
    var isEngineReady: Boolean = false
    var isSurfaceActive: Boolean = false // Track if we have a valid EGL surface

    // PERSISTENT NATIVE STATE - survives transitions
    var activeGamePath by mutableStateOf("")
    var activeGameName by mutableStateOf("")
    var activeGamePlatform by mutableStateOf(Platform.UNKNOWN)
    var activeGameCorePath by mutableStateOf("")
    var buttonProps by mutableStateOf(mapOf<Int, ButtonProps>())

    // Audio Threading
    @Volatile private var isAudioRunning = false
    private var audioThread: Thread? = null

    external fun nativeSetAudioDiagnostics(enabled: Boolean)
    external fun nativeAudioDiagnostics(): LongArray
    external fun nativeConfigureDiagnostics(path: String)
    external fun nativeSessionStopped(): Boolean
    external fun loadCore(corePath: String): String?
    external fun nativeLoadGame(romPath: String): Boolean
    external fun nativePauseGame()
    external fun nativeResumeGame()
    external fun nativeCycleDisk(direction: Int): Boolean
    external fun nativeForceNextFrame()
    external fun resetGame(): Int
    external fun nativeQuitGame()
    external fun nativeOnSurfaceCreated(surface: Surface)
    external fun nativeOnSurfaceChanged(surface: Surface, width: Int, height: Int)
    external fun nativeOnSurfaceDestroyed()
    external fun sendInput(buttonId: Int, value: Int)
    external fun setAnalogInput(x: Int, y: Int)
    external fun setRightAnalogInput(x: Int, y: Int)
    external fun updateNativeActivity()
    external fun setSystemDirectories(systemDir: String, saveDir: String)
    external fun saveState(path: String): Boolean
    external fun loadState(path: String): Boolean
    external fun setFastForward(enabled: Boolean)
    external fun setCheat(index: Int, enabled: Boolean, code: String)
    external fun setControllerType(port: Int, type: Int)
    external fun setWiiControllerStyle(style: Int)
    external fun getAudioSamples(buffer: ShortArray, maxSamples: Int): Int
    external fun getNativeFps(): Int
    external fun getGameSampleRate(): Double
    external fun getGameFrameRate(): Double
    external fun getAudioBufferOccupancy(): Int
    external fun nativeSetVulkanRequested(enabled: Boolean)
    external fun nativeIsVulkanRequested(): Boolean
    external fun nativeIsVulkanActive(): Boolean
    external fun nativeCoreSupportsVulkan(): Boolean
    external fun setTouchInput(x: Int, y: Int, pressed: Boolean)
    external fun nativeSetDsScreenLayout(layout: String)

    /**
     * Milliseconds since the emulation loop last made progress, or -1 when there
     * is no running session to judge. Used by the in-game watchdog to notice a
     * game that hung inside the core (the state that used to make Reset/Quit
     * crash the process). Keep the threshold in sync with EmuThreadResponsive().
     */
    external fun nativeEmuHeartbeatAgeMs(): Int

    private val surfaceLock = Any()

    fun setSurface(surface: Surface?, width: Int = 0, height: Int = 0) {
        synchronized(surfaceLock) {
            isSurfaceActive = surface != null
            if (surface != null && width > 0 && height > 0) {
                Diagnostics.record("Info", "Surface", "bind ${width}x${height} orientation=${resources.configuration.orientation}")
                Utils.Logger.i("ArcNative", "Binding surface: $surface Size: ${width}x${height}")
                nativeOnSurfaceCreated(surface)
                nativeOnSurfaceChanged(surface, width, height)
                if (isEngineReady) {
                    updateNativeActivity()
                }
            } else if (surface == null) {
                Utils.Logger.i("ArcNative", "Unbinding surface (Force Release)")
                Diagnostics.record("Info", "Surface", "destroyed")
                nativeOnSurfaceDestroyed()
                if (isEngineReady) {
                    updateNativeActivity()
                }
            } else {
                Utils.Logger.w("ArcNative", "Ignored binding for $surface - invalid size: ${width}x${height}")
            }
        }
    }

    fun loadGame(romPath: String): Boolean {
        // SAFETY: If a game was already loaded, shut it down cleanly first
        if (isEngineReady) {
            nativeQuitGame()
            isEngineReady = false
        }

        resetAudio()
        if (activeGamePlatform == Platform.DS) {
            val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            val dsLayout = prefs.getString(DsCoreStorage.layoutKey(activeGameCorePath), "Top/Bottom") ?: "Top/Bottom"
            nativeSetDsScreenLayout(dsLayout)
        }
        audioEmptyPolls.set(0)
        audioMaxWriteNs.set(0)
        audioErrorCount = 0
        val success = nativeLoadGame(romPath)
        if (success) {
            isEngineReady = true

            // PROACTIVE NUDGE: Kick the renderer once immediately
            if (isSurfaceActive) {
                nativeForceNextFrame()
                updateNativeActivity()
            }
            
            resumeGame()
        }
        return success
    }

    // Start a dedicated thread for audio to prevent UI stuttering affecting sound
    private fun startAudioThread() = synchronized(audioLifecycleLock) {
        if (audioThread?.isAlive == true) return@synchronized
        val track = audioTrack ?: return@synchronized
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        audioWorkerStop = stop
        isAudioRunning = true
        audioThread = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
            val buffer = ShortArray(4096)
            try {
                while (!stop.get()) {
                    val count = getAudioSamples(buffer, buffer.size)
                    if (count == 0) {
                        if (AudioDiagnostics.enabled.value) audioEmptyPolls.incrementAndGet()
                        Thread.sleep(1)
                        continue
                    }
                    var offset = 0
                    while (offset < count && !stop.get()) {
                        val measure = AudioDiagnostics.enabled.value
                        val started = if (measure) System.nanoTime() else 0L
                        val written = track.write(buffer, offset, count - offset, android.media.AudioTrack.WRITE_BLOCKING)
                        if (measure) {
                            val duration = System.nanoTime() - started
                            audioMaxWriteNs.accumulateAndGet(duration) { old, value -> maxOf(old, value) }
                        }
                        if (written <= 0) {
                            if (!stop.get()) audioErrorCount++
                            break
                        }
                        offset += written
                        samplesWritten.addAndGet(written.toLong())
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
                if (!stop.get()) audioErrorCount++
            } finally {
                // The worker only owns its captured track and cancellation token.
                // It can never resume against a later worker's track after a timeout.
                if (audioWorkerStop === stop) isAudioRunning = false
            }
        }, "ArcAudio").also { it.start() }
    }

    private fun stopAudioThread(): Boolean = synchronized(audioLifecycleLock) {
        audioWorkerStop.set(true)
        isAudioRunning = false
        // AudioTrack.pause interrupts a blocking write; joining before pausing
        // could time out and let an old consumer survive a resume/reset.
        synchronized(audioLock) { runCatching { audioTrack?.pause() } }
        val worker = audioThread
        try { worker?.join(500) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        if (worker?.isAlive == true) {
            Diagnostics.record("Warning", "Audio", "Audio worker did not stop; refusing a second consumer")
            false
        } else {
            audioThread = null
            true
        }
    }

    fun resetAudio() = synchronized(audioLifecycleLock) {
        if (!stopAudioThread()) return@synchronized
        synchronized(audioLock) {
            runCatching { audioTrack?.release() }
            audioTrack = null
        }
        wasPlaying = false
        lastPositionFrames = 0
    }

    fun audioSessionStopped(): Boolean = synchronized(audioLifecycleLock) { audioThread?.isAlive != true }

    fun setAudioDiagnostics(enabled: Boolean) {
        AudioDiagnostics.enabledState.value = enabled
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putBoolean(AudioDiagnostics.PREFERENCE, enabled).apply()
        nativeSetAudioDiagnostics(enabled)
    }

    private fun startAudioDiagnosticsSampler() {
        setAudioDiagnostics(getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(AudioDiagnostics.PREFERENCE, false))
        lifecycleScope.launch {
            while (true) {
                delay(5000)
                if (!AudioDiagnostics.enabled.value || !isEngineReady || !isAudioRunning) continue
                val native = nativeAudioDiagnostics()
                val underruns = synchronized(audioLock) { runCatching { audioTrack?.underrunCount }.getOrNull() }
                val occupancy = getAudioBufferOccupancy()
                val target = getGameFrameRate()
                val speed = if (target > 0) getNativeFps() * 100.0 / target else 0.0
                val message = "rateHz=$targetSampleRate trackUnderruns=${underruns ?: -1} " +
                    "ringSamples=$occupancy ringOverflowBatches=${native[0]} droppedStereoFrames=${native[1]} " +
                    "maxBatchCallbackGapUs=${native[2]} maxRetroRunUs=${native[3]} producedStereoFrames=${native[4]} " +
                    "emptyPolls=${audioEmptyPolls.get()} maxBlockingWriteUs=${audioMaxWriteNs.get() / 1000} " +
                    "writeErrors=$audioErrorCount emulationPercent=${speed.toInt()}"
                AudioDiagnostics.summaryState.value = message
                Diagnostics.record("Info", "AudioMetrics", message)
            }
        }
    }

    private fun loadStateAndResetAudio(path: String): Boolean {
        val success = loadState(path)
        if (success) {
            synchronized(audioLock) {
                try {
                    audioTrack?.flush()
                } catch (e: Exception) {
                    audioErrorCount++
                }
            }
        }
        return success
    }

    fun pauseGame() = synchronized(audioLifecycleLock) {
        nativePauseGame()
        stopAudioThread()
        wasPlaying = false
        inputManager.clearAll()
    }

    fun resumeGame() = synchronized(audioLifecycleLock) {
        inputManager.clearAll() // Sanitize inputs on resume
        
        // Force a native activity nudge to ensure surface is bound
        if (isEngineReady) {
            updateNativeActivity()
        }
        
        nativeSetAudioDiagnostics(AudioDiagnostics.enabled.value)
        nativeResumeGame()

        // Initialize audio track if needed
        synchronized(audioLock) {
            if (audioTrack == null) {
                try {
                    audioInitCount++
                    // Get the correct sample rate from the core (e.g. 48000Hz vs 44100Hz)
                    val coreRate = getGameSampleRate().toInt()
                    if (coreRate > 0) targetSampleRate = coreRate

                    val latencyMode = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getInt(KEY_AUDIO_LATENCY, 1)
                    val minSize = android.media.AudioTrack.getMinBufferSize(targetSampleRate, android.media.AudioFormat.CHANNEL_OUT_STEREO, android.media.AudioFormat.ENCODING_PCM_16BIT)
                    if (minSize > 0) {
                        val bufferMultiplier = when(latencyMode) { 0 -> 3; 1 -> 6; 2 -> 10; else -> 6 }
                        val bufferSize = minSize * bufferMultiplier
                        audioTrack = android.media.AudioTrack.Builder()
                            .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_GAME).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                            .setAudioFormat(android.media.AudioFormat.Builder().setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).setSampleRate(targetSampleRate).setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO).build())
                            .setBufferSizeInBytes(bufferSize).setTransferMode(android.media.AudioTrack.MODE_STREAM).build()
                        Log.i("ArcAudio", "AudioTrack initialized: Rate=$targetSampleRate, BufferSize=$bufferSize (Min=$minSize, Mult=$bufferMultiplier)")
                    }
                } catch (e: Exception) {
                    audioErrorCount++
                }
            }
            try { audioTrack?.play() } catch (e: Exception) {
                resetAudio()
            }
        }

        // Start continuous audio pulling
        startAudioThread()
    }

    fun quitGame() {
        isEngineReady = false
        synchronized(audioLock) {
            try { audioTrack?.pause() } catch (e: Exception) {}
        }
        wasPlaying = false
        nativeQuitGame();
        Diagnostics.finish(if (nativeSessionStopped()) "Completed" else "Unresponsive (reopen Arc)")
        if (nativeSessionStopped()) nativeConfigureDiagnostics(Diagnostics.currentLogPath())
        resetAudio()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Never restore a game route across process death. Same-process Activity
        // recreation can retain its navigation; process recovery uses normal startup.
        super.onCreate(savedInstanceState?.takeIf {
            RecoveryPolicy.canRestoreActivity(it.getString("arc_saved_process"), Diagnostics.processIdentity())
        })
        nativeConfigureDiagnostics(Diagnostics.currentLogPath())
        Diagnostics.checkpoint("frontend_library_loaded_ok")
        startAudioDiagnosticsSampler()
        nativeSetVulkanRequested(getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(KEY_PS2_VULKAN, true))
        // Storage access is requested explicitly by the ROM folder browser.

        // Initialize system paths immediately
        val storageDir = try {
            val documentsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            val publicDir = File(documentsDir, "Arc")
            if (publicDir.exists() || publicDir.mkdirs()) publicDir else getExternalFilesDir(null) ?: filesDir
        } catch (e: Exception) { filesDir }

        val savesDir = File(storageDir, "saves").also { it.mkdirs() }
        val systemDir = File(storageDir, "system").also { it.mkdirs() }
        Log.d("Arc", "Initializing Native Paths: System=${systemDir.absolutePath} Save=${savesDir.absolutePath}")
        setSystemDirectories(systemDir.absolutePath, savesDir.absolutePath)

        // Initialize Smart Log Management
        LogManager.setNuclearMode(getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(KEY_NUCLEAR_LOGGING, true))
        nativeSetVulkanRequested(getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(KEY_PS2_VULKAN, true))
        LogManager.startObserving(this)
        
        // The Application installs one process-wide handler before native loading.
        updateNativeActivity()
        setContent {
            var themeMode by remember { mutableStateOf(0) }
            var showExtensions by remember { mutableStateOf(false) }
            val prefs = remember { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
            LaunchedEffect(Unit) {
                themeMode = prefs.getInt(KEY_THEME_MODE, 0)
                showExtensions = prefs.getBoolean(KEY_SHOW_EXTENSIONS, false)
            }
            DisposableEffect(prefs) {
                val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    when (key) {
                        KEY_THEME_MODE -> themeMode = prefs.getInt(KEY_THEME_MODE, 0)
                        KEY_SHOW_EXTENSIONS -> showExtensions = prefs.getBoolean(KEY_SHOW_EXTENSIONS, false)
                    }
                }
                prefs.registerOnSharedPreferenceChangeListener(listener)
                onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
            }
            val isDarkTheme = when (themeMode) {
                1 -> false
                2 -> true
                else -> null
            }
            ArcEmuTheme(darkTheme = isDarkTheme) {
                Surface(modifier = Modifier.fillMaxSize()) { 
                    ArcApp(storageDir, savesDir, showExtensions) 
                    CrashRecoveryHost()
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("arc_saved_process", Diagnostics.processIdentity())
        super.onSaveInstanceState(outState)
    }

    override fun onPause() {
        super.onPause()
        if (isEngineReady) {
            // CRITICAL: Stop engine rendering BEFORE the surface is gone
            pauseGame()
            setSurface(null)
        }
    }

    override fun onResume() {
        super.onResume()
        // Wait for GameScreen to re-bind
    }

    override fun onStop() { super.onStop(); resetAudio() }
    override fun onDestroy() { super.onDestroy(); resetAudio() }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        checkControllerProfile(event.device?.name)
        if (inputManager.onKeyDown(keyCode, event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (inputManager.onKeyUp(keyCode, event)) return true
        return super.onKeyUp(keyCode, event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        checkControllerProfile(event.device?.name)
        if (inputManager.onGenericMotionEvent(event)) return true
        return super.onGenericMotionEvent(event)
    }

    private fun checkControllerProfile(name: String?) {
        if (name != lastDeviceName) {
            lastDeviceName = name
            if (name != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    inputManager.resolveProfile(name)
                    if (inputManager.hasActiveController()) {
                        Log.d("ArcInput", "Loaded hierarchical profile for: $name")
                    }
                }
            } else {
                inputManager.setActiveProfile(null)
            }
        }
    }

    @Composable
    fun ArcApp(storageDir: File, savesDir: File, isExtensionsShown: Boolean) {
        val context = LocalContext.current
        val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val navController = rememberNavController()
        val prefs = remember { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
        val scope = rememberCoroutineScope()

        // PERSISTENT GAME STATE - Link UI state to Activity properties
        var uiActivePath by rememberSaveable { mutableStateOf(activeGamePath) }
        var uiActiveName by rememberSaveable { mutableStateOf(activeGameName) }
        var uiActivePlatform by rememberSaveable { mutableStateOf(activeGamePlatform) }
        var uiActiveCore by rememberSaveable { mutableStateOf(activeGameCorePath) }
        
        // Handle button props carefully - large maps can be heavy for rememberSaveable
        var uiButtonProps by remember { mutableStateOf(buttonProps) }

        LaunchedEffect(uiActivePath, uiActiveName, uiActivePlatform, uiActiveCore) {
            activeGamePath = uiActivePath
            activeGameName = uiActiveName
            activeGamePlatform = uiActivePlatform
            activeGameCorePath = uiActiveCore
        }

        fun navigateToPrimaryScreen(screen: Screen) {
            if (screen == Screen.HOME) {
                navController.navigate(Screen.HOME.name) {
                    popUpTo(Screen.HOME.name) { inclusive = true }
                }
            } else {
                navController.navigate(screen.name)
            }
        }

        val gameList by gameDao.getAllGames().collectAsState(initial = emptyList())
        var hiddenGamePaths by remember {
            mutableStateOf(prefs.getStringSet(KEY_HIDDEN_GAME_PATHS, emptySet()).orEmpty().toSet())
        }
        val hideSecondaryFiles = remember { prefs.getBoolean(KEY_HIDE_SECONDARY_FILES, true) }
        val visibleGameList = remember(gameList, hiddenGamePaths) {
            gameList.filterNot { game ->
                game.path in hiddenGamePaths || (hideSecondaryFiles && isSecondaryFile(game.name))
            }
        }
        val setGameHidden: (GameFile, Boolean) -> Unit = { game, isHidden ->
            val updatedPaths = hiddenGamePaths.toMutableSet().apply {
                if (isHidden) add(game.path) else remove(game.path)
            }.toSet()
            prefs.edit { putStringSet(KEY_HIDDEN_GAME_PATHS, HashSet(updatedPaths)) }
            hiddenGamePaths = updatedPaths
            Toast.makeText(
                context,
                if (isHidden) "Hidden from library" else "Shown in library",
                Toast.LENGTH_SHORT
            ).show()
        }
        val navBackStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = navBackStackEntry?.destination?.route

        // Guided Tour State (Managed globally to follow navigation)
        val setupMode = remember { prefs.getString(KEY_SETUP_MODE, "advanced") }
        val tourComplete = remember { prefs.getBoolean(KEY_TOUR_COMPLETE, false) }
        var tourStep by remember { mutableIntStateOf(if (setupMode == "simple" && !tourComplete) 1 else 0) }

        // Trigger tour when arriving at Home screen if needed (handles transition from Setup)
        LaunchedEffect(currentRoute) {
            if (currentRoute == Screen.HOME.name) {
                val mode = prefs.getString(KEY_SETUP_MODE, "advanced")
                val complete = prefs.getBoolean(KEY_TOUR_COMPLETE, false)
                if (mode == "simple" && !complete && tourStep == 0) {
                    tourStep = 1
                }
            }
        }

        val romImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) {
                scope.launch(Dispatchers.IO) {
                    val importedGames = mutableListOf<GameFile>()
                    uris.forEach { uri ->
                        // Grant permanent access to this specific file
                        try {
                            context.contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        } catch (e: Exception) {
                            Log.e("Arc", "Failed to get persistent permission for $uri")
                        }

                        val fileName = Utils.getFileName(context, uri) ?: "Unknown Game"
                        val path = uri.toString()
                        
                        // Aggressive duplicate check for manual import
                        if (fileName.contains(Regex("(Track|Part|Data|Audio|Disc|Disk|Side)\\s*([2-9]|0[2-9]|\\d{2,})", RegexOption.IGNORE_CASE))) return@forEach

                        // Platform detection logic based on filename
                        val platform = when {
                            fileName.endsWith(".a26", true) -> Platform.ATARI
                            fileName.endsWith(".a78", true) -> Platform.ATARI_7800
                            fileName.endsWith(".lnx", true) -> Platform.LYNX
                            fileName.endsWith(".pce", true) || fileName.endsWith(".sgx", true) -> Platform.TURBOGRAFX
                            fileName.endsWith(".ws", true) || fileName.endsWith(".wsc", true) -> Platform.WONDERSWAN
                            fileName.endsWith(".sfc", true) || fileName.endsWith(".smc", true) -> Platform.SNES
                            fileName.endsWith(".gba", true) -> Platform.GBA
                            fileName.endsWith(".gb", true) -> Platform.GB
                            fileName.endsWith(".gbc", true) -> Platform.GBC
                            fileName.endsWith(".md", true) || fileName.endsWith(".gen", true) || fileName.endsWith(".smd", true) -> Platform.GENESIS
                            fileName.endsWith(".n64", true) || fileName.endsWith(".z64", true) || fileName.endsWith(".v64", true) -> Platform.N64
                            fileName.endsWith(".nds", true) -> Platform.DS
                            fileName.endsWith(".chd", true) || fileName.endsWith(".cue", true) || fileName.endsWith(".m3u", true) || fileName.endsWith(".pbp", true) -> {
                                when {
                                    fileName.contains("PS2", true) || fileName.contains("PlayStation 2", true) -> Platform.PS2
                                    fileName.contains("Saturn", true) -> Platform.SATURN
                                    else -> Platform.PS1
                                }
                            }
                            fileName.endsWith(".gcm", true) || fileName.endsWith(".rvz", true) || fileName.endsWith(".gc", true) -> Platform.GAMECUBE
                            fileName.endsWith(".wbfs", true) || fileName.endsWith(".wii", true) -> Platform.WII
                            fileName.endsWith(".iso", true) -> {
                                val fileObj = File(path)
                                val fileSize = if (fileObj.exists()) fileObj.length() else 0L
                                when {
                                    fileName.contains("GC", true) || fileName.contains("GameCube", true) -> Platform.GAMECUBE
                                    fileName.contains("Wii", true) || fileSize > 3_000_000_000L -> Platform.WII
                                    fileSize in 1_300_000_000L..1_600_000_000L -> Platform.GAMECUBE
                                    fileName.contains("Saturn", true) -> Platform.SATURN
                                    else -> Platform.PS2
                                }
                            }
                            fileName.endsWith(".ss", true) || (fileName.endsWith(".bin", true) && fileName.contains("Saturn", true)) -> Platform.SATURN
                            else -> Platform.UNKNOWN
                        }
                        
                        if (platform != Platform.UNKNOWN) {
                            importedGames.add(GameFile(name = fileName, path = path, platform = platform))
                        }
                    }
                    if (importedGames.isNotEmpty()) {
                        gameDao.insertGames(importedGames)
                        withContext(Dispatchers.Main) {
                            android.widget.Toast.makeText(context, "Added ${importedGames.size} games to Library", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }

        // Re-use the dirs we created in onCreate, but remember them for Compose
        val layoutsDir = remember { File(storageDir, "layouts").also { it.mkdirs() } }
        val internalCoresDir = remember { File(context.filesDir, "cores").also { it.mkdirs() } }
        val coresDir = remember { File(storageDir, "cores").also { it.mkdirs() } }

        fun scanCores(): List<String> = internalCoresDir.listFiles()?.filter { it.name.endsWith(".so") }?.map { it.name.removePrefix("lib").removeSuffix(".so") } ?: emptyList()
        fun scanLayouts(): List<String> = layoutsDir.listFiles()?.filter { it.extension == "layout" }?.map { it.nameWithoutExtension } ?: emptyList()

        var isScanning by remember { mutableStateOf(false) }
        var scanSignal by remember { mutableIntStateOf(0) }

        fun performScan() {
            if (isScanning) return
            isScanning = true
            scope.launch(Dispatchers.IO) {
                Log.d("Arc", "SCAN: Starting ROM scan...")
                
                // A rescan must not delete entries when a provider, volume or permission is unavailable.
                val pathsToScan = RomDirectories.configured(prefs)
                val recursive = prefs.getBoolean(RomDirectories.RECURSIVE, true)
                Log.d("Arc", "SCAN: Scanning ${pathsToScan.size} paths")
                val allGames = mutableListOf<GameFile>()
                pathsToScan.forEach { path ->
                    if (path.startsWith("content://")) {
                        try {
                            val found = SafRomStorage.scanTree(this@MainActivity, path.toUri(), recursive)
                            Log.d("Arc", "SCAN: Found ${found.size} games in SAF tree")
                            allGames.addAll(found)
                            RomDirectories.recordScan(prefs, path, found.size, null)
                        } catch (e: Exception) {
                            RomDirectories.recordScan(prefs, path, null, "Folder unavailable: ${e.message}")
                            Log.e("Arc", "SCAN: Unable to read selected SAF tree", e)
                            runOnUiThread {
                                Toast.makeText(
                                    this@MainActivity,
                                    "Could not scan a selected storage folder: ${e.message}",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    } else {
                        try {
                            val directory = RomDirectories.validateDirect(path)
                            val found = RomScanner.scan(directory, recursive)
                            allGames.addAll(found)
                            RomDirectories.recordScan(prefs, path, found.size, null)
                        } catch (e: Exception) {
                            RomDirectories.recordScan(prefs, path, null, e.message ?: "Folder inaccessible")
                        }
                    }
                }
                Log.d("Arc", "SCAN: Total games found: ${allGames.size}")
                val deduplicatedGames = RomScanner.deduplicate(allGames)

                database.withTransaction {
                    val currentExisting = gameDao.getAllGamesSnapshot()

                    val seenCanonicalPaths = mutableMapOf<String, GameFile>()
                    currentExisting.forEach { existing ->
                        val canonical = RomScanner.resolveToCanonicalPathStatic(existing.path) ?: existing.path
                        val existingBest = seenCanonicalPaths[canonical]
                        if (existingBest == null) {
                            seenCanonicalPaths[canonical] = existing
                        } else {
                            val keep = if (existing.isFavorite && !existingBest.isFavorite) existing else existingBest
                            val drop = if (keep.id == existing.id) existingBest else existing
                            gameDao.deleteGame(drop)
                            seenCanonicalPaths[canonical] = keep
                        }
                    }

                    val refreshedExisting = gameDao.getAllGamesSnapshot()

                    deduplicatedGames.forEach { scannedGame ->
                        val sameFileMatches = refreshedExisting.filter { RomScanner.areSameFile(it.path, scannedGame.path) }

                        if (sameFileMatches.isNotEmpty()) {
                            val best = sameFileMatches.minWithOrNull(Comparator { a, b ->
                                val aScore = (if (a.isFavorite) 2 else 0) + (if (!a.coverUrl.isNullOrBlank()) 1 else 0)
                                val bScore = (if (b.isFavorite) 2 else 0) + (if (!b.coverUrl.isNullOrBlank()) 1 else 0)
                                if (aScore != bScore) bScore.compareTo(aScore) else a.id.compareTo(b.id)
                            }) ?: sameFileMatches.first()

                            // Delete redundant matching rows FIRST to prevent UNIQUE constraint failures on games.path
                            sameFileMatches.filter { it.id != best.id }.forEach { redundant ->
                                gameDao.deleteGame(redundant)
                            }

                            // Then update the best record to the new scanned path
                            val updated = best.copy(
                                path = scannedGame.path,
                                name = scannedGame.name,
                                platform = scannedGame.platform
                            )
                            gameDao.updateGame(updated)
                        } else {
                            val exactMatch = gameDao.getGameByPath(scannedGame.path)
                            if (exactMatch == null) {
                                gameDao.insertGames(listOf(scannedGame))
                            }
                        }
                    }
                }

                val totalGamesInLibrary = gameDao.getGameCount()

                withContext(Dispatchers.Main) {
                    isScanning = false
                    scanSignal++
                    Toast.makeText(context, "Library Scan Complete: $totalGamesInLibrary games found", Toast.LENGTH_SHORT).show()
                }
            }
        }

        LaunchedEffect(Unit) {
            // CRITICAL FIX: Remove libc++_shared.so from internal dir if it exists.
            // It causes architecture mismatches because the app already loads the correct version.
            val badLib = File(internalCoresDir, "libc++_shared.so")
            if (badLib.exists()) {
                try { badLib.delete() } catch(e: Exception) {}
            }

            var copiedCount = 0
            coresDir.listFiles()?.filter { it.name.endsWith(".so") }?.forEach { soFile ->
                // Skip copying libc++_shared.so to prevent future conflicts
                if (soFile.name == "libc++_shared.so") return@forEach

                val targetFile = File(internalCoresDir, soFile.name)
                if (!targetFile.exists() || targetFile.length() != soFile.length()) {
                    try {
                        soFile.copyTo(targetFile, overwrite = true)
                        copiedCount++
                    } catch (e: Exception) {}
                }
            }

            val installedCores = scanCores()
            val installedLayouts = scanLayouts()
            withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(context, "Found ${installedCores.size} cores ($copiedCount imported), ${installedLayouts.size} layouts", android.widget.Toast.LENGTH_LONG).show()
            }
            performScan()
        }


        fun saveLayout(gameName: String) {
            val layoutFile = File(layoutsDir, "$gameName.layout")
            val json = org.json.JSONObject()
            buttonProps.forEach { (id, p) ->
                val btnJson = org.json.JSONObject()
                btnJson.put("x", p.x)
                btnJson.put("y", p.y)
                btnJson.put("scale", p.scale)
                btnJson.put("alpha", p.alpha)
                json.put(id.toString(), btnJson)
            }
            try { layoutFile.writeText(json.toString()) } catch (e: Exception) {}
        }

        fun loadLayout(gameName: String): Map<Int, ButtonProps> {
            val layoutFile = File(layoutsDir, "$gameName.layout")
            if (!layoutFile.exists()) return emptyMap()
            val text = try { layoutFile.readText() } catch (e: Exception) { return emptyMap() }
            
            val result = mutableMapOf<Int, ButtonProps>()
            try {
                if (text.startsWith("{")) {
                    val json = org.json.JSONObject(text)
                    val keys = json.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val id = key.toInt()
                        val btnJson = json.getJSONObject(key)
                        result[id] = ButtonProps(
                            x = btnJson.optDouble("x", 0.0).toFloat(),
                            y = btnJson.optDouble("y", 0.0).toFloat(),
                            scale = btnJson.optDouble("scale", 1.0).toFloat(),
                            alpha = btnJson.optDouble("alpha", 1.0).toFloat()
                        )
                    }
                } else {
                    // Legacy CSV format
                    text.lines().forEach { line ->
                        val parts = line.split(",")
                        if (parts.size == 3) {
                            val id = parts[0].toIntOrNull() ?: return@forEach
                            val x = parts[1].toFloatOrNull() ?: return@forEach
                            val y = parts[2].toFloatOrNull() ?: return@forEach
                            result[id] = ButtonProps(x = x, y = y)
                        }
                    }
                }
            } catch (e: Exception) {}
            return result
        }

        fun launchGame(game: GameFile) {
            if (isEngineReady && activeGamePath == game.path) {
                // Game already running, just return to it (should be handled by navigation usually)
                Log.d("MainActivity", "Game already running: ${game.name}")
                navController.navigate(Screen.GAME.name)
                return
            }

            val retroType = when (game.platform) {
                Platform.WII -> {
                    // Dolphin libretro Wiimote device IDs (dolphin_input.cpp):
                    // 513 = sideways, 769 = wiimote+nunchuk, 1025 = classic.
                    val wiiStyle = prefs.getInt(KEY_WII_CONTROLLER_STYLE, 0)
                    setWiiControllerStyle(wiiStyle)
                    when (wiiStyle) {
                        1 -> 1025 // Classic Controller
                        2 -> 513 // Sideways Wiimote
                        else -> 769 // Wii Remote + Nunchuk
                    }
                }
                Platform.GAMECUBE -> 1 // GameCube Controller
                // The DS stylus is an absolute pointer, not a joypad. DeSmuME and
                // melonDS only take their absolute touch path when port 0 is
                // declared as RETRO_DEVICE_POINTER; with a joypad they fall back
                // to a relative mouse cursor, where a tap and a drag are the same
                // event and the stylus has to be dragged onto a target before it
                // registers. That is why the bottom screen never responded to a
                // plain tap.
                Platform.DS -> 6 // RETRO_DEVICE_POINTER
                else -> {
                    val deviceKey = "device_pref_${game.platform.name}"
                    val deviceTypeString = prefs.getString(deviceKey, if (game.platform == Platform.N64 || game.platform == Platform.PS1) EmulatedDevice.ANALOG.name else EmulatedDevice.JOYPAD.name)
                    when (deviceTypeString) {
                        EmulatedDevice.ANALOG.name -> 5
                        EmulatedDevice.MOUSE.name -> 2
                        EmulatedDevice.LIGHTGUN.name -> 4
                        else -> 1
                    }
                }
            }
            currentRetroType = retroType // Store for safe application in loadGame
            setControllerType(0, retroType) 

            scope.launch(Dispatchers.IO) {
                gameDao.updateGame(game.copy(lastPlayed = System.currentTimeMillis()))
            }
            activeGamePath = game.path
            activeGameName = game.name
            activeGamePlatform = game.platform
            inputManager.setContext(game.platform, game.path)
            checkControllerProfile(lastDeviceName) // Re-resolve profile for new game context

            val platformCores = AVAILABLE_CORES[game.platform] ?: emptyList()
            val savedCore = prefs.getString("core_pref_${game.platform.name}", null)

            var finalCorePath: String? = null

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

                val searchDirs = listOf(internalCoresDir, File(context.applicationInfo.nativeLibraryDir))
                for (name in searchNames) {
                    for (dir in searchDirs) {
                        val file = File(dir, name)
                        if (file.exists()) return file
                    }
                }
                
                // Fallback
                val defaultLibName = if (coreName.startsWith("lib")) {
                    if (coreName.endsWith(".so")) coreName else "$coreName.so"
                } else {
                    if (coreName.endsWith(".so")) "lib$coreName" else "lib$coreName.so"
                }
                return File(internalCoresDir, defaultLibName)
            }

            // 1. Check saved core (if valid arch)
            if (savedCore != null) {
                val file = getCoreFile(savedCore)
                if (file.exists() && LibraryDiagnostics.checkLibraryArchitecture(file).status == "MATCH") {
                    finalCorePath = file.absolutePath
                }
            }

            // 2. Check known cores for this platform
            if (finalCorePath == null) {
                for (name in platformCores) {
                    val file = getCoreFile(name)
                    if (file.exists() && LibraryDiagnostics.checkLibraryArchitecture(file).status == "MATCH") {
                        finalCorePath = file.absolutePath
                        break
                    }
                }
            }

            // 3. Fuzzy search for any valid core for this platform
            if (finalCorePath == null) {
                val keywords = when (game.platform) {
                    Platform.SNES -> listOf("snes")
                    Platform.TURBOGRAFX -> listOf("pce_fast", "supergrafx")
                    Platform.WONDERSWAN -> listOf("wswan")
                    Platform.ATARI -> listOf("stella")
                    Platform.ATARI_7800 -> listOf("prosystem")
                    Platform.LYNX -> listOf("handy")
                    Platform.AMIGA -> listOf("puae", "amiga")
                    Platform.C64 -> listOf("vice_x64", "vice")
                    Platform.GBA -> listOf("gba", "vba")
                    Platform.GB, Platform.GBC -> listOf("gambatte", "mgba", "sameboy")
                    Platform.GENESIS -> listOf("genesis", "picodrive", "md")
            Platform.N64 -> listOf("n64", "mupen", "parallel", "gles3")
                    Platform.PS1 -> listOf("pcsx", "swan", "duck")
                    Platform.GAMECUBE, Platform.WII -> listOf("dolphin")
                    Platform.PS2 -> listOf("pcsx2", "play!")
                    Platform.SATURN -> listOf("yabause", "beetle", "saturn")
                    else -> emptyList()
                }
                
                // Search both internal and native directories
                val searchDirs = listOf(internalCoresDir, File(context.applicationInfo.nativeLibraryDir))
                for (dir in searchDirs) {
                    val bestMatch = dir.listFiles()?.find { file ->
                        file.name.endsWith(".so") &&
                                keywords.any { k -> file.name.contains(k, ignoreCase = true) } &&
                                LibraryDiagnostics.checkLibraryArchitecture(file).status == "MATCH"
                    }
                    if (bestMatch != null) {
                        finalCorePath = bestMatch.absolutePath
                        break
                    }
                }
            }

            if (finalCorePath == null) {
                Toast.makeText(
                    context,
                    "No compatible ${game.platform.name} core is installed. Install its core from Core Downloader.",
                    Toast.LENGTH_LONG
                ).show()
                navController.navigate(Screen.CORE_MANAGEMENT.name)
                return
            }

            if (DsCoreStorage.isModern(finalCorePath)) {
                currentRetroType = 1 // melonDS DS advertises a joypad and polls pointer separately.
                setControllerType(0, 1)
            }
            activeGameCorePath = finalCorePath
            buttonProps = loadLayout(game.name)
        }

        Scaffold(
            bottomBar = {
                val hideBottomBarRoutes = listOf(Screen.GAME.name, Screen.ABOUT.name, Screen.HELP.name, Screen.SETUP_GUIDE.name)
                if (!isLandscape && currentRoute !in hideBottomBarRoutes) {
                    NavigationBar {
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.Home, contentDescription = "Home") },
                            label = { Text("Home") },
                            selected = currentRoute == Screen.HOME.name,
                            onClick = { navigateToPrimaryScreen(Screen.HOME) }
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Library") },
                            label = { Text("Library") },
                            selected = currentRoute == Screen.LIBRARY.name,
                            onClick = { navigateToPrimaryScreen(Screen.LIBRARY) }
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.Search, contentDescription = "Search") },
                            label = { Text("Search") },
                            selected = currentRoute == Screen.SEARCH.name,
                            onClick = { navigateToPrimaryScreen(Screen.SEARCH) }
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                            label = { Text("Settings") },
                            selected = currentRoute == Screen.SETTINGS.name,
                            onClick = { navigateToPrimaryScreen(Screen.SETTINGS) }
                        )
                    }
                }
            }
        ) { innerPadding ->
            // Background scraper triggers on scan completion and avoids games with art
            LaunchedEffect(scanSignal) {
                if (gameList.isNotEmpty()) {
                    val toScrape = gameList.filter { it.coverUrl.isNullOrBlank() }
                    if (toScrape.isNotEmpty()) {
                        Log.d("Arc", "SCRAPER: Starting background pass for ${toScrape.size} games")
                        toScrape.forEach { game ->
                            // Triple check to prevent redundant scraping during high-frequency UI updates
                            if (game.coverUrl.isNullOrBlank()) {
                                ScraperService.scrapeGame(
                                    game,
                                    gameDao,
                                    prefs.getString(KEY_SCREENSCRAPER_KEY, null)
                                )
                                delay(2000) // Increase delay to respect rate limits and reduce CPU usage
                            }
                        }
                    }
                }
            }

            Box(modifier = Modifier.fillMaxSize()) {
                val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            top = innerPadding.calculateTopPadding(),
                            bottom = innerPadding.calculateBottomPadding()
                        )
                ) {
                    val hideNavigationRoutes = listOf(Screen.GAME.name, Screen.ABOUT.name, Screen.HELP.name, Screen.SETUP_GUIDE.name)
                    if (isLandscape && currentRoute !in hideNavigationRoutes) {
                        ArcNavigationRail(
                            currentRoute = currentRoute,
                            onNavigate = { screen -> navigateToPrimaryScreen(screen) },
                            modifier = Modifier.fillMaxHeight()
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(
                                start = innerPadding.calculateStartPadding(layoutDirection),
                                end = innerPadding.calculateEndPadding(layoutDirection)
                            )
                    ) {
                    NavHost(
                        modifier = if (isLandscape) {
                            Modifier.widthIn(max = 1200.dp).fillMaxSize().align(Alignment.Center)
                        } else {
                            Modifier.fillMaxSize()
                        },
                        navController = navController, 
                        startDestination = if (prefs.getBoolean(KEY_SETUP_COMPLETE, true)) Screen.SETUP_GUIDE.name else Screen.HOME.name
                    ) {
                        composable(Screen.HOME.name) {
                            ArcHomeScreen(
                                games = visibleGameList,
                                recentGames = visibleGameList.filter { it.lastPlayed > 0 }.sortedByDescending { it.lastPlayed }.take(6),
                                storageDir = storageDir,
                                gameDao = gameDao,
                                showExtensions = isExtensionsShown,
                                prefs = prefs,
                                onGameClick = { game ->
                                    launchGame(game)
                                    uiActivePath = activeGamePath
                                    uiActiveName = activeGameName
                                    uiActivePlatform = activeGamePlatform
                                    uiActiveCore = activeGameCorePath
                                    uiButtonProps = buttonProps
                                    navController.navigate(Screen.GAME.name)
                                },
                                onToggleFavorite = { game ->
                                    scope.launch(Dispatchers.IO) {
                                        gameDao.updateGame(game.copy(isFavorite = !game.isFavorite))
                                    }
                                },
                                onGoToLibrary = { navController.navigate(Screen.LIBRARY.name) },
                                onGoToAbout = { navController.navigate(Screen.ABOUT.name) },
                                onHideGame = setGameHidden
                            )

                            // Handle initial scrape if requested from setup
                            // Use Unit as key so it only runs once per app launch/navigation to Home
                            LaunchedEffect(Unit) {
                                if (prefs.getBoolean("pending_initial_scrape", false)) {
                                    prefs.edit { putBoolean("pending_initial_scrape", false) }
                                    scope.launch {
                                        Toast.makeText(context, "Initial Scrape Started in background...", Toast.LENGTH_SHORT).show()
                                        
                                        // Keep scraping as long as there are unscraped games
                                        // This handles games being added by the scanner in real-time
                                        var hasUnscraped = true
                                        val attempted = mutableSetOf<String>()
                                        while(hasUnscraped) {
                                            val toScrape = gameList.filter { it.coverUrl.isNullOrBlank() && it.path !in attempted }
                                            if (toScrape.isEmpty()) {
                                                if (!isScanning) {
                                                    hasUnscraped = false // Truly done
                                                } else {
                                                    delay(2000) // Wait for scanner to find more
                                                }
                                            } else {
                                                toScrape.forEach { game ->
                                                    attempted.add(game.path)
                                                    ScraperService.scrapeGame(game, gameDao, prefs.getString(KEY_SCREENSCRAPER_KEY, null))
                                                    delay(2000)
                                                }
                                            }
                                        }
                                        Toast.makeText(context, "Initial Scrape Complete!", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        }
                        composable(Screen.LIBRARY.name) {
                            LibraryScreen(
                                games = gameList,
                                showExtensions = isExtensionsShown,
                                isScanning = isScanning,
                                hiddenGamePaths = hiddenGamePaths,
                                prefs = prefs,
                                onToggleFavorite = { game ->
                                    scope.launch(Dispatchers.IO) {
                                        gameDao.updateGame(game.copy(isFavorite = !game.isFavorite))
                                    }
                                },
                                onGameSelected = { game ->
                                    launchGame(game)
                                    uiActivePath = activeGamePath
                                    uiActiveName = activeGameName
                                    uiActivePlatform = activeGamePlatform
                                    uiActiveCore = activeGameCorePath
                                    uiButtonProps = buttonProps
                                    navController.navigate(Screen.GAME.name)
                                },
                                onRefreshMetadata = { game ->
                                    scope.launch(Dispatchers.IO) {
                                        ScraperService.scrapeGame(
                                            game,
                                            gameDao,
                                            prefs.getString(KEY_SCREENSCRAPER_KEY, null),
                                            force = true
                                        )
                                    }
                                },
                                onRefresh = { performScan() },
                                onNavigateToImport = {
                                    navController.navigate(Screen.IMPORT.name)
                                },
                                onHideGame = setGameHidden
                            )
                        }
                        composable(Screen.IMPORT.name) {
                            ImportScreen(
                                isScanning = isScanning,
                                onScanGames = { performScan() },
                                onScanCores = {
                                    val cores = scanCores()
                                    Toast.makeText(context, "Found ${cores.size} cores", Toast.LENGTH_SHORT).show()
                                },
                                onScanLayouts = {
                                    val layouts = scanLayouts()
                                    Toast.makeText(context, "Found ${layouts.size} layouts", Toast.LENGTH_SHORT).show()
                                },
                                onImportFiles = { romImporter.launch(arrayOf("*/*")) },
                                coresCount = scanCores().size,
                                layoutsCount = scanLayouts().size,
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable(Screen.SEARCH.name) {
                            SearchScreen(
                                games = visibleGameList,
                                showExtensions = isExtensionsShown,
                                prefs = prefs,
                                onToggleFavorite = { game ->
                                    scope.launch(Dispatchers.IO) {
                                        gameDao.updateGame(game.copy(isFavorite = !game.isFavorite))
                                    }
                                },
                                onGameSelected = { game ->
                                    launchGame(game)
                                    uiActivePath = activeGamePath
                                    uiActiveName = activeGameName
                                    uiActivePlatform = activeGamePlatform
                                    uiActiveCore = activeGameCorePath
                                    uiButtonProps = buttonProps
                                    navController.navigate(Screen.GAME.name)
                                },
                                onHideGame = setGameHidden
                            )
                        }
                        composable(Screen.SETTINGS.name) {
                            SettingsScreen(
                                prefs = prefs,
                                rootStorageDir = storageDir,
                                gameDao = gameDao,
                                games = gameList,
                                hiddenGames = gameList.filter { it.path in hiddenGamePaths },
                                onHideGame = setGameHidden,
                                onGoToAbout = { navController.navigate(Screen.ABOUT.name) },
                                onGoToHelp = { navController.navigate(Screen.HELP.name) },
                                onGoToBios = { navController.navigate(Screen.BIOS.name) },
                                onGoToControllerMapping = { navController.navigate(Screen.CONTROLLER_MAPPING.name) },
                                onGoToCoreManagement = { navController.navigate(Screen.CORE_MANAGEMENT.name) },
                                onRefresh = { performScan() }
                            )
                        }
                        composable(Screen.CORE_MANAGEMENT.name) {
                            CoreManagementScreen(
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable(Screen.BIOS.name) {
                            BiosScreen(
                                storageDir = storageDir,
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable(Screen.ABOUT.name) {
                            AboutScreen(
                                storageDir = storageDir,
                                gameDao = gameDao,
                                prefs = prefs,
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable(Screen.HELP.name) {
                            HelpScreen(onBack = { navController.popBackStack() })
                        }
                        composable(Screen.CONTROLLER_MAPPING.name) {
                            ControllerMappingScreen(
                                inputDao = inputDao,
                                inputManager = inputManager,
                                currentPlatform = activeGamePlatform,
                                currentGamePath = activeGamePath,
                                onBack = { navController.popBackStack() },
                                onTestControls = { navController.navigate(Screen.CONTROLLER_TEST.name) }
                            )
                        }
                        composable(Screen.CONTROLLER_TEST.name) {
                            ControllerTestScreen(
                                inputManager = inputManager,
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable(Screen.SETUP_GUIDE.name) {
                            SetupGuideScreen(
                                onFinish = {
                                    prefs.edit { putBoolean(KEY_SETUP_COMPLETE, false) }
                                    // Manually trigger tour if simple setup was chosen
                                    val mode = prefs.getString(KEY_SETUP_MODE, "advanced")
                                    if (mode == "simple") {
                                        tourStep = 1
                                    }
                                    navController.navigate(Screen.HOME.name) {
                                        popUpTo(Screen.SETUP_GUIDE.name) { inclusive = true }
                                    }
                                },
                                onImportBios = { navController.navigate(Screen.BIOS.name) },
                                onScanLibrary = { performScan() },
                                isScanning = isScanning,
                                gameList = gameList,
                                prefs = prefs,
                                gameDao = gameDao
                            )
                        }
                        composable(
                            route = Screen.GAME.name,
                            enterTransition = { fadeIn(animationSpec = tween(150)) },
                            exitTransition = { fadeOut(animationSpec = tween(150)) },
                            popEnterTransition = { fadeIn(animationSpec = tween(150)) },
                            popExitTransition = { fadeOut(animationSpec = tween(150)) }
                        ) {
                            val gameSafeName = remember(activeGameName) {
                                activeGameName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                            }
                            val gameSaveDir = remember(gameSafeName, activeGameCorePath) {
                                DsCoreStorage.stateDirectory(savesDir, gameSafeName, activeGameCorePath).also { it.mkdirs() }
                            }
                            GameScreen(
                                gameName = activeGameName,
                                platform = activeGamePlatform,
                                gamePath = activeGamePath,
                                corePath = activeGameCorePath,
                                storageDir = storageDir,
                                savesDir = gameSaveDir,
                                layoutsDir = layoutsDir,
                                buttonProps = buttonProps,
                                onUpdateProps = { id, props -> buttonProps = buttonProps + (id to props) },
                                onResetControls = { buttonProps = emptyMap() },
                                onBack = {
                                    saveLayout(activeGameName)
                                    navController.navigate(Screen.LIBRARY.name) {
                                        popUpTo(Screen.GAME.name) { inclusive = true }
                                        launchSingleTop = true
                                    }
                                },
                                onTogglePause = { if (it) pauseGame() else resumeGame() },
                                onSaveState = { filePath ->
                                    Log.d("MainActivity", "Saving state to: $filePath")
                                    saveState(filePath)
                                },
                                onLoadState = { filePath ->
                                    Log.d("MainActivity", "Loading state from: $filePath")
                                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        loadStateAndResetAudio(filePath)
                                    }
                                },
                                onReset = {
                                    // 1 = reset queued, 0 = the emulation thread is
                                    // wedged inside the core (a reset would crash
                                    // the process), -1 = nothing running.
                                    if (resetGame() == 0) {
                                        Toast.makeText(
                                            this@MainActivity,
                                            "The emulator core stopped responding, so the reset was cancelled. Use Quit Game to leave safely.",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                },
                                onFastForward = { setFastForward(it) },
                                onControllerMapping = { navController.navigate(Screen.CONTROLLER_MAPPING.name) },
                                onGoToBios = { navController.navigate(Screen.BIOS.name) },
                                onQuit = {
                                    quitGame()
                                    uiActivePath = ""
                                    uiActiveName = ""
                                    uiActivePlatform = Platform.UNKNOWN
                                    uiActiveCore = ""
                                    uiButtonProps = emptyMap()
                                    inputManager.setContext(Platform.UNKNOWN, "")
                                },
                                inputManager = inputManager
                            )
                        }
                    }
                }
                }

                // Global Tour Overlay
                if (tourStep > 0) {
                    Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)).clickable(enabled = false) {}) {
                        when (tourStep) {
                            1 -> GuidedTourTooltip(
                                text = "Welcome to Arc! Your most recently played games will appear here for quick access.",
                                onNext = { 
                                    tourStep = 2
                                    navController.navigate(Screen.LIBRARY.name)
                                },
                                onSkip = { 
                                    tourStep = 0
                                    prefs.edit { putBoolean(KEY_TOUR_COMPLETE, true) }
                                },
                                modifier = Modifier.align(Alignment.Center)
                            )
                            2 -> GuidedTourTooltip(
                                text = "The Library tab holds your entire collection, beautifully organized by platform.",
                                onNext = { 
                                    tourStep = 3
                                    navController.navigate(Screen.SEARCH.name)
                                },
                                onSkip = { 
                                    tourStep = 0
                                    prefs.edit { putBoolean(KEY_TOUR_COMPLETE, true) }
                                },
                                modifier = Modifier.align(Alignment.BottomStart).padding(bottom = 200.dp, start = 16.dp) // HIGHER
                            )
                            3 -> GuidedTourTooltip(
                                text = "Looking for something specific? The Search tab helps you find games instantly.",
                                onNext = { 
                                    tourStep = 4
                                    navController.navigate(Screen.SETTINGS.name)
                                },
                                onSkip = { 
                                    tourStep = 0
                                    prefs.edit { putBoolean(KEY_TOUR_COMPLETE, true) }
                                },
                                modifier = Modifier.align(Alignment.TopCenter).padding(top = 80.dp)
                            )
                            4 -> GuidedTourTooltip(
                                text = "This is Settings. Customize your experience, check diagnostics, and configure control styles here.",
                                onNext = { 
                                    tourStep = 5
                                    navController.navigate(Screen.CORE_MANAGEMENT.name)
                                },
                                onSkip = { 
                                    tourStep = 0
                                    prefs.edit { putBoolean(KEY_TOUR_COMPLETE, true) }
                                },
                                modifier = Modifier.align(Alignment.Center)
                            )
                            5 -> GuidedTourTooltip(
                                text = "Welcome to the Core Downloader! Download or update online emulator cores for your games here. Once installed, Arc auto-assigns them so you can just tap and play!",
                                onNext = { 
                                    tourStep = 6
                                    navController.navigate(Screen.SETTINGS.name)
                                },
                                onSkip = { 
                                    tourStep = 0
                                    prefs.edit { putBoolean(KEY_TOUR_COMPLETE, true) }
                                },
                                modifier = Modifier.align(Alignment.Center)
                            )
                            6 -> GuidedTourTooltip(
                                text = "If you ever need to view this tour or setup guide again, you can click on 'Relaunch Setup Guide' right here in the Settings menu!",
                                isLast = true,
                                onNext = { 
                                    tourStep = 0
                                    prefs.edit { putBoolean(KEY_TOUR_COMPLETE, true) }
                                    navController.navigate(Screen.HOME.name)
                                },
                                onSkip = { 
                                    tourStep = 0
                                    prefs.edit { putBoolean(KEY_TOUR_COMPLETE, true) }
                                },
                                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 120.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun isSecondaryFile(name: String): Boolean {
    val lower = name.lowercase()
    val secondaryPatterns = listOf(
        "disk 2", "disk 3", "disk 4", "disk 5", "disk 6",
        "disc 2", "disc 3", "disc 4", "disc 5", "disc 6",
        "side b", "side c", "side d", "side 2", "side 3",
        "part 2", "part 3", "track 2", "track 3"
    )
    return secondaryPatterns.any { lower.contains(it) } ||
           Regex("(?i)\\b(disk|disc|side|part)\\s*[2-9]\\b").containsMatchIn(lower) ||
           Regex("(?i)\\b(side|disk|disc)\\s*[b-z]\\b").containsMatchIn(lower)
}
external fun getCoreRotation(): Int 
