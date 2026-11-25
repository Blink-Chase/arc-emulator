package com.blinkchase.arc

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@Composable
fun GameScreen(
    gameName: String,
    platform: Platform,
    gamePath: String,
    corePath: String,
    storageDir: File,
    savesDir: File,
    layoutsDir: File,
    buttonProps: Map<Int, ButtonProps>,
    onUpdateProps: (Int, ButtonProps) -> Unit,
    onResetControls: () -> Unit,
    onBack: () -> Unit,
    onTogglePause: (Boolean) -> Unit,
    onSaveState: (String) -> Boolean,
    onLoadState: suspend (String) -> Boolean,
    onReset: () -> Unit,
    onFastForward: (Boolean) -> Unit,
    onControllerMapping: () -> Unit = {},
    onGoToBios: () -> Unit = {},
    onQuit: () -> Unit = {},
    inputManager: InputManager? = null
) {
    val context = LocalContext.current
    val mainActivity = context as? MainActivity
    val prefs = remember { context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE) }
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        val releaseArtworkPause = ScraperService.pauseForGameplay()
        onDispose { releaseArtworkPause() }
    }
    
    // orientation check
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    
    // IMMORTAL UI STATE - Surivives rotations and backgrounding
    var isPaused by rememberSaveable { mutableStateOf(false) }
    var showMenu by rememberSaveable { mutableStateOf(false) }
    var isGameLoaded by rememberSaveable { mutableStateOf(false) }
    var loadAttempted by rememberSaveable { mutableStateOf(false) }
    var wasPausedByMenu by rememberSaveable { mutableStateOf(false) }
    var isNavigatingToMapper by remember { mutableStateOf(false) }
    var wasPlayingBeforeNavigation by rememberSaveable { mutableStateOf(false) }

    var isEditingControls by rememberSaveable { mutableStateOf(false) }
    var showCheats by rememberSaveable { mutableStateOf(false) }
    var showSaveManager by rememberSaveable { mutableStateOf(false) }
    var showControlSettings by rememberSaveable { mutableStateOf(false) }
    var controlsVisible by rememberSaveable { mutableStateOf(true) }
    var gameSurfaceView by remember { mutableStateOf<SurfaceView?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var dsPlaceholders by remember { mutableStateOf(emptyList<DsPlaceholderRecovery.Candidate>()) }
    var showPlaceholderConfirmation by remember { mutableStateOf(false) }
    var placeholderRecoveryBusy by remember { mutableStateOf(false) }
    var isLeaving by remember { mutableStateOf(false) }
    var selectedButtonId by remember { mutableStateOf<Int?>(null) }
    var showTemplateManager by rememberSaveable { mutableStateOf(false) }
    var showSaveTemplateDialog by rememberSaveable { mutableStateOf(false) }
    
    var screenScale by remember {
        mutableStateOf(ScreenScale.entries[prefs.getInt(MainActivity.KEY_SCREEN_SCALE, 0)])
    }
    
    // Control layout configuration
    var controlConfig by remember {
        mutableStateOf(
            ControlLayoutConfig(
                style = InputStyle.entries[prefs.getInt(MainActivity.KEY_CONTROLLER_STYLE, 0)],
                visualStyle = VisualStyle.entries[prefs.getInt("control_visual_style", 0)],
                opacity = prefs.getFloat("control_opacity", 0.7f),
                buttonSize = prefs.getFloat("control_button_size", 1.0f),
                hapticFeedback = prefs.getBoolean("control_haptic", true),
                autoHideDelay = prefs.getInt("control_auto_hide", 0),
                portraitGameRatio = if (platform == Platform.DS) 0.57f else prefs.getFloat("control_portrait_game_ratio", 0.45f),
                portraitAlignment = VerticalAlignment.entries[prefs.getInt("control_portrait_alignment", 1)]
            )
        )
    }
    
    // Auto-hide controls timer
    var lastInteractionTime by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Performance state
    val showFpsCounter = remember { prefs.getBoolean(MainActivity.KEY_SHOW_FPS, true) }
    var fps by remember { mutableIntStateOf(0) }
    var speed by remember { mutableIntStateOf(0) }

    // Unified Performance & Watchdog Logic
    LaunchedEffect(isGameLoaded) {
        if (isGameLoaded) {
            var lastSamples = mainActivity?.samplesWritten?.get() ?: 0L
            var lastTime = System.nanoTime()
            var zeroSpeedCount = 0
            var startupChecks = 0

            while (true) {
                withFrameNanos { now ->
                    val elapsed = now - lastTime
                    if (elapsed >= 500_000_000) {
                        fps = mainActivity?.getNativeFps() ?: 0
                        val currentSamples = mainActivity?.samplesWritten?.get() ?: 0L
                        val diff = currentSamples - lastSamples
                        val rate = mainActivity?.targetSampleRate ?: 44100
                        val audioSpeed = if (rate > 0) diff.toFloat() / (rate * 2f) * 100f else 0f
                        val targetFps = mainActivity?.getGameFrameRate() ?: 60.0
                        val frameSpeed = if (targetFps > 0.0) fps.toFloat() / targetFps * 100f else 0f
                        // Audio can be delayed or unavailable while Dolphin is booting.
                        // Prefer the emulation rate so the overlay reflects actual core progress.
                        speed = if (fps > 0) frameSpeed.toInt() else audioSpeed.toInt()
                        lastSamples = currentSamples
                        lastTime = now

                        // Dolphin can spend several seconds booting shaders and the
                        // GameCube IPL before its first retro_run(). Do not pause or
                        // destroy its surface based only on missing early audio/video.
                        if (speed == 0 && fps == 0 && !isPaused && !showMenu && !isNavigatingToMapper) {
                            zeroSpeedCount++
                            startupChecks++
                            if (startupChecks == 6) {
                                Utils.Logger.w("GameScreen", "WATCHDOG: Engine idle detected. Sending soft nudge...")
                                mainActivity?.nativeForceNextFrame()
                                mainActivity?.updateNativeActivity()
                            }
                        } else { zeroSpeedCount = 0 }
                    }
                }
            }
        }
    }

    val hideOnController = remember { prefs.getBoolean(MainActivity.KEY_HIDE_TOUCH_ON_CONTROLLER, true) }

    LaunchedEffect(controlsVisible, controlConfig.autoHideDelay) {
        if (controlConfig.autoHideDelay > 0 && controlsVisible && !isPaused && !showMenu) {
            while (true) {
                delay(1000)
                val elapsed = System.currentTimeMillis() - lastInteractionTime
                if (elapsed > controlConfig.autoHideDelay * 1000) { controlsVisible = false }
            }
        }
    }
    
    // Reset interaction timer on touch
    val onUserInteraction = {
        lastInteractionTime = System.currentTimeMillis()
        if (!controlsVisible) { controlsVisible = true }
    }

    val showFF = remember { prefs.getBoolean(MainActivity.KEY_SHOW_FF, true) }
    val autoPause = remember { prefs.getBoolean(MainActivity.KEY_AUTO_PAUSE_MENU, true) }

    // Cheats
    val cheatsFile = File(storageDir, "cheats/${gameName.replace(" ", "_")}.cht")
    var cheatsList by remember { mutableStateOf(mutableListOf<GameCheat>()) }

    // Auto-pause on lifecycle
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                if (autoPause && !isPaused) {
                    isPaused = true
                    onTogglePause(true)
                    wasPausedByMenu = true
                    showMenu = true
                }
            } else if (event == Lifecycle.Event.ON_RESUME) {
                // Ensure profile is re-read when returning to game
                mainActivity?.inputManager?.refreshCurrentProfile()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { 
            lifecycleOwner.lifecycle.removeObserver(observer) 
            if (isGameLoaded) {
                android.util.Log.d("GameScreen", "Screen disposed - parking engine async.")
                mainActivity?.let { activity ->
                    activity.lifecycleScope.launch(Dispatchers.Default) {
                        activity.pauseGame()
                        activity.setSurface(null)
                    }
                }
            }
        }
    }

    fun resumeIfAutoPaused() {
        if (wasPausedByMenu) {
            isPaused = false
            onTogglePause(false)
            wasPausedByMenu = false
        }
    }

    // Load cheats
    LaunchedEffect(Unit) {
        if (cheatsFile.exists()) {
            val loaded = cheatsFile.readLines().mapNotNull { line ->
                val parts = line.split("|")
                if (parts.size == 3) GameCheat(parts[0], parts[1], parts[2].toBoolean()) else null
            }.toMutableList()
            cheatsList = loaded
        }
    }

    // Loading coroutine scope
    val loadingScope = rememberCoroutineScope()

    // IMMEDIATE log when GameScreen composes (Grouped)
    Utils.Logger.e("GameScreen", "=== GameScreen composing for: $gamePath ===")

    // N64 is deliberately absent from this list. It boots reliably on
    // mupen64plus-next, so warning players about it was a bug rather than an
    // honest caveat. The experimental set is PS2, GameCube and Wii.
    val isExperimentalPlatform = platform == Platform.PS2 || platform == Platform.GAMECUBE || platform == Platform.WII
    val dontAskKey = "dont_show_experimental_${platform.name}"
    var showExperimentalDialog by remember { mutableStateOf(false) }
    var dontAskChecked by remember { mutableStateOf(false) }

    // Reset loading state ONLY when the game path is actually different from the last LOADED game
    var lastLoadedPath by rememberSaveable { mutableStateOf("") }
    var surfaceKey by remember { mutableIntStateOf(0) }
    
    LaunchedEffect(gamePath) {
        // ONLY reset if we actually have a NEW path.
        // Ignore empty paths during navigation transitions.
        if (gamePath.isNotEmpty() && gamePath != lastLoadedPath) {
            android.util.Log.e("GameScreen", "gamePath changed: $gamePath")
            isGameLoaded = false
            loadAttempted = false
            loadError = null

            if (isExperimentalPlatform && !prefs.getBoolean(dontAskKey, false)) {
                showExperimentalDialog = true
            }
        }
    }

    // Function to start loading - called from Surface callback
    fun startGameLoading() {
        if (showExperimentalDialog) return
        if (!isGameLoaded && !loadAttempted && gamePath.isNotEmpty()) {
            android.util.Log.e("GameScreen", "Starting game load for: $gamePath")
            loadAttempted = true
            lastLoadedPath = gamePath
            loadingScope.launch(Dispatchers.IO) {
                val result = GameLoader.loadGame(context, mainActivity, platform, gamePath, corePath, storageDir)
                withContext(Dispatchers.Main) {
                    if (result.success) {
                        android.util.Log.e("GameScreen", "Game loaded successfully!")
                        isGameLoaded = true
                        // Ensure profile is re-read when returning to game
                        mainActivity?.inputManager?.refreshCurrentProfile()
                        // Force a native nudge to ensure the engine re-binds the surface
                        mainActivity?.updateNativeActivity()
                    } else {
                        android.util.Log.e("GameScreen", "Failed to load game: ${result.errorMessage}")
                        loadError = result.errorMessage
                        dsPlaceholders = result.dsPlaceholders
                    }
                }
            }
        }
    }

    if (showPlaceholderConfirmation) AlertDialog(
        onDismissRequest = { if (!placeholderRecoveryBusy) showPlaceholderConfirmation = false },
        title = { Text("Nintendo DS BIOS files are optional.") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Invalid zero-filled placeholder files were detected in the system directory (${dsPlaceholders.joinToString { it.relativePath }}). These placeholders cause legacy melonDS emulation to crash.")
                Text("Selecting **Skip BIOS & Play** will safely back up these placeholders to ${File(storageDir, "bios-backups/invalid-ds").absolutePath}, remove them from the active core directory, and automatically launch your game using the core's built-in BIOS fallback.")
            }
        },
        confirmButton = {
            Button(
                enabled = !placeholderRecoveryBusy,
                onClick = {
                    scope.launch {
                        placeholderRecoveryBusy = true
                        try {
                            withContext(Dispatchers.IO) {
                                check(mainActivity?.nativeSessionStopped() == true && mainActivity.audioSessionStopped()) { "Stop the emulation session first" }
                                val currentPlaceholders = DsPlaceholderRecovery.find(storageDir)
                                check(currentPlaceholders.size == dsPlaceholders.size && currentPlaceholders.all { cp -> dsPlaceholders.any { it.relativePath == cp.relativePath && it.fingerprint == cp.fingerprint } }) {
                                    "System files changed; inspect and confirm again"
                                }
                                DsPlaceholderRecovery.backUpAndRemove(storageDir, dsPlaceholders)
                            }
                            showPlaceholderConfirmation = false; dsPlaceholders = emptyList()
                            loadError = null; loadAttempted = false
                            startGameLoading()
                        } catch (e: Exception) {
                            loadError = "Recovery stopped: ${e.message}. Any completed removals have verified backups; inspect BIOS Manager before retrying."
                            showPlaceholderConfirmation = false
                        } finally { placeholderRecoveryBusy = false }
                    }
                }
            ) {
                Text("Skip BIOS & Play")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !placeholderRecoveryBusy,
                    onClick = {
                        showPlaceholderConfirmation = false
                        onGoToBios()
                    }
                ) {
                    Text("Manage BIOS")
                }
                TextButton(
                    enabled = !placeholderRecoveryBusy,
                    onClick = { showPlaceholderConfirmation = false }
                ) {
                    Text("Cancel")
                }
            }
        }
    )

    val isAnyMenuOpen = showMenu || showControlSettings || showCheats || showSaveManager || showTemplateManager || showSaveTemplateDialog

    fun quitToLibrary() {
        scope.launch(Dispatchers.IO) {
            onQuit()
            withContext(Dispatchers.Main) {
                isLeaving = true
                onBack()
            }
        }
    }

    // A dialog drawn over the surface swallows the ACTION_UP that would release
    // the stylus, so a press can stay stuck for as long as the menu is open.
    LaunchedEffect(isAnyMenuOpen) {
        if (isAnyMenuOpen) mainActivity?.setTouchInput(0, 0, false)
    }

    // Core watchdog. melonDS can hang inside its own game-specific code - the DS
    // wireless stack (Mario Kart DS's multiplayer menu) is one known trigger.
    // Without this the only feedback is a frozen picture, and the Reset/Quit
    // that follow crash the process inside the wedged core. The heartbeat only
    // goes stale when the emulation thread is blocked inside a core call, so a
    // paused or still-loading game never trips it.
    var coreStuck by remember { mutableStateOf(false) }
    val coreStallMs = 6000 // keep in sync with EmuThreadResponsive()
    LaunchedEffect(isGameLoaded) {
        coreStuck = false
        if (!isGameLoaded) return@LaunchedEffect
        while (true) {
            delay(1000)
            coreStuck = (mainActivity?.nativeEmuHeartbeatAgeMs() ?: -1) > coreStallMs
        }
    }

    val restartGame = {
        isGameLoaded = false
        loadAttempted = false
        loadingScope.launch(Dispatchers.IO) {
            mainActivity?.quitGame()
            withContext(Dispatchers.Main) {
                startGameLoading()
            }
        }
        Unit
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (!isLeaving) {
            if (isLandscape) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.align(if (controlConfig.style != InputStyle.HIDDEN) Alignment.Center else Alignment.TopCenter)
                        .then(if (controlConfig.style != InputStyle.HIDDEN) {
                            Modifier.fillMaxHeight().then(when (screenScale) {
                                ScreenScale.RATIO_4_3 -> Modifier.aspectRatio(if (platform == Platform.DS) 3f / 4f else 4f / 3f)
                                ScreenScale.RATIO_16_9 -> Modifier.aspectRatio(16f / 9f)
                                ScreenScale.STRETCH -> Modifier.fillMaxWidth()
                            })
                        } else { Modifier.fillMaxWidth().aspectRatio(if (platform == Platform.DS) 3f / 4f else 4f / 3f) }),
                        contentAlignment = Alignment.Center
                    ) {
                        GameViewSurface(surfaceKey, mainActivity, isGameLoaded, isPaused, wasPlayingBeforeNavigation, { gameSurfaceView = it }, { isNavigatingToMapper = it }, { startGameLoading() }, onTogglePause, { wasPlayingBeforeNavigation = it }, screenScale, platform)
                    }

                    val shouldShowTouch = (controlConfig.style != InputStyle.HIDDEN) && controlConfig.showInLandscape && !(hideOnController && (inputManager?.hasActiveController() == true))
                    if (shouldShowTouch) {
                        AnimatedVisibility(visible = controlsVisible, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }, modifier = Modifier.fillMaxSize()) {
                            ControlsOverlay(Modifier.fillMaxSize().background(Color.Transparent), platform, controlConfig, inputManager?.getActiveModel() ?: ControllerModel.GENERIC_ABXY, buttonProps, selectedButtonId, { selectedButtonId = it }, isGameLoaded, isEditingControls, true, onUpdateProps, showFF, onFastForward, { showMenu = true; if (autoPause && !isPaused) { isPaused = true; onTogglePause(true); wasPausedByMenu = true } }, onUserInteraction)
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxWidth().weight(controlConfig.portraitGameRatio),
                        contentAlignment = when (controlConfig.portraitAlignment) {
                            VerticalAlignment.TOP -> Alignment.TopCenter
                            VerticalAlignment.CENTER -> Alignment.Center
                            VerticalAlignment.BOTTOM -> Alignment.BottomCenter
                        }
                    ) {
                        Box(modifier = Modifier.aspectRatio(if (platform == Platform.DS) 3f / 4f else 4f / 3f)) {
                            GameViewSurface(surfaceKey, mainActivity, isGameLoaded, isPaused, wasPlayingBeforeNavigation, { gameSurfaceView = it }, { isNavigatingToMapper = it }, { startGameLoading() }, onTogglePause, { wasPlayingBeforeNavigation = it }, screenScale, platform)
                        }
                    }
                    val shouldShowTouch = (controlConfig.style != InputStyle.HIDDEN) && controlConfig.showInPortrait && !(hideOnController && (inputManager?.hasActiveController() == true))
                    if (shouldShowTouch) {
                        AnimatedVisibility(visible = controlsVisible, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }, modifier = Modifier.fillMaxWidth().weight(1f - controlConfig.portraitGameRatio)) {
                            ControlsOverlay(Modifier.fillMaxSize().background(Color.Black), platform, controlConfig, inputManager?.getActiveModel() ?: ControllerModel.GENERIC_ABXY, buttonProps, selectedButtonId, { selectedButtonId = it }, isGameLoaded, isEditingControls, false, onUpdateProps, showFF, onFastForward, { showMenu = true; if (autoPause && !isPaused) { isPaused = true; onTogglePause(true); wasPausedByMenu = true } }, onUserInteraction)
                        }
                    } else { Box(modifier = Modifier.fillMaxWidth().weight(1f - controlConfig.portraitGameRatio).background(Color.Black)) }
                }
            }
        }

        // Loading overlay / Error modal dialog
        if (!isGameLoaded) {
            if (loadError != null) {
                val isBiosError = dsPlaceholders.isNotEmpty() && (loadError?.startsWith("BIOS_INVALID_PLACEHOLDERS") == true || loadError?.contains("Zero-filled DS placeholders", true) == true)
                if (isBiosError) {
                    android.util.Log.d("ArcDsError", "DS_ERROR_SHOWN: error=$loadError")
                    AlertDialog(
                        onDismissRequest = { /* Modal error dialog */ },
                        confirmButton = {},
                        title = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.Warning, contentDescription = "Error", tint = MaterialTheme.colorScheme.error)
                                Text(
                                    text = "Nintendo DS BIOS Issue",
                                    style = MaterialTheme.typography.titleLarge
                                )
                            }
                        },
                        text = {
                            Column(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Arc detected invalid, zero-filled BIOS or firmware files that may cause legacy melonDS to crash.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                                if (dsPlaceholders.isNotEmpty()) {
                                    Text(
                                        text = "Detected files",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = dsPlaceholders.joinToString { it.relativePath },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "External BIOS files are optional for standard Nintendo DS games.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "Skip & Play safely removes these invalid files and retries using the built-in BIOS. Temporary copies are cleaned up after recovery.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        dismissButton = {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (dsPlaceholders.isNotEmpty()) {
                                    Button(
                                        enabled = !placeholderRecoveryBusy,
                                        onClick = {
                                            android.util.Log.d("ArcDsError", "DS_SKIP_CLICKED")
                                            scope.launch {
                                                placeholderRecoveryBusy = true
                                                android.util.Log.d("ArcDsError", "DS_BACKUP_STARTED")
                                                try {
                                                    withContext(Dispatchers.IO) {
                                                        runCatching { mainActivity?.quitGame() }
                                                        val currentPlaceholders = DsPlaceholderRecovery.find(storageDir)
                                                        check(currentPlaceholders.size == dsPlaceholders.size && currentPlaceholders.all { cp -> dsPlaceholders.any { it.relativePath == cp.relativePath && it.fingerprint == cp.fingerprint } }) {
                                                            "System files changed; inspect and confirm again"
                                                        }
                                                        DsPlaceholderRecovery.backUpAndRemove(storageDir, dsPlaceholders, context.cacheDir)
                                                    }
                                                    android.util.Log.d("ArcDsError", "DS_BACKUP_FINISHED")
                                                    dsPlaceholders = emptyList()
                                                    loadError = null
                                                    loadAttempted = false
                                                    android.util.Log.d("ArcDsError", "DS_RETRY_STARTED")
                                                    startGameLoading()
                                                    android.util.Log.d("ArcDsError", "DS_RETRY_FINISHED")
                                                    runCatching { DsPlaceholderRecovery.cleanupQuarantine(context.cacheDir, storageDir) }
                                                } catch (e: Exception) {
                                                    android.util.Log.e("ArcDsError", "DS_BACKUP_FAILED / DS_RETRY_FAILED: ${e.message}", e)
                                                    loadError = "Recovery stopped: ${e.message}. Any completed removals have verified backups; inspect BIOS Manager before retrying."
                                                } finally {
                                                    placeholderRecoveryBusy = false
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                                    ) {
                                        if (placeholderRecoveryBusy) {
                                            CircularProgressIndicator(modifier = Modifier.size(20.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp)
                                        } else {
                                            Text("Skip & Play")
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        enabled = !placeholderRecoveryBusy,
                                        onClick = {
                                            android.util.Log.d("ArcDsError", "DS_LIBRARY_CLICKED")
                                            quitToLibrary()
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Library")
                                    }
                                    TextButton(
                                        enabled = !placeholderRecoveryBusy,
                                        onClick = {
                                            android.util.Log.d("ArcDsError", "DS_MANAGE_CLICKED")
                                            onGoToBios()
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Manage BIOS")
                                    }
                                }
                            }
                        }
                    )
                } else {
                    android.util.Log.d("ArcGameError", "GAME_STARTUP_ERROR_SHOWN: error=$loadError")
                    AlertDialog(
                        onDismissRequest = { /* Modal */ },
                        confirmButton = {},
                        title = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.Warning, contentDescription = "Error", tint = MaterialTheme.colorScheme.error)
                                Text(
                                    text = "Game Couldn't Start",
                                    style = MaterialTheme.typography.titleLarge
                                )
                            }
                        },
                        text = {
                            Column(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Arc couldn't load this game.",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = "Game: ${File(gamePath).name.ifEmpty { gameName }}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Reason: ${loadError ?: "Unknown error"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        dismissButton = {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        android.util.Log.d("ArcGameError", "GAME_SHARE_REPORT_CLICKED")
                                        scope.launch {
                                            try {
                                                val file = withContext(Dispatchers.IO) { Diagnostics.export(false) }
                                                Diagnostics.share(context, file)
                                            } catch (e: Exception) {
                                                Toast.makeText(context, "Could not share diagnostic report: ${e.message}", Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Share Report")
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            loadError = null
                                            loadAttempted = false
                                            startGameLoading()
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Retry")
                                    }
                                    OutlinedButton(
                                        onClick = { quitToLibrary() },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Library")
                                    }
                                }
                            }
                        }
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.9f))
                        .clickable(enabled = true) {},
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(64.dp), strokeWidth = 4.dp)
                        Spacer(Modifier.height(24.dp))
                        Text("Loading game...", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }

        if (showExperimentalDialog) {
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Experimental Core Notice") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("This core is experimental. It's likely that games will have audio, visual glitches and could have bad performance. If you experience anything, just create an issue in my GitHub.")
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { dontAskChecked = !dontAskChecked }.fillMaxWidth().padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Checkbox(checked = dontAskChecked, onCheckedChange = { dontAskChecked = it })
                            Text("Don't ask me again for this core/platform", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        if (dontAskChecked) {
                            prefs.edit { putBoolean(dontAskKey, true) }
                        }
                        showExperimentalDialog = false
                        startGameLoading()
                    }) {
                        Text("Continue")
                    }
                }
            )
        }

        if (isGameLoaded && showFpsCounter) { FpsSpeedOverlay(fps, speed, Modifier.align(Alignment.TopStart).padding(12.dp)) }

        if (!controlsVisible && isGameLoaded && !isAnyMenuOpen) {
            IconButton(onClick = { showMenu = true; if (autoPause && !isPaused) { isPaused = true; onTogglePause(true); wasPausedByMenu = true } }, modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(8.dp))) {
                Icon(Icons.Default.Menu, "Menu", tint = Color.White)
            }
        }
        
        if (isLandscape && !controlsVisible && isGameLoaded) {
            Box(modifier = Modifier.fillMaxSize().clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) { onUserInteraction() })
        }

        if (isEditingControls && selectedButtonId != null) {
            val currentProps = buttonProps[selectedButtonId] ?: ButtonProps()
            Box(modifier = Modifier.align(Alignment.BottomStart).padding(16.dp).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.9f), RoundedCornerShape(12.dp)).padding(16.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Selected Button ID: $selectedButtonId", style = MaterialTheme.typography.labelSmall)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Default.Scale, null, modifier = Modifier.size(16.dp))
                        Slider(value = currentProps.scale, onValueChange = { onUpdateProps(selectedButtonId!!, currentProps.copy(scale = it)) }, valueRange = 0.5f..2.5f, modifier = Modifier.width(120.dp))
                        Text("${(currentProps.scale * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Default.Opacity, null, modifier = Modifier.size(16.dp))
                        Slider(value = currentProps.alpha, onValueChange = { onUpdateProps(selectedButtonId!!, currentProps.copy(alpha = it)) }, valueRange = 0.1f..1.0f, modifier = Modifier.width(120.dp))
                        Text("${(currentProps.alpha * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall)
                    }
                    Button(onClick = { selectedButtonId = null }, modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)) { Text("Deselect", fontSize = 12.sp) }
                }
            }
        }
        
        if (isAnyMenuOpen || !isGameLoaded) {
            Box(modifier = Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) { awaitPointerEvent() } } })
        }

        if (coreStuck) {
            // The core is wedged inside a call of its own: say so, and offer the
            // only safe way out. Quit abandons the stuck emulation thread instead
            // of re-entering the core (which is what used to close the app).
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)),
                contentAlignment = Alignment.Center
            ) {
                Card(modifier = Modifier.padding(24.dp)) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            "The emulator core stopped responding",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "The game hung inside the core itself (melonDS's DS wireless code is a known trigger). Leaving now is safe - resetting or unloading a wedged core is what used to close the whole app.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = {
                            quitToLibrary()
                        }) { Text("Quit to Library") }
                    }
                }
            }
        }
    }

    if (showMenu) {
        GameMenuDialog(
            platform = platform,
            isPaused = isPaused,
            isEditingControls = isEditingControls,
            screenScale = screenScale,
            onScreenScaleChange = { screenScale = it; prefs.edit().putInt(MainActivity.KEY_SCREEN_SCALE, it.ordinal).apply() },
            onDismiss = { showMenu = false; resumeIfAutoPaused() },
            onResume = { isPaused = false; onTogglePause(false); wasPausedByMenu = false; showMenu = false },
            onNextDisk = {
                val queued = mainActivity?.nativeCycleDisk(1) == true
                Toast.makeText(
                    context,
                    if (queued) "Next disk queued" else "This game has no multi-disk playlist",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onToggleEditControls = { isEditingControls = !isEditingControls },
            onControlSettings = { showControlSettings = true; showMenu = false },
            onControllerMapping = { showMenu = false; isNavigatingToMapper = true; wasPlayingBeforeNavigation = !isPaused || wasPausedByMenu; mainActivity?.pauseGame(); mainActivity?.setSurface(null); onControllerMapping() },
            onResetControls = onResetControls,
            onReset = { onReset(); showMenu = false; resumeIfAutoPaused() },
            onScreenshot = { gameSurfaceView?.let { view -> Utils.saveScreenshotToGallery(context, view) }; showMenu = false; resumeIfAutoPaused() },
            onCheats = { showCheats = true; showMenu = false },
            onSaveStates = { showSaveManager = true; showMenu = false },
            onSaveTemplate = { showSaveTemplateDialog = true; showMenu = false },
            onApplyTemplate = { showTemplateManager = true; showMenu = false },
            onQuit = { showMenu = false; quitToLibrary() },
            onRestartGame = {
                showMenu = false
                isGameLoaded = false
                loadAttempted = false
                loadingScope.launch(Dispatchers.IO) {
                    mainActivity?.quitGame()
                    withContext(Dispatchers.Main) {
                        startGameLoading()
                    }
                }
            }
        )
    }

    if (showControlSettings) {
        ControlSettingsDialog(
            config = controlConfig,
            onUpdate = { newConfig ->
                controlConfig = newConfig
                prefs.edit {
                    putInt(MainActivity.KEY_CONTROLLER_STYLE, newConfig.style.ordinal)
                    putInt("control_visual_style", newConfig.visualStyle.ordinal)
                    putFloat("control_opacity", newConfig.opacity)
                    putFloat("control_button_size", newConfig.buttonSize)
                    putBoolean("control_haptic", newConfig.hapticFeedback)
                    putInt("control_auto_hide", newConfig.autoHideDelay)
                    putFloat("control_portrait_game_ratio", newConfig.portraitGameRatio)
                    putInt("control_portrait_alignment", newConfig.portraitAlignment.ordinal)
                }
            },
            onResetControls = { onResetControls(); showControlSettings = false; resumeIfAutoPaused() },
            onDismiss = { showControlSettings = false; resumeIfAutoPaused() }
        )
    }

    if (showCheats) {
        CheatManagerDialog(
            cheats = cheatsList,
            onUpdate = { updatedList ->
                cheatsList = updatedList
                cheatsFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
                cheatsFile.writeText(updatedList.joinToString("\n") { "${it.name}|${it.code}|${it.enabled}" })
                updatedList.forEachIndexed { index, cheat -> try { mainActivity?.setCheat(index, cheat.enabled, cheat.code) } catch (e: Exception) {} }
            },
            onDismiss = { showCheats = false; resumeIfAutoPaused() }
        )
    }

    if (showSaveManager) {
        SaveManagerDialog(
            filesDir = savesDir,
            surfaceView = gameSurfaceView,
            onSave = onSaveState,
            onLoad = onLoadState,
            onResume = { isPaused = false; onTogglePause(false); wasPausedByMenu = false },
            onAfterLoad = { gameSurfaceView?.let { view -> mainActivity?.setSurface(view.holder.surface, view.width, view.height) } },
            onDismiss = { showSaveManager = false; resumeIfAutoPaused() }
        )
    }

    if (showSaveTemplateDialog) {
        var templateName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSaveTemplateDialog = false; showMenu = true },
            title = { Text("Save as Template") },
            text = { OutlinedTextField(value = templateName, onValueChange = { templateName = it }, label = { Text("Template Name") }, modifier = Modifier.fillMaxWidth(), singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    if (templateName.isNotBlank()) {
                        val templatesDir = File(storageDir, "templates").also { it.mkdirs() }
                        val file = File(templatesDir, "$templateName.template")
                        val json = org.json.JSONObject()
                        buttonProps.forEach { (id, p) ->
                            val btnJson = org.json.JSONObject()
                            btnJson.put("x", p.x); btnJson.put("y", p.y); btnJson.put("scale", p.scale); btnJson.put("alpha", p.alpha)
                            json.put(id.toString(), btnJson)
                        }
                        try { file.writeText(json.toString()) } catch (e: Exception) {}
                        showSaveTemplateDialog = false; showMenu = true
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showSaveTemplateDialog = false; showMenu = true }) { Text("Cancel") } }
        )
    }

    if (showTemplateManager) {
        val templatesDir = remember { File(storageDir, "templates").also { it.mkdirs() } }
        val templateFiles = remember { templatesDir.listFiles()?.filter { it.extension == "template" } ?: emptyList() }
        AlertDialog(
            onDismissRequest = { showTemplateManager = false; showMenu = true },
            title = { Text("Apply Template") },
            text = {
                if (templateFiles.isEmpty()) { Text("No templates found.", color = Color.Gray) }
                else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(templateFiles) { file ->
                            Card(modifier = Modifier.fillMaxWidth().clickable {
                                val text = file.readText()
                                try {
                                    val json = org.json.JSONObject(text)
                                    val keys = json.keys()
                                    while (keys.hasNext()) {
                                        val key = keys.next()
                                        val id = key.toInt()
                                        val btnJson = json.getJSONObject(key)
                                        onUpdateProps(id, ButtonProps(x = btnJson.optDouble("x", 0.0).toFloat(), y = btnJson.optDouble("y", 0.0).toFloat(), scale = btnJson.optDouble("scale", 1.0).toFloat(), alpha = btnJson.optDouble("alpha", 1.0).toFloat()))
                                    }
                                    showTemplateManager = false; showMenu = true
                                } catch (e: Exception) {}
                            }) {
                                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Dashboard, null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(12.dp))
                                    Text(file.nameWithoutExtension)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showTemplateManager = false; showMenu = true }) { Text("Close") } }
        )
    }
}

