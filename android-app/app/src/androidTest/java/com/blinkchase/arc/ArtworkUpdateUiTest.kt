package com.blinkchase.arc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.blinkchase.arc.db.GameDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

class ArtworkUpdateUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun verifiedAhoyScreenshotRendersAsLibraryArtwork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("ahoy-poster-", ".png", context.cacheDir)
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(Color.GREEN)
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val path = "Named_Snaps/${ahoyNinjaArtworkNames.first()}.png"
            val game = GameFile(name = "LASTNINJA", path = "/fixture/LASTNINJA.T64", platform = Platform.C64,
                coverUrl = file.absolutePath, artworkProvider = "GITHUB", artworkType = "Named_Snaps",
                artworkSourceUrl = libretroSystems.getValue(Platform.C64).raw(path))
            compose.setContent { MaterialTheme { GamePosterItem(game = game, onClick = {}) } }
            compose.waitUntil(6000) { compose.onAllNodesWithContentDescription(game.name).fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(6000) {
                val pixels = compose.onNodeWithContentDescription(game.name).captureToImage().toPixelMap()
                val center = pixels[pixels.width / 2, pixels.height / 2]
                center.green > 0.75f && center.red < 0.2f && center.blue < 0.2f
            }
        } finally { image.recycle(); file.delete() }
    }

    @Test fun libraryGridScrollsThroughNinetyFourEntriesWhileDisplayingArtwork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cover = File.createTempFile("library-scroll-", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(128, 180, Bitmap.Config.ARGB_8888)
        try {
            cover.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val games = (1..94).map { id ->
                GameFile(id = id, name = "Fixture %02d".format(id), path = "/fixture/$id.z64",
                    platform = Platform.N64, coverUrl = cover.absolutePath)
            }
            val prefs = context.getSharedPreferences("library-scroll-test", Context.MODE_PRIVATE)
            compose.setContent {
                MaterialTheme {
                    Box(Modifier.fillMaxSize()) {
                        LibraryScreen(games, false, false, emptySet(), prefs, {}, {}, {}, {}, {}, { _, _ -> })
                    }
                }
            }
            compose.onNodeWithText("Library • 94").assertIsDisplayed()
            val grid = compose.onNode(hasScrollToIndexAction())
            if (InstrumentationRegistry.getArguments().getString("arcProfileScroll") == "true") {
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                fun command(value: String): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(
                    automation.executeShellCommand(value)).bufferedReader().use { it.readText() }
                compose.waitForIdle()
                command("dumpsys gfxinfo ${context.packageName} reset")
                val bounds = grid.fetchSemanticsNode().boundsInWindow
                val x = bounds.center.x.toInt()
                val top = (bounds.top + bounds.height * .25f).toInt()
                val bottom = (bounds.bottom - bounds.height * .15f).toInt()
                repeat(6) { index ->
                    val (from, to) = if (index % 2 == 0) bottom to top else top to bottom
                    command("input swipe $x $from $x $to 450")
                    compose.waitForIdle()
                }
                val metrics = listOf("Total frames rendered", "Janky frames", "50th percentile", "95th percentile")
                command("dumpsys gfxinfo ${context.packageName}").lineSequence().map(String::trimStart)
                    .filter { line -> metrics.any(line::startsWith) }
                    .forEach { android.util.Log.i("ArcArtworkScrollTest", it) }
            } else {
                repeat(3) {
                    grid.performTouchInput { swipeUp() }
                    compose.waitForIdle()
                }
            }
            grid.performScrollToIndex(93)
            compose.onNodeWithText("Fixture 94").assertIsDisplayed()
        } finally {
            bitmap.recycle()
            cover.delete()
        }
    }

    @Test fun cardShowsRealProgressAtThreeWidthsAndDismissalSurvivesLeavingHome() {
        val controller = ArtworkUpdates()
        val id = controller.begin()
        controller.modify(id) { it.copy(phase = ArtworkPhase.FALLBACK, provider = ArtworkProvider.GITHUB,
            total = 42, processed = 24) }
        val home = mutableStateOf(true)
        val width = mutableIntStateOf(280)
        compose.setContent {
            val outer = LocalDensity.current
            // Fit the three logical widths on the emulator without changing the user's device settings.
            CompositionLocalProvider(LocalDensity provides Density(outer.density * 280f / width.intValue, outer.fontScale)) {
                MaterialTheme {
                    val update by controller.state.collectAsState()
                    if (home.value) Box(Modifier.width(width.intValue.dp)) {
                        update?.takeUnless { it.dismissed }?.let { ArtworkStatusCard(it) { controller.dismiss(it.id) } }
                    }
                }
            }
        }
        for (size in listOf(280, 400, 700)) {
            compose.runOnIdle { width.intValue = size }
            compose.onNodeWithText("24 of 42 games processed").assertIsDisplayed()
            compose.onNodeWithText("57%").assertIsDisplayed()
            compose.onNodeWithContentDescription("Dismiss artwork status").assertIsDisplayed()
        }
        compose.onNodeWithContentDescription("Dismiss artwork status").performClick()
        compose.runOnIdle {
            home.value = false
            controller.modify(id) { it.copy(processed = 41) }
        }
        compose.runOnIdle { home.value = true }
        compose.onNodeWithTag("artwork-update-status").assertDoesNotExist()
        assertEquals(41, controller.state.value?.processed)
        compose.runOnIdle { controller.begin() }
        compose.onNodeWithText("Checking artwork").assertIsDisplayed()
        compose.runOnIdle {
            controller.modify(requireNotNull(controller.state.value).id) {
                it.copy(phase = ArtworkPhase.DEFERRED, libraryCount = 94, cooldown = 16, authentication = 3)
            }
        }
        compose.onNodeWithText("Artwork update incomplete").assertIsDisplayed()
        compose.onNodeWithText("78 of 94 covers available", substring = true).assertIsDisplayed()
        compose.onNodeWithText("16 covers remaining", substring = true).assertIsDisplayed()
        compose.onNodeWithText("ScreenScraper setup required for 3", substring = true).assertIsDisplayed()
    }

    @Test fun startupImportAndExplicitRefreshFindLocalCoversAndRoomUpdatesPoster() = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "artwork-auto-${UUID.randomUUID()}").apply { mkdirs() }
        val db = Room.inMemoryDatabaseBuilder(context, GameDatabase::class.java).build()
        val dao = db.gameDao()
        fun fixture(name: String): GameFile {
            val folder = File(root, name).apply { mkdirs() }
            return GameFile(name = name, platform = Platform.DS, path = File(folder, "$name.nds").apply { createNewFile() }.path)
        }
        fun cover(game: GameFile) {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.GREEN)
                File(File(game.path).parentFile, "${game.name}.png").outputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
        }
        suspend fun awaitCover(game: GameFile): String = withTimeout(10_000) {
            var path = dao.getGameByPath(game.path)?.coverUrl
            while (path == null) { delay(25); path = dao.getGameByPath(game.path)?.coverUrl }
            path
        }

        val existing = fixture("Startup Fixture")
        cover(existing)
        dao.insertGames(listOf(existing))
        val scheduler = ScraperService.startAutomatic(context, dao)
        try {
            assertSame(scheduler, ScraperService.startAutomatic(context, dao))
            val path = awaitCover(existing)
            assertTrue(File(path).isFile)
            val imported = fixture("Imported Fixture")
            cover(imported)
            compose.setContent {
                val games by dao.getAllGames().collectAsState(emptyList())
                MaterialTheme {
                    games.find { it.path == imported.path }?.let { GamePosterItem(game = it, onClick = {}) }
                }
            }
            dao.insertGames(listOf(imported))
            assertTrue(File(awaitCover(imported)).isFile)
            compose.waitUntil(6000) { compose.onAllNodesWithContentDescription(imported.name).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(imported.name).assertIsDisplayed()
            compose.waitUntil(6000) {
                val pixels = compose.onNodeWithContentDescription(imported.name).captureToImage().toPixelMap()
                val center = pixels[pixels.width / 2, pixels.height / 2]
                center.green > 0.75f && center.red < 0.2f && center.blue < 0.2f
            }
            val deletedReference = File(path)
            assertTrue(deletedReference.delete())
            val replacement = File(deletedReference.parentFile, "cover.png")
            cover(existing)
            assertTrue(deletedReference.renameTo(replacement))
            ScraperService.requestUpdate(ArtworkTrigger.REFRESH)
            withTimeout(10_000) {
                while (dao.getGameByPath(existing.path)?.coverUrl != replacement.absolutePath) delay(25)
            }
            assertEquals(replacement.absolutePath, dao.getGameByPath(existing.path)?.coverUrl)
        } finally {
            scheduler.cancelAndJoin()
            db.close()
            root.deleteRecursively()
        }
    }

    @Test fun roomSingletonIsSharedByConcurrentCallers() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val instances = (1..24).map { async(Dispatchers.IO) { GameDatabase.getDatabase(context) } }.awaitAll()
        instances.forEach { assertSame(instances.first(), it) }
    }
}
