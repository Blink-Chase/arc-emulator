package com.blinkchase.arc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.ImageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.blinkchase.arc.db.GameDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ArtworkStorageTest {
    @Test fun retryDiagnosticsLogTheThreeDeterministicAttempts() {
        var now = 0L
        val game = GameFile(id = 77, name = "Temporary network fixture", path = "/fixture/temp.nds", platform = Platform.DS)
        val cycles = ArtworkRetryCycles { now }
        val retry = artworkRetry(listOf(ArtworkEvent(ArtworkProvider.GITHUB, ArtworkOutcome.NETWORK_FAILURE)))
        val trace = ArtworkTrace("retry-fixture/77")
        for (attempt in 1..3) {
            val recorded = requireNotNull(cycles.record(game, retry, null))
            trace.retry(game, recorded, now)
            assertEquals(attempt, recorded.attempts)
            now = recorded.nextAt ?: break
        }
        assertNull(cycles.get(game)?.nextAt)
    }

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val game = GameFile(id = 41, name = "Pixel Fixture " + UUID.randomUUID(), path = "/fixtures/art.nds",
        platform = Platform.DS, isFavorite = true, lastPlayed = 6789L)

    @Test fun missingAndCorruptFilesRecoverFailedRefreshKeepsArtworkAndOfflineReopenWorks() = runBlocking(Dispatchers.IO) {
        val root = File(context.cacheDir, "artwork-test-${UUID.randomUUID()}")
        val dbName = "artwork-test-${UUID.randomUUID()}.db"
        var calls = 0
        var online = true
        val mock = object : ArtworkHttp {
            override suspend fun get(url: String, destination: File, maxBytes: Long, allowedHosts: Set<String>,
                headers: Map<String, String>): ArtworkHttpResponse {
                calls++
                if (!online || !url.startsWith("https://$thumbnailHost/")) return ArtworkHttpResponse(404)
                writePng(destination, Color.GREEN)
                return ArtworkHttpResponse(200, "image/png")
            }
        }
        fun database() = Room.databaseBuilder(context, GameDatabase::class.java, dbName).build()
        try {
            database().useDatabase { db ->
                val dao = db.gameDao()
                val legacy = game.copy(coverUrl = "https://$thumbnailHost/obsolete/old.png")
                dao.insertGames(listOf(legacy))
                val service = ScraperService.Service(context, mock, ArtworkStore(root))
                assertTrue(service.scrape(legacy, dao, force = false).updated)
                val installed = dao.getGameByPath(game.path)!!
                val image = File(installed.coverUrl!!)
                assertEquals("png", androidImageFormat(image))
                assertEquals("ORIGINAL", installed.artworkProvider)
                assertTrue(installed.isFavorite)
                assertEquals(6789L, installed.lastPlayed)

                online = false
                assertTrue(service.scrape(installed, dao, force = true).available)
                assertEquals(installed.coverUrl, dao.getGameByPath(game.path)?.coverUrl)
                assertEquals("png", androidImageFormat(image))
            }

            database().useDatabase { db ->
                val dao = db.gameDao()
                val previous = dao.getGameByPath(game.path)!!
                val before = calls
                val restarted = ScraperService.Service(context, mock, ArtworkStore(root))
                assertTrue(restarted.scrape(previous, dao, force = false).available)
                assertEquals(before, calls)
                val image = File(previous.coverUrl!!)
                val imageLoader = ImageLoader.Builder(context).build()
                try {
                    val request = ImageRequest.Builder(context).data(image.absolutePath)
                        .diskCachePolicy(CachePolicy.DISABLED).networkCachePolicy(CachePolicy.DISABLED).build()
                    assertTrue(imageLoader.execute(request) is SuccessResult)
                } finally { imageLoader.shutdown() }
                val bytes = image.readBytes()
                image.writeBytes(bytes.copyOf(bytes.size - 5))
                assertNull(androidImageFormat(image))
                online = true
                assertTrue(restarted.scrape(previous, dao, force = false).updated)
                assertEquals("png", androidImageFormat(image))
                assertTrue(image.delete())
                assertTrue(restarted.scrape(previous, dao, force = false).updated)
                assertEquals("png", androidImageFormat(image))
            }
        } finally {
            context.deleteDatabase(dbName)
            root.deleteRecursively()
        }
    }

    @Test fun upgradesLegacyDatabasesWithoutLosingGamesOrArtwork() = runBlocking(Dispatchers.IO) {
        for (version in listOf(1, 5, 6)) {
            val dbName = "artwork-migration-$version-${UUID.randomUUID()}.db"
            try {
                context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null).use { db -> seed(db, version) }
                Room.databaseBuilder(context, GameDatabase::class.java, dbName)
                    .addMigrations(GameDatabase.migration1To5, GameDatabase.migration5To6, GameDatabase.migration6To7)
                    .build().useDatabase { db ->
                        val row = db.gameDao().getGameByPath("/fixture.nds")!!
                        assertEquals(12, row.id)
                        assertTrue(row.isFavorite)
                        assertEquals(9L, row.lastPlayed)
                        assertEquals(if (version == 6) "https://example.net/previous.png" else null, row.coverUrl)
                        assertNull(row.artworkProvider)
                        if (version >= 5) assertNotNull(db.inputDao().getProfile("Test device"))
                    }
            } finally { context.deleteDatabase(dbName) }
        }
    }

    @Test fun genericSiblingCoverIsNotSharedWithOtherRoms() {
        val folder = File(context.cacheDir, "artwork-siblings-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val rom = File(folder, "One.iso").apply { createNewFile() }
            val cover = File(folder, "cover.png").apply { writePng(this, Color.BLUE) }
            val entry = game.copy(name = "One", path = rom.absolutePath, platform = Platform.PS2)
            assertFalse(sharedGenericArtwork(entry, cover))
            File(folder, "Two.iso").createNewFile()
            assertTrue(sharedGenericArtwork(entry, cover))
        } finally { folder.deleteRecursively() }
    }

    @Test fun platformCorrectionRejectsInFlightArtworkAndPreservesHistoryAndOldFile() = runBlocking(Dispatchers.IO) {
        val db = Room.inMemoryDatabaseBuilder(context, GameDatabase::class.java).build()
        val old = File.createTempFile("obsolete-artwork-", ".png", context.cacheDir)
        try {
            writePng(old, Color.RED)
            val previous = game.copy(name = "Sega Touring Car Championship", path = "/Sega/Touring.chd",
                platform = Platform.GENESIS, coverUrl = old.absolutePath, artworkProvider = ArtworkProvider.GITHUB.name,
                artworkType = "Named_Snaps")
            val dao = db.gameDao()
            dao.insertGames(listOf(previous))
            val corrected = previous.reconcileScannedGame(previous.copy(platform = Platform.SATURN, path = "/alias/Touring.chd"))
            dao.updateGame(corrected)
            assertEquals(0, dao.replaceArtwork(previous.id, previous.path, previous.platform, previous.coverUrl,
                previous.artworkProvider, "/wrong-genesis-cover.png", ArtworkProvider.GITHUB.name, null, "Named_Boxarts"))
            assertEquals(corrected, dao.getGameByPath(previous.path))
            assertEquals("png", androidImageFormat(old))
            assertTrue(MainActivity.AVAILABLE_CORES.getValue(Platform.SATURN).any { "saturn" in it || "yabause" in it })
        } finally {
            db.close()
            old.delete()
        }
    }

    @Test fun ledgerInvalidatesOldMatchingPolicyAndPreservesIndependentRateLimit() {
        val prefs = context.getSharedPreferences("artwork-policy-test-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val ledger = ArtworkRetryLedger(prefs)
        val oldKey = java.security.MessageDigest.getInstance("SHA-256")
            .digest("${game.platform}\n${game.path}\n${game.name}".toByteArray()).hex()
        try {
            prefs.edit().putLong(oldKey, Long.MAX_VALUE).commit()
            assertNull(ledger.read(game))
            val record = RetryRecord(987L, ArtworkOutcome.RATE_LIMITED, null)
            ledger.put(game, record)
            ledger.clearMatching()
            assertEquals(record, ledger.read(game))
            assertNull(ledger.read(game.copy(platform = Platform.SATURN)))
        } finally { prefs.edit().clear().commit() }
    }

    private fun writePng(file: File, color: Int) {
        val bitmap = Bitmap.createBitmap(3, 3, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    private suspend inline fun <T> GameDatabase.useDatabase(block: (GameDatabase) -> T): T =
        try { block(this) } finally { close() }

    private fun seed(db: SQLiteDatabase, version: Int) {
        val artwork = if (version == 6) ", coverUrl TEXT, thumbnailUrl TEXT, description TEXT" else ""
        val model = if (version == 6) ", model TEXT NOT NULL" else ""
        db.execSQL("""
            CREATE TABLE games (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL,
                path TEXT NOT NULL, platform TEXT NOT NULL, dateAdded INTEGER NOT NULL, lastPlayed INTEGER NOT NULL,
                isFavorite INTEGER NOT NULL$artwork)
        """.trimIndent())
        db.execSQL("CREATE UNIQUE INDEX index_games_path ON games(path)")
        db.execSQL("INSERT INTO games (id,name,path,platform,dateAdded,lastPlayed,isFavorite) VALUES (12,'Fixture','/fixture.nds','DS',1,9,1)")
        if (version == 6) db.execSQL("UPDATE games SET coverUrl = 'https://example.net/previous.png'")
        if (version >= 5) {
            db.execSQL("""
                CREATE TABLE controller_profiles (deviceName TEXT NOT NULL, platform TEXT NOT NULL, gamePath TEXT NOT NULL,
                    buttonMap TEXT NOT NULL, axisMap TEXT NOT NULL$model, PRIMARY KEY(deviceName,platform,gamePath))
            """.trimIndent())
            val columns = if (version == 6) ",model" else ""
            val values = if (version == 6) ",'GENERIC_ABXY'" else ""
            db.execSQL("INSERT INTO controller_profiles (deviceName,platform,gamePath,buttonMap,axisMap$columns) VALUES ('Test device','','','',''$values)")
        }
        db.version = version
    }
}