@Composable
private fun GameViewSurface(
    surfaceKey: Int,
    mainActivity: MainActivity?,
    isGameLoaded: Boolean,
    isPaused: Boolean,
    wasPlayingBeforeNavigation: Boolean,
    onSurfaceViewAvailable: (SurfaceView?) -> Unit,
    onNavigatingToMapper: (Boolean) -> Unit,
    onStartGameLoading: () -> Unit,
    onTogglePause: (Boolean) -> Unit,
    onWasPlayingBeforeNavigation: (Boolean) -> Unit,
    screenScale: ScreenScale,
    platform: Platform
) {
    var debugPx by remember { mutableStateOf(0f) }
    var debugPy by remember { mutableStateOf(0f) }
    var debugNx by remember { mutableStateOf(0) }
    var debugNy by remember { mutableStateOf(0) }
    var debugPressed by remember { mutableStateOf(false) }
    var debugInfo by remember { mutableStateOf("") }
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE) }
    var dsCursorDebug by remember { mutableStateOf(prefs.getBoolean(MainActivity.KEY_DS_CURSOR_DEBUG, false)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { sharedPreferences, key ->
            if (key == MainActivity.KEY_DS_CURSOR_DEBUG) {
                dsCursorDebug = sharedPreferences.getBoolean(key, false)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    key(surfaceKey) {
        Box(
            modifier = Modifier.fillMaxSize().then(
                when (screenScale) {
                    ScreenScale.RATIO_4_3 -> Modifier.aspectRatio(if (platform == Platform.DS) 3f / 4f else 4f / 3f)
                    ScreenScale.RATIO_16_9 -> Modifier.aspectRatio(16f / 9f)
                    ScreenScale.STRETCH -> Modifier
                }
            )
        ) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        onSurfaceViewAvailable(this)
                        keepScreenOn = true
                        holder.setFormat(PixelFormat.RGBX_8888)
                        if (platform == Platform.DS || platform == Platform.AMIGA) {
                            var lastNx = 0
                            var lastNy = 0
                            setOnTouchListener { v, event ->
                                val vWidth = v.width.toFloat()
                                val vHeight = v.height.toFloat()
                                if (vWidth > 0f && vHeight > 0f) {
                                    // Libretro pointer coordinates span the whole video frame in
                                    // [-32768, 32767]. DS consumes them as an absolute stylus;
                                    // Amiga uses the same touch stream as a relative mouse.
                                    val action = event.actionMasked
                                    
                                    val isUpOrCancel = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                                    
                                    var pointerDown = false
                                    var rawPx = 0f
                                    var rawPy = 0f
                                    if (!isUpOrCancel) {
                                        val pointerIndex = event.actionIndex
                                        for (i in 0 until event.pointerCount) {
                                            if (action == MotionEvent.ACTION_POINTER_UP && i == pointerIndex) continue
                                            
                                            rawPx = event.getX(i).coerceIn(0f, vWidth)
                                            rawPy = event.getY(i).coerceIn(0f, vHeight)
                                            pointerDown = true
                                            
                                            lastNx = ((rawPx / vWidth) * 65535f - 32768f).toInt().coerceIn(-32768, 32767)
                                            lastNy = ((rawPy / vHeight) * 65535f - 32768f).toInt().coerceIn(-32768, 32767)
                                            break
                                        }
                                    }
                                    
                                    debugPx = rawPx
                                    debugPy = rawPy
                                    debugNx = lastNx
                                    debugNy = lastNy
                                    debugPressed = pointerDown
                                    debugInfo = "Ptrs:${event.pointerCount} Act:$action"
                                    
                                    // One call covers press, drag and release: pointerDown is
                                    // false for ACTION_UP / ACTION_CANCEL / no usable pointer.
                                    mainActivity?.setTouchInput(lastNx, lastNy, pointerDown)
                                }
                                true
                            }
                        }
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) { onNavigatingToMapper(false) }
                            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                if (width <= 0 || height <= 0) return
                                if (isGameLoaded) {
                                    mainActivity?.setSurface(holder.surface, width, height)
                                    mainActivity?.updateNativeActivity()
                                    if (wasPlayingBeforeNavigation || !isPaused) {
                                        onTogglePause(false)
                                        mainActivity?.resumeGame()
                                        onWasPlayingBeforeNavigation(false)
                                    } else { mainActivity?.nativeForceNextFrame() }
                                } else {
                                    mainActivity?.setSurface(holder.surface, width, height)
                                    onStartGameLoading()
                                }
                            }
                            override fun surfaceDestroyed(holder: SurfaceHolder) { mainActivity?.setSurface(null) }
                        })
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            if (platform == Platform.DS && dsCursorDebug) {
                if (debugPressed) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(
                            color = Color.Cyan.copy(alpha = 0.5f),
                            radius = 32f,
                            center = Offset(debugPx, debugPy)
                        )
                        drawCircle(
                            color = Color.Red,
                            radius = 10f,
                            center = Offset(debugPx, debugPy)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "DS Touch Debug:\nState: ${if (debugPressed) "DOWN" else "UP"}\nCore(N): X=$debugNx Y=$debugNy\nScreen: X=${debugPx.toInt()} Y=${debugPy.toInt()}\n$debugInfo",
                        color = if (debugPressed) Color.Green else Color.Yellow,
                        fontSize = 11.sp,
                        lineHeight = 14.sp
                    )
                }
            }
        }
    }
}

@Composable
fun GameMenuDialog(
    platform: Platform,
    isPaused: Boolean,
    isEditingControls: Boolean,
    screenScale: ScreenScale,
    onScreenScaleChange: (ScreenScale) -> Unit,
    onDismiss: () -> Unit,
    onResume: () -> Unit,
    onNextDisk: () -> Unit,
    onToggleEditControls: () -> Unit,
    onResetControls: () -> Unit,
    onControlSettings: () -> Unit,
    onControllerMapping: () -> Unit = {},
    onReset: () -> Unit,
    onScreenshot: () -> Unit,
    onCheats: () -> Unit,
    onSaveStates: () -> Unit,
    onSaveTemplate: () -> Unit,
    onApplyTemplate: () -> Unit,
    onQuit: () -> Unit,
    onRestartGame: () -> Unit
) {
    val context = LocalContext.current
    val mainActivity = context as? MainActivity
    val prefs = remember { context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE) }
    val scrollState = rememberScrollState()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Game Menu") },
        text = {
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(scrollState), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isPaused) {
                    Button(onClick = onResume, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text("Resume Game")
                    }
                }
                OutlinedButton(onClick = onToggleEditControls, modifier = Modifier.fillMaxWidth()) {
                    Icon(if (isEditingControls) Icons.Default.Check else Icons.Default.Edit, null)
                    Spacer(Modifier.width(8.dp)); Text(if (isEditingControls) "Finish Editing Controls" else "Edit Controls")
                }
                OutlinedButton(
                    onClick = {
                        val nextOrdinal = (screenScale.ordinal + 1) % ScreenScale.entries.size
                        onScreenScaleChange(ScreenScale.entries[nextOrdinal])
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.AspectRatio, null); Spacer(Modifier.width(8.dp)); Text("Screen Scale: ${when(screenScale) {
                        ScreenScale.RATIO_4_3 -> "4:3"
                        ScreenScale.RATIO_16_9 -> "16:9"
                        ScreenScale.STRETCH -> "Stretch"
                    }}")
                }
                OutlinedButton(onClick = onControlSettings, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Settings, null); Spacer(Modifier.width(8.dp)); Text("Control Settings")
                }
                OutlinedButton(onClick = onControllerMapping, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Gamepad, null); Spacer(Modifier.width(8.dp)); Text("Controller Mapping")
                }
                if (platform == Platform.C64 || platform == Platform.AMIGA) {
                    OutlinedButton(onClick = onNextDisk, modifier = Modifier.fillMaxWidth()) {
                        Text("Insert Next Disk")
                    }
                }
                var vulkanRequested by remember { mutableStateOf(mainActivity?.nativeIsVulkanRequested() ?: true) }
                var vulkanActive by remember { mutableStateOf(mainActivity?.nativeIsVulkanActive() ?: false) }
                val coreSupportsVulkan = remember { mainActivity?.nativeCoreSupportsVulkan() ?: false }
                if (platform != Platform.DS) {
                OutlinedButton(
                    onClick = {
                        val newState = !vulkanRequested
                        vulkanRequested = newState
                        prefs.edit().putBoolean(MainActivity.KEY_PS2_VULKAN, newState).apply()
                        mainActivity?.nativeSetVulkanRequested(newState)
                        Toast.makeText(context, "Renderer updated to " + (if (newState) "Vulkan" else "Software") + ". Restarting game...", Toast.LENGTH_SHORT).show()
                        onRestartGame()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Build, null)
                    Spacer(Modifier.width(8.dp))
                    Text(text = buildString {
                        append("Renderer: ")
                        append(if (vulkanRequested) "Vulkan" else "Software")
                        if (vulkanActive) append(" [Active]")
                        else if (!coreSupportsVulkan) append(" [Core: Software-Only]")
                        else append(" [Inactive/SW]")
                    })
                }
                } else Text("Renderer: Software", style = MaterialTheme.typography.bodySmall)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(8.dp)); Text("Reset Game")
                }
                OutlinedButton(onClick = onScreenshot, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Create, null); Spacer(Modifier.width(8.dp)); Text("Screenshot")
                }
                OutlinedButton(onClick = onCheats, modifier = Modifier.fillMaxWidth()) {
                    Text("⚡", fontSize = 18.sp); Spacer(Modifier.width(8.dp)); Text("Cheats")
                }
                OutlinedButton(onClick = onSaveStates, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Check, null); Spacer(Modifier.width(8.dp)); Text("Save States")
                }
                OutlinedButton(onClick = onSaveTemplate, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Save, null); Spacer(Modifier.width(8.dp)); Text("Save as Template")
                }
                OutlinedButton(onClick = onApplyTemplate, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Dashboard, null); Spacer(Modifier.width(8.dp)); Text("Apply Template")
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Button(onClick = onQuit, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                    Icon(Icons.AutoMirrored.Filled.ExitToApp, null); Spacer(Modifier.width(8.dp)); Text("Quit Game")
                }
                DeveloperTesting(inGame = true)
            }
        },
        confirmButton = {}
    )
}

@Composable
fun ControlSettingsDialog(
    config: ControlLayoutConfig,
    onUpdate: (ControlLayoutConfig) -> Unit,
    onResetControls: () -> Unit,
    onDismiss: () -> Unit
) {
    var currentConfig by remember { mutableStateOf(config) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Control Settings") },
        text = {
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedButton(onClick = onResetControls, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(8.dp)); Text("Reset Button Positions")
                }
                HorizontalDivider()
                Text("Button Opacity: ${(currentConfig.opacity * 100).roundToInt()}%")
                Slider(value = currentConfig.opacity, onValueChange = { currentConfig = currentConfig.copy(opacity = it) }, valueRange = 0.1f..1.0f, steps = 8)
                Text("Button Size: ${(currentConfig.buttonSize * 100).roundToInt()}%")
                Slider(value = currentConfig.buttonSize, onValueChange = { currentConfig = currentConfig.copy(buttonSize = it) }, valueRange = 0.5f..1.5f, steps = 9)
                Text("Auto-hide Delay: ${if (currentConfig.autoHideDelay == 0) "Never" else "${currentConfig.autoHideDelay}s"}")
                Slider(value = currentConfig.autoHideDelay.toFloat(), onValueChange = { currentConfig = currentConfig.copy(autoHideDelay = it.roundToInt()) }, valueRange = 0f..10f, steps = 9)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Haptic Feedback"); Switch(checked = currentConfig.hapticFeedback, onCheckedChange = { currentConfig = currentConfig.copy(hapticFeedback = it) })
                }
                HorizontalDivider()
                Text("Visual Style", style = MaterialTheme.typography.titleSmall)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VisualStyle.entries.forEach { style ->
                        FilterChip(selected = currentConfig.visualStyle == style, onClick = { currentConfig = currentConfig.copy(visualStyle = style) }, label = { Text(style.name.lowercase().replaceFirstChar { it.uppercase() }) }, modifier = Modifier.weight(1f))
                    }
                }
                HorizontalDivider()
                Text("Portrait Layout", style = MaterialTheme.typography.titleSmall)
                Text("Game Screen Size: ${(currentConfig.portraitGameRatio * 100).roundToInt()}%")
                Slider(value = currentConfig.portraitGameRatio, onValueChange = { currentConfig = currentConfig.copy(portraitGameRatio = it) }, valueRange = 0.2f..0.6f, steps = 8)
                Text("Vertical Alignment")
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    VerticalAlignment.entries.forEach { align ->
                        FilterChip(selected = currentConfig.portraitAlignment == align, onClick = { currentConfig = currentConfig.copy(portraitAlignment = align) }, label = { Text(align.name.lowercase().replaceFirstChar { it.uppercase() }) }, modifier = Modifier.weight(1f))
                    }
                }
                HorizontalDivider()
                Text("Control Style", style = MaterialTheme.typography.titleSmall)
                InputStyle.entries.forEach { style ->
                    Row(modifier = Modifier.fillMaxWidth().clickable { currentConfig = currentConfig.copy(style = style) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = currentConfig.style == style, onClick = { currentConfig = currentConfig.copy(style = style) })
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(style.name.lowercase().replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyMedium)
                            Text(when (style) {
                                InputStyle.STANDARD -> "Full opacity, normal size"
                                InputStyle.COMPACT -> "Smaller buttons for small screens"
                                InputStyle.MINIMALIST -> "Reduced opacity, smaller buttons"
                                InputStyle.TRANSPARENT -> "Very transparent, minimal visual impact"
                                InputStyle.HIDDEN -> "No on-screen controls"
                            }, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onUpdate(currentConfig); onDismiss() }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun FpsSpeedOverlay(
    fps: Int,
    speed: Int,
    modifier: Modifier = Modifier
) {
    Surface(color = Color.Black.copy(alpha = 0.6f), shape = RoundedCornerShape(8.dp), modifier = modifier) {
        Text(text = "FPS: $fps | Speed: $speed%", color = Color.White, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
    }
}
